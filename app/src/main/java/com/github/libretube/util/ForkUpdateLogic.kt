package com.github.libretube.util

/**
 * The decisions of the update check for builds of this fork, kept free of Android classes.
 *
 * Every build is published as a release titled like "LibreTube 32.1 build 12". The app knows its
 * own build number, so it can tell whether the latest release is newer.
 */
object ForkUpdateLogic {
    /** The automatic check only runs this often. */
    const val CHECK_INTERVAL_MS = 30L * 24 * 60 * 60 * 1000

    private val BUILD_NUMBER_REGEX = Regex("""build\s+(\d+)""", RegexOption.IGNORE_CASE)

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
        val prefix = "https://github.com/$repo/releases"
        return repo.isNotBlank() && url.startsWith(prefix, ignoreCase = true)
    }
}
