package com.martinrevert.latorrentola.utils

import android.content.Context
import android.content.Intent
import android.os.StatFs
import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.torrent.TorrentHandlingMode
import com.martinrevert.latorrentola.service.TorrentBufferState
import com.martinrevert.latorrentola.service.TorrentDownloadService
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import io.mockk.verify
import org.junit.Test
import java.io.File

class TorrentLaunchHelperTest {

    @Test
    fun `MIN_REQUIRED_STORAGE_BYTES should be 1 GB`() {
        assertThat(TorrentLaunchHelper.MIN_REQUIRED_STORAGE_BYTES).isEqualTo(1_000_000_000L)
    }

    @Test
    fun `buildMagnetUri should format valid BTIH magnet link`() {
        val hash = "abc123def456"
        val title = "Inception (2010)"
        val uri = TorrentLaunchHelper.buildMagnetUri(hash, title)

        assertThat(uri).startsWith("magnet:?xt=urn:btih:abc123def456")
        assertThat(uri).contains("dn=Inception")
        assertThat(uri).contains("tr=udp://tracker.opentrackr.org:1337/announce")
    }

    @Test
    fun `ensureTrackers should append live trackers to bare magnet`() {
        val bareMagnet = "magnet:?xt=urn:btih:abc123def456&dn=Test"
        val augmented = TorrentLaunchHelper.ensureTrackers(bareMagnet)

        assertThat(augmented).startsWith("magnet:?xt=urn:btih:abc123def456&dn=Test")
        assertThat(augmented).contains("tr=udp://tracker.opentrackr.org:1337/announce")
        assertThat(augmented).contains("tr=udp://open.stealth.si:80/announce")
    }

    @Test
    fun `launch should return InsufficientStorage when free disk space is less than 1 GB`() {
        val context = mockk<Context>()
        val filesDir = mockk<File>()
        every { context.filesDir } returns filesDir
        every { filesDir.absolutePath } returns "/mock/files/dir"

        mockkConstructor(StatFs::class)
        every { anyConstructed<StatFs>().availableBytes } returns 500_000_000L // 500 MB < 1 GB

        val result = TorrentLaunchHelper.launch(
            context = context,
            mode = TorrentHandlingMode.LOCAL_PLAYBACK,
            magnetUri = "magnet:?xt=urn:btih:123",
            title = "Test Movie"
        )

        assertThat(result).isInstanceOf(TorrentLaunchResult.InsufficientStorage::class.java)
        val storageResult = result as TorrentLaunchResult.InsufficientStorage
        assertThat(storageResult.availableBytes).isEqualTo(500_000_000L)
        assertThat(storageResult.requiredBytes).isEqualTo(1_000_000_000L)
    }

    @Test
    fun `launch should require video size if video size exceeds 1 GB`() {
        val context = mockk<Context>()
        val filesDir = mockk<File>()
        every { context.filesDir } returns filesDir
        every { filesDir.absolutePath } returns "/mock/files/dir"

        mockkConstructor(StatFs::class)
        every { anyConstructed<StatFs>().availableBytes } returns 1_500_000_000L // 1.5 GB

        val videoSizeBytes = 2_500_000_000L // 2.5 GB

        val result = TorrentLaunchHelper.launch(
            context = context,
            mode = TorrentHandlingMode.LOCAL_PLAYBACK,
            magnetUri = "magnet:?xt=urn:btih:123",
            title = "Large Movie",
            requiredSizeBytes = videoSizeBytes
        )

        assertThat(result).isInstanceOf(TorrentLaunchResult.InsufficientStorage::class.java)
        val storageResult = result as TorrentLaunchResult.InsufficientStorage
        assertThat(storageResult.availableBytes).isEqualTo(1_500_000_000L)
        assertThat(storageResult.requiredBytes).isEqualTo(2_500_000_000L)
    }

    @Test
    fun `launch with legacy CHROMECAST mode should route to downloadLocally`() {
        val context = mockk<Context>()
        val filesDir = mockk<File>()
        every { context.filesDir } returns filesDir
        every { filesDir.absolutePath } returns "/mock/files/dir"
        every { context.startService(any()) } returns null

        mockkConstructor(StatFs::class)
        every { anyConstructed<StatFs>().availableBytes } returns 2_000_000_000L

        @Suppress("DEPRECATION")
        val result = TorrentLaunchHelper.launch(
            context = context,
            mode = TorrentHandlingMode.CHROMECAST,
            magnetUri = "magnet:?xt=urn:btih:123",
            title = "Test Legacy Cast"
        )

        assertThat(result).isEqualTo(TorrentLaunchResult.Started)
    }

