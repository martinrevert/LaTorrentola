package com.martinrevert.latorrentola.network

import com.martinrevert.latorrentola.model.TMDB.TmdbMoviePage
import com.martinrevert.latorrentola.model.TMDB.TmdbMovieSummary
import com.martinrevert.latorrentola.model.YTS.Movie
import com.martinrevert.latorrentola.utils.MediaIdHelper
import com.martinrevert.latorrentola.utils.TorrentioMetadataParser
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.time.LocalDate

data class MovieCatalogPage(
    val movies: List<Movie>,
    val hasMore: Boolean
)

internal fun isWithinHomeMovieRecencyWindow(
    releaseDate: String?,
    today: LocalDate = LocalDate.now()
): Boolean {
    val releasedOn = releaseDate?.let { dateStr ->
        runCatching { LocalDate.parse(dateStr) }.getOrNull()
            ?: runCatching { LocalDate.parse("$dateStr-01") }.getOrNull()
            ?: runCatching { LocalDate.parse("$dateStr-01-01") }.getOrNull()
    } ?: return false
    val cutoff = today.minusYears(2)
    return !releasedOn.isBefore(cutoff) && !releasedOn.isAfter(today)
}

/**
 * Supplies TMDB movie catalog pages, retaining only titles with confirmed Torrentio or YTS releases.
 */
