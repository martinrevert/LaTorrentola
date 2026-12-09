package com.martinrevert.latorrentola.service.storage.remote

import android.util.Log
import com.martinrevert.latorrentola.utils.AppLogger
import com.martinrevert.latorrentola.utils.mediaMimeType
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import com.martinrevert.latorrentola.service.streaming.StreamingPiecePlanner

/**
 * Lightweight HTTP streaming server proxying remote SMB / NFS files to localhost (ExoPlayer)
 * and LAN IP (Chromecast receiver) with full byte-range support.
 */
class RemoteMediaHttpServer(
    private val client: RemoteStorageClient,
    private val serverConfig: RemoteServerConfig,
    private val remoteFilePath: String,
    private val fileName: String,
    private val fileLength: Long,
    val accessToken: String = UUID.randomUUID().toString(),
    private val getSubtitleVtt: (() -> String?)? = null
) : NanoHTTPD("0.0.0.0", 0) {

    private val nextStreamGeneration = AtomicLong(0L)
    private val activeStreamGeneration = AtomicLong(0L)
    private val _lastServedByteOffset = AtomicLong(0L)

    /** Total expected byte length of the proxied remote media file. */
    val mediaLengthBytes: Long get() = fileLength

    /** Highest byte offset (exclusive) delivered to the active sequential HTTP stream. */
    val lastServedByteOffset: Long get() = _lastServedByteOffset.get().coerceIn(0L, maxOf(0L, fileLength))

    fun startServer(): Int {
        start(SOCKET_READ_TIMEOUT, false)
        return listeningPort
    }

    fun localUrl(): String {
        val encodedName = java.net.URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
        return "http://127.0.0.1:$listeningPort/$accessToken/$encodedName"
    }

    fun lanUrl(): String {
        val address = com.martinrevert.latorrentola.service.VerifiedTorrentHttpServer.getLanIpAddress() ?: "127.0.0.1"
        val encodedName = java.net.URLEncoder.encode(fileName, "UTF-8").replace("+", "%20")
        return "http://$address:$listeningPort/$accessToken/$encodedName"
    }

    fun lanSubtitleUrl(): String {
        val address = com.martinrevert.latorrentola.service.VerifiedTorrentHttpServer.getLanIpAddress() ?: "127.0.0.1"
        return "http://$address:$listeningPort/$accessToken/subtitles.vtt"
    }

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri.orEmpty().removePrefix("/")
        val segments = uri.split("/")

        if (segments.isEmpty() || segments[0] != accessToken) {
            return newFixedLengthResponse(Response.Status.FORBIDDEN, MIME_PLAINTEXT, "Forbidden")
        }

        if (session.method == Method.OPTIONS) {
            return newFixedLengthResponse(Response.Status.OK, MIME_PLAINTEXT, "").apply {
                addCorsHeaders(this)
            }
        }

        // Subtitle request
        if (segments.size > 1 && segments[1].endsWith(".vtt", ignoreCase = true)) {
            val vtt = getSubtitleVtt?.invoke().orEmpty()
            val data = vtt.toByteArray(Charsets.UTF_8)
            return if (session.method == Method.HEAD) {
                newFixedLengthResponse(Response.Status.OK, "text/vtt", null, data.size.toLong()).apply {
                    addHeader("Content-Length", data.size.toString())
                    addCorsHeaders(this)
                }
            } else {
                newFixedLengthResponse(
                    Response.Status.OK,
                    "text/vtt",
                    ByteArrayInputStream(data),
                    data.size.toLong()
                ).apply {
                    addCorsHeaders(this)
                }
            }
        }

        // Media streaming request
        val rangeHeader = session.headers["range"]
        return try {
            val mime = File(fileName).mediaMimeType()
            if (session.method == Method.HEAD) {
                return serveHead(rangeHeader, mime)
            }
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val parsedRange = parseRange(rangeHeader, fileLength)
                if (parsedRange == null) {
                    newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "").apply {
                        if (fileLength > 0L) {
                            addHeader("Content-Range", "bytes */$fileLength")
                        }
                        addCorsHeaders(this)
                    }
                } else {
                    serveRange(parsedRange.first, parsedRange.second, mime)
                }
            } else {
                serveFull(mime)
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "Error serving media stream: ${e.message}", e)
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, e.message.orEmpty())
        }
    }

    private fun serveHead(rangeHeader: String?, mime: String): Response {
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val parsedRange = parseRange(rangeHeader, fileLength)
                ?: return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE, MIME_PLAINTEXT, "").apply {
                    if (fileLength > 0L) {
                        addHeader("Content-Range", "bytes */$fileLength")
                    }
                    addCorsHeaders(this)
                }
            val start = parsedRange.first
            val end = parsedRange.second
            val contentLength = end - start + 1L
            return newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, mime, null, contentLength).apply {
                addHeader("Accept-Ranges", "bytes")
                addHeader("Content-Range", "bytes $start-$end/$fileLength")
                addHeader("Content-Length", contentLength.toString())
                addCorsHeaders(this)
            }
        }
        val safeLength = maxOf(0L, fileLength)
        return newFixedLengthResponse(Response.Status.OK, mime, null, safeLength).apply {
            addHeader("Accept-Ranges", "bytes")
            addHeader("Content-Length", safeLength.toString())
            addCorsHeaders(this)
        }
    }

    private fun parseRange(header: String, length: Long): Pair<Long, Long>? {
        if (length <= 0L || !header.startsWith("bytes=") || header.contains(',')) return null
        val components = header.removePrefix("bytes=").split('-', limit = 2)
        if (components.size != 2) return null
        val requestedStart = components[0].trim().toLongOrNull()
        val requestedEnd = components[1].trim().toLongOrNull()
        val start: Long
        val end: Long
        if (requestedStart == null) {
            val suffixLength = requestedEnd?.takeIf { it > 0L } ?: return null
            start = (length - suffixLength).coerceAtLeast(0L)
            end = length - 1L
        } else {
            start = requestedStart
            end = (requestedEnd ?: (length - 1L)).coerceAtMost(length - 1L)
        }
        return if (start !in 0 until length || end < start) null else start to end
    }

    private fun createTrackedOffsetCallback(
        start: Long,
        length: Long,
        end: Long,
        isFullStream: Boolean
    ): ((Long) -> Unit)? {
        val isLargeMedia = fileLength > MIN_TRACKED_STREAM_BYTES * 2
        val currentWatermark = _lastServedByteOffset.get()
        val isSequentialContinuation = currentWatermark > 0L &&
            start in maxOf(0L, currentWatermark - SEQUENTIAL_CONTINUATION_TOLERANCE_BYTES)..(currentWatermark + SEQUENTIAL_CONTINUATION_TOLERANCE_BYTES)
        if (!isFullStream) {
            val tailProbeBytes = StreamingPiecePlanner.calculateTailBytes(
                fileLength,
                fileName.endsWith(".mkv", ignoreCase = true)
            )
            val isNearTail = fileLength > tailProbeBytes && start > 0L && start >= fileLength - tailProbeBytes
            val isTailProbe = isNearTail && !isSequentialContinuation
            val isTinyProbe = isLargeMedia &&
                !isSequentialContinuation &&
                length < MIN_TRACKED_STREAM_BYTES &&
                end < fileLength - 1L
            if (isTailProbe || isTinyProbe) return null
        }
        val candidateGen = nextStreamGeneration.incrementAndGet()
        val promotionThresholdBytes = if (!isLargeMedia || isSequentialContinuation) {
            1L
        } else {
            MIN_STREAM_PROMOTION_BYTES
        }
        var promoted = false
        return { nextOffset ->
            if (!promoted && (nextOffset - start) >= promotionThresholdBytes) {
                promoted = true
                activeStreamGeneration.accumulateAndGet(candidateGen, ::maxOf)
            }
            if (promoted && activeStreamGeneration.get() == candidateGen) {
                _lastServedByteOffset.set(nextOffset)
            }
        }
    }

    private fun serveFull(mime: String): Response {
        val stream = runBlocking { client.openInputStream(serverConfig, remoteFilePath, 0L) }
        val safeLength = maxOf(0L, fileLength)
        val trackedStream = BoundedInputStream(
            delegate = stream,
            maxBytes = if (fileLength > 0L) fileLength else Long.MAX_VALUE,
            startOffset = 0L,
            onOffsetAdvanced = createTrackedOffsetCallback(
                start = 0L,
                length = safeLength,
                end = maxOf(0L, safeLength - 1L),
                isFullStream = true
            )
        )
        return newFixedLengthResponse(Response.Status.OK, mime, trackedStream, safeLength).apply {
            addHeader("Accept-Ranges", "bytes")
            addHeader("Content-Length", safeLength.toString())
            addCorsHeaders(this)
        }
    }

    private fun serveRange(start: Long, end: Long, mime: String): Response {
        val contentLength = (end - start + 1).coerceAtLeast(0L)
        val stream = runBlocking { client.openInputStream(serverConfig, remoteFilePath, start) }
        val boundedStream = BoundedInputStream(
            delegate = stream,
            maxBytes = contentLength,
            startOffset = start,
            onOffsetAdvanced = createTrackedOffsetCallback(
                start = start,
                length = contentLength,
                end = end,
                isFullStream = false
            )
        )

        return newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, mime, boundedStream, contentLength).apply {
            addHeader("Accept-Ranges", "bytes")
            addHeader("Content-Range", "bytes $start-$end/$fileLength")
            addHeader("Content-Length", contentLength.toString())
            addCorsHeaders(this)
        }
    }

    private fun addCorsHeaders(response: Response) {
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Allow-Methods", "GET, OPTIONS, HEAD")
        response.addHeader("Access-Control-Allow-Headers", "*")
        response.addHeader("Access-Control-Allow-Private-Network", "true")
    }

    private fun getLanIpAddress(): String? {
        return try {
            Collections.list(NetworkInterface.getNetworkInterfaces()).asSequence()
                .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
                .flatMap { Collections.list(it.inetAddresses).asSequence() }
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress }
                .map { it.hostAddress }
                .firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    private class BoundedInputStream(
        private val delegate: InputStream,
        private val maxBytes: Long,
        private val startOffset: Long = 0L,
        private val onOffsetAdvanced: ((Long) -> Unit)? = null
    ) : InputStream() {
        private var bytesRemaining = maxBytes
        private var currentOffset = startOffset

        override fun read(): Int {
            if (bytesRemaining <= 0) return -1
            val b = delegate.read()
            if (b != -1) {
                bytesRemaining--
                currentOffset++
                onOffsetAdvanced?.invoke(currentOffset)
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (bytesRemaining <= 0) return -1
            val toRead = minOf(len.toLong(), bytesRemaining).toInt()
            val read = delegate.read(b, off, toRead)
            if (read != -1) {
                bytesRemaining -= read
                currentOffset += read
                onOffsetAdvanced?.invoke(currentOffset)
            }
            return read
        }

        override fun available(): Int = minOf(delegate.available().toLong(), bytesRemaining).toInt()

        override fun close() {
            delegate.close()
        }
    }

    companion object {
        private const val TAG = "RemoteMediaHttpServer"
        private const val SOCKET_READ_TIMEOUT = 30_000
        const val MIN_TRACKED_STREAM_BYTES = 512L * 1024L
        const val MIN_STREAM_PROMOTION_BYTES = MIN_TRACKED_STREAM_BYTES
        const val SEQUENTIAL_CONTINUATION_TOLERANCE_BYTES = 256L * 1024L
    }
}
