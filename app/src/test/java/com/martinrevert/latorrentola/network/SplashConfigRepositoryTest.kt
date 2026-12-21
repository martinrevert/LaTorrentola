package com.martinrevert.latorrentola.network

import android.content.Context
import com.google.common.truth.Truth.assertThat
import com.google.gson.Gson
import com.martinrevert.latorrentola.model.splash.CachedSplashMetadata
import com.martinrevert.latorrentola.model.splash.SplashVideoSource
import com.martinrevert.latorrentola.ui.splash.parseSplashBackgroundColorArgb
import com.martinrevert.latorrentola.utils.PreferenceManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlinx.coroutines.test.runTest
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test

class SplashConfigRepositoryTest {

    private lateinit var context: Context
    private lateinit var okHttpClient: OkHttpClient
    private lateinit var preferenceManager: PreferenceManager
    private lateinit var tempDir: File
    private lateinit var repository: SplashConfigRepository

    private var storedLastDate: String? = null
    private var storedMetadataJson: String? = null

    private val gson = Gson()
    private val manifestUrl = "https://updates.example.com/splash_manifest.json"
    private val mobileAssetUrl = "https://updates.example.com/splash/halloween_v1_mobile.mp4"
    private val tvAssetUrl = "https://updates.example.com/splash/halloween_v1_tv.mp4"
    private val nowMs = 1_792_900_000_000L
    private val startMs = nowMs - 60_000L
    private val endMs = nowMs + 60_000L

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("splash_repo_test").toFile()
        storedLastDate = null
        storedMetadataJson = null

        context = mockk(relaxed = true) {
            every { filesDir } returns tempDir
            every { packageName } returns "com.martinrevert.latorrentola"
        }
        okHttpClient = mockk()
        preferenceManager = mockk(relaxed = true) {
            every { getLastSplashDate() } answers { storedLastDate }
            every { setLastSplashDate(any()) } answers { storedLastDate = firstArg() }
            every { getCachedSplashMetadataJson() } answers { storedMetadataJson }
            every { setCachedSplashMetadataJson(any()) } answers { storedMetadataJson = firstArg() }
        }
        repository = SplashConfigRepository(context, okHttpClient, preferenceManager)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `shouldPlayToday returns true first time, false same day, true next day`() {
        assertThat(repository.shouldPlayToday("2026-12-21")).isTrue()

        repository.markPlayedToday("2026-12-21")
        assertThat(repository.shouldPlayToday("2026-12-21")).isFalse()
        assertThat(repository.shouldPlayToday("2026-12-22")).isTrue()
    }

    @Test
    fun `resolvePlayableSplash returns null without marking daily date when no remote or raw asset exists`() {
        val result = repository.resolvePlayableSplash(
            isTv = false,
            nowEpochMs = nowMs,
            rawResIdResolver = { 0 }
        )

        assertThat(result).isNull()
        verify(exactly = 0) { preferenceManager.setLastSplashDate(any()) }
    }

    @Test
    fun `resolvePlayableSplash selects bundled mobile or tv raw resource by device type`() {
        val requestedNames = mutableListOf<String>()
        val mobile = repository.resolvePlayableSplash(
            isTv = false,
            nowEpochMs = nowMs,
            rawResIdResolver = { name ->
                requestedNames.add(name)
                if (name == SplashConfigRepository.DEFAULT_MOBILE_RAW_NAME) 101 else 202
            }
        )
        val tv = repository.resolvePlayableSplash(
            isTv = true,
            nowEpochMs = nowMs,
            rawResIdResolver = { name ->
                requestedNames.add(name)
                if (name == SplashConfigRepository.DEFAULT_TV_RAW_NAME) 202 else 101
            }
        )

        assertThat(mobile).isEqualTo(SplashVideoSource.BundledRawResource(101))
        assertThat(tv).isEqualTo(SplashVideoSource.BundledRawResource(202))
        assertThat(requestedNames).containsExactly(
            SplashConfigRepository.DEFAULT_MOBILE_RAW_NAME,
            SplashConfigRepository.DEFAULT_TV_RAW_NAME
        ).inOrder()
    }

    @Test
    fun `resolvePlayableSplash returns active verified cached remote file`() {
        val bytes = "fake-mp4-video-content".toByteArray()
        val sha = sha256Hex(bytes)
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val file = File(splashDir, "halloween_v1_mobile.mp4").apply { writeBytes(bytes) }

        storedMetadataJson = gson.toJson(
            CachedSplashMetadata(
                id = "halloween",
                version = 1,
                isTv = false,
                backgroundColorHex = "#112233",
                startAtEpochMs = startMs,
                endAtEpochMs = endMs,
                sha256 = sha,
                localFilePath = file.absolutePath
            )
        )

        val result = repository.resolvePlayableSplash(
            isTv = false,
            nowEpochMs = nowMs,
            rawResIdResolver = { 999 }
        )

        assertThat(result).isEqualTo(
            SplashVideoSource.CachedRemoteFile(
                filePath = file.absolutePath,
                splashId = "halloween",
                backgroundColorHex = "#112233"
            )
        )
    }

