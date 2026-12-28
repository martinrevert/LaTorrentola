package com.martinrevert.latorrentola.service.streaming

import org.libtorrent4j.Priority

/**
 * Dynamic post-startup streaming download mode governing how libtorrent's piece picker
 * balances immediate playhead protection against nearby-piece parallelism and swarm throughput.
 */
enum class StreamingDownloadMode {
    /**
     * Emergency / startup playhead protection: `TorrentFlags.SEQUENTIAL_DOWNLOAD` is ENABLED
     * while the byte-budgeted priority gradient (`TOP_PRIORITY` head -> `SIX` near -> `FIVE` medium
     * -> `LOW` far/behind) focuses all peers on building an initial contiguous runway.
     */
    STRICT_SEQUENTIAL,

    /**
     * Balanced streaming workhorse (sustained on both slow ~1.9 MB/s links and fast links once
     * a modest contiguous runway is built): `TorrentFlags.SEQUENTIAL_DOWNLOAD` is UNSET so peers
     * never stall on head-of-line blocking, while `setSequentialRange` + the 4-band byte-budgeted
     * gradient (`TOP_PRIORITY` 16 MB head with realistic deadlines -> `SIX` +48 MB near -> `FIVE`
     * +128 MB medium horizon -> `LOW` far/behind) keeps useful peers downloading nearby pieces first.
     */
    HYBRID_PROTECTED,

    /**
     * Abundant runway (2.5 min+ ahead & >= 1.6x bitrate), late-stage (>= 80% verified with safe runway),
     * or contiguous verification all the way to EOF: `TorrentFlags.SEQUENTIAL_DOWNLOAD` is UNSET
     * and non-window pieces relax to `Priority.DEFAULT` for maximum swarm completion speed.
     */
    FULL_RAREST_FIRST
}

