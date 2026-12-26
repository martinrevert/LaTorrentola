package com.martinrevert.latorrentola.model.splash

import com.google.gson.annotations.SerializedName
import kotlinx.serialization.Serializable

/**
 * A single scheduled seasonal splash campaign entry inside [SplashManifest.campaigns].
 *
 * Uses dual serialization (`@Serializable` and `@SerializedName`) to remain resilient
 * under R8 obfuscation and shrinking.
 */
@Serializable
data class SplashCampaign(
    @SerializedName("id")
    val id: String = "",
    @SerializedName("name")
    val name: String? = null,
    @SerializedName("version")
    val version: Int = 0,
    @SerializedName("enabled")
    val enabled: Boolean = false,
    @SerializedName("backgroundColorHex")
    val backgroundColorHex: String? = null,
    @SerializedName("startAtEpochMs")
    val startAtEpochMs: Long = 0L,
    @SerializedName("endAtEpochMs")
    val endAtEpochMs: Long = 0L,
    @SerializedName("mobileAssetUrl")
    val mobileAssetUrl: String? = null,
    @SerializedName("mobileSha256")
    val mobileSha256: String? = null,
    @SerializedName("tvAssetUrl")
    val tvAssetUrl: String? = null,
    @SerializedName("tvSha256")
    val tvSha256: String? = null
) {
    /** Returns whether this campaign defines a valid enabled schedule window. */
    fun isValidSchedule(): Boolean =
        enabled && version > 0 && id.isNotBlank() && endAtEpochMs > startAtEpochMs

    /** Returns whether this campaign is valid and active at [nowEpochMs]. */
    fun isActiveAt(nowEpochMs: Long): Boolean =
        isValidSchedule() && nowEpochMs in startAtEpochMs..endAtEpochMs

    /**
     * Returns the `(assetUrl, sha256)` pair matching the current device form factor, or `null`
     * when that orientation variant is absent. Never falls back to the opposite form factor.
     */
    fun assetForDevice(isTv: Boolean): Pair<String, String>? {
        val url = if (isTv) tvAssetUrl else mobileAssetUrl
        val sha = if (isTv) tvSha256 else mobileSha256
        if (url.isNullOrBlank() || sha.isNullOrBlank()) return null
        return url.trim() to sha.trim()
    }
}

/**
 * Remote manifest contract served independently at `${DEPLOY_PUBLIC_BASE_URL}/splash_manifest.json`.
 *
 * Supports schema v2 (`campaigns` list for unlimited non-overlapping pre-scheduled campaigns) while
 * maintaining full backward compatibility with schema v1 single-campaign top-level fields.
 *
 * Uses dual serialization (`@Serializable` and `@SerializedName`) to remain resilient
 * under R8 obfuscation and shrinking.
 */
