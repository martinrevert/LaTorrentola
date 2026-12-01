package com.martinrevert.latorrentola.utils

import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.model.YTS.Movie
import com.martinrevert.latorrentola.model.YTS.Torrent
import org.junit.Test

class MovieFilterTest {

    @Test
    fun `filterMovies should return empty list when input is null`() {
        val result = MovieFilter.filterMovies(null, "en")
        assertThat(result).isEmpty()
    }

    @Test
    fun `filterMovies should return original list when excluded languages is blank`() {
        val movies = listOf(Movie(id = 1, language = "en"))
        val result = MovieFilter.filterMovies(movies, "  ")
        assertThat(result).isEqualTo(movies)
    }

    @Test
    fun `filterMovies should filter movies correctly`() {
        val movies = listOf(
            Movie(id = 1, language = "en"),
            Movie(id = 2, language = "es"),
            Movie(id = 3, language = "fr")
        )
        val result = MovieFilter.filterMovies(movies, "en, fr")
        assertThat(result).hasSize(1)
        assertThat(result[0].id).isEqualTo(2)
    }

    @Test
    fun `filterMovies should handle null movie language`() {
        val movies = listOf(Movie(id = 1, language = null))
        val result = MovieFilter.filterMovies(movies, "en")
        assertThat(result).hasSize(1)
    }

    @Test
    fun `filterMovies should return original list when excluded list becomes empty after trim`() {
        val movies = listOf(Movie(id = 1, language = "en"))
        val result = MovieFilter.filterMovies(movies, ",,")
        assertThat(result).isEqualTo(movies)
    }

    @Test
    fun `filterMovies should exclude movies below minimum rating`() {
        val movies = listOf(
            Movie(id = 1, rating = "5.9"),
            Movie(id = 2, rating = "6"),
            Movie(id = 3, rating = "8.2"),
            Movie(id = 4, rating = null)
        )

        val result = MovieFilter.filterMovies(movies, "", minimumRating = 6f)

        assertThat(result.map { it.id }).containsExactly(2, 3).inOrder()
    }

    @Test
    fun `minimum rating zero should retain movies without a rating`() {
        val movies = listOf(Movie(id = 1, rating = null))

        val result = MovieFilter.filterMovies(movies, "", minimumRating = 0f)

        assertThat(result).isEqualTo(movies)
    }

    @Test
    fun `filterMovies should exclude known miscataloged movies by id`() {
        val movies = listOf(
            Movie(id = 59301, title = "From the Ashes", language = "en", rating = "7.4"),
            Movie(id = 100, title = "Valid Movie", language = "en", rating = "8.0")
        )

        val result = MovieFilter.filterMovies(movies, "")

        assertThat(result.map { it.id }).containsExactly(100)
    }

    @Test
    fun `official release requirement filters discovery results but remains opt in`() {
        val movies = listOf(
            Movie(id = 1, torrents = listOf(Torrent(hash = "cam", type = "camrip"))),
            Movie(id = 2, torrents = listOf(Torrent(hash = "ts", type = "ts"))),
            Movie(id = 3, torrents = listOf(Torrent(hash = "web", type = "web"))),
            Movie(id = 4, torrents = listOf(Torrent(hash = "bluray", type = "bluray"))),
            Movie(id = 5, torrents = listOf(Torrent(hash = null, type = "web")))
        )

        assertThat(MovieFilter.filterMovies(movies, "").map { it.id })
            .containsExactly(1, 2, 3, 4, 5)
        assertThat(
            MovieFilter.filterMovies(
                movies,
                "",
                requireOfficialMovieRelease = true
            ).map { it.id }
        ).containsExactly(3, 4)
    }
}
