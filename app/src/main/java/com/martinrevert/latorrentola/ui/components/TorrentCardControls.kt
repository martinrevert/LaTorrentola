@file:Suppress("FunctionName")

package com.martinrevert.latorrentola.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FileDownloadOff
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon as TvIcon
import androidx.tv.material3.IconButton as TvIconButton
import androidx.tv.material3.IconButtonDefaults as TvIconButtonDefaults
import androidx.tv.material3.MaterialTheme as TvMaterialTheme
import com.martinrevert.latorrentola.R
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.service.TorrentBufferState
import com.martinrevert.latorrentola.service.TorrentDownloadService
import com.martinrevert.latorrentola.ui.theme.focusHighlight

/** Canonical Player status categories displayed in both release cards and In-App Downloads. */
enum class TorrentPlayerStatusKind {
    CASTING,
    PLAYING_LOCAL,
    PAUSED,
    READY,
    CHECKING,
    WAITING,
    IDLE
}

/** Canonical Torrent transfer status categories displayed in both release cards and In-App Downloads. */
enum class TorrentTransferStatusKind {
    CHECKING,
    PAUSED,
    FAILED,
    COMPLETED,
    STALLED,
    DOWNLOADING
}

/** Immutable snapshot backing the unified dual-row Player + Torrent status readout. */
@Immutable
data class TorrentCardStatusSnapshot(
    val playerKind: TorrentPlayerStatusKind,
    val transferKind: TorrentTransferStatusKind,
    val isCurrentPlayerItem: Boolean,
    val activeRouteName: String,
    val progressPercent: Int,
    val numSeeds: Int,
    val numPeers: Int,
    val downloadSpeedBytes: Long = 0L,
    val errorMessage: String? = null
)

/**
 * Pure Kotlin single source of truth evaluating the dual Player/Torrent status rows
 * shared between `LiquidShimmerProgressCard` and `TorrentDownloadsScreen`.
 */
object TorrentCardStatusResolver {

