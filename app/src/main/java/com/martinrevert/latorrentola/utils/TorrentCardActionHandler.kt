package com.martinrevert.latorrentola.utils

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.model.torrent.TorrentHandlingMode
import com.martinrevert.latorrentola.service.TorrentBufferState
import com.martinrevert.latorrentola.service.TorrentDownloadService
import com.martinrevert.latorrentola.ui.player.LocalPlayerActivity
import java.io.File
import java.util.Locale

/**
 * Supported user-triggered actions from any torrent release/download card.
 */
enum class TorrentCardAction {
    START_DOWNLOAD,
    PAUSE_DOWNLOAD,
    RESUME_DOWNLOAD,
    PLAY_MEDIA,
    PAUSE_MEDIA
}

/**
 * Evaluated visual and interactive state for a torrent card.
 */
data class TorrentCardVisualState(
    val isActive: Boolean,
    val isPlaying: Boolean,
    val isDownloaded: Boolean,
    val isReady: Boolean,
    val readyProgress: Float,
    val downloadSpeedBytes: Long,
    val seeds: Int,
    val peers: Int,
    val action: TorrentCardAction,
    val canDelete: Boolean,
    val isCurrentPlayerItem: Boolean = false,
    val hasLocalState: Boolean = false,
    val effectiveState: String? = null,
    val progressPercent: Int = 0,
    val isDownloading: Boolean = false,
    val isPausedDownload: Boolean = false,
    val isFailedDownload: Boolean = false,
    val isStalled: Boolean = false
)

object TorrentCardActionHandler {
    private const val TAG = "TorrentCardAction"

    private var lastActionTimestamp = 0L

    /**
     * Checks if the user action should be debounced to prevent duplicate rapid inputs on touch and TV D-Pad.
     */
    fun shouldDebounce(minIntervalMs: Long = 400L): Boolean {
        val now = System.currentTimeMillis()
        synchronized(this) {
            if (now - lastActionTimestamp < minIntervalMs) {
                return true
            }
            lastActionTimestamp = now
            return false
        }
    }

    /**
     * Resets the debounce timestamp (useful for testing).
     */
    fun resetDebounceForTesting() {
        synchronized(this) {
            lastActionTimestamp = 0L
        }
    }

    /**
     * Resolves the visual state and primary tap action for a card.
     */
    fun resolveVisualState(
        releaseHash: String,
        releaseSeeds: Int = 0,
        releasePeers: Int = 0,
        download: TorrentDownload?,
        activeBuffer: TorrentBufferState?,
        mediaController: MediaController?
    ): TorrentCardVisualState {
        val isBufferActive = activeBuffer != null &&
            releaseHash.isNotBlank() &&
            activeBuffer.infoHash.equals(releaseHash, ignoreCase = true)

        val bufferProgress = if (isBufferActive) activeBuffer.readyProgress else 0f
        val isCompleted = download?.state == TorrentDownloadService.STATE_COMPLETED ||
            (download?.progressPercent ?: 0) >= 100 ||
            (isBufferActive && (activeBuffer.state == TorrentDownloadService.STATE_COMPLETED || activeBuffer.totalProgress >= 1.0f))

        val effectiveState = when {
            isCompleted -> TorrentDownloadService.STATE_COMPLETED
            isBufferActive -> activeBuffer.state
            else -> download?.state
        }
        val isFailedDownload = effectiveState == TorrentDownloadService.STATE_FAILED
        val isPausedDownload = effectiveState == TorrentDownloadService.STATE_PAUSED
        val isReady = isCompleted ||
            effectiveState == TorrentDownloadService.STATE_READY ||
            (!isPausedDownload && !isFailedDownload && bufferProgress >= 1.0f)

        val effectiveReadyProgress = when {
            isCompleted -> 1.0f
            isBufferActive -> bufferProgress
            isReady -> 1.0f
            download != null -> (download.progressPercent.coerceIn(0, 100)) / 100f
            else -> 0f
        }

        val curMedia = mediaController?.currentMediaItem
        val curMediaId = curMedia?.mediaId.orEmpty()
        val curInfoHash = curMedia?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_INFO_HASH).orEmpty()
        val isRawCurrentPlayerItem = matchesCurrentPlayerHash(releaseHash, curInfoHash, curMediaId)
        val isMediaPlaying = isRawCurrentPlayerItem && (mediaController?.isPlaying == true)
        val isControllerIdleOrEnded = isControllerIdleOrEnded(isRawCurrentPlayerItem, isMediaPlaying, mediaController)
        val isCurrentPlayerItem = isRawCurrentPlayerItem && (isMediaPlaying || !isControllerIdleOrEnded)

