package com.martinrevert.latorrentola.network

import android.util.Log
import com.martinrevert.latorrentola.constants.Constants
import com.martinrevert.latorrentola.utils.AppLogger
import com.martinrevert.latorrentola.utils.PreferenceManager
import java.io.IOException
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/** Outcome of synchronizing an FCM device token with the notification backend. */
sealed class FcmSyncResult {
    /** The backend accepted the requested subscription state. */
    data object Success : FcmSyncResult()

    /** Sync was skipped because no FCM backend URL is configured in build settings. */
    data object Skipped : FcmSyncResult()

    /** A transient network, transport, or temporary server outage (5xx / 408 / 429) occurred. */
    data class TransientFailure(val reason: String) : FcmSyncResult()

    /** A non-transient client rejection (4xx) or unexpected error occurred. */
    data class PermanentFailure(val reason: String) : FcmSyncResult()
}

/**
 * Synchronizes the device's FCM token with the app backend.
 *
 * @property fcmService HTTP client for backend subscription operations.
 * @property preferenceManager stores token synchronization state.
 * @property isBackendConfigured supplies whether a real FCM backend URL is configured.
 */
@Singleton
class FcmRepository internal constructor(
    private val fcmService: FcmService,
    private val preferenceManager: PreferenceManager,
    private val isBackendConfigured: () -> Boolean
) {

    @Inject
    constructor(
        fcmService: FcmService,
        preferenceManager: PreferenceManager
    ) : this(
        fcmService = fcmService,
        preferenceManager = preferenceManager,
        isBackendConfigured = { Constants.IS_FCM_BACKEND_CONFIGURED }
    )

    /** Registers [token] with the backend and records successful synchronization. */
    suspend fun subscribe(token: String): Boolean =
        syncTokenDetailed(token, shouldSubscribe = true) is FcmSyncResult.Success

    /** Removes [token] from the backend and clears its synchronized preference on success. */
    suspend fun unsubscribe(token: String): Boolean =
        syncTokenDetailed(token, shouldSubscribe = false) is FcmSyncResult.Success

    /** Applies the requested backend subscription state for [token]. */
    suspend fun syncToken(token: String, shouldSubscribe: Boolean): Boolean =
        syncTokenDetailed(token, shouldSubscribe) is FcmSyncResult.Success

    /**
     * Applies the requested backend subscription state for [token] and returns a typed
     * [FcmSyncResult] distinguishing success, unconfigured backend, transient outages, and
     * permanent rejections.
     */
    suspend fun syncTokenDetailed(token: String, shouldSubscribe: Boolean): FcmSyncResult {
        if (!isBackendConfigured()) {
            Log.d(TAG, "FCM backend URL not configured; skipping backend token sync")
            return FcmSyncResult.Skipped
        }

        val action = if (shouldSubscribe) "subscribe" else "unsubscribe"
        return try {
            val response = if (shouldSubscribe) {
                fcmService.subscribe(token)
            } else {
                fcmService.unsubscribe(token)
            }

            if (response.isSuccessful) {
                preferenceManager.setFcmTokenSynced(shouldSubscribe)
                Log.d(TAG, "FCM backend $action succeeded")
                FcmSyncResult.Success
            } else {
                val code = response.code()
                if (isTransientHttpStatus(code)) {
                    AppLogger.w(TAG, "Transient backend error during FCM $action: HTTP $code")
                    FcmSyncResult.TransientFailure("HTTP $code")
                } else {
                    AppLogger.w(TAG, "Backend rejected FCM $action: HTTP $code")
                    FcmSyncResult.PermanentFailure("HTTP $code")
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (AppLogger.isTransientNetworkError(e) || e is IOException) {
                AppLogger.w(TAG, "Transient network error during FCM $action", e)
                FcmSyncResult.TransientFailure(e.javaClass.simpleName)
            } else {
                AppLogger.e(TAG, "Unexpected error during FCM $action", e)
                FcmSyncResult.PermanentFailure(e.javaClass.simpleName)
            }
        }
    }

    companion object {
        /** Log tag used for token synchronization diagnostics. */
        private const val TAG = "FcmRepository"

        /** Returns `true` for temporary server/rate-limit HTTP status codes. */
        internal fun isTransientHttpStatus(code: Int): Boolean =
            code >= 500 || code == 408 || code == 429
    }
}
