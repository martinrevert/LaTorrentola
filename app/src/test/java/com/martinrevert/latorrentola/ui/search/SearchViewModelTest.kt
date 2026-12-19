package com.martinrevert.latorrentola.ui.search

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.TMDB.TmdbActorDetail
import com.martinrevert.latorrentola.model.TMDB.TmdbCastCredit
import com.martinrevert.latorrentola.model.TMDB.TmdbCreditsResponse
import com.martinrevert.latorrentola.model.TMDB.TmdbPersonResult
import com.martinrevert.latorrentola.model.TMDB.TmdbTvPage
import com.martinrevert.latorrentola.model.TMDB.TmdbTvSeason
import com.martinrevert.latorrentola.model.TMDB.TmdbTvSummary
import com.martinrevert.latorrentola.model.YTS.Data
import com.martinrevert.latorrentola.model.YTS.Movie
import com.martinrevert.latorrentola.model.YTS.MovieDetails
import com.martinrevert.latorrentola.model.YTS.Torrent
import com.martinrevert.latorrentola.model.user.PlaybackProgress
import com.martinrevert.latorrentola.network.MovieCatalogPage
import com.martinrevert.latorrentola.network.MovieCatalogRepository
import com.martinrevert.latorrentola.network.PersistedTvProgress
import com.martinrevert.latorrentola.network.TmdbRepository
import com.martinrevert.latorrentola.network.TmdbTvFeed
import com.martinrevert.latorrentola.network.UserLibraryRepository
import com.martinrevert.latorrentola.network.YtsRepository
import com.martinrevert.latorrentola.rules.MainDispatcherRule
import com.martinrevert.latorrentola.utils.MediaIdHelper
import com.martinrevert.latorrentola.utils.UiText
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlinx.coroutines.ExperimentalCoroutinesApi

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository: YtsRepository = mockk(relaxed = true)
    private val tmdbRepository: TmdbRepository = mockk(relaxed = true)
    private val movieCatalogRepository: MovieCatalogRepository = mockk(relaxed = true)
    private val userLibraryRepository: UserLibraryRepository = mockk(relaxed = true)
    private val preferenceManager: com.martinrevert.latorrentola.utils.PreferenceManager = mockk(relaxed = true)
    private lateinit var viewModel: SearchViewModel

    @Before
    fun setUp() {
        every { userLibraryRepository.getDownloadedMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(emptyList())
        every { userLibraryRepository.getWatchHistory() } returns flowOf(emptyList())
        every { tmdbRepository.getCachedTvDetails(any()) } returns null
        every { tmdbRepository.getCachedTvProgressSummary(any()) } returns null
        coEvery { tmdbRepository.getPersistedTvProgressSummaries(any()) } returns emptyMap()
        coEvery { tmdbRepository.getPersistedTvProgressSummariesByImdbIds(any()) } returns emptyMap()
        coEvery { tmdbRepository.getTvDetails(any()) } answers { TmdbTvSummary(id = firstArg()) }
        coEvery { tmdbRepository.getTvProgressSummary(any(), any()) } answers { TmdbTvSummary(id = firstArg()) }
        coEvery { movieCatalogRepository.searchMovies(any(), any()) } returns MovieCatalogPage(emptyList(), false)
        every { preferenceManager.getFilteredLanguages() } returns ""
        every { preferenceManager.filteredLanguagesFlow } returns MutableStateFlow("")
        every { preferenceManager.getMinimumRating() } returns 6f
        every { preferenceManager.minimumRatingFlow } returns MutableStateFlow(6f)
        viewModel = SearchViewModel(
            repository,
            tmdbRepository,
            userLibraryRepository,
            preferenceManager,
            movieCatalogRepository,
            mainDispatcherRule.testDispatcher
        )
    }

    @Test
    fun `pure search should not apply minimum IMDb rating`() = runTest {
        val unratedMovie = Movie(id = 1, title = "Search Result", rating = "2.0")
        coEvery { movieCatalogRepository.searchMovies("query", 1) } returns MovieCatalogPage(listOf(unratedMovie), false)

        viewModel.search("query")

        assertThat((viewModel.uiState.value as SearchUiState.Success).movies)
            .containsExactly(unratedMovie)
    }

    @Test
    fun `initial state should be Idle`() {
        assertThat(viewModel.uiState.value).isEqualTo(SearchUiState.Idle)
    }

    @Test
    fun `favorites replace stored localized TMDB posters with English poster paths`() = runTest {
        every { repository.getFavoriteMovies() } returns flowOf(
            listOf(
                Movie(
                    id = 1,
                    tmdbId = 101,
                    title = "Movie",
                    mediumCoverImage = "https://image.tmdb.org/t/p/w500/movie_es.jpg"
                )
            )
        )
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(
            listOf(TmdbTvSummary(id = 202, name = "Series", posterPath = "/series_es.jpg"))
        )
        coEvery { tmdbRepository.getEnglishMoviePosterPath(101) } returns "/movie_en.jpg"
        coEvery { tmdbRepository.getEnglishTvPosterPath(202) } returns "/series_en.jpg"
        viewModel.setFavoritesFilter(FavoritesFilter.ALL)

        viewModel.showFavorites(force = true)
        advanceUntilIdle()

        val state = viewModel.uiState.value as SearchUiState.Success
        assertThat(state.movies.single().mediumCoverImage)
            .isEqualTo("https://image.tmdb.org/t/p/w500/movie_en.jpg")
        assertThat(state.favoriteSeries.single().posterPath).isEqualTo("/series_en.jpg")
        coVerify(exactly = 1) { tmdbRepository.getEnglishMoviePosterPath(101) }
        coVerify(exactly = 1) { tmdbRepository.getEnglishTvPosterPath(202) }
    }

    @Test
    fun `search should update state to Success when results found`() = runTest {
        val movies = listOf(Movie(id = 1, title = "Search Result"))
        coEvery { movieCatalogRepository.searchMovies("query", 1) } returns MovieCatalogPage(movies, false)

        viewModel.search("query")

        val state = viewModel.uiState.value
        assertThat(state).isInstanceOf(SearchUiState.Success::class.java)
        assertThat((state as SearchUiState.Success).movies).hasSize(1)
    }

    @Test
    fun `search with empty results should update state to Empty`() = runTest {
        coEvery { movieCatalogRepository.searchMovies("empty", 1) } returns MovieCatalogPage(emptyList(), false)

        viewModel.search("empty")

        assertThat(viewModel.uiState.value).isEqualTo(SearchUiState.Empty)
    }

    @Test
    fun `searchByGenre should update state to Success`() = runTest {
        val movies = listOf(
            Movie(
                id = 1,
                title = "Genre Movie",
                rating = "7",
                torrents = listOf(Torrent(hash = "official-web", type = "web"))
            ),
            Movie(id = 2, title = "Low-rated genre movie", rating = "5")
        )
        coEvery { repository.searchByGenre("Action", 1, null) } returns MovieDetails(data = Data(movies = movies))

        viewModel.searchByGenre("Action")

        val state = viewModel.uiState.value
        assertThat(state).isInstanceOf(SearchUiState.Success::class.java)
        val results = (state as SearchUiState.Success).movies
        assertThat(results.map { it.title }).containsExactly("Genre Movie")
    }

    @Test
    fun `showFavorites should collect and display favorites`() = runTest {
        val favorites = listOf(Movie(id = 1, title = "Favorite 1", rating = "7"))
        every { repository.getFavoriteMovies() } returns flowOf(favorites)

        viewModel.setFavoritesFilter(FavoritesFilter.ALL)
        viewModel.showFavorites()

        val state = viewModel.uiState.value
        assertThat(state).isInstanceOf(SearchUiState.Success::class.java)
        val success = state as SearchUiState.Success
        assertThat(success.isFavorites).isTrue()
        assertThat(success.movies).hasSize(1)
    }

    @Test
    fun `showFavorites should enrich series without resetting to Loading or double flickering`() = runTest {
        val movie = Movie(id = 1, title = "Fav Movie", rating = "8")
        val unenrichedSeries = TmdbTvSummary(id = 50, imdbId = "tt0050000", name = "Unenriched Series", numberOfEpisodes = null)
        val enrichedSeries = TmdbTvSummary(id = 50, imdbId = "tt0050000", name = "Unenriched Series", numberOfSeasons = 3, numberOfEpisodes = 30)
        val episodeProgress = PlaybackProgress(
            mediaId = "tt0050000_s1_e1",
            title = "Unenriched Series - S01E01",
            positionMs = 500L,
            durationMs = 1000L,
            isEpisode = true
        )

        every { repository.getFavoriteMovies() } returns flowOf(listOf(movie))
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(unenrichedSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(episodeProgress))
        coEvery { tmdbRepository.getTvProgressSummary(50, any()) } returns enrichedSeries

        viewModel.setFavoritesFilter(FavoritesFilter.ALL)
        viewModel.showFavorites()

        val state = viewModel.uiState.value as SearchUiState.Success
        assertThat(state.isFavorites).isTrue()
        assertThat(state.movies).containsExactly(movie)
        assertThat(state.favoriteSeries.single().numberOfEpisodes).isEqualTo(30)
        // Must only subscribe to getFavoriteMovies once (no recursive showFavorites(force = true) restart)
        coVerify(exactly = 1) { repository.getFavoriteMovies() }
        coVerify(exactly = 1) { tmdbRepository.getTvProgressSummary(50, false) }
    }

    @Test
    fun `showFavorites with progress-dependent filter should hold Loading state while seasons are pending, then transition to Success once enriched`() = runTest {
        val unenrichedSeries = TmdbTvSummary(
            id = 50,
            name = "Unenriched Series",
            imdbId = "tt0050000",
            seasons = null,
            numberOfEpisodes = null
        )
        val enrichedSeries = unenrichedSeries.copy(
            seasons = listOf(
                TmdbTvSeason(id = 101, seasonNumber = 1, episodeCount = 10, airDate = "2020-01-01")
            ),
            numberOfSeasons = 1,
            numberOfEpisodes = 10
        )
        val inProgressEpisode = PlaybackProgress(
            mediaId = "tt0050000_s1_e1",
            title = "Unenriched Series - S01E01",
            positionMs = 500L,
            durationMs = 1000L,
            isEpisode = true
        )

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(unenrichedSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(inProgressEpisode))
        coEvery { tmdbRepository.getTvProgressSummary(50, any()) } returns enrichedSeries

        viewModel.setFavoritesFilter(FavoritesFilter.IN_PROGRESS)
        viewModel.showFavorites()

        val state = viewModel.uiState.value
        assertThat(state).isInstanceOf(SearchUiState.Success::class.java)
        val success = state as SearchUiState.Success
        assertThat(success.isFavorites).isTrue()
        assertThat(success.favoriteSeries).hasSize(1)
        assertThat(success.favoriteSeries.single().id).isEqualTo(50)
    }

    @Test
    fun `showFavorites when getTvDetails fails should transition out of Loading and allow retry on force`() = runTest {
        val unenrichedSeries = TmdbTvSummary(
            id = 51,
            name = "Failing Series",
            imdbId = "tt0051000",
            seasons = null,
            numberOfEpisodes = null
        )
        val inProgressEpisode = PlaybackProgress(
            mediaId = "tt0051000_s1_e1",
            title = "Failing Series - S01E01",
            positionMs = 500L,
            durationMs = 1000L,
            isEpisode = true
        )

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(unenrichedSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(inProgressEpisode))
        coEvery { tmdbRepository.getTvProgressSummary(51, any()) } throws java.io.IOException("Network down")

        viewModel.setFavoritesFilter(FavoritesFilter.IN_PROGRESS)
        viewModel.showFavorites()

        // Should not remain stuck on Loading
        val stateAfterFailure = viewModel.uiState.value
        assertThat(stateAfterFailure).isNotEqualTo(SearchUiState.Loading)

        // Force reload after network recovers
        val recoveredSeries = unenrichedSeries.copy(
            seasons = listOf(
                TmdbTvSeason(id = 102, seasonNumber = 1, episodeCount = 10, airDate = "2020-01-01")
            ),
            numberOfSeasons = 1,
            numberOfEpisodes = 10
        )
        coEvery { tmdbRepository.getTvProgressSummary(51, any()) } returns recoveredSeries

        viewModel.showFavorites(force = true)

        val stateAfterRetry = viewModel.uiState.value
        assertThat(stateAfterRetry).isInstanceOf(SearchUiState.Success::class.java)
        val success = stateAfterRetry as SearchUiState.Success
        assertThat(success.favoriteSeries).hasSize(1)
        assertThat(success.favoriteSeries.single().seasons).isNotEmpty()
    }

    @Test
    fun `loadMore should deduplicate and append movies`() = runTest {
        val firstPage = (1..18).map { Movie(id = it, title = "Movie $it") }
        coEvery { movieCatalogRepository.searchMovies("query", 1) } returns MovieCatalogPage(firstPage, true)

        viewModel.search("query")
        assertThat((viewModel.uiState.value as SearchUiState.Success).movies).hasSize(18)

        val secondPage = listOf(
            Movie(id = 1, title = "Movie 1"), // Duplicate
            Movie(id = 19, title = "Movie 19")  // New
        )
        coEvery { movieCatalogRepository.searchMovies("query", 2) } returns MovieCatalogPage(secondPage, false)

        viewModel.loadMore()

        val state = viewModel.uiState.value
        assertThat(state).isInstanceOf(SearchUiState.Success::class.java)
        val success = state as SearchUiState.Success
        assertThat(success.movies).hasSize(19)
        assertThat(success.movies.map { it.id }).contains(19)
    }

    @Test
    fun `error should update state to Error`() = runTest {
        coEvery { movieCatalogRepository.searchMovies(any(), any()) } throws Exception("Search Error")

        viewModel.search("error")

        assertThat(viewModel.uiState.value).isInstanceOf(SearchUiState.Error::class.java)
        assertThat((viewModel.uiState.value as SearchUiState.Error).message)
            .isEqualTo(UiText.DynamicString("Search Error"))
    }

    @Test
    fun `loadMore should filter movies based on preferences`() = runTest {
        val movies = listOf(
            Movie(id = 1, title = "EN", language = "en"),
            Movie(id = 2, title = "ES", language = "es")
        )
        every { preferenceManager.getFilteredLanguages() } returns "es"
        coEvery { movieCatalogRepository.searchMovies("query", 1) } returns MovieCatalogPage(movies, false)

        viewModel.search("query")

        val state = viewModel.uiState.value
        assertThat(state).isInstanceOf(SearchUiState.Success::class.java)
        val successState = state as SearchUiState.Success
        assertThat(successState.movies).hasSize(1)
        assertThat(successState.movies[0].language).isEqualTo("en")
    }

    @Test
    fun `setQuality should not alter the TMDB catalog results`() = runTest {
        val movie = Movie(id = 1)
        coEvery { movieCatalogRepository.searchMovies("query", 1) } returns MovieCatalogPage(listOf(movie), false)
        viewModel.search("query")

        viewModel.setQuality("720p")

        assertThat(viewModel.selectedQuality.value).isEqualTo("720p")
        val state = viewModel.uiState.value
        assertThat((state as SearchUiState.Success).movies).containsExactly(movie)
    }

    @Test
    fun `resetSearch should return state to Idle`() = runTest {
        viewModel.search("query")
        viewModel.resetSearch()

        assertThat(viewModel.uiState.value).isEqualTo(SearchUiState.Idle)
    }

    @Test
    fun `toggleFavoriteSelection should update selected ids`() {
        viewModel.toggleFavoriteSelection(1)
        assertThat(viewModel.selectedFavoriteIds.value).contains(1)

        viewModel.toggleFavoriteSelection(1)
        assertThat(viewModel.selectedFavoriteIds.value).doesNotContain(1)
    }

    @Test
    fun `clearSelection should empty selected ids`() {
        viewModel.toggleFavoriteSelection(1)
        viewModel.clearSelection()
        assertThat(viewModel.selectedFavoriteIds.value).isEmpty()
    }

    @Test
    fun `deleteSelectedFavorites should call repository for each selected id including tv series`() = runTest {
        val movie = Movie(id = 1)
        val tvSeries = TmdbTvSummary(id = 10, name = "Series 1")
        every { repository.getFavoriteMovies() } returns flowOf(listOf(movie))
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(tvSeries))
        viewModel.setFavoritesFilter(FavoritesFilter.ALL)
        viewModel.showFavorites()

        viewModel.toggleFavoriteSelection(1)
        viewModel.toggleFavoriteSelection(10)
        viewModel.deleteSelectedFavorites()

        coVerify { repository.removeFavorite(match { it.id == 1 }) }
        coVerify { userLibraryRepository.removeFavoriteTvSeries(match { it.id == 10 }) }
        assertThat(viewModel.selectedFavoriteIds.value).isEmpty()
    }

    @Test
    fun `search with empty query should reset search`() = runTest {
        viewModel.search("query")
        viewModel.search("")

        assertThat(viewModel.uiState.value).isEqualTo(SearchUiState.Idle)
    }

    @Test
    fun `removeFavorite should call repository`() = runTest {
        val movie = Movie(id = 1)
        viewModel.removeFavorite(movie)
        coVerify { repository.removeFavorite(movie) }
    }

    @Test
    fun `setLastClickedMovieId should update state`() {
        viewModel.setLastClickedMovieId(123)
        assertThat(viewModel.lastClickedMovieId.value).isEqualTo(123)
    }

    @Test
    fun `observeFilteredLanguages should reload when favorites showing`() = runTest {
        val favorites = listOf(Movie(id = 1, title = "Fav", rating = "7"))
        every { repository.getFavoriteMovies() } returns flowOf(favorites)
        viewModel.showFavorites()

        // Trigger language change
        (preferenceManager.filteredLanguagesFlow as MutableStateFlow).value = "en"

        // Should trigger showFavorites again
        coVerify(exactly = 2) { repository.getFavoriteMovies() }
    }

    @Test
    fun `watchHistoryMap should expose progress items mapped by mediaId`() = runTest {
        val progress = com.martinrevert.latorrentola.model.user.PlaybackProgress(
            mediaId = "tt0000100",
            title = "Test Movie",
            positionMs = 300000L,
            durationMs = 600000L,
            timestamp = 1000L,
            isEpisode = false
        )
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(progress))

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager)

        vm.watchHistoryMap.test {
            var map = awaitItem()
            if (map.isEmpty()) {
                map = awaitItem()
            }
            assertThat(map["tt0000100"]).isEqualTo(progress)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `default selectedFavoritesFilter should be IN_PROGRESS`() = runTest {
        assertThat(viewModel.selectedFavoritesFilter.value).isEqualTo(FavoritesFilter.IN_PROGRESS)
    }

    @Test
    fun `setFavoritesFilter should update selectedFavoritesFilter state`() = runTest {
        viewModel.setFavoritesFilter(FavoritesFilter.MOVIES)
        assertThat(viewModel.selectedFavoritesFilter.value).isEqualTo(FavoritesFilter.MOVIES)
    }

    @Test
    fun `showFavorites with MOVIES filter should filter out tv series`() = runTest {
        val movie = Movie(id = 1, title = "Movie 1", rating = "8")
        val tvSeries = TmdbTvSummary(id = 10, name = "Series 1")
        every { repository.getFavoriteMovies() } returns flowOf(listOf(movie))
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(tvSeries))

        viewModel.setFavoritesFilter(FavoritesFilter.MOVIES)
        viewModel.showFavorites()
        testScheduler.advanceUntilIdle()

        val state = viewModel.uiState.value as SearchUiState.Success
        assertThat(state.movies).containsExactly(movie)
        assertThat(viewModel.favoriteTvSeries.value).isEmpty()
    }

    @Test
    fun `showFavorites with TV_SERIES filter should filter out movies`() = runTest {
        val movie = Movie(id = 1, title = "Movie 1", rating = "8")
        val tvSeries = TmdbTvSummary(id = 10, name = "Series 1")
        every { repository.getFavoriteMovies() } returns flowOf(listOf(movie))
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(tvSeries))

        viewModel.setFavoritesFilter(FavoritesFilter.TV_SERIES)
        viewModel.showFavorites()
        testScheduler.advanceUntilIdle()

        val state = viewModel.uiState.value as SearchUiState.Success
        assertThat(state.movies).isEmpty()
        assertThat(viewModel.favoriteTvSeries.value).containsExactly(tvSeries)
    }

    @Test
    fun `showFavorites with IN_PROGRESS filter should return movies and series in progress`() = runTest {
        val inProgressMovie = Movie(id = 1, imdbCode = "tt0000001", title = "In Progress Movie", rating = "8")
        val watchedMovie = Movie(id = 2, imdbCode = "tt0000002", title = "Watched Movie", rating = "8")
        val inProgressSeries = TmdbTvSummary(id = 10, imdbId = "tt0000010", name = "Series 1", numberOfEpisodes = 10)

        val movieProgress = com.martinrevert.latorrentola.model.user.PlaybackProgress(
            mediaId = "tt0000001", title = "In Progress Movie", positionMs = 500000L, durationMs = 1000000L, isEpisode = false
        )
        val watchedMovieProgress = com.martinrevert.latorrentola.model.user.PlaybackProgress(
            mediaId = "tt0000002", title = "Watched Movie", positionMs = 980000L, durationMs = 1000000L, isEpisode = false
        )
        val episodeProgress = com.martinrevert.latorrentola.model.user.PlaybackProgress(
            mediaId = "tt0000010_s1_e1", title = "Episode 1", positionMs = 500000L, durationMs = 1000000L, isEpisode = true
        )

        every { repository.getFavoriteMovies() } returns flowOf(listOf(inProgressMovie, watchedMovie))
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(inProgressSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(movieProgress, watchedMovieProgress, episodeProgress))

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.setFavoritesFilter(FavoritesFilter.IN_PROGRESS)
        vm.showFavorites()
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value as SearchUiState.Success
        assertThat(state.movies).containsExactly(inProgressMovie)
        assertThat(vm.favoriteTvSeries.value).containsExactly(inProgressSeries)
    }

    @Test
    fun `showWatchingMovies should only display uncompleted in-progress movies`() = runTest {
        val inProgressMovie = Movie(id = 1, imdbCode = "tt0000001", title = "In Progress Movie", rating = "8")
        val completedMovie = Movie(id = 2, imdbCode = "tt0000002", title = "Completed Movie", rating = "8")
        val movieProgress = com.martinrevert.latorrentola.model.user.PlaybackProgress(
            mediaId = "tt0000001", title = "In Progress Movie", positionMs = 500000L, durationMs = 1000000L, isEpisode = false
        )
        val completedProgress = com.martinrevert.latorrentola.model.user.PlaybackProgress(
            mediaId = "tt0000002", title = "Completed Movie", positionMs = 990000L, durationMs = 1000000L, isEpisode = false
        )

        every { repository.getFavoriteMovies() } returns flowOf(listOf(inProgressMovie, completedMovie))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(movieProgress, completedProgress))
        every { userLibraryRepository.getDownloadedMovies() } returns flowOf(emptyList())

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showWatchingMovies()
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value as SearchUiState.Success
        assertThat(state.movies).containsExactly(inProgressMovie)
    }

    @Test
    fun `showWatchingTvSeries should display in-progress uncompleted TV series`() = runTest {
        val inProgressSeries = TmdbTvSummary(id = 10, imdbId = "tt0000010", name = "Series 1", numberOfEpisodes = 10)
        val episodeProgress = com.martinrevert.latorrentola.model.user.PlaybackProgress(
            mediaId = "tt0000010_s1_e1", title = "Series 1 - S01E01", positionMs = 500000L, durationMs = 1000000L, isEpisode = true
        )

        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(inProgressSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(episodeProgress))
        every { userLibraryRepository.getDownloadedEpisodes() } returns flowOf(emptyList())

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showWatchingTvSeries()
        testScheduler.advanceUntilIdle()

        val state = vm.tvUiState.value as SearchTvUiState.Success
        assertThat(state.series).containsExactly(inProgressSeries)
    }

    @Test
    fun `showWatchingMovies should transition to Empty when in-progress movie cannot be found on YTS`() = runTest {
        val movieProgress = PlaybackProgress(
            mediaId = "tt9999999",
            title = "Unindexed Movie",
            positionMs = 500000L,
            durationMs = 1000000L,
            isEpisode = false
        )
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(movieProgress))
        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getDownloadedMovies() } returns flowOf(emptyList())
        coEvery { repository.searchMovies("tt9999999", 1) } returns MovieDetails(data = Data(movies = emptyList()))

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showWatchingMovies()
        testScheduler.advanceUntilIdle()

        assertThat(vm.uiState.value).isEqualTo(SearchUiState.Empty)
    }

    @Test
    fun `showWatchingTvSeries does not flash Empty while metadata queries are active`() = runTest {
        val episodeProgress = PlaybackProgress(
            mediaId = "tt0000099_s1_e1",
            title = "Series 99 - S01E01",
            positionMs = 500000L,
            durationMs = 1000000L,
            isEpisode = true
        )
        val series99 = TmdbTvSummary(
            id = 99,
            imdbId = "tt0000099",
            name = "Series 99",
            numberOfEpisodes = 10,
            seasons = listOf(TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 10))
        )
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(emptyList())
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(episodeProgress))
        coEvery { tmdbRepository.getTvProgressSummary(99, any()) } returns series99

        coEvery { tmdbRepository.findTvSeriesByImdbId("tt0000099") } coAnswers {
            kotlinx.coroutines.delay(1000)
            series99
        }

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.tvUiState.test {
            assertThat(awaitItem()).isEqualTo(SearchTvUiState.Idle)

            vm.showWatchingTvSeries()
            assertThat(awaitItem()).isEqualTo(SearchTvUiState.Loading)

            testScheduler.advanceTimeBy(500)
            assertThat(vm.tvUiState.value).isEqualTo(SearchTvUiState.Loading)

            testScheduler.advanceUntilIdle()
            val finalState = awaitItem()
            assertThat(finalState).isInstanceOf(SearchTvUiState.Success::class.java)
            assertThat((finalState as SearchTvUiState.Success).series.map { it.id }).containsExactly(99)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `showWatchingTvSeries preserves history IMDb when TMDB summary returns a different IMDb`() = runTest {
        val episodeProgress = PlaybackProgress(
            mediaId = "tt0000055_s1_e1",
            title = "Episode 1",
            positionMs = 500000L,
            durationMs = 1000000L,
            isEpisode = true
        )
        val tmdbResultWithDifferentImdb = TmdbTvSummary(
            id = 55,
            imdbId = "tt0000056",
            name = "Different Name",
            numberOfEpisodes = 10,
            seasons = listOf(TmdbTvSeason(id = 2, seasonNumber = 1, episodeCount = 10))
        )
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(emptyList())
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(episodeProgress))
        coEvery { tmdbRepository.findTvSeriesByImdbId("tt0000055") } returns tmdbResultWithDifferentImdb
        coEvery { tmdbRepository.getTvProgressSummary(55, any()) } returns tmdbResultWithDifferentImdb

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showWatchingTvSeries()
        testScheduler.advanceUntilIdle()

        val state = vm.tvUiState.value as SearchTvUiState.Success
        assertThat(state.series).hasSize(1)
        val series = state.series.first()
        assertThat(series.id).isEqualTo(55)
        assertThat(series.effectiveImdbId).isEqualTo("tt0000055")
    }

    @Test
    fun `showWatchingMovies caches resolved movies in memory across flow emissions`() = runTest {
        val movieProgress = PlaybackProgress(
            mediaId = "tt0000077",
            title = "Cached Movie",
            positionMs = 500000L,
            durationMs = 1000000L,
            isEpisode = false
        )
        val resolvedMovie = Movie(id = 77, imdbCode = "tt0000077", title = "Cached Movie", rating = "8")
        val watchHistoryFlow = MutableStateFlow(listOf(movieProgress))

        every { userLibraryRepository.getWatchHistory() } returns watchHistoryFlow
        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getDownloadedMovies() } returns flowOf(emptyList())
        coEvery { repository.searchMovies("tt0000077", 1) } returns MovieDetails(data = Data(movies = listOf(resolvedMovie)))

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showWatchingMovies()
        testScheduler.advanceUntilIdle()

        val state1 = vm.uiState.value as SearchUiState.Success
        assertThat(state1.movies).containsExactly(resolvedMovie)
        coVerify(exactly = 1) { repository.searchMovies("tt0000077", 1) }

        watchHistoryFlow.value = listOf(movieProgress.copy(positionMs = 600000L))
        testScheduler.advanceUntilIdle()

        val state2 = vm.uiState.value as SearchUiState.Success
        assertThat(state2.movies).containsExactly(resolvedMovie)
        coVerify(exactly = 1) { repository.searchMovies("tt0000077", 1) }
    }

    @Test
    fun `showWatchingTvSeries with force true clears attempted lookup IDs and re-queries`() = runTest {
        val episodeProgress = PlaybackProgress(
            mediaId = "tt0000088_s1_e1",
            title = "Series 88 - S01E01",
            positionMs = 500000L,
            durationMs = 1000000L,
            isEpisode = true
        )
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(emptyList())
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(episodeProgress))

        coEvery { tmdbRepository.findTvSeriesByImdbId("tt0000088") } returns null

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showWatchingTvSeries()
        testScheduler.advanceUntilIdle()

        assertThat(vm.tvUiState.value).isEqualTo(SearchTvUiState.Empty)
        coVerify(exactly = 1) { tmdbRepository.findTvSeriesByImdbId("tt0000088") }

        val series = TmdbTvSummary(
            id = 88,
            imdbId = "tt0000088",
            name = "Series 88",
            numberOfEpisodes = 10,
            seasons = listOf(TmdbTvSeason(id = 3, seasonNumber = 1, episodeCount = 10))
        )
        coEvery { tmdbRepository.findTvSeriesByImdbId("tt0000088") } returns series
        coEvery { tmdbRepository.getTvProgressSummary(88, any()) } returns series

        vm.showWatchingTvSeries(force = true)
        testScheduler.advanceUntilIdle()

        val state = vm.tvUiState.value as SearchTvUiState.Success
        assertThat(state.series).containsExactly(series)
        coVerify(exactly = 2) { tmdbRepository.findTvSeriesByImdbId("tt0000088") }
    }

    @Test
    fun `showWatchingTvSeries short-circuits to Empty when episodeProgress is empty even with favorites present`() = runTest {
        val favoriteSeries = TmdbTvSummary(id = 10, imdbId = "tt0000010", name = "Unwatched Fav Series", seasons = null)
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(favoriteSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(emptyList())

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showWatchingTvSeries()
        testScheduler.advanceUntilIdle()

        assertThat(vm.tvUiState.value).isEqualTo(SearchTvUiState.Empty)
        coVerify(exactly = 0) { tmdbRepository.getTvDetails(10) }
        coVerify(exactly = 0) { tmdbRepository.getTvProgressSummary(10, any()) }
    }

    @Test
    fun `initializeIfNeeded preserves search state and query on back navigation`() = runTest {
        val movie = Movie(id = 7, title = "Matrix")
        coEvery { movieCatalogRepository.searchMovies("Matrix", 1) } returns MovieCatalogPage(listOf(movie), false)

        // First entry from magnifying glass (all nulls/false)
        viewModel.initializeIfNeeded(initialGenre = null, initialQuery = null, initialTvMode = false, initialActorMode = false)
        viewModel.search("Matrix")
        viewModel.setLastClickedMovieId(7)

        // Simulate returning via Back navigation where LaunchedEffect runs initializeIfNeeded again
        viewModel.initializeIfNeeded(initialGenre = null, initialQuery = null, initialTvMode = false, initialActorMode = false)

        assertThat(viewModel.searchQuery.value).isEqualTo("Matrix")
        assertThat(viewModel.lastClickedMovieId.value).isEqualTo(7)
        val state = viewModel.uiState.value as SearchUiState.Success
        assertThat(state.movies).containsExactly(movie)
    }

    @Test
    fun `searchActors and selectActor sort combined credits by year descending`() = runTest {
        val actor1 = TmdbPersonResult(id = 101, name = "Bryan Cranston")
        val actor2 = TmdbPersonResult(id = 102, name = "Aaron Paul")
        val creditsActor1 = listOf(
            TmdbCastCredit(id = 1, title = "Older Movie", releaseDate = "2001-03-10", mediaType = "movie"),
            TmdbCastCredit(id = 2, name = "Newest Show", firstAirDate = "2024-11-01", mediaType = "tv"),
            TmdbCastCredit(id = 3, title = "Middle Movie", releaseDate = "2015-06-20", mediaType = "movie")
        )
        val creditsActor2 = listOf(
            TmdbCastCredit(id = 4, title = "El Camino", releaseDate = "2019-10-11", mediaType = "movie"),
            TmdbCastCredit(id = 5, name = "Westworld", firstAirDate = "2020-03-15", mediaType = "tv")
        )

        coEvery { tmdbRepository.searchActors("Bryan") } returns listOf(actor1, actor2)
        coEvery { tmdbRepository.getActorDetails(101) } returns Result.success(
            TmdbActorDetail(id = 101, name = "Bryan Cranston", combinedCredits = TmdbCreditsResponse(cast = creditsActor1))
        )
        coEvery { tmdbRepository.getActorDetails(102) } returns Result.success(
            TmdbActorDetail(id = 102, name = "Aaron Paul", combinedCredits = TmdbCreditsResponse(cast = creditsActor2))
        )

        viewModel.setActorMode(true)
        viewModel.search("Bryan")

        val state1 = viewModel.actorUiState.value as SearchActorUiState.Success
        assertThat(state1.selectedActor).isEqualTo(actor1)
        assertThat(state1.credits.map { it.id }).containsExactly(2, 3, 1).inOrder()

        viewModel.selectActor(actor2)
        val state2 = viewModel.actorUiState.value as SearchActorUiState.Success
        assertThat(state2.selectedActor).isEqualTo(actor2)
        assertThat(state2.credits.map { it.id }).containsExactly(5, 4).inOrder()
    }

    @Test
    fun `searchActors loads director filmography when selected`() = runTest {
        val director = TmdbPersonResult(id = 525, name = "Christopher Nolan")
        val nolanCredits = listOf(
            TmdbCastCredit(id = 872585, title = "Oppenheimer", releaseDate = "2023-07-21", character = "Director", mediaType = "movie"),
            TmdbCastCredit(id = 157336, title = "Interstellar", releaseDate = "2014-11-05", character = "Director", mediaType = "movie")
        )

        coEvery { tmdbRepository.searchActors("Nolan") } returns listOf(director)
        coEvery { tmdbRepository.getActorDetails(525) } returns Result.success(
            TmdbActorDetail(id = 525, name = "Christopher Nolan", combinedCredits = TmdbCreditsResponse(cast = nolanCredits))
        )

        viewModel.setActorMode(true)
        viewModel.search("Nolan")

        val state = viewModel.actorUiState.value as SearchActorUiState.Success
        assertThat(state.selectedActor).isEqualTo(director)
        assertThat(state.credits.map { it.id }).containsExactly(872585, 157336).inOrder()
        assertThat(state.credits.first().character).isEqualTo("Director")
    }

    @Test
    fun `searchTvSeries and loadMoreTvSeries paginate and deduplicate results`() = runTest {
        coEvery { tmdbRepository.searchTvSeries("Dark", 1) } returns TmdbTvPage(
            page = 1,
            totalPages = 2,
            results = listOf(TmdbTvSummary(id = 1, name = "Dark"))
        )
        coEvery { tmdbRepository.searchTvSeries("Dark", 2) } returns TmdbTvPage(
            page = 2,
            totalPages = 2,
            results = listOf(
                TmdbTvSummary(id = 1, name = "Dark"),
                TmdbTvSummary(id = 2, name = "1899")
            )
        )

        viewModel.setTvMode(true)
        viewModel.search("Dark")
        assertThat((viewModel.tvUiState.value as SearchTvUiState.Success).series.map { it.id })
            .containsExactly(1)

        viewModel.loadMore()
        assertThat((viewModel.tvUiState.value as SearchTvUiState.Success).series.map { it.id })
            .containsExactly(1, 2).inOrder()
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun `onMovieFocused should update focusedMovie and resolve TMDB backdrop`() = runTest {
        val movie = Movie(
            id = 20,
            title = "Search Focus Movie",
            imdbCode = "tt7654321",
            backgroundImageOriginal = "http://fallback.com/search_bg.jpg"
        )
        val tmdbResult = com.martinrevert.latorrentola.model.TMDB.TmdbMovieResult(
            id = 888,
            title = "Search Focus Movie TMDB",
            backdropPath = "/search_backdrop.jpg"
        )
        coEvery { tmdbRepository.findMovieByImdbId("tt7654321") } returns tmdbResult

        viewModel.onMovieFocused(movie)

        assertThat(viewModel.focusedMovie.value?.id).isEqualTo(20)
        assertThat(viewModel.focusedMovieBackdrop.value).isEqualTo("http://fallback.com/search_bg.jpg")

        testScheduler.advanceTimeBy(200)

        assertThat(viewModel.focusedMovieTmdb.value?.id).isEqualTo(888)
        assertThat(viewModel.focusedMovieBackdrop.value).isEqualTo("https://image.tmdb.org/t/p/w1280/search_backdrop.jpg")
    }

    @Test
    fun `resetSearch and clearFocusedMovie should clear focused movie and backdrop state`() = runTest {
        val movie = Movie(id = 50, title = "Focus Movie", backgroundImageOriginal = "http://bg.jpg")
        viewModel.onMovieFocused(movie)
        assertThat(viewModel.focusedMovie.value).isNotNull()
        assertThat(viewModel.focusedMovieBackdrop.value).isEqualTo("http://bg.jpg")

        viewModel.resetSearch()

        assertThat(viewModel.focusedMovie.value).isNull()
        assertThat(viewModel.focusedMovieBackdrop.value).isNull()
        assertThat(viewModel.focusedMovieTmdb.value).isNull()
    }

    @Test
    fun `new search clears previous focused movie and backdrop state`() = runTest {
        val movie = Movie(id = 50, title = "Old Focus Movie", backgroundImageOriginal = "http://bg.jpg")
        viewModel.onMovieFocused(movie)
        assertThat(viewModel.focusedMovie.value).isNotNull()

        coEvery { movieCatalogRepository.searchMovies("new_query", 1) } returns MovieCatalogPage(emptyList(), false)
        viewModel.search("new_query")

        assertThat(viewModel.focusedMovie.value).isNull()
        assertThat(viewModel.focusedMovieBackdrop.value).isNull()
        assertThat(viewModel.focusedMovieTmdb.value).isNull()
    }

    @Test
    fun `onSeriesFocused should update focused series and load logo`() = runTest {
        val series = TmdbTvSummary(
            id = 100,
            name = "Search TV Series",
            backdropPath = "/series_backdrop.jpg"
        )
        coEvery { tmdbRepository.getTvSeriesLogo(100) } returns "https://image.tmdb.org/t/p/w500/series_logo.png"

        viewModel.onSeriesFocused(series)

        assertThat(viewModel.focusedSeries.value?.id).isEqualTo(100)
        assertThat(viewModel.focusedMovieBackdrop.value).isEqualTo("https://image.tmdb.org/t/p/w1280/series_backdrop.jpg")
        assertThat(viewModel.isFocusedMovieLogoLoading.value).isTrue()

        testScheduler.advanceTimeBy(200)

        assertThat(viewModel.focusedMovieLogo.value).isEqualTo("https://image.tmdb.org/t/p/w500/series_logo.png")
        assertThat(viewModel.isFocusedMovieLogoLoading.value).isFalse()
    }

    @Test
    fun `focus callbacks do not mutate state while in Favorites`() = runTest {
        val movie = Movie(id = 50, title = "Fav Movie")
        every { repository.getFavoriteMovies() } returns flowOf(listOf(movie))
        viewModel.showFavorites()

        viewModel.onMovieFocused(movie)
        assertThat(viewModel.focusedMovie.value).isNull()

        val series = TmdbTvSummary(id = 100, name = "Fav Series")
        viewModel.onSeriesFocused(series)
        assertThat(viewModel.focusedSeries.value).isNull()
    }

    @Test
    fun `showFavorites with WATCHED filter marks series with completed Season 1 as watched when Season 2 is upcoming`() = runTest {
        val series = TmdbTvSummary(
            id = 200,
            imdbId = "tt0200000",
            name = "Test Series",
            numberOfEpisodes = 20,
            seasons = listOf(
                TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 10, airDate = "2024-01-01"),
                TmdbTvSeason(id = 2, seasonNumber = 2, episodeCount = 10, airDate = "2030-01-01")
            )
        )
        val watchHistory = (1..10).map { ep ->
            PlaybackProgress(
                mediaId = MediaIdHelper.forEpisode("tt0200000", 1, ep),
                title = "Test Series - S01E0$ep",
                positionMs = 1000L,
                durationMs = 1000L,
                isEpisode = true
            )
        }

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(series))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(watchHistory)

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showFavorites()
        vm.setFavoritesFilter(FavoritesFilter.WATCHED)
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value as SearchUiState.Success
        assertThat(state.favoriteSeries).containsExactly(series)
    }

    @Test
    fun `showFavorites does not classify legacy non IMDb episode keys by title or TMDB ID`() = runTest {
        val roomSeries = TmdbTvSummary(
            id = 500,
            imdbId = "tt0903747",
            name = "Test Series",
            numberOfSeasons = 1
        )
        val history = PlaybackProgress(
            mediaId = "media_500_s01_e01",
            title = "Episode 1",
            positionMs = 960L,
            durationMs = 1000L,
            isEpisode = true
        )

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(roomSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(listOf(history))

        val vm = SearchViewModel(
            repository,
            tmdbRepository,
            userLibraryRepository,
            preferenceManager,
            movieCatalogRepository,
            mainDispatcherRule.testDispatcher
        )
        vm.setFavoritesFilter(FavoritesFilter.WATCHED)
        vm.showFavorites()
        testScheduler.advanceUntilIdle()

        assertThat(vm.uiState.value).isEqualTo(SearchUiState.Empty)
        coVerify(exactly = 0) { tmdbRepository.getTvProgressSummary(any(), any()) }
    }

    @Test
    fun `showFavorites keeps Room IMDb identity when TMDB progress summary has a different IMDb ID`() = runTest {
        val favoriteSeries = TmdbTvSummary(
            id = 401,
            imdbId = "tt0090000",
            name = "Canonical Favorite",
            numberOfEpisodes = 2
        )
        val enrichedSummary = TmdbTvSummary(
            id = 401,
            imdbId = "tt0080000",
            name = "Canonical Favorite",
            numberOfEpisodes = 2,
            seasons = listOf(
                TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 2, airDate = "2020-01-01")
            )
        )
        val history = (1..2).map { episode ->
            PlaybackProgress(
                mediaId = MediaIdHelper.forEpisode("tt0090000", 1, episode),
                title = "Canonical Favorite - S01E$episode",
                positionMs = 1000L,
                durationMs = 1000L,
                isEpisode = true
            )
        } + PlaybackProgress(
            mediaId = MediaIdHelper.forEpisode("tt0080000", 1, 1),
            title = "Another Series - S01E01",
            positionMs = 500L,
            durationMs = 1000L,
            isEpisode = true
        )

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(favoriteSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(history)
        coEvery { tmdbRepository.getTvProgressSummary(401, any()) } returns enrichedSummary

        val vm = SearchViewModel(
            repository,
            tmdbRepository,
            userLibraryRepository,
            preferenceManager,
            movieCatalogRepository,
            mainDispatcherRule.testDispatcher
        )
        vm.setFavoritesFilter(FavoritesFilter.WATCHED)
        vm.showFavorites()
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value as SearchUiState.Success
        assertThat(state.favoriteSeries.map { it.id }).containsExactly(401)
        assertThat(state.favoriteSeries.single().effectiveImdbId).isEqualTo("tt0090000")
    }

    @Test
    fun `showFavorites does not use episode titles to classify a different IMDb series`() = runTest {
        val favoriteSeries = TmdbTvSummary(
            id = 402,
            imdbId = "tt1111111",
            name = "Breaking Bad",
            numberOfEpisodes = 2,
            seasons = listOf(
                TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 2, airDate = "2008-01-20")
            )
        )
        val history = listOf(
            PlaybackProgress(
                mediaId = "tt1111111_s1_e1",
                title = "Better Call Saul - S01E01 - Uno",
                positionMs = 1000L,
                durationMs = 1000L,
                isEpisode = true
            ),
            PlaybackProgress(
                mediaId = "tt0903747_s1_e1",
                title = "Breaking Bad - S01E01 - Pilot",
                positionMs = 1000L,
                durationMs = 1000L,
                isEpisode = true
            ),
            PlaybackProgress(
                mediaId = "tt0903747_s1_e2",
                title = "Breaking Bad - S01E02 - Cat's in the Bag",
                positionMs = 960L,
                durationMs = 1000L,
                isEpisode = true
            )
        )
        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(favoriteSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(history)

        viewModel.setFavoritesFilter(FavoritesFilter.WATCHED)
        viewModel.showFavorites()
        testScheduler.advanceUntilIdle()

        assertThat(viewModel.uiState.value).isEqualTo(SearchUiState.Empty)
    }

    @Test
    fun `showFavorites classifies Rings of Power solely by canonical IMDb episode IDs`() = runTest {
        val series = TmdbTvSummary(
            id = 84773,
            imdbId = "tt7631058",
            name = "The Lord of the Rings: The Rings of Power",
            numberOfEpisodes = 2,
            seasons = listOf(
                TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 2, airDate = "2022-09-01")
            )
        )
        val history = (1..2).map { episode ->
            PlaybackProgress(
                mediaId = "tt7631058_s1_e$episode",
                title = "Unrelated display title $episode",
                positionMs = 960L,
                durationMs = 1000L,
                isEpisode = true
            )
        }
        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(series))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(history)

        val vm = SearchViewModel(
            repository,
            tmdbRepository,
            userLibraryRepository,
            preferenceManager,
            movieCatalogRepository,
            mainDispatcherRule.testDispatcher
        )
        vm.setFavoritesFilter(FavoritesFilter.WATCHED)
        vm.showFavorites()
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value as SearchUiState.Success
        assertThat(state.favoriteSeries.map { it.id }).containsExactly(84773)
    }

    @Test
    fun `unreleased series with future premiere is classified as UNWATCHED even if related movie exists in watch history`() = runTest {
        val series = TmdbTvSummary(
            id = 300,
            name = "Superman",
            numberOfEpisodes = 1,
            seasons = listOf(
                TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 1, airDate = "2030-01-01")
            )
        )
        val movieHistory = listOf(
            PlaybackProgress(
                mediaId = "tt0348150",
                title = "Superman Returns",
                positionMs = 1000L,
                durationMs = 1000L,
                isEpisode = false
            )
        )

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(series))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(movieHistory)

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showFavorites()
        vm.setFavoritesFilter(FavoritesFilter.UNWATCHED)
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value as SearchUiState.Success
        assertThat(state.favoriteSeries).containsExactly(series)

        vm.setFavoritesFilter(FavoritesFilter.WATCHED)
        testScheduler.advanceUntilIdle()
        assertThat((vm.uiState.value as? SearchUiState.Success)?.favoriteSeries.orEmpty()).isEmpty()
    }

    @Test
    fun `showFavorites enriches Room series missing seasons and marks WATCHED when Season 2 has null airDate`() = runTest {
        // Series from Room without seasons (typical FavoriteTvSeriesEntity)
        val roomSeries = TmdbTvSummary(
            id = 400,
            imdbId = "tt11280740",
            name = "Severance",
            numberOfEpisodes = 18,
            seasons = null
        )
        // Full TMDB details with Season 1 aired and Season 2 unannounced
        val tmdbDetails = TmdbTvSummary(
            id = 400,
            imdbId = "tt11280740",
            name = "Severance",
            numberOfEpisodes = 18,
            seasons = listOf(
                TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 9, airDate = "2022-02-18"),
                TmdbTvSeason(id = 2, seasonNumber = 2, episodeCount = 9, airDate = null)
            )
        )
        val watchHistory = (1..9).map { ep ->
            PlaybackProgress(
                mediaId = MediaIdHelper.forEpisode("tt11280740", 1, ep),
                title = "Severance - S01E0$ep",
                positionMs = 1000L,
                durationMs = 1000L,
                isEpisode = true
            )
        }

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(roomSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(watchHistory)
        coEvery { tmdbRepository.getTvProgressSummary(400, any()) } returns tmdbDetails

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.setFavoritesFilter(FavoritesFilter.WATCHED)
        vm.showFavorites()
        testScheduler.advanceUntilIdle()

        val watchedState = vm.uiState.value as SearchUiState.Success
        assertThat(watchedState.favoriteSeries.map { it.id }).containsExactly(400)
        coVerify(exactly = 0) { tmdbRepository.getTvDetails(400) }

        // Must NOT appear in IN_PROGRESS
        vm.setFavoritesFilter(FavoritesFilter.IN_PROGRESS)
        testScheduler.advanceUntilIdle()
        assertThat((vm.uiState.value as? SearchUiState.Success)?.favoriteSeries.orEmpty()).isEmpty()
    }

    @Test
    fun `retry should re-execute movie search when search fails`() = runTest {
        coEvery { movieCatalogRepository.searchMovies("matrix", 1) } throws RuntimeException("Network down")
        viewModel.search("matrix")
        assertThat(viewModel.uiState.value).isInstanceOf(SearchUiState.Error::class.java)

        val matrixMovie = Movie(id = 10, title = "The Matrix")
        coEvery { movieCatalogRepository.searchMovies("matrix", 1) } returns MovieCatalogPage(listOf(matrixMovie), false)

        viewModel.retry()
        testScheduler.advanceUntilIdle()

        val success = viewModel.uiState.value as SearchUiState.Success
        assertThat(success.movies).containsExactly(matrixMovie)
    }

    @Test
    fun `retry should re-execute favorites when isShowingFavorites is true even if tvMode is active`() = runTest {
        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(emptyList())

        viewModel.setTvMode(true)
        viewModel.showFavorites()
        testScheduler.advanceUntilIdle()

        viewModel.retry()
        testScheduler.advanceUntilIdle()

        coVerify(atLeast = 2) { repository.getFavoriteMovies() }
    }

    @Test
    fun `retry should delegate to showDownloadedTvSeries when in downloads mode and tvMode is active`() = runTest {
        every { userLibraryRepository.getDownloadedEpisodes() } returns flowOf(emptyList())

        viewModel.setTvMode(true)
        viewModel.showDownloadedTvSeries()
        testScheduler.advanceUntilIdle()

        viewModel.retry()
        testScheduler.advanceUntilIdle()

        coVerify(atLeast = 2) { userLibraryRepository.getDownloadedEpisodes() }
    }

    @Test
    fun `retry should delegate to showNewTvSeries when in new mode and tvMode is active`() = runTest {
        coEvery { tmdbRepository.getHomeTvFeed(TmdbTvFeed.POPULAR, any()) } returns TmdbTvPage(page = 1, results = emptyList(), totalPages = 1)

        viewModel.setTvMode(true)
        viewModel.showNewTvSeries()
        testScheduler.advanceUntilIdle()

        viewModel.retry()
        testScheduler.advanceUntilIdle()

        coVerify(atLeast = 2) { tmdbRepository.getHomeTvFeed(TmdbTvFeed.POPULAR, any()) }
    }

    @Test
    fun `showNewMovies should emit Error when YTS summary fetching fails for all recent IDs`() = runTest {
        coEvery { repository.getRecentMovieIds() } returns listOf(101, 102)
        coEvery { repository.getMovieSummary(any()) } throws RuntimeException("HTTP 521: Web server is down")

        viewModel.showNewMovies()
        testScheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertThat(state).isInstanceOf(SearchUiState.Error::class.java)
        val errorState = state as SearchUiState.Error
        assertThat((errorState.message as UiText.DynamicString).value).contains("HTTP 521")
    }

    @Test
    fun `showFavorites skips TMDB enrichment for unwatched series with known imdbId`() = runTest {
        val watchedSeries = TmdbTvSummary(id = 401, imdbId = "tt0000401", name = "Watched Show", seasons = null)
        val unwatchedSeries = TmdbTvSummary(id = 402, imdbId = "tt0000402", name = "Unwatched Show", seasons = null)
        val watchedSummary = watchedSeries.copy(
            seasons = listOf(TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 10, airDate = "2023-01-01"))
        )
        val history = listOf(
            PlaybackProgress(
                mediaId = MediaIdHelper.forEpisode("tt0000401", 1, 1),
                title = "Watched Show - S01E01",
                positionMs = 500L,
                durationMs = 1000L,
                isEpisode = true
            )
        )

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(watchedSeries, unwatchedSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(history)
        coEvery { tmdbRepository.getPersistedTvProgressSummaries(any()) } returns emptyMap()
        coEvery { tmdbRepository.getTvProgressSummary(401, any()) } returns watchedSummary

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.setFavoritesFilter(FavoritesFilter.IN_PROGRESS)
        vm.showFavorites()
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value as SearchUiState.Success
        assertThat(state.favoriteSeries.map { it.id }).containsExactly(401)
        coVerify(exactly = 1) { tmdbRepository.getTvProgressSummary(401, false) }
        coVerify(exactly = 0) { tmdbRepository.getTvProgressSummary(402, any()) }
        coVerify(exactly = 0) { tmdbRepository.getTvDetails(any()) }
    }

    @Test
    fun `showFavorites resolves missing favorite IMDb through TMDB ID before matching canonical episode history`() = runTest {
        val favorite = TmdbTvSummary(
            id = 403,
            name = "Saved Favorite",
            numberOfEpisodes = 2,
            seasons = null
        )
        val progressSummary = TmdbTvSummary(
            id = 403,
            imdbId = "tt0000999",
            numberOfEpisodes = 2,
            seasons = listOf(
                TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 2, airDate = "2024-01-01")
            )
        )
        val history = (1..2).map { episode ->
            PlaybackProgress(
                mediaId = MediaIdHelper.forEpisode("tt0000403", 1, episode),
                title = "Unrelated display title $episode",
                positionMs = 950L,
                durationMs = 1000L,
                isEpisode = true
            )
        }

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(favorite))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(history)
        coEvery { tmdbRepository.getTvProgressSummary(403, true) } returns progressSummary
        coEvery { tmdbRepository.getTvImdbId(403) } returns "0000403"

        val vm = SearchViewModel(
            repository,
            tmdbRepository,
            userLibraryRepository,
            preferenceManager,
            movieCatalogRepository,
            mainDispatcherRule.testDispatcher
        )
        vm.setFavoritesFilter(FavoritesFilter.WATCHED)
        vm.showFavorites()
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value as SearchUiState.Success
        assertThat(state.favoriteSeries.map { it.id }).containsExactly(403)
        assertThat(state.favoriteSeries.single().effectiveImdbId).isEqualTo("tt0000403")
        coVerify(exactly = 1) { tmdbRepository.getTvProgressSummary(403, true) }
        coVerify(exactly = 1) { tmdbRepository.getTvImdbId(403) }

        vm.setFavoritesFilter(FavoritesFilter.IN_PROGRESS)
        testScheduler.advanceUntilIdle()
        assertThat(vm.uiState.value).isEqualTo(SearchUiState.Empty)
    }

    @Test
    fun `showFavorites hydrates offline-first from Room persisted cache without blocking on network`() = runTest {
        val roomSeries = TmdbTvSummary(id = 501, imdbId = "tt0000501", name = "Offline Cached Show", seasons = null)
        val cachedSummary = roomSeries.copy(
            seasons = listOf(TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 8, airDate = "2023-01-01"))
        )
        val history = listOf(
            PlaybackProgress(
                mediaId = MediaIdHelper.forEpisode("tt0000501", 1, 1),
                title = "Offline Cached Show - S01E01",
                positionMs = 500L,
                durationMs = 1000L,
                isEpisode = true
            )
        )

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(roomSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(history)
        coEvery { tmdbRepository.getPersistedTvProgressSummaries(listOf(501)) } returns mapOf(
            501 to com.martinrevert.latorrentola.network.PersistedTvProgress(summary = cachedSummary, isStale = false)
        )

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.setFavoritesFilter(FavoritesFilter.IN_PROGRESS)
        vm.showFavorites()
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value as SearchUiState.Success
        assertThat(state.favoriteSeries.map { it.id }).containsExactly(501)
        coVerify(exactly = 0) { tmdbRepository.getTvProgressSummary(501, any()) }
        coVerify(exactly = 0) { tmdbRepository.getTvDetails(any()) }
    }

    @Test
    fun `showWatchingTvSeries does not loop infinitely when getTvProgressSummary fails`() = runTest {
        val roomSeries = TmdbTvSummary(id = 701, imdbId = "tt0000701", name = "Failing Show", seasons = null)
        val history = listOf(
            PlaybackProgress(
                mediaId = MediaIdHelper.forEpisode("tt0000701", 1, 1),
                title = "Failing Show - S01E01",
                positionMs = 500L,
                durationMs = 1000L,
                isEpisode = true
            )
        )

        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(roomSeries))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(history)
        coEvery { tmdbRepository.getPersistedTvProgressSummaries(any()) } returns emptyMap()
        coEvery { tmdbRepository.getTvProgressSummary(701, any()) } throws RuntimeException("TMDB offline")

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showWatchingTvSeries()
        testScheduler.advanceUntilIdle()

        assertThat(vm.tvUiState.value).isNotInstanceOf(SearchTvUiState.Loading::class.java)
        coVerify(exactly = 1) { tmdbRepository.getTvProgressSummary(701, false) }
    }

    @Test
    fun `showWatchingTvSeries does not loop infinitely when findTvSeriesByImdbId fails`() = runTest {
        val history = listOf(
            PlaybackProgress(
                mediaId = MediaIdHelper.forEpisode("tt9999999", 1, 1),
                title = "Unknown Show - S01E01",
                positionMs = 500L,
                durationMs = 1000L,
                isEpisode = true
            )
        )

        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(emptyList())
        every { userLibraryRepository.getWatchHistory() } returns flowOf(history)
        coEvery { tmdbRepository.getPersistedTvProgressSummariesByImdbIds(any()) } returns emptyMap()
        coEvery { tmdbRepository.findTvSeriesByImdbId("tt9999999") } throws RuntimeException("Network error")

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showWatchingTvSeries()
        testScheduler.advanceUntilIdle()

        assertThat(vm.tvUiState.value).isEqualTo(SearchTvUiState.Empty)
        coVerify(exactly = 1) { tmdbRepository.findTvSeriesByImdbId("tt9999999") }
    }

    @Test
    fun `showWatchingTvSeries hydrates non-favorited series offline from Room by imdbId without network lookup`() = runTest {
        val cachedNonFavorite = TmdbTvSummary(
            id = 1399,
            imdbId = "tt0944947",
            name = "Game of Thrones",
            seasons = listOf(TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 10, airDate = "2011-04-17"))
        )
        val history = listOf(
            PlaybackProgress(
                mediaId = MediaIdHelper.forEpisode("tt0944947", 1, 1),
                title = "Game of Thrones - S01E01",
                positionMs = 500L,
                durationMs = 1000L,
                isEpisode = true
            )
        )

        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(emptyList())
        every { userLibraryRepository.getWatchHistory() } returns flowOf(history)
        coEvery { tmdbRepository.getPersistedTvProgressSummariesByImdbIds(listOf("tt0944947")) } returns mapOf(
            "tt0944947" to PersistedTvProgress(summary = cachedNonFavorite, isStale = false)
        )

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.showWatchingTvSeries()
        testScheduler.advanceUntilIdle()

        val state = vm.tvUiState.value as SearchTvUiState.Success
        assertThat(state.series.map { it.id }).containsExactly(1399)
        coVerify(exactly = 0) { tmdbRepository.findTvSeriesByImdbId(any()) }
        coVerify(exactly = 0) { tmdbRepository.getTvProgressSummary(1399, any()) }
    }

    @Test
    fun `showFavorites skips stale refresh for unwatched legacy favorite hydrated from Room`() = runTest {
        val legacyUnwatched = TmdbTvSummary(id = 601, imdbId = null, name = "Legacy Unwatched", seasons = null)
        val hydratedUnwatched = TmdbTvSummary(
            id = 601,
            imdbId = "tt0000601",
            name = "Legacy Unwatched",
            seasons = listOf(TmdbTvSeason(id = 1, seasonNumber = 1, episodeCount = 10, airDate = "2022-01-01"))
        )
        val otherWatchedHistory = listOf(
            PlaybackProgress(
                mediaId = MediaIdHelper.forEpisode("tt0000999", 1, 1),
                title = "Other Show - S01E01",
                positionMs = 500L,
                durationMs = 1000L,
                isEpisode = true
            )
        )

        every { repository.getFavoriteMovies() } returns flowOf(emptyList())
        every { userLibraryRepository.getFavoriteTvSeries() } returns flowOf(listOf(legacyUnwatched))
        every { userLibraryRepository.getWatchHistory() } returns flowOf(otherWatchedHistory)
        coEvery { tmdbRepository.getPersistedTvProgressSummaries(listOf(601)) } returns mapOf(
            601 to PersistedTvProgress(summary = hydratedUnwatched, isStale = true)
        )

        val vm = SearchViewModel(repository, tmdbRepository, userLibraryRepository, preferenceManager, mainDispatcherRule.testDispatcher)
        vm.setFavoritesFilter(FavoritesFilter.UNWATCHED)
        vm.showFavorites()
        testScheduler.advanceUntilIdle()

        val state = vm.uiState.value as SearchUiState.Success
        assertThat(state.favoriteSeries.map { it.id }).containsExactly(601)
        coVerify(exactly = 0) { tmdbRepository.getTvProgressSummary(601, any()) }
    }
}
