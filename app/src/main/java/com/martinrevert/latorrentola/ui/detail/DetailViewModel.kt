package com.martinrevert.latorrentola.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.martinrevert.latorrentola.R
import com.martinrevert.latorrentola.database.TorrentDownloadDao
import com.martinrevert.latorrentola.model.YTS.Cast
import com.martinrevert.latorrentola.model.YTS.Movie
import com.martinrevert.latorrentola.model.torrent.TorrentDownload
import com.martinrevert.latorrentola.model.torrent.TorrentHandlingMode
import com.martinrevert.latorrentola.model.user.DownloadedMovie
import com.martinrevert.latorrentola.model.TMDB.TmdbActorDetail
import com.martinrevert.latorrentola.model.TMDB.TmdbMovieResult
import com.martinrevert.latorrentola.network.TorrentioRepository
import com.martinrevert.latorrentola.model.omdb.MovieRatings
import com.martinrevert.latorrentola.network.OmdbRepository
import com.martinrevert.latorrentola.model.torrent.TorrentRelease
import com.martinrevert.latorrentola.model.torrent.VideoQualityGroup
import com.martinrevert.latorrentola.model.torrent.groupByQuality
import com.martinrevert.latorrentola.network.TmdbRepository
import com.martinrevert.latorrentola.network.UserLibraryRepository
import com.martinrevert.latorrentola.network.YtsRepository
import com.martinrevert.latorrentola.utils.PreferenceManager
import com.martinrevert.latorrentola.utils.TorrentioMetadataParser
import com.martinrevert.latorrentola.model.user.PlaybackProgress
import com.martinrevert.latorrentola.utils.TranslationManager
import com.martinrevert.latorrentola.utils.UiText
import com.martinrevert.latorrentola.utils.VoiceManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/**
 * Loads movie and actor details and coordinates favorites, downloads, and spoken summaries.
 *
 * @property ytsRepository retrieves YTS movie details and records genre visits.
 * @property torrentioRepository retrieves high-fidelity torrent streams from Torrentio.
 * @property userLibraryRepository observes downloads and stores new download records.
 * @property tmdbRepository retrieves actor information and movie IMDb IDs.
 * @property omdbRepository retrieves external ratings from IMDb, Rotten Tomatoes, and Metacritic.
 * @property voiceManager speaks movie titles and summaries.
 * @property translationManager translates summaries before speech when requested.
 * @property preferenceManager supplies voice and language-filter settings.
 * @property torrentDownloadDao observes local torrent download states.
 */
