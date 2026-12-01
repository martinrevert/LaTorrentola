package com.martinrevert.latorrentola.network

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.LocalDate

class MovieCatalogRecencyTest {
    private val today = LocalDate.of(2026, 12, 1)

    @Test
    fun `popular movies include releases within the previous two years`() {
        assertThat(isWithinHomeMovieRecencyWindow("2024-12-01", today)).isTrue()
        assertThat(isWithinHomeMovieRecencyWindow("2026-12-01", today)).isTrue()
    }

    @Test
    fun `popular movies exclude older future and missing release dates`() {
        assertThat(isWithinHomeMovieRecencyWindow("2024-11-30", today)).isFalse()
        assertThat(isWithinHomeMovieRecencyWindow("2027-01-01", today)).isFalse()
        assertThat(isWithinHomeMovieRecencyWindow(null, today)).isFalse()
        assertThat(isWithinHomeMovieRecencyWindow("unknown", today)).isFalse()
    }
}
