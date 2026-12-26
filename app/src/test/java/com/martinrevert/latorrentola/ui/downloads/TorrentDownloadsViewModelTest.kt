package com.martinrevert.latorrentola.ui.downloads

import android.content.Context
import android.content.Intent
import androidx.media3.common.Player
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.database.TorrentDownloadDao
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.model.user.PlaybackProgress
import com.martinrevert.latorrentola.network.UserLibraryRepository
import com.martinrevert.latorrentola.rules.MainDispatcherRule
import com.martinrevert.latorrentola.service.TorrentDownloadService
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TorrentDownloadsViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val torrentDownloadDao: TorrentDownloadDao = mockk(relaxed = true)
    private val userLibraryRepository: UserLibraryRepository = mockk(relaxed = true)
    private val context: Context = mockk(relaxed = true)
    private val downloadsFlow = MutableStateFlow<List<TorrentDownload>>(emptyList())

    private lateinit var viewModel: TorrentDownloadsViewModel

    @Before
    fun setup() {
        mockkConstructor(Intent::class)
        every { anyConstructed<Intent>().setAction(any()) } returns mockk(relaxed = true)
        every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } returns mockk(relaxed = true)
        every { torrentDownloadDao.observeAll() } returns downloadsFlow
        viewModel = TorrentDownloadsViewModel(torrentDownloadDao, userLibraryRepository)
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `downloads stateFlow emits observeAll data`() = runTest {
        val testDownload = TorrentDownload(
            infoHash = "HASH123",
            magnetUri = "magnet:?xt=urn:btih:HASH123",
            title = "Inception (2010)",
            state = TorrentDownloadService.STATE_DOWNLOADING,
            progressPercent = 45,
            mediaPath = null,
            castWhenReady = false,
            updatedAtMillis = 1000L,
            numSeeds = 15,
            numPeers = 3
        )

        viewModel.downloads.test {
            assertThat(awaitItem()).isEmpty()

            downloadsFlow.value = listOf(testDownload)
            val updated = awaitItem()
            assertThat(updated).hasSize(1)
            assertThat(updated.first().infoHash).isEqualTo("HASH123")
            assertThat(updated.first().numSeeds).isEqualTo(15)
            assertThat(updated.first().numPeers).isEqualTo(3)
        }
    }

    @Test
    fun `togglePause sends ACTION_PAUSE when active`() {
        val download = TorrentDownload(
            infoHash = "HASH123",
            magnetUri = "magnet:?",
            title = "Test",
            state = TorrentDownloadService.STATE_DOWNLOADING,
            progressPercent = 50,
            mediaPath = null,
            castWhenReady = false,
            updatedAtMillis = 1000L
        )

        val actionSlot = slot<String>()
        val extraSlot = slot<String>()

        every { anyConstructed<Intent>().setAction(capture(actionSlot)) } returns mockk(relaxed = true)
        every { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_INFO_HASH, capture(extraSlot)) } returns mockk(relaxed = true)

        viewModel.togglePause(context, download)

        verify { context.startService(any()) }
        assertThat(actionSlot.captured).isEqualTo(TorrentDownloadService.ACTION_PAUSE)
        assertThat(extraSlot.captured).isEqualTo("HASH123")
    }

    @Test
    fun `togglePause sends ACTION_RESUME when paused`() {
        val download = TorrentDownload(
            infoHash = "HASH123",
            magnetUri = "magnet:?",
            title = "Test",
            state = TorrentDownloadService.STATE_PAUSED,
            progressPercent = 50,
            mediaPath = null,
            castWhenReady = false,
            updatedAtMillis = 1000L
        )

        val actionSlot = slot<String>()

        every { anyConstructed<Intent>().setAction(capture(actionSlot)) } returns mockk(relaxed = true)

        viewModel.togglePause(context, download)

        verify { context.startService(any()) }
        assertThat(actionSlot.captured).isEqualTo(TorrentDownloadService.ACTION_RESUME)
    }

    @Test
    fun `delete sends ACTION_DELETE command`() {
        val download = TorrentDownload(
            infoHash = "HASH123",
            magnetUri = "magnet:?",
            title = "Test",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = null,
            castWhenReady = false,
            updatedAtMillis = 1000L
        )

        val actionSlot = slot<String>()
        val extraSlot = slot<String>()

        every { anyConstructed<Intent>().setAction(capture(actionSlot)) } returns mockk(relaxed = true)
        every { anyConstructed<Intent>().putExtra(TorrentDownloadService.EXTRA_INFO_HASH, capture(extraSlot)) } returns mockk(relaxed = true)

        viewModel.delete(context, download)

        verify { context.startService(any()) }
        assertThat(actionSlot.captured).isEqualTo(TorrentDownloadService.ACTION_DELETE)
        assertThat(extraSlot.captured).isEqualTo("HASH123")
    }

    @Test
    fun `shouldOpenFullscreenOnTvPlay returns true when not active or stopped on TV`() {
        // Android TV - Stopped/Paused player -> opens fullscreen
        assertThat(shouldOpenFullscreenOnTvPlay(isTv = true, isActive = true, isPlaying = false)).isTrue()
        // Android TV - Playing -> pauses in-place (false)
        assertThat(shouldOpenFullscreenOnTvPlay(isTv = true, isActive = true, isPlaying = true)).isFalse()
        // Android TV - Inactive download -> opens fullscreen / starts playback
        assertThat(shouldOpenFullscreenOnTvPlay(isTv = true, isActive = false, isPlaying = false)).isTrue()
        // Mobile - Handhelds use PiP/in-place toggle
        assertThat(shouldOpenFullscreenOnTvPlay(isTv = false, isActive = true, isPlaying = false)).isFalse()
        assertThat(shouldOpenFullscreenOnTvPlay(isTv = false, isActive = true, isPlaying = true)).isFalse()
    }

    @Test
    fun `isDownloadActiveInPlayer matches infoHash, canonical episode id, movieId, and title`() {
        val episodeDownload = TorrentDownload(
            infoHash = "abc123",
            magnetUri = "magnet:?",
            title = "Breaking Bad S01E02 1080p",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = "/ep.mkv",
            castWhenReady = false,
            updatedAtMillis = 1000L,
            seriesId = 1396,
            seasonNumber = 1,
            episodeNumber = 2,
            imdbId = "tt0903747"
        )
        val movieDownload = TorrentDownload(
            infoHash = "def456",
            magnetUri = "magnet:?",
            title = "Inception (2010) 1080p",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = "/movie.mkv",
            castWhenReady = false,
            updatedAtMillis = 1000L,
            movieId = 550
        )

        assertThat(
            isDownloadActiveInPlayer(episodeDownload, activeInfoHash = "ABC123", activeMediaId = "", activeMediaTitle = "")
        ).isTrue()
        assertThat(
            isDownloadActiveInPlayer(episodeDownload, activeInfoHash = "", activeMediaId = "tt0903747_s1_e2", activeMediaTitle = "Different Display Title")
        ).isTrue()
        assertThat(
            isDownloadActiveInPlayer(movieDownload, activeInfoHash = "", activeMediaId = "550", activeMediaTitle = "Inception")
        ).isTrue()
        assertThat(
            isDownloadActiveInPlayer(movieDownload, activeInfoHash = "", activeMediaId = "tt9999999", activeMediaTitle = "Inception (2010) 1080p")
        ).isTrue()
        assertThat(
            isDownloadActiveInPlayer(movieDownload, activeInfoHash = "other", activeMediaId = "tt9999999", activeMediaTitle = "Other Movie")
        ).isFalse()
    }

    @Test
    fun `isDownloadActiveInPlayer exclusively matches activeInfoHash when non-blank even for same episode`() {
        val torrentA = TorrentDownload(
            infoHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            magnetUri = "magnet:?",
            title = "Breaking Bad S01E02 720p",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = "/ep_720p.mkv",
            castWhenReady = false,
            updatedAtMillis = 1000L,
            seriesId = 1396,
            seasonNumber = 1,
            episodeNumber = 2,
            imdbId = "tt0903747"
        )
        val torrentB = torrentA.copy(
            infoHash = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            title = "Breaking Bad S01E02 1080p",
            mediaPath = "/ep_1080p.mkv"
        )

        assertThat(
            isDownloadActiveInPlayer(
                download = torrentA,
                activeInfoHash = torrentB.infoHash,
                activeMediaId = "tt0903747_s1_e2",
                activeMediaTitle = torrentA.title
            )
        ).isFalse()

        assertThat(
            isDownloadActiveInPlayer(
                download = torrentB,
                activeInfoHash = torrentB.infoHash,
                activeMediaId = "tt0903747_s1_e2",
                activeMediaTitle = torrentB.title
            )
        ).isTrue()
    }

    @Test
    fun `isDownloadActiveInPlayer rejects mismatched 40-char hex mediaId and idle or ended states`() {
        val torrentA = TorrentDownload(
            infoHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            magnetUri = "magnet:?",
            title = "Inception (2010)",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = "/movie.mkv",
            castWhenReady = false,
            updatedAtMillis = 1000L,
            movieId = 550,
            imdbId = "tt1375666"
        )

        assertThat(
            isDownloadActiveInPlayer(
                download = torrentA,
                activeInfoHash = "",
                activeMediaId = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                activeMediaTitle = torrentA.title
            )
        ).isFalse()

        assertThat(
            isDownloadActiveInPlayer(
                download = torrentA,
                activeInfoHash = torrentA.infoHash,
                activeMediaId = "tt1375666",
                activeMediaTitle = torrentA.title,
                activePlaybackState = Player.STATE_IDLE,
                isMediaPlaying = false
            )
        ).isFalse()

        assertThat(
            isDownloadActiveInPlayer(
                download = torrentA,
                activeInfoHash = torrentA.infoHash,
                activeMediaId = "tt1375666",
                activeMediaTitle = torrentA.title,
                activePlaybackState = Player.STATE_ENDED,
                isMediaPlaying = false
            )
        ).isFalse()

        assertThat(
            isDownloadActiveInPlayer(
                download = torrentA,
                activeInfoHash = torrentA.infoHash,
                activeMediaId = "tt1375666",
                activeMediaTitle = torrentA.title,
                activePlaybackState = Player.STATE_READY,
                isMediaPlaying = false
            )
        ).isTrue()
    }

    @Test
    fun `getResumePositionMs returns saved canonical progress when in progress and zero otherwise`() = runTest {
        val movie = TorrentDownload(
            infoHash = "hashMovie",
            magnetUri = "magnet:?",
            title = "Inception (2010)",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = "/movie.mkv",
            castWhenReady = false,
            updatedAtMillis = 1000L,
            movieId = 550,
            imdbId = "tt1375666"
        )
        val episode = TorrentDownload(
            infoHash = "hashEp",
            magnetUri = "magnet:?",
            title = "Breaking Bad S01E02",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = "/ep.mkv",
            castWhenReady = false,
            updatedAtMillis = 1000L,
            seriesId = 1396,
            seasonNumber = 1,
            episodeNumber = 2,
            imdbId = "tt0903747"
        )
        val completedMovie = movie.copy(infoHash = "hashDone", imdbId = "tt0111161")
        val noImdb = movie.copy(infoHash = "hashNoImdb", imdbId = null)

        coEvery { userLibraryRepository.getPlaybackProgress("tt1375666") } returns PlaybackProgress(
            mediaId = "tt1375666",
            title = "Inception",
            positionMs = 120_000L,
            durationMs = 3_600_000L,
            isEpisode = false
        )
        coEvery { userLibraryRepository.getPlaybackProgress("tt0903747_s1_e2") } returns PlaybackProgress(
            mediaId = "tt0903747_s1_e2",
            title = "Cat's in the Bag",
            positionMs = 45_000L,
            durationMs = 2_800_000L,
            isEpisode = true
        )
        coEvery { userLibraryRepository.getPlaybackProgress("tt0111161") } returns PlaybackProgress(
            mediaId = "tt0111161",
            title = "Shawshank",
            positionMs = 98_000L,
            durationMs = 100_000L,
            isEpisode = false
        )

        assertThat(viewModel.getResumePositionMs(movie)).isEqualTo(120_000L)
        assertThat(viewModel.getResumePositionMs(episode)).isEqualTo(45_000L)
        assertThat(viewModel.getResumePositionMs(completedMovie)).isEqualTo(0L)
        assertThat(viewModel.getResumePositionMs(noImdb)).isEqualTo(0L)
    }

    @Test
    fun `getResumePositionMs falls back to title parsing when Room stores default 0 and handles Season 0 specials`() = runTest {
        val episodeWithZeros = TorrentDownload(
            infoHash = "hashEpZeros",
            magnetUri = "magnet:?",
            title = "Breaking Bad S01E02 1080p",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = "/ep.mkv",
            castWhenReady = false,
            updatedAtMillis = 1000L,
            seriesId = 0,
            seasonNumber = 0,
            episodeNumber = 0,
            imdbId = "tt0903747"
        )
        val specialExplicit = TorrentDownload(
            infoHash = "hashSpecial",
            magnetUri = "magnet:?",
            title = "Breaking Bad S00E01",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = "/s00e01.mkv",
            castWhenReady = false,
            updatedAtMillis = 1000L,
            seriesId = 0,
            seasonNumber = 0,
            episodeNumber = 1,
            imdbId = "tt0903747"
        )
        val specialWithZeros = specialExplicit.copy(
            infoHash = "hashSpecialZeros",
            episodeNumber = 0
        )

        coEvery { userLibraryRepository.getPlaybackProgress("tt0903747_s1_e2") } returns PlaybackProgress(
            mediaId = "tt0903747_s1_e2",
            title = "Cat's in the Bag",
            positionMs = 62_000L,
            durationMs = 2_800_000L,
            isEpisode = true
        )
        coEvery { userLibraryRepository.getPlaybackProgress("tt0903747_s0_e1") } returns PlaybackProgress(
            mediaId = "tt0903747_s0_e1",
            title = "Special 1",
            positionMs = 30_000L,
            durationMs = 1_200_000L,
            isEpisode = true
        )

        assertThat(viewModel.getResumePositionMs(episodeWithZeros)).isEqualTo(62_000L)
        assertThat(viewModel.getResumePositionMs(specialExplicit)).isEqualTo(30_000L)
        assertThat(viewModel.getResumePositionMs(specialWithZeros)).isEqualTo(30_000L)
    }

    @Test
    fun `isDownloadActiveInPlayer rejects underscore-delimited mismatched 40-char hex hash`() {
        val torrentA = TorrentDownload(
            infoHash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            magnetUri = "magnet:?",
            title = "Inception (2010)",
            state = TorrentDownloadService.STATE_COMPLETED,
            progressPercent = 100,
            mediaPath = "/movie.mkv",
            castWhenReady = false,
            updatedAtMillis = 1000L,
            movieId = 550,
            imdbId = "tt1375666"
        )

        assertThat(
            isDownloadActiveInPlayer(
                download = torrentA,
                activeInfoHash = "",
                activeMediaId = "torrent_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                activeMediaTitle = torrentA.title
            )
        ).isFalse()
    }
}
