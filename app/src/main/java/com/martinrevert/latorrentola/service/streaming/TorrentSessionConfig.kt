package com.martinrevert.latorrentola.service.streaming

import android.util.Log
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.swig.alert
import org.libtorrent4j.swig.alert_category_t
import org.libtorrent4j.swig.settings_pack
import java.io.File

/**
 * Builds optimized libtorrent session parameters and runtime settings based on device profile.
 *
 * Tuned for low-latency sequential streaming (ExoPlayer & Google Cast) while maintaining
 * strict Scudo allocator safety (`aio_threads = 1`, `hashing_threads = 0`) and the zero-seeding mandate.
 */
object TorrentSessionConfig {

    private const val TAG = "TorrentSessionConfig"
    private const val SESSION_STATE_FILENAME = "libtorrent_session_state.dat"

    /**
     * Returns `true` when libtorrent must use POSIX disk I/O (`pread`/`pwrite`) instead of `mmap_disk_io`.
     * On 32-bit Android processes (`armeabi-v7a`, e.g., Realtek RTD2851M Android TVs), mapping multi-GB
     * 4K torrent files via `mmap_disk_io` exhausts the 3 GB virtual address space and crashes Scudo with
     * `SIGABRT` (`scudo::dieOnMapUnmapError`). 64-bit processes keep `mmap_disk_io`.
     */
    fun shouldUsePosixDiskIO(is64Bit: Boolean): Boolean = !is64Bit

    fun resolveMaxQueuedDiskBytes(
        isTv: Boolean,
        isLowRam: Boolean,
        is64Bit: Boolean = true
    ): Int = when {
        isLowRam -> 4 * 1024 * 1024
        !is64Bit -> 6 * 1024 * 1024
        isTv -> 8 * 1024 * 1024
        else -> 4 * 1024 * 1024
    }

    fun resolveOutRequestQueueLimit(is64Bit: Boolean = true): Int =
        if (is64Bit) 1500 else 500

    fun resolveInRequestQueueLimit(is64Bit: Boolean = true): Int =
        if (is64Bit) 2000 else 800

    fun resolveConnectionsLimit(
        isTv: Boolean,
        isLowRam: Boolean,
        is64Bit: Boolean = true
    ): Int = when {
        !is64Bit -> 45
        isTv || isLowRam -> 100
        else -> 180
    }

