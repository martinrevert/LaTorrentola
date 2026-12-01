package com.martinrevert.latorrentola.model.TMDB

import com.google.gson.annotations.SerializedName
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Result returned by TMDB `find/{external_id}` endpoint.
 *
 * @property movieResults Matching movies for the provided external ID.
 * @property tvResults Matching TV series for the provided external ID.
 */
@Serializable
data class TmdbFindResponse(
    @SerializedName("movie_results")
    @SerialName("movie_results")
    val movieResults: List<TmdbMovieResult>? = null,

    @SerializedName("tv_results")
    @SerialName("tv_results")
    val tvResults: List<TmdbTvSummary>? = null
)

/**
 * Movie summary returned in a TMDB find query.
 *
 * @property id TMDB movie identifier.
 * @property title Movie title.
 * @property originalTitle Original movie title.
 * @property overview Movie synopsis.
 * @property posterPath Relative poster image path.
 * @property backdropPath Relative backdrop image path.
 * @property releaseDate Release date in ISO format.
 * @property voteAverage TMDB average user rating.
 * @property voteCount Number of TMDB user ratings.
 * @property genreIds Genre identifiers included in list results.
 * @property originalLanguage Original language code.
 */
@Serializable
data class TmdbMovieResult(
    @SerializedName("id")
    @SerialName("id")
    val id: Int,

    @SerializedName("title")
    @SerialName("title")
    val title: String? = null,

    @SerializedName("original_title")
    @SerialName("original_title")
    val originalTitle: String? = null,

    @SerializedName("overview")
    @SerialName("overview")
    val overview: String? = null,

    @SerializedName("poster_path")
    @SerialName("poster_path")
    val posterPath: String? = null,

    @SerializedName("backdrop_path")
    @SerialName("backdrop_path")
    val backdropPath: String? = null,

    @SerializedName("release_date")
    @SerialName("release_date")
    val releaseDate: String? = null,

    @SerializedName("vote_average")
    @SerialName("vote_average")
    val voteAverage: Double? = null,

    @SerializedName("vote_count")
    @SerialName("vote_count")
    val voteCount: Int? = null,

    @SerializedName("genre_ids")
    @SerialName("genre_ids")
    val genreIds: List<Int>? = emptyList(),

    @SerializedName("original_language")
    @SerialName("original_language")
    val originalLanguage: String? = null
) {
    /** Full-size poster image URL, or `null` when no poster is available. */
    val fullPosterUrl: String?
        get() = posterPath?.takeIf(String::isNotBlank)?.let { "https://image.tmdb.org/t/p/w500$it" }

    /** Full-size backdrop image URL, or `null` when no backdrop is available. */
    val fullBackdropUrl: String?
        get() = backdropPath?.takeIf(String::isNotBlank)?.let { "https://image.tmdb.org/t/p/w1280$it" }

    /** Four-digit year of the movie release date. */
    val releaseYear: String
        get() = releaseDate.orEmpty().take(4)
}

/**
 * Credits response for a TMDB movie.
 *
 * @property id TMDB movie identifier.
 * @property cast Cast members in the movie.
 * @property crew Crew members in the movie (directors, writers, etc.).
 */
@Serializable
data class TmdbMovieCreditsResponse(
    @SerializedName("id")
    @SerialName("id")
    val id: Int? = null,

    @SerializedName("cast")
    @SerialName("cast")
    val cast: List<TmdbMovieCastMember>? = null,

    @SerializedName("crew")
    @SerialName("crew")
    val crew: List<TmdbMovieCrewMember>? = null
)

/**
 * A crew member in a TMDB movie.
 *
 * @property id TMDB person identifier.
 * @property name Person display name.
 * @property job Role name (e.g., "Director", "Producer").
 * @property department Department name (e.g., "Directing").
 * @property profilePath Relative path to profile image.
 */
@Serializable
data class TmdbMovieCrewMember(
    @SerializedName("id")
    @SerialName("id")
    val id: Int = 0,

    @SerializedName("name")
    @SerialName("name")
    val name: String? = null,

    @SerializedName("job")
    @SerialName("job")
    val job: String? = null,

    @SerializedName("department")
    @SerialName("department")
    val department: String? = null,

    @SerializedName("profile_path")
    @SerialName("profile_path")
    val profilePath: String? = null
)

/**
 * A production company associated with a TMDB movie.
 *
 * @property id TMDB company identifier.
 * @property name Company display name.
 * @property logoPath Relative path to company logo image.
 * @property originCountry Country of origin code.
 */
@Serializable
data class TmdbProductionCompany(
    @SerializedName("id")
    @SerialName("id")
    val id: Int = 0,

    @SerializedName("name")
    @SerialName("name")
    val name: String? = null,

    @SerializedName("logo_path")
    @SerialName("logo_path")
    val logoPath: String? = null,

    @SerializedName("origin_country")
    @SerialName("origin_country")
    val originCountry: String? = null
) {
    /** Full logo image URL, or `null` if unavailable. */
    val fullLogoUrl: String?
        get() = logoPath?.takeIf(String::isNotBlank)?.let { "https://image.tmdb.org/t/p/w300$it" }
}

