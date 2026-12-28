package com.martinrevert.latorrentola.service.streaming

import android.util.Log
import com.martinrevert.latorrentola.BuildConfig
import java.util.Locale

/**
 * Structured, low-frequency (0.5 Hz) telemetry emitted under logcat tag [TAG] so torrent
 * streaming state-machine behavior and ExoPlayer buffer health can be calibrated live via
 * `adb logcat -s TorrentStreamDiag:I` without touching hot I/O read paths.
 */
object TorrentStreamDiagnostics {

    const val TAG = "TorrentStreamDiag"

    fun isEnabled(): Boolean = BuildConfig.DEBUG || try {
        Log.isLoggable(TAG, Log.DEBUG)
    } catch (_: Throwable) {
        false
    }

    fun formatTorrentTick(
        infoHash: String,
        mode: StreamingDownloadMode,
        sequentialFlagEnabled: Boolean,
        speedBytesPerSec: Long,
        estimatedBitrateBytesPerSec: Long,
        numPeers: Int,
        numSeeds: Int,
        playheadByte: Long,
        fileLengthBytes: Long,
        playheadPiece: Int,
        lastPiece: Int,
        pieceLengthBytes: Int,
        contiguousAheadBytes: Long,
        nearVerified: Int,
        nearTotal: Int,
        mediumVerified: Int,
        mediumTotal: Int,
        gapsInNearPieces: Int,
        redundantBytes: Long,
        failedBytes: Long,
        totalProgressPercent: Int
    ): String {
        val shortHash = infoHash.take(8).lowercase(Locale.ROOT)
        val speedKBps = speedBytesPerSec / 1024L
        val estBitrateKBps = estimatedBitrateBytesPerSec / 1024L
        val playheadMb = playheadByte / (1024.0 * 1024.0)
        val fileMb = fileLengthBytes / (1024.0 * 1024.0)
        val contigMb = contiguousAheadBytes / (1024.0 * 1024.0)
        val contigSec = if (estimatedBitrateBytesPerSec > 0L) {
            contiguousAheadBytes / estimatedBitrateBytesPerSec
        } else {
            0L
        }
        val pieceKb = pieceLengthBytes / 1024
        val wasteKb = redundantBytes / 1024L
        val failedKb = failedBytes / 1024L
        return String.format(
            Locale.US,
            "TORRENT hash=%s mode=%s seq=%d speedKBps=%d estBitrateKBps=%d peers=%d seeds=%d " +
                "playheadMB=%.1f/%.1f piece=%d/%d pieceKB=%d contigMB=%.1f contigSec=%d " +
                "near=%d/%d med=%d/%d gaps=%d wasteKB=%d failedKB=%d totalPct=%d",
            shortHash,
            mode.name,
            if (sequentialFlagEnabled) 1 else 0,
            speedKBps,
            estBitrateKBps,
            numPeers,
            numSeeds,
            playheadMb,
            fileMb,
            playheadPiece,
            lastPiece,
            pieceKb,
            contigMb,
            contigSec,
            nearVerified,
            nearTotal,
            mediumVerified,
            mediumTotal,
            gapsInNearPieces,
            wasteKb,
            failedKb,
            totalProgressPercent.coerceIn(0, 100)
        )
    }

    fun formatPlayerTick(
        infoHash: String,
        event: String,
        playbackStateLabel: String,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
        exoBufferAheadMs: Long,
        rebufferCount: Int,
        rebufferTotalMs: Long
    ): String {
        val shortHash = infoHash.take(8).lowercase(Locale.ROOT)
        return String.format(
            Locale.US,
            "PLAYER hash=%s event=%s state=%s playing=%b posMs=%d durMs=%d exoBufMs=%d rebufCount=%d rebufTotalMs=%d",
            shortHash,
            event,
            playbackStateLabel,
            isPlaying,
            positionMs.coerceAtLeast(0L),
            durationMs.coerceAtLeast(0L),
            exoBufferAheadMs.coerceAtLeast(0L),
            rebufferCount.coerceAtLeast(0),
            rebufferTotalMs.coerceAtLeast(0L)
        )
    }

    fun logTorrentTick(message: String) {
        try {
            Log.i(TAG, message)
        } catch (_: Throwable) {
            // Safe no-op in pure JVM unit tests where android.util.Log is not mocked
        }
    }

    fun logPlayerTick(message: String) {
        try {
            Log.i(TAG, message)
        } catch (_: Throwable) {
            // Safe no-op in pure JVM unit tests where android.util.Log is not mocked
        }
    }
}
