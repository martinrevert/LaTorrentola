package com.martinrevert.latorrentola.network

import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.database.TvGenreDao
import com.martinrevert.latorrentola.database.TvProgressCacheDao
import com.martinrevert.latorrentola.database.TvProgressCacheEntity
import com.martinrevert.latorrentola.model.TMDB.TmdbActorDetail
import com.martinrevert.latorrentola.model.TMDB.TmdbCastCredit
import com.martinrevert.latorrentola.model.TMDB.TmdbCreditsResponse
import com.martinrevert.latorrentola.model.TMDB.TmdbCrewCredit
import com.martinrevert.latorrentola.model.TMDB.TmdbImageItem
import com.martinrevert.latorrentola.model.TMDB.TmdbImagesResponse
import com.martinrevert.latorrentola.model.TMDB.TmdbMoviePage
import com.martinrevert.latorrentola.model.TMDB.TmdbMovieSummary
import com.martinrevert.latorrentola.model.TMDB.TmdbPersonResult
import com.martinrevert.latorrentola.model.TMDB.TmdbSearchPersonResponse
import com.martinrevert.latorrentola.model.TMDB.TmdbTvExternalIds
import com.martinrevert.latorrentola.model.TMDB.TmdbTvPage
import com.martinrevert.latorrentola.model.TMDB.TmdbTvSeason
import com.martinrevert.latorrentola.model.TMDB.TmdbTvSummary
import com.martinrevert.latorrentola.model.TMDB.TmdbVideoItem
import com.martinrevert.latorrentola.model.TMDB.TmdbVideosResponse
import com.martinrevert.latorrentola.model.TMDB.TmdbWatchProvider
import com.martinrevert.latorrentola.model.TMDB.TmdbWatchProvidersResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import java.util.Locale
import org.junit.Before
import org.junit.Test

class TmdbRepositoryTest {

    private lateinit var repository: TmdbRepository
    private val tmdbService: TmdbService = mockk()
    private val tvGenreDao: TvGenreDao = mockk(relaxed = true)
    private val tvProgressCacheDao: TvProgressCacheDao = mockk(relaxed = true)

    @Before
    fun setUp() {
        coEvery { tvProgressCacheDao.get(any()) } returns null
        coEvery { tvProgressCacheDao.getByIds(any()) } returns emptyList()
        coEvery { tvProgressCacheDao.getByImdbIds(any()) } returns emptyList()
        repository = TmdbRepository(tmdbService, tvGenreDao, tvProgressCacheDao)
    }

    @Test
    fun `getTvImdbId rethrows coroutine cancellation`() = runTest {
        val cancellation = CancellationException("cancelled")
        coEvery {
            tmdbService.getTvExternalIds(seriesId = 403, apiKey = any())
        } throws cancellation

        val thrown = try {
            repository.getTvImdbId(403)
            null
        } catch (e: CancellationException) {
            e
        }

        assertThat(thrown).isSameInstanceAs(cancellation)
    }

    @Test
    fun `findTvSeriesByImdbId rethrows coroutine cancellation`() = runTest {
        val cancellation = CancellationException("cancelled")
        coEvery {
            tmdbService.findByExternalId(externalId = "tt0000403", apiKey = any())
        } throws cancellation

        val thrown = try {
            repository.findTvSeriesByImdbId("tt0000403")
            null
        } catch (e: CancellationException) {
            e
        }

        assertThat(thrown).isSameInstanceAs(cancellation)
    }

    @Test
    fun `getTvImdbId replaces a conflicting cached identity with TMDB external ID`() = runTest {
        coEvery {
            tmdbService.getTvProgressSummary(
                seriesId = 403,
                apiKey = any(),
                appendToResponse = "external_ids",
                language = any()
            )
        } returns TmdbTvSummary(id = 403, imdbId = "tt0000999", numberOfEpisodes = 2)
        coEvery {
            tmdbService.getTvExternalIds(seriesId = 403, apiKey = any())
        } returns TmdbTvExternalIds(id = 403, imdbId = "tt0000403")

        repository.getTvProgressSummary(seriesId = 403, forceRefresh = true)
        val imdbId = repository.getTvImdbId(403)

        assertThat(imdbId).isEqualTo("0000403")
        assertThat(repository.getCachedTvProgressSummary(403)?.effectiveImdbId).isEqualTo("tt0000403")
    }