    @Test
    fun `launch with EXTERNAL_CLIENT should mark episode as completed on repository`() {
        val context = mockk<Context>(relaxed = true)
        val repo = mockk<com.martinrevert.latorrentola.network.UserLibraryRepository>(relaxed = true)

        val result = TorrentLaunchHelper.launch(
            context = context,
            mode = TorrentHandlingMode.EXTERNAL_CLIENT,
            magnetUri = "magnet:?xt=urn:btih:abc123def456",
            title = "Series S01E01 Title",
            seriesId = 10,
            seasonNumber = 1,
            episodeNumber = 1,
            userLibraryRepository = repo
        )

        assertThat(result).isEqualTo(TorrentLaunchResult.Started)
        io.mockk.coVerify(timeout = 2000) {
            repo.markEpisodeAsCompleted(
                seriesId = 10,
                seasonNumber = 1,
                episodeNumber = 1,
                episodeTitle = "Series S01E01 Title",
                seriesName = "",
                stillPath = null
            )
        }
    }

    @Test
    fun `launch with EXTERNAL_CLIENT should extract seriesName from nextEpisodeInfo when available`() {
        val context = mockk<Context>(relaxed = true)
        val repo = mockk<com.martinrevert.latorrentola.network.UserLibraryRepository>(relaxed = true)

        val nextEpInfo = arrayListOf("10", "Breaking Bad", "1", "1", "Pilot")
        val result = TorrentLaunchHelper.launch(
            context = context,
            mode = TorrentHandlingMode.EXTERNAL_CLIENT,
            magnetUri = "magnet:?xt=urn:btih:abc123def456",
            title = "Episode 1",
            seriesId = 10,
            seasonNumber = 1,
            episodeNumber = 1,
            nextEpisodeInfo = nextEpInfo,
            userLibraryRepository = repo
        )

        assertThat(result).isEqualTo(TorrentLaunchResult.Started)
        io.mockk.coVerify(timeout = 2000) {
            repo.markEpisodeAsCompleted(
                seriesId = 10,
                seasonNumber = 1,
                episodeNumber = 1,
                episodeTitle = "Episode 1",
                seriesName = "Breaking Bad",
                stillPath = null
            )
        }
    }

