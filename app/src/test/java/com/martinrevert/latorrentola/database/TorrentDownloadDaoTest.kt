package com.martinrevert.latorrentola.database

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.service.TorrentDownloadService
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TorrentDownloadDaoTest {

    private lateinit var database: AppDatabase
    private lateinit var dao: TorrentDownloadDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = database.torrentDownloadDao()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun getRecoverable_includesStateCheckingAndExcludesTerminalOrPausedStates() = runTest {
        val checking = sampleDownload("1111111111111111111111111111111111111111", TorrentDownloadService.STATE_CHECKING)
        val queued = sampleDownload("2222222222222222222222222222222222222222", TorrentDownloadService.STATE_QUEUED)
        val paused = sampleDownload("3333333333333333333333333333333333333333", TorrentDownloadService.STATE_PAUSED)
        val failed = sampleDownload("4444444444444444444444444444444444444444", TorrentDownloadService.STATE_FAILED)
        val completed = sampleDownload("5555555555555555555555555555555555555555", TorrentDownloadService.STATE_COMPLETED)

        dao.upsert(checking)
        dao.upsert(queued)
        dao.upsert(paused)
        dao.upsert(failed)
        dao.upsert(completed)

        val recoverableHashes = dao.getRecoverable().map { it.infoHash }

        assertThat(recoverableHashes).containsExactly(checking.infoHash, queued.infoHash)
    }

    private fun sampleDownload(infoHash: String, state: String) = TorrentDownload(
        infoHash = infoHash,
        magnetUri = "magnet:?xt=urn:btih:$infoHash",
        title = "Sample $state",
        state = state,
        progressPercent = 40,
        mediaPath = "/tmp/$infoHash.mkv",
        castWhenReady = false,
        updatedAtMillis = 1_000L
    )
}