    @Test
    fun `getMovieWatchProviders fetches and sorts providers by display priority`() = runTest {
        val rawProviders = listOf(
            TmdbWatchProvider(providerId = 119, providerName = "Prime Video", displayPriority = 5),
            TmdbWatchProvider(providerId = 8, providerName = "Netflix", displayPriority = 1)
        )
        val mockResponse = TmdbWatchProvidersResponse(results = rawProviders)
        coEvery {
            tmdbService.getMovieWatchProviders(apiKey = any(), watchRegion = "US")
        } returns mockResponse

        val result = repository.getMovieWatchProviders("US")

        assertThat(result.map { it.providerId }).containsExactly(8, 119).inOrder()
        coVerify(exactly = 1) {
            tmdbService.getMovieWatchProviders(apiKey = any(), watchRegion = "US")
        }
    }

    @Test
    fun `getTvWatchProviders fetches and sorts providers by display priority`() = runTest {
        val rawProviders = listOf(
            TmdbWatchProvider(providerId = 337, providerName = "Disney+", displayPriority = 3),
            TmdbWatchProvider(providerId = 8, providerName = "Netflix", displayPriority = 1)
        )
        val mockResponse = TmdbWatchProvidersResponse(results = rawProviders)
        coEvery {
            tmdbService.getTvWatchProviders(apiKey = any(), watchRegion = "ES")
        } returns mockResponse

        val result = repository.getTvWatchProviders("ES")

        assertThat(result.map { it.providerId }).containsExactly(8, 337).inOrder()
        coVerify(exactly = 1) {
            tmdbService.getTvWatchProviders(apiKey = any(), watchRegion = "ES")
        }
    }

    @Test
    fun `discoverMoviesByProvider forwards parameters to tmdbService`() = runTest {
        val mockPage = TmdbMoviePage(
            page = 1,
            totalPages = 5,
            totalResults = 100,
            results = listOf(
                TmdbMovieSummary(id = 101, title = "Mock Movie", releaseDate = "2024-05-10")
            )
        )
        coEvery {
            tmdbService.discoverMoviesByProvider(
                apiKey = any(),
                providerId = 8,
                watchRegion = "US",
                sortBy = "popularity.desc",
                page = 1,
                language = any()
            )
        } returns mockPage

        val result = repository.discoverMoviesByProvider(
            providerId = 8,
            region = "US",
            sortBy = "popularity.desc",
            page = 1
        )

        assertThat(result).isEqualTo(mockPage)
        coVerify {
            tmdbService.discoverMoviesByProvider(
                apiKey = any(),
                providerId = 8,
                watchRegion = "US",
                sortBy = "popularity.desc",
                page = 1,
                language = any()
            )
        }
    }

    @Test
    fun `discoverTvByProvider forwards parameters to tmdbService`() = runTest {
        val mockPage = TmdbTvPage(
            page = 2,
            totalPages = 10,
            totalResults = 200,
            results = listOf(
                TmdbTvSummary(id = 202, name = "Mock TV Series", firstAirDate = "2023-09-15")
            )
        )
        coEvery {
            tmdbService.discoverTvByProvider(
                apiKey = any(),
                providerId = 337,
                watchRegion = "AR",
                sortBy = "first_air_date.desc",
                page = 2,
                language = any()
            )
        } returns mockPage

        val result = repository.discoverTvByProvider(
            providerId = 337,
            region = "AR",
            sortBy = "first_air_date.desc",
            page = 2
        )

        assertThat(result).isEqualTo(mockPage)
        coVerify {
            tmdbService.discoverTvByProvider(
                apiKey = any(),
                providerId = 337,
                watchRegion = "AR",
                sortBy = "first_air_date.desc",
                page = 2,
                language = any()
            )
        }
    }