/** A genre associated with a TMDB movie. */
@Serializable
data class TmdbMovieGenre(
    @SerializedName("id")
    @SerialName("id")
    val id: Int,

    @SerializedName("name")
    @SerialName("name")
    val name: String? = null
)

/**
 * Detailed movie record returned by TMDB `/movie/{id}` with appended credits.
 */
@Serializable
data class TmdbMovieDetails(
    @SerializedName("id")
    @SerialName("id")
    val id: Int,

    @SerializedName("title")
    @SerialName("title")
    val title: String? = null,

    @SerializedName("overview")
    @SerialName("overview")
    val overview: String? = null,

    @SerializedName("poster_path")
    @SerialName("poster_path")
    val posterPath: String? = null,

    @SerializedName("backdrop_path")
    @SerialName("backdrop_path")
    val backdropPath: String? = null,

    @SerializedName("release_date")
    @SerialName("release_date")
    val releaseDate: String? = null,

    @SerializedName("vote_average")
    @SerialName("vote_average")
    val voteAverage: Double? = null,

    @SerializedName("vote_count")
    @SerialName("vote_count")
    val voteCount: Int? = null,

    @SerializedName("genres")
    @SerialName("genres")
    val genres: List<TmdbMovieGenre>? = emptyList(),

    @SerializedName("production_companies")
    @SerialName("production_companies")
    val productionCompanies: List<TmdbProductionCompany>? = null,

    @SerializedName("credits")
    @SerialName("credits")
    val credits: TmdbMovieCreditsResponse? = null,

    @SerializedName("images")
    @SerialName("images")
    val images: TmdbImagesResponse? = null
) {
    val fullPosterUrl: String?
        get() = posterPath?.takeIf(String::isNotBlank)?.let { "https://image.tmdb.org/t/p/w500$it" }

    val fullBackdropUrl: String?
        get() = backdropPath?.takeIf(String::isNotBlank)?.let { "https://image.tmdb.org/t/p/w1280$it" }

    val releaseYear: String
        get() = releaseDate.orEmpty().take(4)

    val director: String?
        get() = credits?.crew?.firstOrNull { it.job.equals("Director", ignoreCase = true) }?.name

    val studioLogoUrl: String?
        get() = productionCompanies?.firstOrNull { !it.logoPath.isNullOrBlank() }?.fullLogoUrl

    val studioName: String?
        get() = productionCompanies?.firstOrNull { !it.logoPath.isNullOrBlank() }?.name
            ?: productionCompanies?.firstOrNull()?.name

    val logoUrl: String?
        get() = images?.bestLogoUrl
}

/**
 * An image entry (such as a transparent title logo) from TMDB image collections.
 */
@Serializable
data class TmdbImageItem(
    @SerializedName("file_path")
    @SerialName("file_path")
    val filePath: String? = null,

    @SerializedName("aspect_ratio")
    @SerialName("aspect_ratio")
    val aspectRatio: Double? = null,

    @SerializedName("height")
    @SerialName("height")
    val height: Int? = null,

    @SerializedName("width")
    @SerialName("width")
    val width: Int? = null,

    @SerializedName("iso_639_1")
    @SerialName("iso_639_1")
    val iso6391: String? = null,

    @SerializedName("vote_average")
    @SerialName("vote_average")
    val voteAverage: Double? = null,

    @SerializedName("vote_count")
    @SerialName("vote_count")
    val voteCount: Int? = null
) {
    /** Full URL to the logo image (original if svg, w500 otherwise). */
    val fullUrl: String?
        get() = filePath?.takeIf(String::isNotBlank)?.let {
            if (it.endsWith(".svg", ignoreCase = true)) {
                "https://image.tmdb.org/t/p/original$it"
            } else {
                "https://image.tmdb.org/t/p/w500$it"
            }
        }
}

/**
 * Image collections (logos, backdrops, posters) associated with a TMDB movie.
 */
