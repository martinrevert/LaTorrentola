@file:Suppress("FunctionName")

package com.martinrevert.latorrentola.ui.downloads

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import com.martinrevert.latorrentola.utils.MediaIdHelper
import com.martinrevert.latorrentola.utils.TorrentCardActionHandler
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
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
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
    var activePlaybackState by remember { mutableIntStateOf(Player.STATE_IDLE) }
    var isMediaPlaying by remember { mutableStateOf(false) }

    DisposableEffect(mediaController) {
        val controller = mediaController ?: return@DisposableEffect onDispose {}
        fun update() {
            activeMediaId = controller.currentMediaItem?.mediaId.orEmpty()
            activeMediaTitle = controller.currentMediaItem?.mediaMetadata?.title?.toString().orEmpty()
            activeInfoHash = controller.currentMediaItem?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_INFO_HASH).orEmpty()
            activePlaybackState = controller.playbackState
            isMediaPlaying = controller.isPlaying
        }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) { update() }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { update() }
            override fun onPlaybackStateChanged(playbackState: Int) { update() }
            override fun onTimelineChanged(timeline: Timeline, reason: Int) { update() }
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
    var activePlayJob by remember { mutableStateOf<Job?>(null) }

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
                        // TV focus: track first visible item position
                        var itemIndex by remember { mutableIntStateOf(0) }
                        LaunchedEffect(key = download) {
                            itemIndex.value = items(downloads, key = TorrentDownload::infoHash) { it -> (it.infoHash) }.indexOf(download.infoHash)
                        }
                        val episodeMeta = resolveEffectiveEpisodeMetadata(download)
                        val effSeason = episodeMeta.seasonNumber.takeIf { episodeMeta.isEpisode }
                        val effEpisode = episodeMeta.episodeNumber.takeIf { episodeMeta.isEpisode && it > 0 }
                        val isActive = isDownloadActiveInPlayer(
                            download = download,
                            activeInfoHash = activeInfoHash,
                            activeMediaId = activeMediaId,
                            activeMediaTitle = activeMediaTitle,
                            activePlaybackState = activePlaybackState,
                            isMediaPlaying = isMediaPlaying
                        )
                        val isPlayPending = download.infoHash in pendingPlayHashes
                        val isPauseResumePending = download.infoHash in pendingPauseResumeHashes
                        val isDeletePending = download.infoHash in pendingDeleteHashes

                        val playItem: (Boolean) -> Unit = { cast ->
                            activePlayJob?.cancel()
                            activePlayJob = null
                            val hash = download.infoHash
                            if (!isActive) {
                                TorrentCardActionHandler.preemptOtherTransfersAndPlayback(
                                    context = context,
                                    releaseHash = hash,
                                    activeBuffer = activeBuffer,
                                    mediaController = mediaController
                                )
                            }
                            LocalPlayerActivity.finishBackgroundPlayer(exceptInfoHash = hash)
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            pendingPlayHashes = pendingPlayHashes + hash
                            coroutineScope.launch {
                                val start = System.currentTimeMillis()
                                while (System.currentTimeMillis() - start < 3500) {
                                    delay(200)
                                    val curItem = mediaController?.currentMediaItem
                                    val curHash = curItem?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_INFO_HASH).orEmpty()
                                    val curId = curItem?.mediaId.orEmpty()
                                    val matchesThisItem = hash.isNotBlank() && (
                                        (curHash.isNotBlank() && curHash.equals(hash, ignoreCase = true)) ||
                                            curId.contains(hash, ignoreCase = true)
                                        )
                                    if (matchesThisItem && (mediaController?.isPlaying == true)) break
                                }
                                pendingPlayHashes = pendingPlayHashes - hash
                            }

                            val effectiveState = resolveEffectiveDownloadState(download, activeBuffer)
                            val readyIntent = if (
                                (effectiveState == TorrentDownloadService.STATE_READY ||
                                    effectiveState == TorrentDownloadService.STATE_COMPLETED) &&
                                TorrentDownloadService.isReadyStreamAlive(download.infoHash)
                            ) {
                                TorrentDownloadService.getReadyPlayerIntent(download.infoHash)
                            } else {
                                null
                            }
                            val completedFile = download.mediaPath?.let(::File)?.takeIf { it.isFile && it.canRead() }
                            val fallbackNextEpInfo = readyIntent?.getStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO)
                                ?: TorrentDownloadService.getReadyPlayerIntent(download.infoHash)
                                    ?.getStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO)

                            if (isTv || cast) {
                                if (isActive && !(mediaController?.isPlaying ?: isMediaPlaying)) {
                                    mediaController?.play()
                                }
                                if (readyIntent != null) {
                                    try {
                                        val launchIntent = Intent(readyIntent).apply {
                                            putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, cast)
                                            if (isActive && !isTv) putExtra(LocalPlayerActivity.EXTRA_FROM_PIP, true)
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        context.startActivity(launchIntent)
                                    } catch (e: Exception) {
                                        Log.w("TorrentDownloadsScreen", "Failed to start activity with ready intent, falling back to service: ${e.message}")
                                    }
                                } else if (effectiveState == TorrentDownloadService.STATE_COMPLETED && completedFile != null) {
                                    val launchIntent = Intent(context, LocalPlayerActivity::class.java).apply {
                                        putExtra(LocalPlayerActivity.EXTRA_FILE_PATH, completedFile.absolutePath)
                                        putExtra(LocalPlayerActivity.EXTRA_INFO_HASH, download.infoHash)
                                        putExtra(LocalPlayerActivity.EXTRA_TITLE, download.title)
                                        putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, download.posterUrl)
                                        putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, cast)
                                        if (isActive && !isTv) putExtra(LocalPlayerActivity.EXTRA_FROM_PIP, true)
                                        if (download.seriesId != null) putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, download.seriesId)
                                        if (effSeason != null) putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, effSeason)
                                        if (effEpisode != null) putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, effEpisode)
                                        if (download.movieId != null) putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, download.movieId)
                                        if (!download.imdbId.isNullOrBlank()) putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, download.imdbId)
                                        if (!fallbackNextEpInfo.isNullOrEmpty()) {
                                            putStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO, fallbackNextEpInfo)
                                        }
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(launchIntent)
                                } else if ((isTv || cast) && isActive) {
                                    mediaController?.play()
                                    val activeStreamUrl = mediaController?.currentMediaItem?.localConfiguration?.uri?.toString()
                                        ?: mediaController?.currentMediaItem?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_STREAM_URL)
                                    val isPartial = mediaController?.currentMediaItem?.mediaMetadata?.extras?.getBoolean(
                                        LocalPlayerActivity.EXTRA_PARTIAL_TORRENT_STREAM,
                                        false
                                    ) == true || (activeStreamUrl?.startsWith("http://127.0.0.1", ignoreCase = true) == true)
                                    val launchIntent = Intent(context, LocalPlayerActivity::class.java).apply {
                                        putExtra(LocalPlayerActivity.EXTRA_INFO_HASH, download.infoHash)
                                        putExtra(LocalPlayerActivity.EXTRA_TITLE, download.title)
                                        putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, download.posterUrl)
                                        putExtra(LocalPlayerActivity.EXTRA_CAST_ENABLED, cast)
                                        if (!isTv) putExtra(LocalPlayerActivity.EXTRA_FROM_PIP, true)
                                        if (!activeStreamUrl.isNullOrBlank()) putExtra(LocalPlayerActivity.EXTRA_STREAM_URL, activeStreamUrl)
                                        if (isPartial) putExtra(LocalPlayerActivity.EXTRA_PARTIAL_TORRENT_STREAM, true)
                                        if (download.seriesId != null) putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, download.seriesId)
                                        if (effSeason != null) putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, effSeason)
                                        if (effEpisode != null) putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, effEpisode)
                                        if (download.movieId != null) putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, download.movieId)
                                        if (!download.imdbId.isNullOrBlank()) putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, download.imdbId)
                                        if (!fallbackNextEpInfo.isNullOrEmpty()) {
                                            putStringArrayListExtra(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO, fallbackNextEpInfo)
                                        }
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(launchIntent)
                                } else {
                                    try {
                                        mediaController?.stop()
                                        mediaController?.clearMediaItems()
                                    } catch (_: Exception) {}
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
                                        if (!fallbackNextEpInfo.isNullOrEmpty()) {
                                            putStringArrayListExtra(TorrentDownloadService.EXTRA_NEXT_EPISODE_INFO, fallbackNextEpInfo)
                                        }
                                    }
                                    context.startService(serviceIntent)
                                }
                            } else {
                                // Mobile / Tablet local playback -> Play in Floating PIP
                                val currentMedia = mediaController?.currentMediaItem
                                val curMediaId = currentMedia?.mediaId.orEmpty()
                                val curInfoHash = currentMedia?.mediaMetadata?.extras?.getString(LocalPlayerActivity.EXTRA_INFO_HASH).orEmpty()
                                val curPlaybackState = mediaController?.playbackState ?: activePlaybackState
                                val curPlaying = mediaController?.isPlaying ?: isMediaPlaying
                                val isAlreadyLoaded = (curPlaying || (curPlaybackState != Player.STATE_IDLE && curPlaybackState != Player.STATE_ENDED)) &&
                                    download.infoHash.isNotBlank() &&
                                    (
                                        (curInfoHash.isNotBlank() && curInfoHash.equals(download.infoHash, ignoreCase = true)) ||
                                            curMediaId.contains(download.infoHash, ignoreCase = true)
                                        )

                                if (isAlreadyLoaded) {
                                    mediaController?.play()
                                } else if (readyIntent != null || (effectiveState == TorrentDownloadService.STATE_COMPLETED && completedFile != null)) {
                                    if (currentMedia != null) {
                                        try {
                                            mediaController?.stop()
                                            mediaController?.clearMediaItems()
                                        } catch (_: Exception) {}
                                    }
                                    val baseMediaItem = if (readyIntent != null) {
                                        val enrichedReadyIntent = enrichReadyIntent(
                                            readyIntent = readyIntent,
                                            download = download,
                                            effSeason = effSeason,
                                            effEpisode = effEpisode
                                        )
                                        PlayerIntentUtils.buildMediaItem(enrichedReadyIntent)
                                    } else {
                                        val built = PlayerIntentUtils.buildMediaItem(download, completedFile!!)
                                        if (!fallbackNextEpInfo.isNullOrEmpty()) {
                                            val updatedExtras = Bundle(built.mediaMetadata.extras ?: Bundle()).apply {
                                                putStringArrayList(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO, fallbackNextEpInfo)
                                            }
                                            val updatedMetadata = built.mediaMetadata.buildUpon()
                                                .setExtras(updatedExtras)
                                                .build()
                                            built.buildUpon().setMediaMetadata(updatedMetadata).build()
                                        } else {
                                            built
                                        }
                                    }
                                    activePlayJob = coroutineScope.launch {
                                        val resumePos = viewModel.getResumePositionMs(download)
                                        ensureActive()
                                        mediaController?.setMediaItem(baseMediaItem, resumePos)
                                        mediaController?.prepare()
                                        mediaController?.play()
                                    }
                                } else {
                                    try {
                                        mediaController?.stop()
                                        mediaController?.clearMediaItems()
                                    } catch (_: Exception) {}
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
                                        if (!fallbackNextEpInfo.isNullOrEmpty()) {
                                            putStringArrayListExtra(TorrentDownloadService.EXTRA_NEXT_EPISODE_INFO, fallbackNextEpInfo)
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
                                activePlayJob?.cancel()
                                activePlayJob = null
                                if (isTv) {
                                    if (!isMediaPlaying) {
                                        playItem(isCasting)
                                    } else {
                                        mediaController?.pause()
                                    }
                                } else {
                                    LocalPlayerActivity.finishBackgroundPlayer()
                                    val hash = download.infoHash
                                    val controller = mediaController
                                    val previousPlaying = controller?.isPlaying ?: isMediaPlaying
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    pendingPlayHashes = pendingPlayHashes + hash
                                    if (previousPlaying) controller?.pause() else controller?.play()
                                    coroutineScope.launch {
                                        val start = System.currentTimeMillis()
                                        while (System.currentTimeMillis() - start < 3500) {
                                            delay(150)
                                            val livePlaying = mediaController?.isPlaying
                                            if (livePlaying == null || livePlaying != previousPlaying) break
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
                                        val current = viewModel.downloads.value.firstOrNull {
                                            it.infoHash.equals(hash, ignoreCase = true)
                                        }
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
                streamUrl = downloads.firstOrNull {
                    it.infoHash.equals(activeInfoHash, ignoreCase = true) || it.infoHash == activeMediaId
                }?.mediaPath,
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
                activePlayJob?.cancel()
                activePlayJob = null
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
                    activeMediaTitle = curMedia?.mediaMetadata?.title?.toString().orEmpty(),
                    activePlaybackState = mediaController?.playbackState ?: activePlaybackState,
                    isMediaPlaying = mediaController?.isPlaying ?: isMediaPlaying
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
                        if (viewModel.downloads.value.none { it.infoHash.equals(hash, ignoreCase = true) }) break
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
                        if ((isTv && shouldOpenFullscreenOnTvPlay(isTv = true, isActive = true, isPlaying = isPlaying)) ||
                            (isCasting && !isPlaying)
                        ) {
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

internal data class EffectiveEpisodeMetadata(
    val seasonNumber: Int,
    val episodeNumber: Int,
    val isEpisode: Boolean
)

internal fun resolveEffectiveEpisodeMetadata(download: TorrentDownload): EffectiveEpisodeMetadata {
    val (detectedS, detectedE) = LocalPlayerActivity.extractSeasonAndEpisode(download.title)
    val storedEpisode = download.episodeNumber?.takeIf { it > 0 }
    val storedSeason = download.seasonNumber?.takeIf { it > 0 || (it == 0 && storedEpisode != null) }
    val effEpisode = storedEpisode ?: detectedE.takeIf { it > 0 } ?: 0
    val effSeason = storedSeason ?: detectedS.takeIf { it >= 0 && detectedE > 0 } ?: 0
    val isEpisode = (download.seriesId ?: 0) > 0 || effEpisode > 0
    return EffectiveEpisodeMetadata(
        seasonNumber = effSeason,
        episodeNumber = effEpisode,
        isEpisode = isEpisode
    )
}

@VisibleForTesting
internal fun enrichReadyIntent(
    readyIntent: Intent,
    download: TorrentDownload,
    effSeason: Int?,
    effEpisode: Int?
): Intent = Intent(readyIntent).apply {
    val seriesId = download.seriesId ?: 0
    // Set series ID if not already set in intent and we have a valid series ID
    val intentSeriesId = getIntExtra(LocalPlayerActivity.EXTRA_SERIES_ID, -1)
    if (seriesId > 0 && intentSeriesId <= 0) {
        putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, seriesId)
    }

    // Set episode number if not already set and we have a valid episode number
    val intentEpisode = getIntExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, -1)
    if (effEpisode != null && effEpisode > 0 && intentEpisode <= 0) {
        putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, effEpisode)
    }

    // Set season number if not already set and we have valid season/episode info
    // Rule: override if (new season > 0) OR (new season == 0 AND new episode > 0 AND old season < 0 OR old season == 0 AND old episode <= 0)
    val intentSeason = getIntExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, -1)
    val intentEpisodeOld = getIntExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, -1)
    if (effSeason != null) {
        val shouldSetSeason = effSeason > 0 ||
            (effSeason == 0 && effEpisode != null && effEpisode > 0 &&
                (intentSeason < 0 || (intentSeason == 0 && intentEpisodeOld <= 0)))
        if (shouldSetSeason) {
            putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, effSeason)
        }
    }

    // Set movie ID if not already set in intent
    val intentMovieId = getIntExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, -1)
    val movieId = download.movieId ?: 0
    if (movieId > 0 && intentMovieId <= 0) {
        putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, movieId)
    }

    // Set IMDb ID if not already set in intent
    val intentImdbId = getStringExtra(LocalPlayerActivity.EXTRA_IMDB_ID)
    if (!download.imdbId.isNullOrBlank() && (intentImdbId == null || intentImdbId.isNullOrBlank())) {
        putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, download.imdbId)
    }

    // Set poster URL if not already set in intent
    val intentPosterUrl = getStringExtra(LocalPlayerActivity.EXTRA_POSTER_URL)
    if (!download.posterUrl.isNullOrBlank() && (intentPosterUrl == null || intentPosterUrl.isNullOrBlank())) {
        putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, download.posterUrl)
    }
}