    @Test
    fun `resolvePlayableSplash clears expired cached file and falls back to bundled default`() {
        val bytes = "expired-mp4".toByteArray()
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val file = File(splashDir, "old_v1_tv.mp4").apply { writeBytes(bytes) }

        storedMetadataJson = gson.toJson(
            CachedSplashMetadata(
                id = "old",
                version = 1,
                isTv = true,
                startAtEpochMs = startMs - 10_000L,
                endAtEpochMs = nowMs - 1_000L,
                sha256 = sha256Hex(bytes),
                localFilePath = file.absolutePath
            )
        )

        val result = repository.resolvePlayableSplash(
            isTv = true,
            nowEpochMs = nowMs,
            rawResIdResolver = { 202 }
        )

        assertThat(result).isEqualTo(SplashVideoSource.BundledRawResource(202))
        assertThat(storedMetadataJson).isNull()
    }

    @Test
    fun `invalidateCachedSplash deletes cached files and clears metadata on IO`() = runTest {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val file = File(splashDir, "broken_v1_mobile.mp4").apply { writeBytes("corrupt".toByteArray()) }
        storedMetadataJson = """{"id":"broken"}"""

        repository.invalidateCachedSplash(storageRootDir = tempDir)

        assertThat(file.exists()).isFalse()
        assertThat(storedMetadataJson).isNull()
    }

    @Test
    fun `resolvePlayableSplash preserves pre-fetched future asset while playing bundled default`() {
        val bytes = "future-mp4".toByteArray()
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val file = File(splashDir, "xmas_v1_mobile.mp4").apply { writeBytes(bytes) }

        storedMetadataJson = gson.toJson(
            CachedSplashMetadata(
                id = "xmas",
                version = 1,
                isTv = false,
                startAtEpochMs = nowMs + 86_400_000L,
                endAtEpochMs = nowMs + 172_800_000L,
                sha256 = sha256Hex(bytes),
                localFilePath = file.absolutePath
            )
        )

        val result = repository.resolvePlayableSplash(
            isTv = false,
            nowEpochMs = nowMs,
            rawResIdResolver = { 101 }
        )

        assertThat(result).isEqualTo(SplashVideoSource.BundledRawResource(101))
        assertThat(file.exists()).isTrue()
        assertThat(storedMetadataJson).isNotNull()
    }

    @Test
    fun `resolvePlayableSplash clears missing or empty cached file metadata and falls back cleanly`() {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val file = File(splashDir, "missing_v1_mobile.mp4")

        storedMetadataJson = gson.toJson(
            CachedSplashMetadata(
                id = "missing",
                version = 1,
                isTv = false,
                startAtEpochMs = startMs,
                endAtEpochMs = endMs,
                sha256 = sha256Hex("expected".toByteArray()),
                localFilePath = file.absolutePath
            )
        )

        val result = repository.resolvePlayableSplash(
            isTv = false,
            nowEpochMs = nowMs,
            rawResIdResolver = { 0 }
        )

        assertThat(result).isNull()
        assertThat(storedMetadataJson).isNull()
    }

    @Test
    fun `refreshFromRemoteIfNeeded downloads mobile variant, verifies SHA-256, and removes stale files`() = runTest {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val staleFile = File(splashDir, "old_v0_mobile.mp4").apply { writeBytes("old".toByteArray()) }

        val videoBytes = "valid-mobile-video".toByteArray()
        val videoSha = sha256Hex(videoBytes)
        val manifestJson = """
            {
              "version": 2,
              "id": "halloween_2026",
              "enabled": true,
              "backgroundColorHex": "#6CE00E",
              "startAtEpochMs": $startMs,
              "endAtEpochMs": $endMs,
              "mobileAssetUrl": "$mobileAssetUrl",
              "mobileSha256": "$videoSha",
              "tvAssetUrl": "$tvAssetUrl",
              "tvSha256": "${sha256Hex("tv".toByteArray())}"
            }
        """.trimIndent()

        val requestedUrls = mockHttpByUrl(
            mapOf(
                manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json"),
                mobileAssetUrl to HttpStub(200, videoBytes, "video/mp4")
            )
        )

        val updated = repository.refreshFromRemoteIfNeeded(
            isTv = false,
            manifestUrl = manifestUrl,
            nowEpochMs = nowMs,
            storageRootDir = tempDir
        )

        assertThat(updated).isTrue()
        assertThat(requestedUrls).containsExactly(manifestUrl, mobileAssetUrl).inOrder()
        assertThat(staleFile.exists()).isFalse()
        val targetFile = File(splashDir, "halloween_2026_v2_mobile.mp4")
        assertThat(targetFile.exists()).isTrue()
        assertThat(targetFile.readBytes()).isEqualTo(videoBytes)
        assertThat(storedMetadataJson).contains("halloween_2026")
    }

