package com.martinrevert.latorrentola.service

import android.app.ActivityManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.martinrevert.latorrentola.MainActivity
import com.martinrevert.latorrentola.utils.AppLogger
import com.martinrevert.latorrentola.R
import com.martinrevert.latorrentola.database.TorrentDownloadDao
import com.martinrevert.latorrentola.network.UserLibraryRepository
import com.martinrevert.latorrentola.network.PublicTrackersRepository
import com.martinrevert.latorrentola.ui.player.LocalPlayerActivity
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.utils.MediaIdHelper
import com.martinrevert.latorrentola.utils.TorrentLaunchHelper
import dagger.hilt.android.AndroidEntryPoint
import com.martinrevert.latorrentola.utils.mediaMimeType
import org.libtorrent4j.PieceIndexBitfield
import org.libtorrent4j.Priority
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentStatus
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.libtorrent4j.SessionManager
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentFlags
import java.io.File
import java.util.Locale
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import com.martinrevert.latorrentola.service.streaming.PlayerStreamingConfig
import com.martinrevert.latorrentola.service.streaming.StreamingDownloadMode
import com.martinrevert.latorrentola.service.streaming.StreamingPiecePlanner
import com.martinrevert.latorrentola.service.streaming.StreamingPlan
import com.martinrevert.latorrentola.service.streaming.TorrentSessionConfig
import com.martinrevert.latorrentola.service.streaming.TorrentStreamDiagnostics
import com.martinrevert.latorrentola.service.streaming.VerifiedPieceTracker
import com.martinrevert.latorrentola.service.storage.TorrentStorageResolver
import com.martinrevert.latorrentola.utils.isTvDevice
import org.libtorrent4j.AlertListener
import org.libtorrent4j.alerts.Alert
import org.libtorrent4j.alerts.PieceFinishedAlert
import org.libtorrent4j.alerts.TorrentErrorAlert
import org.libtorrent4j.alerts.TorrentFinishedAlert

/** Real-time buffer and download state emitted to in-app visual progress indicators. */
data class TorrentBufferState(
    val infoHash: String,
    val title: String,
    val state: String,
    val readyProgress: Float,
    val totalProgress: Float,
    val downloadSpeedBytes: Long,
    val numSeeds: Int,
    val numPeers: Int,
    val errorMessage: String? = null
)

/**
 * Safely queries whether a piece bit is set in [PieceIndexBitfield], protecting against
 * uninitialized/empty bitfield native pointer dereferences (SIGSEGV fault addr 0x4) and out-of-bounds indices.
 */
private fun PieceIndexBitfield?.hasPiece(p: Int): Boolean {
    if (this == null) return false
    val empty = try { isEmpty } catch (_: Throwable) { true }
    if (empty) return false
    val s = try { size() } catch (_: Throwable) { 0 }
    if (p !in 0 until s) return false
    return try {
        getBit(p)
    } catch (_: Throwable) {
        false
    }
}

/**
 * Downloads torrents in a background service and only serves byte ranges covered by verified
 * libtorrent pieces; app-managed completed files are retained until the user deletes them.
 */
@AndroidEntryPoint
class TorrentDownloadService : Service() {

    /** Persists app-local transfer jobs and progress. */
    @Inject
    lateinit var torrentDownloadDao: TorrentDownloadDao

    /** Repository managing user favorites, downloads, and watch history sync. */
    @Inject
    lateinit var userLibraryRepository: UserLibraryRepository

    /** Repository managing live public BitTorrent trackers. */
    @Inject
    lateinit var publicTrackersRepository: PublicTrackersRepository

    /** TMDB repository for external metadata lookups. */
    @Inject
    lateinit var tmdbRepository: com.martinrevert.latorrentola.network.TmdbRepository

    /** Background work scope owned by this service instance. */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Native libtorrent session used while the foreground transfer is active. */
    private var sessionManager: SessionManager?
        get() = _sessionManager
        set(value) { _sessionManager = value }

    /** Serializes ownership changes so native session shutdown occurs exactly once. */
    private val sessionLock = _sessionLock

    /** Synchronizes requests submitted from the service's main-thread callbacks. */
    private val queueLock = Any()

    /** Pending transfers processed one at a time by the native session. */
    private val downloadQueue = ArrayDeque<DownloadRequest>()

    /** Verified-range endpoints kept alive for active playback and Cast sessions. */
    private val streamServers = _streamServers

    /** Player intents for ready transfers and jobs awaiting their startup buffer. */
    private val readyPlayerIntents = _readyPlayerIntents

    /** Jobs whose player should open as soon as their startup buffer is verified. */
    private val openWhenReadyHashes = _openWhenReadyHashes

    /** Active transfers requested for deletion and awaiting native-session shutdown. */
    private val deletedActiveHashes = ConcurrentHashMap.newKeySet<String>()

    /** Number of asynchronously started service commands not yet finished initializing or queueing. */
    private val pendingAsyncCommands = AtomicInteger(0)

    /** Whether a worker currently owns the transfer queue. */
    @Volatile
    private var workerStarted = false

    private fun canStopSelf(): Boolean {
        return pendingAsyncCommands.get() == 0 &&
            !workerStarted &&
            streamServers.isEmpty() &&
            synchronized(queueLock) { downloadQueue.isEmpty() && activeInfoHash == null } &&
            openWhenReadyHashes.isEmpty()
    }

    @VisibleForTesting
    internal fun requestStopSelf(startId: Int) {
        stopSelf(startId)
    }

    private suspend fun stopSelfIfIdle(startId: Int = latestStartId) {
        if (canStopSelf()) {
            withContext(Dispatchers.Main.immediate) {
                if (canStopSelf()) {
                    requestStopSelf(startId)
                }
            }
        }
    }

