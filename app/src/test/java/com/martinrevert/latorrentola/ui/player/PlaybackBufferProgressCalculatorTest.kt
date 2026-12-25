package com.martinrevert.latorrentola.ui.player

import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.service.streaming.VerifiedByteRange
import org.junit.Test

class PlaybackBufferProgressCalculatorTest {

    private val movieDurationMs = 6_000_000L // 100 minutes
    private val fileLengthBytes = 2_000_000_000L // 2 GB

    @Test
    fun `exoPlayer partial torrent CBR computes exact proportional played, buffer, and torrent fractions`() {
        // 20 min played (0.20), 22 min ExoPlayer buffer (0.22), 35% of file verified contiguously
        val snapshot = TorrentStreamProgressSnapshot(
            fileLength = fileLengthBytes,
            contiguousVerifiedEndByte = 700_000_000L, // 35%
            lastServedByteOffset = 440_000_000L,      // 22% (aligned with ExoPlayer read head)
            isCompleted = false
        )

        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_200_000L,
            bufferedPositionMs = 1_320_000L,
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = true,
            isTorrentCompleted = false,
            torrentSnapshot = snapshot
        )

        assertThat(result.playedFraction).isWithin(0.0001f).of(0.20f)
        assertThat(result.playerBufferFraction).isWithin(0.0001f).of(0.22f)
        assertThat(result.torrentDownloadedFraction).isWithin(0.0001f).of(0.35f)
    }

    @Test
    fun `exoPlayer VBR stall shows zero torrent overhang when verified frontier equals read head`() {
        // High-bitrate opening: at 22% time ExoPlayer already read 28% of bytes, and swarm stalled at 28%
        val snapshot = TorrentStreamProgressSnapshot(
            fileLength = fileLengthBytes,
            contiguousVerifiedEndByte = 560_000_000L, // 28%
            lastServedByteOffset = 560_000_000L,      // 28% — zero verified bytes ahead!
            isCompleted = false
        )

        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_200_000L, // 20%
            bufferedPositionMs = 1_320_000L, // 22%
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = true,
            isTorrentCompleted = false,
            torrentSnapshot = snapshot
        )

        assertThat(result.playedFraction).isWithin(0.0001f).of(0.20f)
        assertThat(result.playerBufferFraction).isWithin(0.0001f).of(0.22f)
        // Must converge directly to playerBufferFraction (no misleading 0.28 overhang)
        assertThat(result.torrentDownloadedFraction).isWithin(0.0001f).of(0.22f)
    }

    @Test
    fun `exoPlayer VBR reaches exact 1_0 when remaining bytes to EOF are verified`() {
        // Low-bitrate opening: at 22% time ExoPlayer read only 16% of bytes, rest of file 100% verified
        val snapshot = TorrentStreamProgressSnapshot(
            fileLength = fileLengthBytes,
            contiguousVerifiedEndByte = fileLengthBytes,
            lastServedByteOffset = 320_000_000L, // 16%
            isCompleted = false
        )

        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_200_000L,
            bufferedPositionMs = 1_320_000L,
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = true,
            isTorrentCompleted = false,
            torrentSnapshot = snapshot
        )

        assertThat(result.playedFraction).isWithin(0.0001f).of(0.20f)
        assertThat(result.playerBufferFraction).isWithin(0.0001f).of(0.22f)
        assertThat(result.torrentDownloadedFraction).isWithin(0.0001f).of(1.0f)
    }

    @Test
    fun `exoPlayer completed torrent shows 100 percent torrent and accurate RAM buffer`() {
        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_800_000L, // 30%
            bufferedPositionMs = 1_920_000L, // 32%
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = true,
            isTorrentCompleted = true,
            torrentSnapshot = null
        )

        assertThat(result.playedFraction).isWithin(0.0001f).of(0.30f)
        assertThat(result.playerBufferFraction).isWithin(0.0001f).of(0.32f)
        assertThat(result.torrentDownloadedFraction).isEqualTo(1.0f)
    }

    @Test
    fun `exoPlayer non-torrent NAS stream omits torrent layer and tracks player buffer`() {
        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 600_000L, // 10%
            bufferedPositionMs = 900_000L, // 15%
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = false,
            isTorrentCompleted = false,
            torrentSnapshot = null
        )

        assertThat(result.playedFraction).isWithin(0.0001f).of(0.10f)
        assertThat(result.playerBufferFraction).isWithin(0.0001f).of(0.15f)
        assertThat(result.torrentDownloadedFraction).isNull()
    }

    @Test
    fun `cast player partial torrent derives cast buffer from HTTP delivery and torrent from tracker`() {
        // CastPlayer reports bufferedPosition == currentPosition, while HTTP server delivered 14%
        // and torrent verified contiguously up to 40%
        val snapshot = TorrentStreamProgressSnapshot(
            fileLength = fileLengthBytes,
            contiguousVerifiedEndByte = 800_000_000L, // 40%
            lastServedByteOffset = 280_000_000L,      // 14% delivered to Chromecast buffer
            isCompleted = false
        )

        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 600_000L, // 10%
            bufferedPositionMs = 600_000L, // Cast SDK does not report bufferedPosition
            durationMs = movieDurationMs,
            isCasting = true,
            isTorrentMedia = true,
            isTorrentCompleted = false,
            torrentSnapshot = snapshot
        )

        assertThat(result.playedFraction).isWithin(0.0001f).of(0.10f)
        assertThat(result.playerBufferFraction).isWithin(0.0001f).of(0.14f)
        assertThat(result.torrentDownloadedFraction).isWithin(0.0001f).of(0.40f)
    }

    @Test
    fun `cast player stall converges torrent and buffer directly onto played edge`() {
        // Chromecast played to 25% (500 MB), HTTP delivered 500 MB, torrent stalled at 500 MB
        val snapshot = TorrentStreamProgressSnapshot(
            fileLength = fileLengthBytes,
            contiguousVerifiedEndByte = 500_000_000L,
            lastServedByteOffset = 500_000_000L,
            isCompleted = false
        )

        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_500_000L, // 25%
            bufferedPositionMs = 1_500_000L,
            durationMs = movieDurationMs,
            isCasting = true,
            isTorrentMedia = true,
            isTorrentCompleted = false,
            torrentSnapshot = snapshot
        )

        assertThat(result.playedFraction).isWithin(0.0001f).of(0.25f)
        assertThat(result.playerBufferFraction).isWithin(0.0001f).of(0.25f)
        assertThat(result.torrentDownloadedFraction).isWithin(0.0001f).of(0.25f)
    }

    @Test
    fun `cast player completed torrent tracks local HTTP cast buffer and 100 percent torrent`() {
        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_200_000L, // 20%
            bufferedPositionMs = 1_200_000L,
            durationMs = movieDurationMs,
            isCasting = true,
            isTorrentMedia = true,
            isTorrentCompleted = true,
            torrentSnapshot = null,
            castServedByteOffset = 500_000_000L, // 25% delivered to Chromecast
            castMediaLengthBytes = fileLengthBytes
        )

        assertThat(result.playedFraction).isWithin(0.0001f).of(0.20f)
        assertThat(result.playerBufferFraction).isWithin(0.0001f).of(0.25f)
        assertThat(result.torrentDownloadedFraction).isEqualTo(1.0f)
    }

    @Test
    fun `cast player non-torrent NAS stream tracks remote HTTP buffer and hides torrent layer`() {
        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 600_000L, // 10%
            bufferedPositionMs = 600_000L,
            durationMs = movieDurationMs,
            isCasting = true,
            isTorrentMedia = false,
            isTorrentCompleted = false,
            torrentSnapshot = null,
            castServedByteOffset = 300_000_000L, // 15% delivered to Chromecast
            castMediaLengthBytes = fileLengthBytes
        )

        assertThat(result.playedFraction).isWithin(0.0001f).of(0.10f)
        assertThat(result.playerBufferFraction).isWithin(0.0001f).of(0.15f)
        assertThat(result.torrentDownloadedFraction).isNull()
    }

    @Test
    fun `monotonic invariants hold when duration is zero or buffered lags behind played`() {
        val zeroDur = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 5_000L,
            bufferedPositionMs = 10_000L,
            durationMs = 0L,
            isCasting = false,
            isTorrentMedia = true,
            isTorrentCompleted = false,
            torrentSnapshot = TorrentStreamProgressSnapshot(
                fileLength = fileLengthBytes,
                contiguousVerifiedEndByte = 400_000_000L,
                lastServedByteOffset = 0L,
                isCompleted = false,
                verifiedByteRanges = listOf(
                    VerifiedByteRange(0L, 400_000_000L),
                    VerifiedByteRange(1_960_000_000L, fileLengthBytes)
                )
            )
        )
        assertThat(zeroDur.playedFraction).isEqualTo(0f)
        assertThat(zeroDur.playerBufferFraction).isEqualTo(0f)
        assertThat(zeroDur.torrentDownloadedFraction).isNull()
        assertThat(zeroDur.verifiedRanges).isEmpty()

        // Even if ExoPlayer reports bufferedPosition < currentPosition transiently during seek
        val laggedBuffer = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 3_000_000L, // 50%
            bufferedPositionMs = 1_000_000L, // stale 16%
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = true,
            isTorrentCompleted = false,
            torrentSnapshot = TorrentStreamProgressSnapshot(
                fileLength = fileLengthBytes,
                contiguousVerifiedEndByte = 600_000_000L, // behind playhead
                lastServedByteOffset = 0L
            )
        )
        assertThat(laggedBuffer.playedFraction).isWithin(0.0001f).of(0.50f)
        assertThat(laggedBuffer.playerBufferFraction).isAtLeast(laggedBuffer.playedFraction)
        assertThat(laggedBuffer.torrentDownloadedFraction!!).isAtLeast(laggedBuffer.playerBufferFraction)
    }

    @Test
    fun `partial torrent maps non-contiguous verifiedByteRanges proportionally and omits when completed or non-torrent`() {
        val snapshot = TorrentStreamProgressSnapshot(
            fileLength = fileLengthBytes,
            contiguousVerifiedEndByte = 700_000_000L, // 35%
            lastServedByteOffset = 440_000_000L,      // 22% (CBR aligned)
            isCompleted = false,
            verifiedByteRanges = listOf(
                VerifiedByteRange(0L, 700_000_000L),              // 0.00..0.35 (contiguous head, excluded)
                VerifiedByteRange(1_200_000_000L, 1_400_000_000L), // 0.60..0.70
                VerifiedByteRange(1_960_000_000L, 2_100_000_000L)  // 0.98..1.00 (clamped)
            )
        )

        val active = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_200_000L,
            bufferedPositionMs = 1_320_000L,
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = true,
            isTorrentCompleted = false,
            torrentSnapshot = snapshot
        )

        assertThat(active.verifiedRanges).hasSize(2)
        assertThat(active.verifiedRanges[0].startFraction).isWithin(0.0001f).of(0.60f)
        assertThat(active.verifiedRanges[0].endFraction).isWithin(0.0001f).of(0.70f)
        assertThat(active.verifiedRanges[1].startFraction).isWithin(0.0001f).of(0.98f)
        assertThat(active.verifiedRanges[1].endFraction).isWithin(0.0001f).of(1.0f)

        val completed = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_200_000L,
            bufferedPositionMs = 1_320_000L,
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = true,
            isTorrentCompleted = true,
            torrentSnapshot = snapshot
        )
        assertThat(completed.verifiedRanges).isEmpty()

        val nonTorrent = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_200_000L,
            bufferedPositionMs = 1_320_000L,
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = false,
            isTorrentCompleted = false,
            torrentSnapshot = snapshot
        )
        assertThat(nonTorrent.verifiedRanges).isEmpty()
    }

    @Test
    fun `high-bitrate VBR stall excludes contiguous head from verifiedRanges so no amber overhang appears`() {
        // High-bitrate opening: at 22% duration ExoPlayer already read 28% of file bytes and swarm stalled
        val snapshot = TorrentStreamProgressSnapshot(
            fileLength = fileLengthBytes,
            contiguousVerifiedEndByte = 560_000_000L, // 28%
            lastServedByteOffset = 560_000_000L,      // 28% — stalled at read head
            isCompleted = false,
            verifiedByteRanges = listOf(
                VerifiedByteRange(0L, 560_000_000L),              // contiguous head (must be excluded)
                VerifiedByteRange(1_960_000_000L, fileLengthBytes) // tail
            )
        )

        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_200_000L, // 20%
            bufferedPositionMs = 1_320_000L, // 22%
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = true,
            isTorrentCompleted = false,
            torrentSnapshot = snapshot
        )

        assertThat(result.torrentDownloadedFraction).isWithin(0.0001f).of(0.22f)
        assertThat(result.verifiedRanges).hasSize(1)
        assertThat(result.verifiedRanges[0].startFraction).isGreaterThan(0.95f)
        assertThat(result.verifiedRanges[0].endFraction).isWithin(0.0001f).of(1.0f)
    }

    @Test
    fun `low-bitrate VBR projects non-contiguous verified islands strictly ahead of torrentDownloadedFraction`() {
        // Low-bitrate opening: at 22% duration ExoPlayer read only 16% of file bytes,
        // contiguous verification reaches 25%, gap at 25%..27%, rarest-first island at 27%..29%, tail at 98%..100%
        val snapshot = TorrentStreamProgressSnapshot(
            fileLength = fileLengthBytes,
            contiguousVerifiedEndByte = 500_000_000L, // 25%
            lastServedByteOffset = 320_000_000L,      // 16%
            isCompleted = false,
            verifiedByteRanges = listOf(
                VerifiedByteRange(0L, 500_000_000L),              // contiguous head
                VerifiedByteRange(540_000_000L, 580_000_000L),    // 27%..29% rarest-first island
                VerifiedByteRange(1_960_000_000L, fileLengthBytes) // 98%..100% tail
            )
        )

        val result = PlaybackBufferProgressCalculator.calculate(
            currentPositionMs = 1_200_000L, // 20%
            bufferedPositionMs = 1_320_000L, // 22%
            durationMs = movieDurationMs,
            isCasting = false,
            isTorrentMedia = true,
            isTorrentCompleted = false,
            torrentSnapshot = snapshot
        )

        assertThat(result.verifiedRanges).hasSize(2)
        // Island must stay strictly ahead of the cyan contiguous frontier (preserving the 25%..27% gap)
        assertThat(result.verifiedRanges[0].startFraction).isGreaterThan(result.torrentDownloadedFraction!!)
        assertThat(result.verifiedRanges[0].endFraction).isGreaterThan(result.verifiedRanges[0].startFraction)
        // Tail piece must still anchor cleanly to 1.0f
        assertThat(result.verifiedRanges[1].endFraction).isWithin(0.0001f).of(1.0f)
    }
}
