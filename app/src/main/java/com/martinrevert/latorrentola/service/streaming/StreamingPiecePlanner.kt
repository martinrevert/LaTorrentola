package com.martinrevert.latorrentola.service.streaming

import org.libtorrent4j.Priority

/**
 * Dynamic post-startup streaming download mode governing how libtorrent's piece picker
 * balances immediate playhead protection against full-swarm rarest-first throughput.
 */
enum class StreamingDownloadMode {
    /**
     * Playhead protection mode: `TorrentFlags.SEQUENTIAL_DOWNLOAD` stays ENABLED, pieces ahead
     * of the active window stay `Priority.DEFAULT` (strictly ascending order after the playhead),
     * and skipped pieces behind the playhead drop to `Priority.LOW`.
     */
    STRICT_SEQUENTIAL,

    /**
     * Healthy runway mode (large contiguous cushion + >= 1.5x bitrate speed headroom):
     * `TorrentFlags.SEQUENTIAL_DOWNLOAD` is UNSET so spare peers can fetch rarest-first pieces
     * outside the sliding sequential window at `Priority.LOW`.
     */
    HYBRID_PROTECTED,

    /**
     * Abundant runway (3 min+ ahead & >= 2.0x bitrate), late-stage (>= 80% verified with safe runway),
     * or contiguous verification all the way to EOF: `TorrentFlags.SEQUENTIAL_DOWNLOAD` is UNSET
     * and non-window pieces relax to `Priority.DEFAULT` for maximum swarm completion speed.
     */
    FULL_RAREST_FIRST
}

/**
 * Calculates priority windows, staggered staircase deadlines, sliding sequential bounds,
 * and bitrate/runway-aware dynamic download modes for torrent streaming.
 */
