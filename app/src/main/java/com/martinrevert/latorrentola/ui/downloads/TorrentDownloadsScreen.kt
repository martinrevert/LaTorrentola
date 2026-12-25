@file:Suppress("FunctionName")

package com.martinrevert.latorrentola.ui.downloads

import android.content.Intent
import android.content.res.Configuration
import com.martinrevert.latorrentola.utils.MediaIdHelper
import androidx.core.content.ContextCompat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.focusGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.martinrevert.latorrentola.utils.MediaControllerHelper
import androidx.tv.material3.SurfaceDefaults
import androidx.tv.material3.Surface as TvSurface
import com.martinrevert.latorrentola.R
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.service.TorrentBufferState
import com.martinrevert.latorrentola.service.TorrentDownloadService
import com.martinrevert.latorrentola.ui.components.CastBottomSheet
import com.martinrevert.latorrentola.ui.components.CastCodecWarningObserver
import com.martinrevert.latorrentola.ui.components.DeleteTorrentDownloadsDialog
import com.martinrevert.latorrentola.ui.components.TorrentActionButtonsRow
import com.martinrevert.latorrentola.ui.components.TorrentCardStatusResolver
import com.martinrevert.latorrentola.ui.components.TorrentCardStatusSnapshot
import com.martinrevert.latorrentola.ui.components.TorrentPlayerStatusKind
import com.martinrevert.latorrentola.ui.components.TorrentStatusRows
import com.martinrevert.latorrentola.ui.components.TorrentTransferStatusKind
import com.martinrevert.latorrentola.ui.components.bringFullCardIntoViewOnChildRequest
import com.martinrevert.latorrentola.ui.components.formatTransferRate
import com.martinrevert.latorrentola.ui.components.rememberCastRouteState
import com.martinrevert.latorrentola.ui.components.rememberTvCardChildFocus
import com.martinrevert.latorrentola.ui.components.tvFocusedContrastBorder
import com.martinrevert.latorrentola.ui.player.LocalPlayerActivity
import com.martinrevert.latorrentola.ui.theme.LaTorrentolaTheme
import com.martinrevert.latorrentola.ui.theme.LightDarkPreviews
import com.martinrevert.latorrentola.ui.theme.TvLaTorrentolaTheme
import com.martinrevert.latorrentola.ui.theme.focusHighlight
import com.martinrevert.latorrentola.ui.theme.hazeSheetBackdropBlur
import com.martinrevert.latorrentola.utils.PlayerIntentUtils
import com.martinrevert.latorrentola.utils.PreferenceManager
import com.martinrevert.latorrentola.utils.isTvDevice
import java.io.File