    @Test
    fun `launch with EXTERNAL_CLIENT should not mark episode completed when seriesId is 0`() {
        val context = mockk<Context>(relaxed = true)
        val repo = mockk<com.martinrevert.latorrentola.network.UserLibraryRepository>(relaxed = true)

        val result = TorrentLaunchHelper.launch(
            context = context,
            mode = TorrentHandlingMode.EXTERNAL_CLIENT,
            magnetUri = "magnet:?xt=urn:btih:abc123def456",
            title = "Show.S02E05.720p.HDTV",
            seriesId = 0,
            seasonNumber = 0,
            episodeNumber = 0,
            movieId = 0,
            userLibraryRepository = repo
        )

        assertThat(result).isEqualTo(TorrentLaunchResult.Started)
        io.mockk.coVerify(exactly = 0) {
            repo.markEpisodeAsCompleted(any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `launch with EXTERNAL_CLIENT should mark movie as completed on repository`() {
        val context = mockk<Context>(relaxed = true)
        val repo = mockk<com.martinrevert.latorrentola.network.UserLibraryRepository>(relaxed = true)

        val result = TorrentLaunchHelper.launch(
            context = context,
            mode = TorrentHandlingMode.EXTERNAL_CLIENT,
            magnetUri = "magnet:?xt=urn:btih:abc123def456",
            title = "Inception",
            movieId = 550,
            userLibraryRepository = repo
        )

        assertThat(result).isEqualTo(TorrentLaunchResult.Started)
        io.mockk.coVerify(timeout = 2000) {
            repo.markMovieAsCompleted(
                movieId = 550,
                movieTitle = "Inception",
                posterUrl = null
            )
        }
    }

    @Test
    fun `launch forwards autoOpenPlayer false to TorrentDownloadService intent`() {
        val context = mockk<Context>(relaxed = true)
        val filesDir = mockk<File>()
        every { context.filesDir } returns filesDir
        every { filesDir.absolutePath } returns "/mock/files/dir"
        every { context.startService(any()) } returns null

        mockkConstructor(StatFs::class)
        every { anyConstructed<StatFs>().availableBytes } returns 2_000_000_000L

        mockkConstructor(Intent::class)
        try {
            every { anyConstructed<Intent>().setAction(any()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Boolean>()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Int>()) } returns mockk(relaxed = true)

            val result = TorrentLaunchHelper.launch(
                context = context,
                mode = TorrentHandlingMode.LOCAL_PLAYBACK,
                magnetUri = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
                title = "Background Movie",
                autoOpenPlayer = false
            )

            assertThat(result).isEqualTo(TorrentLaunchResult.Started)
            verify {
                anyConstructed<Intent>().putExtra(
                    TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER,
                    false
                )
            }
        } finally {
            TorrentDownloadService.updateBufferState(null)
            unmockkConstructor(StatFs::class)
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `launch forwards castWhenReady true to TorrentDownloadService intent`() {
        val context = mockk<Context>(relaxed = true)
        val filesDir = mockk<File>()
        every { context.filesDir } returns filesDir
        every { filesDir.absolutePath } returns "/mock/files/dir"
        every { context.startService(any()) } returns null

        mockkConstructor(StatFs::class)
        every { anyConstructed<StatFs>().availableBytes } returns 2_000_000_000L

        mockkConstructor(Intent::class)
        try {
            every { anyConstructed<Intent>().setAction(any()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Boolean>()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Int>()) } returns mockk(relaxed = true)

            val result = TorrentLaunchHelper.launch(
                context = context,
                mode = TorrentHandlingMode.LOCAL_PLAYBACK,
                magnetUri = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567",
                title = "Cast Movie",
                autoOpenPlayer = true,
                castWhenReady = true
            )

            assertThat(result).isEqualTo(TorrentLaunchResult.Started)
            verify {
                anyConstructed<Intent>().putExtra(
                    TorrentDownloadService.EXTRA_CAST_WHEN_READY,
                    true
                )
            }
        } finally {
            TorrentDownloadService.updateBufferState(null)
            unmockkConstructor(StatFs::class)
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `downloadLocally does not clobber already-matching activeBufferState`() {
        val context = mockk<Context>(relaxed = true)
        val hash = "0123456789abcdef0123456789abcdef01234567"
        val existingState = TorrentBufferState(
            infoHash = hash,
            title = "Live Movie",
            state = TorrentDownloadService.STATE_DOWNLOADING,
            readyProgress = 0.72f,
            totalProgress = 0.44f,
            downloadSpeedBytes = 3_200_000L,
            numSeeds = 28,
            numPeers = 9
        )
        TorrentDownloadService.updateBufferState(existingState)

        mockkConstructor(Intent::class)
        try {
            every { anyConstructed<Intent>().setAction(any()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Boolean>()) } returns mockk(relaxed = true)
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Int>()) } returns mockk(relaxed = true)

            TorrentLaunchHelper.downloadLocally(
                context = context,
                magnetUri = "magnet:?xt=urn:btih:$hash",
                title = "Live Movie",
                castWhenReady = false,
                autoOpenPlayer = true
            )

            assertThat(TorrentDownloadService.activeBufferState.value).isEqualTo(existingState)
        } finally {
            TorrentDownloadService.updateBufferState(null)
            unmockkConstructor(Intent::class)
        }
    }

    @Test
    fun `validateLocalStorage returns null when storage is sufficient and skips check for EXTERNAL_CLIENT`() {
        val context = mockk<Context>()
        val filesDir = mockk<File>()
        every { context.filesDir } returns filesDir
        every { filesDir.absolutePath } returns "/mock/files/dir"

        mockkConstructor(StatFs::class)
        try {
            every { anyConstructed<StatFs>().availableBytes } returns 2_000_000_000L
            assertThat(
                TorrentLaunchHelper.validateLocalStorage(
                    context = context,
                    mode = TorrentHandlingMode.LOCAL_PLAYBACK,
                    requiredSizeBytes = 1_500_000_000L
                )
            ).isNull()

            every { anyConstructed<StatFs>().availableBytes } returns 100_000L
            assertThat(
                TorrentLaunchHelper.validateLocalStorage(
                    context = context,
                    mode = TorrentHandlingMode.EXTERNAL_CLIENT,
                    requiredSizeBytes = 2_000_000_000L
                )
            ).isNull()
        } finally {
            unmockkConstructor(StatFs::class)
        }
    }

    @Test
    fun `validateLocalStorage returns InsufficientStorage when free space is below required`() {
        val context = mockk<Context>()
        val filesDir = mockk<File>()
        every { context.filesDir } returns filesDir
        every { filesDir.absolutePath } returns "/mock/files/dir"

        mockkConstructor(StatFs::class)
        try {
            every { anyConstructed<StatFs>().availableBytes } returns 800_000_000L

            val result = TorrentLaunchHelper.validateLocalStorage(
                context = context,
                mode = TorrentHandlingMode.LOCAL_PLAYBACK,
                requiredSizeBytes = 1_500_000_000L
            )

            assertThat(result).isEqualTo(
                TorrentLaunchResult.InsufficientStorage(
                    availableBytes = 800_000_000L,
                    requiredBytes = 1_500_000_000L
                )
            )
        } finally {
            unmockkConstructor(StatFs::class)
        }
    }
}
