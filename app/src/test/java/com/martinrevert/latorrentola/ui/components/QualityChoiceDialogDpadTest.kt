package com.martinrevert.latorrentola.ui.components

import android.app.Application
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.EZTV.EztvTorrent
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.model.torrent.TorrentHandlingMode
import com.martinrevert.latorrentola.model.torrent.TorrentRelease
import com.martinrevert.latorrentola.model.torrent.VideoQualityGroup
import com.martinrevert.latorrentola.network.NextEpisodeEvaluation
import com.martinrevert.latorrentola.network.SeriesContinuationState
import com.martinrevert.latorrentola.service.TorrentDownloadService
import com.martinrevert.latorrentola.utils.PreferenceManager
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    qualifiers = "w960dp-h540dp-television"
)
class QualityChoiceDialogDpadTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        Shadows.shadowOf(app.packageManager).apply {
            setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
            setSystemFeature("android.hardware.type.television", true)
        }
        TorrentDownloadService.updateBufferState(null)
    }

    @After
    fun tearDown() {
        TorrentDownloadService.updateBufferState(null)
    }

    private fun release(
        index: Int,
        qualityGroup: VideoQualityGroup = VideoQualityGroup.FHD_1080P
    ): TorrentRelease = TorrentRelease(
        hash = "0123456789abcdef0123456789abcdef0123450$index",
        title = "Breaking.Bad.S01E02.Release.$index",
        qualityGroup = qualityGroup,
        resolutionLabel = if (qualityGroup == VideoQualityGroup.UHD_4K) "4K" else "1080p",
        audioCodec = "AAC 5.1",
        videoCodec = "x264",
        sizeBytes = 1_500_000_000L,
        formattedSize = "1.40 GB",
        seeds = 100 - index,
        peers = 20,
        provider = "Torrentio",
        magnetUrl = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef0123450$index"
    )

    private fun downloadFor(
        release: TorrentRelease,
        state: String = TorrentDownloadService.STATE_DOWNLOADING,
        progressPercent: Int = 40
    ): TorrentDownload = TorrentDownload(
        infoHash = release.hash,
        magnetUri = release.magnetUrl.orEmpty(),
        title = release.title,
        state = state,
        progressPercent = progressPercent,
        mediaPath = null,
        castWhenReady = false,
        updatedAtMillis = 1_000L,
        numSeeds = release.seeds,
        numPeers = release.peers
    )

    private fun advanceInitialFocus() {
        composeTestRule.waitForIdle()
        composeTestRule.mainClock.advanceTimeBy(150L)
        composeTestRule.waitForIdle()
    }

    @Test
    fun initialTvFocus_landsOnFirstReleaseActionButton_whenReleasesPresent() {
        val releases = listOf(
            release(0, VideoQualityGroup.UHD_4K),
            release(1, VideoQualityGroup.FHD_1080P)
        )

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = releases,
                isLoading = false,
                error = null,
                onTorrentSelected = {},
                onDismiss = {},
                onDownloadTorrent = {},
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()

        composeTestRule.onAllNodesWithContentDescription("Play video")
            .onFirst()
            .assertIsFocused()
    }

    @Test
    fun initialTvFocus_fallsBackToCloseButton_whenLoadingOrEmpty() {
        var isLoading by mutableStateOf(true)
        var releases by mutableStateOf<List<TorrentRelease>>(emptyList())

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = releases,
                isLoading = isLoading,
                error = null,
                onTorrentSelected = {},
                onDismiss = {},
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()

        isLoading = false
        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()
    }

    @Test
    fun qualityChoiceDialog_eztvWrapper_focusesCloseWhenEmpty_andFirstCardWhenPopulated() {
        var eztvReleases by mutableStateOf<List<EztvTorrent>>(emptyList())

        composeTestRule.setContent {
            QualityChoiceDialog(
                onQualitySelected = {},
                onDismiss = {},
                releases = eztvReleases,
                isLoading = false,
                error = null,
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()

        eztvReleases = listOf(
            EztvTorrent(
                title = "Breaking.Bad.S01E02.1080p.WEB-DL",
                hash = "abcdefabcdefabcdefabcdefabcdefabcdefabcd",
                magnetUrl = "magnet:?xt=urn:btih:abcdefabcdefabcdefabcdefabcdefabcdefabcd",
                seeds = 42,
                peers = 8
            )
        )
        advanceInitialFocus()
        composeTestRule.onAllNodesWithContentDescription("Play video")
            .onFirst()
            .assertIsFocused()
    }

    @Test
    fun dpadRightAndLeft_movesFocusAcrossPlayDownloadDeleteButtons() {
        val r0 = release(0, VideoQualityGroup.UHD_4K)
        val d0 = downloadFor(r0, state = TorrentDownloadService.STATE_DOWNLOADING, progressPercent = 40)

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = listOf(r0),
                isLoading = false,
                error = null,
                onTorrentSelected = {},
                onDismiss = {},
                allDownloads = listOf(d0),
                onDownloadTorrent = {},
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsFocused()

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Pause torrent download").assertIsFocused()

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertIsFocused()

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Pause torrent download").assertIsFocused()

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsFocused()
    }

    @Test
    fun dpadDownFromClose_entersLazyColumn_beforeAnyListItemFocused() {
        var releases by mutableStateOf<List<TorrentRelease>>(emptyList())

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = releases,
                isLoading = false,
                error = null,
                onTorrentSelected = {},
                onDismiss = {},
                onDownloadTorrent = {},
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()

        // Advance just 1 frame (< 50ms) so LazyColumn lays out release(0) while Close still holds focus.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.runOnIdle {
            releases = listOf(release(0, VideoQualityGroup.FHD_1080P))
        }
        composeTestRule.mainClock.advanceTimeBy(16L)
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()

        composeTestRule.mainClock.autoAdvance = true
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
        composeTestRule.waitForIdle()

        composeTestRule.onNode(isFocused())
            .assert(
                hasContentDescription("Play video") or hasContentDescription("Download torrent")
            )
            .assertHasClickAction()

        // Pressing Up from the first card returns focus cleanly to Close.
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionUp) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()
    }

    @Test
    fun dpadDownAndUp_traversesAcrossMultipleGroupsAndViewport_andCloseDownAfterScrollingOffScreen() {
        val releases = listOf(
            release(0, VideoQualityGroup.UHD_4K),
            release(1, VideoQualityGroup.UHD_4K),
            release(2, VideoQualityGroup.FHD_1080P),
            release(3, VideoQualityGroup.FHD_1080P),
            release(4, VideoQualityGroup.FHD_1080P),
            release(5, VideoQualityGroup.FHD_1080P),
            release(6, VideoQualityGroup.FHD_1080P),
            release(7, VideoQualityGroup.FHD_1080P)
        )
        var selectedRelease: TorrentRelease? = null

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = releases,
                isLoading = false,
                error = null,
                onTorrentSelected = { selectedRelease = it },
                onDismiss = {},
                onDownloadTorrent = {},
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()

        // Traverse down across both quality groups (4K -> 1080p) past the viewport to the last card.
        repeat(10) {
            composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
            composeTestRule.waitForIdle()
            composeTestRule.onNode(isFocused()).assert(hasContentDescription("Play video"))
        }

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionCenter) }
        composeTestRule.waitForIdle()
        assertThat(selectedRelease?.hash).isEqualTo(releases.last().hash)

        // Confirm item 0 is scrolled off-screen (disposed by LazyColumn).
        assertThat(
            composeTestRule.onAllNodesWithText(releases.first().title).fetchSemanticsNodes()
        ).isEmpty()

        // Focus Close while item 0 is off-screen, then press Down to enter LazyColumn without throwing.
        composeTestRule.onNodeWithContentDescription("Close")
            .performSemanticsAction(SemanticsActions.RequestFocus)
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(isFocused())
            .assert(hasContentDescription("Play video"))
            .assertHasClickAction()

        // Navigate back up to the top card and up to Close.
        repeat(10) {
            composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionUp) }
            composeTestRule.waitForIdle()
        }
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()
    }

    @Test
    fun dpadCenterAndEnter_triggerPlayAndDownloadCallbacks() {
        val r0 = release(0, VideoQualityGroup.FHD_1080P)
        val selected = mutableListOf<TorrentRelease>()
        val downloaded = mutableListOf<TorrentRelease>()

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = listOf(r0),
                isLoading = false,
                error = null,
                onTorrentSelected = { selected += it },
                onDismiss = {},
                onDownloadTorrent = { downloaded += it },
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsFocused()
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionCenter) }
        composeTestRule.waitForIdle()
        assertThat(selected).containsExactly(r0)

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Download torrent").assertIsFocused()
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.Enter) }
        composeTestRule.waitForIdle()
        assertThat(downloaded).containsExactly(r0)
    }

    @Test
    fun outerContainerAndScrim_neverTrapFocusAtBoundaries() {
        val r0 = release(0, VideoQualityGroup.FHD_1080P)

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = listOf(r0),
                isLoading = false,
                error = null,
                onTorrentSelected = {},
                onDismiss = {},
                onDownloadTorrent = {},
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()

        // Left from first button should stay on a valid interactive button.
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionLeft) }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(isFocused()).assertHasClickAction()
            .assert(hasContentDescription("Play video"))

        // Right past last button should stay on a valid interactive button (Download or Close), never outer container/scrim.
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(isFocused()).assertHasClickAction()
            .assert(hasContentDescription("Download torrent") or hasContentDescription("Close"))

        // Down from boundary should never jump into an unlabeled outer TvSurface or scrim.
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(isFocused()).assertHasClickAction()
            .assert(
                hasContentDescription("Play video") or
                    hasContentDescription("Download torrent") or
                    hasContentDescription("Close")
            )
    }

    @Test
    fun externalClientMode_withNullOnDownloadTorrent_keepsFocusableButtonPerCard() {
        val r0 = release(0, VideoQualityGroup.FHD_1080P)
        val selected = mutableListOf<TorrentRelease>()

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = listOf(r0),
                isLoading = false,
                error = null,
                onTorrentSelected = { selected += it },
                onDismiss = {},
                torrentHandlingMode = TorrentHandlingMode.EXTERNAL_CLIENT,
                onDownloadTorrent = null,
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Download torrent").assertIsFocused()

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionCenter) }
        composeTestRule.waitForIdle()
        assertThat(selected).containsExactly(r0)
    }

    @Test
    fun asyncDeletion_removingDeleteButton_preservesValidFocusInsideDialog() {
        val r0 = release(0, VideoQualityGroup.FHD_1080P)
        val r1 = release(1, VideoQualityGroup.FHD_1080P)
        var downloads by mutableStateOf(listOf(downloadFor(r0, state = TorrentDownloadService.STATE_DOWNLOADING)))
        var deleteRequestedFor: TorrentRelease? = null

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = listOf(r0, r1),
                isLoading = false,
                error = null,
                onTorrentSelected = {},
                onDismiss = {},
                allDownloads = downloads,
                onDownloadTorrent = {},
                onDeleteTorrent = { deleteRequestedFor = it },
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()
        // Move focus onto the Delete button of card 0.
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertIsFocused()

        // Open DeleteTorrentDownloadsDialog and confirm deletion.
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionCenter) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("Delete torrent downloads?").assertExists()

        advanceInitialFocus()
        composeTestRule.onNodeWithText("Delete").performSemanticsAction(SemanticsActions.OnClick)
        composeTestRule.waitForIdle()
        assertThat(deleteRequestedFor).isEqualTo(r0)

        // Simulate asynchronous Room update removing the download row and Delete button.
        downloads = emptyList()
        advanceInitialFocus()

        assertThat(
            composeTestRule.onAllNodesWithContentDescription("Delete torrent download").fetchSemanticsNodes()
        ).isEmpty()
        composeTestRule.onNode(isFocused()).assertExists().assertHasClickAction()
    }

    @Test
    fun dpadDownFromClose_whenReleasesPresentButLoadingOrError_doesNotThrowAndKeepsFocusValid() {
        val r0 = release(0, VideoQualityGroup.FHD_1080P)
        var isLoading by mutableStateOf(true)
        var errorMessage by mutableStateOf<String?>(null)

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = listOf(r0),
                isLoading = isLoading,
                error = errorMessage,
                onTorrentSelected = {},
                onDismiss = {},
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        // Case 1: releases non-empty AND isLoading = true
        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused().assertHasClickAction()

        // Case 2: releases non-empty AND error non-blank
        isLoading = false
        errorMessage = "Network error"
        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused().assertHasClickAction()
    }

    @Test
    fun dpadUpToCloseAndBackDown_reentersLazyColumnFocusGroupCleanly() {
        val r0 = release(0, VideoQualityGroup.FHD_1080P)
        val selected = mutableListOf<TorrentRelease>()
        val downloaded = mutableListOf<TorrentRelease>()

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = listOf(r0),
                isLoading = false,
                error = null,
                onTorrentSelected = { selected += it },
                onDismiss = {},
                onDownloadTorrent = { downloaded += it },
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Play video").assertIsFocused()

        // Move right to Download button, press Up to Close, then press Down back into LazyColumn focus group
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Download torrent").assertIsFocused()

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionUp) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionDown) }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(isFocused())
            .assert(hasContentDescription("Play video") or hasContentDescription("Download torrent"))
            .assertHasClickAction()

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionCenter) }
        composeTestRule.waitForIdle()
        assertThat(selected.size + downloaded.size).isEqualTo(1)
    }

    @Test
    fun evaluationUpdate_whileDeleteDialogOpen_doesNotStealFocusFromDeleteDialog() {
        val r0 = release(0, VideoQualityGroup.FHD_1080P)
        val d0 = downloadFor(r0, state = TorrentDownloadService.STATE_DOWNLOADING)
        var evaluation by mutableStateOf<NextEpisodeEvaluation?>(
            NextEpisodeEvaluation(
                state = SeriesContinuationState.NEXT_EPISODE_READY,
                seriesId = 1396,
                seriesName = "Breaking Bad",
                nextSeasonNumber = 1,
                nextEpisodeNumber = 2,
                nextEpisodeName = "Cat's in the Bag..."
            )
        )

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 1,
                episodeNumber = 2,
                episodeName = "Cat's in the Bag...",
                releases = listOf(r0),
                isLoading = false,
                error = null,
                evaluation = evaluation,
                onTorrentSelected = {},
                onDismiss = {},
                allDownloads = listOf(d0),
                onDownloadTorrent = {},
                onDeleteTorrent = {},
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()
        // Move focus to Delete button and open DeleteTorrentDownloadsDialog
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionRight) }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithContentDescription("Delete torrent download").assertIsFocused()

        composeTestRule.onNode(isFocused()).performKeyInput { pressKey(Key.DirectionCenter) }
        advanceInitialFocus()
        composeTestRule.onNodeWithText("Delete torrent downloads?").assertExists()

        // Mutate evaluation while delete dialog is open
        evaluation = evaluation?.copy(nextEpisodeName = "Updated Episode Title")
        advanceInitialFocus()

        // Focus must NOT have jumped back to Play video on the underlying dialog
        composeTestRule.onNode(isFocused())
            .assert(hasContentDescription("Play video").not())
            .assert(hasContentDescription("Close").not())
    }

    @Test
    fun statusOnlyContinuationDialog_usesOnlyHeaderCloseButton_andFocusesItOnTv() {
        val endedEvaluation = NextEpisodeEvaluation(
            seriesId = 1396,
            seriesName = "Breaking Bad",
            state = SeriesContinuationState.SERIES_ENDED,
            nextSeasonNumber = 5,
            nextEpisodeNumber = 16,
            nextEpisodeName = "Felina"
        )

        composeTestRule.setContent {
            NextEpisodeTorrentDialog(
                seriesName = "Breaking Bad",
                seasonNumber = 5,
                episodeNumber = 16,
                episodeName = "Felina",
                releases = emptyList(),
                isLoading = false,
                error = null,
                onTorrentSelected = {},
                onDismiss = {},
                evaluation = endedEvaluation,
                themeMode = PreferenceManager.THEME_DARK
            )
        }

        advanceInitialFocus()
        composeTestRule.onNodeWithContentDescription("Close").assertIsFocused()
        composeTestRule.onNodeWithText("Got it").assertDoesNotExist()
        composeTestRule.onNodeWithText("Close").assertDoesNotExist()
    }
}