    /**
     * Builds a high-throughput [SessionParams] instance optionally restored from persisted DHT/session state.
     *
     * @param isTv Whether the device is an Android TV / Google TV device.
     * @param isLowRam Whether the device reports low RAM via ActivityManager.
     * @param sessionStateFile Optional file containing persisted bencoded libtorrent session state (DHT nodes).
     * @param is64Bit Whether the current Android process is 64-bit (`Process.is64Bit()`).
     */
    fun buildSessionParams(
        isTv: Boolean,
        isLowRam: Boolean = false,
        sessionStateFile: File? = null,
        is64Bit: Boolean = true
    ): SessionParams {
        val pack = SettingsPack()

        // 1. Threading & hashing limits (leave disk queue to dynamic mmap allocation)
        // CRITICAL FOR ANDROID SCUDO ALLOCATOR:
        // The bundled OpenSSL 3.x inside libtorrent4j 2.1.0-39 (arm64-v8a) decrements EVP_MD refcounts
        // non-atomically (ldr/subs/str at crypto/evp/evp_lib.c:858). Running both m_generic_threads
        // (aio_threads >= 1) and m_hash_threads (hashing_threads >= 1) races in openssl_hasher::~openssl_hasher()
        // and triggers "Scudo ERROR: invalid chunk state" SIGABRT crashes (reproduced on Galaxy Z Fold4).
        // Setting hashing_threads = 0 routes piece hashing onto the single aio_threads worker (1 thread total).
        val aioThreads = 1
        val hashingThreads = 0
        pack.setInteger(settings_pack.int_types.aio_threads.swigValue(), aioThreads)
        pack.setInteger(settings_pack.int_types.hashing_threads.swigValue(), hashingThreads)

        // 2. Peer connections & unchoking limits: optimized for fast streaming and swarm reciprocity
        // Cap 32-bit ARM TVs to 45 active peers so CPU/RAM/swap stay free for FUSE/USB I/O and decoding.
        val connections = resolveConnectionsLimit(isTv = isTv, isLowRam = isLowRam, is64Bit = is64Bit)
        val maxPeers = when {
            !is64Bit -> 120
            isTv || isLowRam -> 250
            else -> 500
        }
        val unchokeSlots = if (isTv || isLowRam) 8 else 12
        val connectionSpeed = if (isTv || isLowRam) 25 else 50
        pack.connectionsLimit(connections)
        pack.setInteger(settings_pack.int_types.max_peerlist_size.swigValue(), maxPeers)
        pack.setInteger(settings_pack.int_types.unchoke_slots_limit.swigValue(), unchokeSlots)
        pack.setInteger(settings_pack.int_types.connection_speed.swigValue(), connectionSpeed)
        pack.setInteger(settings_pack.int_types.torrent_connect_boost.swigValue(), 40)

        // 3. Transport & parallel tracker discovery:
        // Prefer TCP in mixed-mode algorithm so uTP LEDBAT delay-based congestion control does not
        // self-throttle TCP peers on Wi-Fi jitter. Announce to all tracker tiers and trackers in parallel.
        pack.setBoolean(settings_pack.bool_types.enable_outgoing_tcp.swigValue(), true)
        pack.setBoolean(settings_pack.bool_types.enable_incoming_tcp.swigValue(), true)
        pack.setBoolean(settings_pack.bool_types.announce_to_all_tiers.swigValue(), true)
        pack.setBoolean(settings_pack.bool_types.announce_to_all_trackers.swigValue(), true)
        pack.setBoolean(settings_pack.bool_types.smooth_connects.swigValue(), false)
        pack.setInteger(
            settings_pack.int_types.mixed_mode_algorithm.swigValue(),
            settings_pack.bandwidth_mixed_algo_t.prefer_tcp.swigValue()
        )

        // 4. High-bandwidth request pipelining & anti-head-of-line-blocking timeouts:
        // Allow deep 16 KB block pipelines on 64-bit connections; bound queue depth on 32-bit ARM
        // to avoid native Scudo virtual-address-space spikes during 4K streaming.
        pack.setInteger(settings_pack.int_types.max_out_request_queue.swigValue(), resolveOutRequestQueueLimit(is64Bit))
        pack.setInteger(settings_pack.int_types.max_allowed_in_request_queue.swigValue(), resolveInRequestQueueLimit(is64Bit))
        pack.setInteger(settings_pack.int_types.request_timeout.swigValue(), 6)
        pack.setInteger(settings_pack.int_types.piece_timeout.swigValue(), 6)
        pack.setInteger(settings_pack.int_types.peer_connect_timeout.swigValue(), 7)
        pack.setInteger(settings_pack.int_types.inactivity_timeout.swigValue(), 60)
        pack.setInteger(settings_pack.int_types.whole_pieces_threshold.swigValue(), 15)
        pack.setBoolean(settings_pack.bool_types.prioritize_partial_pieces.swigValue(), true)

        // 5. ZERO SEEDING MANDATE: never seed in background once complete
        pack.activeSeeds(0)
        pack.uploadRateLimit(0)
        pack.downloadRateLimit(0)

        // 6. Memory & socket buffer watermarks for gigabit/Wi-Fi 6 throughput
        // On 64-bit Android TV, allow an 8 MB disk write queue (6 MB on 32-bit ARM, 4 MB on low-RAM)
        // to absorb write stalls without exhausting 32-bit Scudo mmap address space.
        val maxWatermark = resolveMaxQueuedDiskBytes(
            isTv = isTv,
            isLowRam = isLowRam,
            is64Bit = is64Bit
        )
        pack.setInteger(settings_pack.int_types.send_buffer_low_watermark.swigValue(), 64 * 1024)
        pack.setInteger(settings_pack.int_types.send_buffer_watermark.swigValue(), 1024 * 1024)
        pack.setInteger(settings_pack.int_types.send_buffer_watermark_factor.swigValue(), 150)
        pack.setInteger(settings_pack.int_types.max_queued_disk_bytes.swigValue(), maxWatermark)
        if (!is64Bit) {
            pack.setInteger(settings_pack.int_types.file_pool_size.swigValue(), 16)
        }

        // 7. Optimized alert mask
        val mask = createOptimizedAlertMask()
        pack.setInteger(settings_pack.int_types.alert_mask.swigValue(), mask.to_int())

        val usePosixDiskIo = shouldUsePosixDiskIO(is64Bit)
        // On 64-bit Android, keep native mmap_disk_io (multi-threaded and OS page-cache coherent).
        // On 32-bit Android (armeabi-v7a), switch to POSIX disk I/O so multi-GB 4K torrents cannot
        // exhaust the 3 GB virtual address space and abort in scudo::dieOnMapUnmapError.
        val params = if (sessionStateFile != null && sessionStateFile.isFile && sessionStateFile.length() in 1..65536) {
            try {
                SessionParams(sessionStateFile).also { it.setSettings(pack) }
            } catch (e: Exception) {
                Log.w(TAG, "Ignoring unreadable session state file, starting fresh DHT state: ${e.message}")
                SessionParams(pack)
            }
        } else {
            SessionParams(pack)
        }
        if (usePosixDiskIo) {
            params.setPosixDiskIO()
        }
        return params
    }

