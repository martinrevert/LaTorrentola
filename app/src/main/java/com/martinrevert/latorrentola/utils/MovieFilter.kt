package com.martinrevert.latorrentola.utils

import com.martinrevert.latorrentola.model.YTS.Movie

/** Applies the user's language, torrent quality, and rating constraints to movie results. */
object MovieFilter {
    /** Set of movie IDs known to be miscataloged, corrupted, or invalid from upstream YTS. */
    val EXCLUDED_MOVIE_IDS = setOf(
        59301 // "From the Ashes" (2027) - miscataloged in YTS
    )

    /**
     * Filters optional [movies] using comma-separated excluded languages and optional criteria.
     *
     * @param movies Source movies; `null` produces an empty list.
     * @param excludedLanguages Comma-separated language codes to exclude.
     * @param selectedQuality Optional torrent quality; `All` disables quality filtering.
     * @param minimumRating Optional lower rating bound; `null` or zero disables it.
     * @return Movies matching every active criterion.
     */
    fun filterMovies(
        movies: List<Movie>?,
        excludedLanguages: String,
        selectedQuality: String? = null,
        minimumRating: Float? = null,
        requireOfficialMovieRelease: Boolean = false
    ): List<Movie> {
        if (movies == null) return emptyList()
        
        val excludedList = excludedLanguages.split(",")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            
        return movies.filter { movie ->
            // Exclude known miscataloged movies from upstream
            if (movie.id in EXCLUDED_MOVIE_IDS) {
                return@filter false
            }

            // Filter by language
            val movieLang = movie.language?.lowercase() ?: ""
            val langMatch = excludedList.isEmpty() || !excludedList.contains(movieLang)
            
            // Filter by quality
            val officialReleaseMatch = !requireOfficialMovieRelease || movie.torrents.orEmpty().any { torrent ->
                !torrent.hash.isNullOrBlank() &&
                    TorrentioMetadataParser.isOfficialMovieRelease(torrent.type)
            }

            val qualityMatch = if (selectedQuality == null || selectedQuality == "All") {
                true
            } else {
                movie.torrents?.any { torrent ->
                    (!requireOfficialMovieRelease ||
                        (!torrent.hash.isNullOrBlank() && TorrentioMetadataParser.isOfficialMovieRelease(torrent.type))) &&
                    when (selectedQuality) {
                        "1080p.x265" -> torrent.quality == "1080p" && torrent.type == "x265"
                        else -> torrent.quality == selectedQuality
                    }
                } ?: false
            }

            val ratingMatch = minimumRating == null || minimumRating <= 0f ||
                (movie.rating?.toDoubleOrNull()?.let { it >= minimumRating.toDouble() } ?: false)
            
            langMatch && qualityMatch && ratingMatch && officialReleaseMatch
        }
    }
}
