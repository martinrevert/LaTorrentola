package com.martinrevert.latorrentola.utils

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.model.torrent.TorrentHandlingMode
import com.martinrevert.latorrentola.service.TorrentBufferState
import com.martinrevert.latorrentola.service.TorrentDownloadService
import com.martinrevert.latorrentola.service.VerifiedTorrentHttpServer
import com.martinrevert.latorrentola.ui.player.LocalPlayerActivity
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.unmockkConstructor
import io.mockk.unmockkObject
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.Test
import java.io.File

class TorrentCardActionHandlerTest {

    private fun createDownload(
        infoHash: String = "hash123",
        title: String = "Test Torrent",
        state: String = TorrentDownloadService.STATE_DOWNLOADING,
        progressPercent: Int = 0,
        mediaPath: String? = null
    ): TorrentDownload = TorrentDownload(
        infoHash = infoHash,
        magnetUri = "magnet:?xt=urn:btih:$infoHash",
        title = title,
        state = state,
        progressPercent = progressPercent,
        mediaPath = mediaPath,
        castWhenReady = false,
        updatedAtMillis = System.currentTimeMillis()
    )

    @Test
    fun `resolveVisualState returns START_DOWNLOAD when torrent has no download or buffer`() {
        val state = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash123",
            releaseSeeds = 20,
            releasePeers = 10,
            download = null,
            activeBuffer = null,
            mediaController = null
        )