    /**
     * Resolves the file used to persist warm DHT routing table and session state across runs.
     */
    fun resolveSessionStateFile(filesDir: File): File = File(filesDir, SESSION_STATE_FILENAME)

    /**
     * Saves the current libtorrent session state (including DHT routing table nodes) to disk.
     */
    fun saveSessionState(manager: SessionManager, sessionStateFile: File) {
        try {
            val stateBytes = manager.saveState()
            if (stateBytes != null && stateBytes.isNotEmpty()) {
                sessionStateFile.writeBytes(stateBytes)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to persist libtorrent session state: ${e.message}")
        }
    }

    fun createOptimizedAlertMask(): alert_category_t {
        // Listen for status, piece_progress (required for PieceFinishedAlert), error, and storage alerts.
        // NEVER enable all_categories or block_progress_notification, which emit hundreds of thousands of
        // block_finished_alert instances that exhaust and corrupt native JNI memory in Scudo.
        return alert.status_notification
            .or_(alert.piece_progress_notification)
            .or_(alert.error_notification)
            .or_(alert.storage_notification)
    }

    /**
     * Applies the optimized alert mask and unchoked upload settings to a running session.
     *
     * CRITICAL: `SessionManager.start(SessionParams)` in libtorrent4j internally overwrites `alert_mask`
     * to `alert.all_categories` before starting the native session. This method MUST be invoked
     * immediately after `manager.start(sessionParams)` to restore the Scudo-safe alert mask.
     */
    fun applyRuntimeOptimizations(
        manager: SessionManager,
        isPlaybackActive: Boolean,
        isTv: Boolean
    ) {
        val pack = SettingsPack()
        val mask = createOptimizedAlertMask()
        pack.setInteger(settings_pack.int_types.alert_mask.swigValue(), mask.to_int())

        // NEVER choke upload to 50KB/s: BitTorrent reciprocity chokes downloads if uploads stall!
        // Keep uploads unthrottled (0) so peers rapidly return pieces for streaming.
        pack.uploadRateLimit(0)
        pack.downloadRateLimit(0)
        pack.activeSeeds(0)
        manager.applySettings(pack)
    }
}
