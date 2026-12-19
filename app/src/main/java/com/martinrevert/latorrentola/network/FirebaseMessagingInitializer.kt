package com.martinrevert.latorrentola.network

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.installations.FirebaseInstallationsException
import com.google.firebase.messaging.FirebaseMessaging
import com.martinrevert.latorrentola.utils.AppLogger
import com.martinrevert.latorrentola.utils.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Creates the notification channel and coordinates FCM topic/backend subscriptions.
 *
 * @property context Application context for notification services and permissions.
 * @property preferenceManager stores notification and retry preferences.
 * @property fcmRepository synchronizes tokens with the app backend.
 * @property scope background coroutine scope used for backend token synchronization.
 * @property nowMs monotonic millisecond clock used for transient failure cooldowns.
 */
@Singleton
class FirebaseMessagingInitializer internal constructor(
    @ApplicationContext private val context: Context,
    private val preferenceManager: PreferenceManager,
    private val fcmRepository: FcmRepository,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long
) {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        preferenceManager: PreferenceManager,
        fcmRepository: FcmRepository
    ) : this(
        context = context,
        preferenceManager = preferenceManager,
        fcmRepository = fcmRepository,
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        nowMs = { System.nanoTime() / 1_000_000L }
    )

    private val syncStateLock = Any()
    private var inFlightSyncTarget: Pair<String, Boolean>? = null
    private var inFlightSyncJob: Job? = null
    private var backendSyncPausedForSession: Boolean = false
    private var lastTransientFailureAtMs: Long? = null
    private var lastAttemptedToken: String? = null

    /** Creates required notification resources and synchronizes the initial topic state. */
    fun initialize() {
        ensureNotificationChannel()
        syncTopicSubscription(shouldSubscribeToNotifications())
    }

    /** Subscribes to broadcast notifications when push notifications are enabled. */
    fun subscribeToDefaultTopic() {
        if (preferenceManager.isPushEnabled()) {
            syncTopicSubscription(true)
        }
    }

    /** Removes the device from the broadcast notification topic. */
    fun unsubscribeFromDefaultTopic() {
        syncTopicSubscription(false)
    }

    /** Creates the general notification channel on Android O and newer if it is absent. */
    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val existingChannel = notificationManager.getNotificationChannel(
            FirebaseMessagingConfig.DEFAULT_CHANNEL_ID
        )
        if (existingChannel != null) return

        val channel = NotificationChannel(
            FirebaseMessagingConfig.DEFAULT_CHANNEL_ID,
            FirebaseMessagingConfig.DEFAULT_CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = FirebaseMessagingConfig.DEFAULT_CHANNEL_DESCRIPTION
        }

        notificationManager.createNotificationChannel(channel)
    }

    /**
     * Applies the requested FCM topic state and mirrors it to the backend.
     *
     * @param shouldSubscribe `true` to join the topic, `false` to leave it.
     */
    fun syncTopicSubscription(shouldSubscribe: Boolean) {
        if (shouldSubscribe != preferenceManager.isFcmTopicSubscribed()) {
            synchronized(syncStateLock) {
                backendSyncPausedForSession = false
                lastTransientFailureAtMs = null
            }
        }

        val messaging = try {
            FirebaseMessaging.getInstance()
        } catch (e: Exception) {
            Log.w(TAG, "FirebaseMessaging is not initialized or available", e)
            return
        }

        if (shouldSubscribe) {
            messaging.subscribeToTopic(FirebaseMessagingConfig.TOPIC_ALL)
                .addOnCompleteListener { task ->
                    if (task.isSuccessful) {
                        preferenceManager.setFcmTopicSubscribed(true)
                        Log.d(TAG, "Subscribed to topic '${FirebaseMessagingConfig.TOPIC_ALL}'")
                        syncWithBackend(true)
                    } else {
                        val isFisError = handleFirebaseInstallationsError(task.exception)
                        Log.w(TAG, "Topic subscription failed: ${task.exception?.message}", task.exception)
                        // If subscription failed due to FIS auth token error, skip immediate backend sync to prevent duplicate failing FIS requests
                        if (!isFisError) {
                            syncWithBackend(true)
                        }
                    }
                }
            return
        }

        messaging.unsubscribeFromTopic(FirebaseMessagingConfig.TOPIC_ALL)
            .addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    preferenceManager.setFcmTopicSubscribed(false)
                    Log.d(TAG, "Unsubscribed from topic '${FirebaseMessagingConfig.TOPIC_ALL}'")
                    syncWithBackend(false)
                } else {
                    val isFisError = handleFirebaseInstallationsError(task.exception)
                    Log.w(TAG, "Topic unsubscription failed: ${task.exception?.message}", task.exception)
                    if (!isFisError) {
                        syncWithBackend(false)
                    }
                }
            }
    }

    /** Synchronizes the current FCM token with the backend after topic processing. */
    private fun syncWithBackend(shouldSubscribe: Boolean) {
        val messaging = try {
            FirebaseMessaging.getInstance()
        } catch (e: Exception) {
            Log.w(TAG, "FirebaseMessaging is not initialized or available for backend sync", e)
            return
        }

        messaging.token.addOnCompleteListener { task ->
            if (!task.isSuccessful) {
                handleFirebaseInstallationsError(task.exception)
                Log.w(TAG, "FCM token fetch failed for backend sync: ${task.exception?.message}", task.exception)
                return@addOnCompleteListener
            }

            val token = task.result
            if (token.isNullOrBlank()) return@addOnCompleteListener

            syncTokenWithBackend(token, shouldSubscribe)
        }
    }

    /**
     * Synchronizes [token] with the notification backend, deduplicating concurrent or already-synced
     * requests and handling transient vs permanent failures without disabling FCM topic delivery or
     * reporting synthetic Crashlytics exceptions.
     */
    internal fun syncTokenWithBackend(token: String, shouldSubscribe: Boolean) {
        if (token.isBlank()) return

        val previousToken = preferenceManager.getFcmToken()
        val tokenChanged = previousToken != token
        if (tokenChanged) {
            preferenceManager.setFcmToken(token)
            preferenceManager.setFcmTokenSynced(false)
        }

        val isAlreadySynced = !tokenChanged && preferenceManager.isFcmTokenSynced()
        val target = token to shouldSubscribe
        val currentTimeMs = nowMs()
        var jobToCancel: Job? = null
        val shouldProceed = synchronized(syncStateLock) {
            if (tokenChanged || (lastAttemptedToken != null && lastAttemptedToken != token)) {
                backendSyncPausedForSession = false
                lastTransientFailureAtMs = null
            }
            lastAttemptedToken = token

            val lastFailure = lastTransientFailureAtMs
            val hasInFlightSubscribeForToken = inFlightSyncTarget == (token to true)
            if (shouldSubscribe && isAlreadySynced && inFlightSyncTarget == null) {
                false
            } else if (!shouldSubscribe && !isAlreadySynced && !hasInFlightSubscribeForToken) {
                false
            } else if (inFlightSyncTarget == target) {
                false
            } else if (shouldSubscribe && backendSyncPausedForSession) {
                false
            } else if (shouldSubscribe && lastFailure != null &&
                (currentTimeMs - lastFailure) in 0 until TRANSIENT_RETRY_COOLDOWN_MS
            ) {
                false
            } else {
                jobToCancel = inFlightSyncJob
                inFlightSyncTarget = target
                true
            }
        }
        if (!shouldProceed) return
        jobToCancel?.cancel()

        val launchedJob = scope.launch {
            try {
                val result = fcmRepository.syncTokenDetailed(token, shouldSubscribe)
                val isStillCurrent = synchronized(syncStateLock) { inFlightSyncTarget == target }
                if (isStillCurrent) {
                    handleBackendSyncResult(shouldSubscribe, result)
                }
            } finally {
                synchronized(syncStateLock) {
                    if (inFlightSyncTarget == target) {
                        inFlightSyncTarget = null
                        inFlightSyncJob = null
                    }
                }
            }
        }
        synchronized(syncStateLock) {
            if (inFlightSyncTarget == target && launchedJob.isActive) {
                inFlightSyncJob = launchedJob
            }
        }
    }

    /** Applies retry, cooldown, and preference updates for a completed backend sync [result]. */
    private fun handleBackendSyncResult(shouldSubscribe: Boolean, result: FcmSyncResult) {
        if (shouldSubscribe) {
            when (result) {
                FcmSyncResult.Success -> {
                    preferenceManager.setFcmRetryCount(0)
                    preferenceManager.setFcmTokenSynced(true)
                    synchronized(syncStateLock) {
                        backendSyncPausedForSession = false
                        lastTransientFailureAtMs = null
                    }
                }

                FcmSyncResult.Skipped -> {
                    // Backend URL is not configured; keep FCM topic notifications active without counting retries.
                }

                is FcmSyncResult.TransientFailure -> {
                    synchronized(syncStateLock) {
                        lastTransientFailureAtMs = nowMs()
                    }
                    AppLogger.w(
                        TAG,
                        "Backend token sync deferred due to transient failure (${result.reason}); will retry later."
                    )
                }

                is FcmSyncResult.PermanentFailure -> {
                    preferenceManager.incrementFcmRetryCount()
                    val retryCount = preferenceManager.getFcmRetryCount()
                    AppLogger.w(
                        TAG,
                        "Backend token sync rejected (${result.reason}). Retry count: $retryCount/$MAX_BACKEND_SYNC_RETRIES"
                    )
                    if (retryCount >= MAX_BACKEND_SYNC_RETRIES) {
                        AppLogger.w(
                            TAG,
                            "Max backend token sync retries ($MAX_BACKEND_SYNC_RETRIES) reached (${result.reason}). " +
                                "Pausing backend token sync for this session while keeping push notifications enabled."
                        )
                        synchronized(syncStateLock) {
                            backendSyncPausedForSession = true
                        }
                        preferenceManager.setFcmRetryCount(0)
                    }
                }
            }
        } else {
            if (result is FcmSyncResult.Success) {
                preferenceManager.setFcmTokenSynced(false)
                preferenceManager.setFcmRetryCount(0)
                synchronized(syncStateLock) {
                    backendSyncPausedForSession = false
                    lastTransientFailureAtMs = null
                }
            }
        }
    }

    /**
     * Detects Firebase Installations Service (FIS) authentication errors, logs diagnostic instructions,
     * and attempts to reset stale local installation ID instances.
     *
     * @return `true` if an FIS authentication or installations error was identified.
     */
    private fun handleFirebaseInstallationsError(exception: Exception?): Boolean {
        if (exception == null) return false
        val message = exception.message ?: ""
        val cause = exception.cause
        val causeMessage = cause?.message ?: ""

        val isFisError = exception is FirebaseInstallationsException ||
                cause is FirebaseInstallationsException ||
                message.contains("FIS", ignoreCase = true) ||
                message.contains("FirebaseInstallations", ignoreCase = true) ||
                message.contains("API_KEY_ANDROID_APP_BLOCKED", ignoreCase = true) ||
                causeMessage.contains("FIS", ignoreCase = true) ||
                causeMessage.contains("API_KEY_ANDROID_APP_BLOCKED", ignoreCase = true)

        if (isFisError) {
            AppLogger.w(
                TAG,
                "FIS auth token failure detected (API_KEY_ANDROID_APP_BLOCKED / PERMISSION_DENIED). " +
                        "In Google Cloud Console, allow 'com.martinrevert.latorrentola.debug' and its SHA-1 under API Key restrictions for 'firebaseinstallations.googleapis.com'."
            )
            try {
                FirebaseInstallations.getInstance().delete().addOnCompleteListener { task ->
                    if (!task.isSuccessful) {
                        Log.w(TAG, "Asynchronous FirebaseInstallations reset failed: ${task.exception?.message}", task.exception)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to reset stale FirebaseInstallations instance", e)
            }
        }
        return isFisError
    }

    /** Checks app preference and platform permission state before allowing notifications. */
    private fun shouldSubscribeToNotifications(): Boolean {
        if (!preferenceManager.isPushEnabled()) return false
        
        val notificationsEnabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        if (!notificationsEnabled) return false

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true

        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        /** Log tag used for FCM initialization diagnostics. */
        private const val TAG = "FirebaseMessagingInit"

        /** Maximum consecutive permanent backend rejections before pausing sync for the session. */
        internal const val MAX_BACKEND_SYNC_RETRIES = 5

        /** Minimum delay before retrying backend token sync after a transient failure. */
        internal const val TRANSIENT_RETRY_COOLDOWN_MS = 60_000L
    }
}
