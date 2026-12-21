package com.martinrevert.latorrentola.model.splash

import com.google.gson.annotations.SerializedName
import kotlinx.serialization.Serializable

/**
 * Remote manifest contract served independently at `${DEPLOY_PUBLIC_BASE_URL}/splash_manifest.json`.
 *
 * Uses dual serialization (`@Serializable` and `@SerializedName`) to remain resilient
 * under R8 obfuscation and shrinking.
 */
@Serializable
data class SplashManifest(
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
    val tvSha256: String? = null
) {
    /** Returns whether this manifest defines a valid enabled schedule window. */
    fun isValidSchedule(): Boolean =
        enabled && version > 0 && id.isNotBlank() && endAtEpochMs > startAtEpochMs

    /** Returns whether this manifest is valid and active at [nowEpochMs]. */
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
 * Resolved local MP4 splash source ready for immediate offline playback.
 */
sealed interface SplashVideoSource {
    /** Optional `#RRGGBB` / `#AARRGGBB` background override; defaults to `R.color.ic_launcher_background`. */
    val backgroundColorHex: String?

    /** Verified seasonal remote video stored under `filesDir/splash/`. */
    data class CachedRemoteFile(
        val filePath: String,
        val splashId: String,
        override val backgroundColorHex: String? = null
    ) : SplashVideoSource

    /** Default bundled MP4 resolved dynamically from `res/raw/`. */
    data class BundledRawResource(
        val rawResId: Int,
        override val backgroundColorHex: String? = null
    ) : SplashVideoSource
}
