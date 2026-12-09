package com.martinrevert.latorrentola.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.martinrevert.latorrentola.ui.theme.LaTorrentolaTheme
import com.martinrevert.latorrentola.ui.theme.TvLaTorrentolaTheme

/**
 * Industry-standard streaming red color (#E50914) explicitly mandated in AGENTS.md
 * as a formal exception to theme colors for all watch history progression bars and player scrubbers.
 */
val WatchProgressRed = Color(0xFFE50914)

/**
 * Standard semi-transparent white track background for watch history catalog indicators.
 */
val WatchProgressTrackColor = Color(0x33FFFFFF)

/**
 * High-contrast player cache buffer indicator color on dark/video surfaces (crisp luminous white).
 */
val WatchProgressPlayerBufferDark = Color(0xF2FFFFFF)

/**
 * High-contrast contiguous torrent-downloaded indicator color on dark/video surfaces (vibrant cyan-teal).
 * Chosen for strong hue + luminance separation from streaming red, luminous white player buffer,
 * and muted dark remaining track, while remaining clearly distinguishable for red-green color vision.
 */
val WatchProgressTorrentDownloadedDark = Color(0xFF26C6DA)

/**
 * High-contrast contiguous torrent-downloaded indicator color on light Cast surfaces (deep cyan-teal).
 */
val WatchProgressTorrentDownloadedLight = Color(0xFF00838F)

/**
 * Translucent remaining/undownloaded track background for dark video overlays.
 */
val WatchProgressRemainingDark = Color(0x47FFFFFF)

private val SliderTrackHeight = 8.dp
private val SliderThumbWidthResting = 4.dp
private val SliderThumbWidthActive = 6.dp
private val SliderThumbHeightResting = 24.dp
private val SliderThumbHeightActive = 28.dp

/**
 * Standalone, reactive Compose component that renders a movie/episode watch progression bar.
 *
 * @param progressPercent Progress from 0 to 100. If null or <= 0, the bar is not rendered.
 * @param modifier Custom layout modifier (e.g. alignment inside a Box).
 * @param height Thickness of the progress indicator line, defaults to 4.dp.
 */
@Composable
fun WatchProgressBar(
    progressPercent: Int?,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
) {
    if ((progressPercent != null) && (progressPercent > 0)) {
        val fraction = (progressPercent / 100f).coerceIn(0f, 1f)
        LinearProgressIndicator(
            progress = { fraction },
            modifier = modifier
                .fillMaxWidth()
                .height(height),
            color = WatchProgressRed,
            trackColor = WatchProgressTrackColor,
            strokeCap = StrokeCap.Butt
        )
    }
}

/**
 * Standalone, reactive player timeline scrubber/slider enforcing the streaming red accent for
 * played progress & thumb across all local (ExoPlayer) and remote (Google Cast) player surfaces,
 * while rendering proportional indicators for:
 * 1. **Played progress** (`0f..value`): [WatchProgressRed]
 * 2. **Player RAM/cache buffer** (`value..playerBufferFraction`): Crisp luminous white (dark/video)
 *    or deep charcoal (light Cast surface)
 * 3. **Contiguous torrent downloaded ahead** (`playerBufferFraction..torrentDownloadedFraction`):
 *    Vibrant cyan-teal (dark/video) or deep cyan-teal (light Cast surface)
 * 4. **Remaining / undownloaded** (`..1f`): Muted remaining track
 *
 * @param value Current playback fraction from 0f to 1f.
 * @param onValueChange Callback invoked as the user scrubs.
 * @param modifier Custom layout modifier.
 * @param onValueChangeFinished Callback invoked when user releases the scrub thumb.
 * @param enabled Whether scrubbing is currently interactive.
 * @param playerBufferFraction Proportional player cache frontier in `[0f..1f]`.
 * @param torrentDownloadedFraction Proportional contiguous torrent downloaded frontier in `[0f..1f]`,
 *   or `null` for non-torrent media (SMB/NFS/direct files).
 * @param onDarkOverlay `true` when rendered over live video with a dark scrim (ExoPlayer on mobile & TV);
 *   `false` when rendered over a themed surface such as Cast canvas (adapts automatically to Light/Dark theme).
 */
