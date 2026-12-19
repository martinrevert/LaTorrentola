package com.martinrevert.latorrentola.utils

import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.TMDB.TmdbTvEpisode
import com.martinrevert.latorrentola.model.TMDB.TmdbTvSummary
import org.junit.Test

class PlaybackEndFavoritePolicyTest {

    private fun series(status: String?, inProduction: Boolean? = false, last: TmdbTvEpisode? = null) =
        TmdbTvSummary(id = 1, status = status, inProduction = inProduction, lastEpisodeToAir = last)

    private fun episode(season: Int, episode: Int) =
        TmdbTvEpisode(id = 9, episodeNumber = episode, seasonNumber = season)

    @Test
    fun endedSeriesLastEpisode_isOffered() {
        val s = series("Ended", last = episode(3, 10))
        assertThat(PlaybackEndFavoritePolicy.isFinalEpisodeOfEndedSeries(s, 3, 10)).isTrue()
    }

    @Test
    fun endedSeriesNonFinalEpisode_isNotOffered() {
        val s = series("Ended", last = episode(3, 10))
        assertThat(PlaybackEndFavoritePolicy.isFinalEpisodeOfEndedSeries(s, 3, 9)).isFalse()
        assertThat(PlaybackEndFavoritePolicy.isFinalEpisodeOfEndedSeries(s, 2, 10)).isFalse()
    }

    @Test
    fun returningSeries_isNotOffered() {
        val s = series("Returning Series", inProduction = true, last = episode(3, 10))
        assertThat(PlaybackEndFavoritePolicy.isFinalEpisodeOfEndedSeries(s, 3, 10)).isFalse()
    }

    @Test
    fun missingLastEpisode_isNotOffered() {
        val s = series("Ended")
        assertThat(PlaybackEndFavoritePolicy.isFinalEpisodeOfEndedSeries(s, 1, 1)).isFalse()
    }
}
