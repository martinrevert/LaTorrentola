package com.martinrevert.latorrentola.constants

import com.martinrevert.latorrentola.BuildConfig

/** Shared endpoints and configuration values used by the app's service clients. */
object Constants {
    /** Base URL for the YTS movie API. */
    const val YTS_BASE_URL = "https://movies-api.accel.li/api/v2/"

    /** Alternative Base URL for the YTS movie API. */
    const val YTS_BASE_URL_ALTERNATIVE = "https://yts.gg/api/v2/"

    /** Base URL for the app's Firebase Cloud Messaging backend supplied by the build configuration. */
    val FCM_BASE_URL: String = BuildConfig.FCM_BASE_URL.ifBlank { "https://localhost/" }

    /** Whether a real FCM notification backend URL was supplied via build configuration. */
    val IS_FCM_BACKEND_CONFIGURED: Boolean = BuildConfig.FCM_BASE_URL.isNotBlank()

    /** Base URL for The Movie Database API. */
    const val TMDB_BASE_URL = "https://api.themoviedb.org/3/"

    /** Base URL for the EZTV television torrent API. */
    const val EZTV_BASE_URL = "https://eztvx.to/api/"

    /** Base URL for the Torrentio Stremio addon public API. */
    const val TORRENTIO_BASE_URL = "https://torrentio.strem.fun/"

    /** Base URL for the OMDb API. */
    const val OMDB_BASE_URL = "https://www.omdbapi.com/"

    /** Public HTTPS endpoint serving the self-hosted release APK manifest supplied by the build configuration. */
    const val APK_UPDATE_MANIFEST_URL: String = BuildConfig.APK_UPDATE_MANIFEST_URL

    /** Public HTTPS endpoint serving the self-hosted animated splash manifest supplied by the build configuration. */
    const val SPLASH_MANIFEST_URL: String = BuildConfig.SPLASH_MANIFEST_URL

    /** Default page size requested from paginated movie endpoints. */
    const val PAGE_SIZE = 50

    /** OAuth web client identifier supplied by the build configuration. */
    const val WEB_CLIENT_ID = BuildConfig.WEB_CLIENT_ID
}
