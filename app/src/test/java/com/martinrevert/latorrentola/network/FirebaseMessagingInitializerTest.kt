package com.martinrevert.latorrentola.network

import android.content.Context
import com.martinrevert.latorrentola.utils.AppLogger
import com.martinrevert.latorrentola.utils.PreferenceManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FirebaseMessagingInitializerTest {

    private val context: Context = mockk(relaxed = true)
    private val preferenceManager: PreferenceManager = mockk(relaxed = true)
    private val fcmRepository: FcmRepository = mockk(relaxed = true)
    private val crashlyticsManager: CrashlyticsManager = mockk(relaxed = true)

    private var currentTimeMs: Long = 1_000L

    private fun createInitializer(scope: TestScope): FirebaseMessagingInitializer =
        FirebaseMessagingInitializer(
            context = context,
            preferenceManager = preferenceManager,
            fcmRepository = fcmRepository,
            scope = scope,
            nowMs = { currentTimeMs }
        )

    @Before
    fun setUp() {
        AppLogger.init(crashlyticsManager)
        currentTimeMs = 1_000L
        every { preferenceManager.getFcmToken() } returns null
        every { preferenceManager.isFcmTokenSynced() } returns false
    }

    @After
    fun tearDown() {
        AppLogger.setCrashlyticsManagerForTesting(null)
    }

    @Test
    fun `subscribeToDefaultTopic checks push preference when disabled`() = runTest {
        every { preferenceManager.isPushEnabled() } returns false
        val initializer = createInitializer(this)

        initializer.subscribeToDefaultTopic()

        verify(exactly = 0) { preferenceManager.setFcmTopicSubscribed(any()) }
    }

    @Test
    fun `unsubscribeFromDefaultTopic does not crash when unauthenticated`() = runTest {
        every { preferenceManager.isPushEnabled() } returns true
        val initializer = createInitializer(this)

        initializer.unsubscribeFromDefaultTopic()
    }

    @Test
    fun `syncTokenWithBackend skips redundant call when same token is already synced`() = runTest {
        every { preferenceManager.getFcmToken() } returns "token_1"
        every { preferenceManager.isFcmTokenSynced() } returns true
        val initializer = createInitializer(this)

        initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
        advanceUntilIdle()

        coVerify(exactly = 0) { fcmRepository.syncTokenDetailed(any(), any()) }
    }

    @Test
    fun `syncTokenWithBackend deduplicates concurrent in-flight syncs for same token`() = runTest {
        val gate = CompletableDeferred<FcmSyncResult>()
        coEvery { fcmRepository.syncTokenDetailed("token_1", true) } coAnswers { gate.await() }
        val initializer = createInitializer(this)

        initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
        initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
        gate.complete(FcmSyncResult.Success)
        advanceUntilIdle()

        coVerify(exactly = 1) { fcmRepository.syncTokenDetailed("token_1", true) }
        verify { preferenceManager.setFcmRetryCount(0) }
        verify { preferenceManager.setFcmTokenSynced(true) }
    }

    @Test
    fun `syncTokenWithBackend transient failure enforces cooldown and never disables push or reports Crashlytics non-fatal`() = runTest {
        every { preferenceManager.getFcmToken() } returns "token_1"
        coEvery { fcmRepository.syncTokenDetailed("token_1", true) } returns FcmSyncResult.TransientFailure("HTTP 503")
        val initializer = createInitializer(this)

        initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
        advanceUntilIdle()

        // Immediate retry within cooldown window is suppressed
        currentTimeMs += 10_000L
        initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
        advanceUntilIdle()

        coVerify(exactly = 1) { fcmRepository.syncTokenDetailed("token_1", true) }
        verify(exactly = 0) { preferenceManager.incrementFcmRetryCount() }
        verify(exactly = 0) { preferenceManager.setPushEnabled(false) }
        verify(exactly = 0) { crashlyticsManager.logError(any(), any(), any()) }

        // After cooldown elapses, retry runs again
        currentTimeMs += FirebaseMessagingInitializer.TRANSIENT_RETRY_COOLDOWN_MS
        initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
        advanceUntilIdle()

        coVerify(exactly = 2) { fcmRepository.syncTokenDetailed("token_1", true) }
    }

    @Test
    fun `syncTokenWithBackend permanent failures pause session at max retries without Crashlytics non-fatal or disabling push`() = runTest {
        var retryCount = 0
        every { preferenceManager.getFcmToken() } returns "token_1"
        every { preferenceManager.incrementFcmRetryCount() } answers { retryCount++ }
        every { preferenceManager.getFcmRetryCount() } answers { retryCount }
        every { preferenceManager.setFcmRetryCount(any()) } answers { retryCount = firstArg() }
        coEvery { fcmRepository.syncTokenDetailed("token_1", true) } returns FcmSyncResult.PermanentFailure("HTTP 404")

        val initializer = createInitializer(this)

        repeat(FirebaseMessagingInitializer.MAX_BACKEND_SYNC_RETRIES + 2) {
            initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
            advanceUntilIdle()
        }

        coVerify(exactly = FirebaseMessagingInitializer.MAX_BACKEND_SYNC_RETRIES) {
            fcmRepository.syncTokenDetailed("token_1", true)
        }
        verify(exactly = 0) { preferenceManager.setPushEnabled(false) }
        verify(exactly = 0) { crashlyticsManager.logError(any(), any(), any()) }
        verify { preferenceManager.setFcmRetryCount(0) }
        verify {
            crashlyticsManager.log(
                match { it.contains("Max backend token sync retries") && it.contains("WARN:") }
            )
        }
    }

    @Test
    fun `syncTokenWithBackend skipped result does not increment retries or disable push`() = runTest {
        every { preferenceManager.getFcmToken() } returns "token_1"
        coEvery { fcmRepository.syncTokenDetailed("token_1", true) } returns FcmSyncResult.Skipped
        val initializer = createInitializer(this)

        initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
        advanceUntilIdle()

        verify(exactly = 0) { preferenceManager.incrementFcmRetryCount() }
        verify(exactly = 0) { preferenceManager.setPushEnabled(false) }
        verify(exactly = 0) { crashlyticsManager.logError(any(), any(), any()) }
    }

    @Test
    fun `syncTokenWithBackend resumes backend sync when FCM token rotates after session pause`() = runTest {
        var retryCount = 0
        every { preferenceManager.getFcmToken() } returns "token_1"
        every { preferenceManager.incrementFcmRetryCount() } answers { retryCount++ }
        every { preferenceManager.getFcmRetryCount() } answers { retryCount }
        every { preferenceManager.setFcmRetryCount(any()) } answers { retryCount = firstArg() }
        coEvery { fcmRepository.syncTokenDetailed("token_1", true) } returns FcmSyncResult.PermanentFailure("HTTP 400")
        coEvery { fcmRepository.syncTokenDetailed("token_2", true) } returns FcmSyncResult.Success

        val initializer = createInitializer(this)

        repeat(FirebaseMessagingInitializer.MAX_BACKEND_SYNC_RETRIES) {
            initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
            advanceUntilIdle()
        }

        initializer.syncTokenWithBackend("token_2", shouldSubscribe = true)
        advanceUntilIdle()

        verify { preferenceManager.setFcmToken("token_2") }
        coVerify(exactly = 1) { fcmRepository.syncTokenDetailed("token_2", true) }
        verify { preferenceManager.setFcmTokenSynced(true) }
    }

    @Test
    fun `syncTokenWithBackend unsubscribe clears synced flag and resets retry count on success`() = runTest {
        every { preferenceManager.getFcmToken() } returns "token_1"
        every { preferenceManager.isFcmTokenSynced() } returns true
        coEvery { fcmRepository.syncTokenDetailed("token_1", false) } returns FcmSyncResult.Success
        val initializer = createInitializer(this)

        initializer.syncTokenWithBackend("token_1", shouldSubscribe = false)
        advanceUntilIdle()

        coVerify(exactly = 1) { fcmRepository.syncTokenDetailed("token_1", false) }
        verify { preferenceManager.setFcmTokenSynced(false) }
        verify { preferenceManager.setFcmRetryCount(0) }
    }

    @Test
    fun `syncTokenWithBackend resumes backend sync on token rotation even when preferenceManager already persisted new token`() = runTest {
        var storedToken: String? = "token_1"
        var retryCount = 0
        every { preferenceManager.getFcmToken() } answers { storedToken }
        every { preferenceManager.incrementFcmRetryCount() } answers { retryCount++ }
        every { preferenceManager.getFcmRetryCount() } answers { retryCount }
        every { preferenceManager.setFcmRetryCount(any()) } answers { retryCount = firstArg() }
        coEvery { fcmRepository.syncTokenDetailed("token_1", true) } returns FcmSyncResult.PermanentFailure("HTTP 400")
        coEvery { fcmRepository.syncTokenDetailed("token_2", true) } returns FcmSyncResult.Success

        val initializer = createInitializer(this)

        repeat(FirebaseMessagingInitializer.MAX_BACKEND_SYNC_RETRIES) {
            initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
            advanceUntilIdle()
        }

        // Simulate MyFirebaseMessagingService.onNewToken persisting the rotated token first
        storedToken = "token_2"
        every { preferenceManager.isFcmTokenSynced() } returns false

        initializer.syncTokenWithBackend("token_2", shouldSubscribe = true)
        advanceUntilIdle()

        coVerify(exactly = 1) { fcmRepository.syncTokenDetailed("token_2", true) }
        verify { preferenceManager.setFcmTokenSynced(true) }
    }

    @Test
    fun `syncTokenWithBackend cancels in-flight subscribe and executes unsubscribe without overwriting synced state`() = runTest {
        val subscribeGate = CompletableDeferred<FcmSyncResult>()
        every { preferenceManager.getFcmToken() } returns "token_1"
        every { preferenceManager.isFcmTokenSynced() } returns false
        coEvery { fcmRepository.syncTokenDetailed("token_1", true) } coAnswers { subscribeGate.await() }
        coEvery { fcmRepository.syncTokenDetailed("token_1", false) } returns FcmSyncResult.Success

        val initializer = createInitializer(this)

        initializer.syncTokenWithBackend("token_1", shouldSubscribe = true)
        initializer.syncTokenWithBackend("token_1", shouldSubscribe = false)
        subscribeGate.complete(FcmSyncResult.Success)
        advanceUntilIdle()

        coVerify(exactly = 1) { fcmRepository.syncTokenDetailed("token_1", false) }
        verify(exactly = 0) { preferenceManager.setFcmTokenSynced(true) }
        verify { preferenceManager.setFcmTokenSynced(false) }
    }

    @Test
    fun `syncTokenWithBackend skips spurious unsubscribe for never-subscribed new token`() = runTest {
        every { preferenceManager.getFcmToken() } returns null
        every { preferenceManager.isFcmTokenSynced() } returns false
        val initializer = createInitializer(this)

        initializer.syncTokenWithBackend("new_token", shouldSubscribe = false)
        advanceUntilIdle()

        coVerify(exactly = 0) { fcmRepository.syncTokenDetailed(any(), any()) }
    }
}