class StreamingPiecePlanner(
    val fileOffset: Long,
    val fileLength: Long,
    val pieceLength: Int,
    val firstPiece: Int,
    val lastPiece: Int,
    val isMkv: Boolean = false,
    val startupBufferBytes: Long = calculateStartupBufferBytes(fileLength)
) {
    companion object {
        const val MIN_STARTUP_BUFFER_BYTES = 8L * 1024L * 1024L // 8 MB
        const val MAX_STARTUP_BUFFER_BYTES = 32L * 1024L * 1024L // 32 MB
        const val MP4_TAIL_BYTES = 2_000_000L // 2 MB
        const val MKV_TAIL_BYTES = 5_000_000L // 5 MB
        const val INITIAL_TAIL_PROBE_BYTES = 1_024_000L // 1 MB fast initial tail probe for TTFF
        const val LOOKAHEAD_PIECES_DEFAULT = 32
        const val SEQUENTIAL_WINDOW_PIECES = 48
        const val SEEK_JUMP_THRESHOLD_PIECES = 16
        const val CRITICAL_HEAD_PIECES = 4
        const val RESUME_CRITICAL_PIECES = 8
        const val IMMEDIATE_DEADLINE_MS = 150
        const val LOOKAHEAD_BASE_DEADLINE_MS = 400
        const val LOOKAHEAD_STEP_DEADLINE_MS = 100
        const val MAX_DEADLINE_MS = 3000

        // Dynamic 3-tier bitrate + runway hysteresis thresholds
        const val DEFAULT_FALLBACK_DURATION_SEC = 5_400L // 90 min fallback when duration is unknown
        const val MIN_ESTIMATED_BITRATE_BPS = 256L * 1024L // 256 KB/s floor
        const val MAX_ESTIMATED_BITRATE_BPS = 10L * 1024L * 1024L // 10 MB/s ceiling

        const val HYBRID_PROMOTE_RUNWAY_SEC = 90L // 90s contiguous runway to leave STRICT_SEQUENTIAL
        const val STRICT_REENTER_RUNWAY_SEC = 45L // 45s hysteresis floor to re-engage STRICT_SEQUENTIAL
        const val FULL_PROMOTE_RUNWAY_SEC = 180L // 180s (3 min) contiguous runway for FULL_RAREST_FIRST

        const val HYBRID_PROMOTE_MIN_BYTES = 128L * 1024L * 1024L // 128 MB floor
        const val HYBRID_PROMOTE_MAX_BYTES = 384L * 1024L * 1024L // 384 MB cap
        const val STRICT_REENTER_MIN_BYTES = 64L * 1024L * 1024L // 64 MB floor
        const val STRICT_REENTER_MAX_BYTES = 192L * 1024L * 1024L // 192 MB cap
        const val FULL_PROMOTE_MIN_BYTES = 256L * 1024L * 1024L // 256 MB floor
        const val FULL_PROMOTE_MAX_BYTES = 512L * 1024L * 1024L // 512 MB cap

        const val SMALL_FILE_HYBRID_RATIO = 0.20 // 20% contiguous ahead for smaller files
        const val SMALL_FILE_FULL_RATIO = 0.35 // 35% contiguous ahead for smaller files

        const val HYBRID_PROMOTE_SPEED_RATIO = 1.5 // Need >= 1.5x bitrate to spare bandwidth on rarest-first
        const val STRICT_REENTER_SPEED_RATIO = 1.2 // Re-engage STRICT_SEQUENTIAL if speed < 1.2x bitrate
        const val FULL_PROMOTE_SPEED_RATIO = 2.0 // Need >= 2.0x bitrate for full rarest-first before late stage

        const val ADAPTIVE_RAREST_FIRST_PROGRESS_THRESHOLD = 0.80f // Late stage (>= 80% verified)

        /**
         * Calculates proportional, adaptive startup buffer size based on file size.
         * 0.3% of file size, clamped between 8 MB and 32 MB:
         * - 700 MB - 2 GB (720p/1080p): 8 MB buffer (~30-60s of playback)
         * - 4 GB - 8 GB (High-bitrate 1080p): 12-24 MB buffer (~25s of playback)
         * - 15 GB - 50 GB (4K UHD Remux): 32 MB max buffer (~10-15s of playback)
         */
        fun calculateStartupBufferBytes(fileLength: Long): Long {
            if (fileLength <= 0L) return MIN_STARTUP_BUFFER_BYTES
            val proportional = (fileLength * 0.003).toLong()
            return proportional.coerceIn(MIN_STARTUP_BUFFER_BYTES, MAX_STARTUP_BUFFER_BYTES)
        }

        /**
         * Calculates full container metadata/index probe tail size based on file size and container format.
         */
        fun calculateTailBytes(fileLength: Long, isMkv: Boolean): Long {
            val base = if (isMkv) MKV_TAIL_BYTES else MP4_TAIL_BYTES
            return when {
                fileLength > 15L * 1024L * 1024L * 1024L -> 8_000_000L // 8 MB for 4K remuxes (>15 GB)
                fileLength > 5L * 1024L * 1024L * 1024L -> 6_000_000L  // 6 MB for 5-15 GB
                else -> base
            }
        }

        /**
         * Calculates the fast initial tail probe bytes required before launching the player.
         * Capped at 1 MB so 4K remuxes don't wait on 8 MB of tail pieces before first frame,
         * while any additional Cues/moov bytes are fetched on-demand via [planForRange].
         */
        fun calculateInitialTailBytes(fileLength: Long): Long {
            if (fileLength <= 0L) return 0L
            return minOf(fileLength, INITIAL_TAIL_PROBE_BYTES)
        }
    }

    private var lastPlannedPiece: Int = -1

    val startupPieceEnd: Int = (
        (fileOffset + minOf(maxOf(0L, fileLength - 1L), startupBufferBytes)) / pieceLength
    ).toInt().coerceIn(firstPiece, lastPiece)

    val tailBytes: Long = calculateTailBytes(fileLength, isMkv)

    val initialTailBytes: Long = calculateInitialTailBytes(fileLength)

    val initialTailPieceStart: Int = (
        (fileOffset + maxOf(0L, fileLength - initialTailBytes)) / pieceLength
    ).toInt().coerceIn(firstPiece, lastPiece)

    /**
     * Calculates the piece index for a given playback position in milliseconds.
     */
    fun calculateResumePiece(resumePositionMs: Long, durationMs: Long): Int {
        if (resumePositionMs <= 0L || durationMs <= 0L || fileLength <= 0L) return firstPiece
        val estimatedOffset = ((resumePositionMs.toDouble() / durationMs.toDouble()) * fileLength).toLong()
        val offsetInFile = estimatedOffset.coerceIn(0L, fileLength - 1L)
        return ((fileOffset + offsetInFile) / pieceLength).toInt().coerceIn(firstPiece, lastPiece)
    }

    /**
     * Determines whether a byte range is a metadata probe at the end of the file.
     */
    fun isTailProbe(rangeStart: Long, rangeEnd: Long): Boolean {
        return fileLength > tailBytes && rangeStart > 0L && rangeStart >= fileLength - tailBytes
    }

    /**
     * Estimates the media playback consumption rate in bytes/sec from [fileLength] and [durationMs],
     * falling back to a 90-minute feature estimate when [durationMs] is unknown.
     */
    fun estimateBitrateBytesPerSec(durationMs: Long): Long {
        if (fileLength <= 0L) return MIN_ESTIMATED_BITRATE_BPS
        val durationSec = if (durationMs > 0L) maxOf(1L, durationMs / 1000L) else DEFAULT_FALLBACK_DURATION_SEC
        return (fileLength / durationSec).coerceIn(MIN_ESTIMATED_BITRATE_BPS, MAX_ESTIMATED_BITRATE_BPS)
    }

    /**
     * Evaluates the dynamic 3-tier streaming download mode using contiguous verified runway ahead of
     * the playhead, live download rate relative to estimated playback bitrate, and total progress,
     * with hysteresis to avoid mode thrashing.
     */
    fun evaluateDownloadMode(
        contiguousVerifiedAheadBytes: Long,
        downloadRateBytesPerSec: Long,
        durationMs: Long,
        totalProgress: Float,
        currentMode: StreamingDownloadMode,
        remainingBytesAhead: Long = fileLength
    ): StreamingDownloadMode {
        // Everything from the playhead through EOF is verified -> full rarest-first to backfill skipped pieces
        if (remainingBytesAhead <= 0L || contiguousVerifiedAheadBytes >= remainingBytesAhead) {
            return StreamingDownloadMode.FULL_RAREST_FIRST
        }

        val bitrate = estimateBitrateBytesPerSec(durationMs)
        val smallFileHybridCap = if (fileLength > 0L) {
            minOf(fileLength, maxOf(startupBufferBytes, (fileLength * SMALL_FILE_HYBRID_RATIO).toLong()))
        } else {
            HYBRID_PROMOTE_MIN_BYTES
        }
        val smallFileFullCap = if (fileLength > 0L) {
            minOf(fileLength, maxOf(startupBufferBytes, (fileLength * SMALL_FILE_FULL_RATIO).toLong()))
        } else {
            FULL_PROMOTE_MIN_BYTES
        }

        val hybridPromoteBytes = minOf(
            smallFileHybridCap,
            (bitrate * HYBRID_PROMOTE_RUNWAY_SEC).coerceIn(HYBRID_PROMOTE_MIN_BYTES, HYBRID_PROMOTE_MAX_BYTES)
        )
        val strictReenterBytes = minOf(
            maxOf(1L, hybridPromoteBytes / 2L),
            (bitrate * STRICT_REENTER_RUNWAY_SEC).coerceIn(STRICT_REENTER_MIN_BYTES, STRICT_REENTER_MAX_BYTES)
        )
        val fullPromoteBytes = minOf(
            smallFileFullCap,
            (bitrate * FULL_PROMOTE_RUNWAY_SEC).coerceIn(FULL_PROMOTE_MIN_BYTES, FULL_PROMOTE_MAX_BYTES)
        )

        val hasHybridSpeedHeadroom = downloadRateBytesPerSec >= (bitrate * HYBRID_PROMOTE_SPEED_RATIO).toLong()
        val hasSafeSustainedSpeed = downloadRateBytesPerSec >= (bitrate * STRICT_REENTER_SPEED_RATIO).toLong()
        val hasFullSpeedHeadroom = downloadRateBytesPerSec >= (bitrate * FULL_PROMOTE_SPEED_RATIO).toLong()

        // Late-stage (>= 80% verified) only relaxes when playhead still has a safe contiguous cushion
        if (totalProgress >= ADAPTIVE_RAREST_FIRST_PROGRESS_THRESHOLD &&
            contiguousVerifiedAheadBytes >= strictReenterBytes
        ) {
            return StreamingDownloadMode.FULL_RAREST_FIRST
        }

        return when (currentMode) {
            StreamingDownloadMode.STRICT_SEQUENTIAL -> {
                when {
                    contiguousVerifiedAheadBytes >= fullPromoteBytes && hasFullSpeedHeadroom ->
                        StreamingDownloadMode.FULL_RAREST_FIRST
                    contiguousVerifiedAheadBytes >= hybridPromoteBytes && hasHybridSpeedHeadroom ->
                        StreamingDownloadMode.HYBRID_PROTECTED
                    else -> StreamingDownloadMode.STRICT_SEQUENTIAL
                }
            }
            StreamingDownloadMode.HYBRID_PROTECTED -> {
                when {
                    contiguousVerifiedAheadBytes < strictReenterBytes || !hasSafeSustainedSpeed ->
                        StreamingDownloadMode.STRICT_SEQUENTIAL
                    contiguousVerifiedAheadBytes >= fullPromoteBytes && hasFullSpeedHeadroom ->
                        StreamingDownloadMode.FULL_RAREST_FIRST
                    else -> StreamingDownloadMode.HYBRID_PROTECTED
                }
            }
            StreamingDownloadMode.FULL_RAREST_FIRST -> {
                when {
                    contiguousVerifiedAheadBytes < strictReenterBytes ||
                        (!hasSafeSustainedSpeed && contiguousVerifiedAheadBytes < fullPromoteBytes) ->
                        StreamingDownloadMode.STRICT_SEQUENTIAL
                    contiguousVerifiedAheadBytes < hybridPromoteBytes ->
                        StreamingDownloadMode.HYBRID_PROTECTED
                    else -> StreamingDownloadMode.FULL_RAREST_FIRST
                }
            }
        }
    }

    /**
     * Generates a streaming piece plan based on the current playhead or requested byte range.
     *
     * Uses staggered staircase deadlines (`150ms` -> `3000ms`) and tiered priorities (`TOP_PRIORITY`
     * for critical immediate pieces, `SIX` for lookahead) so `libtorrent`'s piece picker never suffers
     * from flat-deadline starvation when 15-30 pieces are simultaneously queued.
     *
     * @param requestedStart Start byte of the HTTP request.
     * @param requestedEnd End byte of the HTTP request.
     * @param tracker In-memory tracker of which pieces are already verified.
     * @param lookaheadPieces Number of pieces to prioritize ahead of the playhead.
     */
    fun planForRange(
        requestedStart: Long,
        requestedEnd: Long,
        tracker: VerifiedPieceTracker,
        lookaheadPieces: Int = LOOKAHEAD_PIECES_DEFAULT
    ): StreamingPlan {
        val isTail = isTailProbe(requestedStart, requestedEnd)
        val isHead = requestedStart < startupBufferBytes
        val currentPiece = ((fileOffset + requestedStart) / pieceLength).toInt().coerceIn(firstPiece, lastPiece)

        val isSeekJump = if (lastPlannedPiece != -1 && !isTail) {
            val delta = currentPiece - lastPlannedPiece
            delta < 0 || delta > SEEK_JUMP_THRESHOLD_PIECES
        } else {
            false
        }

        if (!isTail) {
            lastPlannedPiece = currentPiece
        }

        val prioritizedPieces = mutableListOf<Int>()
        val deadlines = mutableMapOf<Int, Int>()
        val priorities = mutableMapOf<Int, Priority>()

        // 1. Ensure startup/head pieces are verified ONLY when starting up or probing container headers
        if (isHead) {
            var headRank = 0
            for (p in firstPiece..startupPieceEnd) {
                if (!tracker.isPieceVerified(p)) {
                    prioritizedPieces.add(p)
                    if (headRank < CRITICAL_HEAD_PIECES) {
                        deadlines[p] = IMMEDIATE_DEADLINE_MS + (headRank * 50)
                        priorities[p] = Priority.TOP_PRIORITY
                    } else {
                        val stepOffset = (headRank - CRITICAL_HEAD_PIECES) * LOOKAHEAD_STEP_DEADLINE_MS
                        deadlines[p] = minOf(LOOKAHEAD_BASE_DEADLINE_MS + stepOffset, MAX_DEADLINE_MS)
                        priorities[p] = Priority.SIX
                    }
                    headRank++
                }
            }
        }

        // 2. Ensure tail pieces are prioritized ONLY when probing container index (Cues/moov)
        if (isTail) {
            var tailRank = 0
            for (p in currentPiece..lastPiece) {
                if (!tracker.isPieceVerified(p)) {
                    prioritizedPieces.add(p)
                    deadlines[p] = minOf(IMMEDIATE_DEADLINE_MS + (tailRank * 75), 1200)
                    priorities[p] = Priority.TOP_PRIORITY
                    tailRank++
                }
            }
        }

        // 3. Prioritize the active playback window with staggered staircase deadlines
        val windowStart = if (isTail) {
            // For tail probes, do not move the sequential window forward
            lastPlannedPiece.takeIf { it != -1 } ?: firstPiece
        } else {
            currentPiece
        }

        val windowEnd = minOf(windowStart + lookaheadPieces, lastPiece)
        val seqRangeEnd = minOf(windowStart + maxOf(lookaheadPieces, SEQUENTIAL_WINDOW_PIECES), lastPiece)

        var windowRank = 0
        for (p in windowStart..windowEnd) {
            if (!tracker.isPieceVerified(p)) {
                prioritizedPieces.add(p)
                val computedDeadline = if (windowRank < CRITICAL_HEAD_PIECES) {
                    IMMEDIATE_DEADLINE_MS + (windowRank * 50)
                } else {
                    val stepOffset = (windowRank - CRITICAL_HEAD_PIECES) * LOOKAHEAD_STEP_DEADLINE_MS
                    minOf(LOOKAHEAD_BASE_DEADLINE_MS + stepOffset, MAX_DEADLINE_MS)
                }
                val existingDeadline = deadlines[p]
                if (existingDeadline == null || computedDeadline < existingDeadline) {
                    deadlines[p] = computedDeadline
                }
                if (windowRank < CRITICAL_HEAD_PIECES) {
                    priorities[p] = Priority.TOP_PRIORITY
                } else if (priorities[p] != Priority.TOP_PRIORITY) {
                    priorities[p] = Priority.SIX
                }
                windowRank++
            }
        }

        return StreamingPlan(
            currentPlayheadPiece = currentPiece,
            sequentialRangeStart = windowStart,
            sequentialRangeEnd = seqRangeEnd,
            piecesToPrioritize = prioritizedPieces.distinct(),
            deadlines = deadlines,
            piecePriorities = priorities,
            isSeekJump = isSeekJump,
            isTailProbe = isTail
        )
    }

    fun reset() {
        lastPlannedPiece = -1
    }
}

/**
 * Result of planning decisions to apply to the active libtorrent session.
 */
data class StreamingPlan(
    val currentPlayheadPiece: Int,
    val sequentialRangeStart: Int,
    val sequentialRangeEnd: Int = sequentialRangeStart + StreamingPiecePlanner.SEQUENTIAL_WINDOW_PIECES,
    val piecesToPrioritize: List<Int>,
    val deadlines: Map<Int, Int>, // pieceIndex -> deadlineMs
    val piecePriorities: Map<Int, Priority> = emptyMap(), // pieceIndex -> Priority
    val isSeekJump: Boolean,
    val isTailProbe: Boolean
)