@Singleton
class MovieCatalogRepository @Inject constructor(
    private val tmdbRepository: TmdbRepository,
    private val ytsRepository: YtsRepository,
    private val torrentioRepository: TorrentioRepository?
) {
    private data class Availability(
        val checkedAtMs: Long,
        val ytsMovie: Movie?,
        val hasTorrents: Boolean
    )

    private val availabilityByImdbId = ConcurrentHashMap<String, Availability>()
    private data class CachedHomePage(val page: MovieCatalogPage, val cachedAtMs: Long)
    private val homePageCache = ConcurrentHashMap<Int, CachedHomePage>()
    private val homeLock = Mutex()

    suspend fun searchMovies(query: String, page: Int): MovieCatalogPage {
        val tmdbPage = tmdbRepository.searchMovies(query = query, page = page)
        val semaphore = Semaphore(MAX_AVAILABILITY_CHECKS)
        val movies = coroutineScope {
            tmdbPage.results.orEmpty().map { candidate ->
                async {
                    semaphore.withPermit {
                        try {
                            val imdbId = tmdbRepository.getMovieImdbIdStrict(candidate.id)
                                ?.let(MediaIdHelper::normalizeImdbId)
                                ?: return@withPermit null
                            mapMovieCandidate(candidate, imdbId, ytsMovie = null)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        return MovieCatalogPage(movies = movies, hasMore = page < tmdbPage.totalPages)
    }

    suspend fun getHomeMovies(page: Int, forceRefresh: Boolean = false): MovieCatalogPage {
        if (forceRefresh && page == 1) homePageCache.clear()
        val now = System.currentTimeMillis()
        homePageCache[page]?.takeIf { now - it.cachedAtMs < HOME_PAGE_CACHE_TTL_MS }?.let { return it.page }

        return homeLock.withLock {
            val checkedAtMs = System.currentTimeMillis()
            homePageCache[page]?.takeIf { checkedAtMs - it.cachedAtMs < HOME_PAGE_CACHE_TTL_MS }?.let {
                return@withLock it.page
            }
            loadHomeMovies(page).also {
                homePageCache[page] = CachedHomePage(it, System.currentTimeMillis())
            }
        }
    }

    /** Warms the TMDB-first Home catalog independently of Login screen lifecycle. */
    fun prefetchHomeFirstPage() {
        prefetchScope.launch {
            try {
                getHomeMovies(page = 1)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Home retries the request when opened; speculative prefetch must not block login.
            }
        }
    }

    private suspend fun loadHomeMovies(page: Int): MovieCatalogPage = coroutineScope {
        val popularDeferred = async { tmdbRepository.getPopularMovies(page) }
        val nowPlayingDeferred = async { tmdbRepository.getNowPlayingMovies(page) }
        val popular = popularDeferred.await()
        val nowPlaying = nowPlayingDeferred.await()
        val popularMovies = popular.results.orEmpty()
        val candidates = buildList {
            val recentMovies = nowPlaying.results.orEmpty()
            repeat(maxOf(popularMovies.size, recentMovies.size)) { index ->
                popularMovies.getOrNull(index)?.let(::add)
                recentMovies.getOrNull(index)?.let(::add)
            }
        }
            .distinctBy { it.id }
            .filter { isWithinHomeMovieRecencyWindow(it.releaseDate) }

        MovieCatalogPage(
            movies = filterAvailable(candidates),
            hasMore = page < maxOf(popular.totalPages, nowPlaying.totalPages)
        )
    }

    private suspend fun filterAvailable(candidates: List<TmdbMovieSummary>): List<Movie> = coroutineScope {
        val errors = ConcurrentLinkedQueue<Throwable>()
        val semaphore = Semaphore(MAX_AVAILABILITY_CHECKS)
        val results = candidates.map { candidate ->
            async {
                semaphore.withPermit {
                    try {
                        resolveAvailableMovie(candidate)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        errors.add(e)
                        null
                    }
                }
            }
        }.awaitAll()
        val available = results.filterNotNull()
        if (available.isEmpty() && errors.isNotEmpty()) {
            throw MovieAvailabilityException(
                "Could not verify movie torrent availability.",
                errors.peek() ?: IllegalStateException("Availability failed without a reported cause.")
            )
        }
        available
    }

    private suspend fun resolveAvailableMovie(candidate: TmdbMovieSummary): Movie? {
        val imdbId = tmdbRepository.getMovieImdbIdStrict(candidate.id)
            ?.let(MediaIdHelper::normalizeImdbId)
            ?: return null
        val cached = availabilityByImdbId[imdbId]
            ?.takeIf { System.currentTimeMillis() - it.checkedAtMs < AVAILABILITY_CACHE_TTL_MS }
        val availability = cached ?: checkAvailability(imdbId).also {
            availabilityByImdbId[imdbId] = it
        }
        if (!availability.hasTorrents) return null

        return mapMovieCandidate(candidate, imdbId, availability.ytsMovie)
    }

    private suspend fun checkAvailability(imdbId: String): Availability = coroutineScope {
        val ytsDeferred = async {
            try {
                val response = ytsRepository.searchMovies(imdbId, page = 1)
                response.data?.movies.orEmpty().firstOrNull { movie ->
                    MediaIdHelper.normalizeImdbId(movie.imdbCode) == imdbId &&
                        movie.torrents.orEmpty().any { torrent ->
                            !torrent.hash.isNullOrBlank() &&
                                TorrentioMetadataParser.isOfficialMovieRelease(torrent.type)
                        }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProviderCheck.Failed(e)
            }
        }
        val torrentioDeferred = async {
            try {
                val repository = torrentioRepository
                    ?: throw IllegalStateException("Torrentio is not configured.")
                repository.getMovieTorrentsStrict(imdbId).any { release ->
                    TorrentioMetadataParser.isOfficialMovieRelease(release.title)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProviderCheck.Failed(e)
            }
        }

        val ytsResult = ytsDeferred.await()
        val torrentioResult = torrentioDeferred.await()
        val ytsMovie = ytsResult as? Movie
        val ytsError = (ytsResult as? ProviderCheck.Failed)?.cause
        val torrentioHasTorrents = torrentioResult as? Boolean
        val torrentioError = (torrentioResult as? ProviderCheck.Failed)?.cause

        if (ytsError != null && torrentioError != null) {
            throw MovieAvailabilityException("Both movie torrent providers failed.", ytsError)
        }
        if (ytsError != null && torrentioHasTorrents != true) {
            throw MovieAvailabilityException("Movie torrent availability could not be verified.", ytsError)
        }
        if (torrentioError != null && ytsResult !is Movie) {
            throw MovieAvailabilityException("Movie torrent availability could not be verified.", torrentioError)
        }

        Availability(
            checkedAtMs = System.currentTimeMillis(),
            ytsMovie = ytsMovie,
            hasTorrents = ytsMovie != null || torrentioHasTorrents == true
        )
    }

    private fun mapMovieCandidate(
        candidate: TmdbMovieSummary,
        imdbId: String,
        ytsMovie: Movie?
    ): Movie = Movie(
        id = ytsMovie?.id ?: -candidate.id,
        imdbCode = imdbId,
        title = candidate.title ?: candidate.originalTitle,
        titleEnglish = candidate.originalTitle,
        titleLong = listOfNotNull(
            candidate.title ?: candidate.originalTitle,
            candidate.releaseYear.takeIf(String::isNotBlank)
        ).joinToString(" "),
        year = candidate.releaseYear.toIntOrNull(),
        rating = candidate.voteAverage?.takeIf { it > 0.0 }
            ?.let { "%.1f".format(java.util.Locale.US, it) },
        summary = candidate.overview,
        language = candidate.originalLanguage,
        backgroundImage = candidate.fullBackdropUrl,
        backgroundImageOriginal = candidate.fullBackdropUrl,
        smallCoverImage = candidate.fullPosterUrl,
        mediumCoverImage = candidate.fullPosterUrl,
        largeCoverImage = candidate.fullPosterUrl,
        torrents = ytsMovie?.torrents,
        tmdbId = candidate.id
    )

    private sealed interface ProviderCheck {
        data class Failed(val cause: Throwable) : ProviderCheck
    }

    companion object {
        private const val MAX_AVAILABILITY_CHECKS = 6
        private const val AVAILABILITY_CACHE_TTL_MS = 15 * 60 * 1000L
        private const val HOME_PAGE_CACHE_TTL_MS = 3 * 60 * 1000L
        private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

class MovieAvailabilityException(message: String, cause: Throwable) : Exception(message, cause)
