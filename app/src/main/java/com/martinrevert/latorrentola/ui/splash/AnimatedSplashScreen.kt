package com.martinrevert.latorrentola.ui.splash

import android.net.Uri
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.PlayerSurface
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.media3.ui.compose.modifiers.resizeWithContentScale
import androidx.media3.ui.compose.state.rememberPresentationState
import com.martinrevert.latorrentola.R
import com.martinrevert.latorrentola.model.splash.SplashVideoSource
import com.martinrevert.latorrentola.network.SplashConfigRepository
import com.martinrevert.latorrentola.ui.theme.LaTorrentolaTheme
import com.martinrevert.latorrentola.ui.theme.TvLaTorrentolaTheme
import com.martinrevert.latorrentola.utils.AppLogger
import com.martinrevert.latorrentola.utils.PreferenceManager
import com.martinrevert.latorrentola.utils.isTvDevice
import androidx.tv.material3.MaterialTheme as TvMaterialTheme
import java.io.File
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "AnimatedSplashScreen"
private const val FIRST_FRAME_FADE_MS = 180
private const val EXIT_DISSOLVE_MS = 550
private val SAFETY_TIMEOUT = 12_000.milliseconds
private const val AUDIO_FADEOUT_STEPS = 4
private val AUDIO_FADEOUT_STEP = 50.milliseconds

/**
 * Parses a validated `#RRGGBB` or `#AARRGGBB` hex string into an ARGB integer without depending
 * on Android framework color parsing, returning [fallbackArgb] when null or malformed.
 */
internal fun parseSplashBackgroundColorArgb(hex: String?, fallbackArgb: Int): Int {
    val sanitized = SplashConfigRepository.sanitizeBackgroundColorHex(hex) ?: return fallbackArgb
    val digits = sanitized.substring(1)
    val parsed = digits.toLongOrNull(16) ?: return fallbackArgb
    return if (digits.length == 6) {
        (0xFF000000L or parsed).toInt()
    } else {
        parsed.toInt()
    }
}

/**
 * Full-screen animated MP4 startup splash using an isolated standalone [ExoPlayer] instance.
 *
 * Uses `SURFACE_TYPE_TEXTURE_VIEW` on handheld devices for seamless `NavDisplay` crossfading and
 * `SURFACE_TYPE_SURFACE_VIEW` on Android TV with a Compose color curtain veil so SurfaceView
 * Z-ordering never flashes black. Never touches `PlaybackService` or `MediaController`.
 */
