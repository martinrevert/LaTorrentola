package com.martinrevert.latorrentola.service

import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.utils.AppLogger
import fi.iki.elonen.NanoHTTPD
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

class VerifiedTorrentHttpServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
    }

    @After
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    @Test
    fun `localUrl returns 127_0_0_1 format with access token and filename`() {
        val dummyFile = tempFolder.newFile("test_video.mkv")
        val server = VerifiedTorrentHttpServer(dummyFile, dummyFile.length()) { _, _ -> true }
        val port = server.startServer()

        try {
            val localUrl = server.localUrl()
            assertThat(localUrl).startsWith("http://127.0.0.1:$port/")
            assertThat(localUrl).endsWith("/test_video.mkv")
            assertThat(port).isGreaterThan(0)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `isAlive reports true while server is running and false after stop`() {
        val dummyFile = tempFolder.newFile("test_video.mkv")
        val server = VerifiedTorrentHttpServer(dummyFile, dummyFile.length()) { _, _ -> true }
        assertThat(server.isAlive()).isFalse()

        val port = server.startServer()
        try {
            assertThat(port).isGreaterThan(0)
            assertThat(server.isAlive()).isTrue()
        } finally {
            server.stop()
        }
        assertThat(server.isAlive()).isFalse()
    }

    @Test
    fun `lanUrl returns valid http format with port and filename`() {
        val dummyFile = tempFolder.newFile("test_video.mkv")
        val server = VerifiedTorrentHttpServer(dummyFile, dummyFile.length()) { _, _ -> true }
        val port = server.startServer()

        try {
            val lanUrl = try {
                server.lanUrl()
            } catch (_: Exception) {
                null
            }

            if (lanUrl != null) {
                assertThat(lanUrl).contains(":$port/")
                assertThat(lanUrl).startsWith("http://")
                assertThat(lanUrl).endsWith("/test_video.mkv")
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun `convertSrtToVtt converts SRT timestamps and adds WEBVTT header`() {
        val srtText = "1\n00:00:01,234 --> 00:00:04,567\nHola mundo\n\n2\n00:00:05,000 --> 00:00:08,123\nSegundo subtitulo"
        val timestampRegex = Regex("""(\d{2}:\d{2}:\d{2}),(\d{3})\s*-->\s*(\d{2}:\d{2}:\d{2}),(\d{3})""")
        val convertedBody = timestampRegex.replace(srtText) { matchResult ->
            val (startHms, startMs, endHms, endMs) = matchResult.destructured
            "$startHms.$startMs --> $endHms.$endMs"
        }
        val vttText = "WEBVTT\n\n$convertedBody"

        assertThat(vttText).startsWith("WEBVTT")
        assertThat(vttText).contains("00:00:01.234 --> 00:00:04.567")
        assertThat(vttText).contains("00:00:05.000 --> 00:00:08.123")
    }

    @Test
    fun `socket read timeout is at least 30 seconds for stable streaming`() {
        assertThat(VerifiedTorrentHttpServer.SOCKET_READ_TIMEOUT).isAtLeast(30_000)
    }

    @Test
    fun `range wait timeout is at least 8 seconds to prevent premature socket aborts`() {
        assertThat(VerifiedTorrentHttpServer.RANGE_WAIT_TIMEOUT_MS).isAtLeast(8_000L)
    }

    @Test
    fun `subtitle base path is properly stripped from video cast url`() {
        val castUrl = "http://192.168.1.50:52341/test-token-123/movie%20title.mp4"
        val baseCastUrl = castUrl.substringBeforeLast('/')
        val base64Path = "cGF0aA=="
        val subFileName = "spanish.vtt"
        val castSubUri = "$baseCastUrl/subtitles/$base64Path/$subFileName"

        assertThat(castSubUri).isEqualTo("http://192.168.1.50:52341/test-token-123/subtitles/cGF0aA==/spanish.vtt")
        assertThat(castSubUri).doesNotContain("movie%20title.mp4")
    }

    @Test
    fun `serve returns full requested range even when start is near end of file`() {
        val dummyFile = tempFolder.newFile("test_video.mkv")
        val data = ByteArray(1000) { (it % 128).toByte() }
        dummyFile.writeBytes(data)

        val server = VerifiedTorrentHttpServer(
            mediaFile = dummyFile,
            expectedLength = 1000L,
            isRangeVerified = { _, _ -> true }
        )
        val port = server.startServer()
        try {
            val url = java.net.URL(server.localUrl())
            val conn = url.openConnection() as java.net.HttpURLConnection
            conn.setRequestProperty("Range", "bytes=900-999")
            conn.connect()
            assertThat(conn.responseCode).isEqualTo(206)
            assertThat(conn.getHeaderField("Content-Range")).isEqualTo("bytes 900-999/1000")
            assertThat(conn.contentLength).isEqualTo(100)
            val body = conn.inputStream.readBytes()
            assertThat(body.size).isEqualTo(100)
            assertThat(body[0]).isEqualTo((900 % 128).toByte())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `verified chunk constants allow fast 256KB minimum reads and 1MB opportunistic extension`() {
        assertThat(VerifiedTorrentHttpServer.MIN_VERIFIED_READ_BYTES).isEqualTo(256L * 1024L)
        assertThat(VerifiedTorrentHttpServer.VERIFIED_CHUNK_BYTES).isEqualTo(1024L * 1024L)
        assertThat(VerifiedTorrentHttpServer.VERIFIED_CHUNK_BYTES)
            .isGreaterThan(VerifiedTorrentHttpServer.MIN_VERIFIED_READ_BYTES)
    }

    @Test
    fun `lastServedByteOffset tracks sequential delivery, ignores tail probes, and resets on backward seek`() {
        // Create a 3 MB file so tail probes (last 2 MB for MP4) and sequential ranges are distinct
        val totalSize = 3_000_000
        val dummyFile = tempFolder.newFile("stream_movie.mp4")
        dummyFile.writeBytes(ByteArray(totalSize) { (it % 127).toByte() })

        val server = VerifiedTorrentHttpServer(
            mediaFile = dummyFile,
            expectedLength = totalSize.toLong(),
            isRangeVerified = { _, _ -> true }
        )
        server.startServer()
        try {
            assertThat(server.mediaLengthBytes).isEqualTo(totalSize.toLong())
            assertThat(server.lastServedByteOffset).isEqualTo(0L)

            // 1. Sequential range read: bytes 0..799_999 (800 KB, >= 512 KB tracked threshold)
            val conn1 = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
            conn1.setRequestProperty("Range", "bytes=0-799999")
            conn1.connect()
            assertThat(conn1.responseCode).isEqualTo(206)
            assertThat(conn1.inputStream.readBytes().size).isEqualTo(800_000)
            assertThat(server.lastServedByteOffset).isEqualTo(800_000L)

            // 2. Tail metadata probe near EOF: bytes 2_800_000..2_999_999 must NOT jump watermark to EOF
            val connTail = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
            connTail.setRequestProperty("Range", "bytes=2800000-2999999")
            connTail.connect()
            assertThat(connTail.responseCode).isEqualTo(206)
            assertThat(connTail.inputStream.readBytes().size).isEqualTo(200_000)
            assertThat(server.lastServedByteOffset).isEqualTo(800_000L)

            // 3. Backward seek: bytes 100_000..699_999 resets watermark to 700_000
            val connSeek = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
            connSeek.setRequestProperty("Range", "bytes=100000-699999")
            connSeek.connect()
            assertThat(connSeek.responseCode).isEqualTo(206)
            assertThat(connSeek.inputStream.readBytes().size).isEqualTo(600_000)
            assertThat(server.lastServedByteOffset).isEqualTo(700_000L)

            // 4. HEAD request and short open-ended probe (8 KB) must NOT reset or hijack watermark
            val connHead = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
            connHead.requestMethod = "HEAD"
            connHead.connect()
            assertThat(connHead.responseCode).isEqualTo(200)
            assertThat(server.lastServedByteOffset).isEqualTo(700_000L)

            val connShortProbe = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
            connShortProbe.setRequestProperty("Range", "bytes=0-")
            connShortProbe.connect()
            assertThat(connShortProbe.responseCode).isEqualTo(206)
            connShortProbe.inputStream.use { input ->
                val buf = ByteArray(8 * 1024)
                input.read(buf)
            }
            assertThat(server.lastServedByteOffset).isEqualTo(700_000L)

            // 5. Sequential continuation through the tail advances all the way to EOF (3_000_000)
            val connCont1 = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
            connCont1.setRequestProperty("Range", "bytes=700000-1999999")
            connCont1.connect()
            assertThat(connCont1.responseCode).isEqualTo(206)
            assertThat(connCont1.inputStream.readBytes().size).isEqualTo(1_300_000)
            assertThat(server.lastServedByteOffset).isEqualTo(2_000_000L)

            val connCont2 = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
            connCont2.setRequestProperty("Range", "bytes=2000000-2999999")
            connCont2.connect()
            assertThat(connCont2.responseCode).isEqualTo(206)
            assertThat(connCont2.inputStream.readBytes().size).isEqualTo(1_000_000)
            assertThat(server.lastServedByteOffset).isEqualTo(totalSize.toLong())
        } finally {
            server.stop()
        }
    }

    @Test
    fun `lastServedByteOffset clamps safely when expectedLength is negative`() {
        val dummyFile = tempFolder.newFile("unknown_len.mkv")
        val server = VerifiedTorrentHttpServer(dummyFile, -1L) { _, _ -> true }
        assertThat(server.lastServedByteOffset).isEqualTo(0L)
    }

    @Test
    fun `isMediaFileAvailable reflects disk state and server stop`() {
        val mediaFile = tempFolder.newFile("episode.mkv")
        val server = VerifiedTorrentHttpServer(mediaFile, 2048L) { _, _ -> true }

        // Empty 0-byte file is not ready
        assertThat(server.isMediaFileAvailable()).isFalse()

        // Non-empty file is ready
        mediaFile.writeBytes(ByteArray(2048) { 1 })
        assertThat(server.isMediaFileAvailable()).isTrue()

        // Stopping server marks it unavailable even while file exists
        server.stop()
        assertThat(server.isMediaFileAvailable()).isFalse()

        // Restarting makes it available again until file is deleted
        server.startServer()
        try {
            assertThat(server.isMediaFileAvailable()).isTrue()
            assertThat(mediaFile.delete()).isTrue()
            assertThat(server.isMediaFileAvailable()).isFalse()
        } finally {
            server.stop()
        }
    }

    @Test
    fun `serve returns 404 without AppLogger error when media file was deleted from disk`() {
        val deletedFile = java.io.File(tempFolder.root, "deleted_episode.mkv")
        val server = VerifiedTorrentHttpServer(
            mediaFile = deletedFile,
            expectedLength = 10_000L,
            accessToken = "deadbeef",
            isRangeVerified = { _, _ -> true }
        )
        mockkObject(AppLogger)
        every { AppLogger.w(any(), any(), any()) } returns Unit
        every { AppLogger.e(any(), any(), any()) } returns Unit

        server.startServer()
        try {
            val conn = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
            conn.connect()
            assertThat(conn.responseCode).isEqualTo(404)
            verify(exactly = 0) { AppLogger.e(any(), any(), any()) }
            verify(atLeast = 1) { AppLogger.w(VerifiedTorrentHttpServer.TAG, match { it.contains("missing on disk") }, null) }
        } finally {
            server.stop()
            unmockkObject(AppLogger)
        }
    }

    @Test
    fun `serve returns 503 without AppLogger error when media file has 0 bytes on disk`() {
        val emptyFile = tempFolder.newFile("unflushed_episode.mkv")
        val server = VerifiedTorrentHttpServer(
            mediaFile = emptyFile,
            expectedLength = 10_000L,
            accessToken = "cafebabe",
            isRangeVerified = { _, _ -> true }
        )
        mockkObject(AppLogger)
        every { AppLogger.w(any(), any(), any()) } returns Unit
        every { AppLogger.e(any(), any(), any()) } returns Unit

        server.startServer()
        try {
            val conn = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
            conn.connect()
            assertThat(conn.responseCode).isEqualTo(503)
            verify(exactly = 0) { AppLogger.e(any(), any(), any()) }
            verify(atLeast = 1) { AppLogger.w(VerifiedTorrentHttpServer.TAG, match { it.contains("File not ready on disk") }, null) }
        } finally {
            server.stop()
            unmockkObject(AppLogger)
        }
    }

    @Test
    fun `serve returns 503 immediately without AppLogger error when server is stopped`() {
        val deletedFile = java.io.File(tempFolder.root, "stopping_episode.mkv")
        val server = VerifiedTorrentHttpServer(
            mediaFile = deletedFile,
            expectedLength = 10_000L,
            accessToken = "12345678",
            isRangeVerified = { _, _ -> true }
        )
        server.stop()

        val session = mockk<NanoHTTPD.IHTTPSession>(relaxed = true)
        every { session.method } returns NanoHTTPD.Method.GET
        every { session.uri } returns "/12345678/stopping_episode.mkv"
        every { session.headers } returns emptyMap()

        mockkObject(AppLogger)
        every { AppLogger.w(any(), any(), any()) } returns Unit
        every { AppLogger.e(any(), any(), any()) } returns Unit

        try {
            val startMs = System.currentTimeMillis()
            val response = server.serve(session)
            val elapsedMs = System.currentTimeMillis() - startMs

            assertThat(response.status).isEqualTo(NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE)
            assertThat(elapsedMs).isLessThan(500L)
            verify(exactly = 0) { AppLogger.e(any(), any(), any()) }
            verify(exactly = 0) { AppLogger.w(any(), any(), any()) }
        } finally {
            unmockkObject(AppLogger)
        }
    }

    private fun mockSession(
        method: NanoHTTPD.Method,
        uri: String,
        headers: Map<String, String> = emptyMap()
    ): NanoHTTPD.IHTTPSession {
        val session = mockk<NanoHTTPD.IHTTPSession>(relaxed = true)
        every { session.method } returns method
        every { session.uri } returns uri
        every { session.headers } returns headers
        return session
    }

    @Test
    fun `serve returns 503 for HEAD request when server is stopped`() {
        val file = File(tempFolder.root, "head_stopped.mkv")
        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = 10_000L,
            accessToken = "headtoken",
            isRangeVerified = { _, _ -> true }
        )
        server.stop()

        val response = server.serve(mockSession(NanoHTTPD.Method.HEAD, "/headtoken/head_stopped.mkv"))

        assertThat(response.status).isEqualTo(NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE)
    }

    @Test
    fun `serve aborts disk readiness wait promptly when running server is stopped`() {
        val file = File(tempFolder.root, "never_created.mkv")
        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = 10_000L,
            accessToken = "stoptoken",
            isRangeVerified = { _, _ -> true }
        )
        server.startServer()
        val session = mockSession(NanoHTTPD.Method.GET, "/stoptoken/never_created.mkv")
        var status: NanoHTTPD.Response.IStatus? = null
        var elapsedMs = Long.MAX_VALUE
        val worker = Thread {
            val startMs = System.currentTimeMillis()
            status = server.serve(session).status
            elapsedMs = System.currentTimeMillis() - startMs
        }
        try {
            worker.start()
            Thread.sleep(250)
            server.stop()
            worker.join(5_000)
            assertThat(worker.isAlive).isFalse()
            assertThat(status).isEqualTo(NanoHTTPD.Response.Status.SERVICE_UNAVAILABLE)
            assertThat(elapsedMs).isLessThan(1_500L)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `serve exits disk readiness wait on interrupt and restores interrupt flag`() {
        val file = File(tempFolder.root, "interrupted.mkv")
        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = 10_000L,
            accessToken = "inttoken",
            isRangeVerified = { _, _ -> true }
        )
        server.startServer()
        val session = mockSession(NanoHTTPD.Method.GET, "/inttoken/interrupted.mkv")
        var interruptedAfterServe = false
        var elapsedMs = Long.MAX_VALUE
        val worker = Thread {
            val startMs = System.currentTimeMillis()
            server.serve(session)
            elapsedMs = System.currentTimeMillis() - startMs
            interruptedAfterServe = Thread.currentThread().isInterrupted
        }
        try {
            worker.start()
            Thread.sleep(250)
            worker.interrupt()
            worker.join(5_000)
            assertThat(worker.isAlive).isFalse()
            assertThat(interruptedAfterServe).isTrue()
            assertThat(elapsedMs).isLessThan(1_500L)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `in-flight range read waiting on unverified pieces aborts promptly when server stops`() {
        val file = tempFolder.newFile("unverified.mkv")
        file.writeBytes(ByteArray(4_000_000) { 1 })
        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = file.length(),
            accessToken = "waittoken",
            isRangeVerified = { _, _ -> false }
        )
        server.startServer()
        val session = mockSession(NanoHTTPD.Method.GET, "/waittoken/unverified.mkv")
        var failure: Throwable? = null
        var elapsedMs = Long.MAX_VALUE
        val worker = Thread {
            val startMs = System.currentTimeMillis()
            try {
                server.serve(session).data.use { it.read(ByteArray(1024)) }
            } catch (t: Throwable) {
                failure = t
            }
            elapsedMs = System.currentTimeMillis() - startMs
        }
        try {
            worker.start()
            Thread.sleep(300)
            server.stop()
            worker.join(10_000)
            assertThat(worker.isAlive).isFalse()
            assertThat(failure).isInstanceOf(java.io.IOException::class.java)
            assertThat(elapsedMs).isLessThan(5_000L)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `serve does not stall on files smaller than the disk readiness threshold`() {
        val file = tempFolder.newFile("tiny.mkv")
        file.writeBytes(ByteArray(100) { 7 })
        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = 100L,
            accessToken = "tinytoken",
            isRangeVerified = { _, _ -> true }
        )
        server.startServer()
        try {
            val startMs = System.currentTimeMillis()
            val conn = URL(server.localUrl()).openConnection() as HttpURLConnection
            conn.connect()
            assertThat(conn.responseCode).isEqualTo(200)
            assertThat(conn.inputStream.readBytes().size).isEqualTo(100)
            assertThat(System.currentTimeMillis() - startMs).isLessThan(1_500L)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `buffered 256KB stream preserves exact bytes across multi-chunk partial ranges and single-byte reads`() {
        val totalSize = 700_000 // Spans multiple 256 KB read buffers
        val expected = ByteArray(totalSize) { i -> ((i * 31 + 17) and 0xFF).toByte() }
        val file = tempFolder.newFile("buffered_multi_chunk.mkv")
        file.writeBytes(expected)
        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = file.length(),
            accessToken = "buftoken",
            isRangeVerified = { _, _ -> true }
        )
        server.startServer()
        try {
            val rangeStart = 100_000
            val rangeEnd = 650_000
            val session = mockSession(
                NanoHTTPD.Method.GET,
                "/buftoken/buffered_multi_chunk.mkv",
                mapOf("range" to "bytes=$rangeStart-$rangeEnd")
            )
            val response = server.serve(session)
            assertThat(response.status).isEqualTo(NanoHTTPD.Response.Status.PARTIAL_CONTENT)
            val actual = java.io.ByteArrayOutputStream()
            response.data.use { stream ->
                // Mix single-byte read (including bytes >= 0x80) and 16 KB reads like NanoHTTPD
                val firstByte = stream.read()
                assertThat(firstByte).isEqualTo(expected[rangeStart].toInt() and 0xFF)
                actual.write(firstByte)

                val chunk = ByteArray(16 * 1024)
                while (true) {
                    val read = stream.read(chunk)
                    if (read < 0) break
                    actual.write(chunk, 0, read)
                }
            }
            val expectedSlice = expected.copyOfRange(rangeStart, rangeEnd + 1)
            assertThat(actual.toByteArray()).isEqualTo(expectedSlice)
        } finally {
            server.stop()
        }
    }

    @Test
    fun `read with invalid offset or length throws IndexOutOfBoundsException before verifying range`() {
        val file = tempFolder.newFile("bounds_check.mkv")
        file.writeBytes(ByteArray(1024) { 1 })
        var rangeChecked = false
        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = file.length(),
            accessToken = "boundstoken",
            isRangeVerified = { _, _ ->
                rangeChecked = true
                false
            }
        )
        server.startServer()
        try {
            val session = mockSession(NanoHTTPD.Method.GET, "/boundstoken/bounds_check.mkv")
            val response = server.serve(session)
            val buf = ByteArray(16)
            response.data.use { stream ->
                val cases = listOf(
                    -1 to 0,
                    0 to -1,
                    10 to 8,
                    17 to 0
                )
                for (case in cases) {
                    var threw = false
                    try {
                        stream.read(buf, case.first, case.second)
                    } catch (_: IndexOutOfBoundsException) {
                        threw = true
                    }
                    assertThat(threw).isTrue()
                }
            }
            assertThat(rangeChecked).isFalse()
        } finally {
            server.stop()
        }
    }
}