    @Test
    fun `searchMovies keeps localized metadata and takes poster path from English response`() = runTest {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("es-ES"))
        try {
            coEvery {
                tmdbService.searchMovies(
                    apiKey = any(),
                    query = "pelicula",
                    year = null,
                    page = 1,
                    language = "es-ES"
                )
            } returns TmdbMoviePage(
                results = listOf(TmdbMovieSummary(id = 42, title = "Título en español", posterPath = "/poster_es.jpg"))
            )
            coEvery {
                tmdbService.searchMovies(
                    apiKey = any(),
                    query = "pelicula",
                    year = null,
                    page = 1,
                    language = TmdbLanguage.ENGLISH
                )
            } returns TmdbMoviePage(
                results = listOf(TmdbMovieSummary(id = 42, title = "English title", posterPath = "/poster_en.jpg"))
            )

            val result = repository.searchMovies("pelicula")
            val movie = result.results.orEmpty().single()

            assertThat(movie.title).isEqualTo("Título en español")
            assertThat(movie.posterPath).isEqualTo("/poster_en.jpg")
            coVerify(exactly = 1) {
                tmdbService.searchMovies(apiKey = any(), query = "pelicula", year = null, page = 1, language = "es-ES")
            }
            coVerify(exactly = 1) {
                tmdbService.searchMovies(
                    apiKey = any(),
                    query = "pelicula",
                    year = null,
                    page = 1,
                    language = TmdbLanguage.ENGLISH
                )
            }
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun `searchMovies omits localized poster when English response has no poster`() = runTest {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("es-ES"))
        try {
            coEvery {
                tmdbService.searchMovies(
                    apiKey = any(),
                    query = "pelicula",
                    year = null,
                    page = 1,
                    language = "es-ES"
                )
            } returns TmdbMoviePage(
                results = listOf(TmdbMovieSummary(id = 42, title = "Título en español", posterPath = "/poster_es.jpg"))
            )
            coEvery {
                tmdbService.searchMovies(
                    apiKey = any(),
                    query = "pelicula",
                    year = null,
                    page = 1,
                    language = TmdbLanguage.ENGLISH
                )
            } returns TmdbMoviePage(
                results = listOf(TmdbMovieSummary(id = 42, title = "English title"))
            )

            val movie = repository.searchMovies("pelicula").results.orEmpty().single()

            assertThat(movie.title).isEqualTo("Título en español")
            assertThat(movie.posterPath).isNull()
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun `getTvDetails keeps localized series data and English series and season posters`() = runTest {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("es-ES"))
        try {
            coEvery {
                tmdbService.getTvDetails(
                    seriesId = 1399,
                    apiKey = any(),
                    appendToResponse = "aggregate_credits,videos",
                    language = "es-ES"
                )
            } returns TmdbTvSummary(
                id = 1399,
                name = "Serie en español",
                posterPath = "/serie_es.jpg",
                seasons = listOf(TmdbTvSeason(id = 1, seasonNumber = 1, posterPath = "/season_es.jpg"))
            )
            coEvery {
                tmdbService.getTvDetails(
                    seriesId = 1399,
                    apiKey = any(),
                    appendToResponse = "aggregate_credits,videos",
                    language = TmdbLanguage.ENGLISH
                )
            } returns TmdbTvSummary(
                id = 1399,
                name = "English series",
                posterPath = "/serie_en.jpg",
                seasons = listOf(TmdbTvSeason(id = 1, seasonNumber = 1, posterPath = "/season_en.jpg"))
            )

            val result = repository.getTvDetails(1399)

            assertThat(result.name).isEqualTo("Serie en español")
            assertThat(result.posterPath).isEqualTo("/serie_en.jpg")
            assertThat(result.seasons?.single()?.posterPath).isEqualTo("/season_en.jpg")
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun `English poster refresh for saved favorites is cached`() = runTest {
        coEvery {
            tmdbService.getMoviePosterMetadata(
                movieId = 42,
                apiKey = any(),
                language = TmdbLanguage.ENGLISH
            )
        } returns com.martinrevert.latorrentola.model.TMDB.TmdbMovieDetails(
            id = 42,
            posterPath = "/poster_en.jpg"
        )
        coEvery {
            tmdbService.getTvPosterMetadata(
                seriesId = 1399,
                apiKey = any(),
                language = TmdbLanguage.ENGLISH
            )
        } returns TmdbTvSummary(id = 1399, posterPath = "/series_en.jpg")

        assertThat(repository.getEnglishMoviePosterPath(42)).isEqualTo("/poster_en.jpg")
        assertThat(repository.getEnglishMoviePosterPath(42)).isEqualTo("/poster_en.jpg")
        assertThat(repository.getEnglishTvPosterPath(1399)).isEqualTo("/series_en.jpg")
        assertThat(repository.getEnglishTvPosterPath(1399)).isEqualTo("/series_en.jpg")

        coVerify(exactly = 1) {
            tmdbService.getMoviePosterMetadata(movieId = 42, apiKey = any(), language = TmdbLanguage.ENGLISH)
        }
        coVerify(exactly = 1) {
            tmdbService.getTvPosterMetadata(seriesId = 1399, apiKey = any(), language = TmdbLanguage.ENGLISH)
        }
    }

    @Test
    fun `findMovieByImdbId returns cached movie result on second call`() = runTest {
        val movieResult = com.martinrevert.latorrentola.model.TMDB.TmdbMovieResult(
            id = 550,
            title = "Fight Club",
            backdropPath = "/backdrop.jpg"
        )
        val mockResponse = com.martinrevert.latorrentola.model.TMDB.TmdbFindResponse(
            movieResults = listOf(movieResult)
        )
        coEvery {
            tmdbService.findByExternalId(
                externalId = "tt0137523",
                apiKey = any(),
                externalSource = any(),
                language = any()
            )
        } returns mockResponse

        val firstCall = repository.findMovieByImdbId("0137523")
        val secondCall = repository.findMovieByImdbId("tt0137523")

        assertThat(firstCall).isEqualTo(movieResult)
        assertThat(secondCall).isEqualTo(movieResult)
        coVerify(exactly = 1) {
            tmdbService.findByExternalId(
                externalId = "tt0137523",
                apiKey = any(),
                externalSource = any(),
                language = any()
            )
        }
    }

    @Test
    fun `getMovieLogo fetches from tmdbService and caches result`() = runTest {
        val logos = listOf(
            TmdbImageItem(filePath = "/logo_es.png", iso6391 = "es"),
            TmdbImageItem(filePath = "/logo_en.png", iso6391 = "en")
        )
        val imagesResponse = TmdbImagesResponse(id = 550, logos = logos)
        coEvery {
            tmdbService.getMovieImages(
                movieId = 550,
                apiKey = any(),
                includeImageLanguage = any()
            )
        } returns imagesResponse

        val logoFirst = repository.getMovieLogo(550)
        val logoSecond = repository.getMovieLogo(550)

        assertThat(logoFirst).isNotNull()
        assertThat(logoSecond).isEqualTo(logoFirst)
        coVerify(exactly = 1) {
            tmdbService.getMovieImages(movieId = 550, apiKey = any(), includeImageLanguage = any())
        }
    }

    @Test
    fun `getMovieLogo caches negative result when no logo exists`() = runTest {
        val emptyImagesResponse = TmdbImagesResponse(id = 700, logos = emptyList())
        coEvery {
            tmdbService.getMovieImages(
                movieId = 700,
                apiKey = any(),
                includeImageLanguage = any()
            )
        } returns emptyImagesResponse

        val logoFirst = repository.getMovieLogo(700)
        val logoSecond = repository.getMovieLogo(700)

        assertThat(logoFirst).isNull()
        assertThat(logoSecond).isNull()
        coVerify(exactly = 1) {
            tmdbService.getMovieImages(movieId = 700, apiKey = any(), includeImageLanguage = any())
        }
    }

    @Test
    fun `bestLogoUrl prioritizes preferred language over fallback`() {
        val logos = listOf(
            TmdbImageItem(filePath = "/logo_es.png", iso6391 = "es"),
            TmdbImageItem(filePath = "/logo_en.png", iso6391 = "en"),
            TmdbImageItem(filePath = "/logo_neutral.png", iso6391 = null)
        )
        val imagesResponse = TmdbImagesResponse(id = 123, logos = logos)

        val esLogo = imagesResponse.getBestLogoUrl("es")
        val enLogo = imagesResponse.getBestLogoUrl("en")
        val frLogo = imagesResponse.getBestLogoUrl("fr")

        assertThat(esLogo).isEqualTo("https://image.tmdb.org/t/p/w500/logo_es.png")
        assertThat(enLogo).isEqualTo("https://image.tmdb.org/t/p/w500/logo_en.png")
        assertThat(frLogo).isEqualTo("https://image.tmdb.org/t/p/w500/logo_en.png")
    }

    @Test
    fun `bestLogoUrl selects highest voted logo within same language tier`() {
        val logos = listOf(
            TmdbImageItem(filePath = "/logo_en_low.png", iso6391 = "en", voteAverage = 3.2),
            TmdbImageItem(filePath = "/logo_en_high.png", iso6391 = "en", voteAverage = 8.9),
            TmdbImageItem(filePath = "/logo_en_mid.png", iso6391 = "en", voteAverage = 5.0)
        )
        val imagesResponse = TmdbImagesResponse(id = 456, logos = logos)

        val selectedLogo = imagesResponse.getBestLogoUrl("en")
        assertThat(selectedLogo).isEqualTo("https://image.tmdb.org/t/p/w500/logo_en_high.png")
    }

    @Test
    fun `getTvSeriesLogo caches positive result across calls`() = runTest {
        val logos = listOf(TmdbImageItem(filePath = "/tv_logo.png", iso6391 = "en"))
        val imagesResponse = TmdbImagesResponse(id = 1399, logos = logos)
        coEvery {
            tmdbService.getTvImages(
                seriesId = 1399,
                apiKey = any(),
                includeImageLanguage = any()
            )
        } returns imagesResponse

        val logoFirst = repository.getTvSeriesLogo(1399)
        val logoSecond = repository.getTvSeriesLogo(1399)

        assertThat(logoFirst).isNotNull()
        assertThat(logoSecond).isEqualTo(logoFirst)
        coVerify(exactly = 1) {
            tmdbService.getTvImages(seriesId = 1399, apiKey = any(), includeImageLanguage = any())
        }
    }

    @Test
    fun `getTvSeriesLogo caches negative result when no logo exists`() = runTest {
        val emptyImagesResponse = TmdbImagesResponse(id = 2000, logos = emptyList())
        coEvery {
            tmdbService.getTvImages(
                seriesId = 2000,
                apiKey = any(),
                includeImageLanguage = any()
            )
        } returns emptyImagesResponse

        val logoFirst = repository.getTvSeriesLogo(2000)
        val logoSecond = repository.getTvSeriesLogo(2000)

        assertThat(logoFirst).isNull()
        assertThat(logoSecond).isNull()
        coVerify(exactly = 1) {
            tmdbService.getTvImages(seriesId = 2000, apiKey = any(), includeImageLanguage = any())
        }
    }

    @Test
    fun `getTvSeriesTrailer caches positive result across calls`() = runTest {
        val videos = listOf(
            TmdbVideoItem(key = "trailer_key_1", site = "YouTube", type = "Trailer", official = true, iso6391 = "en")
        )
        val response = TmdbVideosResponse(id = 1399, results = videos)
        coEvery {
            tmdbService.getTvVideos(
                seriesId = 1399,
                apiKey = any(),
                language = any()
            )
        } returns response

        val trailerFirst = repository.getTvSeriesTrailer(1399)
        val trailerSecond = repository.getTvSeriesTrailer(1399)

        assertThat(trailerFirst).isEqualTo("trailer_key_1")
        assertThat(trailerSecond).isEqualTo("trailer_key_1")
        coVerify(exactly = 1) {
            tmdbService.getTvVideos(seriesId = 1399, apiKey = any(), language = any())
        }
    }

    @Test
    fun `getBestTrailerKey prioritizes official YouTube trailers matching language`() {
        val videos = listOf(
            TmdbVideoItem(key = "clip_es", site = "YouTube", type = "Clip", official = true, iso6391 = "es"),
            TmdbVideoItem(key = "trailer_en", site = "YouTube", type = "Trailer", official = true, iso6391 = "en"),
            TmdbVideoItem(key = "trailer_es", site = "YouTube", type = "Trailer", official = true, iso6391 = "es"),
            TmdbVideoItem(key = "vimeo_trailer", site = "Vimeo", type = "Trailer", official = true, iso6391 = "es")
        )
        val response = TmdbVideosResponse(id = 100, results = videos)

        assertThat(response.getBestTrailerKey("es")).isEqualTo("trailer_es")
        assertThat(response.getBestTrailerKey("fr")).isEqualTo("trailer_en")
    }

    @Test
    fun `getActorDetails combines directing and acting credits sorted descending`() = runTest {
        val mockDetail = TmdbActorDetail(
            id = 525,
            name = "Christopher Nolan",
            combinedCredits = TmdbCreditsResponse(
                cast = emptyList(),
                crew = listOf(
                    TmdbCrewCredit(id = 157336, title = "Interstellar", releaseDate = "2014-11-05", job = "Director", mediaType = "movie"),
                    TmdbCrewCredit(id = 872585, title = "Oppenheimer", releaseDate = "2023-07-21", job = "Director", mediaType = "movie"),
                    TmdbCrewCredit(id = 27205, title = "Inception", releaseDate = "2010-07-16", job = "Director", mediaType = "movie"),
                    TmdbCrewCredit(id = 99999, title = "Unrelated Role", releaseDate = "2000-01-01", job = "Producer", department = "Production", mediaType = "movie")
                )
            )
        )

        coEvery {
            tmdbService.getPersonDetail(
                personId = 525,
                apiKey = any(),
                appendToResponse = "combined_credits",
                language = any()
            )
        } returns mockDetail

        val result = repository.getActorDetails(525)

        assertThat(result.isSuccess).isTrue()
        val actor = result.getOrThrow()
        val castCredits = actor.combinedCredits?.cast.orEmpty()
        assertThat(castCredits.map { it.id }).containsExactly(872585, 157336, 27205).inOrder()
        assertThat(castCredits.map { it.character }).containsExactly("Director", "Director", "Director").inOrder()
    }

    @Test
    fun `getActorDetails keeps localized biography and uses English posters for cast and crew`() = runTest {
        val previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("es-ES"))
        try {
            val localized = TmdbActorDetail(
                id = 525,
                name = "Christopher Nolan",
                biography = "Biografía en español",
                combinedCredits = TmdbCreditsResponse(
                    cast = listOf(
                        TmdbCastCredit(id = 100, title = "Película", posterPath = "/poster-es.jpg", mediaType = "movie")
                    ),
                    crew = listOf(
                        TmdbCrewCredit(id = 200, title = "Otra película", posterPath = "/crew-es.jpg", job = "Director", mediaType = "movie")
                    )
                )
            )
            val english = TmdbActorDetail(
                id = 525,
                name = "Christopher Nolan",
                biography = "English biography",
                combinedCredits = TmdbCreditsResponse(
                    cast = listOf(
                        TmdbCastCredit(id = 100, title = "Movie", posterPath = "/poster-en.jpg", mediaType = "movie")
                    ),
                    crew = listOf(
                        TmdbCrewCredit(id = 200, title = "Other movie", posterPath = "/crew-en.jpg", job = "Director", mediaType = "movie")
                    )
                )
            )
            coEvery {
                tmdbService.getPersonDetail(525, any(), "combined_credits", "es-ES")
            } returns localized
            coEvery {
                tmdbService.getPersonDetail(525, any(), "combined_credits", "en-US")
            } returns english

            val result = repository.getActorDetails(525).getOrThrow()

            assertThat(result.biography).isEqualTo("Biografía en español")
            assertThat(result.combinedCredits?.cast?.first { it.id == 100 }?.posterPath).isEqualTo("/poster-en.jpg")
            assertThat(result.combinedCredits?.crew?.single()?.posterPath).isEqualTo("/crew-en.jpg")
        } finally {
            Locale.setDefault(previousLocale)
        }
    }

    @Test
    fun `getTvProgressSummary uses lightweight endpoint caches in memory and persists to Room`() = runTest {
        val summary = TmdbTvSummary(
            id = 400,
            name = "Severance",
            status = "Returning Series",
            seasons = listOf(TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 9, airDate = "2022-02-18")),
            externalIds = TmdbTvExternalIds(imdbId = "tt11280740")
        )
        coEvery {
            tmdbService.getTvProgressSummary(
                seriesId = 400,
                apiKey = any(),
                appendToResponse = "external_ids",
                language = any()
            )
        } returns summary

        val first = repository.getTvProgressSummary(400)
        val second = repository.getTvProgressSummary(400)

        assertThat(first.id).isEqualTo(400)
        assertThat(second).isEqualTo(first)
        assertThat(repository.getCachedTvProgressSummary(400)).isEqualTo(first)
        coVerify(exactly = 1) {
            tmdbService.getTvProgressSummary(seriesId = 400, apiKey = any(), appendToResponse = "external_ids", language = any())
        }
        coVerify(exactly = 0) {
            tmdbService.getTvDetails(any(), any(), any(), any())
        }
        coVerify(exactly = 1) {
            tvProgressCacheDao.upsert(match { it.seriesId == 400 && it.imdbId == "tt11280740" })
        }
    }

    @Test
    fun `getTvProgressSummary returns fresh persisted Room cache with zero network calls`() = runTest {
        val persistedSummary = TmdbTvSummary(
            id = 1399,
            imdbId = "tt0944947",
            name = "Game of Thrones",
            status = "Ended",
            inProduction = false,
            seasons = listOf(TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 10, airDate = "2011-04-17"))
        )
        coEvery { tvProgressCacheDao.get(1399) } returns TvProgressCacheEntity.from(persistedSummary)

        val result = repository.getTvProgressSummary(1399)

        assertThat(result.id).isEqualTo(1399)
        assertThat(result.seasons).hasSize(1)
        coVerify(exactly = 0) {
            tmdbService.getTvProgressSummary(any(), any(), any(), any())
        }
    }