@Composable
fun WatchProgressSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
    playerBufferFraction: Float = 0f,
    torrentDownloadedFraction: Float? = null,
    onDarkOverlay: Boolean = false,
) {
    val clampedValue = value.coerceIn(0f, 1f)
    val sliderState = remember { SliderState(value = clampedValue) }
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val isDragged by interactionSource.collectIsDraggedAsState()
    val isActive = isPressed || isDragged

    SideEffect {
        if (sliderState.value != clampedValue) {
            sliderState.value = clampedValue
        }
    }

    val isDarkSurface = onDarkOverlay || MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val remainingTrackColor = when {
        onDarkOverlay -> WatchProgressRemainingDark
        else -> MaterialTheme.colorScheme.surfaceVariant
    }
    val playerBufferColor = if (isDarkSurface) {
        WatchProgressPlayerBufferDark
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
    }
    val torrentDownloadedColor = if (isDarkSurface) {
        WatchProgressTorrentDownloadedDark
    } else {
        WatchProgressTorrentDownloadedLight
    }
    val thumbBorderColor = if (isDarkSurface) {
        MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.surface
    }

    val clampedPlayerBuffer = playerBufferFraction.coerceIn(0f, 1f)
    val clampedTorrentDownloaded = torrentDownloadedFraction?.coerceIn(0f, 1f)

    Slider(
        state = sliderState,
        onValueChange = onValueChange,
        onValueChangeFinished = onValueChangeFinished,
        enabled = enabled,
        interactionSource = interactionSource,
        thumb = {
            val thumbWidth = if (isActive) SliderThumbWidthActive else SliderThumbWidthResting
            val thumbHeight = if (isActive) SliderThumbHeightActive else SliderThumbHeightResting
            val thumbShape = RoundedCornerShape(percent = 50)
            Box(
                modifier = Modifier
                    .size(width = thumbWidth, height = thumbHeight)
                    .background(color = WatchProgressRed, shape = thumbShape)
                    .border(width = 0.75.dp, color = thumbBorderColor, shape = thumbShape)
            )
        },
        track = { state ->
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(SliderTrackHeight)
            ) {
                val isRtl = layoutDirection == LayoutDirection.Rtl
                val trackHeightPx = size.height
                val trackStartX = (SliderThumbWidthResting / 2f).toPx()
                val trackEndX = (size.width - trackStartX).coerceAtLeast(trackStartX)
                val trackSpan = (trackEndX - trackStartX).coerceAtLeast(0f)
                val cornerRadius = CornerRadius(trackHeightPx / 2f, trackHeightPx / 2f)

                val played = state.value.coerceIn(0f, 1f)
                val playerBuf = clampedPlayerBuffer.coerceIn(played, 1f)
                val torrentBuf = clampedTorrentDownloaded?.coerceIn(playerBuf, 1f)

                fun drawTrackSegment(endFraction: Float, color: Color) {
                    val f = endFraction.coerceIn(0f, 1f)
                    if (f <= 0f || trackSpan <= 0f) return
                    val segWidth = trackSpan * f
                    val leftX = if (isRtl) trackEndX - segWidth else trackStartX
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(leftX, 0f),
                        size = Size(segWidth, trackHeightPx),
                        cornerRadius = cornerRadius
                    )
                }

                // 1. Base remaining / undownloaded track (0f..1f)
                drawRoundRect(
                    color = remainingTrackColor,
                    topLeft = Offset(trackStartX, 0f),
                    size = Size(trackSpan, trackHeightPx),
                    cornerRadius = cornerRadius
                )

                // 2. Contiguous torrent downloaded ahead on disk (0f..torrentBuf)
                if (torrentBuf != null && torrentBuf > played) {
                    drawTrackSegment(torrentBuf, torrentDownloadedColor)
                }

                // 3. Player RAM/cache buffer (0f..playerBuf)
                if (playerBuf > played) {
                    drawTrackSegment(playerBuf, playerBufferColor)
                }

                // 4. Played / active track (0f..played)
                if (played > 0f) {
                    drawTrackSegment(played, WatchProgressRed)
                }
            }
        },
        modifier = modifier
    )
}

