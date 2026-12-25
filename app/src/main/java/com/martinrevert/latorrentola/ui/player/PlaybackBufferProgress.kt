package com.martinrevert.latorrentola.ui.player

import com.martinrevert.latorrentola.service.streaming.VerifiedByteRange

/**
 * Normalized half-open timeline interval `[startFraction, endFraction]` in `[0f..1f]`
 * representing hash-verified torrent pieces on disk (including non-contiguous rarest-first
 * chunks and verified container tails).
 */
data class VerifiedTimelineRange(
    val startFraction: Float,
    val endFraction: Float
)

/**
 * Immutable timeline fractions `[0f..1f]` rendered on the playback slider track.
 *
 * Invariants guaranteed by [PlaybackBufferProgressCalculator]:
 * - `0f <= playedFraction <= playerBufferFraction <= 1f`
 * - If [torrentDownloadedFraction] != null:
 *   `playerBufferFraction <= torrentDownloadedFraction <= 1f`
 */
data class PlaybackTimelineProgress(
    val playedFraction: Float,
    val playerBufferFraction: Float,
    val torrentDownloadedFraction: Float? = null,
    val verifiedRanges: List<VerifiedTimelineRange> = emptyList()
)

/**
 * Snapshot of a torrent video file's verified contiguous frontier, all verified byte runs,
 * and active HTTP delivery byte offset.
 *
 * @property fileLength Total byte length of the target video file inside the torrent.
 * @property contiguousVerifiedEndByte Highest byte offset (exclusive) contiguously verified
 *   starting from the player's current read head.
 * @property lastServedByteOffset Highest non-tail byte offset (exclusive) delivered by the HTTP
 *   streaming server to the player (ExoPlayer or Chromecast), or `0L` if not streaming via HTTP.
 * @property isCompleted Whether 100% of the video file's pieces are verified on disk.
 * @property verifiedByteRanges All verified byte spans `[startByte, endByte)` within the target file,
 *   including non-contiguous rarest-first pieces and tail metadata pieces.
 */
data class TorrentStreamProgressSnapshot(
    val fileLength: Long,
    val contiguousVerifiedEndByte: Long,
    val lastServedByteOffset: Long = 0L,
    val isCompleted: Boolean = false,
    val verifiedByteRanges: List<VerifiedByteRange> = emptyList()
)

/**
 * Pure proportional calculator mapping playback position, player cache buffer, contiguous
 * verified torrent bytes, and non-contiguous verified piece spans onto the `[0f..1f]` timeline
 * for both ExoPlayer and Google Cast.
 */
object PlaybackBufferProgressCalculator {