    /**
     * Resolves a [TorrentCardStatusSnapshot] or returns `null` when the torrent has no
     * local transfer, active buffer, or active player association.
     */
    fun resolve(
        download: TorrentDownload?,
        activeBuffer: TorrentBufferState?,
        releaseHash: String,
        isCurrentPlayerItem: Boolean,
        isPlaying: Boolean,
        isCasting: Boolean,
        activeRouteName: String = "",
        failureReason: String? = null
    ): TorrentCardStatusSnapshot? {
        val isBufferActive = activeBuffer != null &&
            releaseHash.isNotBlank() &&
            activeBuffer.infoHash.equals(releaseHash, ignoreCase = true)

        if (download == null && !isBufferActive && !isCurrentPlayerItem) {
            return null
        }

        val isCheckingBuffer = isBufferActive && activeBuffer.state == TorrentDownloadService.STATE_CHECKING
        val isCheckingPersisted = !isBufferActive && download?.state == TorrentDownloadService.STATE_CHECKING
        val isChecking = isCheckingBuffer || isCheckingPersisted

        val isCompleted = !isChecking && (
            download?.state == TorrentDownloadService.STATE_COMPLETED ||
                (download?.progressPercent ?: 0) >= 100 ||
                (isBufferActive && (activeBuffer.state == TorrentDownloadService.STATE_COMPLETED || activeBuffer.totalProgress >= 1.0f))
            )

        val effectiveState = when {
            isChecking -> TorrentDownloadService.STATE_CHECKING
            isCompleted -> TorrentDownloadService.STATE_COMPLETED
            isBufferActive -> activeBuffer.state
            else -> download?.state
        }

        val bufferPercent = if (isBufferActive) {
            (activeBuffer.totalProgress * 100f).toInt().coerceIn(0, 100)
        } else {
            0
        }
        val persistedPercent = download?.progressPercent?.coerceIn(0, 100) ?: 0
        val progressPercent = when {
            isCompleted -> 100
            isChecking -> if (isBufferActive) bufferPercent else persistedPercent
            else -> maxOf(bufferPercent, persistedPercent)
        }

        val numSeeds = if (isChecking) {
            0
        } else if (isBufferActive && activeBuffer.numSeeds >= 0 &&
            (activeBuffer.numSeeds > 0 || (download?.numSeeds ?: 0) == 0)
        ) {
            activeBuffer.numSeeds
        } else {
            download?.numSeeds ?: 0
        }
        val numPeers = if (isChecking) {
            0
        } else if (isBufferActive && activeBuffer.numPeers >= 0 &&
            (activeBuffer.numPeers > 0 || (download?.numPeers ?: 0) == 0)
        ) {
            activeBuffer.numPeers
        } else {
            download?.numPeers ?: 0
        }
        val speed = if (isBufferActive && !isChecking) activeBuffer.downloadSpeedBytes.coerceAtLeast(0L) else 0L
        val resolvedErrorMessage = if (effectiveState == TorrentDownloadService.STATE_FAILED) {
            failureReason?.takeIf { it.isNotBlank() }
                ?: (if (isBufferActive) activeBuffer.errorMessage?.takeIf { it.isNotBlank() } else null)
        } else {
            null
        }

        val playerKind = when {
            isCurrentPlayerItem && isCasting -> TorrentPlayerStatusKind.CASTING
            isCurrentPlayerItem && isPlaying -> TorrentPlayerStatusKind.PLAYING_LOCAL
            isCurrentPlayerItem && !isPlaying -> TorrentPlayerStatusKind.PAUSED
            isChecking -> TorrentPlayerStatusKind.CHECKING
            effectiveState == TorrentDownloadService.STATE_READY ||
                effectiveState == TorrentDownloadService.STATE_COMPLETED ||
                progressPercent >= 100 -> TorrentPlayerStatusKind.READY
            effectiveState == TorrentDownloadService.STATE_BUFFERING ||
                effectiveState == TorrentDownloadService.STATE_QUEUED ||
                (effectiveState == TorrentDownloadService.STATE_DOWNLOADING && progressPercent < 10) -> TorrentPlayerStatusKind.WAITING
            else -> TorrentPlayerStatusKind.IDLE
        }

        val transferKind = when {
            isChecking -> TorrentTransferStatusKind.CHECKING
            effectiveState == TorrentDownloadService.STATE_PAUSED -> TorrentTransferStatusKind.PAUSED
            effectiveState == TorrentDownloadService.STATE_FAILED -> TorrentTransferStatusKind.FAILED
            effectiveState == TorrentDownloadService.STATE_COMPLETED || progressPercent >= 100 -> TorrentTransferStatusKind.COMPLETED
            (effectiveState == TorrentDownloadService.STATE_DOWNLOADING ||
                effectiveState == TorrentDownloadService.STATE_BUFFERING ||
                effectiveState == TorrentDownloadService.STATE_QUEUED) &&
                numSeeds == 0 && numPeers == 0 -> TorrentTransferStatusKind.STALLED
            effectiveState == TorrentDownloadService.STATE_READY &&
                numSeeds == 0 && numPeers == 0 && speed == 0L -> TorrentTransferStatusKind.STALLED
            else -> TorrentTransferStatusKind.DOWNLOADING
        }

        return TorrentCardStatusSnapshot(
            playerKind = playerKind,
            transferKind = transferKind,
            isCurrentPlayerItem = isCurrentPlayerItem,
            activeRouteName = activeRouteName,
            progressPercent = progressPercent,
            numSeeds = numSeeds,
            numPeers = numPeers,
            downloadSpeedBytes = speed,
            errorMessage = resolvedErrorMessage
        )
    }
}

/**
 * Shared dual-row Player + Torrent status readout rendered identically in
 * `LiquidShimmerProgressCard` and `TorrentDownloadsScreen`.
 */
