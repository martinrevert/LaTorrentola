@file:Suppress("FunctionName")

package com.martinrevert.latorrentola.ui.components

import android.content.res.Configuration
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.focusGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.media3.session.MediaController
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme as TvMaterialTheme
import androidx.tv.material3.Surface as TvSurface
import androidx.tv.material3.SurfaceDefaults as TvSurfaceDefaults
import com.martinrevert.latorrentola.R
import com.martinrevert.latorrentola.model.EZTV.EztvTorrent
import com.martinrevert.latorrentola.model.EZTV.downloadInfoHash
import com.martinrevert.latorrentola.model.YTS.Movie
import com.martinrevert.latorrentola.model.YTS.Torrent
import com.martinrevert.latorrentola.model.torrent.PlaybackCompatibility
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.model.torrent.TorrentHandlingMode
import com.martinrevert.latorrentola.model.torrent.TorrentRelease
import com.martinrevert.latorrentola.model.torrent.VideoQualityGroup
import com.martinrevert.latorrentola.service.TorrentBufferState
import com.martinrevert.latorrentola.service.TorrentDownloadService
import com.martinrevert.latorrentola.ui.theme.LaTorrentolaTheme
import com.martinrevert.latorrentola.ui.theme.TvLaTorrentolaTheme
import com.martinrevert.latorrentola.ui.theme.focusHighlight
import com.martinrevert.latorrentola.utils.MediaControllerHelper
import com.martinrevert.latorrentola.utils.PreferenceManager
import com.martinrevert.latorrentola.utils.TorrentCardAction
import com.martinrevert.latorrentola.utils.TorrentCardActionHandler
import com.martinrevert.latorrentola.utils.TorrentCardVisualState
import com.martinrevert.latorrentola.utils.isTvDevice
import java.util.Locale

/** Formats bytes per second into human-readable transfer rate (KB/s or MB/s). */
fun formatTransferRate(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "0 KB/s"
    val kb = bytesPerSec / 1024.0
    val mb = kb / 1024.0
    return if (mb >= 1.0) {
        String.format(Locale.US, "%.1f MB/s", mb)
    } else {
        String.format(Locale.US, "%.0f KB/s", kb)
    }
}

/**
 * Reusable surface container providing a real-time "Liquid Shimmer Fill & Glowing Edge"
 * visual progress indicator. When [onClick] is `null`, the outer container is non-clickable
 * so explicit inner action buttons receive direct touch and Android TV D-pad focus.
 */
@Composable
fun LiquidShimmerProgressSurface(
    progress: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    containerColor: Color? = null,
    activeBorder: BorderStroke? = null,
    isHighlighted: Boolean = false,
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true,
    themeMode: Int? = null,
    isTvOverride: Boolean? = null,
    content: @Composable BoxScope.() -> Unit
) {
    LiquidShimmerProgressSurfaceImpl(
        progress = progress,
        isActive = isActive,
        modifier = modifier,
        onClick = onClick,
        onLongClick = onLongClick,
        shape = shape,
        containerColor = containerColor,
        activeBorder = activeBorder,
        isHighlighted = isHighlighted,
        focusRequester = focusRequester,
        enabled = enabled,
        themeMode = themeMode,
        isTvOverride = isTvOverride,
        initialChildFocused = false,
        content = content
    )
}