private val HEX_INFO_HASH_REGEX = Regex("""(?<![a-fA-F0-9])[a-fA-F0-9]{40}(?![a-fA-F0-9])""")

internal fun isDownloadActiveInPlayer(
    download: TorrentDownload,
    activeInfoHash: String,
    activeMediaId: String,
    activeMediaTitle: String,
    activePlaybackState: Int = Player.STATE_READY,
    isMediaPlaying: Boolean = true
): Boolean {
    if (!isMediaPlaying && (activePlaybackState == Player.STATE_IDLE || activePlaybackState == Player.STATE_ENDED)) {
        return false
    }
    if (activeMediaTitle.isBlank() && activeMediaId.isBlank() && activeInfoHash.isBlank()) {
        return false
    }
    if (activeInfoHash.isNotBlank()) {
        return download.infoHash.isNotBlank() && activeInfoHash.equals(download.infoHash, ignoreCase = true)
    }
    val embeddedHash = HEX_INFO_HASH_REGEX.find(activeMediaId)?.value
    if (embeddedHash != null && !embeddedHash.equals(download.infoHash, ignoreCase = true)) {
        return false
    }
    val episodeMeta = resolveEffectiveEpisodeMetadata(download)
    val effSeason = episodeMeta.seasonNumber.takeIf { episodeMeta.isEpisode }
    val effEpisode = episodeMeta.episodeNumber.takeIf { episodeMeta.isEpisode && it > 0 }
    val canonicalEpisodeId = if (effSeason != null && effEpisode != null) {
        MediaIdHelper.forEpisode(
            imdbId = download.imdbId,
            seriesId = download.seriesId ?: 0,
            seasonNumber = effSeason,
            episodeNumber = effEpisode,
            title = download.title
        )
    } else {
        null
    }
    val hasMatchingEpisodeToken = effSeason != null && effEpisode != null &&
        activeMediaId.contains("_s${effSeason}_e$effEpisode", ignoreCase = true)

    return (download.infoHash.isNotBlank() && (
        activeMediaId == download.infoHash ||
            activeMediaId.contains(download.infoHash, ignoreCase = true)
        )) ||
        (download.movieId != null && download.movieId > 0 && activeMediaId == download.movieId.toString()) ||
        (canonicalEpisodeId != null && activeMediaId == canonicalEpisodeId) ||
        hasMatchingEpisodeToken ||
        activeMediaTitle.equals(download.title, ignoreCase = true)
}

internal fun shouldOpenFullscreenOnTvPlay(isTv: Boolean, isActive: Boolean, isPlaying: Boolean): Boolean =
    isTv && (!isActive || !isPlaying)