    @Test
    fun `getTvProgressSummary falls back to stale Room record when network refresh fails offline`() = runTest {
        val staleSummary = TmdbTvSummary(
            id = 777,
            imdbId = "tt0777777",
            name = "Offline Show",
            status = "Returning Series",
            inProduction = true,
            seasons = listOf(TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 8, airDate = "2023-01-01"))
        )
        val expiredTimestamp = System.currentTimeMillis() - (24L * 60L * 60L * 1000L)
        coEvery { tvProgressCacheDao.get(777) } returns TvProgressCacheEntity.from(staleSummary, cachedAt = expiredTimestamp)
        coEvery {
            tmdbService.getTvProgressSummary(seriesId = 777, apiKey = any(), appendToResponse = any(), language = any())
        } throws RuntimeException("No internet connection")

        val result = repository.getTvProgressSummary(777)

        assertThat(result.id).isEqualTo(777)
        assertThat(result.seasons).hasSize(1)
        assertThat(repository.getCachedTvProgressSummary(777)).isNull()

        val refreshedSummary = staleSummary.copy(
            seasons = listOf(
                TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 8, airDate = "2023-01-01"),
                TmdbTvSeason(id = 2, seasonNumber = 2, episodeCount = 10, airDate = "2025-01-01")
            )
        )
        coEvery {
            tmdbService.getTvProgressSummary(seriesId = 777, apiKey = any(), appendToResponse = any(), language = any())
        } returns refreshedSummary

        val retryResult = repository.getTvProgressSummary(777)

        assertThat(retryResult.seasons).hasSize(2)
        assertThat(repository.getCachedTvProgressSummary(777)).isEqualTo(refreshedSummary)
        coVerify(exactly = 2) {
            tmdbService.getTvProgressSummary(seriesId = 777, apiKey = any(), appendToResponse = any(), language = any())
        }
    }

    @Test
    fun `getPersistedTvProgressSummaries batch loads Room entries and only caches fresh entries in memory`() = runTest {
        val now = System.currentTimeMillis()
        val fresh = TvProgressCacheEntity.from(
            TmdbTvSummary(id = 10, name = "Fresh", status = "Returning Series"),
            cachedAt = now
        )
        val stale = TvProgressCacheEntity.from(
            TmdbTvSummary(id = 20, name = "Stale", status = "Returning Series"),
            cachedAt = now - (10L * 60L * 60L * 1000L)
        )
        coEvery { tvProgressCacheDao.getByIds(listOf(10, 20)) } returns listOf(fresh, stale)

        val result = repository.getPersistedTvProgressSummaries(listOf(10, 20))

        assertThat(result).hasSize(2)
        assertThat(result[10]?.isStale).isFalse()
        assertThat(result[20]?.isStale).isTrue()
        assertThat(result[20]?.summary?.name).isEqualTo("Stale")
        assertThat(repository.getCachedTvProgressSummary(10)?.name).isEqualTo("Fresh")
        assertThat(repository.getCachedTvProgressSummary(20)).isNull()
    }

    @Test
    fun `getPersistedTvProgressSummariesByImdbIds hydrates by IMDb ID and skips RAM caching for stale rows`() = runTest {
        val now = System.currentTimeMillis()
        val fresh = TvProgressCacheEntity.from(
            TmdbTvSummary(id = 30, imdbId = "tt0000030", name = "Fresh By IMDb", status = "Returning Series"),
            cachedAt = now
        )
        val stale = TvProgressCacheEntity.from(
            TmdbTvSummary(id = 40, imdbId = "tt0000040", name = "Stale By IMDb", status = "Returning Series"),
            cachedAt = now - (10L * 60L * 60L * 1000L)
        )
        coEvery { tvProgressCacheDao.getByImdbIds(listOf("tt0000030", "tt0000040")) } returns listOf(fresh, stale)

        val result = repository.getPersistedTvProgressSummariesByImdbIds(listOf("tt0000030", "tt0000040"))

        assertThat(result).hasSize(2)
        assertThat(result["tt0000030"]?.isStale).isFalse()
        assertThat(result["tt0000040"]?.isStale).isTrue()
        assertThat(repository.getCachedTvProgressSummary(30)?.name).isEqualTo("Fresh By IMDb")
        assertThat(repository.getCachedTvProgressSummary(40)).isNull()
    }

    @Test
    fun `searchMovies forwards query and optional release year to TmdbService`() = runTest {
        val expected = TmdbMoviePage(
            page = 1,
            totalPages = 1,
            totalResults = 1,
            results = listOf(
                TmdbMovieSummary(
                    id = 8966,
                    title = "Twilight",
                    originalTitle = "Twilight",
                    releaseDate = "2008-11-20"
                )
            )
        )
        coEvery {
            tmdbService.searchMovies(
                apiKey = any(),
                query = "Twilight",
                year = 2008,
                page = 1,
                language = any()
            )
        } returns expected

        val page = repository.searchMovies(query = "Twilight", year = 2008)

        assertThat(page.results).hasSize(1)
        assertThat(page.results?.first()?.id).isEqualTo(8966)
        coVerify(exactly = 1) {
            tmdbService.searchMovies(
                apiKey = any(),
                query = "Twilight",
                year = 2008,
                page = 1,
                language = any()
            )
        }
    }
}