@HiltViewModel
class DetailViewModel @Inject constructor(
    private val ytsRepository: YtsRepository,
    private val torrentioRepository: TorrentioRepository,
    private val userLibraryRepository: UserLibraryRepository,
    private val tmdbRepository: TmdbRepository,
    private val omdbRepository: OmdbRepository,
    private val voiceManager: VoiceManager,
    private val translationManager: TranslationManager,
    private val preferenceManager: PreferenceManager,
    private val torrentDownloadDao: TorrentDownloadDao
) : ViewModel() {

    val allDownloads: StateFlow<List<TorrentDownload>> =
        torrentDownloadDao.observeAll()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Mutable backing state for movie detail content. */
    private val _uiState = MutableStateFlow<DetailUiState>(DetailUiState.Loading)
    /** Current movie detail state. */
    val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()

    /** Torrent handling mode selected in Settings. */
    val torrentHandlingMode: StateFlow<TorrentHandlingMode> =
        preferenceManager.torrentHandlingModeFlow

    /** Mutable backing state for the selected TMDB actor lookup. */
    private val _selectedActorDetail = MutableStateFlow<Result<TmdbActorDetail>?>(null)
    /** Result for the selected actor, or `null` when no actor is selected. */
    val selectedActorDetail: StateFlow<Result<TmdbActorDetail>?> = _selectedActorDetail.asStateFlow()

    /** Mutable backing state for actor lookup progress. */
    private val _isActorLoading = MutableStateFlow(false)
    /** Whether actor details are currently being fetched. */
    val isActorLoading: StateFlow<Boolean> = _isActorLoading.asStateFlow()

    /** Looks up [actorName] and publishes the resulting actor detail or failure. */
    fun fetchActorDetails(actorName: String) {
        viewModelScope.launch {
            _isActorLoading.value = true
            _selectedActorDetail.value = null
            val result = tmdbRepository.getActorDetails(actorName)
            _selectedActorDetail.value = result
            _isActorLoading.value = false
        }
    }

    /** Clears the selected actor result and ends actor loading. */
    fun clearSelectedActor() {
        _selectedActorDetail.value = null
        _isActorLoading.value = false
    }

    /** Torrent hashes already recorded as downloaded by the user. */
    val downloadedHashes: StateFlow<Set<String>> = userLibraryRepository.getDownloadedMovies()
        .map { it.map { download -> download.hash }.toSet() }
        .catch { emit(emptySet()) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptySet()
        )

    /** User's in-progress watch history items mapped by media ID. */
    val watchHistoryMap: StateFlow<Map<String, PlaybackProgress>> = userLibraryRepository.getWatchHistory()
        .map { list -> list.associateBy { it.mediaId } }
        .catch { emit(emptyMap()) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyMap()
        )

    /** Current speech/summary job, canceled when another movie is selected. */
    private var voiceJob: Job? = null
    private var lastLoadAction: (() -> Unit)? = null

    /** Retries the last movie loading action. */
    fun retry() {
        lastLoadAction?.invoke()
    }

    /** Shows [movie] immediately, then refreshes its details and records genre visits. */
    fun setMovie(movie: Movie) {
        lastLoadAction = { setMovie(movie) }
        if (movie.tmdbId != null) {
            setTmdbMovie(movie)
            return
        }
        viewModelScope.launch {
            // Optimization: Show passed movie immediately to avoid blank loading screen without YTS cast
            val movieWithoutYtsCast = movie.copy(cast = null)
            val isFavorite = ytsRepository.isFavorite(movie.id, movie.imdbCode)
            val initialYts = buildInitialYtsReleases(movieWithoutYtsCast)
            val initialBackdrop = movieWithoutYtsCast.backgroundImageOriginal ?: movieWithoutYtsCast.backgroundImage
            val hasImdb = !movieWithoutYtsCast.imdbCode.isNullOrBlank()
            _uiState.value = DetailUiState.Success(
                movie = movieWithoutYtsCast,
                isFavorite = isFavorite,
                releasesByQuality = groupAndSortReleases(initialYts),
                backdropUrl = initialBackdrop,
                isLogoLoading = hasImdb,
                isCastLoading = hasImdb
            )

            try {
                // Fetch full details in the background (disregarding YTS cast)
                val fullDetailsResponse = ytsRepository.getMovieFullDetails(movie.id)
                var fullMovie = (fullDetailsResponse.data?.movie ?: movie).copy(cast = null)

                // Fetch richer TMDB details, director, studio, and cast if IMDb code is available
                val imdbId = fullMovie.imdbCode ?: movie.imdbCode
                var tmdbMovie: TmdbMovieResult? = null
                var director: String? = null
                var studioLogoUrl: String? = null
                var studioName: String? = null
                var logoUrl: String? = null
                if (!imdbId.isNullOrBlank()) {
                    val tmdbDetails = tmdbRepository.getMovieDetailsByImdbId(imdbId)
                    if (tmdbDetails != null) {
                        fullMovie = fullMovie.copy(
                            genres = tmdbDetails.genres.orEmpty()
                                .mapNotNull { it.name?.takeIf(String::isNotBlank) }
                                .takeIf { it.isNotEmpty() } ?: fullMovie.genres
                        )
                        director = tmdbDetails.director
                        studioLogoUrl = tmdbDetails.studioLogoUrl
                        studioName = tmdbDetails.studioName
                        logoUrl = tmdbDetails.logoUrl?.takeIf(String::isNotBlank)
                        val tmdbCast = tmdbDetails.credits?.cast.orEmpty().map { tmdbCastMember ->
                            Cast(
                                name = tmdbCastMember.name,
                                characterName = tmdbCastMember.character,
                                urlSmallImage = tmdbCastMember.fullProfileUrl
                            )
                        }

                        if (tmdbCast.isNotEmpty()) {
                            fullMovie = fullMovie.copy(cast = tmdbCast)
                        }
                    } else {
                        val tmdbCast = tmdbRepository.getMovieCastByImdbId(imdbId)
                        if (tmdbCast.isNotEmpty()) {
                            fullMovie = fullMovie.copy(cast = tmdbCast)
                        }
                    }
                    tmdbMovie = tmdbRepository.findMovieByImdbId(imdbId)
                    if (logoUrl == null) {
                        logoUrl = tmdbMovie?.id?.let { tmdbRepository.getMovieLogo(it) }
                    }
                }

                val backdropUrl = tmdbMovie?.fullBackdropUrl
                    ?: fullMovie.backgroundImageOriginal
                    ?: fullMovie.backgroundImage

                // Fetch Torrentio options in background
                val fullYtsReleases = buildInitialYtsReleases(fullMovie)
                val torrentioReleases = if (!imdbId.isNullOrBlank()) {
                    torrentioRepository.getMovieTorrents(imdbId)
                } else emptyList()

                val ratings = if (!imdbId.isNullOrBlank()) {
                    omdbRepository.getRatingsByImdbId(imdbId)
                } else null

                val mergedReleases = groupAndSortReleases(fullYtsReleases + torrentioReleases)
                _uiState.value = DetailUiState.Success(
                    movie = fullMovie,
                    isFavorite = isFavorite,
                    releasesByQuality = mergedReleases,
                    tmdbMovie = tmdbMovie,
                    director = director,
                    studioLogoUrl = studioLogoUrl,
                    studioName = studioName,
                    ratings = ratings,
                    backdropUrl = backdropUrl,
                    logoUrl = logoUrl,
                    isCastLoading = false
                )
                
                // Clear any existing voice job before starting a new one
                voiceJob?.cancel()
                voiceJob = viewModelScope.launch {
                    handleVoice(fullMovie)
                }
                
                // Record genre visits for personalization
                fullMovie.genres?.forEach { genre ->
                    ytsRepository.recordGenreVisit(genre)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val imdbId = movie.imdbCode
                var tmdbMovie: TmdbMovieResult? = null
                val tmdbCast = if (!imdbId.isNullOrBlank()) {
                    tmdbMovie = tmdbRepository.findMovieByImdbId(imdbId)
                    tmdbRepository.getMovieCastByImdbId(imdbId)
                } else emptyList()
                val movieWithCast = movie.copy(cast = tmdbCast.takeIf { it.isNotEmpty() })

                val isFavorite = ytsRepository.isFavorite(movie.id)
                val ytsReleases = buildInitialYtsReleases(movieWithCast)
                val fallbackBackdrop = tmdbMovie?.fullBackdropUrl
                    ?: movieWithCast.backgroundImageOriginal
                    ?: movieWithCast.backgroundImage
                val ratings = if (!imdbId.isNullOrBlank()) {
                    omdbRepository.getRatingsByImdbId(imdbId)
                } else null

                _uiState.value = DetailUiState.Success(
                    movie = movieWithCast,
                    isFavorite = isFavorite,
                    releasesByQuality = groupAndSortReleases(ytsReleases),
                    tmdbMovie = tmdbMovie,
                    ratings = ratings,
                    backdropUrl = fallbackBackdrop,
                    isCastLoading = false
                )
                
                voiceJob?.cancel()
                voiceJob = viewModelScope.launch {
                    handleVoice(movieWithCast)
                }
            }
        }
    }

    private fun setTmdbMovie(seed: Movie) {
        viewModelScope.launch {
            _uiState.value = DetailUiState.Loading
            try {
                val tmdbId = requireNotNull(seed.tmdbId)
                val imdbId = seed.imdbCode ?: tmdbRepository.getMovieImdbIdStrict(tmdbId)
                val details = tmdbRepository.getMovieDetails(tmdbId)
                val ytsMovie = imdbId?.let { imdb ->
                    try {
                        ytsRepository.searchMovies(imdb, 1).data?.movies.orEmpty().firstOrNull {
                            com.martinrevert.latorrentola.utils.MediaIdHelper.normalizeImdbId(it.imdbCode) ==
                                com.martinrevert.latorrentola.utils.MediaIdHelper.normalizeImdbId(imdb) &&
                                it.torrents.orEmpty().any { torrent ->
                                    !torrent.hash.isNullOrBlank() &&
                                        TorrentioMetadataParser.isOfficialMovieRelease(torrent.type)
                                }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                val movie = seed.copy(
                    id = ytsMovie?.id ?: seed.id.takeIf { it > 0 } ?: -tmdbId,
                    imdbCode = imdbId,
                    title = details?.title ?: seed.title,
                    titleLong = listOfNotNull(
                        details?.title ?: seed.title,
                        details?.releaseYear?.takeIf(String::isNotBlank)
                    ).joinToString(" "),
                    year = details?.releaseYear?.toIntOrNull() ?: seed.year,
                    rating = details?.voteAverage?.takeIf { it > 0.0 }
                        ?.let { "%.1f".format(Locale.US, it) } ?: seed.rating,
                    summary = details?.overview ?: seed.summary,
                    descriptionFull = details?.overview ?: seed.descriptionFull,
                    backgroundImage = details?.fullBackdropUrl ?: seed.backgroundImage,
                    backgroundImageOriginal = details?.fullBackdropUrl ?: seed.backgroundImageOriginal,
                    smallCoverImage = details?.fullPosterUrl ?: seed.smallCoverImage,
                    mediumCoverImage = details?.fullPosterUrl ?: seed.mediumCoverImage,
                    largeCoverImage = details?.fullPosterUrl ?: seed.largeCoverImage,
                    torrents = ytsMovie?.torrents ?: seed.torrents,
                    genres = details?.genres.orEmpty()
                        .mapNotNull { it.name?.takeIf(String::isNotBlank) }
                        .takeIf { it.isNotEmpty() } ?: seed.genres,
                    cast = details?.credits?.cast.orEmpty().map { member ->
                        Cast(
                            name = member.name,
                            characterName = member.character,
                            urlSmallImage = member.fullProfileUrl
                        )
                    }.takeIf { it.isNotEmpty() } ?: seed.cast
                )
                val isFavorite = ytsRepository.isFavorite(movie.id, imdbId)
                val tmdbMovie = imdbId?.let { tmdbRepository.findMovieByImdbId(it) }
                val torrentioReleases = imdbId?.let {
                    try {
                        torrentioRepository.getMovieTorrents(it)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }.orEmpty()
                val ytsReleases = buildInitialYtsReleases(movie)
                val ratings = imdbId?.let { omdbRepository.getRatingsByImdbId(it) }
                val logoUrl = details?.logoUrl?.takeIf(String::isNotBlank)
                    ?: tmdbRepository.getMovieLogo(tmdbId)
                _uiState.value = DetailUiState.Success(
                    movie = movie,
                    isFavorite = isFavorite,
                    releasesByQuality = groupAndSortReleases(ytsReleases + torrentioReleases),
                    tmdbMovie = tmdbMovie,
                    director = details?.director,
                    studioLogoUrl = details?.studioLogoUrl,
                    studioName = details?.studioName,
                    ratings = ratings,
                    backdropUrl = details?.fullBackdropUrl ?: movie.backgroundImageOriginal ?: movie.backgroundImage,
                    logoUrl = logoUrl,
                    isCastLoading = false
                )
                voiceJob?.cancel()
                voiceJob = viewModelScope.launch { handleVoice(movie) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.value = DetailUiState.Error(
                    UiText.DynamicString(e.localizedMessage ?: "Unable to load movie details.")
                )
            }
        }
    }

    /** Loads a movie by its YTS identifier and publishes loading, success, or error state. */
    fun setMovieById(movieId: Int) {
        lastLoadAction = { setMovieById(movieId) }
        if (movieId < 0) {
            fetchAndOpenMovieByTmdbId(tmdbMovieId = -movieId, fallbackTitle = "")
            return
        }
        viewModelScope.launch {
            _uiState.value = DetailUiState.Loading
            try {
                val isFavorite = ytsRepository.isFavorite(movieId)
                val fullDetailsResponse = ytsRepository.getMovieFullDetails(movieId)
                val movie = fullDetailsResponse.data?.movie
                if (movie != null) {
                    var fullMovie = movie.copy(cast = null)
                    val imdbId = fullMovie.imdbCode
                    var tmdbMovie: TmdbMovieResult? = null
                    var director: String? = null
                    var studioLogoUrl: String? = null
                    var studioName: String? = null
                    var logoUrl: String? = null
                    if (!imdbId.isNullOrBlank()) {
                        val tmdbDetails = tmdbRepository.getMovieDetailsByImdbId(imdbId)
                        if (tmdbDetails != null) {
                            fullMovie = fullMovie.copy(
                                genres = tmdbDetails.genres.orEmpty()
                                    .mapNotNull { it.name?.takeIf(String::isNotBlank) }
                                    .takeIf { it.isNotEmpty() } ?: fullMovie.genres
                            )
                            director = tmdbDetails.director
                            studioLogoUrl = tmdbDetails.studioLogoUrl
                            studioName = tmdbDetails.studioName
                            logoUrl = tmdbDetails.logoUrl?.takeIf(String::isNotBlank)
                            val tmdbCast = tmdbDetails.credits?.cast.orEmpty().map { tmdbCastMember ->
                                Cast(
                                    name = tmdbCastMember.name,
                                    characterName = tmdbCastMember.character,
                                    urlSmallImage = tmdbCastMember.fullProfileUrl
                                )
                            }
                            if (tmdbCast.isNotEmpty()) {
                                fullMovie = fullMovie.copy(cast = tmdbCast)
                            }
                        } else {
                            val tmdbCast = tmdbRepository.getMovieCastByImdbId(imdbId)
                            if (tmdbCast.isNotEmpty()) {
                                fullMovie = fullMovie.copy(cast = tmdbCast)
                            }
                        }
                        tmdbMovie = tmdbRepository.findMovieByImdbId(imdbId)
                        if (logoUrl == null) {
                            logoUrl = tmdbMovie?.id?.let { tmdbRepository.getMovieLogo(it) }
                        }
                    }

                    val backdropUrl = tmdbMovie?.fullBackdropUrl
                        ?: fullMovie.backgroundImageOriginal
                        ?: fullMovie.backgroundImage

                    val ytsReleases = buildInitialYtsReleases(fullMovie)
                    val torrentioReleases = if (!imdbId.isNullOrBlank()) {
                        torrentioRepository.getMovieTorrents(imdbId)
                    } else emptyList()

                    val ratings = if (!imdbId.isNullOrBlank()) {
                        omdbRepository.getRatingsByImdbId(imdbId)
                    } else null

                    val mergedReleases = groupAndSortReleases(ytsReleases + torrentioReleases)
                    _uiState.value = DetailUiState.Success(
                        movie = fullMovie,
                        isFavorite = isFavorite,
                        releasesByQuality = mergedReleases,
                        tmdbMovie = tmdbMovie,
                        director = director,
                        studioLogoUrl = studioLogoUrl,
                        studioName = studioName,
                        ratings = ratings,
                        backdropUrl = backdropUrl,
                        logoUrl = logoUrl,
                        isLogoLoading = false,
                        isCastLoading = false
                    )
                    
                    voiceJob?.cancel()
                    voiceJob = viewModelScope.launch {
                        handleVoice(fullMovie)
                    }
                    
                    fullMovie.genres?.forEach { genre ->
                        ytsRepository.recordGenreVisit(genre)
                    }
                } else {
                    _uiState.value = DetailUiState.Error(UiText.StringResource(R.string.movie_not_found))
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.value = DetailUiState.Error(UiText.DynamicString(e.localizedMessage ?: "Unknown error"))
            }
        }
    }

    /** Searches for [query] and opens the matching movie, or falls back to a TMDB TV series when unavailable. */
    fun setMovieByQuery(query: String) {
        lastLoadAction = { setMovieByQuery(query) }
        viewModelScope.launch {
            _uiState.value = DetailUiState.Loading
            val cleanImdbId = extractImdbId(query)
            val queryToSearch = cleanImdbId ?: query

            try {
                val searchResponse = ytsRepository.searchMovies(queryToSearch, 1)
                val movie = searchResponse.data?.movies?.firstOrNull()
                if (movie != null) {
                    setMovie(movie)
                    return@launch
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                // YTS search failed or returned no results; proceed to TMDB TV fallback
            }

            // Fallback: Check TMDB for a TV series matching the IMDb ID or query
            val imdbIdToTry = cleanImdbId ?: query.takeIf { it.startsWith("tt") || it.all { char -> char.isDigit() } }
            if (!imdbIdToTry.isNullOrBlank()) {
                val tvSeries = tmdbRepository.findTvSeriesByImdbId(imdbIdToTry)
                if (tvSeries != null) {
                    _uiState.value = DetailUiState.OpenTvDetail(tvSeries.id)
                    return@launch
                }
            }

            // If neither YTS nor TMDB found anything, report error
            _uiState.value = DetailUiState.Error(
                UiText.StringResource(R.string.media_not_found_query, query)
            )
        }
    }

    /** Extracts an IMDb identifier (`tt1234567`) from a query string or URL, when present. */
    private fun extractImdbId(input: String): String? {
        val regex = Regex("tt\\d{7,10}", RegexOption.IGNORE_CASE)
        return regex.find(input)?.value
    }

    /** Opens a TMDB movie directly while preserving its canonical IMDb identity. */
    fun fetchAndOpenMovieByTmdbId(tmdbMovieId: Int, fallbackTitle: String) {
        setMovie(Movie(id = -tmdbMovieId, tmdbId = tmdbMovieId, title = fallbackTitle))
    }

    /** Speaks the movie title and optionally a translated or original summary. */
    private suspend fun handleVoice(movie: Movie) {
        if (!preferenceManager.getVoiceSystem()) return

        val title = movie.title ?: ""
        val summary = movie.summary?.ifEmpty { movie.descriptionFull } ?: movie.descriptionFull ?: ""
        val useTranslation = preferenceManager.getVoiceTranslation()
        
        // Use Locale.US for a clearer English accent
        val englishLocale = Locale.US
        val spanishLocale = Locale.forLanguageTag("es-ES")

        // Always read the title in English (NEVER translated)
        if (title.isNotEmpty()) {
            voiceManager.speak(title, englishLocale)
        }

        // Wait 3 seconds before reading the summary
        delay(3.seconds)

        // Read summary if enabled
        if (preferenceManager.getVoiceSummary() && summary.isNotEmpty()) {
            if (useTranslation) {
                translationManager.translate(
                    text = summary,
                    onSuccess = { translatedText ->
                        voiceManager.speak(translatedText, spanishLocale)
                    },
                    onError = {
                        // Fallback to English accent if translation fails
                        voiceManager.speak(summary, englishLocale)
                    }
                )
            } else {
                // EXPLICITLY use English Locale for the original summary
                voiceManager.speak(summary, englishLocale)
            }
        }
    }

    /** Adds [movie] to favorites or removes it if already saved. */
    fun toggleFavorite(movie: Movie) {
        viewModelScope.launch {
            if (ytsRepository.isFavorite(movie.id, movie.imdbCode)) {
                ytsRepository.removeFavorite(movie)
                _uiState.value = (uiState.value as? DetailUiState.Success)?.copy(isFavorite = false) ?: uiState.value
            } else {
                ytsRepository.addFavorite(movie)
                _uiState.value = (uiState.value as? DetailUiState.Success)?.copy(isFavorite = true) ?: uiState.value
            }
        }
    }

    /** Cancels pending speech and stops the speech engine. */
    fun stopVoice() {
        voiceJob?.cancel()
        voiceManager.stop()
    }

    /** Saves [movie] as downloaded using the selected torrent hash and quality. */
    fun markAsDownloaded(movie: Movie, torrentHash: String, quality: String) {
        viewModelScope.launch {
            userLibraryRepository.markAsDownloaded(
                DownloadedMovie(
                    movieId = movie.id,
                    imdbId = com.martinrevert.latorrentola.utils.MediaIdHelper.normalizeImdbId(movie.imdbCode),
                    movieTitle = movie.title ?: "",
                    quality = quality,
                    hash = torrentHash,
                    timestamp = System.currentTimeMillis(),
                    movie = movie
                )
            )
        }
    }

    /** Removes a downloaded movie record by its torrent hash. */
    fun removeMovieDownload(torrentHash: String) {
        viewModelScope.launch {
            userLibraryRepository.removeDownloadedMovieByHash(torrentHash)
        }
    }

    /** Adds [language] to the excluded-language preference and syncs it to Firestore. */
    fun addLanguageToFilter(language: String, onError: (UiText) -> Unit) {
        val currentFilters = preferenceManager.getFilteredLanguages()
        val languageLower = language.lowercase()
        val filterList = currentFilters.split(",")
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toMutableList()
        
        if (!filterList.contains(languageLower)) {
            filterList.add(languageLower)
            val newFilters = filterList.joinToString(", ")
            
            viewModelScope.launch {
                // Store original state for rollback
                val originalFilters = currentFilters
                
                // Update local first
                preferenceManager.setFilteredLanguages(newFilters)
                
                try {
                    userLibraryRepository.saveFilteredLanguages(newFilters)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    // Rollback
                    preferenceManager.setFilteredLanguages(originalFilters)
                    onError(UiText.StringResource(R.string.error_sync_firestore))
                }
            }
        }
    }

    /** Marks [movie] as 100% completed in Room and Firestore. */
    fun markMovieAsCompleted(movie: Movie) {
        viewModelScope.launch {
            try {
                userLibraryRepository.markMovieAsCompleted(movie)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }

    /** Clears watch progress and downloads for [movie]. */
    fun markMovieAsUncompleted(movie: Movie) {
        viewModelScope.launch {
            try {
                userLibraryRepository.markMovieAsUncompleted(movie)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }

    /** Converts YTS torrents into [TorrentRelease] representations. */
    private fun buildInitialYtsReleases(movie: Movie): List<TorrentRelease> {
        return movie.torrents.orEmpty()
            .filter {
                !it.hash.isNullOrBlank() &&
                    TorrentioMetadataParser.isOfficialMovieRelease(it.type)
            }
            .map { torrentioRepository.fromYtsTorrent(it, movie.title.orEmpty()) }
    }

    /** Deduplicates by infoHash, groups by video quality, and sorts each group by seeds descending. */
    private fun groupAndSortReleases(releases: List<TorrentRelease>): Map<VideoQualityGroup, List<TorrentRelease>> {
        return releases.groupByQuality()
    }

    /** Cancels ongoing speech when this view model is cleared. */
    override fun onCleared() {
        voiceJob?.cancel()
        voiceManager.stop()
    }
}

/** Possible loading, success, and failure states for movie details. */
sealed interface DetailUiState {
    /** Movie details are being loaded. */
    object Loading : DetailUiState
    /**
     * Movie details are available.
     *
     * @property movie Loaded movie metadata.
     * @property isFavorite Whether the movie is in the user's favorites.
     * @property releasesByQuality Torrents grouped by quality and sorted by seeds descending.
     * @property tmdbMovie Matched TMDB movie details, when available.
     * @property backdropUrl High-resolution backdrop image URL.
     */
    data class Success(
        val movie: Movie,
        val isFavorite: Boolean,
        val releasesByQuality: Map<VideoQualityGroup, List<TorrentRelease>> = emptyMap(),
        val tmdbMovie: TmdbMovieResult? = null,
        val director: String? = null,
        val studioLogoUrl: String? = null,
        val studioName: String? = null,
        val ratings: MovieRatings? = null,
        val backdropUrl: String? = null,
        val logoUrl: String? = null,
        val isLogoLoading: Boolean = false,
        val isCastLoading: Boolean = false
    ) : DetailUiState
    /**
     * Query resolved to a TV series on TMDB.
     *
     * @property seriesId TMDB TV series identifier.
     */
    data class OpenTvDetail(val seriesId: Int) : DetailUiState
    /**
     * Movie detail lookup failed.
     *
     * @property message User-facing failure description.
     */
    data class Error(val message: UiText) : DetailUiState
}
