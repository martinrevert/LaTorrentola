package com.martinrevert.latorrentola.network

import android.content.Context
import com.google.gson.Gson
import com.martinrevert.latorrentola.constants.Constants
import com.martinrevert.latorrentola.model.splash.CachedSplashMetadata
import com.martinrevert.latorrentola.model.splash.SplashManifest
import com.martinrevert.latorrentola.model.splash.SplashVideoSource
import com.martinrevert.latorrentola.utils.AppLogger
import com.martinrevert.latorrentola.utils.PreferenceManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Manages daily animated startup splash selection, isolated remote manifest synchronization,
 * SHA-256 verification, and local cache cleanup completely decoupled from [AppUpdateRepository].
 */
@Singleton
class SplashConfigRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val preferenceManager: PreferenceManager
) {
    private val gson = Gson()

    companion object {
        private const val TAG = "SplashConfigRepository"
        const val SPLASH_DIR_NAME = "splash"
        const val DEFAULT_MOBILE_RAW_NAME = "splash_default_mobile"
        const val DEFAULT_TV_RAW_NAME = "splash_default_tv"
        private const val BUFFER_SIZE = 64 * 1024
        const val MAX_SPLASH_BYTES = 15L * 1024L * 1024L

        private val SAFE_ID_REGEX = Regex("[^A-Za-z0-9_-]")
        private val SHA256_TOKEN_REGEX = Regex("^([a-fA-F0-9]{64})\\b")
        private val HEX_COLOR_REGEX = Regex("^#([A-Fa-f0-9]{6}|[A-Fa-f0-9]{8})$")

        /** Returns the current device local calendar date in ISO `YYYY-MM-DD` format. */
        fun currentLocalDateIso(): String = LocalDate.now().toString()

        /** Computes the lowercase hexadecimal SHA-256 digest of [file]. */
        fun computeFileSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(BUFFER_SIZE)
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest().toHexLower()
        }

        /** Normalizes a raw SHA-256 string or `.sha256` line into a 64-char lowercase hex hash. */
        fun extractExpectedSha256(raw: String): String {
            val trimmed = raw.trim()
            val match = SHA256_TOKEN_REGEX.find(trimmed)
            return match?.groupValues?.get(1)?.lowercase().orEmpty()
        }

        /** Returns [raw] trimmed if it matches `#RRGGBB` or `#AARRGGBB`; otherwise returns `null`. */
        fun sanitizeBackgroundColorHex(raw: String?): String? {
            val trimmed = raw?.trim().orEmpty()
            return if (HEX_COLOR_REGEX.matches(trimmed)) trimmed else null
        }

        private fun ByteArray.toHexLower(): String {
            val hexChars = CharArray(size * 2)
            val digits = "0123456789abcdef"
            for (i in indices) {
                val v = this[i].toInt() and 0xFF
                hexChars[i * 2] = digits[v ushr 4]
                hexChars[i * 2 + 1] = digits[v and 0x0F]
            }
            return String(hexChars)
        }
    }

    /** Returns whether the splash animation has not yet started on [todayIsoDate]. */
    fun shouldPlayToday(todayIsoDate: String = currentLocalDateIso()): Boolean =
        preferenceManager.getLastSplashDate() != todayIsoDate

    /** Records that the splash animation started playing on [todayIsoDate]. */
    fun markPlayedToday(todayIsoDate: String = currentLocalDateIso()) {
        preferenceManager.setLastSplashDate(todayIsoDate)
    }

    /**
     * Resolves the local playable splash source for the current device without touching the network.
     *
     * Priority:
     * 1. Verified cached seasonal remote MP4 whose schedule window is active for [isTv].
     * 2. Bundled `res/raw/splash_default_tv` or `res/raw/splash_default_mobile` (resolved dynamically).
     * 3. `null` when no video asset is available (callers skip directly to `Route.Login` without
     *    marking [markPlayedToday]).
     */
    fun resolvePlayableSplash(
        isTv: Boolean,
        nowEpochMs: Long = System.currentTimeMillis(),
        rawResIdResolver: (String) -> Int = ::resolveBundledRawResId
    ): SplashVideoSource? {
        val cached = readCachedMetadata()
        if (cached != null) {
            if (nowEpochMs > cached.endAtEpochMs) {
                preferenceManager.setCachedSplashMetadataJson(null)
            } else if (cached.isTv == isTv && cached.isActiveAt(nowEpochMs)) {
                val file = File(cached.localFilePath)
                val expectedSha = extractExpectedSha256(cached.sha256)
                val fileValid = file.isFile &&
                    file.length() > 0L &&
                    expectedSha.length == 64
                if (fileValid) {
                    return SplashVideoSource.CachedRemoteFile(
                        filePath = file.absolutePath,
                        splashId = cached.id,
                        backgroundColorHex = sanitizeBackgroundColorHex(cached.backgroundColorHex)
                    )
                } else {
                    preferenceManager.setCachedSplashMetadataJson(null)
                }
            }
            // If nowEpochMs < cached.startAtEpochMs, preserve the pre-fetched future asset on disk.
        }

        val rawName = if (isTv) DEFAULT_TV_RAW_NAME else DEFAULT_MOBILE_RAW_NAME
        val rawResId = rawResIdResolver(rawName)
        return if (rawResId != 0) {
            SplashVideoSource.BundledRawResource(rawResId = rawResId)
        } else {
            null
        }
    }

    /**
     * Fetches the independent remote `splash_manifest.json` in the background, validates the
     * variant strictly matching [isTv], downloads and SHA-256 verifies the MP4 into `filesDir/splash/`,
     * and cleans obsolete files. Never throws or affects [AppUpdateRepository].
     */
    suspend fun refreshFromRemoteIfNeeded(
        isTv: Boolean,
        manifestUrl: String = Constants.SPLASH_MANIFEST_URL,
        nowEpochMs: Long = System.currentTimeMillis(),
        storageRootDir: File = context.filesDir
    ): Boolean = withContext(Dispatchers.IO) {
        if (manifestUrl.isBlank()) {
            return@withContext false
        }

        val splashDir = File(storageRootDir, SPLASH_DIR_NAME)
        val manifest = try {
            val request = Request.Builder()
                .url(manifestUrl)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Cache-Control", "no-cache, no-store, must-revalidate")
                .header("Pragma", "no-cache")
                .get()
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w(TAG, "Splash manifest check returned HTTP ${response.code}")
                    return@withContext false
                }
                val bodyText = response.body.string()
                if (bodyText.isBlank()) {
                    return@withContext false
                }
                gson.fromJson(bodyText, SplashManifest::class.java) ?: return@withContext false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "Failed to fetch splash manifest: ${e.message}")
            return@withContext false
        }

        if (!manifest.isValidSchedule() || nowEpochMs > manifest.endAtEpochMs) {
            clearCachedSplash(splashDir)
            return@withContext false
        }

        val variantPair = manifest.assetForDevice(isTv)
        if (variantPair == null) {
            // Strictly do not download the opposite form factor's asset.
            clearCachedSplash(splashDir)
            return@withContext false
        }

        val assetUrl = variantPair.first
        val rawSha = variantPair.second
        if (!assetUrl.startsWith("https://", ignoreCase = true)) {
            AppLogger.w(TAG, "Rejecting non-HTTPS splash asset URL")
            return@withContext false
        }

        val expectedSha = extractExpectedSha256(rawSha)
        if (expectedSha.length != 64) {
            AppLogger.w(TAG, "Rejecting splash manifest with invalid SHA-256")
            return@withContext false
        }

        val sanitizedBg = sanitizeBackgroundColorHex(manifest.backgroundColorHex)
        val safeId = manifest.id.trim().replace(SAFE_ID_REGEX, "_").ifBlank { "splash" }
        val variantSuffix = if (isTv) "tv" else "mobile"
        val fileName = "${safeId}_v${manifest.version}_${variantSuffix}.mp4"
        val targetFile = File(splashDir, fileName)

        val existing = readCachedMetadata()
        if (existing != null &&
            existing.id == manifest.id &&
            existing.version == manifest.version &&
            existing.isTv == isTv &&
            existing.sha256.equals(expectedSha, ignoreCase = true) &&
            targetFile.isFile &&
            targetFile.length() > 0L
        ) {
            val existingSha = runCatching { computeFileSha256(targetFile) }.getOrNull()
            if (existingSha != null && existingSha.equals(expectedSha, ignoreCase = true)) {
                if (existing.startAtEpochMs != manifest.startAtEpochMs ||
                    existing.endAtEpochMs != manifest.endAtEpochMs ||
                    existing.backgroundColorHex != sanitizedBg ||
                    existing.localFilePath != targetFile.absolutePath
                ) {
                    writeCachedMetadata(
                        existing.copy(
                            backgroundColorHex = sanitizedBg,
                            startAtEpochMs = manifest.startAtEpochMs,
                            endAtEpochMs = manifest.endAtEpochMs,
                            localFilePath = targetFile.absolutePath
                        )
                    )
                }
                return@withContext true
            }
        }

        if (!splashDir.exists() && !splashDir.mkdirs()) {
            AppLogger.w(TAG, "Could not create splash cache directory")
            return@withContext false
        }

        val tempFile = File(splashDir, "${fileName}.part")
        try {
            val assetRequest = Request.Builder()
                .url(assetUrl)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Cache-Control", "no-cache")
                .get()
                .build()

            okHttpClient.newCall(assetRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w(TAG, "Splash asset download returned HTTP ${response.code}")
                    return@withContext false
                }

                val body = response.body
                val declaredLength = body.contentLength()
                if (declaredLength > MAX_SPLASH_BYTES) {
                    AppLogger.w(TAG, "Splash asset exceeds maximum size ($declaredLength bytes)")
                    return@withContext false
                }

                val digest = MessageDigest.getInstance("SHA-256")
                var totalRead = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            currentCoroutineContext().ensureActive()
                            totalRead += read
                            if (totalRead > MAX_SPLASH_BYTES) {
                                AppLogger.w(TAG, "Splash asset stream exceeded maximum allowed size")
                                tempFile.delete()
                                return@withContext false
                            }
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                        }
                    }
                }

                if (totalRead <= 0L) {
                    tempFile.delete()
                    return@withContext false
                }

                val actualSha = digest.digest().toHexLower()
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    AppLogger.w(TAG, "Splash asset SHA-256 mismatch; discarding downloaded file")
                    tempFile.delete()
                    return@withContext false
                }
            }

            if (targetFile.exists()) {
                targetFile.delete()
            }
            val moved = tempFile.renameTo(targetFile)
            if (!moved) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }

            splashDir.listFiles()?.forEach { file ->
                if (file.isFile && file != targetFile) {
                    file.delete()
                }
            }

            writeCachedMetadata(
                CachedSplashMetadata(
                    id = manifest.id,
                    version = manifest.version,
                    isTv = isTv,
                    backgroundColorHex = sanitizedBg,
                    startAtEpochMs = manifest.startAtEpochMs,
                    endAtEpochMs = manifest.endAtEpochMs,
                    sha256 = expectedSha,
                    localFilePath = targetFile.absolutePath
                )
            )
            true
        } catch (e: CancellationException) {
            tempFile.delete()
            throw e
        } catch (e: Exception) {
            tempFile.delete()
            AppLogger.w(TAG, "Failed to download splash asset: ${e.message}")
            false
        }
    }

    private fun resolveBundledRawResId(resourceName: String): Int =
        runCatching {
            context.resources.getIdentifier(resourceName, "raw", context.packageName)
        }.getOrDefault(0)

    private fun readCachedMetadata(): CachedSplashMetadata? {
        val raw = preferenceManager.getCachedSplashMetadataJson()
        if (raw.isNullOrBlank()) return null
        return runCatching {
            gson.fromJson(raw, CachedSplashMetadata::class.java)
        }.getOrNull()
    }

    private fun writeCachedMetadata(metadata: CachedSplashMetadata) {
        preferenceManager.setCachedSplashMetadataJson(gson.toJson(metadata))
    }

    /** Invalidates and deletes any cached remote splash asset on IO when playback fails. */
    suspend fun invalidateCachedSplash(storageRootDir: File = context.filesDir) =
        withContext(Dispatchers.IO) {
            clearCachedSplash(File(storageRootDir, SPLASH_DIR_NAME))
        }

    private fun clearCachedSplash(splashDir: File) {
        if (splashDir.exists()) {
            splashDir.listFiles()?.forEach { file ->
                if (file.isFile) {
                    file.delete()
                }
            }
        }
        preferenceManager.setCachedSplashMetadataJson(null)
    }
}