@Serializable
data class SplashManifest(
    @SerializedName("schemaVersion")
    val schemaVersion: Int = 1,
    @SerializedName("generatedAtEpochMs")
    val generatedAtEpochMs: Long = 0L,
    @SerializedName("version")
    val version: Int = 0,
    @SerializedName("id")
    val id: String = "",
    @SerializedName("enabled")
    val enabled: Boolean = false,
    @SerializedName("backgroundColorHex")
    val backgroundColorHex: String? = null,
    @SerializedName("startAtEpochMs")
    val startAtEpochMs: Long = 0L,
    @SerializedName("endAtEpochMs")
    val endAtEpochMs: Long = 0L,
    @SerializedName("mobileAssetUrl")
    val mobileAssetUrl: String? = null,
    @SerializedName("mobileSha256")
    val mobileSha256: String? = null,
    @SerializedName("tvAssetUrl")
    val tvAssetUrl: String? = null,
    @SerializedName("tvSha256")
    val tvSha256: String? = null,
    @SerializedName("campaigns")
    val campaigns: List<SplashCampaign>? = null
) {
    /** Returns whether the legacy top-level manifest defines a valid enabled schedule window. */
    fun isValidSchedule(): Boolean =
        enabled && version > 0 && id.isNotBlank() && endAtEpochMs > startAtEpochMs

    /** Returns whether the legacy top-level manifest is valid and active at [nowEpochMs]. */
    fun isActiveAt(nowEpochMs: Long): Boolean =
        isValidSchedule() && nowEpochMs in startAtEpochMs..endAtEpochMs

    /**
     * Returns the `(assetUrl, sha256)` pair matching the current device form factor for legacy
     * top-level fields, or `null` when that orientation variant is absent.
     */
    fun assetForDevice(isTv: Boolean): Pair<String, String>? {
        val url = if (isTv) tvAssetUrl else mobileAssetUrl
        val sha = if (isTv) tvSha256 else mobileSha256
        if (url.isNullOrBlank() || sha.isNullOrBlank()) return null
        return url.trim() to sha.trim()
    }

    /**
     * Returns all scheduled campaigns declared by this manifest.
     *
     * When `campaigns` is explicitly present (schema v2), returns that list directly (even if empty).
     * When `campaigns` is absent (legacy schema v1), wraps the top-level fields as a single entry
     * if valid.
     */
    fun effectiveCampaigns(): List<SplashCampaign> {
        if (campaigns != null) {
            return campaigns
        }
        return if (isValidSchedule()) {
            listOf(
                SplashCampaign(
                    id = id,
                    version = version,
                    enabled = enabled,
                    backgroundColorHex = backgroundColorHex,
                    startAtEpochMs = startAtEpochMs,
                    endAtEpochMs = endAtEpochMs,
                    mobileAssetUrl = mobileAssetUrl,
                    mobileSha256 = mobileSha256,
                    tvAssetUrl = tvAssetUrl,
                    tvSha256 = tvSha256
                )
            )
        } else {
            emptyList()
        }
    }
}

/**
 * Local metadata persisted for a verified remote splash asset downloaded into `filesDir/splash/`.
 */
@Serializable
data class CachedSplashMetadata(
    @SerializedName("id")
    val id: String = "",
    @SerializedName("version")
    val version: Int = 0,
    @SerializedName("isTv")
    val isTv: Boolean = false,
    @SerializedName("backgroundColorHex")
    val backgroundColorHex: String? = null,
    @SerializedName("startAtEpochMs")
    val startAtEpochMs: Long = 0L,
    @SerializedName("endAtEpochMs")
    val endAtEpochMs: Long = 0L,
    @SerializedName("sha256")
    val sha256: String = "",
    @SerializedName("localFilePath")
    val localFilePath: String = ""
) {
    /** Returns whether this cached splash metadata is within its scheduled active window. */
    fun isActiveAt(nowEpochMs: Long): Boolean =
        version > 0 &&
            id.isNotBlank() &&
            endAtEpochMs > startAtEpochMs &&
            nowEpochMs in startAtEpochMs..endAtEpochMs
}

/**
 * Wrapper persisting multiple verified active and pre-fetched future splash campaigns locally.
 */
@Serializable
data class CachedSplashCatalog(
    @SerializedName("campaigns")
    val campaigns: List<CachedSplashMetadata> = emptyList()
)

/**
 * Resolved local MP4 splash source ready for immediate offline playback.
 */
sealed interface SplashVideoSource {
    /** Optional `#RRGGBB` / `#AARRGGBB` background override; defaults to `R.color.ic_launcher_background`. */
    val backgroundColorHex: String?

    /** Stable playback key used to distinguish default playback from specific campaign playback on the same day. */
    val playbackKey: String

    /** Verified seasonal remote video stored under `filesDir/splash/`. */
    data class CachedRemoteFile(
        val filePath: String,
        val splashId: String,
        val version: Int = 1,
        override val backgroundColorHex: String? = null
    ) : SplashVideoSource {
        override val playbackKey: String
            get() = "campaign:$splashId:v$version"
    }

    /** Default bundled MP4 resolved dynamically from `res/raw/`. */
    data class BundledRawResource(
        val rawResId: Int,
        override val backgroundColorHex: String? = null
    ) : SplashVideoSource {
        override val playbackKey: String
            get() = DEFAULT_PLAYBACK_KEY
    }

    companion object {
        const val DEFAULT_PLAYBACK_KEY = "default"
    }
}
