package com.martinrevert.latorrentola.network

import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.TMDB.TmdbMoviePage
import com.martinrevert.latorrentola.model.TMDB.TmdbMovieSummary
import com.martinrevert.latorrentola.model.YTS.Data
import com.martinrevert.latorrentola.model.YTS.Movie
import com.martinrevert.latorrentola.model.YTS.MovieDetails
import com.martinrevert.latorrentola.model.YTS.Torrent
import com.martinrevert.latorrentola.model.torrent.TorrentRelease
import com.martinrevert.latorrentola.model.torrent.VideoQualityGroup
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test

class MovieCatalogRepositoryTest {

    private val tmdbRepository: TmdbRepository = mockk(relaxed = true)
    private val ytsRepository: YtsRepository = mockk(relaxed = true)
    private val torrentioRepository: TorrentioRepository = mockk(relaxed = true)
    private val repository = MovieCatalogRepository(tmdbRepository, ytsRepository, torrentioRepository)

    @Test
    fun `explicit search keeps TMDB movies even when no release is verified`() = runTest {
        val tmdbMovie = TmdbMovieSummary(
            id = 42,
            title = "TMDB title",
            originalTitle = "Original title",
            releaseDate = "2024-01-01",
            voteAverage = 7.5
        )
        coEvery { tmdbRepository.searchMovies("query", null, 1) } returns
            TmdbMoviePage(page = 1, totalPages = 2, results = listOf(tmdbMovie))
        coEvery { tmdbRepository.getMovieImdbIdStrict(42) } returns "tt1234567"

        val result = repository.searchMovies("query", 1)

        assertThat(result.hasMore).isTrue()
        assertThat(result.movies).hasSize(1)
        assertThat(result.movies.single().id).isEqualTo(-42)
        assertThat(result.movies.single().imdbCode).isEqualTo("tt1234567")
        assertThat(result.movies.single().title).isEqualTo("TMDB title")
        assertThat(result.movies.single().tmdbId).isEqualTo(42)
        assertThat(result.movies.single().torrents).isNull()
        coVerify(exactly = 1) { tmdbRepository.searchMovies("query", null, 1) }
        coVerify(exactly = 0) { ytsRepository.searchMovies(any(), any()) }
        coVerify(exactly = 0) { torrentioRepository.getMovieTorrentsStrict(any()) }
    }

    @Test
    fun `home catalog excludes camera-only releases and keeps official web releases`() = runTest {
        val recentReleaseDate = java.time.LocalDate.now().minusDays(1).toString()
        coEvery { tmdbRepository.getPopularMovies(1) } returns TmdbMoviePage(
            results = listOf(
                TmdbMovieSummary(id = 84, title = "Camera-only", releaseDate = recentReleaseDate),
                TmdbMovieSummary(id = 85, title = "Official", releaseDate = recentReleaseDate),
                TmdbMovieSummary(id = 88, title = "Old popular", releaseDate = "2020-01-01")
            )
        )
        coEvery { tmdbRepository.getNowPlayingMovies(1) } returns TmdbMoviePage(
            results = listOf(
                TmdbMovieSummary(id = 89, title = "Old now playing", releaseDate = "2020-01-01")
            )
        )
        coEvery { tmdbRepository.getMovieImdbIdStrict(84) } returns "tt1234584"
        coEvery { tmdbRepository.getMovieImdbIdStrict(85) } returns "tt1234585"
        coEvery { tmdbRepository.getMovieImdbIdStrict(89) } returns "tt1234589"
        coEvery { ytsRepository.searchMovies("tt1234584", 1) } returns MovieDetails(
            data = Data(movies = listOf(Movie(
                id = 840,
                imdbCode = "tt1234584",
                torrents = listOf(Torrent(hash = "cam-hash", type = "camrip"))
            )))
        )
        coEvery { ytsRepository.searchMovies("tt1234585", 1) } returns MovieDetails(
            data = Data(movies = listOf(Movie(
                id = 850,
                imdbCode = "tt1234585",
                torrents = listOf(Torrent(hash = "web-hash", type = "web"))
            )))
        )
        coEvery { torrentioRepository.getMovieTorrentsStrict("tt1234584") } returns listOf(
            TorrentRelease(
                hash = "cam-torrentio",
                title = "Example.Movie.2025.1080p.TS",
                qualityGroup = VideoQualityGroup.FHD_1080P,
                resolutionLabel = "1080p",
                audioCodec = "AAC"
            )
        )
        coEvery { torrentioRepository.getMovieTorrentsStrict("tt1234585") } returns emptyList()

        val result = repository.getHomeMovies(page = 1, forceRefresh = true)

        assertThat(result.movies.map { it.imdbCode }).containsExactly("tt1234585")
        coVerify(exactly = 0) { tmdbRepository.getMovieImdbIdStrict(88) }
        coVerify(exactly = 0) { tmdbRepository.getMovieImdbIdStrict(89) }
    }