    @Test
    fun `refreshFromRemoteIfNeeded on TV never downloads mobile-only asset`() = runTest {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val staleFile = File(splashDir, "old_v1_tv.mp4").apply { writeBytes("old".toByteArray()) }

        val manifestJson = """
            {
              "version": 1,
              "id": "mobile_only_event",
              "enabled": true,
              "startAtEpochMs": $startMs,
              "endAtEpochMs": $endMs,
              "mobileAssetUrl": "$mobileAssetUrl",
              "mobileSha256": "${sha256Hex("mobile".toByteArray())}"
            }
        """.trimIndent()

        val requestedUrls = mockHttpByUrl(
            mapOf(manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json"))
        )

        val updated = repository.refreshFromRemoteIfNeeded(
            isTv = true,
            manifestUrl = manifestUrl,
            nowEpochMs = nowMs,
            storageRootDir = tempDir
        )

        assertThat(updated).isFalse()
        assertThat(requestedUrls).containsExactly(manifestUrl)
        assertThat(staleFile.exists()).isFalse()
        assertThat(storedMetadataJson).isNull()
    }

    @Test
    fun `refreshFromRemoteIfNeeded on mobile never downloads tv-only asset`() = runTest {
        val manifestJson = """
            {
              "version": 1,
              "id": "tv_only_event",
              "enabled": true,
              "startAtEpochMs": $startMs,
              "endAtEpochMs": $endMs,
              "tvAssetUrl": "$tvAssetUrl",
              "tvSha256": "${sha256Hex("tv".toByteArray())}"
            }
        """.trimIndent()

        val requestedUrls = mockHttpByUrl(
            mapOf(manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json"))
        )

        val updated = repository.refreshFromRemoteIfNeeded(
            isTv = false,
            manifestUrl = manifestUrl,
            nowEpochMs = nowMs,
            storageRootDir = tempDir
        )

        assertThat(updated).isFalse()
        assertThat(requestedUrls).containsExactly(manifestUrl)
    }

    @Test
    fun `refreshFromRemoteIfNeeded rejects SHA-256 mismatch and preserves existing valid cache`() = runTest {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val existingBytes = "good-existing".toByteArray()
        val existingFile = File(splashDir, "existing_v1_tv.mp4").apply { writeBytes(existingBytes) }
        val existingJson = gson.toJson(
            CachedSplashMetadata(
                id = "existing",
                version = 1,
                isTv = true,
                startAtEpochMs = startMs,
                endAtEpochMs = endMs,
                sha256 = sha256Hex(existingBytes),
                localFilePath = existingFile.absolutePath
            )
        )
        storedMetadataJson = existingJson

        val manifestJson = """
            {
              "version": 2,
              "id": "bad_event",
              "enabled": true,
              "startAtEpochMs": $startMs,
              "endAtEpochMs": $endMs,
              "tvAssetUrl": "$tvAssetUrl",
              "tvSha256": "${sha256Hex("expected-good".toByteArray())}"
            }
        """.trimIndent()

        mockHttpByUrl(
            mapOf(
                manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json"),
                tvAssetUrl to HttpStub(200, "corrupted-download".toByteArray(), "video/mp4")
            )
        )

        val updated = repository.refreshFromRemoteIfNeeded(
            isTv = true,
            manifestUrl = manifestUrl,
            nowEpochMs = nowMs,
            storageRootDir = tempDir
        )

        assertThat(updated).isFalse()
        assertThat(existingFile.exists()).isTrue()
        assertThat(storedMetadataJson).isEqualTo(existingJson)
        assertThat(File(splashDir, "bad_event_v2_tv.mp4.part").exists()).isFalse()
    }

    @Test
    fun `refreshFromRemoteIfNeeded skips re-download when identical asset is already cached`() = runTest {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val videoBytes = "cached-tv-video".toByteArray()
        val videoSha = sha256Hex(videoBytes)
        val cachedFile = File(splashDir, "event_v1_tv.mp4").apply { writeBytes(videoBytes) }
        storedMetadataJson = gson.toJson(
            CachedSplashMetadata(
                id = "event",
                version = 1,
                isTv = true,
                backgroundColorHex = "#6CE00E",
                startAtEpochMs = startMs,
                endAtEpochMs = endMs,
                sha256 = videoSha,
                localFilePath = cachedFile.absolutePath
            )
        )

        val manifestJson = """
            {
              "version": 1,
              "id": "event",
              "enabled": true,
              "backgroundColorHex": "#6CE00E",
              "startAtEpochMs": $startMs,
              "endAtEpochMs": $endMs,
              "tvAssetUrl": "$tvAssetUrl",
              "tvSha256": "$videoSha"
            }
        """.trimIndent()

        val requestedUrls = mockHttpByUrl(
            mapOf(manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json"))
        )

        val updated = repository.refreshFromRemoteIfNeeded(
            isTv = true,
            manifestUrl = manifestUrl,
            nowEpochMs = nowMs,
            storageRootDir = tempDir
        )

        assertThat(updated).isTrue()
        assertThat(requestedUrls).containsExactly(manifestUrl)
    }

    @Test
    fun `refreshFromRemoteIfNeeded clears cache when manifest is disabled`() = runTest {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val cachedFile = File(splashDir, "event_v1_mobile.mp4").apply { writeBytes("data".toByteArray()) }
        storedMetadataJson = """{"id":"event"}"""

        val manifestJson = """
            {
              "version": 2,
              "id": "event",
              "enabled": false,
              "startAtEpochMs": $startMs,
              "endAtEpochMs": $endMs
            }
        """.trimIndent()

        mockHttpByUrl(mapOf(manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json")))

        val updated = repository.refreshFromRemoteIfNeeded(
            isTv = false,
            manifestUrl = manifestUrl,
            nowEpochMs = nowMs,
            storageRootDir = tempDir
        )

        assertThat(updated).isFalse()
        assertThat(cachedFile.exists()).isFalse()
        assertThat(storedMetadataJson).isNull()
    }

    @Test
    fun `refreshFromRemoteIfNeeded handles HTTP error, malformed JSON, and IO exception safely`() = runTest {
        mockHttpByUrl(mapOf(manifestUrl to HttpStub(500, "err".toByteArray(), "text/plain")))
        assertThat(repository.refreshFromRemoteIfNeeded(false, manifestUrl, nowMs, tempDir)).isFalse()

        mockHttpByUrl(mapOf(manifestUrl to HttpStub(200, "{not-json".toByteArray(), "application/json")))
        assertThat(repository.refreshFromRemoteIfNeeded(false, manifestUrl, nowMs, tempDir)).isFalse()

        val failingCall = mockk<Call> {
            every { execute() } throws IOException("offline")
        }
        every { okHttpClient.newCall(any()) } returns failingCall
        assertThat(repository.refreshFromRemoteIfNeeded(false, manifestUrl, nowMs, tempDir)).isFalse()
    }

    @Test
    fun `sanitizeBackgroundColorHex and parseSplashBackgroundColorArgb handle valid and invalid values`() {
        val fallback = 0xFF6CE00E.toInt()
        assertThat(SplashConfigRepository.sanitizeBackgroundColorHex("#6CE00E")).isEqualTo("#6CE00E")
        assertThat(SplashConfigRepository.sanitizeBackgroundColorHex(" #80112233 ")).isEqualTo("#80112233")
        assertThat(SplashConfigRepository.sanitizeBackgroundColorHex("6CE00E")).isNull()
        assertThat(SplashConfigRepository.sanitizeBackgroundColorHex("not-a-color")).isNull()

        assertThat(parseSplashBackgroundColorArgb("#09060E", fallback)).isEqualTo(0xFF09060E.toInt())
        assertThat(parseSplashBackgroundColorArgb("#80112233", fallback)).isEqualTo(0x80112233.toInt())
        assertThat(parseSplashBackgroundColorArgb("invalid", fallback)).isEqualTo(fallback)
        assertThat(parseSplashBackgroundColorArgb(null, fallback)).isEqualTo(fallback)
    }

    private class HttpStub(
        val code: Int,
        val bodyBytes: ByteArray,
        val contentType: String
    )

    private fun mockHttpByUrl(stubs: Map<String, HttpStub>): List<String> {
        val requestedUrls = mutableListOf<String>()
        val requestSlot = slot<Request>()
        every { okHttpClient.newCall(capture(requestSlot)) } answers {
            val captured = requestSlot.captured
            val url = captured.url.toString()
            requestedUrls.add(url)
            val stub = stubs[url] ?: error("Unexpected HTTP request to $url")
            mockk<Call> {
                every { execute() } returns Response.Builder()
                    .request(captured)
                    .protocol(Protocol.HTTP_1_1)
                    .code(stub.code)
                    .message(if (stub.code in 200..299) "OK" else "Error")
                    .body(stub.bodyBytes.toResponseBody(stub.contentType.toMediaType()))
                    .build()
            }
        }
        return requestedUrls
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