@Composable
fun AnimatedSplashScreen(
    source: SplashVideoSource,
    onSplashStarted: () -> Unit,
    onSplashFinished: () -> Unit,
    onSplashError: (SplashVideoSource) -> Unit = {},
    themeMode: Int? = null
) {
    val context = LocalContext.current
    val effectiveThemeMode = remember(context, themeMode) {
        themeMode ?: PreferenceManager(context).getTheme()
    }
    val isTv = remember(context) { context.isTvDevice() }

    val splashBody: @Composable (Color) -> Unit = { targetLoginBackground ->
        val fallbackColor = colorResource(id = R.color.ic_launcher_background)
        val backgroundColor = remember(source.backgroundColorHex, fallbackColor) {
            Color(parseSplashBackgroundColorArgb(source.backgroundColorHex, fallbackColor.toArgb()))
        }

        val currentOnStarted by rememberUpdatedState(onSplashStarted)
        val currentOnFinished by rememberUpdatedState(onSplashFinished)
        val currentOnError by rememberUpdatedState(onSplashError)
        val lifecycleOwner = LocalLifecycleOwner.current
        val scope = rememberCoroutineScope()

        var isFirstFrameRendered by remember(source) { mutableStateOf(false) }
        var hasCompleted by remember(source) { mutableStateOf(false) }
        val veilAlpha = remember(source) { Animatable(1f) }
        val exitCurtainAlpha = remember(source) { Animatable(0f) }

        val exoPlayer = remember(context) {
            ExoPlayer.Builder(context)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .setUsage(C.USAGE_MEDIA)
                        .build(),
                    true
                )
                .build()
                .apply {
                    repeatMode = Player.REPEAT_MODE_OFF
                }
        }

        fun finishOnce(immediate: Boolean = false) {
            if (hasCompleted) return
            hasCompleted = true
            if (immediate) {
                currentOnFinished()
                return
            }
            scope.launch {
                exitCurtainAlpha.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = EXIT_DISSOLVE_MS, easing = FastOutSlowInEasing)
                )
                currentOnFinished()
            }
        }

        LaunchedEffect(isFirstFrameRendered) {
            if (isFirstFrameRendered && !hasCompleted) {
                veilAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = FIRST_FRAME_FADE_MS, easing = FastOutSlowInEasing)
                )
            }
        }

        DisposableEffect(exoPlayer, source) {
            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (!isFirstFrameRendered) {
                        isFirstFrameRendered = true
                        currentOnStarted()
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        finishOnce()
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    AppLogger.w(TAG, "Splash video playback failed: ${error.errorCodeName}")
                    currentOnError(source)
                    finishOnce(immediate = true)
                }
            }
            exoPlayer.addListener(listener)
            onDispose {
                exoPlayer.removeListener(listener)
            }
        }

        DisposableEffect(lifecycleOwner, exoPlayer) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                        if (!hasCompleted) {
                            exoPlayer.pause()
                        }
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        if (!hasCompleted) {
                            exoPlayer.play()
                        }
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }

        DisposableEffect(exoPlayer) {
            onDispose {
                exoPlayer.release()
            }
        }

        LaunchedEffect(source, exoPlayer) {
            val mediaUri: Uri = when (source) {
                is SplashVideoSource.CachedRemoteFile -> Uri.fromFile(File(source.filePath))
                is SplashVideoSource.BundledRawResource ->
                    "android.resource://${context.packageName}/${source.rawResId}".toUri()
            }
            exoPlayer.volume = 1f
            exoPlayer.setMediaItem(MediaItem.fromUri(mediaUri))
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true

            delay(SAFETY_TIMEOUT)
            if (!hasCompleted) {
                for (step in AUDIO_FADEOUT_STEPS downTo 1) {
                    if (hasCompleted) break
                    exoPlayer.volume = (step - 1).toFloat() / AUDIO_FADEOUT_STEPS.toFloat()
                    delay(AUDIO_FADEOUT_STEP)
                }
                finishOnce()
            }
        }

        val presentationState = rememberPresentationState(exoPlayer)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(backgroundColor),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .resizeWithContentScale(ContentScale.Fit, presentationState.videoSizeDp)
            ) {
                PlayerSurface(
                    player = exoPlayer,
                    surfaceType = if (isTv) SURFACE_TYPE_SURFACE_VIEW else SURFACE_TYPE_TEXTURE_VIEW,
                    modifier = Modifier.fillMaxSize()
                )
                // Softly feather all 4 video edges into backgroundColor to hide YUV/AI color seams
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                0.00f to backgroundColor,
                                0.12f to Color.Transparent,
                                0.88f to Color.Transparent,
                                1.00f to backgroundColor
                            )
                        )
                        .background(
                            Brush.horizontalGradient(
                                0.00f to backgroundColor,
                                0.08f to Color.Transparent,
                                0.92f to Color.Transparent,
                                1.00f to backgroundColor
                            )
                        )
                )
            }
            if (veilAlpha.value > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(backgroundColor.copy(alpha = veilAlpha.value))
                )
            }
            if (exitCurtainAlpha.value > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(targetLoginBackground.copy(alpha = exitCurtainAlpha.value))
                )
            }
        }
    }

    if (isTv) {
        TvLaTorrentolaTheme(themeMode = effectiveThemeMode) {
            splashBody(TvMaterialTheme.colorScheme.background)
        }
    } else {
        LaTorrentolaTheme(themeMode = effectiveThemeMode) {
            splashBody(MaterialTheme.colorScheme.background)
        }
    }
}
