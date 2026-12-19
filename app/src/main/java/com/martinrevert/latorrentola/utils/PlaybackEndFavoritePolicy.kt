package com.martinrevert.latorrentola.utils

import com.martinrevert.latorrentola.model.TMDB.TmdbTvSummary

/**
 * Decides whether the post-playback "delete downloads" prompt should also offer removing the
 * finished title from the user's favorites.
 */
object PlaybackEndFavoritePolicy {

    /**
     * True when [series] is reported as ended/canceled by TMDB and the finished episode
     * ([seasonNumber]x[episodeNumber]) is its last aired episode, i.e. nothing is left to watch.
     */
    fun isFinalEpisodeOfEndedSeries(
        series: TmdbTvSummary,
        seasonNumber: Int,
        episodeNumber: Int
    ): Boolean {
        if (!series.isSeriesEnded || seasonNumber <= 0 || episodeNumber <= 0) return false
        val last = series.lastEpisodeToAir ?: return false
        return last.seasonNumber == seasonNumber && last.episodeNumber == episodeNumber
    }
}
