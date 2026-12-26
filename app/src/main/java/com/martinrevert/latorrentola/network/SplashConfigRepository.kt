package com.martinrevert.latorrentola.network

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.martinrevert.latorrentola.constants.Constants
import com.martinrevert.latorrentola.model.splash.CachedSplashCatalog
import com.martinrevert.latorrentola.model.splash.CachedSplashMetadata
import com.martinrevert.latorrentola.model.splash.SplashCampaign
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.logging.HttpLoggingInterceptor

/**
 * Manages daily animated startup splash selection, multi-campaign remote manifest synchronization,
 * SHA-256 verification, and local cache cleanup completely decoupled from [AppUpdateRepository].
 */
@Singleton
class SplashConfigRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val preferenceManager: PreferenceManager
) {
    private val gson = Gson()
    private val catalogLock = Any()
    private val syncMutex = Mutex()
    private val invalidatedEntryKeys = HashSet<String>()

    private val binaryDownloadClient: OkHttpClient by lazy {
        // Derive from shared OkHttpClient (keeping connection pool) while removing HttpLoggingInterceptor
        // (avoids buffering up to 15 MB binary MP4 bodies in debug builds) and HTTP disk cache.
        runCatching {
            okHttpClient.newBuilder()
                .apply {
                    interceptors().removeAll { it is HttpLoggingInterceptor }
                }
                .cache(null)
                .build()
        }.getOrDefault(okHttpClient)
    }

    companion object {
        private const val TAG = "SplashConfigRepository"
        const val SPLASH_DIR_NAME = "splash"
        const val DEFAULT_MOBILE_RAW_NAME = "splash_default_mobile"
        const val DEFAULT_TV_RAW_NAME = "splash_default_tv"
        const val COLD_START_SYNC_WAIT_MS = 1_500L
        const val RESUME_REFRESH_THROTTLE_MS = 15L * 60L * 1_000L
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

    /** Returns whether no splash animation has started yet on [todayIsoDate]. */
    fun shouldPlayToday(todayIsoDate: String = currentLocalDateIso()): Boolean =
        preferenceManager.getLastSplashDate() != todayIsoDate

    /**
     * Evaluates whether [source] should play on [todayIsoDate].
     *
     * Rules:
     * - Every calendar day plays at least one splash (campaign when active, default otherwise).
     * - If only the bundled default (or a different/older campaign version) played earlier today
     *   and an active [SplashVideoSource.CachedRemoteFile] is now available, returns `true` so the
     *   active campaign is guaranteed to be shown today.
     * - Never replays the bundled default on a day when any splash has already played.
     */
    fun shouldPlayForSource(
        source: SplashVideoSource?,
        todayIsoDate: String = currentLocalDateIso()
    ): Boolean {
        if (source == null) return false
        val lastDate = preferenceManager.getLastSplashDate()
        if (lastDate != todayIsoDate) {
            return true
        }
        if (source is SplashVideoSource.CachedRemoteFile) {
            val lastSourceKey = preferenceManager.getLastSplashSourceKey()
            return lastSourceKey != source.playbackKey
        }
        return false
    }

    /** Records that the splash animation started playing on [todayIsoDate]. */
    fun markPlayedToday(todayIsoDate: String = currentLocalDateIso()) {
        preferenceManager.setLastSplashDate(todayIsoDate)
    }

    /** Records that [source] started playing on [todayIsoDate]. */
    fun markPlayed(
        source: SplashVideoSource,
        todayIsoDate: String = currentLocalDateIso()
    ) {
        preferenceManager.setLastSplashDate(todayIsoDate)
        preferenceManager.setLastSplashSourceKey(source.playbackKey)
    }

    /**
     * Resolves the local playable splash source for the current device without touching the network.
     *
     * Priority:
     * 1. Verified cached seasonal remote MP4 whose schedule window is active for [isTv].
     * 2. Bundled `res/raw/splash_default_tv` or `res/raw/splash_default_mobile` (resolved dynamically).
     * 3. `null` when no video asset is available (callers skip directly to `Route.Login` without
     *    marking [markPlayedToday]).
     *
     * Expired cached entries are pruned while pre-fetched future campaigns are preserved on disk.
     */
    fun resolvePlayableSplash(
        isTv: Boolean,
        nowEpochMs: Long = System.currentTimeMillis(),
        rawResIdResolver: (String) -> Int = ::resolveBundledRawResId
    ): SplashVideoSource? {
        val activeMatch = synchronized(catalogLock) {
            val cachedEntries = readCachedCatalogLocked()
            if (cachedEntries.isEmpty()) {
                return@synchronized null
            }
            val retained = mutableListOf<CachedSplashMetadata>()
            var match: SplashVideoSource.CachedRemoteFile? = null

            for (entry in cachedEntries) {
                if (nowEpochMs > entry.endAtEpochMs) {
                    continue
                }
                if (entry.isTv == isTv && entry.isActiveAt(nowEpochMs)) {
                    val file = File(entry.localFilePath)
                    val expectedSha = extractExpectedSha256(entry.sha256)
                    val fileValid = file.isFile &&
                        file.length() > 0L &&
                        expectedSha.length == 64
                    if (fileValid) {
                        retained.add(entry)
                        if (match == null) {
                            match = SplashVideoSource.CachedRemoteFile(
                                filePath = file.absolutePath,
                                splashId = entry.id,
                                version = entry.version,
                                backgroundColorHex = sanitizeBackgroundColorHex(entry.backgroundColorHex)
                            )
                        }
                    }
                    // Missing/empty active file is dropped from retained metadata.
                } else {
                    // Preserve pre-fetched future campaigns (or other variant metadata).
                    retained.add(entry)
                }
            }

            if (retained.size != cachedEntries.size) {
                writeCachedCatalogLocked(retained)
            }

            match
        }

        if (activeMatch != null) {
            return activeMatch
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
     * Fetches the independent remote `splash_manifest.json` in the background, validates all
     * active and upcoming campaigns matching [isTv], downloads and SHA-256 verifies MP4 assets
     * into `filesDir/splash/` (active campaign first, then upcoming pre-fetches), and cleans
     * unreferenced obsolete files. Never throws or affects [AppUpdateRepository].
     *
     * @param onActiveCampaignReady Invoked as soon as the currently active campaign (if any) is
     *   verified and persisted locally, before background pre-fetching of future campaigns.
     */
    suspend fun refreshFromRemoteIfNeeded(
        isTv: Boolean,
        manifestUrl: String = Constants.SPLASH_MANIFEST_URL,
        nowEpochMs: Long = System.currentTimeMillis(),
        storageRootDir: File = context.filesDir,
        onActiveCampaignReady: (() -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (manifestUrl.isBlank()) {
            onActiveCampaignReady?.invoke()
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
                    onActiveCampaignReady?.invoke()
                    return@withContext false
                }
                val bodyText = response.body.string()
                if (bodyText.isBlank()) {
                    onActiveCampaignReady?.invoke()
                    return@withContext false
                }
                gson.fromJson(bodyText, SplashManifest::class.java) ?: run {
                    onActiveCampaignReady?.invoke()
                    return@withContext false
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLogger.w(TAG, "Failed to fetch splash manifest: ${e.message}")
            onActiveCampaignReady?.invoke()
            return@withContext false
        }

        val eligibleCampaigns = manifest.effectiveCampaigns()
            .filter { campaign ->
                campaign.isValidSchedule() &&
                    nowEpochMs <= campaign.endAtEpochMs &&
                    campaign.assetForDevice(isTv) != null
            }
            .sortedWith(
                compareByDescending<SplashCampaign> { it.isActiveAt(nowEpochMs) }
                    .thenBy { it.startAtEpochMs }
            )

        if (eligibleCampaigns.isEmpty()) {
            syncMutex.withLock {
                clearCachedSplash(splashDir)
            }
            onActiveCampaignReady?.invoke()
            return@withContext false
        }

        val eligibleIds = eligibleCampaigns.mapTo(HashSet()) { it.id }
        val existingCatalog = readCachedCatalog()
        val existingByKey = existingCatalog
            .filter { it.isTv == isTv }
            .associateBy { it.id }

        val syncedEntries = mutableListOf<CachedSplashMetadata>()
        val syncedKeysThisRun = HashSet<String>()
        var anySynced = false
        var notifiedActiveReady = false

        for (campaign in eligibleCampaigns) {
            currentCoroutineContext().ensureActive()

            val isActiveNow = campaign.isActiveAt(nowEpochMs)
            if (!isActiveNow && !notifiedActiveReady) {
                // No active campaign in manifest (only future ones): unblock cold-start wait immediately.
                notifiedActiveReady = true
                onActiveCampaignReady?.invoke()
            }

            val synced = syncMutex.withLock {
                syncSingleCampaign(
                    campaign = campaign,
                    isTv = isTv,
                    splashDir = splashDir,
                    existingEntry = existingByKey[campaign.id]
                )
            }

            if (synced != null) {
                syncedEntries.add(synced)
                syncedKeysThisRun.add(entryKey(synced))
                anySynced = true
                if (isActiveNow) {
                    // Persist active campaign immediately so cold-start wait can launch it right away.
                    syncMutex.withLock {
                        synchronized(catalogLock) {
                            invalidatedEntryKeys.remove(entryKey(synced))
                            val currentCatalog = readCachedCatalogLocked()
                            val merged = mergePreservingOtherEntries(
                                syncedEntries = syncedEntries,
                                existingCatalog = currentCatalog,
                                eligibleIds = eligibleIds,
                                nowEpochMs = nowEpochMs,
                                isTv = isTv
                            )
                            writeCachedCatalogLocked(merged)
                        }
                    }
                    if (!notifiedActiveReady) {
                        notifiedActiveReady = true
                        onActiveCampaignReady?.invoke()
                    }
                }
            } else {
                // Download/SHA validation failed for this campaign; keep previous intact copy for same id if still valid.
                val previous = existingByKey[campaign.id]
                if (previous != null && nowEpochMs <= previous.endAtEpochMs && isValidCachedFile(previous)) {
                    syncedEntries.add(previous)
                }
            }
        }

        if (!notifiedActiveReady) {
            onActiveCampaignReady?.invoke()
        }

        if (!anySynced) {
            // Do not destroy an already-working cached catalog when all downloads failed transiently or mismatched SHA.
            return@withContext false
        }

        syncMutex.withLock {
            synchronized(catalogLock) {
                val finalCatalog = syncedEntries
                    .filter { entry ->
                        entryKey(entry) !in invalidatedEntryKeys && isValidCachedFile(entry)
                    }
                    .sortedBy { it.startAtEpochMs }
                writeCachedCatalogLocked(finalCatalog)

                val referencedPaths = finalCatalog.mapTo(HashSet()) { File(it.localFilePath).absolutePath }
                if (splashDir.exists()) {
                    splashDir.listFiles()?.forEach { file ->
                        if (file.isFile && !file.name.endsWith(".part") && file.absolutePath !in referencedPaths) {
                            file.delete()
                        }
                    }
                }
                // Clear transient invalidation markers for entries handled in this run so a future re-sync can restore them.
                invalidatedEntryKeys.removeAll(syncedKeysThisRun)
            }
        }

        true
    }

    private fun entryKey(entry: CachedSplashMetadata): String = "${entry.id}|${entry.localFilePath}"

    private fun mergePreservingOtherEntries(
        syncedEntries: List<CachedSplashMetadata>,
        existingCatalog: List<CachedSplashMetadata>,
        eligibleIds: Set<String>,
        nowEpochMs: Long,
        isTv: Boolean
    ): List<CachedSplashMetadata> {
        val byId = LinkedHashMap<String, CachedSplashMetadata>()
        for (entry in existingCatalog) {
            if (entry.isTv == isTv && entry.id in eligibleIds && nowEpochMs <= entry.endAtEpochMs && isValidCachedFile(entry)) {
                byId[entry.id] = entry
            }
        }
        for (entry in syncedEntries) {
            byId[entry.id] = entry
        }
        return byId.values.sortedBy { it.startAtEpochMs }
    }

    private suspend fun syncSingleCampaign(
        campaign: SplashCampaign,
        isTv: Boolean,
        splashDir: File,
        existingEntry: CachedSplashMetadata?
    ): CachedSplashMetadata? {
        val variantPair = campaign.assetForDevice(isTv) ?: return null
        val assetUrl = variantPair.first
        val rawSha = variantPair.second

        if (!assetUrl.startsWith("https://", ignoreCase = true)) {
            AppLogger.w(TAG, "Rejecting non-HTTPS splash asset URL for campaign=${campaign.id}")
            return null
        }

        val expectedSha = extractExpectedSha256(rawSha)
        if (expectedSha.length != 64) {
            AppLogger.w(TAG, "Rejecting splash campaign=${campaign.id} with invalid SHA-256")
            return null
        }

        val sanitizedBg = sanitizeBackgroundColorHex(campaign.backgroundColorHex)
        val safeId = campaign.id.trim().replace(SAFE_ID_REGEX, "_").ifBlank { "splash" }
        val variantSuffix = if (isTv) "tv" else "mobile"
        val fileName = "${safeId}_v${campaign.version}_${variantSuffix}.mp4"
        val targetFile = File(splashDir, fileName)

        // Reuse an already-downloaded file matching SHA-256 even when version/dates were updated (e.g. reactivated campaign).
        val candidateFiles = listOfNotNull(
            targetFile.takeIf { it.isFile && it.length() > 0L },
            existingEntry?.localFilePath?.let(::File)?.takeIf {
                it.absolutePath != targetFile.absolutePath && it.isFile && it.length() > 0L
            }
        )
        for (candidate in candidateFiles) {
            val candidateSha = runCatching { computeFileSha256(candidate) }.getOrNull()
            if (candidateSha != null && candidateSha.equals(expectedSha, ignoreCase = true)) {
                val finalFile = if (candidate.absolutePath == targetFile.absolutePath) {
                    targetFile
                } else {
                    if (!splashDir.exists()) splashDir.mkdirs()
                    if (targetFile.exists()) targetFile.delete()
                    val moved = candidate.renameTo(targetFile)
                    if (moved) targetFile else candidate
                }
                return CachedSplashMetadata(
                    id = campaign.id,
                    version = campaign.version,
                    isTv = isTv,
                    backgroundColorHex = sanitizedBg,
                    startAtEpochMs = campaign.startAtEpochMs,
                    endAtEpochMs = campaign.endAtEpochMs,
                    sha256 = expectedSha,
                    localFilePath = finalFile.absolutePath
                )
            }
        }

        if (!splashDir.exists() && !splashDir.mkdirs()) {
            AppLogger.w(TAG, "Could not create splash cache directory")
            return null
        }

        val tempFile = File(splashDir, "${fileName}.part")
        return try {
            val assetRequest = Request.Builder()
                .url(assetUrl)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header("Cache-Control", "no-cache")
                .get()
                .build()

            binaryDownloadClient.newCall(assetRequest).execute().use { response ->
                if (!response.isSuccessful) {
                    AppLogger.w(TAG, "Splash asset download returned HTTP ${response.code} for campaign=${campaign.id}")
                    return null
                }

                val body = response.body
                val declaredLength = body.contentLength()
                if (declaredLength > MAX_SPLASH_BYTES) {
                    AppLogger.w(TAG, "Splash asset exceeds maximum size ($declaredLength bytes)")
                    return null
                }

                val digest = MessageDigest.getInstance("SHA-256")
                var totalRead = 0L
                var exceededLimit = false

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            currentCoroutineContext().ensureActive()
                            totalRead += read
                            if (totalRead > MAX_SPLASH_BYTES) {
                                AppLogger.w(TAG, "Splash asset stream exceeded maximum allowed size")
                                exceededLimit = true
                                break
                            }
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                        }
                    }
                }

                if (exceededLimit) {
                    tempFile.delete()
                    return null
                }
                if (totalRead <= 0L) {
                    tempFile.delete()
                    return null
                }

                val actualSha = digest.digest().toHexLower()
                if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                    AppLogger.w(TAG, "Splash asset SHA-256 mismatch for campaign=${campaign.id}; discarding file")
                    tempFile.delete()
                    return null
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

            CachedSplashMetadata(
                id = campaign.id,
                version = campaign.version,
                isTv = isTv,
                backgroundColorHex = sanitizedBg,
                startAtEpochMs = campaign.startAtEpochMs,
                endAtEpochMs = campaign.endAtEpochMs,
                sha256 = expectedSha,
                localFilePath = targetFile.absolutePath
            )
        } catch (e: CancellationException) {
            tempFile.delete()
            throw e
        } catch (e: Exception) {
            tempFile.delete()
            AppLogger.w(TAG, "Failed to download splash asset for campaign=${campaign.id}: ${e.message}")
            null
        }
    }

    private fun isValidCachedFile(entry: CachedSplashMetadata): Boolean {
        val file = File(entry.localFilePath)
        val expectedSha = extractExpectedSha256(entry.sha256)
        return file.isFile && file.length() > 0L && expectedSha.length == 64
    }

    private fun resolveBundledRawResId(resourceName: String): Int =
        runCatching {
            context.resources.getIdentifier(resourceName, "raw", context.packageName)
        }.getOrDefault(0)

    internal fun readCachedCatalog(): List<CachedSplashMetadata> =
        synchronized(catalogLock) {
            readCachedCatalogLocked()
        }

    private fun readCachedCatalogLocked(): List<CachedSplashMetadata> {
        val raw = preferenceManager.getCachedSplashMetadataJson()
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val root = JsonParser.parseString(raw)
            when {
                root.isJsonObject && root.asJsonObject.has("campaigns") -> {
                    gson.fromJson(root, CachedSplashCatalog::class.java)?.campaigns.orEmpty()
                }
                root.isJsonArray -> {
                    root.asJsonArray.mapNotNull { elem ->
                        runCatching { gson.fromJson(elem, CachedSplashMetadata::class.java) }.getOrNull()
                    }
                }
                root.isJsonObject -> {
                    // Seamless migration from legacy single-object CachedSplashMetadata JSON.
                    val single = gson.fromJson(root, CachedSplashMetadata::class.java)
                    if (single != null && single.id.isNotBlank()) listOf(single) else emptyList()
                }
                else -> emptyList()
            }
        }.getOrDefault(emptyList())
    }

    private fun writeCachedCatalogLocked(entries: List<CachedSplashMetadata>) {
        if (entries.isEmpty()) {
            preferenceManager.setCachedSplashMetadataJson(null)
        } else {
            preferenceManager.setCachedSplashMetadataJson(gson.toJson(CachedSplashCatalog(entries)))
        }
    }

    /** Invalidates and deletes all cached remote splash assets on IO. */
    suspend fun invalidateCachedSplash(storageRootDir: File = context.filesDir) =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                clearCachedSplash(File(storageRootDir, SPLASH_DIR_NAME))
            }
        }

    /**
     * Verifies the integrity of [source] after a playback error. Only deletes and removes that
     * specific cached campaign if its file is missing or fails SHA-256 verification, preventing
     * transient ExoPlayer/Surface glitches from wiping healthy active or pre-fetched campaigns.
     */
    suspend fun invalidateCachedSplashIfCorrupt(source: SplashVideoSource.CachedRemoteFile): Boolean =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                val catalog = readCachedCatalog()
                val matching = catalog.firstOrNull {
                    it.id == source.splashId && it.localFilePath == source.filePath
                } ?: return@withLock false

                val file = File(matching.localFilePath)
                val expectedSha = extractExpectedSha256(matching.sha256)
                val actualSha = if (file.isFile && file.length() > 0L) {
                    runCatching { computeFileSha256(file) }.getOrNull()
                } else {
                    null
                }
                val isIntact = actualSha != null && expectedSha.length == 64 && actualSha.equals(expectedSha, ignoreCase = true)
                if (isIntact) {
                    AppLogger.w(TAG, "Splash playback error for intact file (${matching.id}); preserving cached campaign")
                    return@withLock false
                }

                try {
                    if (file.exists()) {
                        file.delete()
                    }
                } catch (_: Exception) {
                    // Ignore best-effort deletion failure
                }
                synchronized(catalogLock) {
                    invalidatedEntryKeys.add(entryKey(matching))
                    val latest = readCachedCatalogLocked()
                    val remaining = latest.filterNot {
                        it.id == matching.id && it.localFilePath == matching.localFilePath
                    }
                    writeCachedCatalogLocked(remaining)
                }
                true
            }
        }

    private fun clearCachedSplash(splashDir: File) {
        synchronized(catalogLock) {
            readCachedCatalogLocked().forEach { entry ->
                invalidatedEntryKeys.add(entryKey(entry))
            }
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
}
