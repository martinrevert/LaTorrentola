package com.martinrevert.latorrentola.service

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.MainActivity
import com.martinrevert.latorrentola.database.TorrentDownloadDao
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.service.streaming.StreamingDownloadMode
import com.martinrevert.latorrentola.service.streaming.StreamingPiecePlanner
import com.martinrevert.latorrentola.service.streaming.VerifiedPieceTracker
import com.martinrevert.latorrentola.ui.player.LocalPlayerActivity
import org.libtorrent4j.Priority
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.spyk
import io.mockk.unmockkConstructor
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TorrentDownloadServiceTest {

    @Test
    fun `TorrentDownload model should support series and movie metadata`() {
        val download = TorrentDownload(
            infoHash = "hash123",
            magnetUri = "magnet:?xt=urn:btih:hash123",
            title = "Test Episode",
            state = "READY",
            progressPercent = 100,
            mediaPath = "/path/file.mp4",
            castWhenReady = false,
            updatedAtMillis = System.currentTimeMillis(),
            seriesId = 12,
            seasonNumber = 1,
            episodeNumber = 5,
            movieId = 0,
            posterUrl = "https://image.tmdb.org/t/p/w500/sample.jpg"
        )

        assertThat(download.seriesId).isEqualTo(12)
        assertThat(download.seasonNumber).isEqualTo(1)
        assertThat(download.episodeNumber).isEqualTo(5)
        assertThat(download.movieId).isEqualTo(0)
        assertThat(download.posterUrl).isEqualTo("https://image.tmdb.org/t/p/w500/sample.jpg")
    }

    @Test
    fun `ACTION_PLAY_STREAM and EXTRA_INFO_HASH constants match expected values`() {
        assertThat(TorrentDownloadService.ACTION_PLAY_STREAM)
            .isEqualTo("com.martinrevert.latorrentola.action.PLAY_TORRENT_STREAM")
        assertThat(TorrentDownloadService.EXTRA_INFO_HASH)
            .isEqualTo("torrent_info_hash")
        assertThat(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER)
            .isEqualTo("torrent_auto_open_player")
    }

    @Test
    fun `TorrentBufferState should correctly model buffering and readiness attributes`() {
        val state = TorrentBufferState(
            infoHash = "abcdef1234567890",
            title = "Sample Video 1080p",
            state = TorrentDownloadService.STATE_BUFFERING,
            readyProgress = 0.75f,
            totalProgress = 0.12f,
            downloadSpeedBytes = 2_500_000L,
            numSeeds = 45,
            numPeers = 12
        )

        assertThat(state.infoHash).isEqualTo("abcdef1234567890")
        assertThat(state.title).isEqualTo("Sample Video 1080p")
        assertThat(state.state).isEqualTo(TorrentDownloadService.STATE_BUFFERING)
        assertThat(state.readyProgress).isEqualTo(0.75f)
        assertThat(state.totalProgress).isEqualTo(0.12f)
        assertThat(state.downloadSpeedBytes).isEqualTo(2_500_000L)
        assertThat(state.numSeeds).isEqualTo(45)
        assertThat(state.numPeers).isEqualTo(12)
    }

    @Test
    fun `activeBufferState flow is exposed and accessible on TorrentDownloadService companion`() {
        val flow = TorrentDownloadService.activeBufferState
        assertThat(flow).isNotNull()
    }

    @Test
    fun `ACTION_PAUSE_ALL constant matches expected value`() {
        assertThat(TorrentDownloadService.ACTION_PAUSE_ALL)
            .isEqualTo("com.martinrevert.latorrentola.action.PAUSE_ALL")
    }

    @Test
    fun `PlaybackService ACTION_STOP_PLAYBACK and EXTRA_EXCEPT_INFO_HASH constants match expected values`() {
        assertThat(PlaybackService.ACTION_STOP_PLAYBACK)
            .isEqualTo("com.martinrevert.latorrentola.action.STOP_PLAYBACK")
        assertThat(PlaybackService.EXTRA_EXCEPT_INFO_HASH)
            .isEqualTo("extra_except_info_hash")
    }

    @Test
    fun `TorrentDownload supports STATE_PAUSED state transitions`() {
        val download = TorrentDownload(
            infoHash = "preempted_hash_1",
            magnetUri = "magnet:?xt=urn:btih:preempted_hash_1",
            title = "Preempted Video",
            state = TorrentDownloadService.STATE_PAUSED,
            progressPercent = 42,
            mediaPath = null,
            castWhenReady = false,
            updatedAtMillis = System.currentTimeMillis()
        )
        assertThat(download.state).isEqualTo(TorrentDownloadService.STATE_PAUSED)
        assertThat(download.progressPercent).isEqualTo(42)
    }

    @Test
    fun `readyStreamEvents is exposed as a SharedFlow on TorrentDownloadService companion`() {
        val events = TorrentDownloadService.readyStreamEvents
        assertThat(events).isNotNull()
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        TorrentDownloadService.clearTestStreamTracking()
        TorrentDownloadService.updateBufferState(null)
        LocalPlayerActivity.isPlayerForeground = false
        MainActivity.setResumedForegroundForTesting(false)
        unmockkStatic(Log::class)
    }

    @Test
    fun `getReadyPlayerIntent returns null for non-registered hash`() {
        val intent = TorrentDownloadService.getReadyPlayerIntent("non_existent_hash")
        assertThat(intent).isNull()
    }

    @Test
    fun `getReadyPlayerIntent resolves uppercase hash case-insensitively`() {
        val intent = Intent()
        val lowerHash = "aabbccddeeff00112233445566778899aabbccdd"
        TorrentDownloadService.registerTestReadyPlayerIntent(lowerHash, intent)

        assertThat(TorrentDownloadService.getReadyPlayerIntent(lowerHash.uppercase())).isSameInstanceAs(intent)
        assertThat(TorrentDownloadService.getReadyPlayerIntent("  ${lowerHash.uppercase()}  ")).isSameInstanceAs(intent)
    }

    @Test
    fun `queryActiveServerProgress returns live offset for completed or active torrent server`() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val hash = "AABBCCDDEEFF00112233445566778899AABBCCDD"
        val file = tempFolder.newFile("completed_movie.mp4")
        val data = ByteArray(1000) { 1 }
        file.writeBytes(data)

        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = 1000L,
            accessToken = hash.lowercase(),
            isRangeVerified = { _, _ -> true }
        )
        server.startServer()
        TorrentDownloadService.registerTestStreamServer(hash, server)

        assertThat(TorrentDownloadService.queryActiveServerProgress("")).isNull()
        assertThat(TorrentDownloadService.queryActiveServerProgress(hash)).isEqualTo(0L to 1000L)

        val conn = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
        conn.setRequestProperty("Range", "bytes=0-399")
        conn.connect()
        assertThat(conn.responseCode).isEqualTo(206)
        assertThat(conn.inputStream.readBytes().size).isEqualTo(400)

        assertThat(TorrentDownloadService.queryActiveServerProgress(hash)).isEqualTo(400L to 1000L)

        server.stop()
        assertThat(TorrentDownloadService.queryActiveServerProgress(hash)).isNull()
    }

    @Test
    fun `queryStreamProgressSnapshot combines contiguous verified frontier and server byte offset`() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val hash = "0123456789ABCDEF0123456789ABCDEF01234567"
        val pieceLength = 100
        val fileLength = 1000L
        val file = tempFolder.newFile("partial_movie.mp4")
        file.writeBytes(ByteArray(1000) { 2 })

        val tracker = VerifiedPieceTracker(totalPieces = 10, fileOffset = 0L, pieceLength = pieceLength)
        for (p in 0..5) tracker.markPieceVerified(p) // 0..600 bytes verified contiguously
        tracker.markPieceVerified(8) // non-contiguous piece should not inflate frontier

        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = fileLength,
            accessToken = hash.lowercase(),
            isRangeVerified = { s, e -> tracker.isRangeVerified(s, e) }
        )
        server.startServer()
        TorrentDownloadService.registerTestStreamServer(hash, server)
        TorrentDownloadService.registerTestStreamSource(
            infoHash = hash,
            tracker = tracker,
            fileOffset = 0L,
            fileLength = fileLength,
            pieceLength = pieceLength,
            firstPiece = 0,
            lastPiece = 9
        )

        // Before HTTP reads, estimatedAnchorFraction anchors contiguous search
        val initialSnap = TorrentDownloadService.queryStreamProgressSnapshot(hash, 0.2f)
        assertThat(initialSnap).isNotNull()
        assertThat(initialSnap!!.lastServedByteOffset).isEqualTo(0L)
        assertThat(initialSnap.contiguousVerifiedEndByte).isEqualTo(600L)
        assertThat(initialSnap.isCompleted).isFalse()

        // After HTTP reads 0..299, served byte becomes 300
        val conn = java.net.URL(server.localUrl()).openConnection() as java.net.HttpURLConnection
        conn.setRequestProperty("Range", "bytes=0-299")
        conn.connect()
        assertThat(conn.inputStream.readBytes().size).isEqualTo(300)

        val liveSnap = TorrentDownloadService.queryStreamProgressSnapshot(hash, 0.0f)
        assertThat(liveSnap).isNotNull()
        assertThat(liveSnap!!.lastServedByteOffset).isEqualTo(300L)
        assertThat(liveSnap.contiguousVerifiedEndByte).isEqualTo(600L)

        TorrentDownloadService.clearTestStreamTracking()
        assertThat(TorrentDownloadService.queryStreamProgressSnapshot(hash, 0.0f)).isNull()
        assertThat(TorrentDownloadService.queryActiveServerProgress(hash)).isNull()
    }

    @Test
    fun `isReadyStreamAlive verifies both server liveness and non-empty file availability`() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val hash = "0123456789ABCDEF0123456789ABCDEF01234567"
        assertThat(TorrentDownloadService.isReadyStreamAlive(hash)).isFalse()

        val file = tempFolder.newFile("ready_movie.mp4")
        file.writeBytes(ByteArray(512) { 7 })
        val server = VerifiedTorrentHttpServer(
            mediaFile = file,
            expectedLength = 512L,
            accessToken = hash.lowercase(),
            isRangeVerified = { _, _ -> true }
        )
        server.startServer()
        TorrentDownloadService.registerTestStreamServer(hash, server)

        assertThat(TorrentDownloadService.isReadyStreamAlive(hash)).isTrue()
        assertThat(TorrentDownloadService.isReadyStreamAlive("  ${hash.lowercase()}  ")).isTrue()

        file.delete()
        assertThat(TorrentDownloadService.isReadyStreamAlive(hash)).isFalse()

        server.stop()
        assertThat(TorrentDownloadService.isReadyStreamAlive(hash)).isFalse()
    }

    @Test
    fun `clearOtherStreamEntries stops and clears other hashes across all stream maps while preserving target`() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val hashA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val hashB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"

        val fileA = tempFolder.newFile("movieA.mp4").apply { writeBytes(ByteArray(128) { 1 }) }
        val fileB = tempFolder.newFile("movieB.mp4").apply { writeBytes(ByteArray(128) { 2 }) }
        val serverA = VerifiedTorrentHttpServer(
            mediaFile = fileA,
            expectedLength = 128L,
            accessToken = hashA,
            isRangeVerified = { _, _ -> true }
        ).apply { startServer() }
        val serverB = VerifiedTorrentHttpServer(
            mediaFile = fileB,
            expectedLength = 128L,
            accessToken = hashB,
            isRangeVerified = { _, _ -> true }
        ).apply { startServer() }

        TorrentDownloadService.registerTestStreamServer(hashA, serverA)
        TorrentDownloadService.registerTestStreamServer(hashB, serverB)
        TorrentDownloadService.registerTestReadyPlayerIntent(hashA, Intent())
        TorrentDownloadService.registerTestReadyPlayerIntent(hashB, Intent())
        TorrentDownloadService.registerTestStreamSource(
            hashA, VerifiedPieceTracker(2, 0L, 64), 0L, 128L, 64, 0, 1
        )
        TorrentDownloadService.registerTestStreamSource(
            hashB, VerifiedPieceTracker(2, 0L, 64), 0L, 128L, 64, 0, 1
        )
        TorrentDownloadService.registerTestOpenWhenReadyHash(hashA)
        TorrentDownloadService.registerTestOpenWhenReadyHash(hashB)

        TorrentDownloadService.clearOtherStreamEntries(exceptInfoHash = hashB.uppercase())

        assertThat(serverA.isAlive()).isFalse()
        assertThat(serverB.isAlive()).isTrue()
        assertThat(TorrentDownloadService.getReadyPlayerIntent(hashA)).isNull()
        assertThat(TorrentDownloadService.getReadyPlayerIntent(hashB)).isNotNull()
        assertThat(TorrentDownloadService.queryStreamProgressSnapshot(hashA, 0f)).isNull()
        assertThat(TorrentDownloadService.queryStreamProgressSnapshot(hashB, 0f)).isNotNull()
        assertThat(TorrentDownloadService.isTestOpenWhenReadyHash(hashA)).isFalse()
        assertThat(TorrentDownloadService.isTestOpenWhenReadyHash(hashB)).isTrue()
    }

    @Test
    fun `pendingReadyStreamIntent supports atomic consume-once and clear`() {
        TorrentDownloadService.clearTestStreamTracking()
        val intent = io.mockk.mockk<Intent>(relaxed = true)
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNull()
        assertThat(TorrentDownloadService.consumePendingReadyStreamIntent()).isNull()

        TorrentDownloadService.setPendingReadyStreamIntentForTesting(intent)
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isSameInstanceAs(intent)

        // First consume returns intent and atomically clears it
        assertThat(TorrentDownloadService.consumePendingReadyStreamIntent()).isSameInstanceAs(intent)
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNull()
        assertThat(TorrentDownloadService.consumePendingReadyStreamIntent()).isNull()

        // Clear idempotency
        TorrentDownloadService.setPendingReadyStreamIntentForTesting(intent)
        TorrentDownloadService.clearPendingReadyStreamIntent()
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNull()
    }

    @Test
    fun `MainActivity isResumedForeground tracks foreground state cleanly`() {
        com.martinrevert.latorrentola.MainActivity.setResumedForegroundForTesting(false)
        assertThat(com.martinrevert.latorrentola.MainActivity.isResumedForeground()).isFalse()

        com.martinrevert.latorrentola.MainActivity.setResumedForegroundForTesting(true)
        assertThat(com.martinrevert.latorrentola.MainActivity.isResumedForeground()).isTrue()

        com.martinrevert.latorrentola.MainActivity.setResumedForegroundForTesting(false)
        assertThat(com.martinrevert.latorrentola.MainActivity.isResumedForeground()).isFalse()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `ACTION_PAUSE for non-active torrent invokes stopSelf when canStopSelf is true`() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val testDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        try {
            val service = spyk(TorrentDownloadService())
            val dao = mockk<TorrentDownloadDao>(relaxed = true)
            coEvery { dao.get(any()) } returns null
            service.torrentDownloadDao = dao
            every { service.requestStopSelf(any()) } just Runs

            val pauseIntent = mockk<Intent>(relaxed = true)
            every { pauseIntent.action } returns TorrentDownloadService.ACTION_PAUSE
            every { pauseIntent.getStringExtra(TorrentDownloadService.EXTRA_INFO_HASH) } returns "non_active_hash"

            service.onStartCommand(pauseIntent, 0, 42)

            verify(timeout = 3000, exactly = 1) { service.requestStopSelf(42) }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `dispatchReadyStreamLaunch retains pendingReadyStreamIntent as BAL fallback when MainActivity is not resumed`() = runTest {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val testDispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val service = spyk(TorrentDownloadService())
            every { service.startActivity(any()) } just Runs
            LocalPlayerActivity.isPlayerForeground = false
            MainActivity.setResumedForegroundForTesting(false)

            val playerIntent = mockk<Intent>(relaxed = true)

            service.dispatchReadyStreamLaunch(playerIntent)

            // Retains pending intent in case Android 10+ BAL silently blocks startActivity
            assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNotNull()
            verify(exactly = 1) { service.startActivity(any()) }

            // LocalPlayerActivity.onCreate/onNewIntent clears it idempotently once launched
            TorrentDownloadService.clearPendingReadyStreamIntent()
            assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNull()

            // When MainActivity IS resumed in foreground, queue in pendingReadyStreamIntent without startActivity
            MainActivity.setResumedForegroundForTesting(true)
            service.dispatchReadyStreamLaunch(playerIntent)

            assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNotNull()
            verify(exactly = 1) { service.startActivity(any()) }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `ACTION_PLAY_STREAM with missing Room record does not leak openWhenReadyHashes and calls stopSelf`() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val testDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        try {
            val service = spyk(TorrentDownloadService())
            val dao = mockk<TorrentDownloadDao>(relaxed = true)
            coEvery { dao.get(any()) } returns null
            service.torrentDownloadDao = dao
            every { service.requestStopSelf(any()) } just Runs

            val missingHash = "deadbeefdeadbeefdeadbeefdeadbeefdeadbeef"
            val playIntent = mockk<Intent>(relaxed = true)
            every { playIntent.action } returns TorrentDownloadService.ACTION_PLAY_STREAM
            every { playIntent.getStringExtra(TorrentDownloadService.EXTRA_INFO_HASH) } returns missingHash
            every { playIntent.getBooleanExtra(TorrentDownloadService.EXTRA_CAST_WHEN_READY, false) } returns false
            every { playIntent.getStringExtra(TorrentDownloadService.EXTRA_POSTER_URL) } returns null
            every { playIntent.getStringExtra(TorrentDownloadService.EXTRA_IMDB_ID) } returns null
            every { playIntent.getStringArrayListExtra(TorrentDownloadService.EXTRA_NEXT_EPISODE_INFO) } returns null
            every { playIntent.getIntExtra(any(), any()) } returns 0

            service.onStartCommand(playIntent, 0, 77)

            verify(timeout = 3000, exactly = 1) { service.requestStopSelf(77) }
            assertThat(TorrentDownloadService.isTestOpenWhenReadyHash(missingHash)).isFalse()
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `ACTION_RESUME with missing Room record stops idle service after pendingAsyncCommands completes`() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val testDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        try {
            val service = spyk(TorrentDownloadService())
            val dao = mockk<TorrentDownloadDao>(relaxed = true)
            coEvery { dao.get(any()) } returns null
            service.torrentDownloadDao = dao
            every { service.requestStopSelf(any()) } just Runs

            val resumeIntent = mockk<Intent>(relaxed = true)
            every { resumeIntent.action } returns TorrentDownloadService.ACTION_RESUME
            every { resumeIntent.getStringExtra(TorrentDownloadService.EXTRA_INFO_HASH) } returns "missing_resume_hash"
            every { resumeIntent.getBooleanExtra(TorrentDownloadService.EXTRA_AUTO_OPEN_PLAYER, false) } returns false
            every { resumeIntent.hasExtra(TorrentDownloadService.EXTRA_CAST_WHEN_READY) } returns false

            service.onStartCommand(resumeIntent, 0, 88)

            verify(timeout = 3000, exactly = 1) { service.requestStopSelf(88) }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `ACTION_PAUSE does not downgrade STATE_FAILED torrent to STATE_PAUSED`() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val testDispatcher = UnconfinedTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        try {
            val hash = "ffffffffffffffffffffffffffffffffffffffff"
            val failedDownload = TorrentDownload(
                infoHash = hash,
                magnetUri = "magnet:?xt=urn:btih:$hash",
                title = "Failed Movie",
                state = TorrentDownloadService.STATE_FAILED,
                progressPercent = 12,
                mediaPath = null,
                castWhenReady = false,
                updatedAtMillis = 1_000L
            )
            val service = spyk(TorrentDownloadService())
            val dao = mockk<TorrentDownloadDao>(relaxed = true)
            coEvery { dao.get(hash) } returns failedDownload
            service.torrentDownloadDao = dao
            every { service.requestStopSelf(any()) } just Runs

            val pauseIntent = mockk<Intent>(relaxed = true)
            every { pauseIntent.action } returns TorrentDownloadService.ACTION_PAUSE
            every { pauseIntent.getStringExtra(TorrentDownloadService.EXTRA_INFO_HASH) } returns hash

            service.onStartCommand(pauseIntent, 0, 91)

            verify(timeout = 3000, exactly = 1) { service.requestStopSelf(91) }
            coVerify(exactly = 0) { dao.upsert(any()) }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `openReadyPlayer forwards stored imdbId and incoming nextEpisodeInfo when resurrecting completed torrent`() = runTest {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val testDispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        mockkConstructor(Intent::class)
        try {
            val hash = "1122334455667788990011223344556677889900"
            val completedFile = tempFolder.newFile("completed_ep.mkv").apply {
                writeBytes(ByteArray(256) { 5 })
            }
            val stored = TorrentDownload(
                infoHash = hash,
                magnetUri = "magnet:?xt=urn:btih:$hash",
                title = "Breaking Bad S01E02",
                state = TorrentDownloadService.STATE_COMPLETED,
                progressPercent = 100,
                mediaPath = completedFile.absolutePath,
                castWhenReady = false,
                updatedAtMillis = 1_000L,
                seriesId = 1396,
                seasonNumber = 1,
                episodeNumber = 2,
                imdbId = "tt0903747",
                posterUrl = "https://img.example/poster.jpg"
            )
            val capturedStrings = mutableMapOf<String, String?>()
            val capturedNextEp = slot<ArrayList<String>>()
            every { anyConstructed<Intent>().putExtra(any<String>(), any<String>()) } answers {
                capturedStrings[firstArg()] = secondArg()
                self as Intent
            }
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Boolean>()) } answers { self as Intent }
            every { anyConstructed<Intent>().putExtra(any<String>(), any<Int>()) } answers { self as Intent }
            every { anyConstructed<Intent>().addFlags(any()) } answers { self as Intent }
            every {
                anyConstructed<Intent>().putStringArrayListExtra(
                    LocalPlayerActivity.EXTRA_NEXT_EPISODE_INFO,
                    capture(capturedNextEp)
                )
            } answers { self as Intent }

            val service = spyk(TorrentDownloadService())
            val dao = mockk<TorrentDownloadDao>(relaxed = true)
            coEvery { dao.get(hash) } returns stored
            service.torrentDownloadDao = dao
            every { service.startActivity(any()) } just Runs
            LocalPlayerActivity.isPlayerForeground = false
            MainActivity.setResumedForegroundForTesting(true)

            val nextEp = arrayListOf("1396", "Breaking Bad", "1", "3", "And the Bag's in the River")
            service.openReadyPlayer(
                infoHash = hash,
                castWhenReady = false,
                incomingNextEpisodeInfo = nextEp
            )

            assertThat(capturedStrings[LocalPlayerActivity.EXTRA_IMDB_ID]).isEqualTo("tt0903747")
            assertThat(capturedNextEp.captured).containsExactlyElementsIn(nextEp).inOrder()
        } finally {
            unmockkConstructor(Intent::class)
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `clearPendingReadyStreamIntentForHash only clears matching hash`() {
        val hashA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val hashB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val intentA = mockk<Intent>(relaxed = true) {
            every { getStringExtra(LocalPlayerActivity.EXTRA_INFO_HASH) } returns hashA
        }

        TorrentDownloadService.setPendingReadyStreamIntentForTesting(intentA)

        TorrentDownloadService.clearPendingReadyStreamIntentForHash(hashB)
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isSameInstanceAs(intentA)

        TorrentDownloadService.clearPendingReadyStreamIntentForHash(hashA.uppercase())
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNull()
    }

    @Test
    fun `clearPendingReadyStreamIntentExcept clears non-matching and null cases`() {
        val hashA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val hashB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val intentA = mockk<Intent>(relaxed = true) {
            every { getStringExtra(LocalPlayerActivity.EXTRA_INFO_HASH) } returns hashA
        }

        TorrentDownloadService.setPendingReadyStreamIntentForTesting(intentA)

        // Same hash is preserved
        TorrentDownloadService.clearPendingReadyStreamIntentExcept(hashA)
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isSameInstanceAs(intentA)

        // Different hash clears stale pending intent
        TorrentDownloadService.clearPendingReadyStreamIntentExcept(hashB)
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNull()

        // Null exceptHash clears everything
        TorrentDownloadService.setPendingReadyStreamIntentForTesting(intentA)
        TorrentDownloadService.clearPendingReadyStreamIntentExcept(null)
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNull()
    }

    @Test
    fun `ACTION_STOP_STREAM clears matching pendingReadyStreamIntent`() {
        val hashA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val intentA = mockk<Intent>(relaxed = true) {
            every { getStringExtra(LocalPlayerActivity.EXTRA_INFO_HASH) } returns hashA
        }
        TorrentDownloadService.setPendingReadyStreamIntentForTesting(intentA)

        val service = spyk(TorrentDownloadService())
        every { service.requestStopSelf(any()) } just Runs
        val stopIntent = mockk<Intent>(relaxed = true) {
            every { action } returns TorrentDownloadService.ACTION_STOP_STREAM
            every { getStringExtra(TorrentDownloadService.EXTRA_INFO_HASH) } returns hashA
        }

        service.onStartCommand(stopIntent, 0, 55)

        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNull()
        verify(exactly = 1) { service.requestStopSelf(55) }
    }

    @Test
    fun `RESUME_CRITICAL_PIECES provides sufficient cushion to avoid resume stall timeouts`() {
        assertThat(StreamingPiecePlanner.RESUME_CRITICAL_PIECES)
            .isAtLeast(8)
    }

    @Test
    fun `transitionToPostStartupStreaming skips state reset on serverNeedsRestart when already readyNotified`() {
        val tracker = VerifiedPieceTracker(totalPieces = 100, fileOffset = 0L, pieceLength = 512 * 1024)
        val planner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = 50L * 1024L * 1024L,
            pieceLength = 512 * 1024,
            firstPiece = 0,
            lastPiece = 99,
            isMkv = true
        )
        val lastPlayheadByte = AtomicLong(25L * 1024L * 1024L)
        val currentDownloadMode = AtomicReference(StreamingDownloadMode.FULL_RAREST_FIRST)
        var sequentialEnsured = false
        var appliedBatch: Array<Priority>? = null
        val appliedPriorities = mutableMapOf<Int, Priority>()
        val appliedDeadlines = mutableMapOf<Int, Int>()

        val result = TorrentDownloadService.transitionToPostStartupStreaming(
            readyNotified = true,
            planner = planner,
            tracker = tracker,
            totalPieces = 100,
            firstPiece = 0,
            lastPiece = 99,
            fileLength = 50L * 1024L * 1024L,
            pieceLength = 512 * 1024,
            resumePositionMs = 0L,
            durationMs = 0L,
            lastPlayheadByte = lastPlayheadByte,
            currentDownloadMode = currentDownloadMode,
            ensureSequentialDownload = { sequentialEnsured = true },
            applyPriorities = { appliedBatch = it },
            setPiecePriority = { p, prio -> appliedPriorities[p] = prio },
            setPieceDeadline = { p, deadline -> appliedDeadlines[p] = deadline }
        )

        assertThat(result).isNull()
        assertThat(lastPlayheadByte.get()).isEqualTo(25L * 1024L * 1024L)
        assertThat(currentDownloadMode.get()).isEqualTo(StreamingDownloadMode.FULL_RAREST_FIRST)
        assertThat(sequentialEnsured).isFalse()
        assertThat(appliedBatch).isNull()
        assertThat(appliedPriorities).isEmpty()
        assertThat(appliedDeadlines).isEmpty()
    }

    @Test
    fun `transitionToPostStartupStreaming enters STRICT_SEQUENTIAL and keeps SEQUENTIAL_DOWNLOAD active`() {
        val pieceLength = 512 * 1024
        val fileLength = 50L * 1024L * 1024L
        val tracker = VerifiedPieceTracker(totalPieces = 100, fileOffset = 0L, pieceLength = pieceLength)
        val planner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = fileLength,
            pieceLength = pieceLength,
            firstPiece = 0,
            lastPiece = 99,
            isMkv = true
        )
        // Mark startup head verified so pieces after startupPieceEnd are the next unverified window pieces
        for (p in 0..planner.startupPieceEnd) {
            tracker.markPieceVerified(p)
        }
        val lastPlayheadByte = AtomicLong(1234L)
        val currentDownloadMode = AtomicReference(StreamingDownloadMode.FULL_RAREST_FIRST)
        var sequentialEnsured = false
        var appliedBatch: Array<Priority>? = null
        val appliedPriorities = mutableMapOf<Int, Priority>()
        val appliedDeadlines = mutableMapOf<Int, Int>()

        val result = TorrentDownloadService.transitionToPostStartupStreaming(
            readyNotified = false,
            planner = planner,
            tracker = tracker,
            totalPieces = 100,
            firstPiece = 0,
            lastPiece = 99,
            fileLength = fileLength,
            pieceLength = pieceLength,
            resumePositionMs = 0L,
            durationMs = 0L,
            lastPlayheadByte = lastPlayheadByte,
            currentDownloadMode = currentDownloadMode,
            ensureSequentialDownload = { sequentialEnsured = true },
            applyPriorities = { appliedBatch = it },
            setPiecePriority = { p, prio -> appliedPriorities[p] = prio },
            setPieceDeadline = { p, deadline -> appliedDeadlines[p] = deadline }
        )

        val expectedSeqEnd = minOf(
            planner.emergencyHeadPieceCount + planner.nearLookaheadPieceCount,
            999
        )
        assertThat(result).isEqualTo(0 to expectedSeqEnd)
        assertThat(lastPlayheadByte.get()).isEqualTo(0L)
        assertThat(currentDownloadMode.get()).isEqualTo(StreamingDownloadMode.STRICT_SEQUENTIAL)
        assertThat(sequentialEnsured).isTrue()
        assertThat(appliedBatch).isNotNull()
        assertThat(appliedBatch!![expectedSeqEnd + 1]).isEqualTo(Priority.LOW)
        val firstUnverifiedAfterStartup = planner.startupPieceEnd + 1
        assertThat(appliedPriorities[firstUnverifiedAfterStartup]).isEqualTo(Priority.TOP_PRIORITY)
        assertThat(appliedPriorities[firstUnverifiedAfterStartup + planner.emergencyHeadPieceCount])
            .isEqualTo(Priority.SIX)
        assertThat(appliedDeadlines).containsKey(firstUnverifiedAfterStartup)
        assertThat(appliedDeadlines).doesNotContainKey(firstUnverifiedAfterStartup + planner.emergencyHeadPieceCount)
    }

    @Test
    fun `buildAdaptivePiecePriorities applies 4-band gradient across STRICT_SEQUENTIAL, HYBRID_PROTECTED, and FULL_RAREST_FIRST`() {
        val verified = setOf(10, 11, 20)
        val strictPriorities = TorrentDownloadService.buildAdaptivePiecePriorities(
            totalPieces = 30,
            firstPiece = 5,
            lastPiece = 24,
            activeWindowStart = 10,
            activeWindowEnd = 18,
            activeTailProbeStart = 22,
            mode = StreamingDownloadMode.STRICT_SEQUENTIAL,
            isPieceVerified = { it in verified },
            emergencyHeadCount = 4,
            mediumWindowEnd = 21
        )

        assertThat(strictPriorities).hasLength(30)
        // Non-target files stay IGNORE
        for (p in 0..4) assertThat(strictPriorities[p]).isEqualTo(Priority.IGNORE)
        for (p in 25..29) assertThat(strictPriorities[p]).isEqualTo(Priority.IGNORE)
        // Skipped pieces behind playhead drop to LOW
        for (p in 5..9) assertThat(strictPriorities[p]).isEqualTo(Priority.LOW)
        // Unverified active window pieces preserve TOP_PRIORITY (first 4) then SIX
        for (p in 12..15) assertThat(strictPriorities[p]).isEqualTo(Priority.TOP_PRIORITY)
        for (p in 16..18) assertThat(strictPriorities[p]).isEqualTo(Priority.SIX)
        // Medium horizon pieces stay LOW in STRICT_SEQUENTIAL (emergency focus on immediate playhead)
        assertThat(strictPriorities[19]).isEqualTo(Priority.LOW)
        assertThat(strictPriorities[21]).isEqualTo(Priority.LOW)
        // Unverified tail-probe pieces preserve TOP_PRIORITY
        for (p in 22..24) assertThat(strictPriorities[p]).isEqualTo(Priority.TOP_PRIORITY)

        // HYBRID_PROTECTED keeps behind & far-ahead at LOW while medium horizon stays FIVE
        val hybridPriorities = TorrentDownloadService.buildAdaptivePiecePriorities(
            totalPieces = 30,
            firstPiece = 5,
            lastPiece = 24,
            activeWindowStart = 10,
            activeWindowEnd = 18,
            activeTailProbeStart = -1,
            mode = StreamingDownloadMode.HYBRID_PROTECTED,
            isPieceVerified = { it in verified },
            emergencyHeadCount = 4,
            mediumWindowEnd = 20
        )
        for (p in 5..9) assertThat(hybridPriorities[p]).isEqualTo(Priority.LOW)
        assertThat(hybridPriorities[19]).isEqualTo(Priority.FIVE)
        assertThat(hybridPriorities[21]).isEqualTo(Priority.LOW)

        // FULL_RAREST_FIRST sets both behind and far-ahead non-window pieces to DEFAULT
        val fullPriorities = TorrentDownloadService.buildAdaptivePiecePriorities(
            totalPieces = 30,
            firstPiece = 5,
            lastPiece = 24,
            activeWindowStart = 10,
            activeWindowEnd = 18,
            activeTailProbeStart = -1,
            mode = StreamingDownloadMode.FULL_RAREST_FIRST,
            isPieceVerified = { it in verified },
            emergencyHeadCount = 4,
            mediumWindowEnd = 20
        )
        for (p in 5..9) assertThat(fullPriorities[p]).isEqualTo(Priority.DEFAULT)
        assertThat(fullPriorities[19]).isEqualTo(Priority.FIVE)
        assertThat(fullPriorities[21]).isEqualTo(Priority.DEFAULT)
    }

    @Test
    fun `deleteTorrentSynchronously clears matching pendingReadyStreamIntent and leaves others intact`() = runTest {
        val hashA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val hashB = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val intentA = mockk<Intent>(relaxed = true) {
            every { getStringExtra(LocalPlayerActivity.EXTRA_INFO_HASH) } returns hashA
        }
        val context = mockk<Context>(relaxed = true)
        val dao = mockk<TorrentDownloadDao>(relaxed = true)
        every { context.filesDir } returns tempFolder.root
        coEvery { dao.get(any()) } returns null

        TorrentDownloadService.setPendingReadyStreamIntentForTesting(intentA)
        TorrentDownloadService.deleteTorrentSynchronously(context, hashB, dao)
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isSameInstanceAs(intentA)

        TorrentDownloadService.deleteTorrentSynchronously(context, hashA, dao)
        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNull()
    }

    @Test
    fun `openReadyPlayer clears matching pendingReadyStreamIntent when purging stale dead server`() = runTest {
        val hash = "cccccccccccccccccccccccccccccccccccccccc"
        val staleIntent = mockk<Intent>(relaxed = true) {
            every { getStringExtra(LocalPlayerActivity.EXTRA_INFO_HASH) } returns hash
        }
        val deadServer = mockk<VerifiedTorrentHttpServer>(relaxed = true) {
            every { isAlive() } returns false
            every { isMediaFileAvailable() } returns false
        }
        TorrentDownloadService.registerTestReadyPlayerIntent(hash, staleIntent)
        TorrentDownloadService.registerTestStreamServer(hash, deadServer)
        TorrentDownloadService.setPendingReadyStreamIntentForTesting(staleIntent)

        val service = spyk(TorrentDownloadService())
        val dao = mockk<TorrentDownloadDao>(relaxed = true)
        coEvery { dao.get(hash) } returns null
        service.torrentDownloadDao = dao

        service.openReadyPlayer(infoHash = hash, castWhenReady = false)

        assertThat(TorrentDownloadService.pendingReadyStreamIntent.value).isNull()
        assertThat(TorrentDownloadService.getReadyPlayerIntent(hash)).isNull()
    }

    @Test
    fun `isCheckingTorrentStateName recognizes CHECKING_FILES and CHECKING_RESUME_DATA`() {
        assertThat(TorrentDownloadService.isCheckingTorrentStateName("CHECKING_FILES")).isTrue()
        assertThat(TorrentDownloadService.isCheckingTorrentStateName("CHECKING_RESUME_DATA")).isTrue()
        assertThat(TorrentDownloadService.isCheckingTorrentStateName("DOWNLOADING")).isFalse()
        assertThat(TorrentDownloadService.isCheckingTorrentStateName("DOWNLOADING_METADATA")).isFalse()
        assertThat(TorrentDownloadService.isCheckingTorrentStateName(null)).isFalse()
    }

    @Test
    fun `resolveTransferState prioritizes STATE_CHECKING over STATE_READY and STATE_BUFFERING`() {
        assertThat(
            TorrentDownloadService.resolveTransferState(
                readyIntentPresent = true,
                isCheckingFiles = true,
                hasMediaTarget = true
            )
        ).isEqualTo(TorrentDownloadService.STATE_CHECKING)
        assertThat(
            TorrentDownloadService.resolveTransferState(
                readyIntentPresent = true,
                isCheckingFiles = false,
                hasMediaTarget = true
            )
        ).isEqualTo(TorrentDownloadService.STATE_READY)
        assertThat(
            TorrentDownloadService.resolveTransferState(
                readyIntentPresent = false,
                isCheckingFiles = false,
                hasMediaTarget = true
            )
        ).isEqualTo(TorrentDownloadService.STATE_BUFFERING)
        assertThat(
            TorrentDownloadService.resolveTransferState(
                readyIntentPresent = false,
                isCheckingFiles = false,
                hasMediaTarget = false
            )
        ).isEqualTo(TorrentDownloadService.STATE_DOWNLOADING)
    }

    @Test
    fun `recordFailureReason and clearFailureReason store and clear normalized failure messages`() {
        val hash = "DDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDD"
        TorrentDownloadService.recordFailureReason(hash, "Insufficient storage space")
        assertThat(TorrentDownloadService.failureReasons.value[hash.lowercase()])
            .isEqualTo("Insufficient storage space")

        TorrentDownloadService.clearFailureReason(hash.lowercase())
        assertThat(TorrentDownloadService.failureReasons.value).doesNotContainKey(hash.lowercase())
    }

    @Test
    fun `deleteTorrentSynchronously preserves deleting guard when service start succeeds and releases on failure`() = runTest {
        val hashOk = "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee"
        val hashFail = "ffffffffffffffffffffffffffffffffffffffff"
        val dao = mockk<TorrentDownloadDao>(relaxed = true)
        coEvery { dao.get(any()) } returns null

        val okContext = mockk<Context>(relaxed = true) {
            every { filesDir } returns tempFolder.root
        }
        TorrentDownloadService.deleteTorrentSynchronously(okContext, hashOk, dao)
        assertThat(TorrentDownloadService.isDeletingHashForTesting(hashOk)).isTrue()

        val failingContext = mockk<Context>(relaxed = true) {
            every { filesDir } returns tempFolder.root
            every { startService(any()) } throws IllegalStateException("Background start blocked")
        }
        TorrentDownloadService.deleteTorrentSynchronously(failingContext, hashFail, dao)
        assertThat(TorrentDownloadService.isDeletingHashForTesting(hashFail)).isFalse()

        TorrentDownloadService.recordFailureReason(hashOk, "Disk error")
        TorrentDownloadService.clearTestStreamTracking()
        assertThat(TorrentDownloadService.isDeletingHashForTesting(hashOk)).isFalse()
        assertThat(TorrentDownloadService.failureReasons.value).isEmpty()
    }

    @Test
    fun `resolveEffectivePlayheadByte tracks local forward servedByte and honors backward seeks`() {
        val fileLength = 1_000L * 1024L * 1024L
        val mb = 1024L * 1024L

        // Linear forward delivery within VERIFIED_CHUNK_BYTES (1 MB) uses servedByte
        val linearPlayhead = TorrentDownloadService.resolveEffectivePlayheadByte(
            requestedByte = 100L * mb,
            servedByte = 100L * mb + 512L * 1024L,
            forceRebalance = false,
            fileLength = fileLength
        )
        assertThat(linearPlayhead).isEqualTo(100L * mb + 512L * 1024L)

        // Backward seek with forceRebalance=true ignores stale higher servedByte
        val backwardSeekForced = TorrentDownloadService.resolveEffectivePlayheadByte(
            requestedByte = 100L * mb,
            servedByte = 500L * mb,
            forceRebalance = true,
            fileLength = fileLength
        )
        assertThat(backwardSeekForced).isEqualTo(100L * mb)

        // Backward seek even with forceRebalance=false ignores stale servedByte beyond VERIFIED_CHUNK_BYTES
        val backwardSeekUnforced = TorrentDownloadService.resolveEffectivePlayheadByte(
            requestedByte = 100L * mb,
            servedByte = 500L * mb,
            forceRebalance = false,
            fileLength = fileLength
        )
        assertThat(backwardSeekUnforced).isEqualTo(100L * mb)
    }

    @Test
    fun `applyStartupPlanPriorities sets deadlines exclusively on head pieces present in plan deadlines`() {
        val pieceLength = 1024 * 1024
        val fileLength = 100L * 1024L * 1024L
        val planner = StreamingPiecePlanner(
            fileOffset = 0L,
            fileLength = fileLength,
            pieceLength = pieceLength,
            firstPiece = 0,
            lastPiece = 99,
            isMkv = true
        )
        val tracker = VerifiedPieceTracker(totalPieces = 100, fileOffset = 0L, pieceLength = pieceLength)
        val plan = planner.planForRange(
            requestedStart = 0L,
            requestedEnd = planner.startupBufferBytes,
            tracker = tracker,
            lookaheadPieces = planner.startupPieceEnd
        )

        val appliedPriorities = mutableMapOf<Int, Priority>()
        val appliedDeadlines = mutableMapOf<Int, Int>()
        TorrentDownloadService.applyStartupPlanPriorities(
            plan = plan,
            setPiecePriority = { p, prio -> appliedPriorities[p] = prio },
            setPieceDeadline = { p, deadline -> appliedDeadlines[p] = deadline }
        )

        val headCount = planner.emergencyHeadPieceCount
        assertThat(appliedPriorities[0]).isEqualTo(Priority.TOP_PRIORITY)
        assertThat(appliedDeadlines).containsKey(0)
        assertThat(appliedPriorities[headCount]).isEqualTo(Priority.SIX)
        assertThat(appliedDeadlines).doesNotContainKey(headCount)
        assertThat(appliedDeadlines.keys).containsExactlyElementsIn(plan.deadlines.keys)
    }

    @Test
    fun `shouldRunFullAdaptiveBatch and computeIncrementalWindowUpdates guard backward moves and medium forward jumps`() {
        // Any backward movement triggers a full batch even when delta <= SEEK_JUMP_THRESHOLD_PIECES
        assertThat(
            TorrentDownloadService.shouldRunFullAdaptiveBatch(
                shouldTransition = false,
                forceRebalance = false,
                lastBalancedPlayheadPiece = 50,
                activePlayheadPiece = 45
            )
        ).isTrue()

        // Medium forward jump (e.g. 12 pieces <= 16 on 8 MB pieces where nearSpan = 8) uses incremental updates
        assertThat(
            TorrentDownloadService.shouldRunFullAdaptiveBatch(
                shouldTransition = false,
                forceRebalance = false,
                lastBalancedPlayheadPiece = 10,
                activePlayheadPiece = 22
            )
        ).isFalse()

        val (behindRange, nearUpdateRange, medUpdateRange) = TorrentDownloadService.computeIncrementalWindowUpdates(
            firstPiece = 0,
            previousBalancedPiece = 10,
            activePlayheadPiece = 22,
            prevNearEnd = 18,
            nearWindowEnd = 30,
            prevMedEnd = 34,
            mediumWindowEnd = 46
        )
        assertThat(behindRange).isEqualTo(10..21)
        // Near update must start at activePlayheadPiece (22), never at prevNearEnd + 1 (19) behind playhead
        assertThat(nearUpdateRange).isEqualTo(22..30)
        // Medium update must start at maxOf(prevMedEnd + 1, nearWindowEnd + 1) = 35
        assertThat(medUpdateRange).isEqualTo(35..46)
    }

    @Test
    fun `applyTailProbeDeadlines sets staggered deadlines on unverified tail pieces only`() {
        val verified = setOf(98)
        val deadlines = mutableMapOf<Int, Int>()
        TorrentDownloadService.applyTailProbeDeadlines(
            tailStart = 96,
            firstPiece = 0,
            lastPiece = 99,
            isPieceVerified = { it in verified },
            setPieceDeadline = { p, d -> deadlines[p] = d }
        )

        assertThat(deadlines).containsExactly(
            96, StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS,
            97, StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS + 75,
            99, StreamingPiecePlanner.IMMEDIATE_DEADLINE_MS + 150
        )
    }

    @Test
    fun `shouldPersistDownloadRecord throttles STATE_READY writes to 60s while keeping other states responsive`() {
        // State transition into STATE_READY persists immediately
        assertThat(
            TorrentDownloadService.shouldPersistDownloadRecord(
                currentState = TorrentDownloadService.STATE_READY,
                lastReportedState = TorrentDownloadService.STATE_BUFFERING,
                progress = 10,
                lastReportedProgress = 10,
                elapsedSinceLastUpdateMs = 0L
            )
        ).isTrue()

        // Staying in STATE_READY skips DB writes before 60s even when progress advances
        assertThat(
            TorrentDownloadService.shouldPersistDownloadRecord(
                currentState = TorrentDownloadService.STATE_READY,
                lastReportedState = TorrentDownloadService.STATE_READY,
                progress = 25,
                lastReportedProgress = 24,
                elapsedSinceLastUpdateMs = 59_999L
            )
        ).isFalse()

        // Staying in STATE_READY persists once 60s have elapsed
        assertThat(
            TorrentDownloadService.shouldPersistDownloadRecord(
                currentState = TorrentDownloadService.STATE_READY,
                lastReportedState = TorrentDownloadService.STATE_READY,
                progress = 25,
                lastReportedProgress = 25,
                elapsedSinceLastUpdateMs = 60_000L
            )
        ).isTrue()

        // Non-ready states (e.g. STATE_BUFFERING) still persist on 1% progress changes or 5s cadence
        assertThat(
            TorrentDownloadService.shouldPersistDownloadRecord(
                currentState = TorrentDownloadService.STATE_BUFFERING,
                lastReportedState = TorrentDownloadService.STATE_BUFFERING,
                progress = 5,
                lastReportedProgress = 4,
                elapsedSinceLastUpdateMs = 1_000L
            )
        ).isTrue()
    }
}