@Composable
internal fun LiquidShimmerProgressSurfaceImpl(
    progress: Float,
    isActive: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    shape: Shape = MaterialTheme.shapes.medium,
    containerColor: Color? = null,
    activeBorder: BorderStroke? = null,
    isHighlighted: Boolean = false,
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true,
    themeMode: Int? = null,
    isTvOverride: Boolean? = null,
    initialChildFocused: Boolean = false,
    content: @Composable BoxScope.() -> Unit
) {
    val context = LocalContext.current
    val isTv = isTvOverride ?: remember(context) { context.isTvDevice() }
    val effectiveThemeMode = remember(context, themeMode) {
        themeMode ?: PreferenceManager(context).getTheme()
    }

    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val screenWidthPx = remember(configuration, density) {
        with(density) { configuration.screenWidthDp.dp.toPx() }
    }
    val waveWidth = remember(screenWidthPx) {
        (screenWidthPx * 0.35f).coerceIn(400f, 900f)
    }

    val animatedProgress by animateFloatAsState(
        targetValue = if (isActive) progress.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 250, easing = FastOutSlowInEasing),
        label = "liquidProgress"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "shimmerTransition")
    val shimmerTranslate by infiniteTransition.animateFloat(
        initialValue = -waveWidth,
        targetValue = screenWidthPx + waveWidth,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "shimmerTranslate"
    )

    val internalContent: @Composable (Color, Color) -> Unit = { primaryColor, primaryContainerColor ->
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(shape)
        ) {
            if (isActive && animatedProgress > 0.005f) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .clip(shape)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedProgress)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        primaryColor.copy(alpha = 0.28f),
                                        primaryContainerColor.copy(alpha = 0.36f),
                                        primaryColor.copy(alpha = 0.28f)
                                    )
                                )
                            )
                    )

                    val shimmerBrush = Brush.linearGradient(
                        colors = listOf(
                            Color.Transparent,
                            primaryColor.copy(alpha = 0.40f),
                            primaryContainerColor.copy(alpha = 0.28f),
                            Color.Transparent
                        ),
                        start = Offset(shimmerTranslate, 0f),
                        end = Offset(shimmerTranslate + waveWidth, waveWidth)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedProgress)
                            .background(shimmerBrush)
                    )

                    if (animatedProgress in 0.01f..0.99f) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .fillMaxHeight()
                                .fillMaxWidth(animatedProgress)
                        ) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .width(3.dp)
                                    .fillMaxHeight()
                                    .background(
                                        Brush.horizontalGradient(
                                            listOf(
                                                primaryColor.copy(alpha = 0.2f),
                                                primaryColor.copy(alpha = 0.95f)
                                            )
                                        )
                                    )
                            )
                        }
                    }
                }
            }

            content()
        }
    }

    if (isTv) {
        TvLaTorrentolaTheme(themeMode = effectiveThemeMode) {
            val surfaceContainerColor = containerColor ?: MaterialTheme.colorScheme.surfaceContainerLow
            val outlineBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
            val primaryColor = TvMaterialTheme.colorScheme.primary
            val primaryContainerColor = TvMaterialTheme.colorScheme.primaryContainer
            if (onClick == null) {
                val isActiveHighlighted = activeBorder != null || isHighlighted
                val tvFocusState = rememberTvCardChildFocus(
                    isTv = true,
                    isActiveHighlighted = isActiveHighlighted,
                    unfocusedContainerColor = surfaceContainerColor,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    initialFocused = initialChildFocused
                )
                val focusedEffectiveBorder = when {
                    activeBorder != null -> activeBorder
                    isHighlighted -> BorderStroke(width = 2.dp, color = primaryColor)
                    tvFocusState.style.useFocusedBorder -> tvFocusedContrastBorder(TvMaterialTheme.colorScheme.onSurface)
                    else -> BorderStroke(width = 1.dp, color = outlineBorderColor)
                }
                TvSurface(
                    shape = shape,
                    colors = TvSurfaceDefaults.colors(
                        containerColor = tvFocusState.animatedContainerColor,
                        contentColor = TvMaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier
                        .zIndex(tvFocusState.style.zIndex)
                        .bringFullCardIntoViewOnChildRequest()
                        .then(modifier)
                        .fillMaxWidth()
                        .onFocusChanged(tvFocusState.onFocusStateChanged)
                        .focusGroup()
                        .graphicsLayer {
                            val scale = tvFocusState.scaleState.value
                            scaleX = scale
                            scaleY = scale
                        }
                        .border(border = focusedEffectiveBorder, shape = shape)
                ) {
                    internalContent(primaryColor, primaryContainerColor)
                }
            } else {
                val effectiveBorder = activeBorder ?: if (isHighlighted) {
                    BorderStroke(width = 2.dp, color = primaryColor)
                } else {
                    BorderStroke(width = 1.dp, color = outlineBorderColor)
                }
                val interactionSource = remember { MutableInteractionSource() }
                TvSurface(
                    onClick = onClick,
                    onLongClick = onLongClick,
                    enabled = enabled,
                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1.01f),
                    shape = ClickableSurfaceDefaults.shape(shape),
                    colors = ClickableSurfaceDefaults.colors(
                        containerColor = surfaceContainerColor,
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = TvMaterialTheme.colorScheme.onSurface,
                        focusedContentColor = TvMaterialTheme.colorScheme.onSurface
                    ),
                    interactionSource = interactionSource,
                    modifier = modifier
                        .fillMaxWidth()
                        .border(border = effectiveBorder, shape = shape)
                        .tvDpadLongClickable(onLongClick)
                        .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                ) {
                    internalContent(primaryColor, primaryContainerColor)
                }
            }
        }
    } else {
        LaTorrentolaTheme(themeMode = effectiveThemeMode) {
            val surfaceContainerColor = containerColor ?: MaterialTheme.colorScheme.surfaceContainerLow
            val outlineBorderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
            val primaryColor = MaterialTheme.colorScheme.primary
            val primaryContainerColor = MaterialTheme.colorScheme.primaryContainer
            val effectiveBorder = activeBorder ?: if (isHighlighted) {
                BorderStroke(width = 2.dp, color = primaryColor)
            } else {
                BorderStroke(width = 1.dp, color = outlineBorderColor)
            }
            Card(
                shape = shape,
                border = effectiveBorder,
                colors = CardDefaults.cardColors(
                    containerColor = surfaceContainerColor,
                    contentColor = MaterialTheme.colorScheme.onSurface
                ),
                modifier = modifier
                    .fillMaxWidth()
                    .then(
                        if (onClick != null) {
                            Modifier
                                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                                .adaptiveLongClickable(onClick = onClick, onLongClick = onLongClick, enabled = enabled)
                                .focusHighlight(shape = shape)
                        } else {
                            Modifier
                        }
                    )
            ) {
                internalContent(primaryColor, primaryContainerColor)
            }
        }
    }
}

/**
 * Legacy YTS movie release card displaying sanitized release metadata, liquid shimmer progress,
 * optional dual Player/Torrent status rows, and unified icon-only action buttons.
 */
