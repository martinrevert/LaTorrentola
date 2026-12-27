package com.martinrevert.latorrentola.service.streaming

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.libtorrent4j.Priority

class StreamingPiecePlannerTest {

    // 100 MB file, 1 MB pieceLength -> 100 pieces (0..99)
    private val fileOffset = 0L
    private val fileLength = 100L * 1024L * 1024L
    private val pieceLength = 1024 * 1024
    private val firstPiece = 0
    private val lastPiece = 99

    @Test
    fun `calculateResumePiece correctly maps mid-point time to piece index`() {
        val planner = StreamingPiecePlanner(
            fileOffset = fileOffset,
            fileLength = fileLength,
            pieceLength = pieceLength,
            firstPiece = firstPiece,
            lastPiece = lastPiece
        )

        // Halfway point: 60s in out of 120s -> 50 MB -> piece 50
        val piece50 = planner.calculateResumePiece(resumePositionMs = 60_000L, durationMs = 120_000L)
        assertThat(piece50).isEqualTo(50)

        // Beginning
        val piece0 = planner.calculateResumePiece(resumePositionMs = 0L, durationMs = 120_000L)
        assertThat(piece0).isEqualTo(0)

        // Near end: 110s out of 120s -> ~91.6 MB -> piece 91
        val piece91 = planner.calculateResumePiece(resumePositionMs = 110_000L, durationMs = 120_000L)
        assertThat(piece91).isEqualTo(91)
    }

    @Test
    fun `isTailProbe detects ranges within tail threshold`() {
        val planner = StreamingPiecePlanner(
            fileOffset = fileOffset,
            fileLength = fileLength,
            pieceLength = pieceLength,
            firstPiece = firstPiece,
            lastPiece = lastPiece,
            isMkv = true // tailBytes = 5 MB (last 5 MB is 95MB to 100MB)
        )

        // Byte 96 MB -> tail probe
        assertThat(planner.isTailProbe(96L * 1024L * 1024L, 97L * 1024L * 1024L)).isTrue()

        // Byte 10 MB -> not tail probe
        assertThat(planner.isTailProbe(10L * 1024L * 1024L, 11L * 1024L * 1024L)).isFalse()
    }

    @Test
    fun `isTailProbe returns false when fileLength is less than or equal to tailBytes or rangeStart is zero`() {
        val smallPlanner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = 3L * 1024L * 1024L, // 3 MB <= 5 MB MKV tailBytes
            pieceLength = pieceLength,
            firstPiece = 0,
            lastPiece = 2,
            isMkv = true
        )

