package com.github.libretube.util

import com.github.libretube.obj.update.ReleaseAsset

/**
 * The decisions of the update check for builds of this fork, kept free of Android classes.
 *
 * Every build is published as a release titled like "LibreTube 32.1 build 12". The app knows its
 * own build number, so it can tell whether the latest release is newer.
 */
object ForkUpdateLogic {
    /** The automatic check only runs this often. */
    const val CHECK_INTERVAL_MS = 30L * 24 * 60 * 60 * 1000

    private const val RECOMMENDED_APK_NAME = "LibreTube-Recommended.apk"
    private val BUILD_NUMBER_REGEX = Regex("""build\s+(\d+)""", RegexOption.IGNORE_CASE)
    private val SHA256_HEX_REGEX = Regex("""[0-9a-f]{64}""", RegexOption.IGNORE_CASE)

    /** The build number from a release title such as "LibreTube 32.1 build 12", if there is one. */
    fun parseBuildNumber(releaseName: String): Int? {
        return BUILD_NUMBER_REGEX.find(releaseName)?.groupValues?.get(1)?.toIntOrNull()
    }

    fun isUpdateAvailable(currentBuild: Int, latestBuild: Int?): Boolean {
        return latestBuild != null && latestBuild > currentBuild
    }

    /**
     * Whether the automatic check is due. Also true if the clock was set back, so that a wrong
     * clock can't switch the check off for good.
     */
    fun isCheckDue(lastCheckMs: Long, nowMs: Long): Boolean {
        return lastCheckMs <= 0L || nowMs < lastCheckMs || nowMs - lastCheckMs >= CHECK_INTERVAL_MS
    }

    /** Only links to the releases of the configured repository are ever opened. */
    fun isTrustedReleaseUrl(url: String, repo: String): Boolean {
        if (repo.isBlank()) return false
        val prefix = "https://github.com/$repo/releases"
        return url.equals(prefix, ignoreCase = true) || url.startsWith("$prefix/", ignoreCase = true)
    }

    /** Only download URLs of release assets of the configured repository are ever fetched. */
    fun isTrustedAssetUrl(url: String, repo: String): Boolean {
        if (repo.isBlank()) return false
        val prefix = "https://github.com/$repo/releases/download/"
        if (!url.startsWith(prefix, ignoreCase = true)) return false
        val tail = url.substring(prefix.length)
        val parts = tail.split("/")
        return parts.size == 2 && parts.all { it.isNotEmpty() } && !tail.contains("..")
    }

    /** Prefer the signed APK produced by the build workflow over any other APK asset. */
    fun findApkAsset(assets: List<ReleaseAsset>): ReleaseAsset? {
        return assets.firstOrNull { it.name == RECOMMENDED_APK_NAME }
            ?: assets.firstOrNull { it.name.endsWith(".apk", ignoreCase = true) }
    }

    /** The expected SHA-256 hex digest of a GitHub release asset, if provided. */
    fun expectedSha256(asset: ReleaseAsset): String? {
        val digest = asset.digest?.trim() ?: return null
        if (!digest.startsWith("sha256:", ignoreCase = true)) return null
        val hex = digest.substring("sha256:".length)
        return hex.takeIf { SHA256_HEX_REGEX.matches(it) }?.lowercase()
    }
}
