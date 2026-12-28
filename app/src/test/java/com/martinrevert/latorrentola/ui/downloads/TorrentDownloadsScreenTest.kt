package com.martinrevert.latorrentola.ui.downloads

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.common.util.concurrent.Futures
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.service.TorrentBufferState
import com.martinrevert.latorrentola.service.TorrentDownloadService
import com.martinrevert.latorrentola.ui.player.LocalPlayerActivity
import com.martinrevert.latorrentola.utils.MediaControllerHelper
import com.martinrevert.latorrentola.utils.PreferenceManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-port")
class TorrentDownloadsScreenTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        TorrentDownloadService.updateBufferState(null)
    }

    @After
    fun tearDown() {
        TorrentDownloadService.updateBufferState(null)
        TorrentDownloadService.clearTestStreamTracking()
        unmockkObject(MediaControllerHelper)
    }

    @Test
    fun enrichReadyIntent_backfillsZeroAndNullExtrasFromDownload() {
        val readyIntent = Intent(app, LocalPlayerActivity::class.java).apply {
            putExtra(LocalPlayerActivity.EXTRA_SERIES_ID, 0)
            putExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, 0)
            putExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, 0)
            putExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, 0)
            putExtra(LocalPlayerActivity.EXTRA_IMDB_ID, null as String?)
            putExtra(LocalPlayerActivity.EXTRA_POSTER_URL, null as String?)
        }
        val download = TorrentDownload(
            infoHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            magnetUri = "magnet:?xt=urn:btih:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            title = "Breaking Bad S01E02",
            state = TorrentDownloadService.STATE_READY,
            progressPercent = 40,
            mediaPath = "/tmp/ep.mkv",
            castWhenReady = false,
            updatedAtMillis = 1_000L,
            seriesId = 1396,
            seasonNumber = 1,
            episodeNumber = 2,
            movieId = 550,
            imdbId = "tt0903747",
            posterUrl = "https://img.example/poster.jpg"
        )

        val enriched = enrichReadyIntent(
            readyIntent = readyIntent,
            download = download,
            effSeason = 1,
            effEpisode = 2
        )

        assertThat(enriched.getIntExtra(LocalPlayerActivity.EXTRA_SERIES_ID, 0)).isEqualTo(1396)
        assertThat(enriched.getIntExtra(LocalPlayerActivity.EXTRA_SEASON_NUMBER, 0)).isEqualTo(1)
        assertThat(enriched.getIntExtra(LocalPlayerActivity.EXTRA_EPISODE_NUMBER, 0)).isEqualTo(2)
        assertThat(enriched.getIntExtra(LocalPlayerActivity.EXTRA_MOVIE_ID, 0)).isEqualTo(550)
        assertThat(enriched.getStringExtra(LocalPlayerActivity.EXTRA_IMDB_ID)).isEqualTo("tt0903747")
        assertThat(enriched.getStringExtra(LocalPlayerActivity.EXTRA_POSTER_URL))
            .isEqualTo("https://img.example/poster.jpg")
    }

    @Test
    fun mobilePip_startingSecondTorrentWhileFirstResumeLookupSuspended_cancelsFirstLaunch() {
        val fileA = tempFolder.newFile("movie_a.mkv").apply { writeBytes(ByteArray(128) { 1 }) }
        val fileB = tempFolder.newFile("movie_b.mkv").apply { writeBytes(ByteArray(128) { 2 }) }
        val hashA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val hashB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val downloadA = TorrentDownload(
            infoHash = hashA,
            magnetUri = "magnet:?xt=urn:btih:$hashA",
            title = "Movie A",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = fileA.absolutePath,
            castWhenReady = false,
            updatedAtMillis = 2_000L,
            movieId = 101,
            imdbId = "tt0111161"
        )
        val downloadB = TorrentDownload(
            infoHash = hashB,
            magnetUri = "magnet:?xt=urn:btih:$hashB",
            title = "Movie B",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = fileB.absolutePath,
            castWhenReady = false,
            updatedAtMillis = 1_000L,
            movieId = 202,
            imdbId = "tt1375666"
        )

        val deferredA = CompletableDeferred<Long>()
        val setItems = mutableListOf<Pair<MediaItem, Long>>()
        val controller = mockk<MediaController>(relaxed = true).apply {
            every { currentMediaItem } returns null
            every { isPlaying } returns false
            every { playbackState } returns Player.STATE_IDLE
            every { setMediaItem(any<MediaItem>(), any<Long>()) } answers {
                setItems += firstArg<MediaItem>() to secondArg<Long>()
            }
        }
        mockkObject(MediaControllerHelper)
        every { MediaControllerHelper.buildControllerAsync(any()) } returns Futures.immediateFuture(controller)
        every { MediaControllerHelper.releaseFuture(any()) } returns Unit

        val viewModel = mockk<TorrentDownloadsViewModel>(relaxed = true)
        every { viewModel.downloads } returns MutableStateFlow(listOf(downloadA, downloadB))
        coEvery { viewModel.getResumePositionMs(downloadA) } coAnswers { deferredA.await() }
        coEvery { viewModel.getResumePositionMs(downloadB) } returns 45_000L

        composeTestRule.setContent {
            TorrentDownloadsScreen(
                viewModel = viewModel,
                onBackClick = {},
                themeMode = PreferenceManager.THEME_DARK
            )
        }
        composeTestRule.waitForIdle()

        // Tap Play on Movie A (suspends on deferredA and morphs its Play icon to a spinner),
        // then immediately tap the remaining Play video button (Movie B)
        composeTestRule.onAllNodesWithContentDescription("Play video")[0].performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onAllNodesWithContentDescription("Play video")[0].performClick()
        composeTestRule.waitForIdle()

        // Complete deferredA AFTER Movie B already started — Movie A must NOT overwrite Movie B
        deferredA.complete(90_000L)
        composeTestRule.waitForIdle()

        assertThat(setItems).hasSize(1)
        assertThat(setItems.single().first.mediaId).isEqualTo("tt1375666")
        assertThat(setItems.single().second).isEqualTo(45_000L)
        verify(exactly = 1) { controller.prepare() }
        verify(exactly = 1) { controller.play() }
    }

    @Test
    fun resolveEffectiveDownloadState_prioritizesCheckingOverCompletedAt100Percent() {
        val hash = "cccccccccccccccccccccccccccccccccccccccc"
        val checkingDownloadAt100 = TorrentDownload(
            infoHash = hash,
            magnetUri = "magnet:?xt=urn:btih:$hash",
            title = "Checking Movie",
            state = TorrentDownloadService.STATE_CHECKING,
            progressPercent = 100,
            mediaPath = "/tmp/checking.mkv",
            castWhenReady = false,
            updatedAtMillis = 1_000L
        )
        val checkingBufferAt100 = TorrentBufferState(
            infoHash = hash,
            title = "Checking Movie",
            state = TorrentDownloadService.STATE_CHECKING,
            readyProgress = 0.05f,
            totalProgress = 1.0f,
            downloadSpeedBytes = 0L,
            numSeeds = 0,
            numPeers = 0
        )

        assertThat(resolveEffectiveDownloadState(checkingDownloadAt100, checkingBufferAt100))
            .isEqualTo(TorrentDownloadService.STATE_CHECKING)
        assertThat(resolveEffectiveDownloadState(checkingDownloadAt100, null))
            .isEqualTo(TorrentDownloadService.STATE_CHECKING)
    }
}
