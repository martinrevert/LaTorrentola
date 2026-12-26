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
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import kotlinx.coroutines.runBlocking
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
    private var storedLastSourceKey: String? = null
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
        storedLastSourceKey = null
        storedMetadataJson = null

        context = mockk(relaxed = true) {
            every { filesDir } returns tempDir
            every { packageName } returns "com.martinrevert.latorrentola"
        }
        okHttpClient = mockk()
        preferenceManager = mockk(relaxed = true) {
            every { getLastSplashDate() } answers { storedLastDate }
            every { setLastSplashDate(any()) } answers { storedLastDate = firstArg() }
            every { getLastSplashSourceKey() } answers { storedLastSourceKey }
            every { setLastSplashSourceKey(any()) } answers { storedLastSourceKey = firstArg() }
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

    @Test
    fun `shouldPlayForSource upgrades default playback to active campaign on same day and respects daily cadence`() {
        val defaultSource = SplashVideoSource.BundledRawResource(rawResId = 101)
        val campaignV1 = SplashVideoSource.CachedRemoteFile("/tmp/fiestas_v1.mp4", "fiestas", version = 1)
        val campaignV2 = SplashVideoSource.CachedRemoteFile("/tmp/fiestas_v2.mp4", "fiestas", version = 2)

        // Day 1: default plays first because campaign wasn't cached yet
        assertThat(repository.shouldPlayForSource(defaultSource, "2026-12-26")).isTrue()
        repository.markPlayed(defaultSource, "2026-12-26")

        // Default does NOT replay same day
        assertThat(repository.shouldPlayForSource(defaultSource, "2026-12-26")).isFalse()

        // Active campaign synced later same day -> MUST upgrade and play today!
        assertThat(repository.shouldPlayForSource(campaignV1, "2026-12-26")).isTrue()
        repository.markPlayed(campaignV1, "2026-12-26")

        // Same campaign does NOT replay same day
        assertThat(repository.shouldPlayForSource(campaignV1, "2026-12-26")).isFalse()

        // If campaign expired later same day, default does NOT replay on the same day
        assertThat(repository.shouldPlayForSource(defaultSource, "2026-12-26")).isFalse()

        // Updated campaign version on same day -> upgrades and plays
        assertThat(repository.shouldPlayForSource(campaignV2, "2026-12-26")).isTrue()
        repository.markPlayed(campaignV2, "2026-12-26")
        assertThat(repository.shouldPlayForSource(campaignV2, "2026-12-26")).isFalse()

        // Day 2: active campaign plays again once per day
        assertThat(repository.shouldPlayForSource(campaignV2, "2026-12-27")).isTrue()
        repository.markPlayed(campaignV2, "2026-12-27")
        assertThat(repository.shouldPlayForSource(campaignV2, "2026-12-27")).isFalse()

        // Day 3 (after campaign ended): default plays once per day
        assertThat(repository.shouldPlayForSource(defaultSource, "2027-01-25")).isTrue()
    }

    @Test
    fun `refreshFromRemoteIfNeeded syncs multi-campaign v2 manifest, notifies active first, and transitions across dates offline`() = runTest {
        val activeUrl = "https://updates.example.com/splash/fiestas_v1_mobile.mp4"
        val futureUrl = "https://updates.example.com/splash/verano_v1_mobile.mp4"
        val activeBytes = "fiestas-mp4-bytes".toByteArray()
        val futureBytes = "verano-mp4-bytes".toByteArray()
        val activeSha = sha256Hex(activeBytes)
        val futureSha = sha256Hex(futureBytes)

        val dayMs = 86_400_000L
        val activeStart = nowMs - dayMs
        val activeEnd = nowMs + 2 * dayMs
        val gapTime = activeEnd + dayMs
        val futureStart = activeEnd + 2 * dayMs
        val futureEnd = futureStart + 5 * dayMs

        val manifestJson = """
            {
              "schemaVersion": 2,
              "version": 1,
              "id": "fiestas",
              "enabled": true,
              "startAtEpochMs": $activeStart,
              "endAtEpochMs": $activeEnd,
              "mobileAssetUrl": "$activeUrl",
              "mobileSha256": "$activeSha",
              "campaigns": [
                {
                  "id": "verano",
                  "version": 1,
                  "enabled": true,
                  "backgroundColorHex": "#0EA5E9",
                  "startAtEpochMs": $futureStart,
                  "endAtEpochMs": $futureEnd,
                  "mobileAssetUrl": "$futureUrl",
                  "mobileSha256": "$futureSha"
                },
                {
                  "id": "fiestas",
                  "version": 1,
                  "enabled": true,
                  "backgroundColorHex": "#6CE00E",
                  "startAtEpochMs": $activeStart,
                  "endAtEpochMs": $activeEnd,
                  "mobileAssetUrl": "$activeUrl",
                  "mobileSha256": "$activeSha"
                }
              ]
            }
        """.trimIndent()

        val requestedUrls = mockHttpByUrl(
            mapOf(
                manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json"),
                activeUrl to HttpStub(200, activeBytes, "video/mp4"),
                futureUrl to HttpStub(200, futureBytes, "video/mp4")
            )
        )

        var activeReadySnapshot: SplashVideoSource? = null
        val synced = repository.refreshFromRemoteIfNeeded(
            isTv = false,
            manifestUrl = manifestUrl,
            nowEpochMs = nowMs,
            storageRootDir = tempDir,
            onActiveCampaignReady = {
                activeReadySnapshot = repository.resolvePlayableSplash(isTv = false, nowEpochMs = nowMs, rawResIdResolver = { 101 })
            }
        )

        assertThat(synced).isTrue()
        // Active campaign MUST be downloaded before upcoming future campaign
        assertThat(requestedUrls).containsExactly(manifestUrl, activeUrl, futureUrl).inOrder()
        assertThat(activeReadySnapshot).isInstanceOf(SplashVideoSource.CachedRemoteFile::class.java)
        assertThat((activeReadySnapshot as SplashVideoSource.CachedRemoteFile).splashId).isEqualTo("fiestas")

        // Day 1 & Day 2 within fiestas -> plays fiestas
        val day1 = repository.resolvePlayableSplash(isTv = false, nowEpochMs = nowMs, rawResIdResolver = { 101 })
        val day2 = repository.resolvePlayableSplash(isTv = false, nowEpochMs = nowMs + dayMs, rawResIdResolver = { 101 })
        assertThat((day1 as SplashVideoSource.CachedRemoteFile).splashId).isEqualTo("fiestas")
        assertThat((day2 as SplashVideoSource.CachedRemoteFile).splashId).isEqualTo("fiestas")

        // Gap between campaigns -> falls back to default while preserving pre-fetched verano
        val gap = repository.resolvePlayableSplash(isTv = false, nowEpochMs = gapTime, rawResIdResolver = { 101 })
        assertThat(gap).isEqualTo(SplashVideoSource.BundledRawResource(101))

        // Inside verano window (completely offline) -> automatically plays verano!
        val verano = repository.resolvePlayableSplash(isTv = false, nowEpochMs = futureStart + 1_000L, rawResIdResolver = { 101 })
        assertThat(verano).isInstanceOf(SplashVideoSource.CachedRemoteFile::class.java)
        assertThat((verano as SplashVideoSource.CachedRemoteFile).splashId).isEqualTo("verano")
        assertThat(verano.backgroundColorHex).isEqualTo("#0EA5E9")

        // After verano ends -> falls back to bundled default
        val afterAll = repository.resolvePlayableSplash(isTv = false, nowEpochMs = futureEnd + 1_000L, rawResIdResolver = { 101 })
        assertThat(afterAll).isEqualTo(SplashVideoSource.BundledRawResource(101))
    }

    @Test
    fun `refreshFromRemoteIfNeeded reuses verified MP4 on disk when campaign is reactivated with new dates and bumped version`() = runTest {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val videoBytes = "reusable-campaign-mp4".toByteArray()
        val videoSha = sha256Hex(videoBytes)
        val oldFile = File(splashDir, "fiestas_v1_mobile.mp4").apply { writeBytes(videoBytes) }

        storedMetadataJson = gson.toJson(
            CachedSplashMetadata(
                id = "fiestas",
                version = 1,
                isTv = false,
                startAtEpochMs = nowMs - 200_000L,
                endAtEpochMs = nowMs - 100_000L,
                sha256 = videoSha,
                localFilePath = oldFile.absolutePath
            )
        )

        val manifestJson = """
            {
              "schemaVersion": 2,
              "campaigns": [
                {
                  "id": "fiestas",
                  "version": 2,
                  "enabled": true,
                  "backgroundColorHex": "#6CE00E",
                  "startAtEpochMs": $startMs,
                  "endAtEpochMs": $endMs,
                  "mobileAssetUrl": "https://updates.example.com/splash/fiestas_v1_mobile.mp4",
                  "mobileSha256": "$videoSha"
                }
              ]
            }
        """.trimIndent()

        // Only manifestUrl is stubbed — if code attempted to re-download MP4 it would throw!
        val requestedUrls = mockHttpByUrl(
            mapOf(manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json"))
        )

        val updated = repository.refreshFromRemoteIfNeeded(false, manifestUrl, nowMs, tempDir)
        assertThat(updated).isTrue()
        assertThat(requestedUrls).containsExactly(manifestUrl)

        val resolved = repository.resolvePlayableSplash(false, nowMs, rawResIdResolver = { 101 })
        assertThat(resolved).isInstanceOf(SplashVideoSource.CachedRemoteFile::class.java)
        assertThat((resolved as SplashVideoSource.CachedRemoteFile).version).isEqualTo(2)
    }

    @Test
    fun `invalidateCachedSplashIfCorrupt preserves intact files and removes only corrupted campaign`() = runTest {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val goodBytes = "intact-mp4".toByteArray()
        val goodFile = File(splashDir, "good_v1_mobile.mp4").apply { writeBytes(goodBytes) }
        val corruptFile = File(splashDir, "bad_v1_mobile.mp4").apply { writeBytes("tampered".toByteArray()) }

        storedMetadataJson = gson.toJson(
            com.martinrevert.latorrentola.model.splash.CachedSplashCatalog(
                listOf(
                    CachedSplashMetadata(
                        id = "good",
                        version = 1,
                        isTv = false,
                        startAtEpochMs = startMs,
                        endAtEpochMs = endMs,
                        sha256 = sha256Hex(goodBytes),
                        localFilePath = goodFile.absolutePath
                    ),
                    CachedSplashMetadata(
                        id = "bad",
                        version = 1,
                        isTv = false,
                        startAtEpochMs = endMs + 10_000L,
                        endAtEpochMs = endMs + 90_000L,
                        sha256 = sha256Hex("original-expected".toByteArray()),
                        localFilePath = corruptFile.absolutePath
                    )
                )
            )
        )

        // Transient error on intact file -> must NOT delete or clear
        val intactRemoved = repository.invalidateCachedSplashIfCorrupt(
            SplashVideoSource.CachedRemoteFile(goodFile.absolutePath, "good", 1)
        )
        assertThat(intactRemoved).isFalse()
        assertThat(goodFile.exists()).isTrue()

        // Actual corruption on bad file -> removes ONLY bad file, preserves good file!
        val corruptRemoved = repository.invalidateCachedSplashIfCorrupt(
            SplashVideoSource.CachedRemoteFile(corruptFile.absolutePath, "bad", 1)
        )
        assertThat(corruptRemoved).isTrue()
        assertThat(corruptFile.exists()).isFalse()
        assertThat(goodFile.exists()).isTrue()
        assertThat(repository.readCachedCatalog().map { it.id }).containsExactly("good")
    }

    @Test
    fun `refreshFromRemoteIfNeeded exposes newly active campaign instead of displaced cached one at onActiveCampaignReady`() = runTest {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME).apply { mkdirs() }
        val dayMs = 86_400_000L
        val oldBytes = "fiestas-old".toByteArray()
        val oldFile = File(splashDir, "fiestas_v1_mobile.mp4").apply { writeBytes(oldBytes) }
        storedMetadataJson = gson.toJson(
            CachedSplashMetadata(
                id = "fiestas", version = 1, isTv = false,
                startAtEpochMs = nowMs - 2 * dayMs, endAtEpochMs = nowMs + dayMs,
                sha256 = sha256Hex(oldBytes), localFilePath = oldFile.absolutePath
            )
        )

        val urgentUrl = "https://updates.example.com/splash/urgente_v1_mobile.mp4"
        val futureUrl = "https://updates.example.com/splash/verano_v1_mobile.mp4"
        val urgentBytes = "urgente-bytes".toByteArray()
        val futureBytes = "verano-bytes".toByteArray()
        val manifestJson = """
            {
              "schemaVersion": 2,
              "campaigns": [
                {"id": "urgente", "version": 1, "enabled": true,
                 "startAtEpochMs": ${nowMs - 1_000L}, "endAtEpochMs": ${nowMs + dayMs},
                 "mobileAssetUrl": "$urgentUrl", "mobileSha256": "${sha256Hex(urgentBytes)}"},
                {"id": "verano", "version": 1, "enabled": true,
                 "startAtEpochMs": ${nowMs + 3 * dayMs}, "endAtEpochMs": ${nowMs + 6 * dayMs},
                 "mobileAssetUrl": "$futureUrl", "mobileSha256": "${sha256Hex(futureBytes)}"}
              ]
            }
        """.trimIndent()
        mockHttpByUrl(
            mapOf(
                manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json"),
                urgentUrl to HttpStub(200, urgentBytes, "video/mp4"),
                futureUrl to HttpStub(200, futureBytes, "video/mp4")
            )
        )

        var snapshot: SplashVideoSource? = null
        repository.refreshFromRemoteIfNeeded(
            isTv = false,
            manifestUrl = manifestUrl,
            nowEpochMs = nowMs,
            storageRootDir = tempDir,
            onActiveCampaignReady = {
                if (snapshot == null) {
                    snapshot = repository.resolvePlayableSplash(false, nowMs, rawResIdResolver = { 101 })
                }
            }
        )

        assertThat(snapshot).isInstanceOf(SplashVideoSource.CachedRemoteFile::class.java)
        assertThat((snapshot as SplashVideoSource.CachedRemoteFile).splashId).isEqualTo("urgente")
    }

    @Test
    fun `refreshFromRemoteIfNeeded does not re-persist campaign invalidated as corrupt mid-sync`() = runTest {
        val dayMs = 86_400_000L
        val activeUrl = "https://updates.example.com/splash/fiestas_v1_mobile.mp4"
        val futureUrl = "https://updates.example.com/splash/verano_v1_mobile.mp4"
        val activeBytes = "fiestas-bytes".toByteArray()
        val futureBytes = "verano-bytes".toByteArray()
        val manifestJson = """
            {
              "schemaVersion": 2,
              "campaigns": [
                {"id": "fiestas", "version": 1, "enabled": true,
                 "startAtEpochMs": ${nowMs - 1_000L}, "endAtEpochMs": ${nowMs + dayMs},
                 "mobileAssetUrl": "$activeUrl", "mobileSha256": "${sha256Hex(activeBytes)}"},
                {"id": "verano", "version": 1, "enabled": true,
                 "startAtEpochMs": ${nowMs + 3 * dayMs}, "endAtEpochMs": ${nowMs + 6 * dayMs},
                 "mobileAssetUrl": "$futureUrl", "mobileSha256": "${sha256Hex(futureBytes)}"}
              ]
            }
        """.trimIndent()
        mockHttpByUrl(
            mapOf(
                manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json"),
                activeUrl to HttpStub(200, activeBytes, "video/mp4"),
                futureUrl to HttpStub(200, futureBytes, "video/mp4")
            )
        )

        var invalidated = false
        repository.refreshFromRemoteIfNeeded(
            isTv = false,
            manifestUrl = manifestUrl,
            nowEpochMs = nowMs,
            storageRootDir = tempDir,
            onActiveCampaignReady = {
                val source = repository.resolvePlayableSplash(false, nowMs, rawResIdResolver = { 101 })
                if (!invalidated && source is SplashVideoSource.CachedRemoteFile) {
                    invalidated = true
                    File(source.filePath).writeBytes("tampered".toByteArray())
                    runBlocking { repository.invalidateCachedSplashIfCorrupt(source) }
                }
            }
        )

        assertThat(invalidated).isTrue()
        assertThat(repository.readCachedCatalog().map { it.id }).doesNotContain("fiestas")
    }

    @Test
    fun `refreshFromRemoteIfNeeded rejects oversized stream with unknown length and leaves no part file`() = runTest {
        val splashDir = File(tempDir, SplashConfigRepository.SPLASH_DIR_NAME)
        val url = "https://updates.example.com/splash/huge_v1_mobile.mp4"
        val manifestJson = """
            {"version": 1, "id": "huge", "enabled": true,
             "startAtEpochMs": $startMs, "endAtEpochMs": $endMs,
             "mobileAssetUrl": "$url", "mobileSha256": "${sha256Hex("x".toByteArray())}"}
        """.trimIndent()
        mockHttpByUrl(
            mapOf(
                manifestUrl to HttpStub(200, manifestJson.toByteArray(), "application/json"),
                url to HttpStub(200, ByteArray((SplashConfigRepository.MAX_SPLASH_BYTES + 1L).toInt()), "video/mp4", unknownLength = true)
            )
        )

        val updated = repository.refreshFromRemoteIfNeeded(false, manifestUrl, nowMs, tempDir)

        assertThat(updated).isFalse()
        val leftovers = splashDir.listFiles()?.map { it.name }.orEmpty()
        assertThat(leftovers.filter { it.endsWith(".part") }).isEmpty()
    }

    private class HttpStub(
        val code: Int,
        val bodyBytes: ByteArray,
        val contentType: String,
        val unknownLength: Boolean = false
    )

    private fun buildBody(stub: HttpStub): ResponseBody =
        if (stub.unknownLength) {
            object : ResponseBody() {
                override fun contentType() = stub.contentType.toMediaType()
                override fun contentLength() = -1L
                override fun source() = Buffer().write(stub.bodyBytes)
            }
        } else {
            stub.bodyBytes.toResponseBody(stub.contentType.toMediaType())
        }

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
                    .body(buildBody(stub))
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