@Composable
fun MovieTorrentShimmerCard(
    movie: Movie,
    torrent: Torrent,
    isDownloaded: Boolean,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    containerColor: Color? = null,
    focusRequester: FocusRequester? = null,
    focusUpTarget: FocusRequester? = null,
    themeMode: Int? = null,
    download: TorrentDownload? = null,
    mediaController: MediaController? = null,
    activeBuffer: TorrentBufferState? = TorrentDownloadService.activeBufferState.collectAsStateWithLifecycle().value,
    isCasting: Boolean = false,
    activeRouteName: String = "",
    torrentHandlingMode: TorrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
    onPlayClick: (() -> Unit)? = null,
    onDownloadClick: (() -> Unit)? = null,
    onDeleteClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val isTv = remember(context) { context.isTvDevice() }
    val playbackTick = MediaControllerHelper.rememberPlaybackTick(mediaController)
    val torrentHash = torrent.hash.orEmpty()

    val visualState = remember(
        torrentHash,
        torrent.seeds,
        torrent.peers,
        download,
        activeBuffer,
        mediaController,
        playbackTick,
        mediaController?.isPlaying,
        mediaController?.playbackState,
        mediaController?.currentMediaItem,
        mediaController?.currentMediaItem?.mediaId
    ) {
        TorrentCardActionHandler.resolveVisualState(
            releaseHash = torrentHash,
            releaseSeeds = torrent.seeds ?: 0,
            releasePeers = torrent.peers ?: 0,
            download = download,
            activeBuffer = activeBuffer,
            mediaController = mediaController
        )
    }
    val failureReasons by TorrentDownloadService.failureReasons.collectAsStateWithLifecycle()
    val failureReason = failureReasons[torrentHash.lowercase()]

    val statusSnapshot = remember(
        download,
        activeBuffer,
        failureReason,
        torrentHash,
        visualState.isCurrentPlayerItem,
        visualState.isPlaying,
        isCasting,
        activeRouteName
    ) {
        TorrentCardStatusResolver.resolve(
            download = download,
            activeBuffer = activeBuffer,
            releaseHash = torrentHash,
            isCurrentPlayerItem = visualState.isCurrentPlayerItem,
            isPlaying = visualState.isPlaying,
            isCasting = isCasting,
            activeRouteName = activeRouteName,
            failureReason = failureReason
        )
    }

    val codecLabel = listOfNotNull(
        torrent.videoCodec?.uppercase()?.takeIf { it.isNotBlank() },
        torrent.bitDepth?.let { if (it == "10") "10-BIT" else null },
        torrent.audioChannels?.let { if (it.contains("5.1")) "5.1" else null }
    ).joinToString(" ")

    val releaseDetails = buildString {
        if (!torrent.quality.isNullOrBlank()) append(torrent.quality)
        if (!torrent.type.isNullOrBlank()) {
            if (isNotEmpty()) append(" • ")
            append(torrent.type.uppercase())
        }
        if (codecLabel.isNotBlank()) {
            if (isNotEmpty()) append(" • ")
            append(codecLabel)
        }
    }

    val isConstrainedWidth = LocalConfiguration.current.screenWidthDp < 360
    val isExternalMode = torrentHandlingMode == TorrentHandlingMode.EXTERNAL_CLIENT

    LiquidShimmerProgressSurface(
        progress = if (visualState.isDownloaded) 1.0f else visualState.readyProgress,
        isActive = visualState.isActive,
        onClick = null,
        containerColor = containerColor,
        isHighlighted = visualState.isCurrentPlayerItem,
        themeMode = themeMode,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (isConstrainedWidth) 12.dp else 16.dp,
                    vertical = if (isConstrainedWidth) 10.dp else 12.dp
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = movie.title ?: stringResource(R.string.torrent_download_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = releaseDetails.ifBlank { torrent.quality ?: "" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                CompactTorrentMetaRow(
                    formattedSize = torrent.size.orEmpty(),
                    seeds = visualState.seeds,
                    speedBytes = visualState.downloadSpeedBytes,
                    hasLocalState = visualState.hasLocalState,
                    isCloudDownloaded = isDownloaded && !visualState.hasLocalState
                )
            }

            if (statusSnapshot != null) {
                TorrentStatusRows(status = statusSnapshot, isTv = isTv)
                if (!visualState.isDownloaded) {
                    LinearProgressIndicator(
                        progress = { (statusSnapshot.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = if (isTv) TvMaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary,
                        trackColor = if (isTv) TvMaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }

            TorrentActionButtonsRow(
                isTv = isTv,
                isExternalMode = isExternalMode,
                hasLocalState = visualState.hasLocalState,
                isCurrentPlayerItem = visualState.isCurrentPlayerItem,
                isPlaying = visualState.isPlaying,
                isCasting = isCasting,
                isPlayable = visualState.isReady || visualState.isDownloaded,
                isCompleted = visualState.isDownloaded,
                isDownloading = visualState.isDownloading,
                isPausedOrFailed = visualState.isPausedDownload || visualState.isFailedDownload,
                canDelete = visualState.canDelete || (isDownloaded && (onDeleteClick != null || onLongClick != null)),
                isChecking = visualState.isChecking,
                onPlayClick = onPlayClick ?: onClick,
                onDownloadClick = onDownloadClick ?: onClick,
                onDeleteClick = onDeleteClick ?: onLongClick,
                firstActionFocusRequester = focusRequester,
                focusUpTarget = focusUpTarget
            )
        }
    }
}

/**
 * Legacy EZTV Episode release card with real-time liquid shimmer fill, optional dual
 * Player/Torrent status rows, and unified icon-only action buttons.
 */
@Composable
fun EpisodeTorrentShimmerCard(
    torrent: EztvTorrent,
    isDownloaded: Boolean,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    containerColor: Color? = null,
    focusRequester: FocusRequester? = null,
    focusUpTarget: FocusRequester? = null,
    themeMode: Int? = null,
    download: TorrentDownload? = null,
    mediaController: MediaController? = null,
    activeBuffer: TorrentBufferState? = TorrentDownloadService.activeBufferState.collectAsStateWithLifecycle().value,
    isCasting: Boolean = false,
    activeRouteName: String = "",
    torrentHandlingMode: TorrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
    onPlayClick: (() -> Unit)? = null,
    onDownloadClick: (() -> Unit)? = null,
    onDeleteClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val isTv = remember(context) { context.isTvDevice() }
    val playbackTick = MediaControllerHelper.rememberPlaybackTick(mediaController)
    val torrentHash = torrent.downloadInfoHash().orEmpty()

    val visualState = remember(
        torrentHash,
        torrent.seeds,
        torrent.peers,
        download,
        activeBuffer,
        mediaController,
        playbackTick,
        mediaController?.isPlaying,
        mediaController?.playbackState,
        mediaController?.currentMediaItem,
        mediaController?.currentMediaItem?.mediaId
    ) {
        TorrentCardActionHandler.resolveVisualState(
            releaseHash = torrentHash,
            releaseSeeds = torrent.seeds,
            releasePeers = torrent.peers,
            download = download,
            activeBuffer = activeBuffer,
            mediaController = mediaController
        )
    }
    val failureReasons by TorrentDownloadService.failureReasons.collectAsStateWithLifecycle()
    val failureReason = failureReasons[torrentHash.lowercase()]

    val statusSnapshot = remember(
        download,
        activeBuffer,
        failureReason,
        torrentHash,
        visualState.isCurrentPlayerItem,
        visualState.isPlaying,
        isCasting,
        activeRouteName
    ) {
        TorrentCardStatusResolver.resolve(
            download = download,
            activeBuffer = activeBuffer,
            releaseHash = torrentHash,
            isCurrentPlayerItem = visualState.isCurrentPlayerItem,
            isPlaying = visualState.isPlaying,
            isCasting = isCasting,
            activeRouteName = activeRouteName,
            failureReason = failureReason
        )
    }

    val isConstrainedWidth = LocalConfiguration.current.screenWidthDp < 360
    val isExternalMode = torrentHandlingMode == TorrentHandlingMode.EXTERNAL_CLIENT

    LiquidShimmerProgressSurface(
        progress = if (visualState.isDownloaded) 1.0f else visualState.readyProgress,
        isActive = visualState.isActive,
        onClick = null,
        containerColor = containerColor,
        isHighlighted = visualState.isCurrentPlayerItem,
        themeMode = themeMode,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (isConstrainedWidth) 12.dp else 16.dp,
                    vertical = if (isConstrainedWidth) 10.dp else 12.dp
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = torrent.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                CompactTorrentMetaRow(
                    formattedSize = torrent.formattedSize,
                    seeds = visualState.seeds,
                    speedBytes = visualState.downloadSpeedBytes,
                    hasLocalState = visualState.hasLocalState,
                    isCloudDownloaded = isDownloaded && !visualState.hasLocalState
                )
            }

            if (statusSnapshot != null) {
                TorrentStatusRows(status = statusSnapshot, isTv = isTv)
                if (!visualState.isDownloaded) {
                    LinearProgressIndicator(
                        progress = { (statusSnapshot.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = if (isTv) TvMaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary,
                        trackColor = if (isTv) TvMaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }

            TorrentActionButtonsRow(
                isTv = isTv,
                isExternalMode = isExternalMode,
                hasLocalState = visualState.hasLocalState,
                isCurrentPlayerItem = visualState.isCurrentPlayerItem,
                isPlaying = visualState.isPlaying,
                isCasting = isCasting,
                isPlayable = visualState.isReady || visualState.isDownloaded,
                isCompleted = visualState.isDownloaded,
                isDownloading = visualState.isDownloading,
                isPausedOrFailed = visualState.isPausedDownload || visualState.isFailedDownload,
                canDelete = visualState.canDelete || (isDownloaded && (onDeleteClick != null || onLongClick != null)),
                isChecking = visualState.isChecking,
                onPlayClick = onPlayClick ?: onClick,
                onDownloadClick = onDownloadClick ?: onClick,
                onDeleteClick = onDeleteClick ?: onLongClick,
                firstActionFocusRequester = focusRequester,
                focusUpTarget = focusUpTarget
            )
        }
    }
}

/**
 * Unified torrent release card supporting YTS, EZTV, and Torrentio releases.
 * Displays source/codec badges, compatibility warnings, dual Player/Torrent status rows
 * when local state exists, live liquid shimmer buffering, and unified icon-only action buttons.
 */
@Composable
fun TorrentReleaseShimmerCard(
    release: TorrentRelease,
    isDownloaded: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    containerColor: Color? = null,
    focusRequester: FocusRequester? = null,
    focusUpTarget: FocusRequester? = null,
    themeMode: Int? = null,
    download: TorrentDownload? = null,
    mediaController: MediaController? = null,
    activeBuffer: TorrentBufferState? = TorrentDownloadService.activeBufferState.collectAsStateWithLifecycle().value,
    isCasting: Boolean = false,
    activeRouteName: String = "",
    torrentHandlingMode: TorrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
    onPlayClick: (() -> Unit)? = null,
    onDownloadClick: (() -> Unit)? = null,
    onDeleteClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val isTv = remember(context) { context.isTvDevice() }
    val playbackTick = MediaControllerHelper.rememberPlaybackTick(mediaController)
    val torrentHash = release.hash

    val visualState = remember(
        torrentHash,
        release.seeds,
        release.peers,
        download,
        activeBuffer,
        mediaController,
        playbackTick,
        mediaController?.isPlaying,
        mediaController?.playbackState,
        mediaController?.currentMediaItem,
        mediaController?.currentMediaItem?.mediaId
    ) {
        TorrentCardActionHandler.resolveVisualState(
            releaseHash = torrentHash,
            releaseSeeds = release.seeds,
            releasePeers = release.peers,
            download = download,
            activeBuffer = activeBuffer,
            mediaController = mediaController
        )
    }
    val failureReasons by TorrentDownloadService.failureReasons.collectAsStateWithLifecycle()
    val failureReason = failureReasons[torrentHash.lowercase()]

    val statusSnapshot = remember(
        download,
        activeBuffer,
        failureReason,
        torrentHash,
        visualState.isCurrentPlayerItem,
        visualState.isPlaying,
        isCasting,
        activeRouteName
    ) {
        TorrentCardStatusResolver.resolve(
            download = download,
            activeBuffer = activeBuffer,
            releaseHash = torrentHash,
            isCurrentPlayerItem = visualState.isCurrentPlayerItem,
            isPlaying = visualState.isPlaying,
            isCasting = isCasting,
            activeRouteName = activeRouteName,
            failureReason = failureReason
        )
    }

    TorrentReleaseShimmerCardContent(
        release = release,
        isDownloaded = isDownloaded,
        visualState = visualState,
        statusSnapshot = statusSnapshot,
        isTv = isTv,
        isCasting = isCasting,
        isExternalMode = torrentHandlingMode == TorrentHandlingMode.EXTERNAL_CLIENT,
        themeMode = themeMode,
        containerColor = containerColor,
        onPlayClick = onPlayClick ?: onClick,
        onDownloadClick = onDownloadClick ?: onClick,
        onDeleteClick = onDeleteClick ?: onLongClick,
        focusRequester = focusRequester,
        focusUpTarget = focusUpTarget,
        modifier = modifier
    )
}

/**
 * Stateless presentation body for [TorrentReleaseShimmerCard], shared with previews.
 */
@Composable
internal fun TorrentReleaseShimmerCardContent(
    release: TorrentRelease,
    isDownloaded: Boolean,
    visualState: TorrentCardVisualState,
    statusSnapshot: TorrentCardStatusSnapshot?,
    isTv: Boolean,
    isCasting: Boolean,
    isExternalMode: Boolean,
    onPlayClick: (() -> Unit)?,
    onDownloadClick: (() -> Unit)?,
    onDeleteClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    themeMode: Int? = null,
    containerColor: Color? = null,
    focusRequester: FocusRequester? = null,
    focusUpTarget: FocusRequester? = null,
    initialChildFocused: Boolean = false
) {
    val isConstrainedWidth = LocalConfiguration.current.screenWidthDp < 360
    val primaryColor = if (isTv) TvMaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary
    val shimmerProgress = if (visualState.isDownloaded) 1.0f else visualState.readyProgress
    val showCloudDownloadedBadge = isDownloaded && !visualState.hasLocalState

    LiquidShimmerProgressSurfaceImpl(
        progress = shimmerProgress,
        isActive = visualState.isActive,
        onClick = null,
        containerColor = containerColor,
        isHighlighted = visualState.isCurrentPlayerItem,
        themeMode = themeMode,
        isTvOverride = isTv,
        initialChildFocused = initialChildFocused,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (isConstrainedWidth) 12.dp else 16.dp,
                    vertical = if (isConstrainedWidth) 10.dp else 12.dp
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = release.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = release.provider,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .clip(MaterialTheme.shapes.extraSmall)
                            .background(MaterialTheme.colorScheme.tertiaryContainer)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )

                    if (release.resolutionLabel.isNotBlank()) {
                        Text(
                            text = release.resolutionLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(MaterialTheme.colorScheme.secondaryContainer)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }

                    if (!release.videoCodec.isNullOrBlank()) {
                        Text(
                            text = release.videoCodec,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }

                    if (!release.audioCodec.isNullOrBlank()) {
                        Text(
                            text = release.audioCodec,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                when (release.compatibility) {
                    PlaybackCompatibility.AUDIO_REQUIRES_PASSTHROUGH_OR_EXTERNAL -> {
                        Text(
                            text = stringResource(R.string.compatibility_avr_passthrough),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    PlaybackCompatibility.VIDEO_UNSUPPORTED -> {
                        Text(
                            text = stringResource(R.string.compatibility_video_unsupported),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.extraSmall)
                                .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    else -> {}
                }

                CompactTorrentMetaRow(
                    formattedSize = release.formattedSize,
                    seeds = visualState.seeds,
                    speedBytes = visualState.downloadSpeedBytes,
                    hasLocalState = visualState.hasLocalState,
                    isCloudDownloaded = showCloudDownloadedBadge
                )
            }

            if (statusSnapshot != null) {
                TorrentStatusRows(status = statusSnapshot, isTv = isTv)
                if (!visualState.isDownloaded) {
                    LinearProgressIndicator(
                        progress = { (statusSnapshot.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = primaryColor,
                        trackColor = if (isTv) TvMaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }

            TorrentActionButtonsRow(
                isTv = isTv,
                isExternalMode = isExternalMode,
                hasLocalState = visualState.hasLocalState,
                isCurrentPlayerItem = visualState.isCurrentPlayerItem,
                isPlaying = visualState.isPlaying,
                isCasting = isCasting,
                isPlayable = visualState.isReady || visualState.isDownloaded,
                isCompleted = visualState.isDownloaded,
                isDownloading = visualState.isDownloading,
                isPausedOrFailed = visualState.isPausedDownload || visualState.isFailedDownload,
                canDelete = visualState.canDelete,
                isChecking = visualState.isChecking,
                onPlayClick = onPlayClick,
                onDownloadClick = onDownloadClick,
                onDeleteClick = onDeleteClick,
                firstActionFocusRequester = focusRequester,
                focusUpTarget = focusUpTarget
            )
        }
    }
}

/**
 * Next Episode dialog release item with real-time liquid shimmer fill and unified controls.
 */
@Composable
fun NextEpisodeTorrentShimmerCard(
    torrent: EztvTorrent,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    containerColor: Color? = null,
    focusRequester: FocusRequester? = null,
    focusUpTarget: FocusRequester? = null,
    themeMode: Int? = null,
    download: TorrentDownload? = null,
    mediaController: MediaController? = null,
    activeBuffer: TorrentBufferState? = TorrentDownloadService.activeBufferState.collectAsStateWithLifecycle().value,
    isCasting: Boolean = false,
    activeRouteName: String = "",
    torrentHandlingMode: TorrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
    onPlayClick: (() -> Unit)? = null,
    onDownloadClick: (() -> Unit)? = null,
    onDeleteClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val isTv = remember(context) { context.isTvDevice() }
    val playbackTick = MediaControllerHelper.rememberPlaybackTick(mediaController)
    val torrentHash = torrent.downloadInfoHash().orEmpty()

    val visualState = remember(
        torrentHash,
        torrent.seeds,
        torrent.peers,
        download,
        activeBuffer,
        mediaController,
        playbackTick,
        mediaController?.isPlaying,
        mediaController?.playbackState,
        mediaController?.currentMediaItem,
        mediaController?.currentMediaItem?.mediaId
    ) {
        TorrentCardActionHandler.resolveVisualState(
            releaseHash = torrentHash,
            releaseSeeds = torrent.seeds,
            releasePeers = torrent.peers,
            download = download,
            activeBuffer = activeBuffer,
            mediaController = mediaController
        )
    }
    val failureReasons by TorrentDownloadService.failureReasons.collectAsStateWithLifecycle()
    val failureReason = failureReasons[torrentHash.lowercase()]

    val statusSnapshot = remember(
        download,
        activeBuffer,
        failureReason,
        torrentHash,
        visualState.isCurrentPlayerItem,
        visualState.isPlaying,
        isCasting,
        activeRouteName
    ) {
        TorrentCardStatusResolver.resolve(
            download = download,
            activeBuffer = activeBuffer,
            releaseHash = torrentHash,
            isCurrentPlayerItem = visualState.isCurrentPlayerItem,
            isPlaying = visualState.isPlaying,
            isCasting = isCasting,
            activeRouteName = activeRouteName,
            failureReason = failureReason
        )
    }

    val isConstrainedWidth = LocalConfiguration.current.screenWidthDp < 360
    val isExternalMode = torrentHandlingMode == TorrentHandlingMode.EXTERNAL_CLIENT

    LiquidShimmerProgressSurface(
        progress = if (visualState.isDownloaded) 1.0f else visualState.readyProgress,
        isActive = visualState.isActive,
        onClick = null,
        containerColor = containerColor,
        isHighlighted = visualState.isCurrentPlayerItem,
        themeMode = themeMode,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (isConstrainedWidth) 10.dp else 14.dp,
                    vertical = if (isConstrainedWidth) 8.dp else 10.dp
                ),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = torrent.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                CompactTorrentMetaRow(
                    formattedSize = torrent.formattedSize,
                    seeds = visualState.seeds,
                    speedBytes = visualState.downloadSpeedBytes,
                    hasLocalState = visualState.hasLocalState,
                    isCloudDownloaded = false
                )
            }

            if (statusSnapshot != null) {
                TorrentStatusRows(status = statusSnapshot, isTv = isTv)
                if (!visualState.isDownloaded) {
                    LinearProgressIndicator(
                        progress = { (statusSnapshot.progressPercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                        color = if (isTv) TvMaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary,
                        trackColor = if (isTv) TvMaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surfaceVariant
                    )
                }
            }

            TorrentActionButtonsRow(
                isTv = isTv,
                isExternalMode = isExternalMode,
                hasLocalState = visualState.hasLocalState,
                isCurrentPlayerItem = visualState.isCurrentPlayerItem,
                isPlaying = visualState.isPlaying,
                isCasting = isCasting,
                isPlayable = visualState.isReady || visualState.isDownloaded,
                isCompleted = visualState.isDownloaded,
                isDownloading = visualState.isDownloading,
                isPausedOrFailed = visualState.isPausedDownload || visualState.isFailedDownload,
                canDelete = visualState.canDelete,
                isChecking = visualState.isChecking,
                onPlayClick = onPlayClick ?: onClick,
                onDownloadClick = onDownloadClick ?: onClick,
                onDeleteClick = onDeleteClick ?: onLongClick,
                firstActionFocusRequester = focusRequester,
                focusUpTarget = focusUpTarget
            )
        }
    }
}

@Composable
private fun CompactTorrentMetaRow(
    formattedSize: String,
    seeds: Int,
    speedBytes: Long,
    hasLocalState: Boolean,
    isCloudDownloaded: Boolean
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (formattedSize.isNotBlank()) {
            Text(
                text = formattedSize,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false
            )
        }

        if (hasLocalState) {
            if (speedBytes > 0L) {
                Text(
                    text = formatTransferRate(speedBytes),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        } else {
            Text(
                text = stringResource(R.string.torrent_seeds_count, seeds),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false
            )
            if (isCloudDownloaded) {
                Icon(
                    imageVector = Icons.Default.CloudDone,
                    contentDescription = stringResource(R.string.downloaded_desc),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

// --- Previews ---

private val previewRelease = TorrentRelease(
    hash = "abcdef1234567890abcdef1234567890abcdef12",
    title = "Inception.2010.1080p.BluRay.x264.AC3-GROUP",
    qualityGroup = VideoQualityGroup.FHD_1080P,
    resolutionLabel = "1080p",
    videoCodec = "x264",
    audioCodec = "AC3 5.1",
    sizeBytes = 2_350_000_000L,
    formattedSize = "2.2 GB",
    seeds = 42,
    peers = 11,
    provider = "YTS"
)

@Preview(name = "Idle - Light", uiMode = Configuration.UI_MODE_NIGHT_NO, showBackground = true, widthDp = 360)
@Preview(name = "Idle - Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true, widthDp = 360)
@Preview(name = "Idle - Fold 320", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true, widthDp = 320)
@Composable
private fun TorrentReleaseShimmerCardIdlePreview() {
    LaTorrentolaTheme {
        Surface {
            TorrentReleaseShimmerCardContent(
                release = previewRelease,
                isDownloaded = false,
                visualState = TorrentCardVisualState(
                    isActive = false,
                    isPlaying = false,
                    isDownloaded = false,
                    isReady = false,
                    readyProgress = 0f,
                    downloadSpeedBytes = 0L,
                    seeds = 42,
                    peers = 11,
                    action = TorrentCardAction.START_DOWNLOAD,
                    canDelete = false
                ),
                statusSnapshot = null,
                isTv = false,
                isCasting = false,
                isExternalMode = false,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {},
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

@Preview(name = "Downloading Partial - Light", uiMode = Configuration.UI_MODE_NIGHT_NO, showBackground = true, widthDp = 360)
@Preview(name = "Downloading Partial - Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true, widthDp = 360)
@Preview(name = "Downloading Partial - Fold 340", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true, widthDp = 340)
@Composable
private fun TorrentReleaseShimmerCardDownloadingPreview() {
    LaTorrentolaTheme {
        Surface {
            TorrentReleaseShimmerCardContent(
                release = previewRelease,
                isDownloaded = false,
                visualState = TorrentCardVisualState(
                    isActive = true,
                    isPlaying = false,
                    isDownloaded = false,
                    isReady = false,
                    readyProgress = 0.45f,
                    downloadSpeedBytes = 3_400_000L,
                    seeds = 31,
                    peers = 8,
                    action = TorrentCardAction.PAUSE_DOWNLOAD,
                    canDelete = true,
                    hasLocalState = true,
                    effectiveState = TorrentDownloadService.STATE_DOWNLOADING,
                    progressPercent = 45,
                    isDownloading = true
                ),
                statusSnapshot = TorrentCardStatusSnapshot(
                    playerKind = TorrentPlayerStatusKind.WAITING,
                    transferKind = TorrentTransferStatusKind.DOWNLOADING,
                    isCurrentPlayerItem = false,
                    activeRouteName = "",
                    progressPercent = 45,
                    numSeeds = 31,
                    numPeers = 8,
                    downloadSpeedBytes = 3_400_000L
                ),
                isTv = false,
                isCasting = false,
                isExternalMode = false,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {},
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

@Preview(name = "Paused Partial - Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true, widthDp = 360)
@Preview(name = "Failed - Light", uiMode = Configuration.UI_MODE_NIGHT_NO, showBackground = true, widthDp = 360)
@Composable
private fun TorrentReleaseShimmerCardPausedPreview() {
    LaTorrentolaTheme {
        Surface {
            TorrentReleaseShimmerCardContent(
                release = previewRelease,
                isDownloaded = false,
                visualState = TorrentCardVisualState(
                    isActive = false,
                    isPlaying = false,
                    isDownloaded = false,
                    isReady = false,
                    readyProgress = 0.30f,
                    downloadSpeedBytes = 0L,
                    seeds = 12,
                    peers = 3,
                    action = TorrentCardAction.RESUME_DOWNLOAD,
                    canDelete = true,
                    hasLocalState = true,
                    effectiveState = TorrentDownloadService.STATE_PAUSED,
                    progressPercent = 30,
                    isPausedDownload = true
                ),
                statusSnapshot = TorrentCardStatusSnapshot(
                    playerKind = TorrentPlayerStatusKind.IDLE,
                    transferKind = TorrentTransferStatusKind.PAUSED,
                    isCurrentPlayerItem = false,
                    activeRouteName = "",
                    progressPercent = 30,
                    numSeeds = 12,
                    numPeers = 3
                ),
                isTv = false,
                isCasting = false,
                isExternalMode = false,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {},
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

@Preview(name = "Completed Paused Player - Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true, widthDp = 360)
@Preview(name = "Completed Paused Player - Light", uiMode = Configuration.UI_MODE_NIGHT_NO, showBackground = true, widthDp = 360)
@Composable
private fun TorrentReleaseShimmerCardCompletedPausedPreview() {
    LaTorrentolaTheme {
        Surface {
            TorrentReleaseShimmerCardContent(
                release = previewRelease,
                isDownloaded = true,
                visualState = TorrentCardVisualState(
                    isActive = true,
                    isPlaying = false,
                    isDownloaded = true,
                    isReady = true,
                    readyProgress = 1.0f,
                    downloadSpeedBytes = 0L,
                    seeds = 0,
                    peers = 0,
                    action = TorrentCardAction.PLAY_MEDIA,
                    canDelete = true,
                    isCurrentPlayerItem = true,
                    hasLocalState = true,
                    effectiveState = TorrentDownloadService.STATE_COMPLETED,
                    progressPercent = 100
                ),
                statusSnapshot = TorrentCardStatusSnapshot(
                    playerKind = TorrentPlayerStatusKind.PAUSED,
                    transferKind = TorrentTransferStatusKind.COMPLETED,
                    isCurrentPlayerItem = true,
                    activeRouteName = "",
                    progressPercent = 100,
                    numSeeds = 0,
                    numPeers = 0
                ),
                isTv = false,
                isCasting = false,
                isExternalMode = false,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {},
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

@Preview(name = "Playing Casting - Dark", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true, widthDp = 360)
@Composable
private fun TorrentReleaseShimmerCardCastingPreview() {
    LaTorrentolaTheme {
        Surface {
            TorrentReleaseShimmerCardContent(
                release = previewRelease,
                isDownloaded = true,
                visualState = TorrentCardVisualState(
                    isActive = true,
                    isPlaying = true,
                    isDownloaded = true,
                    isReady = true,
                    readyProgress = 1.0f,
                    downloadSpeedBytes = 0L,
                    seeds = 0,
                    peers = 0,
                    action = TorrentCardAction.PAUSE_MEDIA,
                    canDelete = true,
                    isCurrentPlayerItem = true,
                    hasLocalState = true,
                    effectiveState = TorrentDownloadService.STATE_COMPLETED,
                    progressPercent = 100
                ),
                statusSnapshot = TorrentCardStatusSnapshot(
                    playerKind = TorrentPlayerStatusKind.CASTING,
                    transferKind = TorrentTransferStatusKind.COMPLETED,
                    isCurrentPlayerItem = true,
                    activeRouteName = "Living Room TV",
                    progressPercent = 100,
                    numSeeds = 0,
                    numPeers = 0
                ),
                isTv = false,
                isCasting = true,
                isExternalMode = false,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {},
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

@Preview(name = "External Client - Light", uiMode = Configuration.UI_MODE_NIGHT_NO, showBackground = true, widthDp = 360)
@Composable
private fun TorrentReleaseShimmerCardExternalPreview() {
    LaTorrentolaTheme {
        Surface {
            TorrentReleaseShimmerCardContent(
                release = previewRelease,
                isDownloaded = false,
                visualState = TorrentCardVisualState(
                    isActive = false,
                    isPlaying = false,
                    isDownloaded = false,
                    isReady = false,
                    readyProgress = 0f,
                    downloadSpeedBytes = 0L,
                    seeds = 42,
                    peers = 11,
                    action = TorrentCardAction.START_DOWNLOAD,
                    canDelete = false
                ),
                statusSnapshot = null,
                isTv = false,
                isCasting = false,
                isExternalMode = true,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {},
                modifier = Modifier.padding(12.dp)
            )
        }
    }
}

@Preview(name = "TV Completed Paused", device = "id:tv_1080p", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun TorrentReleaseShimmerCardTvPreview() {
    TvLaTorrentolaTheme(themeMode = PreferenceManager.THEME_DARK) {
        TvSurface {
            TorrentReleaseShimmerCardContent(
                release = previewRelease,
                isDownloaded = true,
                visualState = TorrentCardVisualState(
                    isActive = true,
                    isPlaying = false,
                    isDownloaded = true,
                    isReady = true,
                    readyProgress = 1.0f,
                    downloadSpeedBytes = 0L,
                    seeds = 0,
                    peers = 0,
                    action = TorrentCardAction.PLAY_MEDIA,
                    canDelete = true,
                    isCurrentPlayerItem = true,
                    hasLocalState = true,
                    effectiveState = TorrentDownloadService.STATE_COMPLETED,
                    progressPercent = 100
                ),
                statusSnapshot = TorrentCardStatusSnapshot(
                    playerKind = TorrentPlayerStatusKind.PAUSED,
                    transferKind = TorrentTransferStatusKind.COMPLETED,
                    isCurrentPlayerItem = true,
                    activeRouteName = "",
                    progressPercent = 100,
                    numSeeds = 0,
                    numPeers = 0
                ),
                isTv = true,
                isCasting = false,
                isExternalMode = false,
                themeMode = PreferenceManager.THEME_DARK,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {},
                modifier = Modifier.padding(24.dp)
            )
        }
    }
}

@Preview(name = "TV Child Focused - Dark", device = "id:tv_1080p", uiMode = Configuration.UI_MODE_NIGHT_YES, showBackground = true)
@Composable
private fun TorrentReleaseShimmerCardTvFocusedDarkPreview() {
    TvLaTorrentolaTheme(themeMode = PreferenceManager.THEME_DARK) {
        TvSurface {
            TorrentReleaseShimmerCardContent(
                release = previewRelease,
                isDownloaded = false,
                visualState = TorrentCardVisualState(
                    isActive = false,
                    isPlaying = false,
                    isDownloaded = false,
                    isReady = false,
                    readyProgress = 0f,
                    downloadSpeedBytes = 0L,
                    seeds = 42,
                    peers = 11,
                    action = TorrentCardAction.START_DOWNLOAD,
                    canDelete = false
                ),
                statusSnapshot = null,
                isTv = true,
                isCasting = false,
                isExternalMode = false,
                themeMode = PreferenceManager.THEME_DARK,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {},
                initialChildFocused = true,
                modifier = Modifier.padding(24.dp)
            )
        }
    }
}

@Preview(name = "TV Child Focused - Light", device = "id:tv_1080p", uiMode = Configuration.UI_MODE_NIGHT_NO, showBackground = true)
@Composable
private fun TorrentReleaseShimmerCardTvFocusedLightPreview() {
    TvLaTorrentolaTheme(themeMode = PreferenceManager.THEME_LIGHT) {
        TvSurface {
            TorrentReleaseShimmerCardContent(
                release = previewRelease,
                isDownloaded = false,
                visualState = TorrentCardVisualState(
                    isActive = false,
                    isPlaying = false,
                    isDownloaded = false,
                    isReady = false,
                    readyProgress = 0f,
                    downloadSpeedBytes = 0L,
                    seeds = 42,
                    peers = 11,
                    action = TorrentCardAction.START_DOWNLOAD,
                    canDelete = false
                ),
                statusSnapshot = null,
                isTv = true,
                isCasting = false,
                isExternalMode = false,
                themeMode = PreferenceManager.THEME_LIGHT,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {},
                initialChildFocused = true,
                modifier = Modifier.padding(24.dp)
            )
        }
    }
}

