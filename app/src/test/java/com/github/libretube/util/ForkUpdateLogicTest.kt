package com.github.libretube.util

import com.github.libretube.obj.update.ReleaseAsset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForkUpdateLogicTest {
    private val validSha256 = "a".repeat(64)

    private fun asset(
        name: String = "LibreTube-Recommended.apk",
        url: String = "https://github.com/DeModEldevAC/LibreTubeR/releases/download/build-12/$name",
        digest: String? = "sha256:$validSha256"
    ) = ReleaseAsset(name = name, browserDownloadUrl = url, size = 9_435_644L, digest = digest)

    @Test
    fun parseBuildNumberFromReleaseTitle() {
        assertEquals(12, ForkUpdateLogic.parseBuildNumber("LibreTube 32.1 build 12"))
        assertEquals(7, ForkUpdateLogic.parseBuildNumber("LibreTube 32.1 BUILD 7"))
        assertNull(ForkUpdateLogic.parseBuildNumber("LibreTube 32.1"))
    }

    @Test
    fun updateOnlyWhenNewer() {
        assertTrue(ForkUpdateLogic.isUpdateAvailable(11, 12))
        assertFalse(ForkUpdateLogic.isUpdateAvailable(12, 12))
        assertFalse(ForkUpdateLogic.isUpdateAvailable(12, 11))
        assertFalse(ForkUpdateLogic.isUpdateAvailable(12, null))
    }

    @Test
    fun automaticCheckDueAfterMonthOrClockChange() {
        val now = 1_800_000_000_000L
        assertTrue(ForkUpdateLogic.isCheckDue(0L, now))
        assertFalse(ForkUpdateLogic.isCheckDue(now, now))
        assertTrue(ForkUpdateLogic.isCheckDue(now - ForkUpdateLogic.CHECK_INTERVAL_MS, now))
        assertFalse(ForkUpdateLogic.isCheckDue(now - ForkUpdateLogic.CHECK_INTERVAL_MS + 1, now))
        assertTrue(ForkUpdateLogic.isCheckDue(now + 1000L, now))
    }

    @Test
    fun onlyTrustedForkUrlsAreAccepted() {
        val repo = "DeModEldevAC/LibreTubeR"
        assertTrue(ForkUpdateLogic.isTrustedReleaseUrl("https://github.com/$repo/releases/tag/build-12", repo))
        assertFalse(ForkUpdateLogic.isTrustedReleaseUrl("https://github.com/evil/other/releases/latest", repo))
        assertTrue(
            ForkUpdateLogic.isTrustedAssetUrl(
                "https://github.com/$repo/releases/download/build-12/LibreTube-Recommended.apk",
                repo
            )
        )
        assertFalse(ForkUpdateLogic.isTrustedAssetUrl("https://evil.example/update.apk", repo))
        assertFalse(ForkUpdateLogic.isTrustedAssetUrl("https://github.com/$repo/releases/download/build-12/../evil.apk", repo))
        assertFalse(ForkUpdateLogic.isTrustedReleaseUrl("https://github.com/$repo/releases-evil/latest", repo))
        assertTrue(
            ForkUpdateLogic.isTrustedAssetUrl(
                "https://GitHub.com/$repo/releases/download/build-12/LibreTube-Recommended.apk",
                repo
            )
        )
    }

    @Test
    fun preferredApkAssetIsSelected() {
        val other = asset("app-debug.apk")
        val recommended = asset("LibreTube-Recommended.apk")
        assertEquals(
            recommended.name,
            ForkUpdateLogic.findApkAsset(listOf(other, recommended))?.name
        )
        assertEquals(
            other.name,
            ForkUpdateLogic.findApkAsset(listOf(other))?.name
        )
        assertNull(ForkUpdateLogic.findApkAsset(listOf(asset("checksums.txt"))))
    }

    @Test
    fun sha256DigestIsParsedSafely() {
        assertEquals(validSha256, ForkUpdateLogic.expectedSha256(asset()))
        assertEquals(validSha256, ForkUpdateLogic.expectedSha256(asset(digest = "SHA256:$validSha256")))
        assertNull(ForkUpdateLogic.expectedSha256(asset(digest = null)))
        assertNull(ForkUpdateLogic.expectedSha256(asset(digest = "sha256:short")))
        assertNull(ForkUpdateLogic.expectedSha256(asset(digest = "md5:${validSha256}")))
    }
}