@Preview(name = "Mobile Light - WatchProgressBar")
@Composable
private fun WatchProgressBarPreviewLight() {
    LaTorrentolaTheme(themeMode = 1) {
        Box(modifier = Modifier.padding(16.dp).background(Color.Black)) {
            WatchProgressBar(progressPercent = 65)
        }
    }
}

@Preview(name = "Mobile Dark - WatchProgressBar")
@Composable
private fun WatchProgressBarPreviewDark() {
    LaTorrentolaTheme(themeMode = 2) {
        Box(modifier = Modifier.padding(16.dp).background(Color.Black)) {
            WatchProgressBar(progressPercent = 40)
        }
    }
}

@Preview(name = "TV Form Factor - WatchProgressBar")
@Composable
private fun WatchProgressBarPreviewTv() {
    TvLaTorrentolaTheme(themeMode = 2) {
        Box(modifier = Modifier.padding(16.dp).background(Color.Black)) {
            WatchProgressBar(progressPercent = 80)
        }
    }
}

@Preview(name = "ExoPlayer Video Overlay - Buffer & Torrent")
@Composable
private fun WatchProgressSliderPreview() {
    LaTorrentolaTheme(themeMode = 2) {
        Column(
            modifier = Modifier
                .background(Color(0xFF101010))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Normal streaming: 28% played, 34% player buffer, 62% torrent downloaded
            WatchProgressSlider(
                value = 0.28f,
                playerBufferFraction = 0.34f,
                torrentDownloadedFraction = 0.62f,
                onDarkOverlay = true,
                onValueChange = {}
            )
            // Torrent stalled (buffer & torrent exhausted right at playhead)
            WatchProgressSlider(
                value = 0.45f,
                playerBufferFraction = 0.45f,
                torrentDownloadedFraction = 0.45f,
                onDarkOverlay = true,
                onValueChange = {}
            )
            // Completed torrent (100% downloaded, player buffer ahead of playhead)
            WatchProgressSlider(
                value = 0.20f,
                playerBufferFraction = 0.28f,
                torrentDownloadedFraction = 1.0f,
                onDarkOverlay = true,
                onValueChange = {}
            )
        }
    }
}

@Preview(name = "Cast Light Theme - Buffer & Torrent")
@Composable
private fun WatchProgressSliderCastLightPreview() {
    LaTorrentolaTheme(themeMode = 1) {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            WatchProgressSlider(
                value = 0.28f,
                playerBufferFraction = 0.36f,
                torrentDownloadedFraction = 0.68f,
                onDarkOverlay = false,
                onValueChange = {}
            )
            WatchProgressSlider(
                value = 0.40f,
                playerBufferFraction = 0.50f,
                torrentDownloadedFraction = null,
                onDarkOverlay = false,
                onValueChange = {}
            )
        }
    }
}

@Preview(name = "TV Form Factor - WatchProgressSlider")
@Composable
private fun WatchProgressSliderTvPreview() {
    TvLaTorrentolaTheme(themeMode = 2) {
        Column(
            modifier = Modifier
                .background(Color(0xFF0D160A))
                .padding(16.dp)
        ) {
            WatchProgressSlider(
                value = 0.35f,
                playerBufferFraction = 0.43f,
                torrentDownloadedFraction = 0.75f,
                onDarkOverlay = true,
                onValueChange = {}
            )
        }
    }
}
