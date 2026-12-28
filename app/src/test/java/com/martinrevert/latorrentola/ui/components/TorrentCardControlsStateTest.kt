package com.martinrevert.latorrentola.ui.components

import android.app.Application
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.model.torrent.TorrentHandlingMode
import com.martinrevert.latorrentola.model.torrent.TorrentRelease
import com.martinrevert.latorrentola.model.torrent.VideoQualityGroup
import com.martinrevert.latorrentola.service.TorrentBufferState
import com.martinrevert.latorrentola.service.TorrentDownloadService
import com.martinrevert.latorrentola.ui.player.LocalPlayerActivity
import com.martinrevert.latorrentola.utils.PreferenceManager
import com.martinrevert.latorrentola.utils.TorrentCardActionHandler
import io.mockk.every
import io.mockk.mockk
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-port")
class TorrentCardControlsStateTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        setTvMode(false)
        TorrentDownloadService.updateBufferState(null)
        TorrentCardActionHandler.resetDebounceForTesting()
        val downloadDir = File(app.filesDir, "torrent_downloads").apply { mkdirs() }
        ShadowStatFs.registerStats(app.filesDir.absolutePath, 10_000_000, 10_000_000, 10_000_000)
        ShadowStatFs.registerStats(downloadDir.absolutePath, 10_000_000, 10_000_000, 10_000_000)
    }

    @After
    fun tearDown() {
        setTvMode(false)
        TorrentDownloadService.updateBufferState(null)
        TorrentCardActionHandler.resetDebounceForTesting()
        ShadowStatFs.reset()
    }

    private fun setTvMode(enabled: Boolean) {
        Shadows.shadowOf(app.packageManager).apply {
            setSystemFeature(PackageManager.FEATURE_LEANBACK, enabled)
            setSystemFeature("android.hardware.type.television", enabled)
        }
    }

    private fun release(
        hash: String = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        title: String = "Breaking.Bad.S01E02.1080p.WEB-DL",
        seeds: Int = 24,
        peers: Int = 6
    ) = TorrentRelease(
        hash = hash,
        title = title,
        qualityGroup = VideoQualityGroup.FHD_1080P,
        resolutionLabel = "1080p",
        audioCodec = "AAC 5.1",
        videoCodec = "x264",
        sizeBytes = 1_200_000_000L,
        formattedSize = "1.12 GB",
        seeds = seeds,
        peers = peers,
        provider = "Torrentio",
        magnetUrl = "magnet:?xt=urn:btih:$hash"
    )

    private fun download(
        hash: String = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        title: String = "Breaking.Bad.S01E02.1080p.WEB-DL",
        state: String = TorrentDownloadService.STATE_DOWNLOADING,
        progressPercent: Int = 45,
        seeds: Int = 12,
        peers: Int = 4
    ) = TorrentDownload(
        infoHash = hash,
        magnetUri = "magnet:?xt=urn:btih:$hash",
        title = title,
        state = state,
        progressPercent = progressPercent,
        mediaPath = if (state == TorrentDownloadService.STATE_COMPLETED) "/tmp/$hash.mkv" else null,
        castWhenReady = false,
        updatedAtMillis = 1_000L,
        seriesId = 1396,
        seasonNumber = 1,
        episodeNumber = 2,
        imdbId = "tt0903747",
        numSeeds = seeds,
        numPeers = peers
    )

    private class FakeMediaControllerFixture {
        private val listeners = mutableListOf<Player.Listener>()
        var currentItem: MediaItem? = null
        var playing: Boolean = false
        var state: Int = Player.STATE_IDLE

        val controller: MediaController = mockk<MediaController>(relaxed = true).apply {
            every { currentMediaItem } answers { currentItem }
            every { isPlaying } answers { playing }
            every { playbackState } answers { state }
            every { addListener(any()) } answers {
                listeners += firstArg<Player.Listener>()
            }
            every { removeListener(any()) } answers {
                listeners -= firstArg<Player.Listener>()
            }
            every { stop() } answers {
                playing = false
                state = Player.STATE_IDLE
                listeners.toList().forEach {
                    it.onIsPlayingChanged(false)
                    it.onPlaybackStateChanged(Player.STATE_IDLE)
                }
            }
            every { clearMediaItems() } answers {
                currentItem = null
                playing = false
                state = Player.STATE_IDLE
                listeners.toList().forEach {
                    it.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                    it.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
                }
            }
        }

        fun updatePlayback(
            infoHash: String?,
            mediaId: String = "tt0903747_s1_e2",
            isPlaying: Boolean,
            playbackState: Int
        ) {
            currentItem = infoHash?.let { hash ->
                val extras = Bundle().apply {
                    putString(LocalPlayerActivity.EXTRA_INFO_HASH, hash)
                }
                MediaItem.Builder()
                    .setMediaId(mediaId)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle("Breaking Bad S01E02")
                            .setExtras(extras)
                            .build()
                    )
                    .build()
            }
            playing = isPlaying
            state = playbackState
            listeners.toList().forEach {
                it.onMediaItemTransition(currentItem, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
                it.onPlaybackStateChanged(playbackState)
                it.onIsPlayingChanged(isPlaying)
                it.onTimelineChanged(Timeline.EMPTY, Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
            }
        }
    }

    @Test
    fun cardStates_mobile_renderExpectedButtonsAndStatusRowsAcrossAllLifecycleStates() {
        runCardStatesVerification(tvMode = false)
    }

    @Test
    fun cardStates_tv_renderExpectedButtonsAndStatusRowsAcrossAllLifecycleStates() {
        runCardStatesVerification(tvMode = true)
    }

    private fun runCardStatesVerification(tvMode: Boolean) {
        val hash = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val rel = release(hash = hash)
        val fixture = FakeMediaControllerFixture()

        var currentDownload by mutableStateOf<TorrentDownload?>(null)
        var currentBuffer by mutableStateOf<TorrentBufferState?>(null)
        var isCasting by mutableStateOf(false)
        var activeRouteName by mutableStateOf("")
        var handlingMode by mutableStateOf(TorrentHandlingMode.LOCAL_PLAYBACK)

        setTvMode(tvMode)
        composeTestRule.setContent {
            TorrentReleaseShimmerCard(
                release = rel,
                isDownloaded = false,
                download = currentDownload,
                mediaController = fixture.controller,
                activeBuffer = currentBuffer,
                isCasting = isCasting,
                activeRouteName = activeRouteName,
                torrentHandlingMode = handlingMode,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {},
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        // 1. Idle (no local state)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Download torrent").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertDoesNotExist()
        composeTestRule.onAllNodesWithText("Player:", substring = true).assertCountEquals(0)

        // 2. Buffering
        currentDownload = download(hash, state = TorrentDownloadService.STATE_BUFFERING, progressPercent = 15, seeds = 10, peers = 3)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Waiting to be ready (preparing buffer)").assertIsDisplayed()
        composeTestRule.onNodeWithText("Torrent: Downloading (15%) · Seeds: 10 | Peers: 3").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Pause torrent download").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertIsDisplayed()

        // 3. Downloading (>= 10% -> Player: Not playing)
        currentDownload = download(hash, state = TorrentDownloadService.STATE_DOWNLOADING, progressPercent = 45, seeds = 12, peers = 4)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Not playing").assertIsDisplayed()
        composeTestRule.onNodeWithText("Torrent: Downloading (45%) · Seeds: 12 | Peers: 4").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Pause torrent download").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertIsDisplayed()

        // 4. Paused transfer
        currentDownload = download(hash, state = TorrentDownloadService.STATE_PAUSED, progressPercent = 35, seeds = 8, peers = 2)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Not playing").assertIsDisplayed()
        composeTestRule.onNodeWithText("Torrent: Paused by user (35%) · Seeds: 8 | Peers: 2").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Resume torrent download").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertIsDisplayed()

        // 5. Failed transfer
        currentDownload = download(hash, state = TorrentDownloadService.STATE_FAILED, progressPercent = 20, seeds = 0, peers = 0)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Not playing").assertIsDisplayed()
        composeTestRule.onNodeWithText("Torrent: Download error").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Resume torrent download").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertIsDisplayed()

        // 6a. Ready + STALLED (0 seeds, 0 peers, 0 speed)
        currentDownload = download(hash, state = TorrentDownloadService.STATE_READY, progressPercent = 25, seeds = 0, peers = 0)
        currentBuffer = null
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Ready to play").assertIsDisplayed()
        composeTestRule.onNodeWithText("Torrent: No parts available (0 seeds, 0 peers)").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Pause torrent download").assertIsDisplayed()

        // 6b. Ready + actively downloading (positive seeds & speed)
        currentDownload = download(hash, state = TorrentDownloadService.STATE_READY, progressPercent = 30, seeds = 15, peers = 5)
        currentBuffer = TorrentBufferState(
            infoHash = hash,
            title = rel.title,
            state = TorrentDownloadService.STATE_READY,
            readyProgress = 1.0f,
            totalProgress = 0.30f,
            downloadSpeedBytes = 1_500_000L,
            numSeeds = 15,
            numPeers = 5
        )
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Ready to play").assertIsDisplayed()
        composeTestRule.onNodeWithText("Torrent: Downloading (30%) · Seeds: 15 | Peers: 5").assertIsDisplayed()

        // 7. Playing locally
        composeTestRule.runOnIdle {
            fixture.updatePlayback(infoHash = hash, isPlaying = true, playbackState = Player.STATE_READY)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Playing locally").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Pause video playback").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Play video").assertDoesNotExist()

        // 8a. Paused in player (STATE_READY, isPlaying = false)
        composeTestRule.runOnIdle {
            fixture.updatePlayback(infoHash = hash, isPlaying = false, playbackState = Player.STATE_READY)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Playback paused").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsDisplayed()

        // 8b. Leftover mediaItem in STATE_IDLE clears active player association
        composeTestRule.runOnIdle {
            fixture.updatePlayback(infoHash = hash, isPlaying = false, playbackState = Player.STATE_IDLE)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Ready to play").assertIsDisplayed()
        composeTestRule.onAllNodesWithText("Player: Playback paused").assertCountEquals(0)

        // 9. Casting (active + casting -> "Casting on Living Room TV")
        isCasting = true
        activeRouteName = "Living Room TV"
        composeTestRule.runOnIdle {
            fixture.updatePlayback(infoHash = hash, isPlaying = true, playbackState = Player.STATE_READY)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Casting on Living Room TV").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Pause video playback").assertIsDisplayed()

        // Casting + paused -> shows Cast video action button
        composeTestRule.runOnIdle {
            fixture.updatePlayback(infoHash = hash, isPlaying = false, playbackState = Player.STATE_READY)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Casting on Living Room TV").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Cast video").assertIsDisplayed()

        // 10. Completed (0 seeds/0 peers must remain COMPLETED, never STALLED, and Download button hidden)
        isCasting = false
        activeRouteName = ""
        currentBuffer = null
        currentDownload = download(hash, state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100, seeds = 0, peers = 0)
        composeTestRule.runOnIdle {
            fixture.updatePlayback(infoHash = null, isPlaying = false, playbackState = Player.STATE_IDLE)
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Player: Ready to play").assertIsDisplayed()
        composeTestRule.onNodeWithText("Torrent: Download completed · Seeds: 0 | Peers: 0").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Download torrent").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("Pause torrent download").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("Resume torrent download").assertDoesNotExist()

        // 11. EXTERNAL_CLIENT without local state hides Play & Delete, keeps Download
        currentDownload = null
        handlingMode = TorrentHandlingMode.EXTERNAL_CLIENT
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Play video").assertDoesNotExist()
        composeTestRule.onNodeWithContentDescription("Download torrent").assertIsDisplayed()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertDoesNotExist()
    }

    @Test
    fun switchingPlaybackFromTorrentAToTorrentB_mobile_clearsTorrentAPlayingState() {
        runSwitchingPlaybackVerification(tvMode = false)
    }

    @Test
    fun switchingPlaybackFromTorrentAToTorrentB_tv_clearsTorrentAPlayingState() {
        runSwitchingPlaybackVerification(tvMode = true)
    }

    private fun runSwitchingPlaybackVerification(tvMode: Boolean) {
        val hashA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val hashB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val releaseA = release(hash = hashA, title = "Breaking.Bad.S01E02.720p")
        val releaseB = release(hash = hashB, title = "Breaking.Bad.S01E02.1080p")
        val downloadA = download(hash = hashA, title = releaseA.title, state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100)
        val downloadB = download(hash = hashB, title = releaseB.title, state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100)
        val fixture = FakeMediaControllerFixture()

        setTvMode(tvMode)
        fixture.updatePlayback(
            infoHash = hashA,
            mediaId = "tt0903747_s1_e2",
            isPlaying = true,
            playbackState = Player.STATE_READY
        )

        composeTestRule.setContent {
            Column {
                TorrentReleaseShimmerCard(
                    release = releaseA,
                    isDownloaded = true,
                    download = downloadA,
                    mediaController = fixture.controller,
                    activeBuffer = null,
                    onPlayClick = {},
                    onDownloadClick = {},
                    onDeleteClick = {},
                    themeMode = PreferenceManager.THEME_DARK
                )
                TorrentReleaseShimmerCard(
                    release = releaseB,
                    isDownloaded = true,
                    download = downloadB,
                    mediaController = fixture.controller,
                    activeBuffer = null,
                    onPlayClick = {},
                    onDownloadClick = {},
                    onDeleteClick = {},
                    themeMode = PreferenceManager.THEME_DARK
                )
            }
        }

        // Initially Torrent A is playing and Torrent B is Ready to play.
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithText("Player: Playing locally").assertCountEquals(1)
        composeTestRule.onAllNodesWithText("Player: Ready to play").assertCountEquals(1)
        composeTestRule.onAllNodesWithContentDescription("Pause video playback").assertCountEquals(1)
        composeTestRule.onAllNodesWithContentDescription("Play video").assertCountEquals(1)

        // Switch active playback to Torrent B (same canonical episode mediaId, different infoHash).
        composeTestRule.runOnIdle {
            fixture.updatePlayback(
                infoHash = hashB,
                mediaId = "tt0903747_s1_e2",
                isPlaying = true,
                playbackState = Player.STATE_READY
            )
        }
        composeTestRule.waitForIdle()

        // Only 1 card (Torrent B) may display Playing locally + Pause video playback; Torrent A reverted to Ready.
        composeTestRule.onAllNodesWithText("Player: Playing locally").assertCountEquals(1)
        composeTestRule.onAllNodesWithText("Player: Ready to play").assertCountEquals(1)
        composeTestRule.onAllNodesWithContentDescription("Pause video playback").assertCountEquals(1)
        composeTestRule.onAllNodesWithContentDescription("Play video").assertCountEquals(1)

        // Verify Torrent A's resolved visual state is strictly inactive.
        val stateA = TorrentCardActionHandler.resolveVisualState(
            releaseHash = hashA,
            download = downloadA,
            activeBuffer = null,
            mediaController = fixture.controller
        )
        val stateB = TorrentCardActionHandler.resolveVisualState(
            releaseHash = hashB,
            download = downloadB,
            activeBuffer = null,
            mediaController = fixture.controller
        )
        assertThat(stateA.isCurrentPlayerItem).isFalse()
        assertThat(stateA.isPlaying).isFalse()
        assertThat(stateB.isCurrentPlayerItem).isTrue()
        assertThat(stateB.isPlaying).isTrue()

        // Clearing MediaController removes active state from both cards.
        composeTestRule.runOnIdle {
            fixture.controller.clearMediaItems()
        }
        composeTestRule.waitForIdle()
        composeTestRule.onAllNodesWithText("Player: Playing locally").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Player: Ready to play").assertCountEquals(2)
        composeTestRule.onAllNodesWithContentDescription("Pause video playback").assertCountEquals(0)
        composeTestRule.onAllNodesWithContentDescription("Play video").assertCountEquals(2)
    }

    @Test
    fun actionHandlers_separateAutoOpenPlayerFalseForDownload_andTrueForPlay() {
        val hash = "cccccccccccccccccccccccccccccccccccccccc"
        val rel = release(hash = hash)
        var clickCount = 0

        composeTestRule.setContent {
            TorrentActionButtonsRow(
                isTv = false,
                isExternalMode = false,
                hasLocalState = false,
                isCurrentPlayerItem = false,
                isPlaying = false,
                isCasting = false,
                isPlayable = false,
                isCompleted = false,
                isDownloading = false,
                isPausedOrFailed = false,
                canDelete = false,
                onPlayClick = {
                    clickCount++
                    TorrentCardActionHandler.performVideoPlayAction(
                        context = app,
                        releaseHash = rel.hash,
                        releaseTitle = rel.title,
                        releaseMagnetUri = rel.magnetUrl.orEmpty(),
                        releaseSizeBytes = 1_000L,
                        download = null,
                        activeBuffer = null,
                        mediaController = null,
                        torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
                    )
                },
                onDownloadClick = {
                    clickCount++
                    TorrentCardActionHandler.performTorrentDownloadAction(
                        context = app,
                        releaseHash = rel.hash,
                        releaseTitle = rel.title,
                        releaseMagnetUri = rel.magnetUrl.orEmpty(),
                        releaseSizeBytes = 1_000L,
                        download = null,
                        activeBuffer = null,
                        mediaController = null,
                        torrentHandlingMode = TorrentHandlingMode.LOCAL_PLAYBACK
                    )
                },
                onDeleteClick = {}
            )
        }

        // Click Download button -> EXTRA_AUTO_OPEN_PLAYER = false
        composeTestRule.onNodeWithContentDescription("Download torrent").performClick()
        composeTestRule.waitForIdle()
        val downloadIntent = Shadows.shadowOf(app).nextStartedService
        assertThat(downloadIntent).isNotNull()
        assertThat(downloadIntent.action).isEqualTo(TorrentDownloadService.ACTION_DOWNLOAD)
        assertThat(downloadIntent.getBooleanExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, true)).isFalse()

        // Reset debounce and click Play button -> EXTRA_AUTO_OPEN_PLAYER = true
        TorrentCardActionHandler.resetDebounceForTesting()
        composeTestRule.onNodeWithContentDescription("Play video").performClick()
        composeTestRule.waitForIdle()
        val playIntent = Shadows.shadowOf(app).nextStartedService
        assertThat(playIntent).isNotNull()
        assertThat(playIntent.action).isEqualTo(TorrentDownloadService.ACTION_DOWNLOAD)
        assertThat(playIntent.getBooleanExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, false)).isTrue()
        assertThat(clickCount).isEqualTo(2)
    }

    @Test
    fun actionButtons_disablePlayAndDownloadWhileChecking_butKeepDeleteEnabled() {
        var playClicks = 0
        var downloadClicks = 0
        var deleteClicks = 0

        composeTestRule.setContent {
            TorrentActionButtonsRow(
                isTv = false,
                isExternalMode = false,
                hasLocalState = true,
                isCurrentPlayerItem = false,
                isPlaying = false,
                isCasting = false,
                isPlayable = false,
                isCompleted = false,
                isDownloading = false,
                isPausedOrFailed = false,
                canDelete = true,
                isChecking = true,
                onPlayClick = { playClicks++ },
                onDownloadClick = { downloadClicks++ },
                onDeleteClick = { deleteClicks++ }
            )
        }

        composeTestRule.onNodeWithContentDescription("Play video").assertIsNotEnabled().performClick()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertIsEnabled().performClick()
        composeTestRule.waitForIdle()

        assertThat(playClicks).isEqualTo(0)
        assertThat(downloadClicks).isEqualTo(0)
        assertThat(deleteClicks).isEqualTo(1)
    }

    @Test
    fun actionButtons_tvFocusRequesterTargetsDeleteWhileChecking() {
        composeTestRule.setContent {
            val focusRequester = remember { FocusRequester() }
            LaunchedEffect(Unit) {
                focusRequester.requestFocus()
            }
            TorrentActionButtonsRow(
                isTv = true,
                isExternalMode = false,
                hasLocalState = true,
                isCurrentPlayerItem = false,
                isPlaying = false,
                isCasting = false,
                isPlayable = false,
                isCompleted = false,
                isDownloading = false,
                isPausedOrFailed = false,
                canDelete = true,
                isChecking = true,
                firstActionFocusRequester = focusRequester,
                onPlayClick = {},
                onDownloadClick = {},
                onDeleteClick = {}
            )
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertIsFocused()
    }
}