        val isDownloading = !isCompleted && !isPausedDownload && !isFailedDownload && (
            effectiveState == TorrentDownloadService.STATE_DOWNLOADING ||
                effectiveState == TorrentDownloadService.STATE_BUFFERING ||
                effectiveState == TorrentDownloadService.STATE_QUEUED ||
                effectiveState == TorrentDownloadService.STATE_READY
            )
        val isCurrentlyDownloading = isDownloading
        val bufferPercent = if (isBufferActive) {
            (activeBuffer.totalProgress * 100f).toInt().coerceIn(0, 100)
        } else {
            0
        }
        val persistedPercent = download?.progressPercent?.coerceIn(0, 100) ?: 0
        val progressPercent = if (isCompleted) 100 else maxOf(bufferPercent, persistedPercent)

        val action = when {
            isReady || effectiveReadyProgress >= 1.0f -> {
                if (isMediaPlaying) TorrentCardAction.PAUSE_MEDIA else TorrentCardAction.PLAY_MEDIA
            }
            isCurrentlyDownloading -> TorrentCardAction.PAUSE_DOWNLOAD
            isPausedDownload -> TorrentCardAction.RESUME_DOWNLOAD
            else -> TorrentCardAction.START_DOWNLOAD
        }

        val seeds = if (isBufferActive && activeBuffer.numSeeds >= 0 &&
            (activeBuffer.numSeeds > 0 || (download?.numSeeds ?: 0) == 0)
        ) {
            activeBuffer.numSeeds
        } else {
            download?.numSeeds ?: releaseSeeds
        }
        val peers = if (isBufferActive && activeBuffer.numPeers >= 0 &&
            (activeBuffer.numPeers > 0 || (download?.numPeers ?: 0) == 0)
        ) {
            activeBuffer.numPeers
        } else {
            download?.numPeers ?: releasePeers
        }
        val speed = if (isBufferActive) activeBuffer.downloadSpeedBytes.coerceAtLeast(0L) else 0L
        val isStalled = isDownloading &&
            !isCompleted &&
            progressPercent < 100 &&
            seeds == 0 &&
            peers == 0 &&
            speed <= 0L
        val hasLocalState = download != null || isBufferActive || isCurrentPlayerItem
        val isActive = isBufferActive || isCurrentlyDownloading || isCurrentPlayerItem
        val canDelete = hasLocalState