        assertThat(state.action).isEqualTo(TorrentCardAction.START_DOWNLOAD)
        assertThat(state.isActive).isFalse()
        assertThat(state.isReady).isFalse()
        assertThat(state.readyProgress).isEqualTo(0f)
        assertThat(state.seeds).isEqualTo(20)
        assertThat(state.peers).isEqualTo(10)
    }

    @Test
    fun `resolveVisualState returns PAUSE_DOWNLOAD when download is actively downloading`() {
        val download = createDownload(
            state = TorrentDownloadService.STATE_DOWNLOADING,
            progressPercent = 45
        )

        val state = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash123",
            download = download,
            activeBuffer = null,
            mediaController = null
        )

        assertThat(state.action).isEqualTo(TorrentCardAction.PAUSE_DOWNLOAD)
        assertThat(state.isActive).isTrue()
        assertThat(state.readyProgress).isEqualTo(0.45f)
    }

    @Test
    fun `resolveVisualState returns RESUME_DOWNLOAD when download is paused`() {
        val download = createDownload(
            state = TorrentDownloadService.STATE_PAUSED,
            progressPercent = 30
        )

        val state = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash123",
            download = download,
            activeBuffer = null,
            mediaController = null
        )

        assertThat(state.action).isEqualTo(TorrentCardAction.RESUME_DOWNLOAD)
        assertThat(state.isReady).isFalse()
        assertThat(state.readyProgress).isEqualTo(0.30f)
    }

    @Test
    fun `resolveVisualState returns PLAY_MEDIA when torrent is 100 percent ready and not playing`() {
        val download = createDownload(
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100
        )

        val state = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash123",
            download = download,
            activeBuffer = null,
            mediaController = null
        )

        assertThat(state.action).isEqualTo(TorrentCardAction.PLAY_MEDIA)
        assertThat(state.isReady).isTrue()
        assertThat(state.isDownloaded).isTrue()
        assertThat(state.readyProgress).isEqualTo(1.0f)
    }

    @Test
    fun `resolveVisualState returns PAUSE_MEDIA when torrent is currently playing in mediaController`() {
        val download = createDownload(
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100
        )

        val mediaController = mockk<MediaController>()
        val mediaItem = MediaItem.Builder().setMediaId("hash123").build()

        every { mediaController.isPlaying } returns true
        every { mediaController.currentMediaItem } returns mediaItem

        val state = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash123",
            download = download,
            activeBuffer = null,
            mediaController = mediaController
        )

        assertThat(state.action).isEqualTo(TorrentCardAction.PAUSE_MEDIA)
        assertThat(state.isPlaying).isTrue()
        assertThat(state.isReady).isTrue()
    }

    @Test
    fun `resolveVisualState reflects activeBuffer state and progress when matching hash`() {
        val buffer = TorrentBufferState(
            infoHash = "hash123",
            title = "Streaming Movie",
            state = TorrentDownloadService.STATE_BUFFERING,
            readyProgress = 0.85f,
            totalProgress = 0.40f,
            downloadSpeedBytes = 2_500_000L,
            numSeeds = 55,
            numPeers = 30
        )

        val state = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash123",
            download = null,
            activeBuffer = buffer,
            mediaController = null
        )

        assertThat(state.isActive).isTrue()
        assertThat(state.readyProgress).isEqualTo(0.85f)
        assertThat(state.downloadSpeedBytes).isEqualTo(2_500_000L)
        assertThat(state.seeds).isEqualTo(55)
        assertThat(state.peers).isEqualTo(30)
        assertThat(state.action).isEqualTo(TorrentCardAction.PAUSE_DOWNLOAD)
    }

    @Test
    fun `shouldDebounce throttles rapid calls within minimum interval`() {
        TorrentCardActionHandler.resetDebounceForTesting()
        // First call with interval 500ms
        val firstCallDebounced = TorrentCardActionHandler.shouldDebounce(minIntervalMs = 500L)
        // Immediate second call should be debounced
        val secondCallDebounced = TorrentCardActionHandler.shouldDebounce(minIntervalMs = 500L)

        assertThat(firstCallDebounced).isFalse()
        assertThat(secondCallDebounced).isTrue()
    }

    @Test
    fun `performCardClick invokes onDownloadStarted only when TorrentLaunchResult Started is returned`() {
        TorrentCardActionHandler.resetDebounceForTesting()
        val context = mockk<Context>(relaxed = true)
        mockkObject(TorrentLaunchHelper)
        try {
            every { TorrentLaunchHelper.validateLocalStorage(any(), any(), any()) } returns null
            every {
                TorrentLaunchHelper.launch(
                    context = any(),
                    mode = any(),
                    magnetUri = any(),
                    title = any(),
                    nextEpisodeInfo = any(),
                    seriesId = any(),
                    seasonNumber = any(),
                    episodeNumber = any(),
                    movieId = any(),
                    posterUrl = any(),
                    requiredSizeBytes = any(),
                    imdbId = any(),
                    autoOpenPlayer = any(),
                    castWhenReady = any()
                )
            } returns TorrentLaunchResult.Started

            var startedCount = 0
            val started = TorrentCardActionHandler.performCardClick(
                context = context,
                releaseHash = "hash123",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                releaseSizeBytes = 1000L,
                download = null,
                activeBuffer = null,
                mediaController = null,
                isTv = false,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                onDownloadStarted = { startedCount++ }
            )

            assertThat(started).isTrue()
            assertThat(startedCount).isEqualTo(1)
        } finally {
            unmockkObject(TorrentLaunchHelper)
        }
    }

    @Test
    fun `performCardClick does not invoke onDownloadStarted on InsufficientStorage`() {
        TorrentCardActionHandler.resetDebounceForTesting()
        val context = mockk<Context>(relaxed = true)
        mockkObject(TorrentLaunchHelper)
        try {
            every {
                TorrentLaunchHelper.validateLocalStorage(any(), any(), any())
            } returns TorrentLaunchResult.InsufficientStorage(requiredBytes = 2000L, availableBytes = 500L)
            every {
                TorrentLaunchHelper.launch(
                    context = any(),
                    mode = any(),
                    magnetUri = any(),
                    title = any(),
                    nextEpisodeInfo = any(),
                    seriesId = any(),
                    seasonNumber = any(),
                    episodeNumber = any(),
                    movieId = any(),
                    posterUrl = any(),
                    requiredSizeBytes = any(),
                    imdbId = any(),
                    autoOpenPlayer = any(),
                    castWhenReady = any()
                )
            } returns TorrentLaunchResult.InsufficientStorage(requiredBytes = 2000L, availableBytes = 500L)

            var startedCount = 0
            var reportedAvailable = 0L
            var reportedRequired = 0L

            val started = TorrentCardActionHandler.performCardClick(
                context = context,
                releaseHash = "hash123",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                releaseSizeBytes = 2000L,
                download = null,
                activeBuffer = null,
                mediaController = null,
                isTv = false,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                onInsufficientStorage = { avail, req ->
                    reportedAvailable = avail
                    reportedRequired = req
                },
                onDownloadStarted = { startedCount++ }
            )

            assertThat(started).isFalse()
            assertThat(startedCount).isEqualTo(0)
            assertThat(reportedAvailable).isEqualTo(500L)
            assertThat(reportedRequired).isEqualTo(2000L)
        } finally {
            unmockkObject(TorrentLaunchHelper)
        }
    }

    @Test
    fun `performCardClick does not invoke onDownloadStarted on debounced click or pause and resume actions`() {
        TorrentCardActionHandler.resetDebounceForTesting()
        val context = mockk<Context>(relaxed = true)
        mockkObject(TorrentLaunchHelper)
        try {
            every { TorrentLaunchHelper.validateLocalStorage(any(), any(), any()) } returns null
            every {
                TorrentLaunchHelper.launch(
                    context = any(),
                    mode = any(),
                    magnetUri = any(),
                    title = any(),
                    nextEpisodeInfo = any(),
                    seriesId = any(),
                    seasonNumber = any(),
                    episodeNumber = any(),
                    movieId = any(),
                    posterUrl = any(),
                    requiredSizeBytes = any(),
                    imdbId = any(),
                    autoOpenPlayer = any(),
                    castWhenReady = any()
                )
            } returns TorrentLaunchResult.Started

            var startedCount = 0

            // First call succeeds and sets debounce timestamp
            val firstStarted = TorrentCardActionHandler.performCardClick(
                context = context,
                releaseHash = "hash123",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                releaseSizeBytes = 1000L,
                download = null,
                activeBuffer = null,
                mediaController = null,
                isTv = false,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                onDownloadStarted = { startedCount++ }
            )
            assertThat(firstStarted).isTrue()
            assertThat(startedCount).isEqualTo(1)

            // Immediate second click is debounced
            val debouncedStarted = TorrentCardActionHandler.performCardClick(
                context = context,
                releaseHash = "hash123",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                releaseSizeBytes = 1000L,
                download = null,
                activeBuffer = null,
                mediaController = null,
                isTv = false,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                onDownloadStarted = { startedCount++ }
            )
            assertThat(debouncedStarted).isFalse()
            assertThat(startedCount).isEqualTo(1)

            // Reset debounce and test PAUSE_DOWNLOAD and RESUME_DOWNLOAD
            TorrentCardActionHandler.resetDebounceForTesting()
            val pauseStarted = TorrentCardActionHandler.performCardClick(
                context = context,
                releaseHash = "hash123",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                releaseSizeBytes = 1000L,
                download = createDownload(state = TorrentDownloadService.STATE_DOWNLOADING, progressPercent = 50),
                activeBuffer = null,
                mediaController = null,
                isTv = false,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                onDownloadStarted = { startedCount++ }
            )
            assertThat(pauseStarted).isFalse()
            assertThat(startedCount).isEqualTo(1)

            TorrentCardActionHandler.resetDebounceForTesting()
            val resumeStarted = TorrentCardActionHandler.performCardClick(
                context = context,
                releaseHash = "hash123",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                releaseSizeBytes = 1000L,
                download = createDownload(state = TorrentDownloadService.STATE_PAUSED, progressPercent = 50),
                activeBuffer = null,
                mediaController = null,
                isTv = false,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                onDownloadStarted = { startedCount++ }
            )
            assertThat(resumeStarted).isFalse()
            assertThat(startedCount).isEqualTo(1)
            verify(exactly = 2) { context.startService(any()) }
        } finally {
            unmockkObject(TorrentLaunchHelper)
        }
    }

    @Test
    fun `performCardClick in PLAY_MEDIA launches LocalPlayerActivity with extras on both handheld and TV`() {
        val tempFile = File.createTempFile("torrent_test_", ".mp4").apply {
            writeBytes(byteArrayOf(1, 2, 3, 4))
            deleteOnExit()
        }
        mockkConstructor(Intent::class)
        try {
            val nextEpisodeInfo = arrayListOf("1399", "Game of Thrones", "1", "3")
            every {
                anyConstructed<Intent>().putStringArrayListExtra(
                    LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO,
                    nextEpisodeInfo
                )
            } returns mockk(relaxed = true)
            every {
                anyConstructed<Intent>().putExtra(
                    LocalPlayerActivity.EXTRA_IMDB_ID,
                    "tt0944947"
                )
            } returns mockk(relaxed = true)

            val completedDownload = createDownload(
                infoHash = "hash123",
                title = "Episode Release",
                state = TorrentDownloadService.STATE_COMPLETED,
                progressPercent = 100,
                mediaPath = tempFile.absolutePath
            )

            for (isTvMode in listOf(false, true)) {
                TorrentCardActionHandler.resetDebounceForTesting()
                val context = mockk<Context>(relaxed = true)

                val started = TorrentCardActionHandler.performCardClick(
                    context = context,
                    releaseHash = "hash123",
                    releaseTitle = "Game of Thrones S01E02",
                    releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                    releaseSizeBytes = 1000L,
                    download = completedDownload,
                    activeBuffer = null,
                    mediaController = null,
                    isTv = isTvMode,
                    torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                    seriesId = 1399,
                    seasonNumber = 1,
                    episodeNumber = 2,
                    nextEpisodeInfo = nextEpisodeInfo,
                    imdbId = "tt0944947"
                )

                assertThat(started).isTrue()
                verify(exactly = 1) { context.startActivity(any()) }
            }
            verify(exactly = 2) {
                anyConstructed<Intent>().putStringArrayListExtra(
                    LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO,
                    nextEpisodeInfo
                )
            }
            verify(exactly = 2) {
                anyConstructed<Intent>().putExtra(
                    LocalPlayerActivity.EXTRA_IMDB_ID,
                    "tt0944947"
                )
            }
        } finally {
            unmockkConstructor(Intent::class)
            tempFile.delete()
        }
    }

    @Test
    fun `performCardClick in PLAY_MEDIA preserves Season 0 special seasonNumber in dispatched intent`() {
        TorrentCardActionHandler.resetDebounceForTesting()
        mockkConstructor(Intent::class)
        try {
            every {
                anyConstructed<Intent>().putExtra(
                    TorrentDownloadService.EXTRA_SEASON_NUMBER,
                    0
                )
            } returns mockk(relaxed = true)

            val context = mockk<Context>(relaxed = true)
            val readyDownload = createDownload(
                infoHash = "hash_s0",
                title = "Special Episode",
                state = TorrentDownloadService.STATE_READY,
                progressPercent = 25,
                mediaPath = null
            )

            val started = TorrentCardActionHandler.performCardClick(
                context = context,
                releaseHash = "hash_s0",
                releaseTitle = "Series S00E01",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash_s0",
                releaseSizeBytes = 500L,
                download = readyDownload,
                activeBuffer = null,
                mediaController = null,
                isTv = false,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                seriesId = 1399,
                seasonNumber = 0,
                episodeNumber = 1,
                imdbId = "tt0944947"
            )

            assertThat(started).isTrue()
            verify(exactly = 1) { context.startService(any()) }
            verify(exactly = 1) {
                anyConstructed<Intent>().putExtra(
                    TorrentDownloadService.EXTRA_SEASON_NUMBER,
                    0
                )
            }
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `performCardClick in PLAY_MEDIA dispatches ACTION_PLAY_STREAM instead of opening sparse file directly when download is STATE_READY`() {
        TorrentCardActionHandler.resetDebounceForTesting()
        val tempFile = File.createTempFile("sparse_partial_", ".mkv").apply {
            writeBytes(byteArrayOf(0, 0, 0, 0))
            deleteOnExit()
        }
        mockkConstructor(Intent::class)
        try {
            val context = mockk<Context>(relaxed = true)
            val readyDownloadWithFile = createDownload(
                infoHash = "hash_ready_sparse",
                title = "Stranger Things S01E01",
                state = TorrentDownloadService.STATE_READY,
                progressPercent = 18,
                mediaPath = tempFile.absolutePath
            )

            val started = TorrentCardActionHandler.performCardClick(
                context = context,
                releaseHash = "hash_ready_sparse",
                releaseTitle = "Stranger Things S01E01",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash_ready_sparse",
                releaseSizeBytes = 1_500_000_000L,
                download = readyDownloadWithFile,
                activeBuffer = null,
                mediaController = null,
                isTv = false,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                seriesId = 66732,
                seasonNumber = 1,
                episodeNumber = 1,
                imdbId = "tt4574334"
            )

            assertThat(started).isTrue()
            verify(exactly = 1) { context.startService(any()) }
            verify(exactly = 0) { context.startActivity(any()) }
        } finally {
            unmockkConstructor(Intent::class)
            tempFile.delete()
        }
    }

    @Test
    fun `resolveVisualState exposes enriched local state flags for partial and completed torrents`() {
        val idle = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_idle",
            download = null,
            activeBuffer = null,
            mediaController = null
        )
        assertThat(idle.hasLocalState).isFalse()
        assertThat(idle.canDelete).isFalse()
        assertThat(idle.isDownloading).isFalse()
        assertThat(idle.isPausedDownload).isFalse()
        assertThat(idle.isFailedDownload).isFalse()

        val partialDownloading = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_dl",
            download = createDownload(infoHash = "hash_dl", state = TorrentDownloadService.STATE_DOWNLOADING, progressPercent = 42),
            activeBuffer = null,
            mediaController = null
        )
        assertThat(partialDownloading.hasLocalState).isTrue()
        assertThat(partialDownloading.canDelete).isTrue()
        assertThat(partialDownloading.isDownloading).isTrue()
        assertThat(partialDownloading.progressPercent).isEqualTo(42)

        val partialPaused = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_p",
            download = createDownload(infoHash = "hash_p", state = TorrentDownloadService.STATE_PAUSED, progressPercent = 28),
            activeBuffer = null,
            mediaController = null
        )
        assertThat(partialPaused.hasLocalState).isTrue()
        assertThat(partialPaused.canDelete).isTrue()
        assertThat(partialPaused.isPausedDownload).isTrue()
        assertThat(partialPaused.isDownloading).isFalse()

        val failed = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_f",
            download = createDownload(infoHash = "hash_f", state = TorrentDownloadService.STATE_FAILED, progressPercent = 10),
            activeBuffer = null,
            mediaController = null
        )
        assertThat(failed.hasLocalState).isTrue()
        assertThat(failed.canDelete).isTrue()
        assertThat(failed.isFailedDownload).isTrue()
        assertThat(failed.isDownloading).isFalse()
    }

    @Test
    fun `performTorrentDownloadAction launches with autoOpenPlayer false when idle and ignores completed`() {
        TorrentCardActionHandler.resetDebounceForTesting()
        val context = mockk<Context>(relaxed = true)
        mockkObject(TorrentLaunchHelper)
        try {
            every { TorrentLaunchHelper.validateLocalStorage(any(), any(), any()) } returns null
            every {
                TorrentLaunchHelper.launch(
                    context = any(),
                    mode = any(),
                    magnetUri = any(),
                    title = any(),
                    nextEpisodeInfo = any(),
                    seriesId = any(),
                    seasonNumber = any(),
                    episodeNumber = any(),
                    movieId = any(),
                    posterUrl = any(),
                    requiredSizeBytes = any(),
                    imdbId = any(),
                    autoOpenPlayer = false,
                    castWhenReady = any()
                )
            } returns TorrentLaunchResult.Started

            var startedCount = 0
            val started = TorrentCardActionHandler.performTorrentDownloadAction(
                context = context,
                releaseHash = "hash123",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                releaseSizeBytes = 1000L,
                download = null,
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                onDownloadStarted = { startedCount++ }
            )

            assertThat(started).isTrue()
            assertThat(startedCount).isEqualTo(1)
            verify(exactly = 1) {
                TorrentLaunchHelper.launch(
                    context = context,
                    mode = TorrentHandlingMode.LOCAL_PLAYBACK,
                    magnetUri = "magnet:?xt=urn:btih:hash123",
                    title = "Test Movie",
                    nextEpisodeInfo = null,
                    seriesId = 0,
                    seasonNumber = 0,
                    episodeNumber = 0,
                    movieId = 0,
                    posterUrl = null,
                    requiredSizeBytes = 1000L,
                    imdbId = null,
                    autoOpenPlayer = false,
                    castWhenReady = false
                )
            }

            TorrentCardActionHandler.resetDebounceForTesting()
            val completedResult = TorrentCardActionHandler.performTorrentDownloadAction(
                context = context,
                releaseHash = "hash123",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                releaseSizeBytes = 1000L,
                download = createDownload(state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100),
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )
            assertThat(completedResult).isFalse()
        } finally {
            unmockkObject(TorrentLaunchHelper)
        }
    }

    @Test
    fun `performTorrentDownloadAction pauses downloading and resumes paused without auto opening player`() {
        val context = mockk<Context>(relaxed = true)
        mockkConstructor(Intent::class)
        try {
            val actions = mutableListOf<String>()
            every { anyConstructed<Intent>().setAction(capture(actions)) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, false) } returns mockk(relaxed = true)

            TorrentCardActionHandler.resetDebounceForTesting()
            TorrentCardActionHandler.performTorrentDownloadAction(
                context = context,
                releaseHash = "hash_dl",
                releaseTitle = "Test",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash_dl",
                releaseSizeBytes = 1000L,
                download = createDownload(infoHash = "hash_dl", state = TorrentDownloadService.STATE_READY, progressPercent = 30),
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )

            TorrentCardActionHandler.resetDebounceForTesting()
            TorrentCardActionHandler.performTorrentDownloadAction(
                context = context,
                releaseHash = "hash_p",
                releaseTitle = "Test",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash_p",
                releaseSizeBytes = 1000L,
                download = createDownload(infoHash = "hash_p", state = TorrentDownloadService.STATE_PAUSED, progressPercent = 30),
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )

            assertThat(actions).containsExactly(
                TorrentDownloadService.ACTION_PAUSE,
                TorrentDownloadService.ACTION_RESUME
            ).inOrder()
            verify(exactly = 1) {
                anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, false)
            }
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `performVideoPlayAction starts idle with autoOpenPlayer true and pauses playing item`() {
        val context = mockk<Context>(relaxed = true)
        mockkObject(TorrentLaunchHelper)
        try {
            every { TorrentLaunchHelper.validateLocalStorage(any(), any(), any()) } returns null
            every {
                TorrentLaunchHelper.launch(
                    context = any(),
                    mode = any(),
                    magnetUri = any(),
                    title = any(),
                    nextEpisodeInfo = any(),
                    seriesId = any(),
                    seasonNumber = any(),
                    episodeNumber = any(),
                    movieId = any(),
                    posterUrl = any(),
                    requiredSizeBytes = any(),
                    imdbId = any(),
                    autoOpenPlayer = true,
                    castWhenReady = any()
                )
            } returns TorrentLaunchResult.Started

            TorrentCardActionHandler.resetDebounceForTesting()
            val started = TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = "hash123",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                releaseSizeBytes = 1000L,
                download = null,
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                isCasting = false
            )
            assertThat(started).isTrue()

            val controller = mockk<MediaController>(relaxed = true)
            val mediaItem = MediaItem.Builder().setMediaId("hash123").build()
            every { controller.currentMediaItem } returns mediaItem
            every { controller.isPlaying } returns true

            TorrentCardActionHandler.resetDebounceForTesting()
            val pausedResult = TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = "hash123",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash123",
                releaseSizeBytes = 1000L,
                download = createDownload(state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100),
                activeBuffer = null,
                mediaController = controller,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )
            assertThat(pausedResult).isFalse()
            verify(exactly = 1) { controller.pause() }
        } finally {
            unmockkObject(TorrentLaunchHelper)
        }
    }

    @Test
    fun `performVideoPlayAction resumes paused with autoOpenPlayer true and arms active download`() {
        val context = mockk<Context>(relaxed = true)
        mockkConstructor(Intent::class)
        mockkObject(TorrentLaunchHelper)
        try {
            every { anyConstructed<Intent>().setAction(any()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, true) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_CAST_WHEN_READY, true) } returns mockk(relaxed = true)
            every {
                TorrentLaunchHelper.downloadLocally(
                    context = any(),
                    magnetUri = any(),
                    title = any(),
                    castWhenReady = any(),
                    nextEpisodeInfo = any(),
                    seriesId = any(),
                    seasonNumber = any(),
                    episodeNumber = any(),
                    movieId = any(),
                    posterUrl = any(),
                    imdbId = any(),
                    autoOpenPlayer = true
                )
            } returns Unit

            TorrentCardActionHandler.resetDebounceForTesting()
            val resumed = TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = "hash_p",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash_p",
                releaseSizeBytes = 1000L,
                download = createDownload(infoHash = "hash_p", state = TorrentDownloadService.STATE_PAUSED, progressPercent = 35),
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                isCasting = true
            )
            assertThat(resumed).isTrue()
            verify(exactly = 1) { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, true) }
            verify(exactly = 1) { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_CAST_WHEN_READY, true) }

            TorrentCardActionHandler.resetDebounceForTesting()
            val armed = TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = "hash_dl",
                releaseTitle = "Test Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash_dl",
                releaseSizeBytes = 1000L,
                download = createDownload(infoHash = "hash_dl", state = TorrentDownloadService.STATE_DOWNLOADING, progressPercent = 20),
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                isCasting = false
            )
            assertThat(armed).isTrue()
            verify(exactly = 1) {
                TorrentLaunchHelper.downloadLocally(
                    context = context,
                    magnetUri = "magnet:?xt=urn:btih:hash_dl",
                    title = "Test Movie",
                    castWhenReady = false,
                    nextEpisodeInfo = null,
                    seriesId = 0,
                    seasonNumber = 0,
                    episodeNumber = 0,
                    movieId = 0,
                    posterUrl = null,
                    imdbId = null,
                    autoOpenPlayer = true
                )
            }
        } finally {
            unmockkConstructor(Intent::class)
            unmockkObject(TorrentLaunchHelper)
        }
    }

    @Test
    fun `performCardDelete stops active playback and dispatches ACTION_DELETE`() {
        val context = mockk<Context>(relaxed = true)
        val controller = mockk<MediaController>(relaxed = true)
        val mediaItem = MediaItem.Builder().setMediaId("hash_partial").build()
        every { controller.currentMediaItem } returns mediaItem

        mockkConstructor(Intent::class)
        try {
            every { anyConstructed<Intent>().setAction(TorrentDownloadService.ACTION_DELETE) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_INFO_HASH, "hash_partial") } returns mockk(relaxed = true)

            TorrentCardActionHandler.performCardDelete(context, "hash_partial", controller)

            verify(exactly = 1) { controller.stop() }
            verify(exactly = 1) { controller.clearMediaItems() }
            verify(exactly = 1) { context.startService(any()) }
            verify(exactly = 1) { anyConstructed<Intent>().setAction(TorrentDownloadService.ACTION_DELETE) }
            verify(exactly = 1) { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_INFO_HASH, "hash_partial") }
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `performVideoPlayAction forwards castWhenReady true when starting idle torrent while casting`() {
        val context = mockk<Context>(relaxed = true)
        mockkObject(TorrentLaunchHelper)
        try {
            every { TorrentLaunchHelper.validateLocalStorage(any(), any(), any()) } returns null
            every {
                TorrentLaunchHelper.launch(
                    context = any(),
                    mode = any(),
                    magnetUri = any(),
                    title = any(),
                    nextEpisodeInfo = any(),
                    seriesId = any(),
                    seasonNumber = any(),
                    episodeNumber = any(),
                    movieId = any(),
                    posterUrl = any(),
                    requiredSizeBytes = any(),
                    imdbId = any(),
                    autoOpenPlayer = true,
                    castWhenReady = true
                )
            } returns TorrentLaunchResult.Started

            TorrentCardActionHandler.resetDebounceForTesting()
            val started = TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = "HASH_CAST",
                releaseTitle = "Cast Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:HASH_CAST",
                releaseSizeBytes = 1000L,
                download = null,
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                isCasting = true
            )

            assertThat(started).isTrue()
            verify(exactly = 1) {
                TorrentLaunchHelper.launch(
                    context = context,
                    mode = TorrentHandlingMode.LOCAL_PLAYBACK,
                    magnetUri = "magnet:?xt=urn:btih:HASH_CAST",
                    title = "Cast Movie",
                    nextEpisodeInfo = null,
                    seriesId = 0,
                    seasonNumber = 0,
                    episodeNumber = 0,
                    movieId = 0,
                    posterUrl = null,
                    requiredSizeBytes = 1000L,
                    imdbId = null,
                    autoOpenPlayer = true,
                    castWhenReady = true
                )
            }
        } finally {
            unmockkObject(TorrentLaunchHelper)
        }
    }

    @Test
    fun `resolveVisualState reconciles activeBuffer completion and pause ahead of Room`() {
        val completedBuffer = TorrentBufferState(
            infoHash = "hash_sync",
            title = "Sync Movie",
            state = TorrentDownloadService.STATE_COMPLETED,
            readyProgress = 1.0f,
            totalProgress = 1.0f,
            downloadSpeedBytes = 0L,
            numSeeds = 0,
            numPeers = 0
        )
        val completedState = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_sync",
            download = createDownload(infoHash = "hash_sync", state = TorrentDownloadService.STATE_DOWNLOADING, progressPercent = 82),
            activeBuffer = completedBuffer,
            mediaController = null
        )
        assertThat(completedState.isDownloaded).isTrue()
        assertThat(completedState.isDownloading).isFalse()
        assertThat(completedState.progressPercent).isEqualTo(100)

        val pausedBuffer = completedBuffer.copy(
            state = TorrentDownloadService.STATE_PAUSED,
            readyProgress = 0.4f,
            totalProgress = 0.4f
        )
        val pausedState = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_sync",
            download = createDownload(infoHash = "hash_sync", state = TorrentDownloadService.STATE_READY, progressPercent = 40),
            activeBuffer = pausedBuffer,
            mediaController = null
        )
        assertThat(pausedState.isPausedDownload).isTrue()
        assertThat(pausedState.isReady).isFalse()
        assertThat(pausedState.isDownloading).isFalse()
    }

    @Test
    fun `performTorrentDownloadAction and performVideoPlayAction do not preempt active playback on InsufficientStorage`() {
        val context = mockk<Context>(relaxed = true)
        val controller = mockk<MediaController>(relaxed = true)
        val extras = mockk<Bundle>(relaxed = true)
        every { extras.getString(LocalPlayerActivity.EXTRA_INFO_HASH) } returns "other_playing_hash"
        val metadata = MediaMetadata.Builder().setExtras(extras).build()
        val curItem = MediaItem.Builder()
            .setMediaId("other_playing_hash")
            .setMediaMetadata(metadata)
            .build()
        every { controller.currentMediaItem } returns curItem

        val otherActiveBuffer = TorrentBufferState(
            infoHash = "other_active_hash",
            title = "Other",
            state = TorrentDownloadService.STATE_DOWNLOADING,
            readyProgress = 0.5f,
            totalProgress = 0.3f,
            downloadSpeedBytes = 1000L,
            numSeeds = 5,
            numPeers = 2
        )

        mockkObject(TorrentLaunchHelper)
        try {
            every {
                TorrentLaunchHelper.validateLocalStorage(any(), any(), any())
            } returns TorrentLaunchResult.InsufficientStorage(availableBytes = 100L, requiredBytes = 2000L)
            every {
                TorrentLaunchHelper.launch(
                    context = any(),
                    mode = any(),
                    magnetUri = any(),
                    title = any(),
                    nextEpisodeInfo = any(),
                    seriesId = any(),
                    seasonNumber = any(),
                    episodeNumber = any(),
                    movieId = any(),
                    posterUrl = any(),
                    requiredSizeBytes = any(),
                    imdbId = any(),
                    autoOpenPlayer = any(),
                    castWhenReady = any()
                )
            } returns TorrentLaunchResult.InsufficientStorage(availableBytes = 100L, requiredBytes = 2000L)

            TorrentCardActionHandler.resetDebounceForTesting()
            val dlStarted = TorrentCardActionHandler.performTorrentDownloadAction(
                context = context,
                releaseHash = "new_hash",
                releaseTitle = "Big Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:new_hash",
                releaseSizeBytes = 2000L,
                download = null,
                activeBuffer = otherActiveBuffer,
                mediaController = controller,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )
            assertThat(dlStarted).isFalse()

            TorrentCardActionHandler.resetDebounceForTesting()
            val playStarted = TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = "new_hash",
                releaseTitle = "Big Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:new_hash",
                releaseSizeBytes = 2000L,
                download = null,
                activeBuffer = otherActiveBuffer,
                mediaController = controller,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )
            assertThat(playStarted).isFalse()

            verify(exactly = 0) { controller.stop() }
            verify(exactly = 0) { controller.clearMediaItems() }
            verify(exactly = 0) { context.startService(any()) }
        } finally {
            unmockkObject(TorrentLaunchHelper)
        }
    }

    @Test
    fun `action handlers normalize uppercase releaseHash to lowercase in service intents`() {
        val context = mockk<Context>(relaxed = true)
        val hashes = mutableListOf<String>()
        mockkConstructor(Intent::class)
        try {
            every { anyConstructed<Intent>().setAction(any()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Boolean>()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_INFO_HASH, capture(hashes)) } returns mockk(relaxed = true)

            TorrentCardActionHandler.resetDebounceForTesting()
            TorrentCardActionHandler.performTorrentDownloadAction(
                context = context,
                releaseHash = "UPPER_DL",
                releaseTitle = "Test",
                releaseMagnetUri = "magnet:?xt=urn:btih:UPPER_DL",
                releaseSizeBytes = 1000L,
                download = createDownload(infoHash = "upper_dl", state = TorrentDownloadService.STATE_PAUSED, progressPercent = 20),
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )

            TorrentCardActionHandler.resetDebounceForTesting()
            TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = "UPPER_PLAY",
                releaseTitle = "Test",
                releaseMagnetUri = "magnet:?xt=urn:btih:UPPER_PLAY",
                releaseSizeBytes = 1000L,
                download = createDownload(infoHash = "upper_play", state = TorrentDownloadService.STATE_PAUSED, progressPercent = 20),
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )

            TorrentCardActionHandler.performCardDelete(
                context = context,
                releaseHash = "UPPER_DEL",
                mediaController = null
            )

            assertThat(hashes).containsExactly("upper_dl", "upper_play", "upper_del").inOrder()
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `resolveVisualState excludes STATE_IDLE and STATE_ENDED when not playing while preserving unstubbed MockK`() {
        val mediaItem = MediaItem.Builder().setMediaId("hash_item").build()
        val download = createDownload(infoHash = "hash_item", state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100)

        val idleController = mockk<MediaController>()
        every { idleController.currentMediaItem } returns mediaItem
        every { idleController.isPlaying } returns false
        every { idleController.playbackState } returns Player.STATE_IDLE

        val idleState = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_item",
            download = download,
            activeBuffer = null,
            mediaController = idleController
        )
        assertThat(idleState.isCurrentPlayerItem).isFalse()
        assertThat(idleState.isActive).isFalse()

        val endedController = mockk<MediaController>()
        every { endedController.currentMediaItem } returns mediaItem
        every { endedController.isPlaying } returns false
        every { endedController.playbackState } returns Player.STATE_ENDED

        val endedState = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_item",
            download = download,
            activeBuffer = null,
            mediaController = endedController
        )
        assertThat(endedState.isCurrentPlayerItem).isFalse()
        assertThat(endedState.isActive).isFalse()

        // Unstubbed MockK returns playbackState == 0 (neither IDLE nor ENDED) and preserves matching
        val unstubbedController = mockk<MediaController>(relaxed = true)
        every { unstubbedController.currentMediaItem } returns mediaItem
        every { unstubbedController.isPlaying } returns false
        every { unstubbedController.playbackState } returns 0

        val pausedReadyState = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_item",
            download = download,
            activeBuffer = null,
            mediaController = unstubbedController
        )
        assertThat(pausedReadyState.isCurrentPlayerItem).isTrue()
        assertThat(pausedReadyState.isActive).isTrue()
    }

    @Test
    fun `resolveVisualState aligns seeds and isStalled with TorrentCardStatusResolver`() {
        val stalledBuffer = TorrentBufferState(
            infoHash = "hash_stalled",
            title = "Stalled Movie",
            state = TorrentDownloadService.STATE_READY,
            readyProgress = 1.0f,
            totalProgress = 0.25f,
            downloadSpeedBytes = 0L,
            numSeeds = 0,
            numPeers = 0
        )
        val stalledState = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_stalled",
            releaseSeeds = 20,
            releasePeers = 10,
            download = createDownload(infoHash = "hash_stalled", state = TorrentDownloadService.STATE_READY, progressPercent = 25),
            activeBuffer = stalledBuffer,
            mediaController = null
        )
        assertThat(stalledState.seeds).isEqualTo(0)
        assertThat(stalledState.peers).isEqualTo(0)
        assertThat(stalledState.isStalled).isTrue()

        val completedZeroSeedsState = TorrentCardActionHandler.resolveVisualState(
            releaseHash = "hash_done",
            download = createDownload(infoHash = "hash_done", state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100),
            activeBuffer = stalledBuffer.copy(infoHash = "hash_done", state = TorrentDownloadService.STATE_COMPLETED, totalProgress = 1.0f),
            mediaController = null
        )
        assertThat(completedZeroSeedsState.isStalled).isFalse()
        assertThat(completedZeroSeedsState.isDownloaded).isTrue()
    }

    @Test
    fun `preemptOtherTransfersAndPlayback stops controller when curInfoHash is blank and skips PAUSE for completed buffer`() {
        val context = mockk<Context>(relaxed = true)
        val controller = mockk<MediaController>(relaxed = true)
        // Local/NAS item with blank EXTRA_INFO_HASH
        val nasItem = MediaItem.Builder().setMediaId("tt0111161").build()
        every { controller.currentMediaItem } returns nasItem

        val completedBuffer = TorrentBufferState(
            infoHash = "completed_hash",
            title = "Completed",
            state = TorrentDownloadService.STATE_COMPLETED,
            readyProgress = 1.0f,
            totalProgress = 1.0f,
            downloadSpeedBytes = 0L,
            numSeeds = 0,
            numPeers = 0
        )

        TorrentCardActionHandler.preemptOtherTransfersAndPlayback(
            context = context,
            releaseHash = "new_hash",
            activeBuffer = completedBuffer,
            mediaController = controller
        )

        verify(exactly = 1) { controller.stop() }
        verify(exactly = 1) { controller.clearMediaItems() }
        // Blank curInfoHash -> no ACTION_STOP_STREAM; STATE_COMPLETED buffer -> no ACTION_PAUSE
        verify(exactly = 0) { context.startService(any()) }
    }

    @Test
    fun `preemptOtherTransfersAndPlayback sends ACTION_STOP_STREAM and ACTION_PAUSE for active other torrent`() {
        val context = mockk<Context>(relaxed = true)
        val controller = mockk<MediaController>(relaxed = true)
        val extras = mockk<Bundle>(relaxed = true)
        every { extras.getString(LocalPlayerActivity.EXTRA_INFO_HASH) } returns "OLD_PLAYING_HASH"
        val curItem = MediaItem.Builder()
            .setMediaId("tt0944947_s1_e2")
            .setMediaMetadata(MediaMetadata.Builder().setExtras(extras).build())
            .build()
        every { controller.currentMediaItem } returns curItem

        val activeOtherBuffer = TorrentBufferState(
            infoHash = "OLD_BUFFER_HASH",
            title = "Old Buffer",
            state = TorrentDownloadService.STATE_DOWNLOADING,
            readyProgress = 0.5f,
            totalProgress = 0.2f,
            downloadSpeedBytes = 100_000L,
            numSeeds = 10,
            numPeers = 4
        )

        val actions = mutableListOf<String>()
        val hashes = mutableListOf<String>()
        mockkConstructor(Intent::class)
        try {
            every { anyConstructed<Intent>().setAction(capture(actions)) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_INFO_HASH, capture(hashes)) } returns mockk(relaxed = true)

            TorrentCardActionHandler.preemptOtherTransfersAndPlayback(
                context = context,
                releaseHash = "NEW_HASH",
                activeBuffer = activeOtherBuffer,
                mediaController = controller
            )

            verify(exactly = 1) { controller.stop() }
            verify(exactly = 1) { controller.clearMediaItems() }
            assertThat(actions).containsExactly(
                TorrentDownloadService.ACTION_STOP_STREAM,
                TorrentDownloadService.ACTION_PAUSE
            ).inOrder()
            assertThat(hashes).containsExactly("old_playing_hash", "old_buffer_hash").inOrder()
        } finally {
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `performVideoPlayAction preempts before launch on idle and preempts on isDownloading`() {
        val context = mockk<Context>(relaxed = true)
        val controller = mockk<MediaController>(relaxed = true)
        val curItem = MediaItem.Builder().setMediaId("hash_a").build()
        every { controller.currentMediaItem } returns curItem
        every { controller.isPlaying } returns true

        mockkObject(TorrentLaunchHelper)
        try {
            every { TorrentLaunchHelper.validateLocalStorage(any(), any(), any()) } returns null
            every {
                TorrentLaunchHelper.launch(
                    context = any(),
                    mode = any(),
                    magnetUri = any(),
                    title = any(),
                    nextEpisodeInfo = any(),
                    seriesId = any(),
                    seasonNumber = any(),
                    episodeNumber = any(),
                    movieId = any(),
                    posterUrl = any(),
                    requiredSizeBytes = any(),
                    imdbId = any(),
                    autoOpenPlayer = true,
                    castWhenReady = any()
                )
            } returns TorrentLaunchResult.Started
            every {
                TorrentLaunchHelper.downloadLocally(
                    context = any(),
                    magnetUri = any(),
                    title = any(),
                    castWhenReady = any(),
                    nextEpisodeInfo = any(),
                    seriesId = any(),
                    seasonNumber = any(),
                    episodeNumber = any(),
                    movieId = any(),
                    posterUrl = any(),
                    imdbId = any(),
                    autoOpenPlayer = true
                )
            } returns Unit

            // 1. Idle launch must stop controller BEFORE TorrentLaunchHelper.launch
            TorrentCardActionHandler.resetDebounceForTesting()
            val idleStarted = TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = "hash_b",
                releaseTitle = "Torrent B",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash_b",
                releaseSizeBytes = 1000L,
                download = null,
                activeBuffer = null,
                mediaController = controller,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )
            assertThat(idleStarted).isTrue()
            verifyOrder {
                controller.stop()
                controller.clearMediaItems()
                TorrentLaunchHelper.launch(
                    context = context,
                    mode = TorrentHandlingMode.LOCAL_PLAYBACK,
                    magnetUri = "magnet:?xt=urn:btih:hash_b",
                    title = "Torrent B",
                    nextEpisodeInfo = null,
                    seriesId = 0,
                    seasonNumber = 0,
                    episodeNumber = 0,
                    movieId = 0,
                    posterUrl = null,
                    requiredSizeBytes = 1000L,
                    imdbId = null,
                    autoOpenPlayer = true,
                    castWhenReady = false
                )
            }

            // 2. isDownloading branch must also preempt active playback on controller
            TorrentCardActionHandler.resetDebounceForTesting()
            val dlStarted = TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = "hash_c",
                releaseTitle = "Torrent C",
                releaseMagnetUri = "magnet:?xt=urn:btih:hash_c",
                releaseSizeBytes = 1000L,
                download = createDownload(infoHash = "hash_c", state = TorrentDownloadService.STATE_DOWNLOADING, progressPercent = 15),
                activeBuffer = null,
                mediaController = controller,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )
            assertThat(dlStarted).isTrue()
            verify(exactly = 2) { controller.stop() }
            verify(exactly = 2) { controller.clearMediaItems() }
        } finally {
            unmockkObject(TorrentLaunchHelper)
        }
    }

    @Test
    fun `performVideoPlayAction falls back to ACTION_PLAY_STREAM when readyIntent server is dead`() {
        TorrentCardActionHandler.resetDebounceForTesting()
        TorrentDownloadService.clearTestStreamTracking()
        val context = mockk<Context>(relaxed = true)
        val deadServer = mockk<VerifiedTorrentHttpServer>(relaxed = true)
        every { deadServer.isAlive() } returns false
        every { deadServer.isMediaFileAvailable() } returns false

        val staleReadyIntent = Intent(context, LocalPlayerActivity::class.java)
        val hash = "dead_server_hash"
        TorrentDownloadService.registerTestReadyPlayerIntent(hash, staleReadyIntent)
        TorrentDownloadService.registerTestStreamServer(hash, deadServer)

        val actions = mutableListOf<String>()
        mockkConstructor(Intent::class)
        try {
            every { anyConstructed<Intent>().setAction(capture(actions)) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Boolean>()) } returns mockk(relaxed = true)

            val started = TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = hash,
                releaseTitle = "Stale Stream Movie",
                releaseMagnetUri = "magnet:?xt=urn:btih:$hash",
                releaseSizeBytes = 1000L,
                download = createDownload(infoHash = hash, state = TorrentDownloadService.STATE_READY, progressPercent = 20),
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
            )

            assertThat(started).isTrue()
            verify(exactly = 0) { context.startActivity(any()) }
            assertThat(actions).containsExactly(TorrentDownloadService.ACTION_PLAY_STREAM)
        } finally {
            unmockkConstructor(Intent::class)
            TorrentDownloadService.clearTestStreamTracking()
        }
    }

    @Test
    fun `performVideoPlayAction skips EXTRA_FROM_PIP when matching currentMediaItem is STATE_IDLE or STATE_ENDED`() {
        val hash = "idle_ended_hash_0123456789abcdef01234567"
        val extras = mockk<Bundle>(relaxed = true)
        every { extras.getString(LocalPlayerActivity.EXTRA_INFO_HASH) } returns hash
        val curItem = MediaItem.Builder()
            .setMediaId("tt0111161")
            .setMediaMetadata(MediaMetadata.Builder().setExtras(extras).build())
            .build()

        for (terminalState in listOf(Player.STATE_IDLE, Player.STATE_ENDED)) {
            TorrentCardActionHandler.resetDebounceForTesting()
            TorrentDownloadService.clearTestStreamTracking()
            val context = mockk<Context>(relaxed = true)
            val controller = mockk<MediaController>(relaxed = true)
            every { controller.currentMediaItem } returns curItem
            every { controller.isPlaying } returns false
            every { controller.playbackState } returns terminalState

            val actions = mutableListOf<String>()
            mockkConstructor(Intent::class)
            try {
                every { anyConstructed<Intent>().setAction(capture(actions)) } returns mockk(relaxed = true)
                every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } returns mockk(relaxed = true)
                every { anyConstructed<Intent>().putExtra(any<String>(), any<Boolean>()) } returns mockk(relaxed = true)

                val started = TorrentCardActionHandler.performVideoPlayAction(
                    context = context,
                    releaseHash = hash,
                    releaseTitle = "Finished Movie",
                    releaseMagnetUri = "magnet:?xt=urn:btih:$hash",
                    releaseSizeBytes = 1000L,
                    download = createDownload(infoHash = hash, state = TorrentDownloadService.STATE_READY, progressPercent = 50),
                    activeBuffer = null,
                    mediaController = controller,
                    torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
                )

                assertThat(started).isTrue()
                verify(exactly = 0) { controller.play() }
                verify(exactly = 0) { context.startActivity(any()) }
                assertThat(actions).containsExactly(TorrentDownloadService.ACTION_PLAY_STREAM)
            } finally {
                unmockkConstructor(Intent::class)
                TorrentDownloadService.clearTestStreamTracking()
            }
        }
    }

    @Test
    fun `preemptOtherTransfersAndPlayback skips ACTION_PAUSE when activeBuffer is STATE_FAILED`() {
        val context = mockk<Context>(relaxed = true)
        val failedBuffer = TorrentBufferState(
            infoHash = "failed_hash",
            title = "Failed Movie",
            state = TorrentDownloadService.STATE_FAILED,
            readyProgress = 0f,
            totalProgress = 0.1f,
            downloadSpeedBytes = 0L,
            numSeeds = 0,
            numPeers = 0
        )

        TorrentCardActionHandler.preemptOtherTransfersAndPlayback(
            context = context,
            releaseHash = "new_hash",
            activeBuffer = failedBuffer,
            mediaController = null
        )

        verify(exactly = 0) { context.startService(any()) }
    }

    @Test
    fun `performVideoPlayAction with cached readyIntent forwards series, episode, movie, poster, imdb, and nextEpisode extras`() {
        TorrentCardActionHandler.resetDebounceForTesting()
        TorrentDownloadService.clearTestStreamTracking()
        val context = mockk<Context>(relaxed = true)
        val hash = "ready_meta_hash_0123456789abcdef01234567"
        val aliveServer = mockk<VerifiedTorrentHttpServer>(relaxed = true) {
            every { isAlive() } returns true
            every { isMediaFileAvailable() } returns true
        }
        val cachedReadyIntent = mockk<Intent>(relaxed = true)
        TorrentDownloadService.registerTestReadyPlayerIntent(hash, cachedReadyIntent)
        TorrentDownloadService.registerTestStreamServer(hash, aliveServer)

        val capturedInts = mutableMapOf<String, Int>()
        val capturedStrings = mutableMapOf<String, String?>()
        val capturedBools = mutableMapOf<String, Boolean>()
        val capturedLists = mutableMapOf<String, ArrayList<String>?>()
        mockkConstructor(Intent::class)
        try {
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Int>()) } answers {
                capturedInts[firstArg()] = secondArg()
                self as Intent
            }
            every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } answers {
                capturedStrings[firstArg()] = secondArg()
                self as Intent
            }
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Boolean>()) } answers {
                capturedBools[firstArg()] = secondArg()
                self as Intent
            }
            every { anyConstructed<Intent>().putStringArrayListExtra(any(), any()) } answers {
                capturedLists[firstArg()] = secondArg()
                self as Intent
            }
            every { anyConstructed<Intent>().addFlags(any()) } answers { self as Intent }

            val nextEp = arrayListOf("1396", "Breaking Bad", "1", "3", "Next Ep")
            val started = TorrentCardActionHandler.performVideoPlayAction(
                context = context,
                releaseHash = hash,
                releaseTitle = "Breaking Bad S01E02",
                releaseMagnetUri = "magnet:?xt=urn:btih:$hash",
                releaseSizeBytes = 1000L,
                download = createDownload(infoHash = hash, state = TorrentDownloadService.STATE_READY, progressPercent = 30),
                activeBuffer = null,
                mediaController = null,
                torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK,
                isCasting = true,
                seriesId = 1396,
                seasonNumber = 1,
                episodeNumber = 2,
                movieId = 42,
                posterUrl = "https://image.tmdb.org/poster.jpg",
                nextEpisodeInfo = nextEp,
                imdbId = "tt0903747"
            )

            assertThat(started).isTrue()
            verify(exactly = 1) { context.startActivity(any()) }
            assertThat(capturedBools[LocalPlayerActivity.EXTRA_CAST_ENABLED]).isTrue()
            assertThat(capturedInts[LocalPlayerActivity.EXTRA_SERIES_ID]).isEqualTo(1396)
            assertThat(capturedInts[LocalPlayerActivity.EXTRA_SEASON_NUMBER]).isEqualTo(1)
            assertThat(capturedInts[LocalPlayerActivity.EXTRA_EPISODE_NUMBER]).isEqualTo(2)
            assertThat(capturedInts[LocalPlayerActivity.EXTRA_MOVIE_ID]).isEqualTo(42)
            assertThat(capturedStrings[LocalPlayerActivity.EXTRA_POSTER_URL]).isEqualTo("https://image.tmdb.org/poster.jpg")
            assertThat(capturedStrings[LocalPlayerActivity.EXTRA_IMDB_ID]).isEqualTo("tt0903747")
            assertThat(capturedLists[LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO]).containsExactlyElementsIn(nextEp).inOrder()
        } finally {
            unmockkConstructor(Intent::class)
            TorrentDownloadService.clearTestStreamTracking()
        }
    }

    @Test
    fun `resolveVisualState marks isChecking and blocks play and download actions while checking`() {
        val context = mockk<Context>(relaxed = true)
        val hash = "dddddddddddddddddddddddddddddddddddddddd"
        val checkingDownload = createDownload(
            infoHash = hash,
            state = TorrentDownloadService.STATE_CHECKING,
            progressPercent = 45
        )
        val visual = TorrentCardActionHandler.resolveVisualState(
            releaseHash = hash,
            download = checkingDownload,
            activeBuffer = null,
            mediaController = null
        )

        assertThat(visual.isChecking).isTrue()
        assertThat(visual.isReady).isFalse()
        assertThat(visual.isStalled).isFalse()
        assertThat(visual.isDownloading).isFalse()
        assertThat(visual.canDelete).isTrue()

        val playStarted = TorrentCardActionHandler.performVideoPlayAction(
            context = context,
            releaseHash = hash,
            releaseTitle = "Checking Movie",
            releaseMagnetUri = "magnet:?xt=urn:btih:$hash",
            releaseSizeBytes = 1000L,
            download = checkingDownload,
            activeBuffer = null,
            mediaController = null,
            torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
        )
        TorrentCardActionHandler.resetDebounceForTesting()
        val downloadStarted = TorrentCardActionHandler.performTorrentDownloadAction(
            context = context,
            releaseHash = hash,
            releaseTitle = "Checking Movie",
            releaseMagnetUri = "magnet:?xt=urn:btih:$hash",
            releaseSizeBytes = 1000L,
            download = checkingDownload,
            activeBuffer = null,
            mediaController = null,
            torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
        )

        assertThat(playStarted).isFalse()
        assertThat(downloadStarted).isFalse()
        verify(exactly = 0) { context.startService(any()) }
    }

    @Test
    fun `performCardClick and resolveVisualState block actions while STATE_CHECKING even at 100 percent`() {
        val context = mockk<Context>(relaxed = true)
        val hash = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"
        val checkingAt100 = createDownload(
            infoHash = hash,
            state = TorrentDownloadService.STATE_CHECKING,
            progressPercent = 100
        )

        val visual = TorrentCardActionHandler.resolveVisualState(
            releaseHash = hash,
            download = checkingAt100,
            activeBuffer = null,
            mediaController = null
        )
        assertThat(visual.isChecking).isTrue()
        assertThat(visual.isReady).isFalse()
        assertThat(visual.action).isNotEqualTo(TorrentCardAction.PLAY_MEDIA)

        val clicked = TorrentCardActionHandler.performCardClick(
            context = context,
            releaseHash = hash,
            releaseTitle = "Checking 100 Movie",
            releaseMagnetUri = "magnet:?xt=urn:btih:$hash",
            releaseSizeBytes = 1000L,
            download = checkingAt100,
            activeBuffer = null,
            mediaController = null,
            isTv = false,
            torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
        )

        assertThat(clicked).isFalse()
        verify(exactly = 0) { context.startService(any()) }
        verify(exactly = 0) { context.startActivity(any()) }
    }
}
