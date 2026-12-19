package com.martinrevert.latorrentola.network

import com.google.common.truth.Truth.assertThat
import com.martinrevert.latorrentola.utils.AppLogger
import com.martinrevert.latorrentola.utils.PreferenceManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import java.net.UnknownHostException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test
import retrofit2.Response

class FcmRepositoryTest {

    private val fcmService: FcmService = mockk()
    private val preferenceManager: PreferenceManager = mockk(relaxed = true)
    private val crashlyticsManager: CrashlyticsManager = mockk(relaxed = true)
    private lateinit var repository: FcmRepository

    @Before
    fun setUp() {
        AppLogger.init(crashlyticsManager)
        repository = FcmRepository(
            fcmService = fcmService,
            preferenceManager = preferenceManager,
            isBackendConfigured = { true }
        )
    }

    @After
    fun tearDown() {
        AppLogger.setCrashlyticsManagerForTesting(null)
    }

    @Test
    fun `subscribe marks token synced on success`() = runTest {
        coEvery { fcmService.subscribe("token_123") } returns Response.success(Unit)

        val result = repository.subscribe("token_123")

        assertThat(result).isTrue()
        verify { preferenceManager.setFcmTokenSynced(true) }
    }

    @Test
    fun `subscribe returns false and reports unexpected non-IO runtime exception`() = runTest {
        val boom = RuntimeException("boom")
        coEvery { fcmService.subscribe("token_123") } throws boom

        val result = repository.subscribe("token_123")

        assertThat(result).isFalse()
        verify { crashlyticsManager.logError("FcmRepository", "Unexpected error during FCM subscribe", boom) }
    }

    @Test(expected = CancellationException::class)
    fun `subscribe rethrows CancellationException`() = runTest {
        coEvery { fcmService.subscribe("token_123") } throws CancellationException("Job was cancelled")

        repository.subscribe("token_123")
    }

    @Test
    fun `unsubscribe clears token synced on success`() = runTest {
        coEvery { fcmService.unsubscribe("token_123") } returns Response.success(Unit)

        val result = repository.unsubscribe("token_123")

        assertThat(result).isTrue()
        verify { preferenceManager.setFcmTokenSynced(false) }
    }

    @Test(expected = CancellationException::class)
    fun `unsubscribe rethrows CancellationException`() = runTest {
        coEvery { fcmService.unsubscribe("token_123") } throws CancellationException("Job was cancelled")

        repository.unsubscribe("token_123")
    }

    @Test
    fun `syncTokenDetailed skips network call when backend URL is not configured`() = runTest {
        val unconfiguredRepository = FcmRepository(
            fcmService = fcmService,
            preferenceManager = preferenceManager,
            isBackendConfigured = { false }
        )

        val result = unconfiguredRepository.syncTokenDetailed("token_123", shouldSubscribe = true)

        assertThat(result).isEqualTo(FcmSyncResult.Skipped)
        coVerify(exactly = 0) { fcmService.subscribe(any()) }
        verify(exactly = 0) { crashlyticsManager.logError(any(), any(), any()) }
    }

    @Test
    fun `syncTokenDetailed classifies HTTP 5xx and 429 as TransientFailure without Crashlytics non-fatal`() = runTest {
        coEvery { fcmService.subscribe("token_503") } returns Response.error(503, "Unavailable".toResponseBody())
        coEvery { fcmService.subscribe("token_429") } returns Response.error(429, "Rate limit".toResponseBody())

        val result503 = repository.syncTokenDetailed("token_503", shouldSubscribe = true)
        val result429 = repository.syncTokenDetailed("token_429", shouldSubscribe = true)

        assertThat(result503).isEqualTo(FcmSyncResult.TransientFailure("HTTP 503"))
        assertThat(result429).isEqualTo(FcmSyncResult.TransientFailure("HTTP 429"))
        verify(exactly = 0) { crashlyticsManager.logError(any(), any(), any()) }
    }

    @Test
    fun `syncTokenDetailed classifies HTTP 4xx as PermanentFailure without Crashlytics non-fatal`() = runTest {
        coEvery { fcmService.subscribe("token_404") } returns Response.error(404, "Not found".toResponseBody())

        val result = repository.syncTokenDetailed("token_404", shouldSubscribe = true)

        assertThat(result).isEqualTo(FcmSyncResult.PermanentFailure("HTTP 404"))
        verify(exactly = 0) { crashlyticsManager.logError(any(), any(), any()) }
    }

    @Test
    fun `syncTokenDetailed classifies IOException and DNS failures as TransientFailure without Crashlytics non-fatal`() = runTest {
        coEvery { fcmService.subscribe("token_dns") } throws UnknownHostException("offline")
        coEvery { fcmService.subscribe("token_io") } throws IOException("connection reset")

        val dnsResult = repository.syncTokenDetailed("token_dns", shouldSubscribe = true)
        val ioResult = repository.syncTokenDetailed("token_io", shouldSubscribe = true)

        assertThat(dnsResult).isEqualTo(FcmSyncResult.TransientFailure("UnknownHostException"))
        assertThat(ioResult).isEqualTo(FcmSyncResult.TransientFailure("IOException"))
        verify(exactly = 0) { crashlyticsManager.logError(any(), any(), any()) }
    }
}
