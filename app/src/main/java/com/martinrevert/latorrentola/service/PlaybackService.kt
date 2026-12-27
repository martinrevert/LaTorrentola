package com.martinrevert.latorrentola.service

import android.content.Intent
import android.util.Log
import com.martinrevert.latorrentola.utils.AppLogger
import androidx.annotation.OptIn
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.cast.SessionAvailabilityListener
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.framework.CastContext
import com.martinrevert.latorrentola.model.user.PlaybackProgress
import com.martinrevert.latorrentola.network.UserLibraryRepository
import com.martinrevert.latorrentola.service.streaming.PlayerStreamingConfig
import com.martinrevert.latorrentola.ui.player.LocalPlayerActivity
import com.martinrevert.latorrentola.utils.MediaIdHelper
import com.martinrevert.latorrentola.utils.PreferenceManager
import com.martinrevert.latorrentola.utils.isTvDevice
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

import java.io.File

/**
 * Manages background media playback and Cast session transfers.
 * Holds the ExoPlayer, RemoteCastPlayer, and acts as the proxy via CastPlayer.
 */
@AndroidEntryPoint
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var localPlayer: ExoPlayer? = null
    private var remotePlayer: CastPlayer? = null
    private var lastCastPositionMs: Long = 0L

    private val completedMediaIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private val serviceScope = CoroutineScope(Dispatchers.Main + Job())
    private var progressReportingJob: Job? = null

    @Inject
    lateinit var userLibraryRepository: UserLibraryRepository

    @Inject
    lateinit var preferenceManager: PreferenceManager

    @Inject
    lateinit var remoteStorageManager: com.martinrevert.latorrentola.service.storage.remote.RemoteStorageManager

    private var lastAppliedStyleContentId: String? = null
    private var lastActivatedTrackContentId: String? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()

        try {
            val isTv = isTvDevice()
            val loadControl = PlayerStreamingConfig.buildLoadControl(
                isTv = isTv,
                is64Bit = android.os.Process.is64Bit()
            )
            val loadErrorHandlingPolicy = PlayerStreamingConfig.buildLoadErrorHandlingPolicy()
            val dataSourceFactory = PlayerStreamingConfig.buildDataSourceFactory(this, remoteStorageManager)
            val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)

            val renderersFactory = PlayerStreamingConfig.buildRenderersFactory(this)

            // Configure theatrical movie audio attributes per official Dolby developer guidelines:
            // USAGE_MEDIA + CONTENT_TYPE_MOVIE activates the Dolby Atmos Movie profile and binaural
            // spatializer on mobile (Samsung, Xiaomi, etc.) and signals proper home theater routing on Android TV.
            val movieAudioAttributes = androidx.media3.common.AudioAttributes.Builder()
                .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                .build()

            // Build the local player with bounded stuck buffering detection (2 minutes instead of 10-minute 600,000ms trap)
            val exoPlayer = ExoPlayer.Builder(this, renderersFactory)
                .setLoadControl(loadControl)
                .setMediaSourceFactory(mediaSourceFactory)
                .setAudioAttributes(movieAudioAttributes, true)
                .setStuckBufferingDetectionTimeoutMs(120_000)
                .build()

            // Diagnostics listener for audio decoder and AudioTrack hardware output routing
            exoPlayer.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onAudioDecoderInitialized(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long
                ) {
                    AppLogger.i(TAG, "Audio decoder initialized: $decoderName (${initializationDurationMs}ms)")
                }

                override fun onAudioTrackInitialized(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    audioTrackConfig: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig
                ) {
                    val encodingLabel = when (audioTrackConfig.encoding) {
                        android.media.AudioFormat.ENCODING_AC3 -> "AC3 / Dolby Digital (5)"
                        android.media.AudioFormat.ENCODING_E_AC3 -> "E-AC3 / Dolby Digital Plus (6)"
                        android.media.AudioFormat.ENCODING_E_AC3_JOC -> "E-AC3 JOC / Atmos (18)"
                        android.media.AudioFormat.ENCODING_AC4 -> "Dolby AC-4 (17)"
                        android.media.AudioFormat.ENCODING_DTS -> "DTS (7)"
                        android.media.AudioFormat.ENCODING_DTS_HD -> "DTS-HD (8)"
                        android.media.AudioFormat.ENCODING_DOLBY_TRUEHD -> "Dolby TrueHD (14)"
                        android.media.AudioFormat.ENCODING_PCM_16BIT -> "PCM 16-bit (2)"
                        android.media.AudioFormat.ENCODING_PCM_FLOAT -> "PCM Float (4)"
                        else -> "Encoding ${audioTrackConfig.encoding}"
                    }
                    val offloadMode = if (audioTrackConfig.offload) "OFFLOAD/PASSTHROUGH" else "NORMAL"
                    AppLogger.i(
                        TAG,
                        "AudioTrack initialized: output=$encodingLabel, rate=${audioTrackConfig.sampleRate}Hz, " +
                            "chMask=${audioTrackConfig.channelConfig}, mode=$offloadMode, bufSize=${audioTrackConfig.bufferSize}"
                    )
                }
            })

            // Configure track selector parameters:
            // Explicitly disable video tunneling and audio offload for video streaming playback.
            // Tunneled playback (FLAG_HW_AV_SYNC) with bitstream passthrough (especially high-bitrate DTS-HD)
            // causes hardware AV sync stalls where the audio HAL never emits clock ticks, freezing video rendering.
            // Audio offload is designed for battery saving on screen-off music playback; in multichannel video playback,
            // it forces large buffer allocations, creating severe startup delays on Dolby Atmos (E-AC3 JOC).
            val currentParams = exoPlayer.trackSelectionParameters
            val trackParamsBuilder = (currentParams as? DefaultTrackSelector.Parameters)?.buildUpon()
                ?: @Suppress("DEPRECATION") DefaultTrackSelector.Parameters.Builder(this)
            trackParamsBuilder
                .setAudioOffloadPreferences(
                    AudioOffloadPreferences.Builder()
                        .setAudioOffloadMode(AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED)
                        .setIsGaplessSupportRequired(false)
                        .setIsSpeedChangeSupportRequired(false)
                        .build()
                )
                .setTunnelingEnabled(false)
            exoPlayer.trackSelectionParameters = trackParamsBuilder.build()

            localPlayer = exoPlayer

            val proxyPlayer: Player = if (isTv) {
                remotePlayer = null
                exoPlayer
            } else {
                val trackSelector = AppCastTrackSelector()
                try {
                val remotePlayerInstance = RemoteCastPlayer.Builder(this)
                    .setTrackSelector(trackSelector)
                    .setMediaItemConverter(object : MediaItemConverter {
                        val defaultConverter = DefaultMediaItemConverter()
                    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem {
                        return defaultConverter.toMediaItem(mediaQueueItem)
                    }
                    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
                        val castUrl = mediaItem.mediaMetadata.extras?.getString(EXTRA_CAST_URL).orEmpty()
                        val uriStr = mediaItem.localConfiguration?.uri?.toString().orEmpty()
                        val lanIp = VerifiedTorrentHttpServer.getLanIpAddress().orEmpty()

                        val candidateUrl = castUrl.ifBlank { uriStr }
                        var targetUrl = if (lanIp.isNotBlank() && (candidateUrl.contains("127.0.0.1") || candidateUrl.contains("localhost"))) {
                            candidateUrl.replace("127.0.0.1", lanIp).replace("localhost", lanIp)
                        } else {
                            candidateUrl
                        }

                        if (targetUrl.startsWith("remote://")) {
                            try {
                                val parsedUri = android.net.Uri.parse(targetUrl)
                                val serverId = parsedUri.host.orEmpty()
                                val remotePath = parsedUri.getQueryParameter(com.martinrevert.latorrentola.service.storage.remote.RemoteMediaDataSource.PARAM_PATH).orEmpty()
                                val serverConfig = remoteStorageManager.getServer(serverId)
                                if (serverConfig != null && remotePath.isNotBlank()) {
                                    val fileItem = com.martinrevert.latorrentola.service.storage.remote.RemoteFileItem(
                                        path = remotePath,
                                        name = remotePath.substringAfterLast('/'),
                                        isDirectory = false,
                                        sizeBytes = 0L,
                                        serverConfigId = serverId
                                    )
                                    val proxy = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
                                        remoteStorageManager.startRemoteStreamServer(serverConfig, fileItem)
                                    }
                                    targetUrl = proxy.lanUrl()
                                    Log.i(TAG, "Converted remote URI to HTTP LAN URL for Cast: $targetUrl")
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Failed to resolve HTTP proxy for remote Cast: ${e.message}")
                            }
                        }

                        Log.d(TAG, "Converting MediaItem for Cast: targetUrl=$targetUrl")

                        val defaultQueueItem = defaultConverter.toMediaQueueItem(mediaItem)
                        val defaultMediaInfo = defaultQueueItem.media ?: return defaultQueueItem

                        val serverBaseUrl = if (targetUrl.contains('/')) targetUrl.substringBeforeLast('/') else ""

                        val castMediaTracks = mediaItem.localConfiguration?.subtitleConfigurations.orEmpty().mapIndexedNotNull { index, subConfig ->
                            val subUri = subConfig.uri
                            val subUriStr = subUri.toString()

                            val subFile = try {
                                if (subUri.scheme == "file" || (subUri.scheme == null && subUri.path?.startsWith("/") == true)) {
                                    File(subUri.path.orEmpty())
                                } else null
                            } catch (_: Exception) { null }

                            val lanSubUrl = when {
                                subFile != null && subFile.exists() && subFile.isFile && serverBaseUrl.isNotBlank() -> {
                                    val base64Path = android.util.Base64.encodeToString(
                                        subFile.absolutePath.toByteArray(Charsets.UTF_8),
                                        android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
                                    )
                                    val encodedSubName = java.net.URLEncoder.encode(subFile.name, "UTF-8").replace("+", "%20")
                                    "$serverBaseUrl/subtitles/$base64Path/$encodedSubName"
                                }
                                lanIp.isNotBlank() && (subUriStr.contains("127.0.0.1") || subUriStr.contains("localhost")) -> {
                                    subUriStr.replace("127.0.0.1", lanIp).replace("localhost", lanIp)
                                }
                                else -> subUriStr
                            }

                            if (lanSubUrl.isNotBlank()) {
                                Log.d(TAG, "Converted subtitle configuration for Cast: lanSubUrl=$lanSubUrl")
                                val safeLanguage = subConfig.language?.takeIf { it != "und" && it.isNotBlank() } ?: "es"
                                val safeLabel = subConfig.label?.takeIf { it.isNotBlank() }
                                    ?: "Subtítulo ${index + 1}"

                                MediaTrack.Builder(index + 1L, MediaTrack.TYPE_TEXT)
                                    .setName(safeLabel)
                                    .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                                    .setContentId(lanSubUrl)
                                    .setContentType("text/vtt")
                                    .setLanguage(safeLanguage)
                                    .build()
                            } else null
                        }

                        val mime = when {
                            uriStr.endsWith(".webm", true) -> "video/webm"
                            uriStr.endsWith(".mkv", true) -> "video/x-matroska"
                            else -> "video/mp4"
                        }

                        // Extract and attach audio tracks for Cast to inherit ExoPlayer track selection
                        val audioMediaTracks = mutableListOf<MediaTrack>()
                        var activeAudioTrackId: Long? = null
                        val preferredAudioLang = localPlayer?.trackSelectionParameters?.preferredAudioLanguages?.firstOrNull() ?: "en"

                        val audioGroups = localPlayer?.currentTracks?.groups?.filter { it.type == C.TRACK_TYPE_AUDIO }.orEmpty()
                        if (audioGroups.isNotEmpty()) {
                            var audioId = 101L
                            for (group in audioGroups) {
                                for (i in 0 until group.length) {
                                    val format = group.getTrackFormat(i)
                                    val lang = format.language?.takeIf { it.isNotBlank() && it != "und" } ?: "en"
                                    val label = format.label?.takeIf { it.isNotBlank() } ?: "Audio ${audioMediaTracks.size + 1} ($lang)"
                                    val trackId = audioId++
                                    audioMediaTracks.add(
                                        MediaTrack.Builder(trackId, MediaTrack.TYPE_AUDIO)
                                            .setName(label)
                                            .setLanguage(lang)
                                            .build()
                                    )
                                    val isSelected = group.isTrackSelected(i) || lang.equals(preferredAudioLang, ignoreCase = true)
                                    if (isSelected && activeAudioTrackId == null) {
                                        activeAudioTrackId = trackId
                                    }
                                }
                            }
                        }

                        if (audioMediaTracks.isEmpty()) {
                            val localFilePath = try {
                                val u = android.net.Uri.parse(uriStr)
                                if (u.scheme == "file") u.path else if (u.scheme == null && uriStr.startsWith("/")) uriStr else null
                            } catch (_: Exception) { null }
                            if (!localFilePath.isNullOrBlank()) {
                                try {
                                    val f = File(localFilePath)
                                    if (f.exists() && f.isFile && f.length() > 0L) {
                                        val extractor = android.media.MediaExtractor()
                                        extractor.setDataSource(f.absolutePath)
                                        var audioId = 101L
                                        for (i in 0 until extractor.trackCount) {
                                            val format = extractor.getTrackFormat(i)
                                            val formatMime = format.getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                                            if (formatMime.startsWith("audio/")) {
                                                val lang = if (format.containsKey(android.media.MediaFormat.KEY_LANGUAGE)) format.getString(android.media.MediaFormat.KEY_LANGUAGE) else "en"
                                                val safeLang = lang?.takeIf { it.isNotBlank() && it != "und" } ?: "en"
                                                val trackId = audioId++
                                                audioMediaTracks.add(
                                                    MediaTrack.Builder(trackId, MediaTrack.TYPE_AUDIO)
                                                        .setName("Audio ${audioMediaTracks.size + 1} ($safeLang)")
                                                        .setLanguage(safeLang)
                                                        .build()
                                                )
                                                if (safeLang.equals(preferredAudioLang, ignoreCase = true) && activeAudioTrackId == null) {
                                                    activeAudioTrackId = trackId
                                                }
                                            }
                                        }
                                        extractor.release()
                                    }
                                } catch (e: Exception) {
                                    Log.w(TAG, "Failed extracting audio tracks from file for Cast: ${e.message}")
                                }
                            }
                        }

                        if (activeAudioTrackId == null && audioMediaTracks.isNotEmpty()) {
                            activeAudioTrackId = audioMediaTracks.firstOrNull { it.language?.startsWith("en", ignoreCase = true) == true }?.id
                                ?: audioMediaTracks.first().id
                        }

                        val allMediaTracks = mutableListOf<MediaTrack>()
                        allMediaTracks.addAll(castMediaTracks)
                        allMediaTracks.addAll(audioMediaTracks)

                        val newMediaInfoBuilder = MediaInfo.Builder(targetUrl)
                            .setContentUrl(targetUrl)
                            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                            .setContentType(mime)
                            .setMetadata(defaultMediaInfo.metadata)
                            .setCustomData(defaultMediaInfo.customData)

                        if (allMediaTracks.isNotEmpty()) {
                            newMediaInfoBuilder.setMediaTracks(allMediaTracks)
                        }

                        val queueItemBuilder = MediaQueueItem.Builder(newMediaInfoBuilder.build())
                            .setAutoplay(true)

                        if (!defaultQueueItem.startTime.isNaN() && defaultQueueItem.startTime > 0.0) {
                            queueItemBuilder.setStartTime(defaultQueueItem.startTime)
                        }
                        if (!defaultQueueItem.preloadTime.isNaN() && defaultQueueItem.preloadTime > 0.0) {
                            queueItemBuilder.setPreloadTime(defaultQueueItem.preloadTime)
                        }
                        defaultQueueItem.customData?.let {
                            queueItemBuilder.setCustomData(it)
                        }
                        val initialActiveTrackIds = mutableListOf<Long>()
                        if (castMediaTracks.isNotEmpty() && preferenceManager.areSubtitlesEnabled()) {
                            initialActiveTrackIds.add(1L)
                        }
                        if (activeAudioTrackId != null) {
                            initialActiveTrackIds.add(activeAudioTrackId)
                        }
                        if (initialActiveTrackIds.isNotEmpty()) {
                            queueItemBuilder.setActiveTrackIds(initialActiveTrackIds.toLongArray())
                            Log.i(TAG, "Cast initial active track IDs set: $initialActiveTrackIds (activeAudioTrackId=$activeAudioTrackId)")
                        }

                        return queueItemBuilder.build()
                    }
                })
                .build()

            remotePlayerInstance.setSessionAvailabilityListener(object : SessionAvailabilityListener {
                override fun onCastSessionAvailable() {
                    Log.i(TAG, "Cast session available - ensuring active playback continues")
                    try {
                        remotePlayer?.let { player ->
                            player.trackSelectionParameters = player.trackSelectionParameters
                                .buildUpon()
                                .clearOverrides()
                                .build()
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed clearing overrides on Cast session available: ${e.message}")
                    }
                    val wasPlaying = localPlayer?.isPlaying == true || localPlayer?.playWhenReady == true
                    if (wasPlaying) {
                        serviceScope.launch {
                            delay(400.milliseconds)
                            remotePlayer?.playWhenReady = true
                            remotePlayer?.play()
                        }
                    }
                }

                override fun onCastSessionUnavailable() {
                    Log.i(TAG, "Cast session unavailable - restoring local playback on ExoPlayer at $lastCastPositionMs ms")
                    serviceScope.launch {
                        delay(200.milliseconds)
                        localPlayer?.let { exo ->
                            try {
                                remotePlayer?.let { remote ->
                                    val remoteAudioLang = remote.trackSelectionParameters.preferredAudioLanguages.firstOrNull()
                                    if (!remoteAudioLang.isNullOrBlank()) {
                                        exo.trackSelectionParameters = exo.trackSelectionParameters
                                            .buildUpon()
                                            .setPreferredAudioLanguage(remoteAudioLang)
                                            .build()
                                        Log.i(TAG, "Synced audio language from Cast back to ExoPlayer: $remoteAudioLang")
                                    }
                                }
                            } catch (e: Exception) {
                                Log.w(TAG, "Failed syncing audio language from Cast to ExoPlayer: ${e.message}")
                            }
                            if (lastCastPositionMs > 0L) {
                                exo.seekTo(lastCastPositionMs)
                            }
                            if (exo.mediaItemCount > 0 && exo.playbackState == Player.STATE_IDLE) {
                                exo.prepare()
                                exo.play()
                                Log.i(TAG, "ExoPlayer prepared and resumed at position ${exo.currentPosition}ms (synced from Cast)")
                            } else if (exo.mediaItemCount > 0) {
                                exo.play()
                                Log.i(TAG, "ExoPlayer resumed at position ${exo.currentPosition}ms (synced from Cast)")
                            }
                        }
                    }
                }
            })

            // Build the CastPlayer to handle local vs remote handoff automatically
            // CastPlayer defaults to checking CastContext implicitly if available
            val castPlayerBuilder = CastPlayer.Builder(this)
                .setLocalPlayer(exoPlayer)
                .setRemotePlayer(remotePlayerInstance)

            val castPlayer = castPlayerBuilder.build()
            remotePlayer = castPlayer
            castPlayer
        } catch (e: Throwable) {
            AppLogger.w(TAG, "CastPlayer build failed (Google Cast framework unavailable on this device), falling back to ExoPlayer: ${e.message}")
            remotePlayer = null
            exoPlayer
                }
            }

            if (!isTv) {
                val mainExecutor = androidx.core.content.ContextCompat.getMainExecutor(this)

                // Note: In Media3 1.11+, RemoteCastPlayer is built implicitly by CastPlayer.Builder
                // if we just build it. However, because of CastContext async loading, we do it safely:
                try {
                    CastContext.getSharedInstance(this, mainExecutor)
                    .addOnSuccessListener { castContext ->
                        Log.d(TAG, "CastContext initialized successfully in PlaybackService")
                        castContext.sessionManager.addSessionManagerListener(
                            object : com.google.android.gms.cast.framework.SessionManagerListener<com.google.android.gms.cast.framework.CastSession> {
                                override fun onSessionStarted(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {
                                    lastAppliedStyleContentId = null
                                    lastActivatedTrackContentId = null
                                    applyCastSubtitleStyle(session)
                                    val client = session.remoteMediaClient
                                    if (client != null) {
                                        val wasPlaying = localPlayer?.isPlaying == true || localPlayer?.playWhenReady == true
                                        if (wasPlaying) {
                                            serviceScope.launch {
                                                delay(600.milliseconds)
                                                if (client.mediaStatus?.playerState == com.google.android.gms.cast.MediaStatus.PLAYER_STATE_PAUSED) {
                                                    client.play()
                                                    Log.i(TAG, "Cast session started in paused state; resumed playing automatically")
                                                }
                                            }
                                        }
                                    }
                                }
                                override fun onSessionResumed(session: com.google.android.gms.cast.framework.CastSession, wasSuspended: Boolean) {
                                    lastAppliedStyleContentId = null
                                    lastActivatedTrackContentId = null
                                    applyCastSubtitleStyle(session)
                                }
                                override fun onSessionStarting(session: com.google.android.gms.cast.framework.CastSession) {}
                                override fun onSessionResuming(session: com.google.android.gms.cast.framework.CastSession, sessionId: String) {}
                                override fun onSessionEnding(session: com.google.android.gms.cast.framework.CastSession) {
                                    val client = session.remoteMediaClient
                                    val castPos = client?.approximateStreamPosition ?: remotePlayer?.currentPosition ?: 0L
                                    val castDur = client?.streamDuration ?: remotePlayer?.duration ?: 0L
                                    if (castPos > 0L) {
                                        lastCastPositionMs = castPos
                                        saveExplicitProgress(castPos, castDur)
                                    }
                                }
                                override fun onSessionEnded(session: com.google.android.gms.cast.framework.CastSession, error: Int) {
                                    val client = session.remoteMediaClient
                                    val castPos = client?.approximateStreamPosition ?: remotePlayer?.currentPosition ?: 0L
                                    val castDur = client?.streamDuration ?: remotePlayer?.duration ?: 0L
                                    if (castPos > 0L) {
                                        lastCastPositionMs = castPos
                                        saveExplicitProgress(castPos, castDur)
                                    }
                                }
                                override fun onSessionStartFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
                                override fun onSessionResumeFailed(session: com.google.android.gms.cast.framework.CastSession, error: Int) {}
                                override fun onSessionSuspended(session: com.google.android.gms.cast.framework.CastSession, reason: Int) {}
                            },
                            com.google.android.gms.cast.framework.CastSession::class.java
                        )
                        applyCastSubtitleStyle(castContext.sessionManager.currentCastSession)
                    }
                    .addOnFailureListener {
                        AppLogger.w(TAG, "CastContext failed to initialize (Google Cast framework unavailable): ${it.message}")
                    }
                } catch (e: Throwable) {
                    AppLogger.w(TAG, "Error initializing CastContext: ${e.message}", e)
                }
            }



            proxyPlayer.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isPlaying) {
                        saveCurrentProgress(proxyPlayer, syncRemote = true)
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) {
                        saveCurrentProgress(proxyPlayer, syncRemote = true)
                    }
                }

                override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                    Log.d(TAG, "Cast tracks changed: ${tracks.groups.size} groups available on receiver")
                }
            })

            // Wrap the CastPlayer (which switches internally) into the MediaSession
            mediaSession = MediaSession.Builder(this, proxyPlayer).build()

            // Setup playback progress reporting
            startProgressReporting(proxyPlayer)

            Log.d(TAG, "PlaybackService created with MediaSession")
        } catch (e: Exception) {
            AppLogger.e(TAG, "Failed to initialize PlaybackService", e)
        }
    }

    private fun applyCastSubtitleStyle(session: com.google.android.gms.cast.framework.CastSession?) {
        val client = session?.remoteMediaClient ?: return

        client.registerCallback(object : com.google.android.gms.cast.framework.media.RemoteMediaClient.Callback() {
            override fun onStatusUpdated() {
                if (client.hasMediaSession()) {
                    autoActivateSubtitlesAndApplyStyle(client)
                }
            }
            override fun onQueueStatusUpdated() {
                if (client.hasMediaSession()) {
                    autoActivateSubtitlesAndApplyStyle(client)
                }
            }
        })

        if (client.hasMediaSession()) {
            autoActivateSubtitlesAndApplyStyle(client)
        }
    }

    private fun autoActivateSubtitlesAndApplyStyle(client: com.google.android.gms.cast.framework.media.RemoteMediaClient) {
        val mediaStatus = client.mediaStatus ?: return
        val currentContentId = mediaStatus.mediaInfo?.contentId ?: return

        if (!preferenceManager.areSubtitlesEnabled()) {
            val textTracks = mediaStatus.mediaInfo?.mediaTracks.orEmpty().filter { it.type == MediaTrack.TYPE_TEXT }.map { it.id }.toSet()
            val currentActive = mediaStatus.activeTrackIds?.toMutableList() ?: mutableListOf()
            if (currentActive.any { textTracks.contains(it) }) {
                currentActive.removeAll(textTracks)
                client.setActiveMediaTracks(currentActive.toLongArray())
                Log.i(TAG, "Subtitles disabled in preferences - cleared Cast active text tracks")
            }
            return
        }

        // Wait until playback actually begins to avoid Invalid Request errors on CAF receivers
        if (mediaStatus.playerState == com.google.android.gms.cast.MediaStatus.PLAYER_STATE_PLAYING) {
            val tracks = mediaStatus.mediaInfo?.mediaTracks.orEmpty()
            val activeTrackIds = mediaStatus.activeTrackIds ?: longArrayOf()
            val textTrack = tracks.firstOrNull { it.type == MediaTrack.TYPE_TEXT }

            if (textTrack != null) {
                val trackKey = "${currentContentId}_track_${textTrack.id}"
                if (!activeTrackIds.contains(textTrack.id) && lastActivatedTrackContentId != trackKey) {
                    lastActivatedTrackContentId = trackKey
                    val textTrackIds = tracks.filter { it.type == MediaTrack.TYPE_TEXT }.map { it.id }.toSet()
                    val updatedTracks = activeTrackIds.filterNot { textTrackIds.contains(it) }.toMutableList()
                    updatedTracks.add(textTrack.id)
                    client.setActiveMediaTracks(updatedTracks.toLongArray())
                        .setResultCallback { result ->
                            if (!result.status.isSuccess) {
                                lastActivatedTrackContentId = null
                            }
                        }
                    Log.i(TAG, "Automatically activated Cast text track ID: ${textTrack.id}")
                }

                val styleKey = "${currentContentId}_style_${textTrack.id}"
                if (lastAppliedStyleContentId != styleKey) {
                    lastAppliedStyleContentId = styleKey
                    sendTextTrackStyle(client)
                }
            }
        }
    }

    private fun sendTextTrackStyle(client: com.google.android.gms.cast.framework.media.RemoteMediaClient) {
        try {
            val fg = preferenceManager.getSubtitleForegroundColor()
            val bg = preferenceManager.getSubtitleBackgroundColor()
            val edge = preferenceManager.getSubtitleEdgeType()
            val size = preferenceManager.getSubtitleSizeFraction()

            val castBgColor = if (bg == android.graphics.Color.TRANSPARENT || android.graphics.Color.alpha(bg) == 0) {
                android.graphics.Color.argb(1, 0, 0, 0) // 0x01000000: Non-zero alpha so Cast SDK doesn't treat it as COLOR_UNSPECIFIED (0)
            } else {
                bg
            }

            val textTrackStyle = com.google.android.gms.cast.TextTrackStyle().apply {
                foregroundColor = fg
                backgroundColor = castBgColor
                windowType = com.google.android.gms.cast.TextTrackStyle.WINDOW_TYPE_NONE
                windowColor = android.graphics.Color.argb(1, 0, 0, 0)
                edgeType = when (edge) {
                    androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE -> com.google.android.gms.cast.TextTrackStyle.EDGE_TYPE_OUTLINE
                    androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW -> com.google.android.gms.cast.TextTrackStyle.EDGE_TYPE_DROP_SHADOW
                    androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_RAISED -> com.google.android.gms.cast.TextTrackStyle.EDGE_TYPE_RAISED
                    androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DEPRESSED -> com.google.android.gms.cast.TextTrackStyle.EDGE_TYPE_DEPRESSED
                    else -> com.google.android.gms.cast.TextTrackStyle.EDGE_TYPE_NONE
                }
                edgeColor = android.graphics.Color.BLACK
                fontScale = (size / 0.0533f).coerceIn(0.5f, 2.5f)
                fontGenericFamily = com.google.android.gms.cast.TextTrackStyle.FONT_FAMILY_SANS_SERIF
            }
            client.setTextTrackStyle(textTrackStyle)
            Log.i(TAG, "Applied custom TextTrackStyle to active Cast session")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to apply Cast subtitle style: ${e.message}")
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.d(TAG, "Task removed. Stopping playback.")
        saveCurrentProgress(mediaSession?.player)
        mediaSession?.player?.pause()
        stopSelf()
    }

    override fun onDestroy() {
        Log.d(TAG, "PlaybackService destroying")
        progressReportingJob?.cancel()
        saveCurrentProgress(mediaSession?.player)
        
        mediaSession?.run {
            player.release()
            release()
            mediaSession = null
        }
        try {
            remoteStorageManager.stopAllStreamServers()
        } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun startProgressReporting(player: Player) {
        progressReportingJob?.cancel()
        progressReportingJob = serviceScope.launch {
            while (true) {
                delay(10.seconds)
                if (player.isPlaying) {
                    saveCurrentProgress(player, syncRemote = false)
                }
            }
        }
    }

    private fun markItemCompletedIfNeeded(mediaId: String, title: String, isEpisode: Boolean, extras: android.os.Bundle?) {
        if (!completedMediaIds.add(mediaId)) return
        val epParsed = MediaIdHelper.parseCanonicalEpisode(mediaId)
        val rawImdb = extras?.getString(LocalPlayerActivity.EXTRA_IMDB_ID)?.takeIf { it.isNotBlank() }
            ?: epParsed?.imdbId
            ?: MediaIdHelper.normalizeImdbId(mediaId)
        val sId = extras?.getInt(LocalPlayerActivity.EXTRA_SERIES_ID, 0)?.takeIf { it > 0 } ?: epParsed?.first ?: 0
        val sNum = extras?.getInt(LocalPlayerActivity.EXTRA_SEASON_NUMBER, 0)?.takeIf { it > 0 } ?: epParsed?.second ?: 0
        val eNum = extras?.getInt(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, 0)?.takeIf { it > 0 } ?: epParsed?.third ?: 0
        val poster = extras?.getString(LocalPlayerActivity.EXTRA_POSTER_URL)
        val nextEpisodeInfo = extras?.getStringArrayList(LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO)
        val seriesName = nextEpisodeInfo?.getOrNull(1)?.takeIf { it.isNotBlank() }
            ?: extras?.getString("extra_series_name").orEmpty()

        serviceScope.launch {
            try {
                if (isEpisode && (sId > 0 || !rawImdb.isNullOrBlank()) && sNum > 0 && eNum > 0) {
                    userLibraryRepository.markEpisodeAsCompleted(
                        seriesId = sId,
                        seasonNumber = sNum,
                        episodeNumber = eNum,
                        episodeTitle = title,
                        seriesName = seriesName,
                        stillPath = poster,
                        imdbId = rawImdb
                    )
                } else if (!isEpisode) {
                    val mId = extras?.getInt(LocalPlayerActivity.EXTRA_MOVIE_ID, 0)?.takeIf { it > 0 } ?: mediaId.toIntOrNull() ?: 0
                    if (mId > 0 || !rawImdb.isNullOrBlank()) {
                        userLibraryRepository.markMovieAsCompleted(
                            movieId = mId,
                            movieTitle = title,
                            posterUrl = poster,
                            imdbId = rawImdb
                        )
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                AppLogger.w(TAG, "Error marking completed in PlaybackService on >95%: ${e.message}")
            }
        }
    }

    private fun saveCurrentProgress(player: Player?, syncRemote: Boolean = true) {
        val p = player ?: return
        val pos = p.currentPosition
        val dur = p.duration
        if (dur <= 0L) return
        if (pos > 0L) {
            lastCastPositionMs = pos
        }

        // We embed our metadata in the MediaItem's MediaMetadata bundle or ID
        val item = p.currentMediaItem ?: return
        val mediaId = item.mediaId
        if (mediaId.isBlank() || mediaId == MediaItem.DEFAULT_MEDIA_ID) return

        val title = item.mediaMetadata.title?.toString() ?: "Media Item"
        val extras = item.mediaMetadata.extras
        val isEpisode = extras?.getBoolean(EXTRA_IS_EPISODE, false) ?: false

        val isNearlyFinished = pos >= (dur * 0.95f).toLong()
        val finalPos = if (isNearlyFinished) dur else pos

        if (isNearlyFinished) {
            markItemCompletedIfNeeded(mediaId, title, isEpisode, extras)
        } else if (pos < (dur * 0.5f)) {
            completedMediaIds.remove(mediaId)
        }

        val progress = PlaybackProgress(
            mediaId = mediaId,
            title = title,
            positionMs = finalPos,
            durationMs = dur,
            timestamp = System.currentTimeMillis(),
            isEpisode = isEpisode
        )

        serviceScope.launch {
            try {
                userLibraryRepository.savePlaybackProgress(progress, syncRemote = syncRemote)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                AppLogger.e(TAG, "Error saving playback progress", e)
            }
        }
    }

    private fun saveExplicitProgress(pos: Long, dur: Long) {
        if (dur <= 0L || pos <= 0L) return
        val item = remotePlayer?.currentMediaItem ?: localPlayer?.currentMediaItem ?: return
        val mediaId = item.mediaId
        if (mediaId.isBlank() || mediaId == MediaItem.DEFAULT_MEDIA_ID) return

        val title = item.mediaMetadata.title?.toString() ?: "Media Item"
        val extras = item.mediaMetadata.extras
        val isEpisode = extras?.getBoolean(EXTRA_IS_EPISODE, false) ?: false

        val isNearlyFinished = pos >= (dur * 0.95f).toLong()
        val finalPos = if (isNearlyFinished) dur else pos

        if (isNearlyFinished) {
            markItemCompletedIfNeeded(mediaId, title, isEpisode, extras)
        } else if (pos < (dur * 0.5f)) {
            completedMediaIds.remove(mediaId)
        }

        val progress = PlaybackProgress(
            mediaId = mediaId,
            title = title,
            positionMs = finalPos,
            durationMs = dur,
            timestamp = System.currentTimeMillis(),
            isEpisode = isEpisode
        )

        serviceScope.launch {
            try {
                userLibraryRepository.savePlaybackProgress(progress, syncRemote = true)
                Log.i(TAG, "Explicitly saved progress: $finalPos / $dur ms for $mediaId")
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                AppLogger.e(TAG, "Error explicitly saving playback progress", e)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_PLAYBACK) {
            val exceptHash = intent.getStringExtra(EXTRA_EXCEPT_INFO_HASH).orEmpty()
            val onlyHash = intent.getStringExtra(EXTRA_ONLY_INFO_HASH).orEmpty()
            val currentItem = mediaSession?.player?.currentMediaItem
            val currentId = currentItem?.mediaId.orEmpty()
            val currentInfoHash = currentItem?.mediaMetadata?.extras?.getString("torrent_info_hash").orEmpty()
            val matchesHash = { hash: String ->
                hash.isNotBlank() && (
                    (currentInfoHash.isNotBlank() && currentInfoHash.equals(hash, ignoreCase = true)) ||
                    currentId.contains(hash, ignoreCase = true)
                )
            }
            val shouldStop = when {
                onlyHash.isNotBlank() -> matchesHash(onlyHash)
                exceptHash.isNotBlank() -> !matchesHash(exceptHash)
                else -> true
            }
            if (shouldStop) {
                Log.i(TAG, "ACTION_STOP_PLAYBACK received: stopping media (currentId=$currentId, exceptHash=$exceptHash, onlyHash=$onlyHash)")
                saveCurrentProgress(mediaSession?.player)
                mediaSession?.player?.stop()
                mediaSession?.player?.clearMediaItems()
                try {
                    remoteStorageManager.stopAllStreamServers()
                } catch (_: Exception) {}
            }
            return START_NOT_STICKY
        }
        return super.onStartCommand(intent, flags, startId)
    }

    companion object {
        private const val TAG = "PlaybackService"
        const val EXTRA_IS_EPISODE = "extra_is_episode"
        const val EXTRA_CAST_URL = "extra_cast_url"
        const val ACTION_STOP_PLAYBACK = "com.martinrevert.latorrentola.action.STOP_PLAYBACK"
        const val EXTRA_EXCEPT_INFO_HASH = "extra_except_info_hash"
        const val EXTRA_ONLY_INFO_HASH = "extra_only_info_hash"

        fun stopPlayback(
            context: android.content.Context,
            exceptInfoHash: String? = null,
            onlyInfoHash: String? = null
        ) {
            val intent = Intent(context, PlaybackService::class.java).apply {
                action = ACTION_STOP_PLAYBACK
                if (!exceptInfoHash.isNullOrBlank()) {
                    putExtra(EXTRA_EXCEPT_INFO_HASH, exceptInfoHash)
                }
                if (!onlyInfoHash.isNullOrBlank()) {
                    putExtra(EXTRA_ONLY_INFO_HASH, onlyInfoHash)
                }
            }
            try {
                context.startService(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to send STOP_PLAYBACK to PlaybackService", e)
            }
        }
    }
}