/**
 * Displays the app-managed torrent jobs and their playback/lifecycle actions.
 *
 * @param viewModel Room-backed torrent download state and control actions.
 * @param onBackClick Returns to the previous destination.
 * @param themeMode Optional explicit theme mode override for isolated dialogs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TorrentDownloadsScreen(
    viewModel: TorrentDownloadsViewModel = hiltViewModel(),
    onBackClick: () -> Unit,
    themeMode: Int? = null
) {
    val downloads by viewModel.downloads.collectAsStateWithLifecycle()
    val activeBuffer by TorrentDownloadService.activeBufferState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val effectiveThemeMode = remember(context, themeMode) {
        themeMode ?: PreferenceManager(context).getTheme()
    }
    val isTv = remember(context) { context.isTvDevice() }
    var showCastBottomSheet by remember { mutableStateOf(false) }
    var downloadToDelete by remember { mutableStateOf<TorrentDownload?>(null) }

    // Connect to MediaController to track active playback
    var mediaController by remember { mutableStateOf<MediaController?>(null) }
    DisposableEffect(context) {
        val controllerFuture = MediaControllerHelper.buildControllerAsync(context)
        controllerFuture.addListener({
            try {
                mediaController = controllerFuture.get()
            } catch (_: Exception) {}
        }, ContextCompat.getMainExecutor(context))

        onDispose {
            MediaControllerHelper.releaseFuture(controllerFuture)
            mediaController = null
        }
    }

    // Observe active playback item and playing state from MediaController
    var activeMediaId by remember { mutableStateOf("") }
    var activeMediaTitle by remember { mutableStateOf("") }
    var activeInfoHash by remember { mutableStateOf("") }
    var isMediaPlaying by remember { mutableStateOf(false) }

    DisposableEffect(mediaController) {
        val controller = mediaController ?: return@DisposableEffect onDispose {}
        fun update() {
            activeMediaId = controller.currentMediaItem?.mediaId.orEmpty()
            activeMediaTitle = controller.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty()
            activeInfoHash = controller.currentMediaItem?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_INFO_HASH).orEmpty()
            isMediaPlaying = controller.isPlaying
        }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { update() }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { update() }
            override fun onPlaybackStateChanged(playbackState: Int) { update() }
        }
        controller.addListener(listener)
        update()
        onDispose {
            controller.removeListener(listener)
        }
    }

    // Observe Cast connection state via shared Android 17-gated helper
    val castRouteState = rememberCastRouteState()
    val isCasting = castRouteState.isCasting
    val activeRouteName = castRouteState.activeRouteName

    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current

    var pendingDeleteHashes by remember { mutableStateOf(setOf<String>()) }
    var pendingPauseResumeHashes by remember { mutableStateOf(setOf<String>()) }
    var pendingPlayHashes by remember { mutableStateOf(setOf<String>()) }

    LaunchedEffect(downloads) {
        val currentHashes = downloads.map { it.infoHash }.toSet()
        if (pendingDeleteHashes.isNotEmpty()) {
            pendingDeleteHashes = pendingDeleteHashes.intersect(currentHashes)
        }
    }

    Scaffold(
        modifier = Modifier.hazeSheetBackdropBlur(isSheetVisible = showCastBottomSheet, enabled = !isTv),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.torrent_downloads_title)) },
                actions = {
                    if (!isTv) {
                        IconButton(
                            onClick = { showCastBottomSheet = true }
                        ) {
                            Icon(
                                imageVector = if (isCasting) Icons.Default.CastConnected else Icons.Default.Cast,
                                contentDescription = stringResource(R.string.cast_desc),
                                tint = if (isCasting) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier.focusHighlight(shape = MaterialTheme.shapes.extraLarge)
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back_desc)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    scrolledContainerColor = Color.Transparent
                )
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isTv) Modifier.padding(padding) else Modifier)
        ) {
            if (downloads.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (!isTv) Modifier.padding(padding) else Modifier)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = stringResource(R.string.torrent_downloads_empty),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(if (!isTv) Modifier.padding(top = padding.calculateTopPadding()) else Modifier),
                    contentPadding = if (isTv) {
                        PaddingValues(horizontal = 48.dp, vertical = 12.dp)
                    } else {
                        PaddingValues(
                            start = 16.dp,
                            end = 16.dp,
                            top = 8.dp,
                            bottom = padding.calculateBottomPadding() + 16.dp
                        )
                    },
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(downloads, key = TorrentDownload::infoHash) { download ->
                        val (detectedS, detectedE) = LocalPlayerActivity.extractSeasonAndEpisode(download.title)
                        val effSeason = download.seasonNumber ?: detectedS.takeIf { it > 0 }
                        val effEpisode = download.episodeNumber ?: detectedE.takeIf { it > 0 }
                        val isActive = isDownloadActiveInPlayer(
                            download = download,
                            activeInfoHash = activeInfoHash,
                            activeMediaId = activeMediaId,
                            activeMediaTitle = activeMediaTitle
                        )
                        val isPlayPending = download.infoHash in pendingPlayHashes
                        val isPauseResumePending = download.infoHash in pendingPauseResumeHashes
                        val isDeletePending = download.infoHash in pendingDeleteHashes

                        val playItem: (Boolean) -> Unit = { cast ->
                            LocalPlayerActivity.finishBackgroundPlayer(exceptInfoHash = download.infoHash)
                            val hash = download.infoHash
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            pendingPlayHashes = pendingPlayHashes + hash
                            coroutineScope.launch {
                                val start = System.currentTimeMillis()
                                while (System.currentTimeMillis() - start < 3500) {
                                    delay(200)
                                    if (activeMediaId.contains(hash, ignoreCase = true) || isMediaPlaying) break
                                }
                                pendingPlayHashes = pendingPlayHashes - hash
                            }

                            val effectiveState = resolveEffectiveDownloadState(download, activeBuffer)
                            val readyIntent = if (
                                effectiveState == TorrentDownloadService.STATE_READY ||
                                effectiveState == TorrentDownloadService.STATE_COMPLETED
                            ) {
                                TorrentDownloadService.getReadyPlayerIntent(download.infoHash)
                            } else {
                                null
                            }
                            val completedFile = download.mediaPath?.let(::File)?.takeIf { it.isFile && it.canRead() }

                            if (isTv || cast) {
                                if (readyIntent != null) {
                                    val launchIntent = Intent(readyIntent).apply {
                                        putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, cast)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(launchIntent)
                                } else if (effectiveState == TorrentDownloadService.STATE_COMPLETED && completedFile != null) {
                                    val launchIntent = Intent(context, LocalPlayerActivity::class.java).apply {
                                        putExtra(LocalPlayerActivity.EXTRA_FILE_PATH, completedFile.absolutePath)
                                        putExtra(LocalPlayerActivity.EXTRA_INFO_HASH, download.infoHash)
                                        putExtra(LocalPlayerActivity.EXTRA_TITLE, download.title)
                                        putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, download.posterUrl)
                                        putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, cast)
                                        if (download.seriesId != null) putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, download.seriesId)
                                        if (effSeason != null) putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, effSeason)
                                        if (effEpisode != null) putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, effEpisode)
                                        if (download.movieId != null) putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, download.movieId)
                                        if (!download.imdbId.isNullOrBlank()) putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, download.imdbId)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(launchIntent)
                                } else if (isTv && isActive) {
                                    mediaController?.play()
                                    val launchIntent = Intent(context, LocalPlayerActivity::class.java).apply {
                                        putExtra(LocalPlayerActivity.EXTRA_INFO_HASH, download.infoHash)
                                        putExtra(LocalPlayerActivity.EXTRA_TITLE, download.title)
                                        putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, download.posterUrl)
                                        putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, cast)
                                        if (download.seriesId != null) putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, download.seriesId)
                                        if (effSeason != null) putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, effSeason)
                                        if (effEpisode != null) putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, effEpisode)
                                        if (download.movieId != null) putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, download.movieId)
                                        if (!download.imdbId.isNullOrBlank()) putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, download.imdbId)
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(launchIntent)
                                } else {
                                    val serviceIntent = Intent(context, TorrentDownloadService::class.java).apply {
                                        action = when (effectiveState) {
                                            TorrentDownloadService.STATE_READY,
                                            TorrentDownloadService.STATE_COMPLETED -> TorrentDownloadService.ACTION_PLAY_STREAM
                                            TorrentDownloadService.STATE_PAUSED,
                                            TorrentDownloadService.STATE_FAILED -> TorrentDownloadService.ACTION_RESUME
                                            else -> TorrentDownloadService.ACTION_DOWNLOAD
                                        }
                                        putExtra(TorrentDownloadService.EXTRA_INFO_HASH, download.infoHash)
                                        putExtra(TorrentDownloadService.EXTRA_CAST_WHEN_READY, cast)
                                        putExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, true)
                                        if (download.seriesId != null) putExtra(TorrentDownloadService.EXTRA_SERIES_ID, download.seriesId)
                                        if (effSeason != null) putExtra(TorrentDownloadService.EXTRA_SEASON_NUMBER, effSeason)
                                        if (effEpisode != null) putExtra(TorrentDownloadService.EXTRA_EPISODE_NUMBER, effEpisode)
                                        if (download.movieId != null) putExtra(TorrentDownloadService.EXTRA_MOVIE_ID, download.movieId)
                                        if (!download.imdbId.isNullOrBlank()) putExtra(TorrentDownloadService.EXTRA_IMDB_ID, download.imdbId)
                                        if (!download.posterUrl.isNullOrBlank()) {
                                            putExtra(TorrentDownloadService.EXTRA_POSTER_URL, download.posterUrl)
                                        }
                                        putExtra(TorrentDownloadService.EXTRA_TITLE, download.title)
                                        if (download.magnetUri.isNotBlank()) {
                                            putExtra(TorrentDownloadService.EXTRA_MAGNET_URI, download.magnetUri)
                                        }
                                    }
                                    context.startService(serviceIntent)
                                }
                            } else {
                                // Mobile / Tablet local playback -> Play in Floating PIP
                                val currentMedia = mediaController?.currentMediaItem
                                val curMediaId = currentMedia?.mediaId.orEmpty()
                                val curInfoHash = currentMedia?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_INFO_HASH).orEmpty()
                                val isAlreadyLoaded = isDownloadActiveInPlayer(
                                    download = download,
                                    activeInfoHash = curInfoHash,
                                    activeMediaId = curMediaId,
                                    activeMediaTitle = activeMediaTitle
                                )

                                if (isAlreadyLoaded) {
                                    mediaController?.play()
                                } else if (readyIntent != null) {
                                    val mediaItem = PlayerIntentUtils.buildMediaItem(readyIntent)
                                    mediaController?.setMediaItem(mediaItem)
                                    mediaController?.prepare()
                                    mediaController?.play()
                                } else if (effectiveState == TorrentDownloadService.STATE_COMPLETED && completedFile != null) {
                                    val mediaItem = PlayerIntentUtils.buildMediaItem(download, completedFile)
                                    mediaController?.setMediaItem(mediaItem)
                                    mediaController?.prepare()
                                    mediaController?.play()
                                } else {
                                    val serviceIntent = Intent(context, TorrentDownloadService::class.java).apply {
                                        action = when (effectiveState) {
                                            TorrentDownloadService.STATE_READY,
                                            TorrentDownloadService.STATE_COMPLETED -> TorrentDownloadService.ACTION_PLAY_STREAM
                                            TorrentDownloadService.STATE_PAUSED,
                                            TorrentDownloadService.STATE_FAILED -> TorrentDownloadService.ACTION_RESUME
                                            else -> TorrentDownloadService.ACTION_DOWNLOAD
                                        }
                                        putExtra(TorrentDownloadService.EXTRA_INFO_HASH, download.infoHash)
                                        putExtra(TorrentDownloadService.EXTRA_CAST_WHEN_READY, false)
                                        putExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, true)
                                        if (download.seriesId != null) putExtra(TorrentDownloadService.EXTRA_SERIES_ID, download.seriesId)
                                        if (effSeason != null) putExtra(TorrentDownloadService.EXTRA_SEASON_NUMBER, effSeason)
                                        if (effEpisode != null) putExtra(TorrentDownloadService.EXTRA_EPISODE_NUMBER, effEpisode)
                                        if (download.movieId != null) putExtra(TorrentDownloadService.EXTRA_MOVIE_ID, download.movieId)
                                        if (!download.imdbId.isNullOrBlank()) putExtra(TorrentDownloadService.EXTRA_IMDB_ID, download.imdbId)
                                        if (!download.posterUrl.isNullOrBlank()) {
                                            putExtra(TorrentDownloadService.EXTRA_POSTER_URL, download.posterUrl)
                                        }
                                        putExtra(TorrentDownloadService.EXTRA_TITLE, download.title)
                                        if (download.magnetUri.isNotBlank()) {
                                            putExtra(TorrentDownloadService.EXTRA_MAGNET_URI, download.magnetUri)
                                        }
                                    }
                                    context.startService(serviceIntent)
                                }
                            }
                        }

                        TorrentDownloadItem(
                            download = download,
                            activeBuffer = activeBuffer,
                            isTv = isTv,
                            isActive = isActive,
                            isPlaying = isMediaPlaying,
                            isCasting = isCasting,
                            activeRouteName = activeRouteName,
                            isPlayPending = isPlayPending,
                            isPauseResumePending = isPauseResumePending,
                            isDeletePending = isDeletePending,
                            onToggleActivePlayback = {
                                if (isTv) {
                                    if (!isMediaPlaying) {
                                        playItem(isCasting)
                                    } else {
                                        mediaController?.pause()
                                    }
                                } else {
                                    LocalPlayerActivity.finishBackgroundPlayer()
                                    val hash = download.infoHash
                                    val previousPlaying = isMediaPlaying
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    pendingPlayHashes = pendingPlayHashes + hash
                                    if (isMediaPlaying) mediaController?.pause() else mediaController?.play()
                                    coroutineScope.launch {
                                        val start = System.currentTimeMillis()
                                        while (System.currentTimeMillis() - start < 3500) {
                                            delay(150)
                                            if (isMediaPlaying != previousPlaying) break
                                        }
                                        pendingPlayHashes = pendingPlayHashes - hash
                                    }
                                }
                            },
                            onPauseResume = {
                                val hash = download.infoHash
                                val previousState = download.state
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                pendingPauseResumeHashes = pendingPauseResumeHashes + hash
                                viewModel.togglePause(context, download)
                                coroutineScope.launch {
                                    val start = System.currentTimeMillis()
                                    while (System.currentTimeMillis() - start < 3500) {
                                        delay(150)
                                        val current = downloads.firstOrNull { it.infoHash == hash }
                                        if (current == null || current.state != previousState) break
                                    }
                                    pendingPauseResumeHashes = pendingPauseResumeHashes - hash
                                }
                            },
                            onDelete = {
                                downloadToDelete = download
                            },
                            onPlay = playItem
                        )
                    }
                }
            }

            CastCodecWarningObserver(
                player = mediaController,
                streamUrl = downloads.firstOrNull { it.infoHash == activeMediaId }?.mediaPath,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (!isTv) padding.calculateBottomPadding() + 16.dp else 16.dp)
            )
        }
    }

    if (showCastBottomSheet) {
        CastBottomSheet(
            onDismissRequest = { showCastBottomSheet = false },
            themeMode = effectiveThemeMode
        )
    }

    downloadToDelete?.let { target ->
        DeleteTorrentDownloadsDialog(
            mediaTitle = target.title,
            themeMode = effectiveThemeMode,
            onConfirmDelete = {
                downloadToDelete = null
                val hash = target.infoHash
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                pendingDeleteHashes = pendingDeleteHashes + hash
                val curMedia = mediaController?.currentMediaItem
                val curMediaId = curMedia?.mediaId.orEmpty()
                val curInfoHash = curMedia?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_INFO_HASH).orEmpty()
                val isTargetActive = isDownloadActiveInPlayer(
                    download = target,
                    activeInfoHash = curInfoHash,
                    activeMediaId = curMediaId,
                    activeMediaTitle = activeMediaTitle
                )
                if (isTargetActive) {
                    try {
                        mediaController?.stop()
                        mediaController?.clearMediaItems()
                        LocalPlayerActivity.finishBackgroundPlayer(onlyInfoHash = hash)
                    } catch (_: Exception) {}
                }
                viewModel.delete(context, target)
                coroutineScope.launch {
                    val start = System.currentTimeMillis()
                    while (System.currentTimeMillis() - start < 3500) {
                        delay(150)
                        if (downloads.none { it.infoHash == hash }) break
                    }
                    pendingDeleteHashes = pendingDeleteHashes - hash
                }
            },
            onKeep = {
                downloadToDelete = null
            }
        )
    }
}

/**
 * Renders progress and controls for one local torrent with separate Player and Torrent status rows.
 *
 * @param download Persisted transfer state.
 * @param isTv Whether to use native TV surfaces and actions.
 * @param isActive Whether this item is currently selected or playing in the player.
 * @param isPlaying Whether media is actively playing.
 * @param isCasting Whether media is currently casting.
 * @param activeRouteName Name of active cast route.
 * @param onToggleActivePlayback Toggles play/pause for active playback.
 * @param onPauseResume Toggles the current transfer state.
 * @param onDelete Deletes the job and its private media files.
 * @param onPlay Starts verified local playback through the app's range-checked media server.
 */