    @Test
    fun `TMDB results without an IMDb id are excluded without title-based matching`() = runTest {
        coEvery { tmdbRepository.searchMovies("query", null, 1) } returns TmdbMoviePage(
            results = listOf(TmdbMovieSummary(id = 85, title = "No IMDb"))
        )
        coEvery { tmdbRepository.getMovieImdbIdStrict(85) } returns null

        val result = repository.searchMovies("query", 1)

        assertThat(result.movies).isEmpty()
        coVerify(exactly = 0) { ytsRepository.searchMovies(any(), any()) }
        coVerify(exactly = 0) { torrentioRepository.getMovieTorrentsStrict(any()) }
    }

    @Test
    fun `availability errors are not mistaken for movies without torrents`() = runTest {
        coEvery { tmdbRepository.getPopularMovies(1) } returns TmdbMoviePage(
            results = listOf(TmdbMovieSummary(id = 86, title = "Unknown availability", releaseDate = "2026-01-01"))
        )
        coEvery { tmdbRepository.getNowPlayingMovies(1) } returns TmdbMoviePage(results = emptyList())
        coEvery { tmdbRepository.getMovieImdbIdStrict(86) } returns "tt1234586"
        coEvery { ytsRepository.searchMovies("tt1234586", 1) } throws IllegalStateException("YTS unavailable")
        coEvery { torrentioRepository.getMovieTorrentsStrict("tt1234586") } throws IllegalStateException("Torrentio unavailable")

        val exception = runCatching { repository.getHomeMovies(1, forceRefresh = true) }.exceptionOrNull()

        assertThat(exception).isInstanceOf(MovieAvailabilityException::class.java)
    }

    @Test
    fun `one failed provider and one empty provider remains unverified`() = runTest {
        coEvery { tmdbRepository.getPopularMovies(1) } returns TmdbMoviePage(
            results = listOf(TmdbMovieSummary(id = 87, title = "Unverified availability", releaseDate = "2026-01-01"))
        )
        coEvery { tmdbRepository.getNowPlayingMovies(1) } returns TmdbMoviePage(results = emptyList())
        coEvery { tmdbRepository.getMovieImdbIdStrict(87) } returns "tt1234587"
        coEvery { ytsRepository.searchMovies("tt1234587", 1) } throws IllegalStateException("YTS unavailable")
        coEvery { torrentioRepository.getMovieTorrentsStrict("tt1234587") } returns emptyList()

        val exception = runCatching { repository.getHomeMovies(1, forceRefresh = true) }.exceptionOrNull()

        assertThat(exception).isInstanceOf(MovieAvailabilityException::class.java)
    }

    @Test
    fun `isWithinHomeMovieRecencyWindow parses full, year-month, and year-only dates`() {
        val today = java.time.LocalDate.of(2025, 6, 15)
        assertThat(isWithinHomeMovieRecencyWindow("2024-05-10", today)).isTrue()
        assertThat(isWithinHomeMovieRecencyWindow("2024-05", today)).isTrue()
        assertThat(isWithinHomeMovieRecencyWindow("2024", today)).isTrue()
        assertThat(isWithinHomeMovieRecencyWindow("2020", today)).isFalse()
        assertThat(isWithinHomeMovieRecencyWindow(null, today)).isFalse()
        assertThat(isWithinHomeMovieRecencyWindow("invalid", today)).isFalse()
    }

    @Test
    fun `searchMovies recovers when a single candidate throws an exception`() = runTest {
        val validCandidate = TmdbMovieSummary(id = 1, title = "Valid Movie")
        val failingCandidate = TmdbMovieSummary(id = 2, title = "Failing Movie")

        coEvery { tmdbRepository.searchMovies("query", null, 1) } returns TmdbMoviePage(
            page = 1, totalPages = 1, results = listOf(validCandidate, failingCandidate)
        )
        coEvery { tmdbRepository.getMovieImdbIdStrict(1) } returns "tt0000001"
        coEvery { tmdbRepository.getMovieImdbIdStrict(2) } throws IllegalStateException("TMDB failure")

        val result = repository.searchMovies("query", 1)

        assertThat(result.movies).hasSize(1)
        assertThat(result.movies.single().title).isEqualTo("Valid Movie")
    }
}
