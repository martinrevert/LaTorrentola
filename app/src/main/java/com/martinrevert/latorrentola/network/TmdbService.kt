package com.martinrevert.latorrentola.network

import com.martinrevert.latorrentola.model.TMDB.TmdbActorDetail
import com.martinrevert.latorrentola.model.TMDB.TmdbFindResponse
import com.martinrevert.latorrentola.model.TMDB.TmdbImagesResponse
import com.martinrevert.latorrentola.model.TMDB.TmdbMovieCreditsResponse
import com.martinrevert.latorrentola.model.TMDB.TmdbMovieDetails
import com.martinrevert.latorrentola.model.TMDB.TmdbMovieExternalIds
import com.martinrevert.latorrentola.model.TMDB.TmdbMoviePage
import com.martinrevert.latorrentola.model.TMDB.TmdbSearchPersonResponse
import com.martinrevert.latorrentola.model.TMDB.TmdbTvExternalIds
import com.martinrevert.latorrentola.model.TMDB.TmdbTvGenrePage
import com.martinrevert.latorrentola.model.TMDB.TmdbTvPage
import com.martinrevert.latorrentola.model.TMDB.TmdbTvSeasonDetails
import com.martinrevert.latorrentola.model.TMDB.TmdbTvSummary
import com.martinrevert.latorrentola.model.TMDB.TmdbVideosResponse
import com.martinrevert.latorrentola.model.TMDB.TmdbWatchProvidersResponse
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/** Retrofit endpoints for TMDB people, movie identifiers, and television catalogs. */
interface TmdbService {
    /** Searches TMDB for people matching [query]. */
    @GET("search/person")
    suspend fun searchPerson(
        @Query("api_key") apiKey: String,
        @Query("query") query: String,
        @Query("page") page: Int = 1,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbSearchPersonResponse

    /** Searches TMDB for TV series matching [query]. */
    @GET("search/tv")
    suspend fun searchTv(
        @Query("api_key") apiKey: String,
        @Query("query") query: String,
        @Query("page") page: Int = 1,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvPage

    /** Searches TMDB for movies matching [query], optionally filtered by release [year]. */
    @GET("search/movie")
    suspend fun searchMovies(
        @Query("api_key") apiKey: String,
        @Query("query") query: String,
        @Query("year") year: Int? = null,
        @Query("page") page: Int = 1,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbMoviePage

    /** Retrieves a page of popular movies. */
    @GET("movie/popular")
    suspend fun getPopularMovies(
        @Query("api_key") apiKey: String,
        @Query("page") page: Int,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbMoviePage

    /** Retrieves a page of movies currently in theaters. */
    @GET("movie/now_playing")
    suspend fun getNowPlayingMovies(
        @Query("api_key") apiKey: String,
        @Query("page") page: Int,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbMoviePage

    /** Retrieves a person's details and requested appended response data. */
    @GET("person/{person_id}")
    suspend fun getPersonDetail(
        @Path("person_id") personId: Int,
        @Query("api_key") apiKey: String,
        @Query("append_to_response") appendToResponse: String = "combined_credits",
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbActorDetail

    /** Retrieves external identifiers associated with a TMDB movie. */
    @GET("movie/{movie_id}/external_ids")
    suspend fun getMovieExternalIds(
        @Path("movie_id") movieId: Int,
        @Query("api_key") apiKey: String
    ): TmdbMovieExternalIds

    /** Finds TMDB objects matching an external ID (such as an IMDb title ID). */
    @GET("find/{external_id}")
    suspend fun findByExternalId(
        @Path("external_id") externalId: String,
        @Query("api_key") apiKey: String,
        @Query("external_source") externalSource: String = "imdb_id",
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbFindResponse

    /** Retrieves cast and crew credits for a TMDB movie. */
    @GET("movie/{movie_id}/credits")
    suspend fun getMovieCredits(
        @Path("movie_id") movieId: Int,
        @Query("api_key") apiKey: String,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbMovieCreditsResponse

    /** Retrieves full details for a TMDB movie including production companies, logos, and credits. */
    @GET("movie/{movie_id}")
    suspend fun getMovieDetails(
        @Path("movie_id") movieId: Int,
        @Query("api_key") apiKey: String,
        @Query("append_to_response") appendToResponse: String = "credits,images",
        @Query("include_image_language") includeImageLanguage: String = TmdbLanguage.imageLanguages(),
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbMovieDetails

    /** Retrieves a movie's poster metadata without loading appended credits or image collections. */
    @GET("movie/{movie_id}")
    suspend fun getMoviePosterMetadata(
        @Path("movie_id") movieId: Int,
        @Query("api_key") apiKey: String,
        @Query("language") language: String = TmdbLanguage.ENGLISH
    ): TmdbMovieDetails

    /** Retrieves image collections (including movie logos) for a TMDB movie. */
    @GET("movie/{movie_id}/images")
    suspend fun getMovieImages(
        @Path("movie_id") movieId: Int,
        @Query("api_key") apiKey: String,
        @Query("include_image_language") includeImageLanguage: String = TmdbLanguage.imageLanguages()
    ): TmdbImagesResponse

    /** Retrieves a page of TV series airing during the next seven days. */
    @GET("tv/on_the_air")
    suspend fun getOnTheAirTv(
        @Query("api_key") apiKey: String,
        @Query("page") page: Int,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvPage

    /** Retrieves a page of series airing today. */
    @GET("tv/airing_today")
    suspend fun getAiringTodayTv(
        @Query("api_key") apiKey: String,
        @Query("page") page: Int,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvPage

    /** Retrieves a page of series ordered by popularity. */
    @GET("tv/popular")
    suspend fun getPopularTv(
        @Query("api_key") apiKey: String,
        @Query("page") page: Int,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvPage

    /** Retrieves a page of series ordered by TMDB rating. */
    @GET("tv/top_rated")
    suspend fun getTopRatedTv(
        @Query("api_key") apiKey: String,
        @Query("page") page: Int,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvPage

    /** Retrieves the available television genres. */
    @GET("genre/tv/list")
    suspend fun getTvGenres(
        @Query("api_key") apiKey: String,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvGenrePage

    /** Retrieves a sorted page of TV series matching [genreId]. */
    @GET("discover/tv")
    suspend fun discoverTvByGenre(
        @Query("api_key") apiKey: String,
        @Query("with_genres") genreId: Int,
        @Query("sort_by") sortBy: String,
        @Query("page") page: Int,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvPage

    /** Retrieves a sorted page of movies available on the specified OTT [providerId]. */
    @GET("discover/movie")
    suspend fun discoverMoviesByProvider(
        @Query("api_key") apiKey: String,
        @Query("with_watch_providers") providerId: Int,
        @Query("watch_region") watchRegion: String,
        @Query("sort_by") sortBy: String,
        @Query("page") page: Int,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbMoviePage

    /** Retrieves a sorted page of TV series available on the specified OTT [providerId]. */
    @GET("discover/tv")
    suspend fun discoverTvByProvider(
        @Query("api_key") apiKey: String,
        @Query("with_watch_providers") providerId: Int,
        @Query("watch_region") watchRegion: String,
        @Query("sort_by") sortBy: String,
        @Query("page") page: Int,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvPage

    /** Retrieves movie streaming providers available on TMDB. */
    @GET("watch/providers/movie")
    suspend fun getMovieWatchProviders(
        @Query("api_key") apiKey: String,
        @Query("watch_region") watchRegion: String? = null,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbWatchProvidersResponse

    /** Retrieves TV series streaming providers available on TMDB. */
    @GET("watch/providers/tv")
    suspend fun getTvWatchProviders(
        @Query("api_key") apiKey: String,
        @Query("watch_region") watchRegion: String? = null,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbWatchProvidersResponse

    /** Retrieves TV series details, seasons, aggregate cast, and videos. */
    @GET("tv/{series_id}")
    suspend fun getTvDetails(
        @Path("series_id") seriesId: Int,
        @Query("api_key") apiKey: String,
        @Query("append_to_response") appendToResponse: String = "aggregate_credits,videos",
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvSummary

    /**
     * Retrieves lightweight TV series metadata (seasons, air schedule, and external IDs)
     * without heavy aggregate cast or video payloads, optimized for watch-progress computation.
     */
    @GET("tv/{series_id}")
    suspend fun getTvProgressSummary(
        @Path("series_id") seriesId: Int,
        @Query("api_key") apiKey: String,
        @Query("append_to_response") appendToResponse: String = "external_ids",
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvSummary

    /** Retrieves a series' poster metadata in English without the full detail payload. */
    @GET("tv/{series_id}")
    suspend fun getTvPosterMetadata(
        @Path("series_id") seriesId: Int,
        @Query("api_key") apiKey: String,
        @Query("language") language: String = TmdbLanguage.ENGLISH
    ): TmdbTvSummary

    /** Retrieves episode listings and metadata for one season. */
    @GET("tv/{series_id}/season/{season_number}")
    suspend fun getTvSeasonDetails(
        @Path("series_id") seriesId: Int,
        @Path("season_number") seasonNumber: Int,
        @Query("api_key") apiKey: String,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbTvSeasonDetails

    /** Retrieves external identifiers associated with a TMDB TV series. */
    @GET("tv/{series_id}/external_ids")
    suspend fun getTvExternalIds(
        @Path("series_id") seriesId: Int,
        @Query("api_key") apiKey: String
    ): TmdbTvExternalIds

    /** Retrieves image collections (including TV series logos) for a TMDB television series. */
    @GET("tv/{series_id}/images")
    suspend fun getTvImages(
        @Path("series_id") seriesId: Int,
        @Query("api_key") apiKey: String,
        @Query("include_image_language") includeImageLanguage: String = TmdbLanguage.imageLanguages()
    ): TmdbImagesResponse

    /** Retrieves video collections (including trailers and teasers) for a TMDB television series. */
    @GET("tv/{series_id}/videos")
    suspend fun getTvVideos(
        @Path("series_id") seriesId: Int,
        @Query("api_key") apiKey: String,
        @Query("language") language: String = TmdbLanguage.current()
    ): TmdbVideosResponse
}