@Composable
private fun TorrentDownloadItem(
    download: TorrentDownload,
    isTv: Boolean,
    activeBuffer: TorrentBufferState? = null,
    isActive: Boolean = false,
    isPlaying: Boolean = false,
    isCasting: Boolean = false,
    activeRouteName: String = "",
    isPlayPending: Boolean = false,
    isPauseResumePending: Boolean = false,
    isDeletePending: Boolean = false,
    onToggleActivePlayback: () -> Unit = {},
    onPauseResume: () -> Unit,
    onDelete: () -> Unit,
    onPlay: (Boolean) -> Unit,
    initialChildFocused: Boolean = false
) {
    val effectiveState = resolveEffectiveDownloadState(download, activeBuffer)
    val completed = effectiveState == TorrentDownloadService.STATE_COMPLETED
    val playable = completed || effectiveState == TorrentDownloadService.STATE_READY
    val pausedOrFailed = effectiveState == TorrentDownloadService.STATE_PAUSED ||
        effectiveState == TorrentDownloadService.STATE_FAILED
    val isDownloading = !completed && !pausedOrFailed

    val statusSnapshot = remember(download, activeBuffer, isActive, isPlaying, isCasting, activeRouteName) {
        TorrentCardStatusResolver.resolve(
            download = download,
            activeBuffer = activeBuffer,
            releaseHash = download.infoHash,
            isCurrentPlayerItem = isActive,
            isPlaying = isPlaying,
            isCasting = isCasting,
            activeRouteName = activeRouteName
        ) ?: TorrentCardStatusSnapshot(
            playerKind = TorrentPlayerStatusKind.IDLE,
            transferKind = TorrentTransferStatusKind.DOWNLOADING,
            isCurrentPlayerItem = isActive,
            activeRouteName = activeRouteName,
            progressPercent = download.progressPercent.coerceIn(0, 100),
            numSeeds = download.numSeeds,
            numPeers = download.numPeers
        )
    }

    val cardContent: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = download.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (statusSnapshot.downloadSpeedBytes > 0L) {
                Text(
                    text = formatTransferRate(statusSnapshot.downloadSpeedBytes),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            TorrentStatusRows(
                status = statusSnapshot,
                isTv = isTv
            )

            if (!completed) {
                LinearProgressIndicator(
                    progress = { (statusSnapshot.progressPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            }

            TorrentActionButtonsRow(
                isTv = isTv,
                isExternalMode = false,
                hasLocalState = true,
                isCurrentPlayerItem = isActive,
                isPlaying = isPlaying,
                isCasting = isCasting,
                isPlayable = playable,
                isCompleted = completed,
                isDownloading = isDownloading,
                isPausedOrFailed = pausedOrFailed,
                canDelete = true,
                isPlayPending = isPlayPending,
                isDownloadPending = isPauseResumePending,
                isDeletePending = isDeletePending,
                onPlayClick = {
                    if (isActive) {
                        if (isTv && shouldOpenFullscreenOnTvPlay(isTv = true, isActive = true, isPlaying = isPlaying)) {
                            onPlay(isCasting)
                        } else {
                            onToggleActivePlayback()
                        }
                    } else {
                        onPlay(isCasting)
                    }
                },
                onDownloadClick = if (!completed) onPauseResume else null,
                onDeleteClick = onDelete
            )
        }
    }

    val activeBorder = if (isActive) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null

    if (isTv) {
        val tvFocusState = rememberTvCardChildFocus(
            isTv = true,
            isActiveHighlighted = isActive,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            initialFocused = initialChildFocused
        )
        val effectiveBorder = when {
            activeBorder != null -> activeBorder
            tvFocusState.style.useFocusedBorder -> tvFocusedContrastBorder(MaterialTheme.colorScheme.onSurface)
            else -> null
        }
        TvSurface(
            modifier = Modifier
                .zIndex(tvFocusState.style.zIndex)
                .bringFullCardIntoViewOnChildRequest()
                .fillMaxWidth()
                .onFocusChanged(tvFocusState.onFocusStateChanged)
                .focusGroup()
                .graphicsLayer {
                    val scale = tvFocusState.scaleState.value
                    scaleX = scale
                    scaleY = scale
                    alpha = if (isDeletePending) 0.55f else 1f
                }
                .then(if (effectiveBorder != null) Modifier.border(effectiveBorder, MaterialTheme.shapes.medium) else Modifier),
            shape = MaterialTheme.shapes.medium,
            colors = SurfaceDefaults.colors(
                containerColor = tvFocusState.animatedContainerColor,
                contentColor = MaterialTheme.colorScheme.onSurface
            )
        ) {
            cardContent()
        }
    } else {
        Card(
            modifier = Modifier.alpha(if (isDeletePending) 0.55f else 1f),
            border = activeBorder,
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface
            )
        ) {
            cardContent()
        }
    }
}

@LightDarkPreviews
@Composable
private fun TorrentDownloadItemPreview() {
    LaTorrentolaTheme {
        Surface {
            TorrentDownloadItem(
                download = TorrentDownload(
                    infoHash = "HASH1",
                    magnetUri = "magnet:?",
                    title = "Inception (2010)",
                    state = "DOWNLOADING",
                    progressPercent = 50,
                    mediaPath = null,
                    castWhenReady = false,
                    updatedAtMillis = System.currentTimeMillis(),
                    numSeeds = 12,
                    numPeers = 5
                ),
                isTv = false,
                isPlayPending = false,
                isPauseResumePending = false,
                isDeletePending = false,
                onPauseResume = {},
                onDelete = {},
                onPlay = {}
            )
        }
    }
}

@Preview(name = "Fold 320 Completed Paused", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true, widthDp = 320)
@Preview(name = "Light Completed Paused", uiMode = Configuration.UI_MODE_NIGHT_NO, showBackground = true, widthDp = 360)
@Composable
private fun TorrentDownloadItemCompletedPausedPreview() {
    LaTorrentolaTheme {
        Surface {
            TorrentDownloadItem(
                download = TorrentDownload(
                    infoHash = "HASH2",
                    magnetUri = "magnet:?",
                    title = "Inception (2010) 1080p BluRay",
                    state = TorrentDownloadService.STATE_COMPLETED,
                    progressPercent = 100,
                    mediaPath = "/movies/inception.mkv",
                    castWhenReady = false,
                    updatedAtMillis = System.currentTimeMillis(),
                    numSeeds = 0,
                    numPeers = 0
                ),
                isTv = false,
                isActive = true,
                isPlaying = false,
                isCasting = false,
                onPauseResume = {},
                onDelete = {},
                onPlay = {}
            )
        }
    }
}

@Preview(device = "id:tv_1080p")
@Composable
private fun TorrentDownloadItemTvPreview() {
    TvLaTorrentolaTheme(themeMode = PreferenceManager.THEME_DARK) {
        TvSurface {
            TorrentDownloadItem(
                download = TorrentDownload(
                    infoHash = "HASH1",
                    magnetUri = "magnet:?",
                    title = "Inception (2010)",
                    state = "DOWNLOADING",
                    progressPercent = 50,
                    mediaPath = null,
                    castWhenReady = false,
                    updatedAtMillis = System.currentTimeMillis(),
                    numSeeds = 12,
                    numPeers = 5
                ),
                isTv = true,
                isPlayPending = false,
                isPauseResumePending = true,
                isDeletePending = false,
                onPauseResume = {},
                onDelete = {},
                onPlay = {}
            )
        }
    }
}

@Preview(name = "TV Child Focused - Dark", device = "id:tv_1080p", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun TorrentDownloadItemTvFocusedDarkPreview() {
    TvLaTorrentolaTheme(themeMode = PreferenceManager.THEME_DARK) {
        TvSurface {
            Box(modifier = Modifier.padding(24.dp)) {
                TorrentDownloadItem(
                    download = TorrentDownload(
                        infoHash = "HASH1",
                        magnetUri = "magnet:?",
                        title = "Inception (2010)",
                        state = "DOWNLOADING",
                        progressPercent = 50,
                        mediaPath = null,
                        castWhenReady = false,
                        updatedAtMillis = System.currentTimeMillis(),
                        numSeeds = 12,
                        numPeers = 5
                    ),
                    isTv = true,
                    isPlayPending = false,
                    isPauseResumePending = false,
                    isDeletePending = false,
                    onPauseResume = {},
                    onDelete = {},
                    onPlay = {},
                    initialChildFocused = true
                )
            }
        }
    }
}

@Preview(name = "TV Child Focused - Light", device = "id:tv_1080p", uiMode = Configuration.UI_MODE_NIGHT_NO, showBackground = true)
@Composable
private fun TorrentDownloadItemTvFocusedLightPreview() {
    TvLaTorrentolaTheme(themeMode = PreferenceManager.THEME_LIGHT) {
        TvSurface {
            Box(modifier = Modifier.padding(24.dp)) {
                TorrentDownloadItem(
                    download = TorrentDownload(
                        infoHash = "HASH1",
                        magnetUri = "magnet:?",
                        title = "Inception (2010)",
                        state = "DOWNLOADING",
                        progressPercent = 50,
                        mediaPath = null,
                        castWhenReady = false,
                        updatedAtMillis = System.currentTimeMillis(),
                        numSeeds = 12,
                        numPeers = 5
                    ),
                    isTv = true,
                    isPlayPending = false,
                    isPauseResumePending = false,
                    isDeletePending = false,
                    onPauseResume = {},
                    onDelete = {},
                    onPlay = {},
                    initialChildFocused = true
                )
            }
        }
    }
}

internal fun resolveEffectiveDownloadState(
    download: TorrentDownload,
    activeBuffer: TorrentBufferState?
): String {
    val isBufferActive = activeBuffer != null &&
        download.infoHash.isNotBlank() &&
        activeBuffer.infoHash.equals(download.infoHash, ignoreCase = true)
    val completed = download.state == TorrentDownloadService.STATE_COMPLETED ||
        download.progressPercent >= 100 ||
        (isBufferActive && (activeBuffer.state == TorrentDownloadService.STATE_COMPLETED || activeBuffer.totalProgress >= 1.0f))
    return when {
        completed -> TorrentDownloadService.STATE_COMPLETED
        isBufferActive -> activeBuffer.state
        else -> download.state
    }
}

internal fun isDownloadActiveInPlayer(
    download: TorrentDownload,
    activeInfoHash: String,
    activeMediaId: String,
    activeMediaTitle: String
): Boolean {
    if (activeMediaTitle.isBlank() && activeMediaId.isBlank() && activeInfoHash.isBlank()) {
        return false
    }
    val (detectedS, detectedE) = LocalPlayerActivity.extractSeasonAndEpisode(download.title)
    val effSeason = download.seasonNumber ?: detectedS.takeIf { it > 0 }
    val effEpisode = download.episodeNumber ?: detectedE.takeIf { it > 0 }
    val canonicalEpisodeId = if ((effSeason ?: 0) > 0 && (effEpisode ?: 0) > 0) {
        MediaIdHelper.forEpisode(
            imdbId = download.imdbId,
            seriesId = download.seriesId ?: 0,
            seasonNumber = effSeason ?: 0,
            episodeNumber = effEpisode ?: 0,
            title = download.title
        )
    } else {
        null
    }
    val hasMatchingEpisodeToken = effSeason != null && effEpisode != null &&
        activeMediaId.contains("_s${effSeason}_e${effEpisode}", ignoreCase = true)

    return (activeInfoHash.isNotBlank() && activeInfoHash.equals(download.infoHash, ignoreCase = true)) ||
        activeMediaId == download.infoHash ||
        activeMediaId.contains(download.infoHash, ignoreCase = true) ||
        (download.movieId != null && download.movieId > 0 && activeMediaId == download.movieId.toString()) ||
        (canonicalEpisodeId != null && activeMediaId == canonicalEpisodeId) ||
        hasMatchingEpisodeToken ||
        activeMediaTitle.equals(download.title, ignoreCase = true)
}

internal fun shouldOpenFullscreenOnTvPlay(isTv: Boolean, isActive: Boolean, isPlaying: Boolean): Boolean =
    isTv && (!isActive || !isPlaying)

