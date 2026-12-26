package com.martinrevert.latorrentola.ui.downloads

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.martinrevert.latorrentola.database.TorrentDownloadDao
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.network.UserLibraryRepository
import com.martinrevert.latorrentola.service.TorrentDownloadService
import com.martinrevert.latorrentola.utils.MediaIdHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Exposes persisted torrent jobs and their lifecycle actions to the download manager. */
@HiltViewModel
class TorrentDownloadsViewModel @Inject constructor(
    torrentDownloadDao: TorrentDownloadDao,
    private val userLibraryRepository: UserLibraryRepository
) : ViewModel() {

    /** All locally managed downloads ordered by their most recent state change. */
    val downloads: StateFlow<List<TorrentDownload>> = torrentDownloadDao.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /**
     * Resolves the saved resume playback position in milliseconds for [download]
     * using its canonical IMDb watch-history key, or `0L` if none or completed.
     */
    suspend fun getResumePositionMs(download: TorrentDownload): Long {
        val episodeMeta = resolveEffectiveEpisodeMetadata(download)
        val mediaId = if (episodeMeta.isEpisode) {
            MediaIdHelper.forEpisode(
                imdbId = download.imdbId,
                seriesId = download.seriesId ?: 0,
                seasonNumber = episodeMeta.seasonNumber,
                episodeNumber = episodeMeta.episodeNumber,
                title = download.title
            )
        } else {
            MediaIdHelper.forMovie(
                imdbId = download.imdbId,
                movieId = download.movieId ?: 0,
                title = download.title
            )
        }
        if (!MediaIdHelper.isCanonical(mediaId)) return 0L
        return try {
            val savedProgress = userLibraryRepository.getPlaybackProgress(mediaId)
            if (savedProgress != null && savedProgress.positionMs > 5_000L && !savedProgress.isCompleted) {
                savedProgress.positionMs
            } else {
                0L
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            0L
        }
    }

    /**
     * Sends a pause or resume request to the download service.
     *
     * @param context Activity context used to reach the explicit service.
     * @param download Job whose active transfer is to be changed.
     */
    fun togglePause(context: Context, download: TorrentDownload) {
        val action = if (
            download.state == TorrentDownloadService.STATE_PAUSED ||
            download.state == TorrentDownloadService.STATE_FAILED
        ) {
            TorrentDownloadService.ACTION_RESUME
        } else {
            TorrentDownloadService.ACTION_PAUSE
        }
        sendCommand(context, action, download.infoHash)
    }

    /**
     * Removes an app-managed torrent and its private payload.
     *
     * @param context Activity context used to reach the explicit service.
     * @param download Job to remove.
     */
    fun delete(context: Context, download: TorrentDownload) {
        sendCommand(context, TorrentDownloadService.ACTION_DELETE, download.infoHash)
    }

    /**
     * Sends an explicit lifecycle command to the foreground torrent service.
     *
     * @param context Context used to start the service.
     * @param action Service action to perform.
     * @param infoHash Stable local torrent job identifier.
     */
    private fun sendCommand(context: Context, action: String, infoHash: String) {
        val intent = Intent(context, TorrentDownloadService::class.java).apply {
            this.action = action
            putExtra(TorrentDownloadService.EXTRA_INFO_HASH, infoHash)
        }
        context.startService(intent)
    }
}