@Composable
fun TorrentStatusRows(
    status: TorrentCardStatusSnapshot,
    isTv: Boolean,
    modifier: Modifier = Modifier
) {
    val primaryColor = if (isTv) TvMaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primary
    val secondaryColor = if (isTv) TvMaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.secondary
    val tertiaryColor = if (isTv) TvMaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.tertiary
    val errorColor = if (isTv) TvMaterialTheme.colorScheme.error else MaterialTheme.colorScheme.error
    val onSurfaceVariantColor = if (isTv) TvMaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurfaceVariant
    val bodySmallStyle = if (isTv) TvMaterialTheme.typography.bodySmall else MaterialTheme.typography.bodySmall

    val playerIcon: ImageVector
    val playerDetail: String
    val playerColor: Color
    when (status.playerKind) {
        TorrentPlayerStatusKind.CASTING -> {
            playerIcon = Icons.Default.CastConnected
            playerDetail = stringResource(
                R.string.player_status_casting,
                status.activeRouteName.ifBlank { stringResource(R.string.cast_desc) }
            )
            playerColor = primaryColor
        }
        TorrentPlayerStatusKind.PLAYING_LOCAL -> {
            playerIcon = Icons.Default.PlayCircle
            playerDetail = stringResource(R.string.player_status_playing_local)
            playerColor = primaryColor
        }
        TorrentPlayerStatusKind.PAUSED -> {
            playerIcon = Icons.Default.PauseCircle
            playerDetail = stringResource(R.string.player_status_paused)
            playerColor = secondaryColor
        }
        TorrentPlayerStatusKind.READY -> {
            playerIcon = Icons.Default.CheckCircleOutline
            playerDetail = stringResource(R.string.player_status_ready)
            playerColor = tertiaryColor
        }
        TorrentPlayerStatusKind.CHECKING -> {
            playerIcon = Icons.Default.HourglassTop
            playerDetail = stringResource(R.string.player_status_checking)
            playerColor = secondaryColor
        }
        TorrentPlayerStatusKind.WAITING -> {
            playerIcon = Icons.Default.HourglassTop
            playerDetail = stringResource(R.string.player_status_waiting)
            playerColor = secondaryColor
        }
        TorrentPlayerStatusKind.IDLE -> {
            playerIcon = Icons.Default.StopCircle
            playerDetail = stringResource(R.string.player_status_idle)
            playerColor = onSurfaceVariantColor
        }
    }

    val torrentIcon: ImageVector
    val torrentDetail: String
    val torrentColor: Color
    when (status.transferKind) {
        TorrentTransferStatusKind.CHECKING -> {
            torrentIcon = Icons.Default.Sync
            torrentDetail = stringResource(
                R.string.torrent_status_checking,
                status.progressPercent
            )
            torrentColor = secondaryColor
        }
        TorrentTransferStatusKind.PAUSED -> {
            torrentIcon = Icons.Default.PauseCircle
            torrentDetail = stringResource(
                R.string.torrent_status_paused,
                status.progressPercent,
                status.numSeeds,
                status.numPeers
            )
            torrentColor = onSurfaceVariantColor
        }
        TorrentTransferStatusKind.FAILED -> {
            torrentIcon = Icons.Default.ErrorOutline
            torrentDetail = if (!status.errorMessage.isNullOrBlank()) {
                stringResource(R.string.torrent_status_failed_with_reason, status.errorMessage)
            } else {
                stringResource(R.string.torrent_status_failed)
            }
            torrentColor = errorColor
        }
        TorrentTransferStatusKind.COMPLETED -> {
            torrentIcon = Icons.Default.TaskAlt
            torrentDetail = stringResource(
                R.string.torrent_status_completed,
                status.numSeeds,
                status.numPeers
            )
            torrentColor = primaryColor
        }
        TorrentTransferStatusKind.STALLED -> {
            torrentIcon = Icons.Default.CloudOff
            torrentDetail = stringResource(R.string.torrent_status_stalled, 0, 0)
            torrentColor = errorColor
        }
        TorrentTransferStatusKind.DOWNLOADING -> {
            torrentIcon = Icons.Default.CloudDownload
            torrentDetail = stringResource(
                R.string.torrent_status_downloading,
                status.progressPercent,
                status.numSeeds,
                status.numPeers
            )
            torrentColor = primaryColor
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (isTv) {
                TvIcon(
                    imageVector = playerIcon,
                    contentDescription = null,
                    tint = playerColor,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                Icon(
                    imageVector = playerIcon,
                    contentDescription = null,
                    tint = playerColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = stringResource(R.string.player_status_label, playerDetail),
                style = bodySmallStyle,
                color = playerColor,
                fontWeight = if (status.isCurrentPlayerItem) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (isTv) {
                TvIcon(
                    imageVector = torrentIcon,
                    contentDescription = null,
                    tint = torrentColor,
                    modifier = Modifier.size(18.dp)
                )
            } else {
                Icon(
                    imageVector = torrentIcon,
                    contentDescription = null,
                    tint = torrentColor,
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = stringResource(R.string.torrent_status_label, torrentDetail),
                style = bodySmallStyle,
                color = torrentColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * Unified icon-only action button bar shared by `LiquidShimmerProgressCard` and
 * `TorrentDownloadsScreen`.
 *
 * Uses distinct icon silhouettes and Material 3 color families for Video Player,
 * Torrent Transfer, and Delete (partial or complete).
 */
@Composable
fun TorrentActionButtonsRow(
    isTv: Boolean,
    isExternalMode: Boolean,
    hasLocalState: Boolean,
    isCurrentPlayerItem: Boolean,
    isPlaying: Boolean,
    isCasting: Boolean,
    isPlayable: Boolean,
    isCompleted: Boolean,
    isDownloading: Boolean,
    isPausedOrFailed: Boolean,
    canDelete: Boolean,
    onPlayClick: (() -> Unit)?,
    onDownloadClick: (() -> Unit)?,
    onDeleteClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    isPlayPending: Boolean = false,
    isDownloadPending: Boolean = false,
    isDeletePending: Boolean = false,
    isChecking: Boolean = false,
    firstActionFocusRequester: FocusRequester? = null,
    focusUpTarget: FocusRequester? = null
) {
    val showPlayButton = onPlayClick != null && !(isExternalMode && !hasLocalState)
    val showDownloadButton = onDownloadClick != null && !isCompleted
    val showDeleteButton = onDeleteClick != null && canDelete

    val playEnabled = !isPlayPending && !isDeletePending && !isChecking
    val downloadEnabled = !isDownloadPending && !isDeletePending && !isChecking
    val deleteEnabled = !isDeletePending

    val firstButtonIsPlay = showPlayButton && playEnabled
    val firstButtonIsDownload = !firstButtonIsPlay && showDownloadButton && downloadEnabled
    val firstButtonIsDelete = !firstButtonIsPlay && !firstButtonIsDownload && showDeleteButton && deleteEnabled

    fun Modifier.applyTvActionFocus(isFirst: Boolean): Modifier {
        if (!isTv) return this
        return this
            .then(if (isFirst && firstActionFocusRequester != null) Modifier.focusRequester(firstActionFocusRequester) else Modifier)
            .then(if (focusUpTarget != null) Modifier.focusProperties { up = focusUpTarget } else Modifier)
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showPlayButton) {
            val isVibrant = (isPlayable || isCurrentPlayerItem) && !isChecking
            val playIcon = when {
                isCurrentPlayerItem && isPlaying -> Icons.Default.PauseCircle
                isCurrentPlayerItem && isCasting -> Icons.Default.CastConnected
                isCasting && isPlayable -> Icons.Default.Tv
                else -> Icons.Default.SmartDisplay
            }
            val playDesc = stringResource(
                when {
                    isCurrentPlayerItem && isPlaying -> R.string.torrent_action_pause_video
                    isCasting && isPlayable -> R.string.torrent_action_cast_video
                    else -> R.string.torrent_action_play_video
                }
            )
            val containerColor = if (isTv) {
                if (isVibrant) TvMaterialTheme.colorScheme.primary else TvMaterialTheme.colorScheme.primaryContainer
            } else {
                if (isVibrant) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer
            }
            val contentColor = if (isTv) {
                if (isVibrant) TvMaterialTheme.colorScheme.onPrimary else TvMaterialTheme.colorScheme.onPrimaryContainer
            } else {
                if (isVibrant) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onPrimaryContainer
            }
            UnifiedTorrentIconButton(
                isTv = isTv,
                icon = playIcon,
                contentDescription = playDesc,
                containerColor = containerColor,
                contentColor = contentColor,
                useFilledStyle = isVibrant,
                enabled = playEnabled,
                isPending = isPlayPending,
                onClick = { if (playEnabled) onPlayClick.invoke() },
                modifier = Modifier.applyTvActionFocus(isFirst = firstButtonIsPlay)
            )
        }

        if (showDownloadButton) {
            val downloadIcon = if (isDownloading) Icons.Default.FileDownloadOff else Icons.Default.CloudDownload
            val downloadDesc = stringResource(
                when {
                    isDownloading -> R.string.torrent_action_pause_download
                    isPausedOrFailed -> R.string.torrent_action_resume_download
                    else -> R.string.torrent_action_download
                }
            )
            val containerColor = if (isTv) {
                if (isDownloading) TvMaterialTheme.colorScheme.secondaryContainer else TvMaterialTheme.colorScheme.tertiaryContainer
            } else {
                if (isDownloading) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.tertiaryContainer
            }
            val contentColor = if (isTv) {
                if (isDownloading) TvMaterialTheme.colorScheme.onSecondaryContainer else TvMaterialTheme.colorScheme.onTertiaryContainer
            } else {
                if (isDownloading) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onTertiaryContainer
            }
            UnifiedTorrentIconButton(
                isTv = isTv,
                icon = downloadIcon,
                contentDescription = downloadDesc,
                containerColor = containerColor,
                contentColor = contentColor,
                useFilledStyle = false,
                enabled = downloadEnabled,
                isPending = isDownloadPending || isChecking,
                onClick = { if (downloadEnabled) onDownloadClick.invoke() },
                modifier = Modifier.applyTvActionFocus(isFirst = firstButtonIsDownload)
            )
        }

        if (showDeleteButton) {
            val deleteDesc = stringResource(R.string.torrent_action_delete)
            val containerColor = if (isTv) {
                TvMaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.errorContainer
            }
            val contentColor = if (isTv) {
                TvMaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onErrorContainer
            }
            UnifiedTorrentIconButton(
                isTv = isTv,
                icon = Icons.Default.Delete,
                contentDescription = deleteDesc,
                containerColor = containerColor,
                contentColor = contentColor,
                useFilledStyle = false,
                enabled = deleteEnabled,
                isPending = isDeletePending,
                onClick = { if (deleteEnabled) onDeleteClick.invoke() },
                modifier = Modifier.applyTvActionFocus(isFirst = firstButtonIsDelete)
            )
        }
    }
}

@Composable
private fun UnifiedTorrentIconButton(
    isTv: Boolean,
    icon: ImageVector,
    contentDescription: String,
    containerColor: Color,
    contentColor: Color,
    useFilledStyle: Boolean,
    enabled: Boolean,
    isPending: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val iconContent: @Composable () -> Unit = {
        AnimatedContent(
            targetState = isPending,
            label = "UnifiedTorrentActionMorph"
        ) { pending ->
            if (pending) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = contentColor
                )
            } else if (isTv) {
                TvIcon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    modifier = Modifier.size(20.dp)
                )
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }

    if (isTv) {
        TvIconButton(
            onClick = onClick,
            enabled = enabled,
            scale = TvIconButtonDefaults.scale(focusedScale = 1.1f),
            colors = TvIconButtonDefaults.colors(
                containerColor = containerColor,
                contentColor = contentColor,
                focusedContainerColor = contentColor,
                focusedContentColor = containerColor,
                pressedContainerColor = contentColor,
                pressedContentColor = containerColor
            ),
            modifier = modifier.focusHighlight(shape = CircleShape)
        ) {
            iconContent()
        }
    } else if (useFilledStyle) {
        FilledIconButton(
            onClick = onClick,
            enabled = enabled,
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = containerColor,
                contentColor = contentColor
            ),
            modifier = modifier.focusHighlight(shape = CircleShape)
        ) {
            iconContent()
        }
    } else {
        FilledTonalIconButton(
            onClick = onClick,
            enabled = enabled,
            shape = CircleShape,
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = containerColor,
                contentColor = contentColor
            ),
            modifier = modifier.focusHighlight(shape = CircleShape)
        ) {
            iconContent()
        }
    }
}

/**
 * Pure visual style values computed for passive child-focus indication on non-clickable TV cards.
 */
@Immutable
data class TvCardChildFocusStyle(
    val scale: Float,
    val zIndex: Float,
    val useFocusedContainer: Boolean,
    val useFocusedBorder: Boolean
)

/**
 * Pure Kotlin resolver for Android TV child-focus styling on non-clickable torrent cards.
 * Keeps handheld cards visually neutral and preserves primary borders on active playback cards.
 */
object TvCardChildFocusResolver {
    const val UNFOCUSED_SCALE: Float = 1.0f
    const val FOCUSED_SCALE: Float = 1.015f
    const val FOCUSED_BORDER_ALPHA: Float = 0.45f
    const val FOCUSED_BORDER_WIDTH_DP: Float = 1.5f
    const val ANIMATION_DURATION_MS: Int = 150

    /**
     * Resolves scale, z-index, container lift, and subtle border visibility for a card container
     * hosting focusable inner action buttons.
     */
    fun resolve(
        isTv: Boolean,
        hasChildFocus: Boolean,
        isActiveHighlighted: Boolean
    ): TvCardChildFocusStyle {
        if (!isTv || !hasChildFocus) {
            return TvCardChildFocusStyle(
                scale = UNFOCUSED_SCALE,
                zIndex = 0f,
                useFocusedContainer = false,
                useFocusedBorder = false
            )
        }
        return TvCardChildFocusStyle(
            scale = FOCUSED_SCALE,
            zIndex = 1f,
            useFocusedContainer = true,
            useFocusedBorder = !isActiveHighlighted
        )
    }
    /**
     * Ignores synthetic `Inactive` attach callbacks while simulating initial focus in previews.
     */
    fun shouldAcceptFocusUpdate(isInPreview: Boolean, initialFocused: Boolean): Boolean =
        !(isInPreview && initialFocused)
}

/**
 * Animated state holder pairing passive child-focus styling with a stabilized focus listener
 * for Android TV D-pad navigation; pair with [bringFullCardIntoViewOnChildRequest].
 */
@Stable
internal class TvCardChildFocusState(
    val style: TvCardChildFocusStyle,
    val scaleState: State<Float>,
    val animatedContainerColor: Color,
    val onFocusStateChanged: (FocusState) -> Unit
)

/** Subtle contrast border distinguishing a D-pad-focused TV card from an active-playback card. */
internal fun tvFocusedContrastBorder(onSurfaceColor: Color): BorderStroke = BorderStroke(
    width = TvCardChildFocusResolver.FOCUSED_BORDER_WIDTH_DP.dp,
    color = onSurfaceColor.copy(alpha = TvCardChildFocusResolver.FOCUSED_BORDER_ALPHA)
)

/**
 * Tracks descendant focus passively on non-clickable Android TV cards, animating a subtle
 * micro-scale and tonal lift with a stabilized focus callback to avoid recomposition invalidations.
 */
@Composable
internal fun rememberTvCardChildFocus(
    isTv: Boolean,
    isActiveHighlighted: Boolean,
    unfocusedContainerColor: Color,
    focusedContainerColor: Color,
    initialFocused: Boolean = false
): TvCardChildFocusState {
    var hasChildFocus by remember(initialFocused) { mutableStateOf(initialFocused) }
    val style = TvCardChildFocusResolver.resolve(
        isTv = isTv,
        hasChildFocus = hasChildFocus,
        isActiveHighlighted = isActiveHighlighted
    )
    val scaleState = animateFloatAsState(
        targetValue = style.scale,
        animationSpec = tween(
            durationMillis = TvCardChildFocusResolver.ANIMATION_DURATION_MS,
            easing = FastOutSlowInEasing
        ),
        label = "tvCardChildFocusScale"
    )
    val animatedContainerColor by animateColorAsState(
        targetValue = if (style.useFocusedContainer) focusedContainerColor else unfocusedContainerColor,
        animationSpec = tween(
            durationMillis = TvCardChildFocusResolver.ANIMATION_DURATION_MS,
            easing = FastOutSlowInEasing
        ),
        label = "tvCardChildFocusContainer"
    )
    val isInPreview = LocalInspectionMode.current
    val onFocusStateChanged: (FocusState) -> Unit = remember(isInPreview, initialFocused) {
        { focusState ->
            if (TvCardChildFocusResolver.shouldAcceptFocusUpdate(isInPreview, initialFocused)) {
                hasChildFocus = focusState.hasFocus
            }
        }
    }

    return TvCardChildFocusState(
        style = style,
        scaleState = scaleState,
        animatedContainerColor = animatedContainerColor,
        onFocusStateChanged = onFocusStateChanged
    )
}

/**
 * Intercepts descendant `bringIntoView` requests (e.g., when horizontal D-pad navigation moves
 * between action buttons at the bottom of a card) and forwards the full card bounds instead so
 * titles, badges, and status rows stay visible on Android TV.
 */
internal fun Modifier.bringFullCardIntoViewOnChildRequest(): Modifier =
    this then FullCardBringIntoViewElement

private object FullCardBringIntoViewElement : ModifierNodeElement<FullCardBringIntoViewNode>() {
    override fun create() = FullCardBringIntoViewNode()
    override fun update(node: FullCardBringIntoViewNode) {}
    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = System.identityHashCode(this)
}

private class FullCardBringIntoViewNode : Modifier.Node(), BringIntoViewModifierNode {
    override suspend fun bringIntoView(
        childCoordinates: LayoutCoordinates,
        boundsProvider: () -> Rect?
    ) {
        bringIntoView(bounds = null)
    }
}