@Serializable
data class TmdbImagesResponse(
    @SerializedName("id")
    @SerialName("id")
    val id: Int? = null,

    @SerializedName("logos")
    @SerialName("logos")
    val logos: List<TmdbImageItem>? = null,

    @SerializedName("backdrops")
    @SerialName("backdrops")
    val backdrops: List<TmdbImageItem>? = null,

    @SerializedName("posters")
    @SerialName("posters")
    val posters: List<TmdbImageItem>? = null
) {
    /** Resolves the best logo: prioritizing the device language, then English, then language-neutral, then highest votes. */
    val bestLogoUrl: String?
        get() = getBestLogoUrl()

    fun getBestLogoUrl(preferredLanguage: String? = null): String? {
        val list = logos?.filter { !it.filePath.isNullOrBlank() } ?: return null
        if (list.isEmpty()) return null
        val targetLang = preferredLanguage?.takeIf(String::isNotBlank)?.lowercase(Locale.ROOT)
            ?: Locale.getDefault().language.lowercase(Locale.ROOT)
        return (list.filter { it.iso6391?.lowercase(Locale.ROOT) == targetLang }.maxByOrNull { it.voteAverage ?: 0.0 }
            ?: (if (targetLang != "en") list.filter { it.iso6391?.lowercase(Locale.ROOT) == "en" }.maxByOrNull { it.voteAverage ?: 0.0 } else null)
            ?: list.filter { it.iso6391.isNullOrBlank() }.maxByOrNull { it.voteAverage ?: 0.0 }
            ?: list.maxByOrNull { it.voteAverage ?: 0.0 }
            ?: list.firstOrNull())?.fullUrl
    }
}

/**
 * A cast member in a TMDB movie.
 *
 * @property id TMDB person identifier.
 * @property name Person display name.
 * @property character Character name portrayed in the movie.
 * @property profilePath Relative path to profile image.
 * @property order Cast order index.
 */
@Serializable
data class TmdbMovieCastMember(
    @SerializedName("id")
    @SerialName("id")
    val id: Int,

    @SerializedName("name")
    @SerialName("name")
    val name: String? = null,

    @SerializedName("character")
    @SerialName("character")
    val character: String? = null,

    @SerializedName("profile_path")
    @SerialName("profile_path")
    val profilePath: String? = null,

    @SerializedName("order")
    @SerialName("order")
    val order: Int? = null
) {
    /** Profile image URL, or `null` if unavailable. */
    val fullProfileUrl: String?
        get() = profilePath?.let { "https://image.tmdb.org/t/p/w185$it" }
}

/**
 * Summary of a TMDB movie returned by discovery or search endpoints.
 *
 * @property id TMDB movie identifier.
 * @property title Localized movie title.
 * @property originalTitle Original movie title.
 * @property overview Movie synopsis.
 * @property posterPath Relative poster image path.
 * @property backdropPath Relative backdrop image path.
 * @property releaseDate Release date in ISO format.
 * @property voteAverage TMDB average user rating.
 * @property voteCount Number of TMDB user ratings.
 * @property popularity TMDB popularity score.
 * @property genreIds Genre identifiers included in list results.
 * @property originalLanguage Original language code.
 */
@Serializable
data class TmdbMovieSummary(
    @SerializedName("id")
    @SerialName("id")
    val id: Int,

    @SerializedName("title")
    @SerialName("title")
    val title: String? = null,

    @SerializedName("original_title")
    @SerialName("original_title")
    val originalTitle: String? = null,

    @SerializedName("overview")
    @SerialName("overview")
    val overview: String? = null,

    @SerializedName("poster_path")
    @SerialName("poster_path")
    val posterPath: String? = null,

    @SerializedName("backdrop_path")
    @SerialName("backdrop_path")
    val backdropPath: String? = null,

    @SerializedName("release_date")
    @SerialName("release_date")
    val releaseDate: String? = null,

    @SerializedName("vote_average")
    @SerialName("vote_average")
    val voteAverage: Double? = null,

    @SerializedName("vote_count")
    @SerialName("vote_count")
    val voteCount: Int? = null,

    @SerializedName("popularity")
    @SerialName("popularity")
    val popularity: Double? = null,

    @SerializedName("genre_ids")
    @SerialName("genre_ids")
    val genreIds: List<Int>? = emptyList(),

    @SerializedName("original_language")
    @SerialName("original_language")
    val originalLanguage: String? = null
) {
    /** Full-size poster image URL, or `null` when no poster is available. */
    val fullPosterUrl: String?
        get() = posterPath?.takeIf(String::isNotBlank)?.let { "https://image.tmdb.org/t/p/w500$it" }

    /** Full-size backdrop image URL, or `null` when no backdrop is available. */
    val fullBackdropUrl: String?
        get() = backdropPath?.takeIf(String::isNotBlank)?.let { "https://image.tmdb.org/t/p/w1280$it" }

    /** Four-digit year of the movie release date. */
    val releaseYear: String
        get() = releaseDate.orEmpty().take(4)
}

/** Paginated list of TMDB movies returned by discovery. */
@Serializable
data class TmdbMoviePage(
    @SerializedName("page")
    @SerialName("page")
    val page: Int = 1,

    @SerializedName("total_pages")
    @SerialName("total_pages")
    val totalPages: Int = 1,

    @SerializedName("total_results")
    @SerialName("total_results")
    val totalResults: Int = 0,

    @SerializedName("results")
    @SerialName("results")
    val results: List<TmdbMovieSummary>? = emptyList()
)
