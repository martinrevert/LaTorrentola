package com.martinrevert.latorrentola.network

import java.util.Locale

/** Provides the language tag TMDB uses for localized response data. */
internal object TmdbLanguage {
    const val ENGLISH = "en-US"

    /**
     * Returns the Android system locale as a TMDB language tag.
     *
     * TMDB documents language tags in language-region form, so common English and Spanish
     * locales without an explicit region use en-US and es-ES respectively.
     */
    fun current(): String {
        val locale = Locale.getDefault()
        if (locale.country.isNotBlank()) return locale.toLanguageTag()

        return when (locale.language.lowercase(Locale.ROOT)) {
            "en" -> ENGLISH
            "es" -> "es-ES"
            else -> locale.toLanguageTag()
        }
    }

    fun isEnglish(language: String): Boolean =
        language.substringBefore('-').equals("en", ignoreCase = true)

    /**
     * Returns comma-separated language tags for TMDB image queries (logos, backdrops).
     * Prioritizes the active device language, then English as universal fallback, then null (neutral).
     */
    fun imageLanguages(): String {
        val lang = Locale.getDefault().language.lowercase(Locale.ROOT)
        return if (lang == "en" || lang.isBlank()) {
            "en,null"
        } else {
            "$lang,en,null"
        }
    }
}