    /** Most recently delivered service start identifier for safe shutdown. */
    @Volatile
    private var latestStartId = 0
    /** Hash of the currently active torrent, if one is downloading. */
    @Volatile
    private var activeInfoHash: String? = null
    /** Active request of the currently downloading torrent. */
    @Volatile
    private var activeRequest: DownloadRequest? = null
    /** Hash of a transfer paused from the download manager. */
    @Volatile
    private var pausedInfoHash: String? = null

    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    private fun acquireLocks() {
        try {
            if (wakeLock == null) {
                val powerManager = getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
                wakeLock = powerManager.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "LaTorrentola:TorrentWakeLock").apply {
                    setReferenceCounted(false)
                    acquire(24 * 60 * 60 * 1000L)
                }
            }
            if (wifiLock == null) {
                val wifiManager = applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                wifiLock = @Suppress("DEPRECATION") if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    wifiManager.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "LaTorrentola:TorrentWifiLock")
                } else {
                    wifiManager.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "LaTorrentola:TorrentWifiLock")
                }.apply {
                    setReferenceCounted(false)
                    acquire()
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error acquiring WakeLock/WifiLock", e)
        }
    }

    private fun releaseLocks() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {}
        wakeLock = null

        try {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        } catch (_: Exception) {}
        wifiLock = null
    }

    /** Initializes locks and background workers. */
    override fun onCreate() {
        super.onCreate()
        acquireLocks()
        pendingAsyncCommands.incrementAndGet()
        serviceScope.launch {
            try {
                torrentDownloadDao.getRecoverable().forEach { stored ->
                    val hash = parseHexInfoHash(stored.magnetUri) ?: return@forEach
                    synchronized(queueLock) {
                        if (downloadQueue.none { it.infoHash == hash } && hash != activeInfoHash) {
                            downloadQueue.addLast(
                                DownloadRequest(
                                    infoHash = hash,
                                    magnetUri = stored.magnetUri,
                                    title = stored.title,
                                    castWhenReady = stored.castWhenReady,
                                    seriesId = stored.seriesId ?: 0,
                                    seasonNumber = stored.seasonNumber ?: 0,
                                    episodeNumber = stored.episodeNumber ?: 0,
                                    movieId = stored.movieId ?: 0,
                                    imdbId = stored.imdbId,
                                    posterUrl = stored.posterUrl
                                )
                            )
                        }
                    }
                }
                if (synchronized(queueLock) { downloadQueue.isNotEmpty() }) {
                    startQueueWorker(getString(R.string.torrent_download_title))
                }
            } finally {
                pendingAsyncCommands.decrementAndGet()
                if (isActive) stopSelfIfIdle()
            }
        }
    }

    /**
     * Starts a local torrent transfer and opens playback as soon as its startup buffer verifies.
     *
     * @param intent Explicit service request containing action, magnet URI, and title.
     * @param flags Android service start flags.
     * @param startId Identifier for this start request.
     * @return Redelivery policy for the active transfer.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_PAUSE_ALL) {
            pendingAsyncCommands.incrementAndGet()
            serviceScope.launch {
                try {
                    preemptActiveTransfersAndPlayback(null, null)
                } finally {
                    pendingAsyncCommands.decrementAndGet()
                    if (isActive) stopSelfIfIdle(startId)
                }
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_PLAY_STREAM) {
            val infoHash = intent.getStringExtra(EXTRA_INFO_HASH).orEmpty().trim().lowercase(Locale.ROOT)
            if (infoHash.isBlank()) {
                if (canStopSelf()) requestStopSelf(startId)
                return START_NOT_STICKY
            }
            val castWhenReady = intent.getBooleanExtra(EXTRA_CAST_WHEN_READY, false)
            val posterUrl = intent.getStringExtra(EXTRA_POSTER_URL)
            val incomingSeriesId = intent.getIntExtra(EXTRA_SERIES_ID, 0)
            val incomingSeasonNumber = intent.getIntExtra(EXTRA_SEASON_NUMBER, 0)
            val incomingEpisodeNumber = intent.getIntExtra(EXTRA_EPISODE_NUMBER, 0)
            val incomingMovieId = intent.getIntExtra(EXTRA_MOVIE_ID, 0)
            val incomingImdbId = intent.getStringExtra(EXTRA_IMDB_ID)
            val incomingNextEpisodeInfo = intent.getStringArrayListExtra(EXTRA_NEXT_EPISODE_INFO)
            val readyIntent = readyPlayerIntents[infoHash]
            if (readyIntent != null) {
                intent.extras?.let { readyIntent.putExtras(it) }
                readyIntent.putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, castWhenReady)
                if (!posterUrl.isNullOrBlank()) {
                    readyIntent.putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, posterUrl)
                }
                if (intent.hasExtra(EXTRA_SERIES_ID)) {
                    readyIntent.putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, incomingSeriesId)
                }
                if (intent.hasExtra(EXTRA_SEASON_NUMBER)) {
                    readyIntent.putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, incomingSeasonNumber)
                }
                if (intent.hasExtra(EXTRA_EPISODE_NUMBER)) {
                    readyIntent.putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, incomingEpisodeNumber)
                }
                if (intent.hasExtra(EXTRA_MOVIE_ID)) {
                    readyIntent.putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, incomingMovieId)
                }
                if (intent.hasExtra(EXTRA_IMDB_ID)) {
                    readyIntent.putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, incomingImdbId)
                }
                if (!incomingNextEpisodeInfo.isNullOrEmpty()) {
                    readyIntent.putStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO, incomingNextEpisodeInfo)
                }
            }
            pendingAsyncCommands.incrementAndGet()
            serviceScope.launch {
                try {
                    preemptActiveTransfersAndPlayback(infoHash, null)
                    openReadyPlayer(
                        infoHash = infoHash,
                        castWhenReady = castWhenReady,
                        incomingImdbId = incomingImdbId,
                        incomingNextEpisodeInfo = incomingNextEpisodeInfo,
                        incomingSeriesId = incomingSeriesId,
                        incomingSeasonNumber = incomingSeasonNumber,
                        incomingEpisodeNumber = incomingEpisodeNumber,
                        incomingMovieId = incomingMovieId,
                        incomingPosterUrl = posterUrl
                    )
                } finally {
                    pendingAsyncCommands.decrementAndGet()
                    if (isActive) stopSelfIfIdle(startId)
                }
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_STOP_STREAM) {
            val infoHash = intent.getStringExtra(EXTRA_INFO_HASH).orEmpty()
            val normalizedHash = infoHash.lowercase(Locale.ROOT)
            removeAndStopStreamServer(infoHash)
            readyPlayerIntents.remove(normalizedHash)
            readyPlayerIntents.remove(infoHash)
            clearPendingReadyStreamIntentForHash(infoHash)
            if (!activeInfoHash.equals(infoHash, ignoreCase = true)) {
                _streamProgressSources.remove(normalizedHash)
            }
            if (canStopSelf()) {
                requestStopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_PAUSE || intent?.action == ACTION_RESUME) {
            val requestedHash = intent.getStringExtra(EXTRA_INFO_HASH).orEmpty().trim().lowercase(Locale.ROOT)
            if (requestedHash.isNotBlank()) {
                val shouldPause = intent.action == ACTION_PAUSE
                if (shouldPause) {
                    val wasActive = synchronized(queueLock) {
                        if (activeInfoHash == requestedHash) {
                            pausedInfoHash = requestedHash
                            true
                        } else {
                            downloadQueue.removeAll { it.infoHash == requestedHash }
                            false
                        }
                    }
                    pendingAsyncCommands.incrementAndGet()
                    serviceScope.launch(Dispatchers.IO) {
                        try {
                            if (wasActive) {
                                synchronized(sessionLock) {
                                    sessionManager
                                        ?.find(Sha1Hash.parseHex(requestedHash))
                                        ?.takeIf { it.isValid }
                                        ?.pause()
                                }
                            }
                            readyPlayerIntents.remove(requestedHash)
                            openWhenReadyHashes.remove(requestedHash)
                            clearPendingReadyStreamIntentForHash(requestedHash)
                            removeAndStopStreamServer(requestedHash)
                            val existingDownload = torrentDownloadDao.get(requestedHash)
                            if (existingDownload?.state != STATE_COMPLETED &&
                                existingDownload?.state != STATE_FAILED
                            ) {
                                updateDownloadState(requestedHash, STATE_PAUSED)
                                if (_activeBufferState.value?.infoHash.equals(requestedHash, ignoreCase = true)) {
                                    _activeBufferState.value = _activeBufferState.value?.copy(
                                        state = STATE_PAUSED,
                                        downloadSpeedBytes = 0L
                                    )
                                }
                            }
                        } finally {
                            pendingAsyncCommands.decrementAndGet()
                            if (!wasActive && isActive) {
                                stopSelfIfIdle(startId)
                            }
                        }
                    }
                } else {
                    val autoOpenPlayer = intent.getBooleanExtra(EXTRA_AUTO_OPEN_PLAYER, false)
                    val castWhenReadyOverride = if (intent.hasExtra(EXTRA_CAST_WHEN_READY)) {
                        intent.getBooleanExtra(EXTRA_CAST_WHEN_READY, false)
                    } else {
                        null
                    }
                    pendingAsyncCommands.incrementAndGet()
                    serviceScope.launch(Dispatchers.IO) {
                        try {
                            clearFailureReason(requestedHash)
                            _deletingHashes.remove(requestedHash)
                            deletedActiveHashes.remove(requestedHash)
                            val stored = torrentDownloadDao.get(requestedHash) ?: return@launch
                            val effectiveCast = castWhenReadyOverride ?: stored.castWhenReady
                            if (requestedHash == activeInfoHash && pausedInfoHash != requestedHash) {
                                if (autoOpenPlayer) {
                                    openWhenReadyHashes.add(requestedHash)
                                } else {
                                    openWhenReadyHashes.remove(requestedHash)
                                }
                                activeRequest?.castWhenReady = effectiveCast
                                synchronized(sessionLock) {
                                    sessionManager
                                        ?.find(Sha1Hash.parseHex(requestedHash))
                                        ?.takeIf { it.isValid }
                                        ?.resume()
                                }
                                return@launch
                            }
                            preemptActiveTransfersAndPlayback(requestedHash, stored.title)
                            if (autoOpenPlayer && (stored.state == STATE_READY || stored.state == STATE_COMPLETED)) {
                                openReadyPlayer(requestedHash, effectiveCast)
                                return@launch
                            }
                            if (stored.state != STATE_COMPLETED &&
                                !TorrentLaunchHelper.hasEnoughStorage(this@TorrentDownloadService)
                            ) {
                                val reason = getString(R.string.torrent_error_storage_full)
                                recordFailureReason(requestedHash, reason)
                                openWhenReadyHashes.remove(requestedHash)
                                updateDownloadState(requestedHash, STATE_FAILED)
                                updateBufferState(
                                    TorrentBufferState(
                                        infoHash = requestedHash,
                                        title = stored.title,
                                        state = STATE_FAILED,
                                        readyProgress = 0f,
                                        totalProgress = (stored.progressPercent.coerceIn(0, 100)) / 100f,
                                        downloadSpeedBytes = 0L,
                                        numSeeds = 0,
                                        numPeers = 0,
                                        errorMessage = reason
                                    )
                                )
                                return@launch
                            }
                            if (autoOpenPlayer) {
                                openWhenReadyHashes.add(requestedHash)
                            } else {
                                openWhenReadyHashes.remove(requestedHash)
                            }
                            val hasPartialFileOnDisk = stored.mediaPath?.let(::File)?.let { it.isFile && it.length() > 0L } == true
                            val initialResumeState = if (hasPartialFileOnDisk) STATE_CHECKING else STATE_QUEUED
                            val resumed = stored.copy(
                                state = initialResumeState,
                                castWhenReady = effectiveCast,
                                updatedAtMillis = System.currentTimeMillis()
                            )
                            torrentDownloadDao.upsert(resumed)
                            updateBufferState(
                                TorrentBufferState(
                                    infoHash = requestedHash,
                                    title = resumed.title,
                                    state = initialResumeState,
                                    readyProgress = 0.05f,
                                    totalProgress = (resumed.progressPercent.coerceIn(0, 100)) / 100f,
                                    downloadSpeedBytes = 0L,
                                    numSeeds = 0,
                                    numPeers = 0
                                )
                            )
                            val (resumePos, dur) = resolveResumeProgress(resumed)
                            synchronized(queueLock) {
                                if (downloadQueue.none { it.infoHash == requestedHash }) {
                                    downloadQueue.addFirst(
                                        DownloadRequest(
                                            resumed.infoHash,
                                            resumed.magnetUri,
                                            resumed.title,
                                            effectiveCast,
                                            seriesId = resumed.seriesId ?: 0,
                                            seasonNumber = resumed.seasonNumber ?: 0,
                                            episodeNumber = resumed.episodeNumber ?: 0,
                                            movieId = resumed.movieId ?: 0,
                                            imdbId = resumed.imdbId,
                                            resumePositionMs = resumePos,
                                            durationMs = dur,
                                            posterUrl = resumed.posterUrl
                                        )
                                    )
                                }
                            }
                            startQueueWorker(resumed.title)
                        } finally {
                            pendingAsyncCommands.decrementAndGet()
                            if (isActive) stopSelfIfIdle(startId)
                        }
                    }
                }
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_STORAGE_UNMOUNTED) {
            Log.w(TAG, "Storage volume unmounted or ejected. Pausing active transfers.")
            val activeHash = synchronized(queueLock) { activeInfoHash }
            if (activeHash != null) {
                pausedInfoHash = activeHash
                pendingAsyncCommands.incrementAndGet()
                serviceScope.launch(Dispatchers.IO) {
                    try {
                        synchronized(sessionLock) {
                            sessionManager
                                ?.find(Sha1Hash.parseHex(activeHash))
                                ?.takeIf { it.isValid }
                                ?.pause()
                        }
                        updateDownloadState(activeHash, STATE_PAUSED)
                        val activeTitle = activeRequest?.title ?: getString(R.string.torrent_download_title)
                        updateBufferState(
                            TorrentBufferState(
                                infoHash = activeHash,
                                title = activeTitle,
                                state = STATE_PAUSED,
                                readyProgress = 0f,
                                totalProgress = 0f,
                                downloadSpeedBytes = 0L,
                                numSeeds = 0,
                                numPeers = 0
                            )
                        )
                    } finally {
                        pendingAsyncCommands.decrementAndGet()
                    }
                }
            }
            return START_STICKY
        }
        if (intent?.action == ACTION_DELETE) {
            val requestedHash = intent.getStringExtra(EXTRA_INFO_HASH).orEmpty().trim().lowercase(Locale.ROOT)
            if (requestedHash.isNotBlank()) {
                _deletingHashes.add(requestedHash)
                pendingAsyncCommands.incrementAndGet()
                serviceScope.launch(Dispatchers.IO) {
                    var wasActive = false
                    try {
                        wasActive = synchronized(queueLock) {
                            if (activeInfoHash == requestedHash) {
                                deletedActiveHashes.add(requestedHash)
                                activeInfoHash = null
                                true
                            } else {
                                downloadQueue.removeAll { it.infoHash == requestedHash }
                                false
                            }
                        }
                        clearFailureReason(requestedHash)
                        if (_activeBufferState.value?.infoHash.equals(requestedHash, ignoreCase = true)) {
                            _activeBufferState.value = null
                        }
                        try {
                            PlaybackService.stopPlayback(this@TorrentDownloadService, onlyInfoHash = requestedHash)
                            LocalPlayerActivity.finishBackgroundPlayer(onlyInfoHash = requestedHash)
                        } catch (e: Exception) {
                            Log.w(TAG, "Error stopping playback during delete", e)
                        }
                        removeAndStopStreamServer(requestedHash)
                        _streamProgressSources.remove(requestedHash)
                        readyPlayerIntents.remove(requestedHash)
                        openWhenReadyHashes.remove(requestedHash)
                        clearPendingReadyStreamIntentForHash(requestedHash)
                        // Delete Room row immediately before acquiring sessionLock so UI removes the card
                        // on the first tap even while libtorrent is busy hashing in CHECKING_FILES.
                        // _deletingHashes / deletedActiveHashes prevent updateDownloadRecord from reviving it.
                        torrentDownloadDao.delete(requestedHash)
                        if (wasActive) {
                            synchronized(sessionLock) {
                                sessionManager?.let { manager ->
                                    manager.find(Sha1Hash.parseHex(requestedHash))?.let(manager::remove)
                                }
                            }
                            TorrentStorageResolver.findTorrentDirectory(this@TorrentDownloadService, requestedHash)?.deleteRecursively()
                            File(filesDir, "$TORRENT_DIRECTORY/$requestedHash").deleteRecursively()
                            torrentDownloadDao.delete(requestedHash)
                        } else {
                            TorrentStorageResolver.findTorrentDirectory(this@TorrentDownloadService, requestedHash)?.deleteRecursively()
                            File(filesDir, "$TORRENT_DIRECTORY/$requestedHash").deleteRecursively()
                            torrentDownloadDao.delete(requestedHash)
                            _deletingHashes.remove(requestedHash)
                        }
                    } finally {
                        if (!wasActive) {
                            _deletingHashes.remove(requestedHash)
                        }
                        pendingAsyncCommands.decrementAndGet()
                        if (!wasActive && isActive) {
                            stopSelfIfIdle(startId)
                        }
                    }
                }
            }
            return START_STICKY
        }
        if (intent?.action != ACTION_DOWNLOAD) {
            if (canStopSelf()) requestStopSelf(startId)
            return START_NOT_STICKY
        }
        var seriesId = intent.getIntExtra(EXTRA_SERIES_ID, 0)
        var seasonNumber = intent.getIntExtra(EXTRA_SEASON_NUMBER, 0)
        var episodeNumber = intent.getIntExtra(EXTRA_EPISODE_NUMBER, 0)
        var movieId = intent.getIntExtra(EXTRA_MOVIE_ID, 0)
        var rawImdbId = intent.getStringExtra(EXTRA_IMDB_ID)
        var posterUrl = intent.getStringExtra(EXTRA_POSTER_URL)
        val magnetUri = intent.getStringExtra(EXTRA_MAGNET_URI).orEmpty()
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank {
            getString(R.string.torrent_download_title)
        }
        if (magnetUri.isBlank()) {
            if (canStopSelf()) requestStopSelf(startId)
            return START_NOT_STICKY
        }
        val infoHash = parseHexInfoHash(magnetUri)
        if (infoHash == null) {
            if (canStopSelf()) requestStopSelf(startId)
            return START_NOT_STICKY
        }

        val autoOpenPlayer = intent.getBooleanExtra(EXTRA_AUTO_OPEN_PLAYER, true)
        clearFailureReason(infoHash)
        _deletingHashes.remove(infoHash)
        deletedActiveHashes.remove(infoHash)
        if (autoOpenPlayer) {
            openWhenReadyHashes.add(infoHash)
        } else {
            openWhenReadyHashes.remove(infoHash)
        }
        pendingAsyncCommands.incrementAndGet()
        serviceScope.launch(Dispatchers.IO) {
            try {
                val existingRecord = try { torrentDownloadDao.get(infoHash) } catch (_: Exception) { null }
                if (existingRecord != null) {
                    if (seriesId <= 0 && (existingRecord.seriesId ?: 0) > 0) {
                        seriesId = existingRecord.seriesId ?: 0
                    }
                    if (seasonNumber <= 0 && (existingRecord.seasonNumber ?: 0) > 0) {
                        seasonNumber = existingRecord.seasonNumber ?: 0
                    }
                    if (episodeNumber <= 0 && (existingRecord.episodeNumber ?: 0) > 0) {
                        episodeNumber = existingRecord.episodeNumber ?: 0
                    }
                    if (movieId <= 0 && (existingRecord.movieId ?: 0) > 0) {
                        movieId = existingRecord.movieId ?: 0
                    }
                    if (posterUrl.isNullOrBlank() && !existingRecord.posterUrl.isNullOrBlank()) {
                        posterUrl = existingRecord.posterUrl
                    }
                }
                val castWhenReady = intent.getBooleanExtra(EXTRA_CAST_WHEN_READY, false)
                var preempted = false
                if (autoOpenPlayer) {
                    preemptActiveTransfersAndPlayback(infoHash, title)
                    preempted = true
                }
                val existingIntent = readyPlayerIntents[infoHash]
                if (existingIntent != null) {
                    existingIntent.putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, castWhenReady)
                    if (autoOpenPlayer) {
                        openWhenReadyHashes.remove(infoHash)
                        openReadyPlayer(infoHash, castWhenReady)
                        return@launch
                    } else if (infoHash == activeInfoHash) {
                        synchronized(sessionLock) {
                            sessionManager
                                ?.find(Sha1Hash.parseHex(infoHash))
                                ?.takeIf { it.isValid }
                                ?.resume()
                        }
                        return@launch
                    }
                }

                if (infoHash == activeInfoHash) {
                    synchronized(sessionLock) {
                        sessionManager
                            ?.find(Sha1Hash.parseHex(infoHash))
                            ?.takeIf { it.isValid }
                            ?.resume()
                    }
                    if (autoOpenPlayer) {
                        openWhenReadyHashes.add(infoHash)
                    } else {
                        openWhenReadyHashes.remove(infoHash)
                    }
                    activeRequest?.castWhenReady = castWhenReady
                    return@launch
                }
                if (!preempted) {
                    preemptActiveTransfersAndPlayback(infoHash, title)
                }
            val existing = existingRecord ?: torrentDownloadDao.get(infoHash)
            if (rawImdbId.isNullOrBlank()) {
                rawImdbId = existing?.imdbId
            }
            if (rawImdbId.isNullOrBlank()) {
                if (seriesId > 0) {
                    val resolved = try { tmdbRepository.getTvImdbId(seriesId) } catch (_: Exception) { null }
                    if (!resolved.isNullOrBlank()) rawImdbId = resolved
                } else if (movieId > 0) {
                    val resolved = try { tmdbRepository.getMovieImdbId(movieId) } catch (_: Exception) { null }
                    if (!resolved.isNullOrBlank()) rawImdbId = resolved
                }
            }
            val effectiveImdbId = MediaIdHelper.normalizeImdbId(rawImdbId)
            val completedFile = existing
                ?.takeIf { it.state == STATE_COMPLETED }
                ?.mediaPath
                ?.let(::File)
                ?.takeIf { it.isFile && it.canRead() }
            val nextEpisodeInfo = intent.getStringArrayListExtra(EXTRA_NEXT_EPISODE_INFO)

            val isEpisode = seriesId > 0 || (seasonNumber > 0 && episodeNumber > 0)
            val mediaId = if (isEpisode) {
                MediaIdHelper.forEpisode(
                    imdbId = effectiveImdbId,
                    seriesId = seriesId,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    title = title
                )
            } else {
                MediaIdHelper.forMovie(
                    imdbId = effectiveImdbId,
                    movieId = movieId,
                    title = title
                )
            }
            val playbackProgress = userLibraryRepository.getPlaybackProgress(mediaId)
            val resumePos = if (playbackProgress != null && playbackProgress.positionMs > 5000L && !playbackProgress.isCompleted) playbackProgress.positionMs else 0L
            val dur = if (playbackProgress != null && playbackProgress.positionMs > 5000L && !playbackProgress.isCompleted) playbackProgress.durationMs else 0L

            if (completedFile != null) {
                openWhenReadyHashes.remove(infoHash)
                updateBufferState(
                    TorrentBufferState(
                        infoHash = infoHash,
                        title = title,
                        state = if (autoOpenPlayer) STATE_READY else STATE_COMPLETED,
                        readyProgress = 1.0f,
                        totalProgress = 1.0f,
                        downloadSpeedBytes = 0L,
                        numSeeds = 0,
                        numPeers = 0
                    )
                )
                if (autoOpenPlayer) {
                    val castWhenReady = intent.getBooleanExtra(EXTRA_CAST_WHEN_READY, false)
                    startCompletedPlayback(infoHash, title, completedFile, castWhenReady, nextEpisodeInfo, seriesId, seasonNumber, episodeNumber, movieId, posterUrl, effectiveImdbId)
                }
                return@launch
            }

            updateBufferState(
                TorrentBufferState(
                    infoHash = infoHash,
                    title = title,
                    state = STATE_BUFFERING,
                    readyProgress = 0.05f,
                    totalProgress = 0f,
                    downloadSpeedBytes = 0L,
                    numSeeds = 0,
                    numPeers = 0
                )
            )

            if (!TorrentLaunchHelper.hasEnoughStorage(this@TorrentDownloadService)) {
                val storageReason = getString(R.string.torrent_error_storage_full)
                recordFailureReason(infoHash, storageReason)
                openWhenReadyHashes.remove(infoHash)
                torrentDownloadDao.upsert(
                    TorrentDownload(
                        infoHash = infoHash,
                        magnetUri = magnetUri,
                        title = title,
                        state = STATE_FAILED,
                        progressPercent = existing?.progressPercent ?: 0,
                        mediaPath = existing?.mediaPath,
                        castWhenReady = intent.getBooleanExtra(EXTRA_CAST_WHEN_READY, false),
                        updatedAtMillis = System.currentTimeMillis(),
                        seriesId = seriesId,
                        seasonNumber = seasonNumber,
                        episodeNumber = episodeNumber,
                        movieId = movieId,
                        imdbId = effectiveImdbId,
                        posterUrl = posterUrl
                    )
                )
                updateBufferState(
                    TorrentBufferState(
                        infoHash = infoHash,
                        title = title,
                        state = STATE_FAILED,
                        readyProgress = 0f,
                        totalProgress = 0f,
                        downloadSpeedBytes = 0L,
                        numSeeds = 0,
                        numPeers = 0,
                        errorMessage = storageReason
                    )
                )
                return@launch
            }
            torrentDownloadDao.upsert(
                TorrentDownload(
                    infoHash = infoHash,
                    magnetUri = magnetUri,
                    title = title,
                    state = STATE_QUEUED,
                    progressPercent = existing?.progressPercent ?: 0,
                    mediaPath = existing?.mediaPath,
                    castWhenReady = intent.getBooleanExtra(EXTRA_CAST_WHEN_READY, false),
                    updatedAtMillis = System.currentTimeMillis(),
                    seriesId = seriesId,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    movieId = movieId,
                    imdbId = effectiveImdbId,
                    posterUrl = posterUrl
                )
            )
            synchronized(queueLock) {
                if (infoHash != activeInfoHash && downloadQueue.none { it.infoHash == infoHash }) {
                    downloadQueue.addFirst(
                        DownloadRequest(
                            infoHash = infoHash,
                            magnetUri = magnetUri,
                            title = title,
                            castWhenReady = intent.getBooleanExtra(EXTRA_CAST_WHEN_READY, false),
                            nextEpisodeInfo = nextEpisodeInfo,
                            seriesId = seriesId,
                            seasonNumber = seasonNumber,
                            episodeNumber = episodeNumber,
                            movieId = movieId,
                            imdbId = effectiveImdbId,
                            resumePositionMs = resumePos,
                            durationMs = dur,
                            posterUrl = posterUrl
                        )
                    )
                }
            }
            startQueueWorker(title)
            } finally {
                if (autoOpenPlayer &&
                    infoHash != activeInfoHash &&
                    synchronized(queueLock) { downloadQueue.none { it.infoHash == infoHash } }
                ) {
                    openWhenReadyHashes.remove(infoHash)
                }
                pendingAsyncCommands.decrementAndGet()
                if (isActive) stopSelfIfIdle(startId)
            }
        }
        return START_REDELIVER_INTENT
    }

    /**
     * Stops active media playback and pauses running or queued torrent transfers to give way to a new transfer.
     *
     * @param newInfoHash Info hash of the incoming transfer, or null if all transfers should pause.
     * @param newTitle Title of the incoming transfer.
     */
    private suspend fun preemptActiveTransfersAndPlayback(newInfoHash: String?, newTitle: String?) {
        try {
            PlaybackService.stopPlayback(this@TorrentDownloadService, exceptInfoHash = newInfoHash)
            LocalPlayerActivity.finishBackgroundPlayer(exceptInfoHash = newInfoHash)
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping active playback during preemption", e)
        }

        val oldActiveHash = synchronized(queueLock) { activeInfoHash }
        if (oldActiveHash != null && !oldActiveHash.equals(newInfoHash, ignoreCase = true)) {
            Log.i(TAG, "Preempting active transfer $oldActiveHash for new transfer $newInfoHash")
            pausedInfoHash = oldActiveHash
            synchronized(sessionLock) {
                sessionManager
                    ?.find(Sha1Hash.parseHex(oldActiveHash))
                    ?.takeIf { it.isValid }
                    ?.pause()
            }
            updateDownloadState(oldActiveHash, STATE_PAUSED)
            removeAndStopStreamServer(oldActiveHash)
            _streamProgressSources.remove(oldActiveHash.lowercase(Locale.ROOT))
            readyPlayerIntents.remove(oldActiveHash.lowercase(Locale.ROOT))
            readyPlayerIntents.remove(oldActiveHash)
            openWhenReadyHashes.remove(oldActiveHash.lowercase(Locale.ROOT))
            openWhenReadyHashes.remove(oldActiveHash)
        }

        val queuedToPause = synchronized(queueLock) {
            val toRemove = downloadQueue.filter { !it.infoHash.equals(newInfoHash, ignoreCase = true) }
            downloadQueue.removeAll { !it.infoHash.equals(newInfoHash, ignoreCase = true) }
            toRemove
        }
        for (pending in queuedToPause) {
            updateDownloadState(pending.infoHash, STATE_PAUSED)
            removeAndStopStreamServer(pending.infoHash)
            _streamProgressSources.remove(pending.infoHash.lowercase(Locale.ROOT))
            readyPlayerIntents.remove(pending.infoHash.lowercase(Locale.ROOT))
            readyPlayerIntents.remove(pending.infoHash)
            openWhenReadyHashes.remove(pending.infoHash.lowercase(Locale.ROOT))
            openWhenReadyHashes.remove(pending.infoHash)
        }

        clearOtherStreamEntries(newInfoHash)
        clearPendingReadyStreamIntentExcept(newInfoHash)
    }

    /**
     * Dispatches [LocalPlayerActivity] launch via a single owner:
     * directly with `FLAG_ACTIVITY_SINGLE_TOP` when the player is already foreground or when [MainActivity]
     * is not resumed, or through the consume-once [pendingReadyStreamIntent] channel when [MainActivity]
     * is resumed in the foreground.
     */
    @VisibleForTesting
    internal suspend fun dispatchReadyStreamLaunch(playerIntent: Intent) {
        if (LocalPlayerActivity.isPlayerActivityForeground()) {
            clearPendingReadyStreamIntent()
            withContext(Dispatchers.Main.immediate) {
                try {
                    startActivity(
                        Intent(playerIntent).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot start activity from background service: ${e.message}")
                }
            }
        } else if (MainActivity.isResumedForeground()) {
            _pendingReadyStreamIntent.value = Intent(playerIntent)
            _readyStreamEvents.tryEmit(Intent(playerIntent))
        } else {
            // Keep pending intent as a fallback if Android 10+ BAL silently blocks service startActivity.
            // LocalPlayerActivity.onCreate/onNewIntent clears it idempotently when direct launch succeeds.
            _pendingReadyStreamIntent.value = Intent(playerIntent)
            _readyStreamEvents.tryEmit(Intent(playerIntent))
            withContext(Dispatchers.Main.immediate) {
                try {
                    startActivity(
                        Intent(playerIntent).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        }
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot start activity from background service: ${e.message}")
                }
            }
        }
    }

    /**
     * Makes a previously completed, verified file available to local playback or a Cast receiver.
     *
     * @param infoHash Local torrent job identifier.
     * @param title User-visible media title.
     * @param file Existing file whose complete torrent was hash verified.
     * @param castWhenReady Whether to expose a LAN URL for Cast.
     * @param nextEpisodeInfo Optional next episode information for quality selection after playback.
     */
    private suspend fun startCompletedPlayback(
        infoHash: String,
        title: String,
        file: File,
        castWhenReady: Boolean,
        nextEpisodeInfo: ArrayList<String>? = null,
        seriesId: Int = 0,
        seasonNumber: Int = 0,
        episodeNumber: Int = 0,
        movieId: Int = 0,
        posterUrl: String? = null,
        imdbId: String? = null
    ) {
        streamServers.remove(infoHash)?.stop()

        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = file.length(),
            accessToken = infoHash,
            isRangeVerified = { _, _ -> true }
        )
        val port = server.startServer()
        val castUrl = try {
            server.lanUrl()
        } catch (_: Exception) {
            null
        }
        streamServers[infoHash] = server

        val playerIntent = Intent(this, LocalPlayerActivity::class.java)
            .putExtra(LocalPlayerActivity.EXTRA_STREAM_URL, server.localUrl())
            .putExtra(LocalPlayerActivity.EXTRA_CAST_URL, castUrl)
            .putExtra(LocalPlayerActivity.EXTRA_INFO_HASH, infoHash)
            .putExtra(LocalPlayerActivity.EXTRA_FILE_PATH, file.absolutePath)
            .putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, castWhenReady)
            .putExtra(LocalPlayerActivity.EXTRA_MIME_TYPE, file.mediaMimeType())
            .putExtra(LocalPlayerActivity.EXTRA_TITLE, title)
            .putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, seriesId)
            .putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, seasonNumber)
            .putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, episodeNumber)
            .putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, movieId)
            .putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, imdbId)
            .putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, posterUrl)
            .apply {
                if (nextEpisodeInfo != null) {
                    putStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO, nextEpisodeInfo)
                }
            }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        readyPlayerIntents[infoHash] = playerIntent
        dispatchReadyStreamLaunch(playerIntent)
    }

    /**
     * Opens a ready stream now or remembers the request until the startup buffer is verified.
     *
     * @param infoHash Stable local torrent job identifier.
     */
    @VisibleForTesting
    internal suspend fun openReadyPlayer(
        infoHash: String,
        castWhenReady: Boolean? = null,
        incomingImdbId: String? = null,
        incomingNextEpisodeInfo: ArrayList<String>? = null,
        incomingSeriesId: Int = 0,
        incomingSeasonNumber: Int = 0,
        incomingEpisodeNumber: Int = 0,
        incomingMovieId: Int = 0,
        incomingPosterUrl: String? = null
    ) {
        val normalizedHash = infoHash.lowercase(Locale.ROOT)
        val readyIntent = readyPlayerIntents[normalizedHash] ?: readyPlayerIntents[infoHash]
        val server = streamServers[normalizedHash] ?: streamServers[infoHash]
        val isServerAlive = server?.isAlive() == true
        val isMediaAvailable = server?.isMediaFileAvailable() == true
        if (readyIntent != null && isServerAlive && isMediaAvailable) {
            if (castWhenReady != null) {
                readyIntent.putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, castWhenReady)
            }
            if (!incomingImdbId.isNullOrBlank()) {
                readyIntent.putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, incomingImdbId)
            }
            if (!incomingNextEpisodeInfo.isNullOrEmpty()) {
                readyIntent.putStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO, incomingNextEpisodeInfo)
            }
            dispatchReadyStreamLaunch(readyIntent)
            return
        }

        if (!isServerAlive || !isMediaAvailable) {
            if (server != null) {
                Log.w(
                    TAG,
                    "Cached stream server for $infoHash is stale (isAlive=$isServerAlive, mediaAvailable=$isMediaAvailable), cleaning up for restart"
                )
                removeAndStopStreamServer(infoHash)
            }
            readyPlayerIntents.remove(normalizedHash)
            readyPlayerIntents.remove(infoHash)
            clearPendingReadyStreamIntentForHash(infoHash)
        }

        // The stream server is not currently running for this hash (e.g. after service restart).
        // Check if the torrent exists in our local Room database to resurrect streaming automatically.
        val stored = torrentDownloadDao.get(infoHash)
        if (stored != null) {
            val effectiveCast = castWhenReady ?: stored.castWhenReady
            val effectiveImdbId = incomingImdbId?.takeIf { it.isNotBlank() } ?: stored.imdbId
            val effectiveSeriesId = incomingSeriesId.takeIf { it > 0 } ?: (stored.seriesId ?: 0)
            val effectiveSeasonNumber = incomingSeasonNumber.takeIf { it > 0 } ?: (stored.seasonNumber ?: 0)
            val effectiveEpisodeNumber = incomingEpisodeNumber.takeIf { it > 0 } ?: (stored.episodeNumber ?: 0)
            val effectiveMovieId = incomingMovieId.takeIf { it > 0 } ?: (stored.movieId ?: 0)
            val effectivePosterUrl = incomingPosterUrl?.takeIf { it.isNotBlank() } ?: stored.posterUrl
            val completedFile = stored.mediaPath?.let(::File)?.takeIf { it.isFile && it.canRead() }
            if (stored.state == STATE_COMPLETED && completedFile != null) {
                openWhenReadyHashes.remove(infoHash)
                startCompletedPlayback(
                    infoHash = infoHash,
                    title = stored.title,
                    file = completedFile,
                    castWhenReady = effectiveCast,
                    nextEpisodeInfo = incomingNextEpisodeInfo,
                    seriesId = effectiveSeriesId,
                    seasonNumber = effectiveSeasonNumber,
                    episodeNumber = effectiveEpisodeNumber,
                    movieId = effectiveMovieId,
                    posterUrl = effectivePosterUrl,
                    imdbId = effectiveImdbId
                )
                return
            }

            openWhenReadyHashes.add(infoHash)
            if (infoHash == activeInfoHash) {
                synchronized(sessionLock) {
                    sessionManager
                        ?.find(Sha1Hash.parseHex(infoHash))
                        ?.takeIf { it.isValid }
                        ?.resume()
                }
                updateDownloadState(infoHash, STATE_DOWNLOADING)
                activeRequest?.castWhenReady = effectiveCast
                return
            }

            val (resumePos, dur) = resolveResumeProgress(stored)

            synchronized(queueLock) {
                if (downloadQueue.none { it.infoHash == infoHash }) {
                    downloadQueue.addFirst(
                        DownloadRequest(
                            infoHash = infoHash,
                            magnetUri = stored.magnetUri,
                            title = stored.title,
                            castWhenReady = effectiveCast,
                            nextEpisodeInfo = incomingNextEpisodeInfo,
                            seriesId = effectiveSeriesId,
                            seasonNumber = effectiveSeasonNumber,
                            episodeNumber = effectiveEpisodeNumber,
                            movieId = effectiveMovieId,
                            imdbId = effectiveImdbId,
                            resumePositionMs = resumePos,
                            durationMs = dur,
                            posterUrl = effectivePosterUrl
                        )
                    )
                }
            }
            startQueueWorker(stored.title)
            return
        }
    }

    /**
     * Resolves `(resumePositionMs, durationMs)` from local watch history for a persisted torrent job.
     */
    private suspend fun resolveResumeProgress(download: TorrentDownload): Pair<Long, Long> {
        val isEpisode = (download.seriesId ?: 0) > 0 ||
            ((download.seasonNumber ?: 0) > 0 && (download.episodeNumber ?: 0) > 0)
        val mediaId = if (isEpisode) {
            MediaIdHelper.forEpisode(
                imdbId = download.imdbId,
                seriesId = download.seriesId ?: 0,
                seasonNumber = download.seasonNumber ?: 0,
                episodeNumber = download.episodeNumber ?: 0,
                title = download.title
            )
        } else {
            MediaIdHelper.forMovie(
                imdbId = download.imdbId,
                movieId = download.movieId ?: 0,
                title = download.title
            )
        }
        val playbackProgress = userLibraryRepository.getPlaybackProgress(mediaId)
        return if (playbackProgress != null && playbackProgress.positionMs > 5000L && !playbackProgress.isCompleted) {
            playbackProgress.positionMs to playbackProgress.durationMs
        } else {
            0L to 0L
        }
    }

    /**
     * Starts queue processing once when tasks are waiting.
     *
     * @param title Title of the transfer to process.
     */
    private suspend fun startQueueWorker(title: String) {
        val shouldStart = withContext(Dispatchers.Main.immediate) {
            synchronized(queueLock) {
                if (!workerStarted && downloadQueue.isNotEmpty()) {
                    workerStarted = true
                    true
                } else {
                    false
                }
            }
        }
        if (shouldStart) serviceScope.launch { processDownloadQueue() }
    }

    /** Processes queued transfers serially and safely stops once the queue is empty. */
    private suspend fun processDownloadQueue() {
        while (true) {
            val request = synchronized(queueLock) {
                if (downloadQueue.isEmpty()) {
                    null
                } else {
                    downloadQueue.removeFirst().also {
                        activeInfoHash = it.infoHash
                        activeRequest = it
                    }
                }
            } ?: break

            try {
                downloadAndAwaitVerification(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                AppLogger.e(TAG, "Invalid torrent download request", e)
                val reason = e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.torrent_error_generic)
                recordFailureReason(request.infoHash, reason)
                streamServers.remove(request.infoHash)?.stop()
                _streamProgressSources.remove(request.infoHash.lowercase(Locale.ROOT))
                readyPlayerIntents.remove(request.infoHash)
                openWhenReadyHashes.remove(request.infoHash)
                clearPendingReadyStreamIntentForHash(request.infoHash)
                updateDownloadState(request.infoHash, STATE_FAILED)
                updateBufferState(
                    TorrentBufferState(
                        infoHash = request.infoHash,
                        title = request.title,
                        state = STATE_FAILED,
                        readyProgress = 0f,
                        totalProgress = 0f,
                        downloadSpeedBytes = 0L,
                        numSeeds = 0,
                        numPeers = 0,
                        errorMessage = reason
                    )
                )
            } catch (e: IllegalStateException) {
                AppLogger.e(TAG, "Torrent download could not be completed", e)
                val reason = e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.torrent_error_generic)
                recordFailureReason(request.infoHash, reason)
                streamServers.remove(request.infoHash)?.stop()
                _streamProgressSources.remove(request.infoHash.lowercase(Locale.ROOT))
                readyPlayerIntents.remove(request.infoHash)
                openWhenReadyHashes.remove(request.infoHash)
                clearPendingReadyStreamIntentForHash(request.infoHash)
                updateDownloadState(request.infoHash, STATE_FAILED)
                updateBufferState(
                    TorrentBufferState(
                        infoHash = request.infoHash,
                        title = request.title,
                        state = STATE_FAILED,
                        readyProgress = 0f,
                        totalProgress = 0f,
                        downloadSpeedBytes = 0L,
                        numSeeds = 0,
                        numPeers = 0,
                        errorMessage = reason
                    )
                )
            } catch (e: SecurityException) {
                AppLogger.e(TAG, "Torrent download was blocked by the platform", e)
                val reason = e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.torrent_error_generic)
                recordFailureReason(request.infoHash, reason)
                streamServers.remove(request.infoHash)?.stop()
                _streamProgressSources.remove(request.infoHash.lowercase(Locale.ROOT))
                readyPlayerIntents.remove(request.infoHash)
                openWhenReadyHashes.remove(request.infoHash)
                clearPendingReadyStreamIntentForHash(request.infoHash)
                updateDownloadState(request.infoHash, STATE_FAILED)
                updateBufferState(
                    TorrentBufferState(
                        infoHash = request.infoHash,
                        title = request.title,
                        state = STATE_FAILED,
                        readyProgress = 0f,
                        totalProgress = 0f,
                        downloadSpeedBytes = 0L,
                        numSeeds = 0,
                        numPeers = 0,
                        errorMessage = reason
                    )
                )
            } finally {
                stopSessionManager()
                val normalizedRequestHash = request.infoHash.trim().lowercase(Locale.ROOT)
                synchronized(queueLock) {
                    if (activeInfoHash == request.infoHash) {
                        activeInfoHash = null
                    }
                    activeRequest = null
                    pausedInfoHash = null
                }
                if (deletedActiveHashes.remove(request.infoHash) ||
                    deletedActiveHashes.remove(normalizedRequestHash) ||
                    normalizedRequestHash in _deletingHashes
                ) {
                    TorrentStorageResolver.findTorrentDirectory(this@TorrentDownloadService, request.infoHash)?.deleteRecursively()
                    File(filesDir, "$TORRENT_DIRECTORY/${request.infoHash}").deleteRecursively()
                    torrentDownloadDao.delete(request.infoHash)
                    _deletingHashes.remove(normalizedRequestHash)
                }
                if (_activeBufferState.value?.infoHash.equals(request.infoHash, ignoreCase = true)) {
                    updateBufferState(null)
                }
            }
        }

        withContext(Dispatchers.Main) {
            synchronized(queueLock) {
                if (downloadQueue.isNotEmpty()) {
                    serviceScope.launch {
                        processDownloadQueue()
                    }
                } else {
                    workerStarted = false
                    if (canStopSelf()) {
                        stopSelfResult(latestStartId)
                    }
                }
            }
        }
    }

    /**
     * Runs libtorrent off the main thread until every wanted piece has passed hash checks.
     *
     * @param request Transfer identity, source magnet, notification title, and playback mode.
     */
    private suspend fun downloadAndAwaitVerification(request: DownloadRequest) {
        val infoHash = request.infoHash
        val downloadDirectory = TorrentStorageResolver.resolveTorrentDirectory(this, infoHash)
        if (!downloadDirectory.exists() && !downloadDirectory.mkdirs()) {
            throw IllegalStateException("Unable to create the private torrent directory")
        }
        // Prevent Android MediaStore (com.android.providers.media.module) from scanning partial
        // multi-GB MKV/MP4 files on FUSE-mounted USB drives while libtorrent is writing blocks.
        try {
            downloadDirectory.parentFile?.let { parent ->
                val parentNoMedia = File(parent, ".nomedia")
                if (!parentNoMedia.exists()) parentNoMedia.createNewFile()
            }
            val dirNoMedia = File(downloadDirectory, ".nomedia")
            if (!dirNoMedia.exists()) dirNoMedia.createNewFile()
        } catch (_: Throwable) {}

        val isTv = isTvDevice()
        val isLowRam = try {
            (getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
        } catch (_: Exception) {
            false
        }
        val sessionStateFile = TorrentSessionConfig.resolveSessionStateFile(filesDir)
        val is64Bit = android.os.Process.is64Bit()
        val sessionParams = TorrentSessionConfig.buildSessionParams(
            isTv = isTv,
            isLowRam = isLowRam,
            sessionStateFile = sessionStateFile,
            is64Bit = is64Bit
        )
        val manager = SessionManager()
        var pieceTracker: VerifiedPieceTracker? = null
        var piecePlanner: StreamingPiecePlanner? = null
        val torrentErrorMessage = AtomicReference<String?>(null)

        val alertListener = object : AlertListener {
            override fun types(): IntArray = intArrayOf(
                org.libtorrent4j.alerts.AlertType.PIECE_FINISHED.swig(),
                org.libtorrent4j.alerts.AlertType.TORRENT_FINISHED.swig(),
                org.libtorrent4j.alerts.AlertType.TORRENT_ERROR.swig()
            )
            override fun alert(alert: Alert<*>) {
                when (alert) {
                    is PieceFinishedAlert -> {
                        pieceTracker?.markPieceVerified(alert.pieceIndex())
                    }
                    is TorrentFinishedAlert -> {
                        pieceTracker?.setAllVerified()
                    }
                    is TorrentErrorAlert -> {
                        val errMsg = try { alert.error()?.message } catch (_: Throwable) { null }
                        val file = try { alert.filename() } catch (_: Throwable) { null }
                        val detail = listOfNotNull(
                            errMsg?.takeIf { it.isNotBlank() },
                            file?.takeIf { it.isNotBlank() }
                        ).joinToString(" · ")
                        torrentErrorMessage.compareAndSet(
                            null,
                            detail.ifBlank { getString(R.string.torrent_error_io) }
                        )
                    }
                    else -> {}
                }
            }
        }
        manager.addListener(alertListener)

        // Non-blocking background check for stale tracker cache (>24h)
        serviceScope.launch {
            try {
                publicTrackersRepository.refreshTrackersIfStale()
            } catch (e: Exception) {
                Log.w(TAG, "Non-critical: background tracker refresh error: ${e.message}")
            }
        }

        val effectiveMagnetUri = TorrentLaunchHelper.ensureTrackers(request.magnetUri)

        synchronized(sessionLock) {
            sessionManager = manager
            manager.start(sessionParams)
            // CRITICAL: SessionManager.start(SessionParams) internally resets alert_mask to all_categories.
            // Re-apply our Scudo-safe alert mask and unthrottled upload settings immediately.
            TorrentSessionConfig.applyRuntimeOptimizations(
                manager = manager,
                isPlaybackActive = false,
                isTv = isTv
            )
            manager.download(
                effectiveMagnetUri,
                downloadDirectory,
                TorrentFlags.SEQUENTIAL_DOWNLOAD
            )
        }
        var mediaTarget: MediaTarget? = null
        var readyNotified = false
        var readyPlayerIntent: Intent? = null
        var readyServerPort = 0
        val completed = AtomicBoolean(false)

        var lastReportedProgress = -1
        var lastReportedState = ""
        var lastDbUpdateTime = 0L
        var lastPriorityUpdateTime = 0L
        val lastAdaptiveModeCheckMs = AtomicLong(0L)
        var lastPriorityModeTransitionMs = 0L
        val currentDownloadMode = AtomicReference(StreamingDownloadMode.STRICT_SEQUENTIAL)
        val needsPriorityRebalance = AtomicBoolean(false)
        val lastPlayheadByte = AtomicLong(0L)
        val activeTailProbePieceStart = AtomicInteger(-1)
        var lastBalancedPlayheadPiece = -1
        var wasCheckingFiles = false
        var lastReannounceMs = System.currentTimeMillis()

        try {
            while (true) {
                if (request.infoHash in deletedActiveHashes || request.infoHash.lowercase(Locale.ROOT) in _deletingHashes) return
                torrentErrorMessage.get()?.let { errorDetail ->
                    throw IllegalStateException(errorDetail)
                }
                if (pausedInfoHash == infoHash) {
                    Log.i(TAG, "Transfer $infoHash is paused/preempted, exiting verification loop")
                    return
                }
                val targetWasMissing = mediaTarget == null
                val handle = synchronized(sessionLock) {
                    if (sessionManager !== manager) {
                        null
                    } else {
                        manager.find(Sha1Hash.parseHex(infoHash))
                            ?.takeIf { it.isValid }
                            ?.also { handle ->
                                if (pausedInfoHash == infoHash) handle.pause()
                                if (mediaTarget == null) {
                                    val torrentInfo = handle.torrentFile()?.takeIf { it.isValid }
                                    mediaTarget = findMediaTarget(handle, downloadDirectory, request.title)
                                    if (mediaTarget == null && torrentInfo != null) {
                                        throw IllegalStateException("The torrent contains no supported video file")
                                    }
                                    mediaTarget?.let { target ->
                                        val tracker = VerifiedPieceTracker(
                                            totalPieces = target.lastPiece + 1,
                                            fileOffset = target.fileOffset,
                                            pieceLength = target.pieceLength
                                        )
                                        val piecesBitfield = try {
                                            if (handle.isValid) handle.status(TorrentHandle.QUERY_PIECES)?.pieces() else null
                                        } catch (_: Throwable) {
                                            null
                                        }
                                        if (piecesBitfield != null) {
                                            for (p in target.firstPiece..target.lastPiece) {
                                                if (piecesBitfield.hasPiece(p)) {
                                                    tracker.markPieceVerified(p)
                                                }
                                            }
                                        }
                                        pieceTracker = tracker
                                        _streamProgressSources[infoHash.lowercase(Locale.ROOT)] = ActiveTorrentStreamSource(
                                            tracker = tracker,
                                            fileOffset = target.fileOffset,
                                            fileLength = target.length,
                                            pieceLength = target.pieceLength,
                                            firstPiece = target.firstPiece,
                                            lastPiece = target.lastPiece
                                        )

                                        val isMkv = target.file.extension.equals("mkv", ignoreCase = true)
                                        val planner = StreamingPiecePlanner(
                                            fileOffset = target.fileOffset,
                                            fileLength = target.length,
                                            pieceLength = target.pieceLength,
                                            firstPiece = target.firstPiece,
                                            lastPiece = target.lastPiece,
                                            isMkv = isMkv
                                        )
                                        piecePlanner = planner

                                        for (index in 0 until target.fileCount) {
                                            handle.filePriority(
                                                index,
                                                if (index == target.fileIndex) {
                                                    Priority.LOW
                                                } else {
                                                    Priority.IGNORE
                                                }
                                            )
                                        }

                                        // Keep SEQUENTIAL_DOWNLOAD active with non-critical pieces at Priority.LOW
                                        // (set in a single filePriority call above) until the startup buffer (head +
                                        // tail + resume) is verified so peers do not spend bandwidth downloading
                                        // random middle pieces before player launch.
                                        val resumePiece = planner.calculateResumePiece(request.resumePositionMs, request.durationMs)
                                        val isIndexedContainer = target.file.extension.equals("mkv", ignoreCase = true) ||
                                            target.file.extension.equals("webm", ignoreCase = true) ||
                                            target.file.extension.equals("mp4", ignoreCase = true)
                                        val resumeEnd = if (resumePiece > target.firstPiece) {
                                            minOf(resumePiece + StreamingPiecePlanner.RESUME_CRITICAL_PIECES - 1, target.lastPiece)
                                        } else {
                                            -1
                                        }

                                        val startupBytes = planner.startupBufferBytes
                                        val startupLookahead = (planner.startupPieceEnd - target.firstPiece).coerceAtLeast(0)
                                        val initialPlan = planner.planForRange(
                                            requestedStart = 0L,
                                            requestedEnd = minOf(target.length - 1, startupBytes),
                                            tracker = tracker,
                                            lookaheadPieces = startupLookahead
                                        )

                                        // 1. Immediately prioritize startup head pieces with head-only deadlines
                                        applyStartupPlanPriorities(
                                            plan = initialPlan,
                                            setPiecePriority = { piece, priority ->
                                                handle.piecePriority(piece, priority)
                                            },
                                            setPieceDeadline = { piece, deadline ->
                                                try { handle.setPieceDeadline(piece, deadline) } catch (_: Exception) {}
                                            }
                                        )

                                        // 2. Immediately prioritize initial 1 MB container tail probe (MKV Cues / MP4 moov)
                                        if (isIndexedContainer) {
                                            var tailRank = 0
                                            for (p in planner.initialTailPieceStart..target.lastPiece) {
                                                if (!tracker.isPieceVerified(p)) {
                                                    handle.piecePriority(p, Priority.TOP_PRIORITY)
                                                    val deadline = minOf(StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS + (tailRank * 75), 900)
                                                    try { handle.setPieceDeadline(p, deadline) } catch (_: Exception) {}
                                                    tailRank++
                                                }
                                            }
                                        }

                                        // 3. Immediately prioritize resume pieces if starting mid-video
                                        if (resumeEnd >= resumePiece) {
                                            var resumeRank = 0
                                            for (p in resumePiece..resumeEnd) {
                                                if (!tracker.isPieceVerified(p)) {
                                                    handle.piecePriority(p, Priority.TOP_PRIORITY)
                                                    val deadline = minOf(
                                                        StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS + (resumeRank * 50),
                                                        900
                                                    )
                                                    try { handle.setPieceDeadline(p, deadline) } catch (_: Exception) {}
                                                    resumeRank++
                                                }
                                            }
                                        }

                                        lastPriorityUpdateTime = System.currentTimeMillis()
                                    }
                                }
                            }
                    }
                }
                if (handle != null) {
                    val target = mediaTarget

                    // First query lightweight status to detect CHECKING_FILES / CHECKING_RESUME_DATA
                    // and native torrent errors before issuing QUERY_PIECES or startup priorities.
                    var status: TorrentStatus? = synchronized(sessionLock) {
                        if (sessionManager === manager && handle.isValid) handle.status() else null
                    }
                    if (status == null) {
                        delay(200L)
                        continue
                    }

                    val nativeError = try { status.errorCode() } catch (_: Throwable) { null }
                    if (nativeError != null && nativeError.isError) {
                        val reason = try { nativeError.message } catch (_: Throwable) { null }
                            ?.takeIf { it.isNotBlank() }
                            ?: getString(R.string.torrent_error_io)
                        throw IllegalStateException(reason)
                    }

                    val nativeState = try { status.state() } catch (_: Throwable) { null }
                    val isCheckingFiles = isCheckingTorrentState(nativeState)

                    if (isCheckingFiles) {
                        wasCheckingFiles = true
                    } else if (wasCheckingFiles && target != null) {
                        // Transitioned out of CHECKING_FILES -> DOWNLOADING/FINISHED:
                        // 1) Sync full verified bitfield from disk into VerifiedPieceTracker.
                        // 2) Re-apply file & startup priorities/deadlines on missing critical pieces.
                        // 3) Explicitly unset AUTO_MANAGED, resume(), and force tracker + DHT reannounce
                        //    so resumed partial transfers immediately discover peers/seeds at full speed.
                        wasCheckingFiles = false
                        val tracker = pieceTracker
                        val planner = piecePlanner
                        synchronized(sessionLock) {
                            if (sessionManager === manager && handle.isValid) {
                                val postCheckStatus = try {
                                    handle.status(TorrentHandle.QUERY_PIECES)
                                } catch (_: Throwable) {
                                    null
                                }
                                if (postCheckStatus != null) {
                                    status = postCheckStatus
                                }
                                val fullBitfield = try {
                                    postCheckStatus?.pieces()
                                } catch (_: Throwable) {
                                    null
                                }
                                if (tracker != null && fullBitfield != null) {
                                    for (p in target.firstPiece..target.lastPiece) {
                                        if (!tracker.isPieceVerified(p) && fullBitfield.hasPiece(p)) {
                                            tracker.markPieceVerified(p)
                                        }
                                    }
                                }
                                for (index in 0 until target.fileCount) {
                                    try {
                                        handle.filePriority(
                                            index,
                                            if (index == target.fileIndex) Priority.LOW else Priority.IGNORE
                                        )
                                    } catch (_: Throwable) {}
                                }
                                if (tracker != null && planner != null && !readyNotified) {
                                    val startupBytes = planner.startupBufferBytes
                                    val startupLookahead = (planner.startupPieceEnd - target.firstPiece).coerceAtLeast(0)
                                    val initialPlan = planner.planForRange(
                                        requestedStart = 0L,
                                        requestedEnd = minOf(target.length - 1, startupBytes),
                                        tracker = tracker,
                                        lookaheadPieces = startupLookahead
                                    )
                                    applyStartupPlanPriorities(
                                        plan = initialPlan,
                                        setPiecePriority = { piece, priority ->
                                            try { handle.piecePriority(piece, priority) } catch (_: Throwable) {}
                                        },
                                        setPieceDeadline = { piece, deadline ->
                                            try { handle.setPieceDeadline(piece, deadline) } catch (_: Throwable) {}
                                        }
                                    )
                                    val isIndexedContainer = target.file.extension.equals("mkv", ignoreCase = true) ||
                                        target.file.extension.equals("webm", ignoreCase = true) ||
                                        target.file.extension.equals("mp4", ignoreCase = true)
                                    if (isIndexedContainer) {
                                        var tailRank = 0
                                        for (p in planner.initialTailPieceStart..target.lastPiece) {
                                            if (!tracker.isPieceVerified(p)) {
                                                try { handle.piecePriority(p, Priority.TOP_PRIORITY) } catch (_: Throwable) {}
                                                val deadline = minOf(StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS + (tailRank * 75), 900)
                                                try { handle.setPieceDeadline(p, deadline) } catch (_: Throwable) {}
                                                tailRank++
                                            }
                                        }
                                    }
                                    val resumeP = planner.calculateResumePiece(request.resumePositionMs, request.durationMs)
                                    if (resumeP > target.firstPiece) {
                                        var resumeRank = 0
                                        val resumeEnd = minOf(resumeP + StreamingPiecePlanner.RESUME_CRITICAL_PIECES - 1, target.lastPiece)
                                        for (p in resumeP..resumeEnd) {
                                            if (!tracker.isPieceVerified(p)) {
                                                try { handle.piecePriority(p, Priority.TOP_PRIORITY) } catch (_: Throwable) {}
                                                val deadline = minOf(StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS + (resumeRank * 50), 900)
                                                try { handle.setPieceDeadline(p, deadline) } catch (_: Throwable) {}
                                                resumeRank++
                                            }
                                        }
                                    }
                                    lastPriorityUpdateTime = System.currentTimeMillis()
                                }
                                try { handle.unsetFlags(TorrentFlags.AUTO_MANAGED) } catch (_: Throwable) {}
                                try { handle.resume() } catch (_: Throwable) {}
                                try { handle.forceReannounce() } catch (_: Throwable) {}
                                try { handle.forceDHTAnnounce() } catch (_: Throwable) {}
                                lastReannounceMs = System.currentTimeMillis()
                                Log.i(TAG, "Finished checking local files for $infoHash; synced bitfield, resumed, and forced tracker/DHT reannounce")
                            }
                        }
                    }

                    if (target != null && targetWasMissing) {
                        val initialTargetState = if (isCheckingFiles) STATE_CHECKING else STATE_BUFFERING
                        val initialProgress = (status.progress() * 100).toInt().coerceIn(0, 100)
                        updateDownloadRecord(request, initialTargetState, initialProgress, target.file.absolutePath)
                    }

                    // Periodic startup buffer sync + gentle deadline reinforcement (skipped while CHECKING_FILES)
                    if (!isCheckingFiles && !readyNotified && target != null) {
                        val nowLoop = System.currentTimeMillis()
                        val shouldReapplyDeadlines = nowLoop - lastPriorityUpdateTime >= 5000L
                        val tracker = pieceTracker
                        val planner = piecePlanner
                        if (tracker != null && planner != null) {
                            synchronized(sessionLock) {
                                if (sessionManager === manager && handle.isValid) {
                                    status = try {
                                        handle.status(TorrentHandle.QUERY_PIECES)
                                    } catch (_: Throwable) {
                                        status
                                    }
                                    val liveBitfield = try {
                                        status?.pieces()
                                    } catch (_: Throwable) {
                                        null
                                    }
                                    if (liveBitfield != null) {
                                        val isIndexed = target.file.extension.equals("mkv", ignoreCase = true) ||
                                            target.file.extension.equals("webm", ignoreCase = true) ||
                                            target.file.extension.equals("mp4", ignoreCase = true)
                                        for (p in target.firstPiece..planner.startupPieceEnd) {
                                            if (!tracker.isPieceVerified(p) && liveBitfield.hasPiece(p)) {
                                                tracker.markPieceVerified(p)
                                            }
                                        }
                                        if (isIndexed) {
                                            for (p in planner.initialTailPieceStart..target.lastPiece) {
                                                if (!tracker.isPieceVerified(p) && liveBitfield.hasPiece(p)) {
                                                    tracker.markPieceVerified(p)
                                                }
                                            }
                                        }
                                        val resumeP = planner.calculateResumePiece(request.resumePositionMs, request.durationMs)
                                        if (resumeP > target.firstPiece) {
                                            val resumeEnd = minOf(resumeP + StreamingPiecePlanner.RESUME_CRITICAL_PIECES - 1, target.lastPiece)
                                            for (p in resumeP..resumeEnd) {
                                                if (!tracker.isPieceVerified(p) && liveBitfield.hasPiece(p)) {
                                                    tracker.markPieceVerified(p)
                                                }
                                            }
                                        }
                                    }

                                    if (shouldReapplyDeadlines) {
                                        lastPriorityUpdateTime = nowLoop
                                        val startupBytes = planner.startupBufferBytes
                                        val startupLookahead = (planner.startupPieceEnd - target.firstPiece).coerceAtLeast(0)
                                        val startupDownloadSpeed = try {
                                            (status?.downloadRate()?.toLong() ?: 0L).coerceAtLeast(0L)
                                        } catch (_: Throwable) {
                                            0L
                                        }
                                        val initialPlan = planner.planForRange(
                                            requestedStart = 0L,
                                            requestedEnd = minOf(target.length - 1, startupBytes),
                                            tracker = tracker,
                                            lookaheadPieces = startupLookahead,
                                            downloadRateBytesPerSec = startupDownloadSpeed
                                        )
                                        applyStartupPlanPriorities(
                                            plan = initialPlan,
                                            setPiecePriority = { piece, priority ->
                                                handle.piecePriority(piece, priority)
                                            },
                                            setPieceDeadline = { piece, deadline ->
                                                try { handle.setPieceDeadline(piece, deadline) } catch (_: Exception) {}
                                            }
                                        )

                                        val isIndexedContainer = target.file.extension.equals("mkv", ignoreCase = true) ||
                                            target.file.extension.equals("webm", ignoreCase = true) ||
                                            target.file.extension.equals("mp4", ignoreCase = true)
                                        if (isIndexedContainer) {
                                            var tailRank = 0
                                            for (p in planner.initialTailPieceStart..target.lastPiece) {
                                                if (!tracker.isPieceVerified(p)) {
                                                    handle.piecePriority(p, Priority.TOP_PRIORITY)
                                                    val deadline = minOf(StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS + (tailRank * 75), 900)
                                                    try { handle.setPieceDeadline(p, deadline) } catch (_: Exception) {}
                                                    tailRank++
                                                }
                                            }
                                        }

                                        val resumeP = planner.calculateResumePiece(request.resumePositionMs, request.durationMs)
                                        if (resumeP > target.firstPiece) {
                                            var resumeRank = 0
                                            val resumeEnd = minOf(resumeP + StreamingPiecePlanner.RESUME_CRITICAL_PIECES - 1, target.lastPiece)
                                            for (p in resumeP..resumeEnd) {
                                                if (!tracker.isPieceVerified(p)) {
                                                    handle.piecePriority(p, Priority.TOP_PRIORITY)
                                                    val deadline = minOf(
                                                        StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS + (resumeRank * 50),
                                                        900
                                                    )
                                                    try { handle.setPieceDeadline(p, deadline) } catch (_: Exception) {}
                                                    resumeRank++
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val activeStatus = status ?: run {
                        delay(200L)
                        continue
                    }
                    val progress = (activeStatus.progress() * 100).toInt().coerceIn(0, 100)
                    val numSeeds = if (isCheckingFiles) 0 else activeStatus.numSeeds()
                    val numPeers = if (isCheckingFiles) 0 else activeStatus.numPeers()
                    val readyIntent = readyPlayerIntent

                    val now = System.currentTimeMillis()
                    if (!isCheckingFiles && !readyNotified && numSeeds == 0 && numPeers == 0 &&
                        now - lastReannounceMs >= 15_000L
                    ) {
                        lastReannounceMs = now
                        synchronized(sessionLock) {
                            if (sessionManager === manager && handle.isValid) {
                                try { handle.forceReannounce() } catch (_: Throwable) {}
                                try { handle.forceDHTAnnounce() } catch (_: Throwable) {}
                            }
                        }
                    }

                    val currentState = resolveTransferState(
                        readyIntentPresent = readyIntent != null,
                        isCheckingFiles = isCheckingFiles,
                        hasMediaTarget = mediaTarget != null
                    )
                    val shouldUpdateDb = shouldPersistDownloadRecord(
                        currentState = currentState,
                        lastReportedState = lastReportedState,
                        progress = progress,
                        lastReportedProgress = lastReportedProgress,
                        elapsedSinceLastUpdateMs = now - lastDbUpdateTime
                    )

                    if (shouldUpdateDb) {
                        lastReportedState = currentState
                        lastReportedProgress = progress
                        lastDbUpdateTime = now
                        updateDownloadRecord(
                            request,
                            currentState,
                            progress,
                            mediaTarget?.file?.absolutePath,
                            numSeeds,
                            numPeers
                        )
                    }

                    val tracker = pieceTracker
                    val totalProgress = activeStatus.progress().coerceIn(0f, 1f)
                    val downloadSpeed = if (isCheckingFiles) 0L else activeStatus.downloadRate().toLong()

                    // Dynamic 3-tier byte-budgeted sliding gradient (STRICT_SEQUENTIAL <-> HYBRID_PROTECTED <-> FULL_RAREST_FIRST):
                    // Continuously slides the 4-band priority gradient (TOP_PRIORITY head with realistic deadlines ->
                    // SIX near -> FIVE medium -> LOW/DEFAULT far) as the playhead advances, and emits 0.5 Hz
                    // TorrentStreamDiag telemetry for live adb logcat calibration.
                    if (!isCheckingFiles && readyNotified && target != null && tracker != null && !completed.get()) {
                        val nowAdaptive = System.currentTimeMillis()
                        if (nowAdaptive - lastAdaptiveModeCheckMs.get() >= 2000L) {
                            lastAdaptiveModeCheckMs.set(nowAdaptive)
                            val planner = piecePlanner
                            if (planner != null) {
                                val forceRebalance = needsPriorityRebalance.getAndSet(false)
                                val servedByte = streamServers[infoHash]?.takeIf { it.isAlive() }?.lastServedByteOffset ?: 0L
                                val playhead = resolveEffectivePlayheadByte(
                                    requestedByte = lastPlayheadByte.get(),
                                    servedByte = servedByte,
                                    forceRebalance = forceRebalance,
                                    fileLength = target.length
                                )
                                val contiguousVerifiedEndByte = tracker.contiguousVerifiedEndByte(
                                    fromByteInFile = playhead,
                                    fileLength = target.length,
                                    firstPiece = target.firstPiece,
                                    lastPiece = target.lastPiece,
                                    fileOffset = target.fileOffset,
                                    pieceLength = target.pieceLength
                                )
                                val contiguousAhead = (contiguousVerifiedEndByte - playhead).coerceAtLeast(0L)
                                val remainingBytesAhead = (target.length - playhead).coerceAtLeast(0L)
                                val currentMode = currentDownloadMode.get() ?: StreamingDownloadMode.STRICT_SEQUENTIAL
                                val nextMode = planner.evaluateDownloadMode(
                                    contiguousVerifiedAheadBytes = contiguousAhead,
                                    downloadRateBytesPerSec = downloadSpeed,
                                    durationMs = request.durationMs,
                                    totalProgress = totalProgress,
                                    currentMode = currentMode,
                                    remainingBytesAhead = remainingBytesAhead
                                )
                                val isTightening = nextMode.ordinal < currentMode.ordinal
                                val minCooldownElapsed = nowAdaptive - lastPriorityModeTransitionMs >= 3000L
                                val shouldTransition = nextMode != currentMode && (minCooldownElapsed || isTightening)
                                val activePlayheadPiece = ((target.fileOffset + playhead) / target.pieceLength)
                                    .toInt()
                                    .coerceIn(target.firstPiece, target.lastPiece)
                                val playheadAdvanced = activePlayheadPiece != lastBalancedPlayheadPiece
                                val emergencyCount = planner.emergencyHeadPieceCount
                                val nearWindowEnd = minOf(
                                    activePlayheadPiece + emergencyCount + planner.nearLookaheadPieceCount,
                                    target.lastPiece
                                )
                                val mediumWindowEnd = minOf(
                                    nearWindowEnd + planner.mediumHorizonPieceCount,
                                    target.lastPiece
                                )

                                val effectiveMode = if (shouldTransition) nextMode else currentMode
                                val estBitrate = planner.estimateBitrateBytesPerSec(request.durationMs)
                                val contiguousSec = if (estBitrate > 0L) contiguousAhead / estBitrate else 0L
                                val isEmergencyStalled = contiguousSec < 10L
                                val needsFullBatch = shouldRunFullAdaptiveBatch(
                                    shouldTransition = shouldTransition,
                                    forceRebalance = forceRebalance,
                                    lastBalancedPlayheadPiece = lastBalancedPlayheadPiece,
                                    activePlayheadPiece = activePlayheadPiece
                                )
                                if (needsFullBatch || playheadAdvanced || isEmergencyStalled) {
                                    val tailStart = activeTailProbePieceStart.get()
                                    val effectiveTailStart = if (
                                        tailStart in target.firstPiece..target.lastPiece &&
                                        (tailStart..target.lastPiece).any { !tracker.isPieceVerified(it) }
                                    ) {
                                        tailStart
                                    } else {
                                        if (tailStart != -1) activeTailProbePieceStart.compareAndSet(tailStart, -1)
                                        -1
                                    }
                                    val previousBalancedPiece = lastBalancedPlayheadPiece
                                    if (needsFullBatch) {
                                        val priorities = buildAdaptivePiecePriorities(
                                            totalPieces = target.totalPieces,
                                            firstPiece = target.firstPiece,
                                            lastPiece = target.lastPiece,
                                            activeWindowStart = activePlayheadPiece,
                                            activeWindowEnd = nearWindowEnd,
                                            activeTailProbeStart = effectiveTailStart,
                                            mode = effectiveMode,
                                            isPieceVerified = tracker::isPieceVerified,
                                            emergencyHeadCount = emergencyCount,
                                            mediumWindowEnd = mediumWindowEnd
                                        )
                                        synchronized(sessionLock) {
                                            if (sessionManager === manager && handle.isValid) {
                                                if (effectiveMode == StreamingDownloadMode.STRICT_SEQUENTIAL) {
                                                    try { handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) } catch (_: Throwable) {}
                                                    try { handle.setSequentialRange(activePlayheadPiece) } catch (_: Throwable) {}
                                                } else {
                                                    try { handle.unsetFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) } catch (_: Throwable) {}
                                                    try { handle.setSequentialRange(activePlayheadPiece, nearWindowEnd) } catch (_: Throwable) {}
                                                }
                                                try {
                                                    handle.prioritizePieces(priorities)
                                                } catch (_: Throwable) {}
                                            }
                                        }
                                    } else if (playheadAdvanced) {
                                        // Incremental edge update during normal linear playback: avoid passing a
                                        // 7,000+ element array through JNI every 2s (which stalls libtorrent on 32-bit TVs).
                                        val prevNearEnd = minOf(
                                            previousBalancedPiece + emergencyCount + planner.nearLookaheadPieceCount,
                                            target.lastPiece
                                        )
                                        val prevMedEnd = minOf(
                                            prevNearEnd + planner.mediumHorizonPieceCount,
                                            target.lastPiece
                                        )
                                        val behindPriority = if (effectiveMode == StreamingDownloadMode.FULL_RAREST_FIRST) {
                                            Priority.DEFAULT
                                        } else {
                                            Priority.LOW
                                        }
                                        val medPriority = if (effectiveMode == StreamingDownloadMode.STRICT_SEQUENTIAL) {
                                            Priority.LOW
                                        } else {
                                            Priority.FIVE
                                        }
                                        synchronized(sessionLock) {
                                            if (sessionManager === manager && handle.isValid) {
                                                if (effectiveMode == StreamingDownloadMode.STRICT_SEQUENTIAL) {
                                                    try { handle.setSequentialRange(activePlayheadPiece) } catch (_: Throwable) {}
                                                } else {
                                                    try { handle.setSequentialRange(activePlayheadPiece, nearWindowEnd) } catch (_: Throwable) {}
                                                }
                                                val (behindRange, nearUpdateRange, medUpdateRange) = computeIncrementalWindowUpdates(
                                                    firstPiece = target.firstPiece,
                                                    previousBalancedPiece = previousBalancedPiece,
                                                    activePlayheadPiece = activePlayheadPiece,
                                                    prevNearEnd = prevNearEnd,
                                                    nearWindowEnd = nearWindowEnd,
                                                    prevMedEnd = prevMedEnd,
                                                    mediumWindowEnd = mediumWindowEnd
                                                )
                                                for (p in behindRange) {
                                                    try { handle.resetPieceDeadline(p) } catch (_: Throwable) {}
                                                    if (!tracker.isPieceVerified(p)) {
                                                        try { handle.piecePriority(p, behindPriority) } catch (_: Throwable) {}
                                                    }
                                                }
                                                for (p in nearUpdateRange) {
                                                    if (!tracker.isPieceVerified(p)) {
                                                        try { handle.piecePriority(p, Priority.SIX) } catch (_: Throwable) {}
                                                    }
                                                }
                                                for (p in medUpdateRange) {
                                                    if (!tracker.isPieceVerified(p)) {
                                                        try { handle.piecePriority(p, medPriority) } catch (_: Throwable) {}
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    synchronized(sessionLock) {
                                        if (sessionManager === manager && handle.isValid) {
                                            var emergencyRank = 0
                                            for (p in activePlayheadPiece..nearWindowEnd) {
                                                if (!tracker.isPieceVerified(p)) {
                                                    if (emergencyRank < emergencyCount) {
                                                        try { handle.piecePriority(p, Priority.TOP_PRIORITY) } catch (_: Throwable) {}
                                                        val deadline = planner.calculatePieceDeadlineMs(emergencyRank, downloadSpeed)
                                                        try { handle.setPieceDeadline(p, deadline) } catch (_: Throwable) {}
                                                        emergencyRank++
                                                    } else {
                                                        break
                                                    }
                                                }
                                            }
                                            applyTailProbeDeadlines(
                                                tailStart = effectiveTailStart,
                                                firstPiece = target.firstPiece,
                                                lastPiece = target.lastPiece,
                                                isPieceVerified = tracker::isPieceVerified,
                                                setPieceDeadline = { piece, deadline ->
                                                    try { handle.setPieceDeadline(piece, deadline) } catch (_: Throwable) {}
                                                }
                                            )
                                            if (shouldTransition) {
                                                currentDownloadMode.set(effectiveMode)
                                                lastPriorityModeTransitionMs = nowAdaptive
                                                val estBitrateKBps = estBitrate / 1024L
                                                Log.i(
                                                    TAG,
                                                    "Streaming mode $currentMode -> $effectiveMode for $infoHash: " +
                                                        "contiguousAhead=${contiguousAhead / (1024 * 1024)}MB, " +
                                                        "speed=${downloadSpeed / 1024L}KB/s (estBitrate=${estBitrateKBps}KB/s), " +
                                                        "progress=${(totalProgress * 100).toInt()}%"
                                                )
                                            }
                                        }
                                    }
                                    lastBalancedPlayheadPiece = activePlayheadPiece
                                }

                                if (TorrentStreamDiagnostics.isEnabled()) {
                                    val nearTotal = (nearWindowEnd - activePlayheadPiece + 1).coerceAtLeast(0)
                                    var nearVerified = 0
                                    for (p in activePlayheadPiece..nearWindowEnd) {
                                        if (tracker.isPieceVerified(p)) nearVerified++
                                    }
                                    val medStart = (nearWindowEnd + 1).coerceAtMost(target.lastPiece + 1)
                                    val medTotal = if (medStart <= mediumWindowEnd) mediumWindowEnd - medStart + 1 else 0
                                    var medVerified = 0
                                    if (medTotal > 0) {
                                        for (p in medStart..mediumWindowEnd) {
                                            if (tracker.isPieceVerified(p)) medVerified++
                                        }
                                    }
                                    val redundantBytes = try { activeStatus.totalRedundantBytes() } catch (_: Throwable) { 0L }
                                    val failedBytes = try { activeStatus.totalFailedBytes() } catch (_: Throwable) { 0L }
                                    TorrentStreamDiagnostics.logTorrentTick(
                                        TorrentStreamDiagnostics.formatTorrentTick(
                                            infoHash = infoHash,
                                            mode = effectiveMode,
                                            sequentialFlagEnabled = effectiveMode == StreamingDownloadMode.STRICT_SEQUENTIAL,
                                            speedBytesPerSec = downloadSpeed,
                                            estimatedBitrateBytesPerSec = estBitrate,
                                            numPeers = numPeers,
                                            numSeeds = numSeeds,
                                            playheadByte = playhead,
                                            fileLengthBytes = target.length,
                                            playheadPiece = activePlayheadPiece,
                                            lastPiece = target.lastPiece,
                                            pieceLengthBytes = target.pieceLength,
                                            contiguousAheadBytes = contiguousAhead,
                                            nearVerified = nearVerified,
                                            nearTotal = nearTotal,
                                            mediumVerified = medVerified,
                                            mediumTotal = medTotal,
                                            gapsInNearPieces = (nearTotal - nearVerified).coerceAtLeast(0),
                                            redundantBytes = redundantBytes,
                                            failedBytes = failedBytes,
                                            totalProgressPercent = progress
                                        )
                                    )
                                }
                            }
                        }
                    }

                    val computedReadyProgress = if (readyIntent != null || readyNotified) {
                        1.0f
                    } else if (target != null && tracker != null) {
                        val startupBytes = piecePlanner?.startupBufferBytes ?: StreamingPiecePlanner.calculateStartupBufferBytes(target.length)
                        val startupEnd = minOf(target.length - 1, startupBytes - 1)
                        val headPieces = ((target.fileOffset + startupEnd) / target.pieceLength).toInt().coerceIn(target.firstPiece, target.lastPiece)
                        val isIndexedContainer = target.file.extension.equals("mkv", ignoreCase = true) ||
                            target.file.extension.equals("webm", ignoreCase = true) ||
                            target.file.extension.equals("mp4", ignoreCase = true)
                        val tailBytes = if (isIndexedContainer) {
                            piecePlanner?.initialTailBytes ?: StreamingPiecePlanner.calculateInitialTailBytes(target.length)
                        } else {
                            0L
                        }
                        val tailPieceStart = if (isIndexedContainer && tailBytes > 0L) {
                            piecePlanner?.initialTailPieceStart
                                ?: ((target.fileOffset + maxOf(0L, target.length - tailBytes)) / target.pieceLength).toInt().coerceIn(target.firstPiece, target.lastPiece)
                        } else {
                            target.lastPiece + 1
                        }
                        val resumePiece = piecePlanner?.calculateResumePiece(request.resumePositionMs, request.durationMs) ?: target.firstPiece
                        val resumePiecesEnd = if (resumePiece > target.firstPiece) {
                            minOf(resumePiece + StreamingPiecePlanner.RESUME_CRITICAL_PIECES, target.lastPiece + 1)
                        } else {
                            resumePiece
                        }

                        val requiredPieces = buildSet {
                            addAll(target.firstPiece..headPieces)
                            if (tailPieceStart <= target.lastPiece) {
                                addAll(tailPieceStart..target.lastPiece)
                            }
                            if (resumePiecesEnd > resumePiece) {
                                addAll(resumePiece until resumePiecesEnd)
                            }
                        }
                        val totalRequiredPieces = requiredPieces.size
                        val verifiedRequiredPieces = requiredPieces.count { tracker.isPieceVerified(it) }

                        if (totalRequiredPieces > 0) {
                            0.15f + 0.85f * (verifiedRequiredPieces.toFloat() / totalRequiredPieces.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0.15f
                        }
                    } else {
                        0.05f
                    }

                    updateBufferState(
                        TorrentBufferState(
                            infoHash = infoHash,
                            title = request.title,
                            state = currentState,
                            readyProgress = computedReadyProgress.coerceIn(0f, 1f),
                            totalProgress = totalProgress,
                            downloadSpeedBytes = downloadSpeed,
                            numSeeds = numSeeds,
                            numPeers = numPeers
                        )
                    )

                    val currentServer = streamServers[infoHash]
                    val serverNeedsRestart = readyNotified && (currentServer == null || !currentServer.isAlive() || !currentServer.isMediaFileAvailable())
                    val isReady = !isCheckingFiles && (!readyNotified || serverNeedsRestart) && target != null && tracker != null && run {
                        val startupBytes = piecePlanner?.startupBufferBytes ?: StreamingPiecePlanner.calculateStartupBufferBytes(target.length)
                        val startupEnd = minOf(target.length - 1, startupBytes - 1)
                        val headVerified = tracker.isRangeVerified(0, startupEnd)
                        val isIndexedContainer = target.file.extension.equals("mkv", ignoreCase = true) ||
                            target.file.extension.equals("webm", ignoreCase = true) ||
                            target.file.extension.equals("mp4", ignoreCase = true)
                        val tailBytes = if (isIndexedContainer) {
                            piecePlanner?.initialTailBytes ?: StreamingPiecePlanner.calculateInitialTailBytes(target.length)
                        } else {
                            0L
                        }
                        val tailVerified = if (isIndexedContainer && tailBytes > 0L) {
                            val tailStart = maxOf(0L, target.length - tailBytes)
                            tracker.isRangeVerified(tailStart, target.length - 1L)
                        } else {
                            true
                        }
                        val resumePiece = piecePlanner?.calculateResumePiece(request.resumePositionMs, request.durationMs) ?: target.firstPiece
                        val resumeVerified = if (resumePiece > target.firstPiece) {
                            (resumePiece until minOf(resumePiece + StreamingPiecePlanner.RESUME_CRITICAL_PIECES, target.lastPiece + 1)).all { p ->
                                tracker.isPieceVerified(p)
                            }
                        } else {
                            true
                        }
                        val fileReadyOnDisk = target.file.isFile && target.file.length() > 0L
                        headVerified && tailVerified && resumeVerified && fileReadyOnDisk
                    }

                    if (isReady) {
                        val server = VerifiedTorrentHttpServer(
                            mediaFile = target.file,
                            expectedLength = target.length,
                            accessToken = infoHash,
                            onRangeRequested = { start, end ->
                                if (!completed.get()) {
                                    val planner = piecePlanner
                                    if (planner != null) {
                                        val currentPiece = ((target.fileOffset + start) / target.pieceLength).toInt()
                                            .coerceIn(target.firstPiece, target.lastPiece)
                                        val isTail = planner.isTailProbe(start, end)
                                        val isUnverified = !tracker.isRangeVerified(start, end)
                                        // Keep the NanoHTTPD serving thread 100% lock-free on verified reads:
                                        // NEVER acquire sessionLock or invoke libtorrent JNI here, otherwise
                                        // ExoPlayer stalls in STATE_BUFFERING even with 80+ MB verified on disk.
                                        if (isTail) {
                                            if (isUnverified) {
                                                activeTailProbePieceStart.updateAndGet { prev ->
                                                    if (prev == -1) currentPiece else minOf(prev, currentPiece)
                                                }
                                                needsPriorityRebalance.set(true)
                                                lastAdaptiveModeCheckMs.set(0L)
                                            }
                                        } else {
                                            val prevByte = lastPlayheadByte.getAndSet(start.coerceIn(0L, target.length))
                                            val prevPiece = ((target.fileOffset + prevByte) / target.pieceLength).toInt()
                                                .coerceIn(target.firstPiece, target.lastPiece)
                                            val delta = currentPiece - prevPiece
                                            val isSeek = delta < 0 || delta > StreamingPiecePlanner.SEEK_JUMP_THRESHOLD_PIECES
                                            if (isSeek || isUnverified) {
                                                needsPriorityRebalance.set(true)
                                                lastAdaptiveModeCheckMs.set(0L)
                                            }
                                        }
                                    }
                                }
                            },
                            isRangeVerified = { start, end ->
                                if (completed.get()) {
                                    true
                                } else {
                                    var cachedBitfield: PieceIndexBitfield? = null
                                    var bitfieldQueried = false
                                    tracker.isRangeVerified(start, end) { p ->
                                        if (!bitfieldQueried) {
                                            bitfieldQueried = true
                                            cachedBitfield = synchronized(sessionLock) {
                                                if (sessionManager === manager && handle.isValid) {
                                                    try {
                                                        handle.status(TorrentHandle.QUERY_PIECES)?.pieces()
                                                    } catch (_: Throwable) {
                                                        null
                                                    }
                                                } else null
                                            }
                                        }
                                        cachedBitfield.hasPiece(p)
                                    }
                                }
                            },
                            awaitRangeVerified = { start, end, timeoutMs ->
                                if (completed.get()) {
                                    true
                                } else {
                                    var cachedBitfield: PieceIndexBitfield? = null
                                    var lastBitfieldFetchTime = 0L
                                    tracker.awaitRange(start, end, timeoutMs) { p ->
                                        val now = System.currentTimeMillis()
                                        val bitfield = if (cachedBitfield != null && (now - lastBitfieldFetchTime < 50L)) {
                                            cachedBitfield
                                        } else {
                                            synchronized(sessionLock) {
                                                if (sessionManager === manager && handle.isValid) {
                                                    try {
                                                        handle.status(TorrentHandle.QUERY_PIECES)?.pieces()
                                                    } catch (_: Throwable) {
                                                        null
                                                    }
                                                } else null
                                            }?.also {
                                                cachedBitfield = it
                                                lastBitfieldFetchTime = now
                                            }
                                        }
                                        bitfield.hasPiece(p)
                                    }
                                }
                            }
                        )
                        val port = server.startServer()
                        val castUrl = try {
                            server.lanUrl()
                        } catch (_: Exception) {
                            null
                        }
                        streamServers[infoHash]?.stop()
                        streamServers[infoHash] = server

                        // Now that initial buffer is verified and ready, keep SEQUENTIAL_DOWNLOAD active
                        // in STRICT_SEQUENTIAL mode (ahead-of-playhead DEFAULT, behind-playhead LOW,
                        // immediate window TOP_PRIORITY/SIX + staggered deadlines) until the dynamic
                        // adaptive loop sees a healthy bitrate-scaled contiguous runway AND speed headroom.
                        // Guard with `!readyNotified` so mid-playback HTTP server restarts preserve live playhead,
                        // current download mode, and the active sequential window.
                        if (!readyNotified) {
                            synchronized(sessionLock) {
                                if (sessionManager === manager && handle.isValid) {
                                    val transitioned = transitionToPostStartupStreaming(
                                        readyNotified = readyNotified,
                                        planner = piecePlanner,
                                        tracker = tracker,
                                        totalPieces = target.totalPieces,
                                        firstPiece = target.firstPiece,
                                        lastPiece = target.lastPiece,
                                        fileLength = target.length,
                                        pieceLength = target.pieceLength,
                                        resumePositionMs = request.resumePositionMs,
                                        durationMs = request.durationMs,
                                        lastPlayheadByte = lastPlayheadByte,
                                        currentDownloadMode = currentDownloadMode,
                                        ensureSequentialDownload = {
                                            try { handle.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD) } catch (_: Throwable) {}
                                        },
                                        applyPriorities = { priorities ->
                                            try { handle.prioritizePieces(priorities) } catch (_: Throwable) {}
                                        },
                                        setPiecePriority = { piece, priority ->
                                            try { handle.piecePriority(piece, priority) } catch (_: Throwable) {}
                                        },
                                        setPieceDeadline = { piece, deadline ->
                                            try { handle.setPieceDeadline(piece, deadline) } catch (_: Throwable) {}
                                        }
                                    )
                                    if (transitioned != null) {
                                        val nowReady = System.currentTimeMillis()
                                        lastAdaptiveModeCheckMs.set(nowReady)
                                        lastPriorityModeTransitionMs = nowReady
                                        Log.i(
                                            TAG,
                                            "Startup ready for $infoHash; entering STRICT_SEQUENTIAL mode (window=${transitioned.first}..${transitioned.second})"
                                        )
                                    }
                                }
                            }
                        }


                        val playerIntent = Intent(this@TorrentDownloadService, LocalPlayerActivity::class.java)
                            .putExtra(LocalPlayerActivity.EXTRA_STREAM_URL, server.localUrl())
                            .putExtra(LocalPlayerActivity.EXTRA_CAST_URL, castUrl)
                            .putExtra(LocalPlayerActivity.EXTRA_INFO_HASH, infoHash)
                            .putExtra(LocalPlayerActivity.EXTRA_FILE_PATH, target.file.absolutePath)
                            .putExtra(LocalPlayerActivity.EXTRA_PARTIAL_TORRENT_STREAM, true)
                            .putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, request.castWhenReady)
                            .putExtra(LocalPlayerActivity.EXTRA_MIME_TYPE, target.file.mediaMimeType())
                            .putExtra(LocalPlayerActivity.EXTRA_TITLE, request.title)
                            .putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, request.seriesId)
                            .putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, request.seasonNumber)
                            .putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, request.episodeNumber)
                            .putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, request.movieId)
                            .putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, request.imdbId)
                            .putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, request.posterUrl)
                            .apply {
                                if (request.nextEpisodeInfo != null) {
                                    putStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO, request.nextEpisodeInfo)
                                }
                            }
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        readyPlayerIntent = playerIntent
                        readyPlayerIntents[infoHash] = playerIntent
                        readyServerPort = port
                        updateBufferState(
                            TorrentBufferState(
                                infoHash = infoHash,
                                title = request.title,
                                state = STATE_READY,
                                readyProgress = 1.0f,
                                totalProgress = totalProgress,
                                downloadSpeedBytes = downloadSpeed,
                                numSeeds = numSeeds,
                                numPeers = numPeers
                            )
                        )
                        updateDownloadRecord(request, STATE_READY, progress, target.file.absolutePath, numSeeds, numPeers)
                        lastReportedState = STATE_READY
                        lastReportedProgress = progress
                        lastDbUpdateTime = System.currentTimeMillis()
                        if (openWhenReadyHashes.remove(infoHash)) {
                            dispatchReadyStreamLaunch(playerIntent)
                        }
                        readyNotified = true
                    }
                    if (!isCheckingFiles && progress == 100 && activeStatus.totalWanted() > 0L && activeStatus.totalWantedDone() >= activeStatus.totalWanted()) {
                        val playableFile = target?.file
                            ?: findLargestVideoFile(downloadDirectory)
                            ?: throw IllegalStateException("The completed torrent contains no supported video file")
                        completed.set(true)
                        pieceTracker?.setAllVerified()
                        updateDownloadRecord(request, STATE_COMPLETED, 100, playableFile.absolutePath, 0, 0)
                        updateBufferState(
                            TorrentBufferState(
                                infoHash = infoHash,
                                title = request.title,
                                state = STATE_COMPLETED,
                                readyProgress = 1.0f,
                                totalProgress = 1.0f,
                                downloadSpeedBytes = 0L,
                                numSeeds = 0,
                                numPeers = 0
                            )
                        )

                        if (playableFile.extension.equals("mkv", ignoreCase = true)) {
                            val mp4File = File(playableFile.parentFile, "${playableFile.nameWithoutExtension}.mp4")
                            if (mp4File.isFile) {
                                try {
                                    mp4File.delete()
                                    Log.i(TAG, "Deleted legacy remuxed MP4 file: ${mp4File.name}")
                                } catch (_: Exception) {}
                            }
                        }

                        // ZERO SEEDING MANDATE: completely terminate native torrent session
                        manager.removeListener(alertListener)
                        stopSessionManager()
                        return
                    }
                    if (pausedInfoHash == infoHash) {
                        updateDownloadRecord(
                            request,
                            STATE_PAUSED,
                            progress,
                            mediaTarget?.file?.absolutePath,
                            numSeeds,
                            numPeers
                        )
                        return
                    }
                }
                val pollDelay = if (!readyNotified) 200L else 1000L
                val step = 100L
                var elapsed = 0L
                while (elapsed < pollDelay) {
                    if (pausedInfoHash == infoHash ||
                        request.infoHash in deletedActiveHashes ||
                        request.infoHash.lowercase(Locale.ROOT) in _deletingHashes
                    ) {
                        return
                    }
                    if (needsPriorityRebalance.get()) break
                    delay(step)
                    elapsed += step
                }
            }
        } finally {
            _streamProgressSources.remove(infoHash.lowercase(Locale.ROOT))
            try { manager.removeListener(alertListener) } catch (_: Exception) {}
        }
    }

    /**
     * Converts a hexadecimal or Base32 BTIH from a magnet link to normalized hexadecimal.
     *
     * @param magnetUri Magnet URI to inspect.
     * @return Lowercase hexadecimal BTIH or `null` when the hash is unsupported.
     */
    private fun parseHexInfoHash(magnetUri: String): String? = Companion.parseHexInfoHash(magnetUri)

    /**
     * Selects the supported video file matching the requested episode title from resolved torrent metadata.
     *
     * @param handle Active libtorrent handle.
     * @param directory Private torrent payload directory.
     * @param title User-visible media title containing season and episode info.
     * @return Selected video file and its piece geometry, or `null` until metadata is available.
     */
    private fun findMediaTarget(
        handle: org.libtorrent4j.TorrentHandle,
        directory: File,
        title: String = ""
    ): MediaTarget? {
        val torrentInfo = handle.torrentFile()?.takeIf { it.isValid } ?: return null
        val files = torrentInfo.files()
        val videoExtensions = setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts")
        val videoIndices = (0 until files.numFiles())
            .filter { files.fileName(it).substringAfterLast('.', "").lowercase() in videoExtensions }

        if (videoIndices.isEmpty()) return null

        val targetIndex = videoIndices.firstOrNull { index ->
            matchesTitleEpisode(files.fileName(index), title)
        } ?: videoIndices.maxByOrNull(files::fileSize) ?: return null

        val path = File(files.filePath(targetIndex, directory.absolutePath))
        val firstPiece = files.pieceIndexAtFile(targetIndex)
        val lastPiece = files.lastPieceIndexAtFile(targetIndex)
        return MediaTarget(
            file = path,
            fileIndex = targetIndex,
            fileCount = files.numFiles(),
            length = files.fileSize(targetIndex),
            fileOffset = files.fileOffset(targetIndex),
            pieceLength = files.pieceLength(),
            firstPiece = firstPiece,
            lastPiece = lastPiece,
            totalPieces = maxOf(torrentInfo.numPieces(), lastPiece + 1)
        )
    }

    private fun matchesTitleEpisode(fileName: String, title: String): Boolean {
        if (title.isBlank()) return false
        val sEPattern = Regex("""[sS](\d{1,2})[eE](\d{1,2})""", RegexOption.IGNORE_CASE)
        val titleMatch = sEPattern.find(title)
        if (titleMatch != null) {
            val ts = titleMatch.groupValues[1]
            val te = titleMatch.groupValues[2]
            val fileMatch = sEPattern.find(fileName)
            if (fileMatch != null) {
                val fs = fileMatch.groupValues[1]
                val fe = fileMatch.groupValues[2]
                if (ts.toInt() == fs.toInt() && te.toInt() == fe.toInt()) return true
            }
        }

        val epNumRegex = Regex("""[eE](\d{1,2})""", RegexOption.IGNORE_CASE)
        val titleEpMatch = epNumRegex.find(title)
        if (titleEpMatch != null) {
            val te = titleEpMatch.groupValues[1].toInt()
            val fileEpMatch = epNumRegex.find(fileName)
            if (fileEpMatch != null) {
                val fe = fileEpMatch.groupValues[1].toInt()
                if (te == fe) return true
            }
        }

        return false
    }

    /**
     * Requires an initial contiguous span of complete, hash-verified pieces.
     *
     * @param handle Active libtorrent handle.
     * @param target Selected video and its piece geometry.
     * @return Whether at least the startup buffer is safe to offer.
     */
    private fun hasVerifiedBuffer(
        handle: org.libtorrent4j.TorrentHandle,
        target: MediaTarget
    ): Boolean {
        val startupBytes = StreamingPiecePlanner.calculateStartupBufferBytes(target.length)
        val startupEnd = minOf(target.length - 1, startupBytes - 1)
        return isVerifiedRange(handle, target, 0, startupEnd)
    }

    /**
     * Checks every torrent piece that overlaps a requested range before serving any bytes.
     *
     * @param handle Active libtorrent handle.
     * @param target Selected video and its piece geometry.
     * @param start Inclusive byte offset within the video.
     * @param end Inclusive byte offset within the video.
     * @return Whether every overlapping piece has passed libtorrent's hash check.
     */
    private fun isVerifiedRange(
        handle: TorrentHandle,
        target: MediaTarget,
        start: Long,
        end: Long
    ): Boolean = synchronized(sessionLock) {
        if (start < 0 || end !in start until target.length || !handle.isValid) {
            return@synchronized false
        }
        val firstPiece = ((target.fileOffset + start) / target.pieceLength).toInt()
        val lastPiece = ((target.fileOffset + end) / target.pieceLength).toInt()
        val piecesBitfield = try {
            handle.status(TorrentHandle.QUERY_PIECES)?.pieces()
        } catch (_: Throwable) {
            null
        } ?: return@synchronized false
        (firstPiece..lastPiece).all { p -> piecesBitfield.hasPiece(p) }
    }

    /**
     * Finds the largest supported video file after the entire download is verified.
     *
     * @param directory Completed torrent storage directory.
     * @return Largest readable video candidate, or `null` if no supported video exists.
     */
    private fun findLargestVideoFile(directory: File): File? {
        val supportedExtensions = setOf("mkv", "mp4", "m4v", "avi", "mov", "webm", "ts")
        return directory.walkTopDown()
            .filter { file ->
                file.isFile && file.extension.lowercase(Locale.ROOT) in supportedExtensions
            }
            .maxByOrNull(File::length)
    }

    /**
     * Stores the latest durable local job state without touching cloud history.
     *
     * @param request Transfer metadata persisted with the state.
     * @param state Current local transfer state.
     * @param progress Verified torrent progress percentage.
     * @param mediaPath Selected video file path, if torrent metadata is available.
     */
    private suspend fun updateDownloadRecord(
        request: DownloadRequest,
        state: String,
        progress: Int,
        mediaPath: String?,
        numSeeds: Int = 0,
        numPeers: Int = 0
    ) {
        val normalizedHash = request.infoHash.trim().lowercase(Locale.ROOT)
        if (request.infoHash in deletedActiveHashes ||
            normalizedHash in deletedActiveHashes ||
            normalizedHash in _deletingHashes
        ) {
            return
        }
        val existing = torrentDownloadDao.get(request.infoHash)
        val sId = if (request.seriesId > 0) request.seriesId else existing?.seriesId
        val sNum = if (request.seasonNumber > 0) request.seasonNumber else existing?.seasonNumber
        val eNum = if (request.episodeNumber > 0) request.episodeNumber else existing?.episodeNumber
        val mId = if (request.movieId > 0) request.movieId else existing?.movieId
        val imdb = request.imdbId ?: existing?.imdbId
        val poster = if (!request.posterUrl.isNullOrBlank()) request.posterUrl else existing?.posterUrl

        torrentDownloadDao.upsert(
            TorrentDownload(
                infoHash = request.infoHash,
                magnetUri = request.magnetUri,
                title = request.title,
                state = state,
                progressPercent = progress,
                mediaPath = mediaPath ?: existing?.mediaPath,
                castWhenReady = request.castWhenReady,
                updatedAtMillis = System.currentTimeMillis(),
                seriesId = sId,
                seasonNumber = sNum,
                episodeNumber = eNum,
                movieId = mId,
                imdbId = imdb,
                numSeeds = numSeeds,
                numPeers = numPeers,
                posterUrl = poster
            )
        )
    }

    /**
     * Changes a persisted transfer's state while preserving its progress and file path.
     * Never downgrades an already completed torrent to paused.
     *
     * @param infoHash Stable local job identifier.
     * @param state New transfer state.
     */
    private suspend fun updateDownloadState(infoHash: String, state: String) {
        val normalizedHash = infoHash.trim().lowercase(Locale.ROOT)
        if (infoHash in deletedActiveHashes ||
            normalizedHash in deletedActiveHashes ||
            normalizedHash in _deletingHashes
        ) {
            return
        }
        torrentDownloadDao.get(infoHash)?.let { download ->
            if (state == STATE_PAUSED &&
                (download.state == STATE_COMPLETED || download.state == STATE_FAILED)
            ) {
                return
            }
            torrentDownloadDao.upsert(
                download.copy(state = state, updatedAtMillis = System.currentTimeMillis())
            )
        }
    }

    /** Stops and clears the active native session without racing service teardown, persisting warm DHT state. */
    private suspend fun stopSessionManager() {
        withContext(Dispatchers.IO) {
            val manager = synchronized(sessionLock) {
                val m = sessionManager
                sessionManager = null
                m
            } ?: return@withContext
            try {
                TorrentSessionConfig.saveSessionState(
                    manager = manager,
                    sessionStateFile = TorrentSessionConfig.resolveSessionStateFile(filesDir)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Error saving SessionManager state", e)
            }
            try {
                manager.stop()
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping SessionManager", e)
            }
        }
    }

    /**
     * One queued transfer with the original magnet URI and user-visible title.
     *
     * @property infoHash Normalized info hash used by persistence and file storage.
     * @property magnetUri Magnet URI submitted by the selected movie or episode release.
     * @property title Display title used in progress and completion notifications.
     * @property castWhenReady Whether this job should expose a Cast route when ready.
     */
    private data class DownloadRequest(
        val infoHash: String,
        val magnetUri: String,
        val title: String,
        var castWhenReady: Boolean,
        val nextEpisodeInfo: ArrayList<String>? = null,
        val seriesId: Int = 0,
        val seasonNumber: Int = 0,
        val episodeNumber: Int = 0,
        val movieId: Int = 0,
        val imdbId: String? = null,
        val resumePositionMs: Long = 0L,
        val durationMs: Long = 0L,
        val posterUrl: String? = null
    )

    /**
     * Video file location and torrent piece geometry used by the verified-range server.
     *
     * @property file Local libtorrent storage path.
     * @property fileIndex Index in the torrent file tree.
     * @property fileCount Number of torrent files for priority setup.
     * @property length Exact video file length from torrent metadata.
     * @property fileOffset Absolute byte offset in the concatenated torrent data.
     * @property pieceLength Torrent piece size in bytes.
     * @property firstPiece First piece intersecting the video file.
     * @property lastPiece Last piece intersecting the video file.
     */
    private data class MediaTarget(
        val file: File,
        val fileIndex: Int,
        val fileCount: Int,
        val length: Long,
        val fileOffset: Long,
        val pieceLength: Int,
        val firstPiece: Int,
        val lastPiece: Int,
        val totalPieces: Int = lastPiece + 1
    )

    /**
     * This service is started explicitly and does not expose a binder.
     *
     * @param intent Ignored binding intent.
     * @return Always `null`; clients use explicit start requests.
     */
    override fun onBind(intent: Intent?): IBinder? = null

    /** Stops owned coroutines and closes the native session when the service is destroyed. */
    override fun onDestroy() {
        releaseLocks()
        _streamProgressSources.clear()
        serviceScope.cancel()
        Thread { runBlockingStopSession() }.start()
        super.onDestroy()
    }

    /** Closes the session from the teardown helper thread without blocking the main thread. */
    private fun runBlockingStopSession() {
        val manager = synchronized(sessionLock) {
            val m = sessionManager
            sessionManager = null
            m
        } ?: return
        try {
            TorrentSessionConfig.saveSessionState(
                manager = manager,
                sessionStateFile = TorrentSessionConfig.resolveSessionStateFile(filesDir)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Error saving SessionManager state during destroy", e)
        }
        try {
            manager.stop()
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping SessionManager during destroy", e)
        }
    }

    companion object {
        /** Foreground transfer action. */
        const val ACTION_DOWNLOAD = "com.martinrevert.latorrentola.action.DOWNLOAD_TORRENT"
        /** Pause active-transfer command. */
        const val ACTION_PAUSE = "com.martinrevert.latorrentola.action.PAUSE_TORRENT"
        /** Resume active-transfer command. */
        const val ACTION_RESUME = "com.martinrevert.latorrentola.action.RESUME_TORRENT"
        /** Open a locally downloaded torrent once its startup buffer is ready. */
        const val ACTION_PLAY_STREAM = "com.martinrevert.latorrentola.action.PLAY_TORRENT_STREAM"
        /** Pause all active and queued transfers. */
        const val ACTION_PAUSE_ALL = "com.martinrevert.latorrentola.action.PAUSE_ALL"

        fun pauseActiveTransfers(context: Context) {
            val intent = Intent(context, TorrentDownloadService::class.java).apply {
                action = ACTION_PAUSE_ALL
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                Log.w("TorrentDownloadService", "Failed to send PAUSE_ALL to TorrentDownloadService", e)
            }
        }
        /** Remove a local transfer command. */
        const val ACTION_DELETE = "com.martinrevert.latorrentola.action.DELETE_TORRENT"
        /** Storage volume unmounted or ejected while transfers may be active. */
        const val ACTION_STORAGE_UNMOUNTED = "com.martinrevert.latorrentola.action.STORAGE_UNMOUNTED"
        /** Magnet URI intent extra. */
        const val EXTRA_MAGNET_URI = "torrent_magnet_uri"
        /** User-visible content title intent extra. */
        const val EXTRA_TITLE = "torrent_title"
        /** Whether to show the Cast action after a verified startup buffer is ready. */
        const val EXTRA_CAST_WHEN_READY = "torrent_cast_when_ready"
        /** Whether to auto-open the player when the verified startup buffer is ready. */
        const val EXTRA_AUTO_OPEN_PLAYER = "torrent_auto_open_player"
        /** MIME type of the selected video file. */
        const val EXTRA_MIME_TYPE = "torrent_media_mime_type"
        /** Info-hash extra used by job control commands. */
        const val EXTRA_INFO_HASH = "torrent_info_hash"
        /** Series ID extra. */
        const val EXTRA_SERIES_ID = "torrent_series_id"
        /** Season number extra. */
        const val EXTRA_SEASON_NUMBER = "torrent_season_number"
        /** Episode number extra. */
        const val EXTRA_EPISODE_NUMBER = "torrent_episode_number"
        /** Movie ID extra. */
        const val EXTRA_MOVIE_ID = "torrent_movie_id"
        /** Canonical IMDb ID extra (e.g. "tt0111161" or "tt0944947"). */
        const val EXTRA_IMDB_ID = "torrent_imdb_id"
        /** Poster URL extra. */
        const val EXTRA_POSTER_URL = "torrent_poster_url"
        /** Next episode information passed along for quality selection upon completion. */
        const val EXTRA_NEXT_EPISODE_INFO = "extra_next_episode_info"
        /** Stop serving a torrent after the player closes. */
        const val ACTION_STOP_STREAM = "com.martinrevert.latorrentola.action.STOP_STREAM"
        /** Private application files subdirectory for completed and partial transfers. */
        const val TORRENT_DIRECTORY = "torrent_downloads"
        /** RFC 4648 alphabet used by magnet BTIH Base32 hashes. */
        const val BASE32_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        /** Log tag used for native torrent failures. */
        const val TAG = "TorrentDownloadService"
        /** Locally queued transfer state. */
        const val STATE_QUEUED = "QUEUED"
        /** Libtorrent is verifying existing partial files on disk before resuming download. */
        const val STATE_CHECKING = "CHECKING"
        /** Active transfer state. */
        const val STATE_DOWNLOADING = "DOWNLOADING"
        /** Torrent metadata is available and the video buffer is being acquired. */
        const val STATE_BUFFERING = "BUFFERING"
        /** At least the contiguous startup buffer has verified. */
        const val STATE_READY = "READY"
        /** User-paused transfer state. */
        const val STATE_PAUSED = "PAUSED"
        /** Fully downloaded and verified state. */
        const val STATE_COMPLETED = "COMPLETED"
        /** Transfer failed and is available for an explicit retry. */
        const val STATE_FAILED = "FAILED"
        /** Minimum verified startup buffer before playback may be offered (8 MB minimum). */
        const val STARTUP_BUFFER_BYTES = 8L * 1024L * 1024L

        private data class ActiveTorrentStreamSource(
            val tracker: VerifiedPieceTracker,
            val fileOffset: Long,
            val fileLength: Long,
            val pieceLength: Int,
            val firstPiece: Int,
            val lastPiece: Int
        )

        private val _readyPlayerIntents = ConcurrentHashMap<String, Intent>()
        private val _streamServers = ConcurrentHashMap<String, VerifiedTorrentHttpServer>()
        private val _streamProgressSources = ConcurrentHashMap<String, ActiveTorrentStreamSource>()
        private val _openWhenReadyHashes = ConcurrentHashMap.newKeySet<String>()
        private val _deletingHashes = ConcurrentHashMap.newKeySet<String>()
        private val _failureReasons = MutableStateFlow<Map<String, String>>(emptyMap())
        val failureReasons: StateFlow<Map<String, String>> = _failureReasons.asStateFlow()

        internal fun recordFailureReason(infoHash: String, reason: String) {
            val normalized = infoHash.trim().lowercase(Locale.ROOT)
            if (normalized.isBlank() || reason.isBlank()) return
            _failureReasons.getAndUpdate { it + (normalized to reason) }
        }

        internal fun clearFailureReason(infoHash: String) {
            val normalized = infoHash.trim().lowercase(Locale.ROOT)
            if (normalized.isBlank()) return
            _failureReasons.getAndUpdate { if (normalized in it) it - normalized else it }
        }

        internal fun isCheckingTorrentState(state: TorrentStatus.State?): Boolean =
            isCheckingTorrentStateName(state?.name)

        @VisibleForTesting
        internal fun isCheckingTorrentStateName(stateName: String?): Boolean =
            stateName == "CHECKING_FILES" || stateName == "CHECKING_RESUME_DATA"

        @VisibleForTesting
        internal fun resolveTransferState(
            readyIntentPresent: Boolean,
            isCheckingFiles: Boolean,
            hasMediaTarget: Boolean
        ): String = when {
            isCheckingFiles -> STATE_CHECKING
            readyIntentPresent -> STATE_READY
            !hasMediaTarget -> STATE_DOWNLOADING
            else -> STATE_BUFFERING
        }
        @Volatile
        private var _sessionManager: SessionManager? = null
        private val _sessionLock = Any()

        fun getReadyPlayerIntent(infoHash: String): Intent? =
            _readyPlayerIntents[infoHash.trim().lowercase(Locale.ROOT)] ?: _readyPlayerIntents[infoHash]

        /**
         * Returns `true` when [infoHash] has an active loopback HTTP stream server whose backing
         * media file is available on disk.
         */
        fun isReadyStreamAlive(infoHash: String): Boolean {
            if (infoHash.isBlank()) return false
            val normalizedHash = infoHash.trim().lowercase(Locale.ROOT)
            val server = _streamServers[normalizedHash] ?: _streamServers[infoHash] ?: return false
            return server.isAlive() && server.isMediaFileAvailable()
        }

        @VisibleForTesting
        internal fun clearOtherStreamEntries(exceptInfoHash: String?) {
            val normalizedExcept = exceptInfoHash?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotBlank() }
            for (key in _streamServers.keys.toList()) {
                if (normalizedExcept == null || !key.equals(normalizedExcept, ignoreCase = true)) {
                    _streamServers.remove(key)?.stop()
                }
            }
            for (key in _readyPlayerIntents.keys.toList()) {
                if (normalizedExcept == null || !key.equals(normalizedExcept, ignoreCase = true)) {
                    _readyPlayerIntents.remove(key)
                }
            }
            for (key in _streamProgressSources.keys.toList()) {
                if (normalizedExcept == null || !key.equals(normalizedExcept, ignoreCase = true)) {
                    _streamProgressSources.remove(key)
                }
            }
            for (key in _openWhenReadyHashes.toList()) {
                if (normalizedExcept == null || !key.equals(normalizedExcept, ignoreCase = true)) {
                    _openWhenReadyHashes.remove(key)
                }
            }
        }

        /**
         * Returns a live, non-blocking snapshot of the contiguous verified torrent frontier and active
         * HTTP byte delivery offset for [infoHash], or `null` if not actively tracked in memory.
         */
        fun queryStreamProgressSnapshot(
            infoHash: String,
            estimatedAnchorFraction: Float
        ): com.martinrevert.latorrentola.ui.player.TorrentStreamProgressSnapshot? {
            if (infoHash.isBlank()) return null
            val normalizedHash = infoHash.lowercase(Locale.ROOT)
            val source = _streamProgressSources[normalizedHash] ?: return null
            val server = _streamServers[normalizedHash] ?: _streamServers[infoHash]
            val servedByte = server?.takeIf { it.isAlive() }?.lastServedByteOffset ?: 0L
            val anchorByte = if (servedByte > 0L) {
                servedByte.coerceIn(0L, source.fileLength)
            } else {
                (estimatedAnchorFraction.coerceIn(0f, 1f).toDouble() * source.fileLength.toDouble())
                    .toLong()
                    .coerceIn(0L, source.fileLength)
            }
            val progress = source.tracker.snapshotProgress(
                fromByteInFile = anchorByte,
                fileLength = source.fileLength,
                firstPiece = source.firstPiece,
                lastPiece = source.lastPiece,
                fileOffset = source.fileOffset,
                pieceLength = source.pieceLength
            )
            return com.martinrevert.latorrentola.ui.player.TorrentStreamProgressSnapshot(
                fileLength = source.fileLength,
                contiguousVerifiedEndByte = progress.contiguousVerifiedEndByte,
                lastServedByteOffset = servedByte,
                isCompleted = progress.isAllVerified,
                verifiedByteRanges = progress.verifiedByteRanges
            )
        }

        /**
         * Returns `(lastServedByteOffset, mediaLengthBytes)` for an active HTTP stream server
         * serving [infoHash] (including completed torrents), or `null` if no server is alive.
         */
        fun queryActiveServerProgress(infoHash: String): Pair<Long, Long>? {
            if (infoHash.isBlank()) return null
            val normalizedHash = infoHash.lowercase(Locale.ROOT)
            val server = (_streamServers[normalizedHash] ?: _streamServers[infoHash])
                ?.takeIf { it.isAlive() && it.mediaLengthBytes > 0L }
                ?: return null
            return server.lastServedByteOffset to server.mediaLengthBytes
        }

        @VisibleForTesting
        internal fun registerTestStreamServer(infoHash: String, server: VerifiedTorrentHttpServer) {
            _streamServers[infoHash.lowercase(Locale.ROOT)] = server
        }

        @VisibleForTesting
        internal fun registerTestStreamSource(
            infoHash: String,
            tracker: VerifiedPieceTracker,
            fileOffset: Long,
            fileLength: Long,
            pieceLength: Int,
            firstPiece: Int,
            lastPiece: Int
        ) {
            _streamProgressSources[infoHash.lowercase(Locale.ROOT)] = ActiveTorrentStreamSource(
                tracker = tracker,
                fileOffset = fileOffset,
                fileLength = fileLength,
                pieceLength = pieceLength,
                firstPiece = firstPiece,
                lastPiece = lastPiece
            )
        }

        @VisibleForTesting
        internal fun registerTestReadyPlayerIntent(infoHash: String, intent: Intent) {
            _readyPlayerIntents[infoHash.trim().lowercase(Locale.ROOT)] = intent
        }

        @VisibleForTesting
        internal fun registerTestOpenWhenReadyHash(infoHash: String) {
            _openWhenReadyHashes.add(infoHash.trim().lowercase(Locale.ROOT))
        }

        @VisibleForTesting
        internal fun isTestOpenWhenReadyHash(infoHash: String): Boolean =
            _openWhenReadyHashes.contains(infoHash.trim().lowercase(Locale.ROOT))

        @VisibleForTesting
        internal fun isDeletingHashForTesting(infoHash: String): Boolean =
            infoHash.trim().lowercase(Locale.ROOT) in _deletingHashes

        @VisibleForTesting
        internal fun clearTestStreamTracking() {
            _streamProgressSources.clear()
            _streamServers.values.forEach {
                try { it.stop() } catch (_: Throwable) {}
            }
            _streamServers.clear()
            _readyPlayerIntents.clear()
            _openWhenReadyHashes.clear()
            _pendingReadyStreamIntent.value = null
            _deletingHashes.clear()
            _failureReasons.value = emptyMap()
        }

        private val _readyStreamEvents = MutableSharedFlow<Intent>(replay = 0, extraBufferCapacity = 10)
        val readyStreamEvents: SharedFlow<Intent> = _readyStreamEvents.asSharedFlow()

        private val _pendingReadyStreamIntent = MutableStateFlow<Intent?>(null)
        val pendingReadyStreamIntent: StateFlow<Intent?> = _pendingReadyStreamIntent.asStateFlow()

        fun consumePendingReadyStreamIntent(): Intent? = _pendingReadyStreamIntent.getAndUpdate { null }

        fun clearPendingReadyStreamIntent() {
            _pendingReadyStreamIntent.value = null
        }

        internal fun clearPendingReadyStreamIntentForHash(infoHash: String) {
            if (infoHash.isBlank()) return
            _pendingReadyStreamIntent.getAndUpdate { pending ->
                val pendingHash = pending?.getStringExtra(LocalPlayerActivity.EXTRA_INFO_HASH)
                if (pendingHash != null && pendingHash.equals(infoHash, ignoreCase = true)) {
                    null
                } else {
                    pending
                }
            }
        }

        internal fun clearPendingReadyStreamIntentExcept(exceptInfoHash: String?) {
            val normalizedExcept = exceptInfoHash?.trim()?.takeIf { it.isNotBlank() }
            if (normalizedExcept == null) {
                _pendingReadyStreamIntent.value = null
                return
            }
            _pendingReadyStreamIntent.getAndUpdate { pending ->
                val pendingHash = pending?.getStringExtra(LocalPlayerActivity.EXTRA_INFO_HASH)
                if (pendingHash == null || !pendingHash.equals(normalizedExcept, ignoreCase = true)) {
                    null
                } else {
                    pending
                }
            }
        }

        internal const val DEFAULT_DB_UPDATE_INTERVAL_MS = 5_000L
        internal const val READY_DB_UPDATE_INTERVAL_MS = 60_000L

        @VisibleForTesting
        internal fun shouldPersistDownloadRecord(
            currentState: String,
            lastReportedState: String,
            progress: Int,
            lastReportedProgress: Int,
            elapsedSinceLastUpdateMs: Long
        ): Boolean {
            if (currentState != lastReportedState) return true
            if (currentState == STATE_READY) {
                return elapsedSinceLastUpdateMs >= READY_DB_UPDATE_INTERVAL_MS
            }
            return progress != lastReportedProgress ||
                elapsedSinceLastUpdateMs >= DEFAULT_DB_UPDATE_INTERVAL_MS
        }

        @VisibleForTesting
        internal fun resolveEffectivePlayheadByte(
            requestedByte: Long,
            servedByte: Long,
            forceRebalance: Boolean,
            fileLength: Long
        ): Long {
            val safeRequested = requestedByte.coerceIn(0L, maxOf(0L, fileLength))
            val useServedByte = !forceRebalance &&
                servedByte in safeRequested..(safeRequested + VerifiedTorrentHttpServer.VERIFIED_CHUNK_BYTES)
            return (if (useServedByte) servedByte else safeRequested)
                .coerceIn(0L, maxOf(0L, fileLength))
        }

        @VisibleForTesting
        internal fun applyStartupPlanPriorities(
            plan: StreamingPlan,
            setPiecePriority: (Int, Priority) -> Unit,
            setPieceDeadline: (Int, Int) -> Unit
        ) {
            for (p in plan.piecesToPrioritize) {
                val priority = plan.piecePriorities[p] ?: Priority.TOP_PRIORITY
                setPiecePriority(p, priority)
                val deadline = plan.deadlines[p]
                if (deadline != null) {
                    setPieceDeadline(p, deadline)
                }
            }
        }

        @VisibleForTesting
        internal fun shouldRunFullAdaptiveBatch(
            shouldTransition: Boolean,
            forceRebalance: Boolean,
            lastBalancedPlayheadPiece: Int,
            activePlayheadPiece: Int
        ): Boolean = shouldTransition ||
            forceRebalance ||
            lastBalancedPlayheadPiece == -1 ||
            activePlayheadPiece < lastBalancedPlayheadPiece ||
            (activePlayheadPiece - lastBalancedPlayheadPiece) > StreamingPiecePlanner.SEEK_JUMP_THRESHOLD_PIECES

        @VisibleForTesting
        internal fun computeIncrementalWindowUpdates(
            firstPiece: Int,
            previousBalancedPiece: Int,
            activePlayheadPiece: Int,
            prevNearEnd: Int,
            nearWindowEnd: Int,
            prevMedEnd: Int,
            mediumWindowEnd: Int
        ): Triple<IntRange, IntRange, IntRange> {
            val behindRange = if (previousBalancedPiece in firstPiece until activePlayheadPiece) {
                previousBalancedPiece until activePlayheadPiece
            } else {
                IntRange.EMPTY
            }
            val nearUpdateRange = maxOf(prevNearEnd + 1, activePlayheadPiece)..nearWindowEnd
            val medUpdateRange = maxOf(prevMedEnd + 1, nearWindowEnd + 1)..mediumWindowEnd
            return Triple(behindRange, nearUpdateRange, medUpdateRange)
        }

        @VisibleForTesting
        internal fun applyTailProbeDeadlines(
            tailStart: Int,
            firstPiece: Int,
            lastPiece: Int,
            isPieceVerified: (Int) -> Boolean,
            setPieceDeadline: (Int, Int) -> Unit
        ) {
            if (tailStart !in firstPiece..lastPiece) return
            var tailRank = 0
            for (p in tailStart..lastPiece) {
                if (!isPieceVerified(p)) {
                    val tailDeadline = minOf(StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS + (tailRank * 75), 1200)
                    setPieceDeadline(p, tailDeadline)
                    tailRank++
                }
            }
        }

        @VisibleForTesting
        internal fun buildAdaptivePiecePriorities(
            totalPieces: Int,
            firstPiece: Int,
            lastPiece: Int,
            activeWindowStart: Int,
            activeWindowEnd: Int,
            activeTailProbeStart: Int,
            mode: StreamingDownloadMode,
            isPieceVerified: (Int) -> Boolean,
            emergencyHeadCount: Int = StreamingPiecePlanner.CRITICAL_HEAD_PIECES,
            mediumWindowEnd: Int = activeWindowEnd
        ): Array<Priority> {
            val safeTotal = maxOf(totalPieces, lastPiece + 1).coerceAtLeast(0)
            val priorities = Array(safeTotal) { Priority.IGNORE }
            if (safeTotal == 0) return priorities
            val safeFirst = firstPiece.coerceIn(0, safeTotal - 1)
            val safeLast = lastPiece.coerceIn(safeFirst, safeTotal - 1)
            val safeWinStart = activeWindowStart.coerceIn(safeFirst, safeLast)
            val safeWinEnd = activeWindowEnd.coerceIn(safeWinStart, safeLast)
            val safeMedEnd = mediumWindowEnd.coerceIn(safeWinEnd, safeLast)

            val behindWindowPriority = when (mode) {
                StreamingDownloadMode.STRICT_SEQUENTIAL,
                StreamingDownloadMode.HYBRID_PROTECTED -> Priority.LOW
                StreamingDownloadMode.FULL_RAREST_FIRST -> Priority.DEFAULT
            }
            val farAheadPriority = when (mode) {
                StreamingDownloadMode.STRICT_SEQUENTIAL,
                StreamingDownloadMode.HYBRID_PROTECTED -> Priority.LOW
                StreamingDownloadMode.FULL_RAREST_FIRST -> Priority.DEFAULT
            }

            for (p in safeFirst until safeWinStart) {
                priorities[p] = behindWindowPriority
            }
            for (p in safeWinStart..safeLast) {
                priorities[p] = farAheadPriority
            }

            // Medium horizon (+128 MB beyond near window): Priority.FIVE only in HYBRID_PROTECTED
            // and FULL_RAREST_FIRST. In STRICT_SEQUENTIAL (emergency/buffering), keep medium horizon
            // at LOW so 100% of bandwidth focuses on the immediate playhead window.
            if (mode != StreamingDownloadMode.STRICT_SEQUENTIAL) {
                for (p in (safeWinEnd + 1)..safeMedEnd) {
                    if (!isPieceVerified(p)) {
                        priorities[p] = Priority.FIVE
                    }
                }
            }

            var unverifiedWindowRank = 0
            for (p in safeWinStart..safeWinEnd) {
                if (!isPieceVerified(p)) {
                    priorities[p] = if (unverifiedWindowRank < emergencyHeadCount) {
                        Priority.TOP_PRIORITY
                    } else {
                        Priority.SIX
                    }
                    unverifiedWindowRank++
                }
            }
            if (activeTailProbeStart in safeFirst..safeLast) {
                for (p in activeTailProbeStart..safeLast) {
                    if (!isPieceVerified(p)) {
                        priorities[p] = Priority.TOP_PRIORITY
                    }
                }
            }
            return priorities
        }

        @VisibleForTesting
        internal fun transitionToPostStartupStreaming(
            readyNotified: Boolean,
            planner: StreamingPiecePlanner?,
            tracker: VerifiedPieceTracker,
            totalPieces: Int,
            firstPiece: Int,
            lastPiece: Int,
            fileLength: Long,
            pieceLength: Int,
            resumePositionMs: Long,
            durationMs: Long,
            lastPlayheadByte: AtomicLong,
            currentDownloadMode: AtomicReference<StreamingDownloadMode>,
            ensureSequentialDownload: () -> Unit,
            applyPriorities: (Array<Priority>) -> Unit,
            setPiecePriority: (Int, Priority) -> Unit,
            setPieceDeadline: (Int, Int) -> Unit
        ): Pair<Int, Int>? {
            if (readyNotified) return null
            val resumePiece = planner?.calculateResumePiece(resumePositionMs, durationMs) ?: firstPiece
            val emergencyCount = planner?.emergencyHeadPieceCount ?: StreamingPiecePlanner.CRITICAL_HEAD_PIECES
            val nearSpan = planner?.let { it.emergencyHeadPieceCount + it.nearLookaheadPieceCount }
                ?: StreamingPiecePlanner.SEQUENTIAL_WINDOW_PIECES
            val medSpan = planner?.mediumHorizonPieceCount ?: 0
            val seqEnd = minOf(resumePiece + nearSpan, lastPiece)
            val medEnd = minOf(seqEnd + medSpan, lastPiece)
            val initialPlayheadByte = if (resumePositionMs > 0L && durationMs > 0L) {
                ((resumePositionMs.toDouble() / durationMs.toDouble()) * fileLength)
                    .toLong()
                    .coerceIn(0L, fileLength)
            } else {
                0L
            }
            lastPlayheadByte.set(initialPlayheadByte)
            currentDownloadMode.set(StreamingDownloadMode.STRICT_SEQUENTIAL)
            ensureSequentialDownload()
            val priorities = buildAdaptivePiecePriorities(
                totalPieces = totalPieces,
                firstPiece = firstPiece,
                lastPiece = lastPiece,
                activeWindowStart = resumePiece,
                activeWindowEnd = seqEnd,
                activeTailProbeStart = -1,
                mode = StreamingDownloadMode.STRICT_SEQUENTIAL,
                isPieceVerified = tracker::isPieceVerified,
                emergencyHeadCount = emergencyCount,
                mediumWindowEnd = medEnd
            )
            applyPriorities(priorities)
            if (planner != null && fileLength > 0L) {
                val rangeEnd = minOf(fileLength - 1L, initialPlayheadByte + maxOf(1L, pieceLength.toLong()) - 1L)
                val initialWindowPlan = planner.planForRange(
                    requestedStart = initialPlayheadByte,
                    requestedEnd = maxOf(initialPlayheadByte, rangeEnd),
                    tracker = tracker,
                    lookaheadPieces = nearSpan
                )
                for (p in initialWindowPlan.piecesToPrioritize) {
                    val priority = initialWindowPlan.piecePriorities[p] ?: Priority.SIX
                    setPiecePriority(p, priority)
                    val deadline = initialWindowPlan.deadlines[p]
                    if (deadline != null) {
                        setPieceDeadline(p, deadline)
                    }
                }
            }
            return resumePiece to seqEnd
        }

        @VisibleForTesting
        internal fun setPendingReadyStreamIntentForTesting(intent: Intent?) {
            _pendingReadyStreamIntent.value = intent
        }

        private val _activeBufferState = MutableStateFlow<TorrentBufferState?>(null)
        val activeBufferState: StateFlow<TorrentBufferState?> = _activeBufferState.asStateFlow()

        fun updateBufferState(state: TorrentBufferState?) {
            _activeBufferState.value = state
        }

        private fun removeAndStopStreamServer(infoHash: String) {
            val normalizedHash = infoHash.lowercase(Locale.ROOT)
            val removedNormalized = _streamServers.remove(normalizedHash)
            val removedRaw = if (normalizedHash != infoHash) _streamServers.remove(infoHash) else null
            removedNormalized?.stop()
            if (removedRaw !== removedNormalized) {
                removedRaw?.stop()
            }
        }

        /**
         * Synchronously stops active playback/servers and deletes all files for [infoHash] on [Dispatchers.IO],
         * ensuring disk blocks are reclaimed by the OS before checking storage for the next episode.
         */
        suspend fun deleteTorrentSynchronously(
            context: Context,
            infoHash: String,
            dao: TorrentDownloadDao
        ) = withContext(Dispatchers.IO) {
            if (infoHash.isBlank()) return@withContext
            val normalizedHash = infoHash.lowercase(Locale.ROOT)
            _deletingHashes.add(normalizedHash)
            clearFailureReason(normalizedHash)
            var deleteDispatchedToService = false
            try {
                _readyPlayerIntents.remove(infoHash)
                _readyPlayerIntents.remove(normalizedHash)
                _openWhenReadyHashes.remove(infoHash)
                _openWhenReadyHashes.remove(normalizedHash)
                clearPendingReadyStreamIntentForHash(infoHash)
                removeAndStopStreamServer(infoHash)
                _streamProgressSources.remove(normalizedHash)

                try {
                    PlaybackService.stopPlayback(context, exceptInfoHash = null)
                } catch (_: Exception) {}

                synchronized(_sessionLock) {
                    _sessionManager?.let { manager ->
                        try {
                            manager.find(Sha1Hash.parseHex(infoHash))?.let(manager::remove)
                        } catch (_: Exception) {}
                    }
                }

                val deleteIntent = Intent(context, TorrentDownloadService::class.java).apply {
                    action = ACTION_DELETE
                    putExtra(EXTRA_INFO_HASH, infoHash)
                }
                try {
                    context.startService(deleteIntent)
                    deleteDispatchedToService = true
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to start TorrentDownloadService for deletion: ${e.message}")
                }

                val stored = try { dao.get(infoHash) } catch (_: Exception) { null }
                stored?.mediaPath?.let(::File)?.let { mediaFile ->
                    try { mediaFile.delete() } catch (_: Exception) {}
                }
                try { TorrentStorageResolver.findTorrentDirectory(context, infoHash)?.deleteRecursively() } catch (_: Exception) {}
                try { File(context.filesDir, "$TORRENT_DIRECTORY/$infoHash").deleteRecursively() } catch (_: Exception) {}
                try { dao.delete(infoHash) } catch (_: Exception) {}
            } finally {
                if (!deleteDispatchedToService) {
                    _deletingHashes.remove(normalizedHash)
                }
            }
        }

        /**
         * Converts a hexadecimal or Base32 BTIH from a magnet link to normalized hexadecimal.
         *
         * @param magnetUri Magnet URI to inspect.
         * @return Lowercase hexadecimal BTIH or `null` when the hash is unsupported.
         */
        fun parseHexInfoHash(magnetUri: String): String? {
            val rawHash = Regex(
                """xt=urn:btih:([a-fA-F0-9]{40}|[A-Z2-7]{32})""",
                RegexOption.IGNORE_CASE
            )
                .find(magnetUri)
                ?.groupValues
                ?.getOrNull(1)
                ?: return null
            if (rawHash.length == 40) return rawHash.lowercase(Locale.ROOT)

            val decoded = ByteArray(20)
            var bitBuffer = 0
            var bitCount = 0
            var outputIndex = 0
            for (character in rawHash.uppercase(Locale.ROOT)) {
                val value = BASE32_ALPHABET.indexOf(character)
                if (value < 0) return null
                bitBuffer = (bitBuffer shl 5) or value
                bitCount += 5
                while (bitCount >= 8) {
                    bitCount -= 8
                    if (outputIndex >= decoded.size) return null
                    decoded[outputIndex++] = (bitBuffer shr bitCount).toByte()
                    bitBuffer = bitBuffer and ((1 shl bitCount) - 1)
                }
            }
            if (outputIndex != decoded.size || bitCount != 0) return null
            return decoded.joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
        }
    }
}