    /**
     * Computes coherent, strictly proportional timeline fractions `[0f..1f]`.
     *
     * - **ExoPlayer (`isCasting = false`)**:
     *   - `playedFraction = currentPositionMs / durationMs`
     *   - `playerBufferFraction = bufferedPositionMs / durationMs` (clamped `>= playedFraction`)
     * - **Cast Player (`isCasting = true`)**:
     *   - `playedFraction = currentPositionMs / durationMs`
     *   - `playerBufferFraction = max(playedFraction, controllerBufferedFraction, servedByteFraction)`
     *     where `servedByteFraction = lastServedByteOffset / fileLength` reflects the proportional
     *     bytes delivered into the Cast receiver's media cache over HTTP Range streaming.
     * - **Torrent Downloaded Ahead (`isTorrentMedia = true`)**:
     *   - If completed (`isTorrentCompleted || torrentSnapshot?.isCompleted == true`) -> `1.0f`.
     *   - Otherwise measures verified contiguous bytes ahead of the active read head (`anchorByte`)
     *     relative to remaining file bytes `(fileLength - anchorByte)`, mapping proportionally onto
     *     `[playerBufferFraction .. 1.0f]`:
     *     - On CBR files, reduces identically to `contiguousVerifiedEndByte / fileLength`.
     *     - On VBR files, preserves exact stall convergence (`aheadBytes == 0 => torrent == playerBuffer`)
     *       and exact completion convergence (`contiguousEnd == fileLength => torrent == 1.0f`).
     * - **Verified Non-Contiguous Pieces (`verifiedRanges`)**:
     *   - Mapped proportionally from `torrentSnapshot.verifiedByteRanges` onto `[0f..1f]` while the
     *     torrent is in progress, allowing the scrubber to highlight acquired rarest-first and tail
     *     pieces separately from the contiguous sequential buffer.
     * - **Non-torrent media (`isTorrentMedia = false`)**:
     *   - `torrentDownloadedFraction = null`, `verifiedRanges = emptyList()`.
     */
    fun calculate(
        currentPositionMs: Long,
        bufferedPositionMs: Long,
        durationMs: Long,
        isCasting: Boolean,
        isTorrentMedia: Boolean,
        isTorrentCompleted: Boolean,
        torrentSnapshot: TorrentStreamProgressSnapshot? = null,
        castServedByteOffset: Long = 0L,
        castMediaLengthBytes: Long = 0L
    ): PlaybackTimelineProgress {
        val dur = durationMs.coerceAtLeast(0L)
        val completed = isTorrentCompleted || torrentSnapshot?.isCompleted == true

        if (dur <= 0L) {
            return PlaybackTimelineProgress(
                playedFraction = 0f,
                playerBufferFraction = 0f,
                torrentDownloadedFraction = if (isTorrentMedia && completed) 1f else null,
                verifiedRanges = emptyList()
            )
        }

        val safePos = currentPositionMs.coerceIn(0L, dur)
        val playedFraction = (safePos.toDouble() / dur.toDouble()).toFloat().coerceIn(0f, 1f)

        val safeBufferedMs = bufferedPositionMs.coerceIn(safePos, dur)
        val controllerBufferedFraction = (safeBufferedMs.toDouble() / dur.toDouble())
            .toFloat()
            .coerceIn(playedFraction, 1f)

        val effectiveServedByte = when {
            castServedByteOffset > 0L -> castServedByteOffset
            torrentSnapshot != null && torrentSnapshot.lastServedByteOffset > 0L -> torrentSnapshot.lastServedByteOffset
            else -> 0L
        }
        val effectiveFileLength = when {
            torrentSnapshot != null && torrentSnapshot.fileLength > 0L -> torrentSnapshot.fileLength
            castMediaLengthBytes > 0L -> castMediaLengthBytes
            else -> 0L
        }

        val playerBufferFraction = if (isCasting) {
            val httpServedFraction = if (effectiveFileLength > 0L && effectiveServedByte > 0L) {
                (effectiveServedByte.toDouble() / effectiveFileLength.toDouble()).toFloat().coerceIn(0f, 1f)
            } else {
                0f
            }
            maxOf(playedFraction, controllerBufferedFraction, httpServedFraction).coerceIn(playedFraction, 1f)
        } else {
            controllerBufferedFraction
        }

        var anchorByte = 0L
        var contiguousEnd = 0L
        val torrentDownloadedFraction: Float? = when {
            !isTorrentMedia -> null
            completed -> 1f
            torrentSnapshot != null && torrentSnapshot.fileLength > 0L -> {
                val fileLen = torrentSnapshot.fileLength
                anchorByte = if (torrentSnapshot.lastServedByteOffset > 0L) {
                    torrentSnapshot.lastServedByteOffset.coerceIn(0L, fileLen)
                } else {
                    (playerBufferFraction.toDouble() * fileLen.toDouble()).toLong().coerceIn(0L, fileLen)
                }
                contiguousEnd = torrentSnapshot.contiguousVerifiedEndByte.coerceIn(anchorByte, fileLen)
                if (contiguousEnd >= fileLen) {
                    1f
                } else {
                    val remainingBytes = (fileLen - anchorByte).coerceAtLeast(1L)
                    val aheadBytes = (contiguousEnd - anchorByte).coerceAtLeast(0L)
                    val remainingVerifiedRatio = (aheadBytes.toDouble() / remainingBytes.toDouble())
                        .coerceIn(0.0, 1.0)
                    (playerBufferFraction + (1f - playerBufferFraction) * remainingVerifiedRatio.toFloat())
                        .coerceIn(playerBufferFraction, 1f)
                }
            }
            else -> playerBufferFraction
        }

        val verifiedRanges = if (
            isTorrentMedia &&
            !completed &&
            torrentSnapshot != null &&
            torrentSnapshot.fileLength > 0L &&
            contiguousEnd < torrentSnapshot.fileLength
        ) {
            mapVerifiedByteRangesAhead(
                ranges = torrentSnapshot.verifiedByteRanges,
                fileLength = torrentSnapshot.fileLength,
                anchorByte = anchorByte,
                contiguousEndByte = contiguousEnd,
                playerBufferFraction = playerBufferFraction
            )
        } else {
            emptyList()
        }

        return PlaybackTimelineProgress(
            playedFraction = playedFraction,
            playerBufferFraction = playerBufferFraction,
            torrentDownloadedFraction = torrentDownloadedFraction,
            verifiedRanges = verifiedRanges
        )
    }

    private fun mapVerifiedByteRangesAhead(
        ranges: List<VerifiedByteRange>,
        fileLength: Long,
        anchorByte: Long,
        contiguousEndByte: Long,
        playerBufferFraction: Float
    ): List<VerifiedTimelineRange> {
        if (ranges.isEmpty() || fileLength <= 0L || contiguousEndByte >= fileLength) return emptyList()
        val remainingBytes = (fileLength - anchorByte).coerceAtLeast(1L).toDouble()
        val remainingTimeline = (1f - playerBufferFraction).coerceAtLeast(0f)
        return buildList(ranges.size) {
            for (range in ranges) {
                val endByte = range.endByte.coerceIn(0L, fileLength)
                if (endByte <= contiguousEndByte) continue
                val startByte = maxOf(range.startByte, contiguousEndByte).coerceIn(anchorByte, endByte)
                if (endByte > startByte) {
                    val startRatio = ((startByte - anchorByte).toDouble() / remainingBytes).coerceIn(0.0, 1.0)
                    val endRatio = ((endByte - anchorByte).toDouble() / remainingBytes).coerceIn(startRatio, 1.0)
                    val startFraction = (playerBufferFraction + remainingTimeline * startRatio.toFloat())
                        .coerceIn(playerBufferFraction, 1f)
                    val endFraction = (playerBufferFraction + remainingTimeline * endRatio.toFloat())
                        .coerceIn(startFraction, 1f)
                    if (endFraction > startFraction) {
                        add(VerifiedTimelineRange(startFraction = startFraction, endFraction = endFraction))
                    }
                }
            }
        }
    }
}
