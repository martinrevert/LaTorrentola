package com.martinrevert.latorrentola.service.streaming

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class TorrentStreamDiagnosticsTest {

    @Test
    fun `formatTorrentTick emits structured single-line metrics for adb logcat calibration`() {
        val mb = 1024L * 1024L
        val line = TorrentStreamDiagnostics.formatTorrentTick(
            infoHash = "ABCDEF1234567890ABCDEF1234567890ABCDEF12",
            mode = StreamingDownloadMode.HYBRID_PROTECTED,
            sequentialFlagEnabled = false,
            speedBytesPerSec = 1900L * 1024L,
            estimatedBitrateBytesPerSec = 2000L * 1024L,
            numPeers = 14,
            numSeeds = 5,
            playheadByte = 128L * mb,
            fileLengthBytes = 14L * 1024L * mb,
            playheadPiece = 32,
            lastPiece = 3583,
            pieceLengthBytes = 4 * 1024 * 1024,
            contiguousAheadBytes = 60L * mb,
            nearVerified = 12,
            nearTotal = 16,
            mediumVerified = 10,
            mediumTotal = 32,
            gapsInNearPieces = 4,
            redundantBytes = 512L * 1024L,
            failedBytes = 0L,
            totalProgressPercent = 4
        )

        assertThat(line).contains("TORRENT hash=abcdef12")
        assertThat(line).contains("mode=HYBRID_PROTECTED seq=0")
        assertThat(line).contains("speedKBps=1900 estBitrateKBps=2000")
        assertThat(line).contains("peers=14 seeds=5")
        assertThat(line).contains("piece=32/3583 pieceKB=4096")
        assertThat(line).contains("contigMB=60.0 contigSec=30")
        assertThat(line).contains("near=12/16 med=10/32 gaps=4")
        assertThat(line).contains("wasteKB=512 failedKB=0 totalPct=4")
    }

    @Test
    fun `formatPlayerTick emits structured ExoPlayer buffer and rebuffer metrics`() {
        val line = TorrentStreamDiagnostics.formatPlayerTick(
            infoHash = "ABCDEF1234567890ABCDEF1234567890ABCDEF12",
            event = "STATE",
            playbackStateLabel = "BUFFERING",
            isPlaying = false,
            positionMs = 600_000L,
            durationMs = 7_200_000L,
            exoBufferAheadMs = 1_200L,
            rebufferCount = 2,
            rebufferTotalMs = 4_500L
        )

        assertThat(line).isEqualTo(
            "PLAYER hash=abcdef12 event=STATE state=BUFFERING playing=false posMs=600000 durMs=7200000 exoBufMs=1200 rebufCount=2 rebufTotalMs=4500"
        )
    }

    @Test
    fun `isEnabled returns safely on host JVM`() {
        // BuildConfig.DEBUG is true in debug unit tests; verifies Log.isLoggable never throws on host JVM.
        val enabled = TorrentStreamDiagnostics.isEnabled()
        assertThat(enabled).isTrue()
    }
}