        assertThat(smallPlanner.isTailProbe(0L, 1024L)).isFalse()
        assertThat(smallPlanner.isTailProbe(2L * 1024L * 1024L, 3L * 1024L * 1024L - 1L)).isFalse()
    }

    @Test
    fun `tail probe does not move sequentialRangeStart and prioritizes starting at currentPiece`() {
        val planner = StreamingPiecePlanner(
            fileOffset = fileOffset,
            fileLength = fileLength,
            pieceLength = pieceLength,
            firstPiece = firstPiece,
            lastPiece = lastPiece,
            isMkv = true
        )
        val tracker = VerifiedPieceTracker(totalPieces = 100)

        // 1. Initial playhead at 20 MB (piece 20)
        val plan1 = planner.planForRange(20L * 1024L * 1024L, 21L * 1024L * 1024L, tracker)
        assertThat(plan1.sequentialRangeStart).isEqualTo(20)
        assertThat(plan1.sequentialRangeEnd).isEqualTo(20 + StreamingPiecePlanner.SEQUENTIAL_WINDOW_PIECES)
        assertThat(plan1.isTailProbe).isFalse()

        // 2. ExoPlayer peeks at tail (98 MB -> piece 98) to read MKV cues
        val tailPlan = planner.planForRange(98L * 1024L * 1024L, 99L * 1024L * 1024L, tracker)
        assertThat(tailPlan.isTailProbe).isTrue()
        // sequentialRangeStart MUST stay at 20, not jump to 98!
        assertThat(tailPlan.sequentialRangeStart).isEqualTo(20)
        // Piece 98 (currentPiece) receives IMMEDIATE_DEADLINE_MS (150ms) and pieces 95..97 are not queued ahead of it
        assertThat(tailPlan.deadlines[98]).isEqualTo(StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS)
        assertThat(tailPlan.deadlines[99]).isEqualTo(StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS + 75)
        assertThat(tailPlan.piecesToPrioritize).doesNotContain(95)
    }

    @Test
    fun `seek jump is detected when playhead moves significantly`() {
        val planner = StreamingPiecePlanner(
            fileOffset = fileOffset,
            fileLength = fileLength,
            pieceLength = pieceLength,
            firstPiece = firstPiece,
            lastPiece = lastPiece
        )
        val tracker = VerifiedPieceTracker(totalPieces = 100)

        // Start at piece 5
        val plan1 = planner.planForRange(5L * 1024L * 1024L, 6L * 1024L * 1024L, tracker)
        assertThat(plan1.isSeekJump).isFalse()

        // Normal sequential read: piece 6 -> no seek jump
        val plan2 = planner.planForRange(6L * 1024L * 1024L, 7L * 1024L * 1024L, tracker)
        assertThat(plan2.isSeekJump).isFalse()

        // Big forward jump: piece 50 -> seek jump true
        val plan3 = planner.planForRange(50L * 1024L * 1024L, 51L * 1024L * 1024L, tracker)
        assertThat(plan3.isSeekJump).isTrue()
        assertThat(plan3.sequentialRangeStart).isEqualTo(50)
        assertThat(plan3.sequentialRangeEnd).isEqualTo(98)

        // Backward jump: piece 30 -> seek jump true
        val plan4 = planner.planForRange(30L * 1024L * 1024L, 31L * 1024L * 1024L, tracker)
        assertThat(plan4.isSeekJump).isTrue()
        assertThat(plan4.sequentialRangeStart).isEqualTo(30)
        assertThat(plan4.sequentialRangeEnd).isEqualTo(30 + StreamingPiecePlanner.SEQUENTIAL_WINDOW_PIECES)
    }

    @Test
    fun `already verified pieces are excluded from prioritized list and deadlines`() {
        val planner = StreamingPiecePlanner(
            fileOffset = fileOffset,
            fileLength = fileLength,
            pieceLength = pieceLength,
            firstPiece = firstPiece,
            lastPiece = lastPiece
        )
        val tracker = VerifiedPieceTracker(totalPieces = 100)

        // Mark head pieces 0..5 verified
        for (i in 0..5) {
            tracker.markPieceVerified(i)
        }

        // Plan for start (piece 0)
        val plan = planner.planForRange(0L, 1024L, tracker, lookaheadPieces = 10)

        // Pieces 0..5 should NOT be in piecesToPrioritize because they are already verified!
        assertThat(plan.piecesToPrioritize).doesNotContain(0)
        assertThat(plan.piecesToPrioritize).doesNotContain(5)
        assertThat(plan.deadlines.containsKey(0)).isFalse()
        assertThat(plan.deadlines.containsKey(5)).isFalse()

        // Piece 6 should be prioritized with immediate deadline (150ms) and TOP_PRIORITY
        assertThat(plan.piecesToPrioritize).contains(6)
        assertThat(plan.deadlines[6]).isEqualTo(StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS)
        assertThat(plan.piecePriorities[6]).isEqualTo(Priority.TOP_PRIORITY)
    }

    @Test
    fun `planForRange assigns staggered staircase deadlines and tiered priorities`() {
        val planner = StreamingPiecePlanner(
            fileOffset = fileOffset,
            fileLength = fileLength,
            pieceLength = pieceLength,
            firstPiece = firstPiece,
            lastPiece = lastPiece
        )
        val tracker = VerifiedPieceTracker(totalPieces = 100)

        val plan = planner.planForRange(0L, 1024L, tracker, lookaheadPieces = 12)

        // First 4 unverified pieces get critical immediate staircase deadlines (150, 200, 250, 300) and TOP_PRIORITY
        assertThat(plan.deadlines[0]).isEqualTo(150)
        assertThat(plan.deadlines[1]).isEqualTo(200)
        assertThat(plan.deadlines[2]).isEqualTo(250)
        assertThat(plan.deadlines[3]).isEqualTo(300)
        assertThat(plan.piecePriorities[0]).isEqualTo(Priority.TOP_PRIORITY)
        assertThat(plan.piecePriorities[3]).isEqualTo(Priority.TOP_PRIORITY)

        // Subsequent lookahead pieces step up from 400ms and use Priority.SIX
        assertThat(plan.deadlines[4]).isEqualTo(400)
        assertThat(plan.deadlines[5]).isEqualTo(500)
        assertThat(plan.piecePriorities[4]).isEqualTo(Priority.SIX)
        assertThat(plan.piecePriorities[5]).isEqualTo(Priority.SIX)
    }

    @Test
    fun `calculateStartupBufferBytes scales proportionally with bounds`() {
        // Small file (700 MB): 700 MB * 0.003 = 2.1 MB -> clamped to MIN (8 MB)
        val smallFile = 700L * 1024L * 1024L
        assertThat(StreamingPiecePlanner.calculateStartupBufferBytes(smallFile))
            .isEqualTo(8L * 1024L * 1024L)

        // Mid file (4 GB): 4 * 1024 * 1024 * 1024 * 0.003 = 12.88 MB
        val midFile = 4L * 1024L * 1024L * 1024L
        val midBuffer = StreamingPiecePlanner.calculateStartupBufferBytes(midFile)
        assertThat(midBuffer).isGreaterThan(8L * 1024L * 1024L)
        assertThat(midBuffer).isLessThan(32L * 1024L * 1024L)

        // Huge 4K remux file (25 GB): 25 GB * 0.003 = 75 MB -> clamped to MAX (32 MB)
        val hugeFile = 25L * 1024L * 1024L * 1024L
        assertThat(StreamingPiecePlanner.calculateStartupBufferBytes(hugeFile))
            .isEqualTo(32L * 1024L * 1024L)

        // Zero or negative file length returns minimum safe buffer
        assertThat(StreamingPiecePlanner.calculateStartupBufferBytes(0L))
            .isEqualTo(8L * 1024L * 1024L)
    }

    @Test
    fun `calculateTailBytes and calculateInitialTailBytes adapt based on container and file size`() {
        val normalMp4 = 1L * 1024L * 1024L * 1024L
        assertThat(StreamingPiecePlanner.calculateTailBytes(normalMp4, isMkv = false))
            .isEqualTo(2_000_000L)

        val normalMkv = 2L * 1024L * 1024L * 1024L
        assertThat(StreamingPiecePlanner.calculateTailBytes(normalMkv, isMkv = true))
            .isEqualTo(5_000_000L)

        val largeMkv = 8L * 1024L * 1024L * 1024L // 8 GB
        assertThat(StreamingPiecePlanner.calculateTailBytes(largeMkv, isMkv = true))
            .isEqualTo(6_000_000L)

        val huge4kRemux = 20L * 1024L * 1024L * 1024L // 20 GB
        assertThat(StreamingPiecePlanner.calculateTailBytes(huge4kRemux, isMkv = true))
            .isEqualTo(8_000_000L)

        // Initial tail probe is capped at 1 MB for rapid TTFF on large files
        assertThat(StreamingPiecePlanner.calculateInitialTailBytes(huge4kRemux))
            .isEqualTo(StreamingPiecePlanner.INITIAL_TAIL_PROBE_BYTES)
    }

    @Test
    fun `evaluateDownloadMode stays STRICT_SEQUENTIAL on 15GB 4K movie when speed barely exceeds bitrate`() {
        val mb = 1024L * 1024L
        val fileLength = 15L * 1024L * mb // 15 GB
        val durationMs = 90L * 60L * 1000L // 90 min -> ~2.84 MB/s bitrate
        val planner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = fileLength,
            pieceLength = 4 * 1024 * 1024,
            firstPiece = 0,
            lastPiece = 3839,
            isMkv = true
        )

        // At 2.9 MB/s (~1.02x bitrate), stay STRICT_SEQUENTIAL even with 300 MB ahead so zero bandwidth
        // is wasted on scattered rarest-first pieces at the end of the movie.
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 300L * mb,
                downloadRateBytesPerSec = (2.9 * mb).toLong(),
                durationMs = durationMs,
                totalProgress = 0.20f,
                currentMode = StreamingDownloadMode.STRICT_SEQUENTIAL
            )
        ).isEqualTo(StreamingDownloadMode.STRICT_SEQUENTIAL)

        // With >= 1.5x bitrate (5 MB/s) but only 150 MB ahead (< ~256 MB 90s runway), stay STRICT_SEQUENTIAL.
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 150L * mb,
                downloadRateBytesPerSec = 5L * mb,
                durationMs = durationMs,
                totalProgress = 0.20f,
                currentMode = StreamingDownloadMode.STRICT_SEQUENTIAL
            )
        ).isEqualTo(StreamingDownloadMode.STRICT_SEQUENTIAL)

        // With >= 1.5x bitrate (5 MB/s) AND >= 90s runway (260 MB), promote to HYBRID_PROTECTED.
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 260L * mb,
                downloadRateBytesPerSec = 5L * mb,
                durationMs = durationMs,
                totalProgress = 0.20f,
                currentMode = StreamingDownloadMode.STRICT_SEQUENTIAL
            )
        ).isEqualTo(StreamingDownloadMode.HYBRID_PROTECTED)

        // Hysteresis in HYBRID_PROTECTED: stay HYBRID_PROTECTED while runway >= 45s (~128 MB) & speed >= 1.2x.
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 140L * mb,
                downloadRateBytesPerSec = (3.6 * mb).toLong(),
                durationMs = durationMs,
                totalProgress = 0.25f,
                currentMode = StreamingDownloadMode.HYBRID_PROTECTED
            )
        ).isEqualTo(StreamingDownloadMode.HYBRID_PROTECTED)

        // Drop below 1.2x bitrate (3.0 MB/s) -> snap back to STRICT_SEQUENTIAL immediately.
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 200L * mb,
                downloadRateBytesPerSec = 3L * mb,
                durationMs = durationMs,
                totalProgress = 0.25f,
                currentMode = StreamingDownloadMode.HYBRID_PROTECTED
            )
        ).isEqualTo(StreamingDownloadMode.STRICT_SEQUENTIAL)

        // Abundant runway (520 MB, > 3 min) + >= 2.0x bitrate (8 MB/s) -> promote to FULL_RAREST_FIRST.
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 520L * mb,
                downloadRateBytesPerSec = 8L * mb,
                durationMs = durationMs,
                totalProgress = 0.30f,
                currentMode = StreamingDownloadMode.HYBRID_PROTECTED
            )
        ).isEqualTo(StreamingDownloadMode.FULL_RAREST_FIRST)

        // Seek into unverified region even at >= 80% progress -> snap back to STRICT_SEQUENTIAL.
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 10L * mb,
                downloadRateBytesPerSec = 8L * mb,
                durationMs = durationMs,
                totalProgress = 0.85f,
                currentMode = StreamingDownloadMode.FULL_RAREST_FIRST
            )
        ).isEqualTo(StreamingDownloadMode.STRICT_SEQUENTIAL)

        // Late stage (>= 80% progress) with safe runway (>= 45s) -> FULL_RAREST_FIRST.
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 140L * mb,
                downloadRateBytesPerSec = 2L * mb,
                durationMs = durationMs,
                totalProgress = 0.82f,
                currentMode = StreamingDownloadMode.STRICT_SEQUENTIAL
            )
        ).isEqualTo(StreamingDownloadMode.FULL_RAREST_FIRST)
    }

    @Test
    fun `evaluateDownloadMode scales thresholds down for smaller files`() {
        val mb = 1024L * 1024L
        val smallFileLength = 200L * mb // 20% = 40 MB hybrid, 35% = 70 MB full, 20 MB re-enter
        val planner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = smallFileLength,
            pieceLength = 256 * 1024,
            firstPiece = 0,
            lastPiece = 799,
            isMkv = true
        )

        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 30L * mb,
                downloadRateBytesPerSec = 5L * mb,
                durationMs = 20L * 60L * 1000L,
                totalProgress = 0.15f,
                currentMode = StreamingDownloadMode.STRICT_SEQUENTIAL
            )
        ).isEqualTo(StreamingDownloadMode.STRICT_SEQUENTIAL)

        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 40L * mb,
                downloadRateBytesPerSec = 5L * mb,
                durationMs = 20L * 60L * 1000L,
                totalProgress = 0.20f,
                currentMode = StreamingDownloadMode.STRICT_SEQUENTIAL
            )
        ).isEqualTo(StreamingDownloadMode.HYBRID_PROTECTED)

        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 70L * mb,
                downloadRateBytesPerSec = 5L * mb,
                durationMs = 20L * 60L * 1000L,
                totalProgress = 0.35f,
                currentMode = StreamingDownloadMode.HYBRID_PROTECTED
            )
        ).isEqualTo(StreamingDownloadMode.FULL_RAREST_FIRST)

        // Re-entry threshold scales to half of hybrid target (20 MB)
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 22L * mb,
                downloadRateBytesPerSec = 5L * mb,
                durationMs = 20L * 60L * 1000L,
                totalProgress = 0.20f,
                currentMode = StreamingDownloadMode.HYBRID_PROTECTED
            )
        ).isEqualTo(StreamingDownloadMode.HYBRID_PROTECTED)
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 18L * mb,
                downloadRateBytesPerSec = 5L * mb,
                durationMs = 20L * 60L * 1000L,
                totalProgress = 0.20f,
                currentMode = StreamingDownloadMode.HYBRID_PROTECTED
            )
        ).isEqualTo(StreamingDownloadMode.STRICT_SEQUENTIAL)
    }

    @Test
    fun `evaluateDownloadMode relaxes to FULL_RAREST_FIRST when contiguous verification reaches EOF`() {
        val mb = 1024L * 1024L
        val largeFileLength = 2048L * mb
        val planner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = largeFileLength,
            pieceLength = 1024 * 1024,
            firstPiece = 0,
            lastPiece = 2047,
            isMkv = true
        )
        val remainingNearEof = 30L * mb

        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 10L * mb,
                downloadRateBytesPerSec = 5L * mb,
                durationMs = 90L * 60L * 1000L,
                totalProgress = 0.35f,
                currentMode = StreamingDownloadMode.STRICT_SEQUENTIAL,
                remainingBytesAhead = remainingNearEof
            )
        ).isEqualTo(StreamingDownloadMode.STRICT_SEQUENTIAL)

        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = remainingNearEof,
                downloadRateBytesPerSec = 0L,
                durationMs = 90L * 60L * 1000L,
                totalProgress = 0.35f,
                currentMode = StreamingDownloadMode.STRICT_SEQUENTIAL,
                remainingBytesAhead = remainingNearEof
            )
        ).isEqualTo(StreamingDownloadMode.FULL_RAREST_FIRST)
    }

    @Test
    fun `evaluateDownloadMode handles FULL_RAREST_FIRST demotion and low-speed hysteresis`() {
        val mb = 1024L * 1024L
        val fileLength = 15L * 1024L * mb // 15 GB
        val durationMs = 90L * 60L * 1000L // ~2.84 MB/s -> hybrid ~256 MB, strict ~128 MB, full 512 MB
        val planner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = fileLength,
            pieceLength = 4 * 1024 * 1024,
            firstPiece = 0,
            lastPiece = 3839,
            isMkv = true
        )

        // Runway drops between strictReenterBytes (~128 MB) and hybridPromoteBytes (~256 MB) with safe speed -> HYBRID_PROTECTED
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 200L * mb,
                downloadRateBytesPerSec = (3.6 * mb).toLong(),
                durationMs = durationMs,
                totalProgress = 0.35f,
                currentMode = StreamingDownloadMode.FULL_RAREST_FIRST
            )
        ).isEqualTo(StreamingDownloadMode.HYBRID_PROTECTED)

        // Low speed (< 1.2x bitrate) while runway < fullPromoteBytes (512 MB) -> STRICT_SEQUENTIAL
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 400L * mb,
                downloadRateBytesPerSec = 2L * mb,
                durationMs = durationMs,
                totalProgress = 0.35f,
                currentMode = StreamingDownloadMode.FULL_RAREST_FIRST
            )
        ).isEqualTo(StreamingDownloadMode.STRICT_SEQUENTIAL)

        // Low speed (< 1.2x bitrate) while runway >= fullPromoteBytes (512 MB) -> stays FULL_RAREST_FIRST
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 550L * mb,
                downloadRateBytesPerSec = 2L * mb,
                durationMs = durationMs,
                totalProgress = 0.35f,
                currentMode = StreamingDownloadMode.FULL_RAREST_FIRST
            )
        ).isEqualTo(StreamingDownloadMode.FULL_RAREST_FIRST)
    }

    @Test
    fun `evaluateDownloadMode handles tiny files smaller than startupBufferBytes`() {
        val mb = 1024L * 1024L
        val tinyFileLength = 5L * mb // smaller than 8 MB MIN_STARTUP_BUFFER_BYTES
        val planner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = tinyFileLength,
            pieceLength = 256 * 1024,
            firstPiece = 0,
            lastPiece = 19,
            isMkv = false
        )

        // Partial verification below file length stays STRICT_SEQUENTIAL
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = 2L * mb,
                downloadRateBytesPerSec = 5L * mb,
                durationMs = 60_000L,
                totalProgress = 0.40f,
                currentMode = StreamingDownloadMode.STRICT_SEQUENTIAL,
                remainingBytesAhead = tinyFileLength
            )
        ).isEqualTo(StreamingDownloadMode.STRICT_SEQUENTIAL)

        // Reaching full file length relaxes to FULL_RAREST_FIRST even though fileLength < startupBufferBytes
        assertThat(
            planner.evaluateDownloadMode(
                contiguousVerifiedAheadBytes = tinyFileLength,
                downloadRateBytesPerSec = 0L,
                durationMs = 60_000L,
                totalProgress = 0.40f,
                currentMode = StreamingDownloadMode.STRICT_SEQUENTIAL,
                remainingBytesAhead = tinyFileLength
            )
        ).isEqualTo(StreamingDownloadMode.FULL_RAREST_FIRST)
    }

    @Test
    fun `estimateBitrateBytesPerSec handles zero duration fallback and clamps bounds`() {
        val mb = 1024L * 1024L
        val emptyPlanner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = 0L,
            pieceLength = 256 * 1024,
            firstPiece = 0,
            lastPiece = 0
        )
        assertThat(emptyPlanner.estimateBitrateBytesPerSec(durationMs = 5_400_000L))
            .isEqualTo(StreamingPiecePlanner.MIN_ESTIMATED_BITRATE_BPS)

        // 5.4 GB with unknown duration (0L) falls back to 5400s -> ~1 MB/s
        val fallbackPlanner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = 5_400L * mb,
            pieceLength = 1024 * 1024,
            firstPiece = 0,
            lastPiece = 5399
        )
        assertThat(fallbackPlanner.estimateBitrateBytesPerSec(durationMs = 0L))
            .isEqualTo(mb)

        // Very low bitrate clamps to MIN_ESTIMATED_BITRATE_BPS (256 KB/s)
        val lowBitratePlanner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = 100L * mb,
            pieceLength = 256 * 1024,
            firstPiece = 0,
            lastPiece = 399
        )
        assertThat(lowBitratePlanner.estimateBitrateBytesPerSec(durationMs = 7_200_000L))
            .isEqualTo(StreamingPiecePlanner.MIN_ESTIMATED_BITRATE_BPS)

        // Very high bitrate clamps to MAX_ESTIMATED_BITRATE_BPS (10 MB/s)
        val highBitratePlanner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = 50L * 1024L * mb,
            pieceLength = 4 * 1024 * 1024,
            firstPiece = 0,
            lastPiece = 12799
        )
        assertThat(highBitratePlanner.estimateBitrateBytesPerSec(durationMs = 1_000_000L))
            .isEqualTo(StreamingPiecePlanner.MAX_ESTIMATED_BITRATE_BPS)
    }
}
