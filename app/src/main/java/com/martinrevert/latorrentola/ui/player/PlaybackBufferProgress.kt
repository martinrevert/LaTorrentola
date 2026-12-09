package com.martinrevert.latorrentola.ui.player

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
    val torrentDownloadedFraction: Float? = null
)

/**
 * Snapshot of a torrent video file's verified contiguous frontier and active HTTP delivery byte offset.
 *
 * @property fileLength Total byte length of the target video file inside the torrent.
 * @property contiguousVerifiedEndByte Highest byte offset (exclusive) contiguously verified
 *   starting from the player's current read head.
 * @property lastServedByteOffset Highest non-tail byte offset (exclusive) delivered by the HTTP
 *   streaming server to the player (ExoPlayer or Chromecast), or `0L` if not streaming via HTTP.
 * @property isCompleted Whether 100% of the video file's pieces are verified on disk.
 */
data class TorrentStreamProgressSnapshot(
    val fileLength: Long,
    val contiguousVerifiedEndByte: Long,
    val lastServedByteOffset: Long = 0L,
    val isCompleted: Boolean = false
)

/**
 * Pure proportional calculator mapping playback position, player cache buffer, and contiguous
 * verified torrent bytes onto the `[0f..1f]` timeline for both ExoPlayer and Google Cast.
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
     * - **Non-torrent media (`isTorrentMedia = false`)**:
     *   - `torrentDownloadedFraction = null`.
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
        if (dur <= 0L) {
            return PlaybackTimelineProgress(
                playedFraction = 0f,
                playerBufferFraction = 0f,
                torrentDownloadedFraction = if (
                    isTorrentMedia && (isTorrentCompleted || torrentSnapshot?.isCompleted == true)
                ) {
                    1f
                } else {
                    null
                }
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

        val torrentDownloadedFraction: Float? = when {
            !isTorrentMedia -> null
            isTorrentCompleted || torrentSnapshot?.isCompleted == true -> 1f
            torrentSnapshot != null && torrentSnapshot.fileLength > 0L -> {
                val fileLen = torrentSnapshot.fileLength
                val anchorByte = if (torrentSnapshot.lastServedByteOffset > 0L) {
                    torrentSnapshot.lastServedByteOffset.coerceIn(0L, fileLen)
                } else {
                    (playerBufferFraction.toDouble() * fileLen.toDouble()).toLong().coerceIn(0L, fileLen)
                }
                val contiguousEnd = torrentSnapshot.contiguousVerifiedEndByte.coerceIn(anchorByte, fileLen)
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

        return PlaybackTimelineProgress(
            playedFraction = playedFraction,
            playerBufferFraction = playerBufferFraction,
            torrentDownloadedFraction = torrentDownloadedFraction
        )
    }
}