        return TorrentCardVisualState(
            isActive = isActive,
            isPlaying = isMediaPlaying,
            isDownloaded = isCompleted,
            isReady = isReady,
            readyProgress = effectiveReadyProgress,
            downloadSpeedBytes = speed,
            seeds = seeds,
            peers = peers,
            action = action,
            canDelete = canDelete,
            isCurrentPlayerItem = isCurrentPlayerItem,
            hasLocalState = hasLocalState,
            effectiveState = effectiveState,
            progressPercent = progressPercent,
            isDownloading = isDownloading,
            isPausedDownload = isPausedDownload,
            isFailedDownload = isFailedDownload,
            isStalled = isStalled
        )
    }

    private fun matchesCurrentPlayerHash(
        releaseHash: String,
        curInfoHash: String,
        curMediaId: String
    ): Boolean {
        if (releaseHash.isBlank()) return false
        if (curInfoHash.isNotBlank()) {
            return curInfoHash.equals(releaseHash, ignoreCase = true)
        }
        return curMediaId.contains(releaseHash, ignoreCase = true)
    }

    private fun isControllerIdleOrEnded(
        isMatchingItem: Boolean,
        isPlaying: Boolean,
        mediaController: MediaController?
    ): Boolean {
        if (!isMatchingItem || isPlaying) return false
        val playbackState = mediaController?.playbackState
        return playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED
    }

    /**
     * Preempts any other active torrent transfer or player session before starting/resuming [releaseHash].
     * 
     * NOTE: When torrentHandlingMode is EXTERNAL_CLIENT, this function should be called
     * but the actual launch should be handled by the caller with autoOpenPlayer=false,
     * since EXTERNAL_CLIENT means the torrent goes to download on an external device,
     * and there's no need for ExoPlayer playback in the local app.
     */
    internal fun preemptOtherTransfersAndPlayback(
        context: Context,
        releaseHash: String,
        activeBuffer: TorrentBufferState?,
        mediaController: MediaController?
    ) {
        val normalizedReleaseHash = releaseHash.trim().lowercase(Locale.ROOT)
        val curMedia = mediaController?.currentMediaItem
        val curMediaId = curMedia?.mediaId.orEmpty()
        val curInfoHash = curMedia?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_INFO_HASH).orEmpty()
        val matchesReleaseHash = matchesCurrentPlayerHash(normalizedReleaseHash, curInfoHash, curMediaId)
        val isDifferentPlayer = curMedia != null && !matchesReleaseHash
        if (isDifferentPlayer) {
            try {
                mediaController.stop()
                mediaController.clearMediaItems()
                LocalPlayerActivity.finishBackgroundPlayer(exceptInfoHash = normalizedReleaseHash.ifBlank { null })
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping previous player on preemption", e)
            }
            if (curInfoHash.isNotBlank() && !curInfoHash.equals(normalizedReleaseHash, ignoreCase = true)) {
                val stopStreamIntent = Intent(context, TorrentDownloadService::class.java).apply {
                    action = TorrentDownloadService.ACTION_STOP_STREAM
                    putExtra(TorrentDownloadService.EXTRA_INFO_HASH, curInfoHash.trim().lowercase(Locale.ROOT))
                }
                context.startService(stopStreamIntent)
            }
        }

        val isDifferentBuffer = activeBuffer != null &&
            activeBuffer.infoHash.isNotBlank() &&
            !activeBuffer.infoHash.equals(normalizedReleaseHash, ignoreCase = true)
        if (isDifferentBuffer &&
            activeBuffer.state != TorrentDownloadService.STATE_PAUSED &&
            activeBuffer.state != TorrentDownloadService.STATE_COMPLETED &&
            activeBuffer.state != TorrentDownloadService.STATE_FAILED
        ) {
            val pausePrevIntent = Intent(context, TorrentDownloadService::class.java).apply {
                action = TorrentDownloadService.ACTION_PAUSE
                putExtra(TorrentDownloadService.EXTRA_INFO_HASH, activeBuffer.infoHash.trim().lowercase(Locale.ROOT))
            }
            context.startService(pausePrevIntent)
        }
    }

    /**
     * Launches or resumes playback for a torrent that is already ready or completed on disk.
     * 
     * NOTE: For EXTERNAL_CLIENT mode, callers should pass isCasting=false and
     * autoOpenPlayer should be handled externally. The local player should not be
     * used since EXTERNAL_CLIENT means the torrent goes to download on an external device.
     */
    private fun launchReadyOrCompletedPlayback(
        context: Context,
        releaseHash: String,
        releaseTitle: String,
        download: TorrentDownload?,
        mediaController: MediaController?,
        isCasting: Boolean,
        seriesId: Int,
        seasonNumber: Int,
        episodeNumber: Int,
        movieId: Int,
        posterUrl: String?,
        nextEpisodeInfo: ArrayList<String>?,
        imdbId: String?
    ) {
        val normalizedHash = releaseHash.trim().lowercase(Locale.ROOT)
        val curMedia = mediaController?.currentMediaItem
        val curMediaId = curMedia?.mediaId.orEmpty()
        val curInfoHash = curMedia?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_INFO_HASH).orEmpty()
        val isRawCurrentPlayerItem = matchesCurrentPlayerHash(normalizedHash, curInfoHash, curMediaId)
        val isMediaPlaying = isRawCurrentPlayerItem && (mediaController?.isPlaying == true)
        val isControllerIdleOrEnded = isControllerIdleOrEnded(isRawCurrentPlayerItem, isMediaPlaying, mediaController)
        val isCurrentPlayerItem = isRawCurrentPlayerItem && (isMediaPlaying || !isControllerIdleOrEnded)

        val readyIntent = TorrentDownloadService.getReadyPlayerIntent(normalizedHash)
            ?.takeIf { TorrentDownloadService.isReadyStreamAlive(normalizedHash) }
        val completedFile = download?.takeIf { it.state == TorrentDownloadService.STATE_COMPLETED }
            ?.mediaPath?.let(::File)?.takeIf { it.isFile && it.canRead() }

        // Try to use existing ready intent if available and stream is alive
        if (readyIntent != null) {
            val launchIntent = Intent(readyIntent).apply {
                putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, isCasting)
                if (seriesId > 0 && seasonNumber >= 0) putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, seasonNumber)
                if (!imdbId.isNullOrBlank()) putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, imdbId)
                if (nextEpisodeInfo != null) putStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO, nextEpisodeInfo)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            try {
                context.startActivity(launchIntent)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Failed to start activity with ready intent, falling back to service start: ${e.message}")
                // Fall through to start the service - the ready intent dispatch may have been lost
                // due to lifecycle events or Android 10+ BAL restrictions
                // For EXTERNAL_CLIENT mode, do not attempt player launches at all
                if (isCasting) {
                    // If casting and launch failed, let the Cast handler deal with it
                    return
                }
            }
        }

        // For EXTERNAL_CLIENT mode, skip local player launches entirely
        // The torrent should be handed off to an external client for playback
        if (isCasting) {
            // For casting mode, attempt the launch but let the Cast receiver handle it
            // Fall through to service-based approach
        } else if (!isCasting) {
            // Non-casting, non-player launches should go to download service
            // For EXTERNAL_CLIENT, this means the external client will handle it
        }

        if (isCurrentPlayerItem) {
            mediaController?.play()
            if (!LocalPlayerActivity.isPlayerForeground || isCasting) {
                val activeStreamUrl = curMedia?.localConfiguration?.uri?.toString()
                    ?: curMedia?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_STREAM_URL)
                val isPartial = curMedia?.mediaMetadata?.extras?.getBoolean(
                    LocalPlayerActivity.EXTRA_PARTIAL_TORRENT_STREAM,
                    false
                ) == true || (activeStreamUrl?.startsWith("http://127.0.0.1", ignoreCase = true) == true)
                val launchIntent = Intent(context, LocalPlayerActivity::class.java).apply {
                    putExtra(LocalPlayerActivity.EXTRA_FROM_PIP, true)
                    putExtra(LocalPlayerActivity.EXTRA_INFO_HASH, normalizedHash)
                    putExtra(LocalPlayerActivity.EXTRA_TITLE, releaseTitle)
                    putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, posterUrl)
                    putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, isCasting)
                    if (!activeStreamUrl.isNullOrBlank()) {
                        putExtra(LocalPlayerActivity.EXTRA_STREAM_URL, activeStreamUrl)
                    }
                    if (isPartial) {
                        putExtra(LocalPlayerActivity.EXTRA_PARTIAL_TORRENT_STREAM, true)
                    }
                    if (seriesId > 0) putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, seriesId)
                    if (seriesId > 0 && seasonNumber >= 0) putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, seasonNumber)
                    if (episodeNumber > 0) putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, episodeNumber)
                    if (movieId > 0) putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, movieId)
                    if (!imdbId.isNullOrBlank()) putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, imdbId)
                    if (nextEpisodeInfo != null) putStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO, nextEpisodeInfo)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                context.startActivity(launchIntent)
            }
        } else if (completedFile != null) {
            val launchIntent = Intent(context, LocalPlayerActivity::class.java).apply {
                putExtra(LocalPlayerActivity.EXTRA_FILE_PATH, completedFile.absolutePath)
                putExtra(LocalPlayerActivity.EXTRA_INFO_HASH, normalizedHash)
                putExtra(LocalPlayerActivity.EXTRA_TITLE, releaseTitle)
                putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, posterUrl ?: download.posterUrl)
                putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, isCasting)
                if (seriesId > 0) putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, seriesId)
                if (seriesId > 0 && seasonNumber >= 0) putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, seasonNumber)
                if (episodeNumber > 0) putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, episodeNumber)
                if (movieId > 0) putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, movieId)
                val effectiveImdbId = imdbId?.takeIf { it.isNotBlank() } ?: download.imdbId
                if (!effectiveImdbId.isNullOrBlank()) putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, effectiveImdbId)
                if (nextEpisodeInfo != null) putStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO, nextEpisodeInfo)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.startActivity(launchIntent)
        } else {
            // Start the TorrentDownloadService with ACTION_PLAY_STREAM
            // This will properly initialize the player with the verified stream
            // For EXTERNAL_CLIENT mode, this intent will be handled by the external client
            val serviceIntent = Intent(context, TorrentDownloadService::class.java).apply {
                action = TorrentDownloadService.ACTION_PLAY_STREAM
                putExtra(TorrentDownloadService.EXTRA_INFO_HASH, normalizedHash)
                putExtra(TorrentDownloadService.EXTRA_TITLE, releaseTitle)
                putExtra(TorrentDownloadService.EXTRA_CAST_WHEN_READY, isCasting)
                if (seriesId > 0) putExtra(TorrentDownloadService.EXTRA_SERIES_ID, seriesId)
                if (seriesId > 0 && seasonNumber >= 0) putExtra(TorrentDownloadService.EXTRA_SEASON_NUMBER, seasonNumber)
                if (episodeNumber > 0) putExtra(TorrentDownloadService.EXTRA_EPISODE_NUMBER, episodeNumber)
                if (movieId > 0) putExtra(TorrentDownloadService.EXTRA_MOVIE_ID, movieId)
                if (!imdbId.isNullOrBlank()) putExtra(TorrentDownloadService.EXTRA_IMDB_ID, imdbId)
                if (!posterUrl.isNullOrBlank()) putExtra(TorrentDownloadService.EXTRA_POSTER_URL, posterUrl)
                if (nextEpisodeInfo != null) putStringArrayListExtra(TorrentDownloadService.EXTRA_NEXT_EPISODE_INFO, nextEpisodeInfo)
            }
            context.startService(serviceIntent)
        }
    }

    /**
     * Executes the explicit **Torrent Transfer** button action:
     * starts background download without auto-opening the player, pauses active transfer,
     * or resumes a paused/failed transfer in the background.
     */
    fun performTorrentDownloadAction(
        context: Context,
        releaseHash: String,
        releaseTitle: String,
        releaseMagnetUri: String,
        releaseSizeBytes: Long?,
        download: TorrentDownload?,
        activeBuffer: TorrentBufferState?,
        mediaController: MediaController?,
        torrentHandlingMode: TorrentHandlingMode,
        seriesId: Int = 0,
        seasonNumber: Int = 0,
        episodeNumber: Int = 0,
        movieId: Int = 0,
        posterUrl: String? = null,
        nextEpisodeInfo: ArrayList<String>? = null,
        imdbId: String? = null,
        onInsufficientStorage: ((Long, Long) -> Unit)? = null,
        onDownloadStarted: (() -> Unit)? = null
    ): Boolean {
        if (shouldDebounce()) {
            Log.d(TAG, "performTorrentDownloadAction debounced for hash: $releaseHash")
            return false
        }

        val normalizedHash = releaseHash.trim().lowercase(Locale.ROOT)
        if (torrentHandlingMode == TorrentHandlingMode.EXTERNAL_CLIENT) {
            val magnetUri = releaseMagnetUri.ifBlank {
                TorrentLaunchHelper.buildMagnetUri(normalizedHash, releaseTitle)
            }
            return when (
                val result = TorrentLaunchHelper.launch(
                    context = context,
                    mode = torrentHandlingMode,
                    magnetUri = magnetUri,
                    title = releaseTitle,
                    nextEpisodeInfo = nextEpisodeInfo,
                    seriesId = seriesId,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    movieId = movieId,
                    posterUrl = posterUrl,
                    requiredSizeBytes = releaseSizeBytes,
                    imdbId = imdbId,
                    autoOpenPlayer = false
                )
            ) {
                TorrentLaunchResult.Started -> {
                    onDownloadStarted?.invoke()
                    true
                }
                is TorrentLaunchResult.InsufficientStorage -> {
                    onInsufficientStorage?.invoke(result.availableBytes, result.requiredBytes)
                    false
                }
                else -> false
            }
        }

        val visualState = resolveVisualState(
            releaseHash = normalizedHash,
            download = download,
            activeBuffer = activeBuffer,
            mediaController = mediaController
        )

        if (visualState.isDownloaded) {
            return false
        }

        if (visualState.isDownloading) {
            val pauseIntent = Intent(context, TorrentDownloadService::class.java).apply {
                action = TorrentDownloadService.ACTION_PAUSE
                putExtra(TorrentDownloadService.EXTRA_INFO_HASH, normalizedHash)
            }
            context.startService(pauseIntent)
            return false
        }

        if (visualState.isPausedDownload || visualState.isFailedDownload) {
            preemptOtherTransfersAndPlayback(context, normalizedHash, activeBuffer, mediaController)
            val resumeIntent = Intent(context, TorrentDownloadService::class.java).apply {
                action = TorrentDownloadService.ACTION_RESUME
                putExtra(TorrentDownloadService.EXTRA_INFO_HASH, normalizedHash)
                putExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, false)
            }
            context.startService(resumeIntent)
            return false
        }

        val storageFailure = TorrentLaunchHelper.validateLocalStorage(
            context = context,
            mode = torrentHandlingMode,
            requiredSizeBytes = releaseSizeBytes
        )
        if (storageFailure != null) {
            if (storageFailure is TorrentLaunchResult.InsufficientStorage) {
                onInsufficientStorage?.invoke(storageFailure.availableBytes, storageFailure.requiredBytes)
            }
            return false
        }
        preemptOtherTransfersAndPlayback(context, normalizedHash, activeBuffer, mediaController)

        val magnetUri = releaseMagnetUri.ifBlank {
            TorrentLaunchHelper.buildMagnetUri(normalizedHash, releaseTitle)
        }
        return when (
            val result = TorrentLaunchHelper.launch(
                context = context,
                mode = torrentHandlingMode,
                magnetUri = magnetUri,
                title = releaseTitle,
                nextEpisodeInfo = nextEpisodeInfo,
                seriesId = seriesId,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                movieId = movieId,
                posterUrl = posterUrl,
                requiredSizeBytes = releaseSizeBytes,
                imdbId = imdbId,
                autoOpenPlayer = false
            )
        ) {
            TorrentLaunchResult.Started -> {
                onDownloadStarted?.invoke()
                true
            }
            is TorrentLaunchResult.InsufficientStorage -> {
                onInsufficientStorage?.invoke(result.availableBytes, result.requiredBytes)
                false
            }
            else -> false
        )
    }

    /**
     * Executes the explicit **Video Player** button action:
     * pauses active playback, plays/casts ready or completed media, or starts/resumes
     * torrent acquisition with automatic player launch when the startup buffer verifies.
     */
    fun performVideoPlayAction(
        context: Context,
        releaseHash: String,
        releaseTitle: String,
        releaseMagnetUri: String,
        releaseSizeBytes: Long?,
        download: TorrentDownload?,
        activeBuffer: TorrentBufferState?,
        mediaController: MediaController?,
        torrentHandlingMode: TorrentHandlingMode,
        isCasting: Boolean = false,
        seriesId: Int = 0,
        seasonNumber: Int = 0,
        episodeNumber: Int = 0,
        movieId: Int = 0,
        posterUrl: String? = null,
        nextEpisodeInfo: ArrayList<String>? = null,
        imdbId: String? = null,
        onInsufficientStorage: ((Long, Long) -> Unit)? = null,
        onDownloadStarted: (() -> Unit)? = null
    ): Boolean {
        if (shouldDebounce()) {
            Log.d(TAG, "performVideoPlayAction debounced for hash: $releaseHash")
            return false
        }

        val normalizedHash = releaseHash.trim().lowercase(Locale.ROOT)
        val visualState = resolveVisualState(
            releaseHash = normalizedHash,
            download = download,
            activeBuffer = activeBuffer,
            mediaController = mediaController
        )

        // EXTERNAL_CLIENT mode: torrent goes to external device, no local player needed
        if (torrentHandlingMode == TorrentHandlingMode.EXTERNAL_CLIENT && !visualState.hasLocalState) {
            val magnetUri = releaseMagnetUri.ifBlank {
                TorrentLaunchHelper.buildMagnetUri(normalizedHash, releaseTitle)
            }
            return when (
                val result = TorrentLaunchHelper.launch(
                    context = context,
                    mode = torrentHandlingMode,
                    magnetUri = magnetUri,
                    title = releaseTitle,
                    nextEpisodeInfo = nextEpisodeInfo,
                    seriesId = seriesId,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    movieId = movieId,
                    posterUrl = posterUrl,
                    requiredSizeBytes = releaseSizeBytes,
                    imdbId = imdbId,
                    autoOpenPlayer = true,
                    castWhenReady = isCasting
                )
            ) {
                TorrentLaunchResult.Started -> {
                    onDownloadStarted?.invoke()
                    true
                }
                is TorrentLaunchResult.InsufficientStorage -> {
                    onInsufficientStorage?.invoke(result.availableBytes, result.requiredBytes)
                    false
                }
                else -> false
            }
        }

        // For EXTERNAL_CLIENT mode with local state, skip local player actions
        // The torrent should be handled by the external client
        if (torrentHandlingMode == TorrentHandlingMode.EXTERNAL_CLIENT && visualState.hasLocalState) {
            // Local state exists but EXTERNAL_CLIENT was requested - hand off to external client
            val magnetUri = releaseMagnetUri.ifBlank {
                TorrentLaunchHelper.buildMagnetUri(normalizedHash, releaseTitle)
            }
            return when (
                val result = TorrentLaunchHelper.launch(
                    context = context,
                    mode = torrentHandlingMode,
                    magnetUri = magnetUri,
                    title = releaseTitle,
                    nextEpisodeInfo = nextEpisodeInfo,
                    seriesId = seriesId,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    movieId = movieId,
                    posterUrl = posterUrl,
                    requiredSizeBytes = releaseSizeBytes,
                    imdbId = imdbId,
                    autoOpenPlayer = true,
                    castWhenReady = isCasting
                )
            ) {
                TorrentLaunchResult.Started -> {
                    onDownloadStarted?.invoke()
                    true
                }
                is TorrentLaunchResult.InsufficientStorage -> {
                    onInsufficientStorage?.invoke(result.availableBytes, result.requiredBytes)
                    false
                }
                else -> false
            }
        }

        if (visualState.isCurrentPlayerItem && visualState.isPlaying) {
            mediaController?.pause()
            return false
        }

        if (visualState.isReady || visualState.isDownloaded) {
            preemptOtherTransfersAndPlayback(context, normalizedHash, activeBuffer, mediaController)
            launchReadyOrCompletedPlayback(
                context = context,
                releaseHash = normalizedHash,
                releaseTitle = releaseTitle,
                download = download,
                mediaController = mediaController,
                isCasting = isCasting,
                seriesId = seriesId,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                movieId = movieId,
                posterUrl = posterUrl,
                nextEpisodeInfo = nextEpisodeInfo,
                imdbId = imdbId
            )
            return true
        }

        if (visualState.isPausedDownload || visualState.isFailedDownload) {
            preemptOtherTransfersAndPlayback(context, normalizedHash, activeBuffer, mediaController)
            val resumeIntent = Intent(context, TorrentDownloadService::class.java).apply {
                action = TorrentDownloadService.ACTION_RESUME
                putExtra(TorrentDownloadService.EXTRA_INFO_HASH, normalizedHash)
                putExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, true)
                putExtra(TorrentDownloadService.EXTRA_CAST_WHEN_READY, isCasting)
            }
            context.startService(resumeIntent)
            return true
        }

        if (visualState.isDownloading) {
            preemptOtherTransfersAndPlayback(context, normalizedHash, activeBuffer, mediaController)
            val magnetUri = releaseMagnetUri.ifBlank {
                download?.magnetUri.orEmpty().ifBlank {
                    TorrentLaunchHelper.buildMagnetUri(normalizedHash, releaseTitle)
                }
            }
            TorrentLaunchHelper.downloadLocally(
                context = context,
                magnetUri = magnetUri,
                title = releaseTitle,
                castWhenReady = isCasting,
                nextEpisodeInfo = nextEpisodeInfo,
                seriesId = seriesId,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                movieId = movieId,
                posterUrl = posterUrl ?: download?.posterUrl,
                imdbId = imdbId ?: download?.imdbId,
                autoOpenPlayer = true
            )
            onDownloadStarted?.invoke()
            return true
        }

        val storageFailure = TorrentLaunchHelper.validateLocalStorage(
            context = context,
            mode = torrentHandlingMode,
            requiredSizeBytes = releaseSizeBytes
        )
        if (storageFailure != null) {
            if (storageFailure is TorrentLaunchResult.InsufficientStorage) {
                onInsufficientStorage?.invoke(storageFailure.availableBytes, storageFailure.requiredBytes)
            }
            return false
        }
        preemptOtherTransfersAndPlayback(context, normalizedHash, activeBuffer, mediaController)

        val magnetUri = releaseMagnetUri.ifBlank {
            TorrentLaunchHelper.buildMagnetUri(normalizedHash, releaseTitle)
        }
        return when (
            val result = TorrentLaunchHelper.launch(
                context = context,
                mode = torrentHandlingMode,
                magnetUri = magnetUri,
                title = releaseTitle,
                nextEpisodeInfo = nextEpisodeInfo,
                seriesId = seriesId,
                seasonNumber = seasonNumber,
                episodeNumber = episodeNumber,
                movieId = movieId,
                posterUrl = posterUrl,
                requiredSizeBytes = releaseSizeBytes,
                imdbId = imdbId,
                autoOpenPlayer = true,
                castWhenReady = isCasting
            )
        ) {
            TorrentLaunchResult.Started -> {
                onDownloadStarted?.invoke()
                true
            }
            is TorrentLaunchResult.InsufficientStorage -> {
                onInsufficientStorage?.invoke(result.availableBytes, result.requiredBytes)
                false
            }
            else -> false
        }
    }

    /**
     * Executes the tap action for a card according to its resolved state.
     */
    @Suppress("UNUSED_PARAMETER")
    fun performCardClick(
        context: Context,
        releaseHash: String,
        releaseTitle: String,
        releaseMagnetUri: String,
        releaseSizeBytes: Long?,
        download: TorrentDownload?,
        activeBuffer: TorrentBufferState?,
        mediaController: MediaController?,
        isTv: Boolean,
        torrentHandlingMode: TorrentHandlingMode,
        seriesId: Int = 0,
        seasonNumber: Int = 0,
        episodeNumber: Int = 0,
        movieId: Int = 0,
        posterUrl: String? = null,
        nextEpisodeInfo: ArrayList<String>? = null,
        imdbId: String? = null,
        onInsufficientStorage: ((Long, Long) -> Unit)? = null,
        onDownloadStarted: (() -> Unit)? = null
    ): Boolean {
        if (shouldDebounce()) {
            Log.d(TAG, "performCardClick debounced for hash: $releaseHash")
            return false
        }

        val normalizedHash = releaseHash.trim().lowercase(Locale.ROOT)
        val visualState = resolveVisualState(
            releaseHash = normalizedHash,
            download = download,
            activeBuffer = activeBuffer,
            mediaController = mediaController
        )

        return when (visualState.action) {
            TorrentCardAction.PAUSE_DOWNLOAD -> {
                val pauseIntent = Intent(context, TorrentDownloadService::class.java).apply {
                    action = TorrentDownloadService.ACTION_PAUSE
                    putExtra(TorrentDownloadService.EXTRA_INFO_HASH, normalizedHash)
                }
                context.startService(pauseIntent)
                false
            }
            TorrentCardAction.RESUME_DOWNLOAD -> {
                preemptOtherTransfersAndPlayback(context, normalizedHash, activeBuffer, mediaController)
                val resumeIntent = Intent(context, TorrentDownloadService::class.java).apply {
                    action = TorrentDownloadService.ACTION_RESUME
                    putExtra(TorrentDownloadService.EXTRA_INFO_HASH, normalizedHash)
                }
                context.startService(resumeIntent)
                false
            }
            TorrentCardAction.START_DOWNLOAD -> {
                val storageFailure = TorrentLaunchHelper.validateLocalStorage(
                    context = context,
                    mode = torrentHandlingMode,
                    requiredSizeBytes = releaseSizeBytes
                )
                if (storageFailure != null) {
                    if (storageFailure is TorrentLaunchResult.InsufficientStorage) {
                        onInsufficientStorage?.invoke(storageFailure.availableBytes, storageFailure.requiredBytes)
                    }
                    return false
                }
                preemptOtherTransfersAndPlayback(context, normalizedHash, activeBuffer, mediaController)
                val magnetUri = releaseMagnetUri.ifBlank {
                    TorrentLaunchHelper.buildMagnetUri(normalizedHash, releaseTitle)
                }
                val result = TorrentLaunchHelper.launch(
                    context = context,
                    mode = torrentHandlingMode,
                    magnetUri = magnetUri,
                    title = releaseTitle,
                    nextEpisodeInfo = nextEpisodeInfo,
                    seriesId = seriesId,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    movieId = movieId,
                    posterUrl = posterUrl,
                    requiredSizeBytes = releaseSizeBytes,
                    imdbId = imdbId,
                    autoOpenPlayer = true
                )
                when (result) {
                    TorrentLaunchResult.Started -> {
                        onDownloadStarted?.invoke()
                        true
                    }
                    is TorrentLaunchResult.InsufficientStorage -> {
                        onInsufficientStorage?.invoke(result.availableBytes, result.requiredBytes)
                        false
                    }
                    else -> false
                }
            }
            TorrentCardAction.PAUSE_MEDIA -> {
                mediaController?.pause()
                false
            }
            TorrentCardAction.PLAY_MEDIA -> {
                preemptOtherTransfersAndPlayback(context, normalizedHash, activeBuffer, mediaController)
                launchReadyOrCompletedPlayback(
                    context = context,
                    releaseHash = normalizedHash,
                    releaseTitle = releaseTitle,
                    download = download,
                    mediaController = mediaController,
                    isCasting = false,
                    seriesId = seriesId,
                    seasonNumber = seasonNumber,
                    episodeNumber = episodeNumber,
                    movieId = movieId,
                    posterUrl = posterUrl,
                    nextEpisodeInfo = nextEpisodeInfo,
                    imdbId = imdbId
                )
                true
            }
        }
    }

    /**
     * Stops playback and sends a request to delete and purge the torrent.
     */
    fun performCardDelete(
        context: Context,
        releaseHash: String,
        mediaController: MediaController?
    ) {
        val normalizedHash = releaseHash.trim().lowercase(Locale.ROOT)
        try {
            val curMedia = mediaController?.currentMediaItem
            val curMediaId = curMedia?.mediaId.orEmpty()
            val curInfoHash = curMedia?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_INFO_HASH).orEmpty()
            val isCurrentPlayerItem = matchesCurrentPlayerHash(normalizedHash, curInfoHash, curMediaId)

            if (isCurrentPlayerItem) {
                mediaController?.stop()
                mediaController?.clearMediaItems()
                LocalPlayerActivity.finishBackgroundPlayer(onlyInfoHash = normalizedHash)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping player before delete", e)
        }

        val deleteIntent = Intent(context, TorrentDownloadService::class.java).apply {
            action = TorrentDownloadService.ACTION_DELETE
            putExtra(TorrentDownloadService.EXTRA_INFO_HASH, normalizedHash)
        }
        context.startService(deleteIntent)
    }
}