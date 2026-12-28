package com.martinrevert.latorrentola.ui.components

import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.service.TorrentBufferState
import com.martinrevert.latorrentola.service.TorrentDownloadService
import org.junit.Test

class TorrentCardStatusResolverTest {

    private fun download(
        infoHash: String = "hash123",
        state: String = TorrentDownloadService.STATE_DOWNLOADING,
        progressPercent: Int = 45,
        numSeeds: Int = 12,
        numPeers: Int = 4
    ) = TorrentDownload(
        infoHash = infoHash,
        magnetUri = "magnet:?xt=urn:btih:$infoHash",
        title = "Inception (2010)",
        state = state,
        progressPercent = progressPercent,
        mediaPath = if (state == TorrentDownloadService.STATE_COMPLETED) "/tmp/inception.mkv" else null,
        castWhenReady = false,
        updatedAtMillis = 1_000L,
        numSeeds = numSeeds,
        numPeers = numPeers
    )

    @Test
    fun `resolve returns null when no local state exists`() {
        val result = TorrentCardStatusResolver.resolve(
            download = null,
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )

        assertThat(result).isNull()
    }

    @Test
    fun `resolve prioritizes player CASTING over playing local and paused`() {
        val result = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100, numSeeds = 0, numPeers = 0),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = true,
            isPlaying = true,
            isCasting = true,
            activeRouteName = "Living Room TV"
        )

        assertThat(result).isNotNull()
        assertThat(result!!.playerKind).isEqualTo(TorrentPlayerStatusKind.CASTING)
        assertThat(result.transferKind).isEqualTo(TorrentTransferStatusKind.COMPLETED)
        assertThat(result.activeRouteName).isEqualTo("Living Room TV")
    }

    @Test
    fun `resolve reports PLAYING_LOCAL when active item is playing locally`() {
        val result = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_READY, progressPercent = 25),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = true,
            isPlaying = true,
            isCasting = false
        )

        assertThat(result!!.playerKind).isEqualTo(TorrentPlayerStatusKind.PLAYING_LOCAL)
        assertThat(result.transferKind).isEqualTo(TorrentTransferStatusKind.DOWNLOADING)
    }

    @Test
    fun `resolve reports PAUSED player and COMPLETED torrent matching In-App Downloads`() {
        val result = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100, numSeeds = 0, numPeers = 0),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = true,
            isPlaying = false,
            isCasting = false
        )

        assertThat(result!!.playerKind).isEqualTo(TorrentPlayerStatusKind.PAUSED)
        assertThat(result.transferKind).isEqualTo(TorrentTransferStatusKind.COMPLETED)
        assertThat(result.progressPercent).isEqualTo(100)
        assertThat(result.numSeeds).isEqualTo(0)
        assertThat(result.numPeers).isEqualTo(0)
    }

    @Test
    fun `resolve reports READY player when completed or ready and not active`() {
        val readyResult = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_READY, progressPercent = 20),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )
        val completedResult = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )

        assertThat(readyResult!!.playerKind).isEqualTo(TorrentPlayerStatusKind.READY)
        assertThat(completedResult!!.playerKind).isEqualTo(TorrentPlayerStatusKind.READY)
        assertThat(completedResult.transferKind).isEqualTo(TorrentTransferStatusKind.COMPLETED)
    }

    @Test
    fun `resolve reports WAITING player during buffering queued or early downloading`() {
        val buffering = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_BUFFERING, progressPercent = 15),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )
        val earlyDownload = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_DOWNLOADING, progressPercent = 5, numSeeds = 2, numPeers = 1),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )

        assertThat(buffering!!.playerKind).isEqualTo(TorrentPlayerStatusKind.WAITING)
        assertThat(earlyDownload!!.playerKind).isEqualTo(TorrentPlayerStatusKind.WAITING)
        assertThat(earlyDownload.transferKind).isEqualTo(TorrentTransferStatusKind.DOWNLOADING)
    }

    @Test
    fun `resolve reports IDLE player and PAUSED or FAILED torrent states`() {
        val paused = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_PAUSED, progressPercent = 30, numSeeds = 5, numPeers = 2),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )
        val failed = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_FAILED, progressPercent = 12),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )

        assertThat(paused!!.playerKind).isEqualTo(TorrentPlayerStatusKind.IDLE)
        assertThat(paused.transferKind).isEqualTo(TorrentTransferStatusKind.PAUSED)
        assertThat(paused.progressPercent).isEqualTo(30)

        assertThat(failed!!.playerKind).isEqualTo(TorrentPlayerStatusKind.IDLE)
        assertThat(failed.transferKind).isEqualTo(TorrentTransferStatusKind.FAILED)
    }

    @Test
    fun `resolve reports STALLED when active transfer has zero seeds and zero peers`() {
        val stalled = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_DOWNLOADING, progressPercent = 5, numSeeds = 0, numPeers = 0),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )

        assertThat(stalled!!.transferKind).isEqualTo(TorrentTransferStatusKind.STALLED)
    }

    @Test
    fun `resolve reports STALLED when STATE_READY has zero seeds peers and download speed`() {
        val readyStalled = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_READY, progressPercent = 25, numSeeds = 0, numPeers = 0),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )

        assertThat(readyStalled!!.playerKind).isEqualTo(TorrentPlayerStatusKind.READY)
        assertThat(readyStalled.transferKind).isEqualTo(TorrentTransferStatusKind.STALLED)
    }

    @Test
    fun `resolve reports DOWNLOADING when STATE_READY has zero seeds and peers but positive speed`() {
        val buffer = TorrentBufferState(
            infoHash = "HASH123",
            title = "Inception",
            state = TorrentDownloadService.STATE_READY,
            readyProgress = 1.0f,
            totalProgress = 0.25f,
            downloadSpeedBytes = 512_000L,
            numSeeds = 0,
            numPeers = 0
        )

        val readyActive = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_READY, progressPercent = 25, numSeeds = 0, numPeers = 0),
            activeBuffer = buffer,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )

        assertThat(readyActive!!.playerKind).isEqualTo(TorrentPlayerStatusKind.READY)
        assertThat(readyActive.transferKind).isEqualTo(TorrentTransferStatusKind.DOWNLOADING)
    }

    @Test
    fun `resolve keeps COMPLETED even when seeds peers and speed are all zero`() {
        val completed = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_COMPLETED, progressPercent = 100, numSeeds = 0, numPeers = 0),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )
        val readyFull = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_READY, progressPercent = 100, numSeeds = 0, numPeers = 0),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )

        assertThat(completed!!.transferKind).isEqualTo(TorrentTransferStatusKind.COMPLETED)
        assertThat(readyFull!!.transferKind).isEqualTo(TorrentTransferStatusKind.COMPLETED)
    }

    @Test
    fun `resolve overrides persisted Room values with live matching activeBuffer`() {
        val buffer = TorrentBufferState(
            infoHash = "HASH123",
            title = "Inception",
            state = TorrentDownloadService.STATE_DOWNLOADING,
            readyProgress = 0.8f,
            totalProgress = 0.62f,
            downloadSpeedBytes = 4_200_000L,
            numSeeds = 48,
            numPeers = 19
        )

        val snapshot = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_QUEUED, progressPercent = 5, numSeeds = 0, numPeers = 0),
            activeBuffer = buffer,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )

        assertThat(snapshot).isNotNull()
        assertThat(snapshot!!.progressPercent).isEqualTo(62)
        assertThat(snapshot.numSeeds).isEqualTo(48)
        assertThat(snapshot.numPeers).isEqualTo(19)
        assertThat(snapshot.downloadSpeedBytes).isEqualTo(4_200_000L)
        assertThat(snapshot.transferKind).isEqualTo(TorrentTransferStatusKind.DOWNLOADING)
        assertThat(snapshot.playerKind).isEqualTo(TorrentPlayerStatusKind.IDLE)
    }

    @Test
    fun `resolve maps STATE_CHECKING to CHECKING kinds rather than STALLED`() {
        val buffer = TorrentBufferState(
            infoHash = "hash123",
            title = "Inception",
            state = TorrentDownloadService.STATE_CHECKING,
            readyProgress = 0.05f,
            totalProgress = 0.42f,
            downloadSpeedBytes = 0L,
            numSeeds = 0,
            numPeers = 0
        )

        val snapshot = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_CHECKING, progressPercent = 42, numSeeds = 0, numPeers = 0),
            activeBuffer = buffer,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false
        )

        assertThat(snapshot).isNotNull()
        assertThat(snapshot!!.playerKind).isEqualTo(TorrentPlayerStatusKind.CHECKING)
        assertThat(snapshot.transferKind).isEqualTo(TorrentTransferStatusKind.CHECKING)
        assertThat(snapshot.progressPercent).isEqualTo(42)
        assertThat(snapshot.numSeeds).isEqualTo(0)
        assertThat(snapshot.numPeers).isEqualTo(0)
    }

    @Test
    fun `resolve attaches failureReason on STATE_FAILED and omits it on healthy states`() {
        val failed = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_FAILED, progressPercent = 18),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false,
            failureReason = "Insufficient storage space"
        )
        val downloading = TorrentCardStatusResolver.resolve(
            download = download(state = TorrentDownloadService.STATE_DOWNLOADING, progressPercent = 18, numSeeds = 5, numPeers = 2),
            activeBuffer = null,
            releaseHash = "hash123",
            isCurrentPlayerItem = false,
            isPlaying = false,
            isCasting = false,
            failureReason = "Insufficient storage space"
        )

        assertThat(failed!!.transferKind).isEqualTo(TorrentTransferStatusKind.FAILED)
        assertThat(failed.errorMessage).isEqualTo("Insufficient storage space")
        assertThat(downloading!!.errorMessage).isNull()
    }
}