/**
 * Calculates byte-budgeted priority gradients, realistic head-only piece deadlines, sliding
 * sequential bounds, and bitrate/runway-aware dynamic download modes for torrent streaming.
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

        // Byte-budgeted sliding gradient zones (independent of torrent piece size: 256 KB .. 8 MB)
        const val EMERGENCY_HEAD_BYTES = 16L * 1024L * 1024L // 16 MB immediate head (TOP_PRIORITY + deadlines)
        const val NEAR_LOOKAHEAD_BYTES = 48L * 1024L * 1024L // +48 MB near cushion (Priority.SIX, no deadlines)
        const val MEDIUM_HORIZON_BYTES = 128L * 1024L * 1024L // +128 MB medium horizon (Priority.FIVE, no deadlines)

        const val MIN_EMERGENCY_HEAD_PIECES = 2
        const val MAX_EMERGENCY_HEAD_PIECES = 6
        const val MIN_NEAR_LOOKAHEAD_PIECES = 4
        const val MAX_NEAR_LOOKAHEAD_PIECES = 32
        const val MIN_MEDIUM_HORIZON_PIECES = 8
        const val MAX_MEDIUM_HORIZON_PIECES = 64

        const val SEQUENTIAL_WINDOW_PIECES = 48
        const val SEEK_JUMP_THRESHOLD_PIECES = 16
        const val CRITICAL_HEAD_PIECES = 4
        const val RESUME_CRITICAL_PIECES = 8
        const val IMMEDIATE_DEADLINE_MS = 150
        const val MIN_REALISTIC_PIECE_MS = 500
        const val MAX_REALISTIC_PIECE_MS = 4000
        const val MAX_DEADLINE_MS = 12_000

        // Dynamic 3-tier bitrate + runway hysteresis thresholds
        const val DEFAULT_FALLBACK_DURATION_SEC = 5_400L // 90 min fallback when duration is unknown
        const val MIN_ESTIMATED_BITRATE_BPS = 256L * 1024L // 256 KB/s floor
        const val MAX_ESTIMATED_BITRATE_BPS = 10L * 1024L * 1024L // 10 MB/s ceiling

        // Balanced thresholds: allow HYBRID_PROTECTED gradient on tight ~1.9 MB/s links once a
        // ~35s runway exists, with zero-cooldown re-entry to STRICT_SEQUENTIAL if runway < 18s.
        const val HYBRID_PROMOTE_RUNWAY_SEC = 35L
        const val STRICT_REENTER_RUNWAY_SEC = 18L
        const val FULL_PROMOTE_RUNWAY_SEC = 150L

        const val HYBRID_PROMOTE_MIN_BYTES = 48L * 1024L * 1024L // 48 MB floor
        const val HYBRID_PROMOTE_MAX_BYTES = 160L * 1024L * 1024L // 160 MB cap
        const val STRICT_REENTER_MIN_BYTES = 24L * 1024L * 1024L // 24 MB floor
        const val STRICT_REENTER_MAX_BYTES = 80L * 1024L * 1024L // 80 MB cap
        const val FULL_PROMOTE_MIN_BYTES = 192L * 1024L * 1024L // 192 MB floor
        const val FULL_PROMOTE_MAX_BYTES = 384L * 1024L * 1024L // 384 MB cap

        const val SMALL_FILE_HYBRID_RATIO = 0.15 // 15% contiguous ahead for smaller files
        const val SMALL_FILE_FULL_RATIO = 0.35 // 35% contiguous ahead for smaller files

        const val HYBRID_PROMOTE_SPEED_RATIO = 0.55 // Allow balanced gradient when 35s+ runway exists even on tight links
        const val STRICT_REENTER_SPEED_RATIO = 0.45 // Snap back to STRICT_SEQUENTIAL on severe speed collapse
        const val FULL_PROMOTE_SPEED_RATIO = 1.60 // Need >= 1.6x bitrate for full rarest-first before late stage

        const val ADAPTIVE_RAREST_FIRST_PROGRESS_THRESHOLD = 0.80f // Late stage (>= 80% verified)

        /**
         * Calculates proportional, adaptive startup buffer size based on file size.
         * 0.3% of file size, clamped between 8 MB and 32 MB.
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
         */
        fun calculateInitialTailBytes(fileLength: Long): Long {
            if (fileLength <= 0L) return 0L
            return minOf(fileLength, INITIAL_TAIL_PROBE_BYTES)
        }
    }

    private var lastPlannedPiece: Int = -1

    val emergencyHeadPieceCount: Int = (
        EMERGENCY_HEAD_BYTES / maxOf(1, pieceLength).toLong()
    ).toInt().coerceIn(MIN_EMERGENCY_HEAD_PIECES, MAX_EMERGENCY_HEAD_PIECES)

    val nearLookaheadPieceCount: Int = (
        NEAR_LOOKAHEAD_BYTES / maxOf(1, pieceLength).toLong()
    ).toInt().coerceIn(MIN_NEAR_LOOKAHEAD_PIECES, MAX_NEAR_LOOKAHEAD_PIECES)

    val mediumHorizonPieceCount: Int = (
        MEDIUM_HORIZON_BYTES / maxOf(1, pieceLength).toLong()
    ).toInt().coerceIn(MIN_MEDIUM_HORIZON_PIECES, MAX_MEDIUM_HORIZON_PIECES)

    val startupPieceEnd: Int = (
        (fileOffset + minOf(maxOf(0L, fileLength - 1L), startupBufferBytes)) / pieceLength
    ).toInt().coerceIn(firstPiece, lastPiece)

    val tailBytes: Long = calculateTailBytes(fileLength, isMkv)

    val initialTailBytes: Long = calculateInitialTailBytes(fileLength)

    val initialTailPieceStart: Int = (
        (fileOffset + maxOf(0L, fileLength - initialTailBytes)) / pieceLength
    ).toInt().coerceIn(firstPiece, lastPiece)

    /**
     * Computes a realistic `setPieceDeadline` value in milliseconds for an unverified emergency-head
     * piece at [unverifiedRank] (`0` = immediate next piece). Scaling by `pieceLength / speed`
     * prevents libtorrent from expiring all deadlines simultaneously on slow links (e.g. 8 MB pieces
     * at 1.9 MB/s) and wasting bandwidth on duplicate endgame block requests.
     */
    fun calculatePieceDeadlineMs(
        unverifiedRank: Int,
        downloadRateBytesPerSec: Long = 0L
    ): Int {
        val rank = unverifiedRank.coerceAtLeast(0)
        // Keep rank 0 (the single blocking frontier piece) responsive (600ms) to rescue from slow
        // peers without triggering excessive duplicate-block waste (250ms caused ~6 MB waste), while
        // rank >= 1 uses realistic speed-scaled deadlines.
        if (rank == 0) {
            return if (downloadRateBytesPerSec <= 0L) IMMEDIATE_DEADLINE_MS else 600
        }
        if (downloadRateBytesPerSec <= 0L) {
            return (IMMEDIATE_DEADLINE_MS + rank * 250).coerceAtMost(MAX_DEADLINE_MS)
        }
        val estPieceMs = ((pieceLength.toLong() * 1000L) / downloadRateBytesPerSec)
            .coerceIn(MIN_REALISTIC_PIECE_MS.toLong(), MAX_REALISTIC_PIECE_MS.toLong())
            .toInt()
        val baseMs = maxOf(IMMEDIATE_DEADLINE_MS, estPieceMs / 2)
        val stepMs = maxOf(500, estPieceMs)
        return (baseMs + rank * stepMs).coerceAtMost(MAX_DEADLINE_MS)
    }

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

        val hasHybridSpeed = downloadRateBytesPerSec >= (bitrate * HYBRID_PROMOTE_SPEED_RATIO).toLong()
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
                    contiguousVerifiedAheadBytes >= hybridPromoteBytes && hasHybridSpeed ->
                        StreamingDownloadMode.HYBRID_PROTECTED
                    else -> StreamingDownloadMode.STRICT_SEQUENTIAL
                }
            }
            StreamingDownloadMode.HYBRID_PROTECTED -> {
                when {
                    contiguousVerifiedAheadBytes < strictReenterBytes ||
                        (!hasSafeSustainedSpeed && contiguousVerifiedAheadBytes < hybridPromoteBytes) ->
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
     * Generates a byte-budgeted streaming piece plan based on the current playhead or requested byte range.
     *
     * Assigns realistic `setPieceDeadline` values ONLY to the immediate emergency head
     * ([emergencyHeadPieceCount] unverified pieces, ~16 MB, `Priority.TOP_PRIORITY`), while assigning
     * deadline-free `Priority.SIX` to the near lookahead (~48 MB) and `Priority.FIVE` to the medium
     * horizon (~128 MB). This eliminates duplicate-block bandwidth waste on slow links while keeping
     * all peers focused on nearby pieces.
     */
    fun planForRange(
        requestedStart: Long,
        requestedEnd: Long,
        tracker: VerifiedPieceTracker,
        lookaheadPieces: Int = emergencyHeadPieceCount + nearLookaheadPieceCount,
        downloadRateBytesPerSec: Long = 0L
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
                    if (headRank < emergencyHeadPieceCount) {
                        deadlines[p] = calculatePieceDeadlineMs(headRank, downloadRateBytesPerSec)
                        priorities[p] = Priority.TOP_PRIORITY
                    } else {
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

        // 3. Prioritize the active playback window with byte-budgeted gradient bands
        val windowStart = if (isTail) {
            lastPlannedPiece.takeIf { it != -1 } ?: firstPiece
        } else {
            currentPiece
        }

        val nearSpan = maxOf(lookaheadPieces, emergencyHeadPieceCount + nearLookaheadPieceCount)
        val windowEnd = minOf(windowStart + nearSpan, lastPiece)
        val seqRangeEnd = minOf(windowStart + maxOf(nearSpan, SEQUENTIAL_WINDOW_PIECES), lastPiece)

        var windowRank = 0
        for (p in windowStart..windowEnd) {
            if (!tracker.isPieceVerified(p)) {
                prioritizedPieces.add(p)
                if (windowRank < emergencyHeadPieceCount) {
                    val computedDeadline = calculatePieceDeadlineMs(windowRank, downloadRateBytesPerSec)
                    val existingDeadline = deadlines[p]
                    if (existingDeadline == null || computedDeadline < existingDeadline) {
                        deadlines[p] = computedDeadline
                    }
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
