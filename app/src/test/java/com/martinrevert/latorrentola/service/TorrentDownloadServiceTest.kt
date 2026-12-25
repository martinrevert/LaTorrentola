package com.martinrevert.latorrentola.service

import android.content.Intent
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.service.streaming.VerifiedPieceTracker
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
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
}
