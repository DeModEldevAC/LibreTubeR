package com.github.libretube.util

import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.fragment.app.FragmentActivity
import com.github.libretube.BuildConfig
import com.github.libretube.R
import com.github.libretube.api.RetrofitInstance
import com.github.libretube.constants.IntentData.appUpdateAsset
import com.github.libretube.constants.IntentData.appUpdateChangelog
import com.github.libretube.constants.IntentData.appUpdateInfo
import com.github.libretube.constants.IntentData.appUpdateURL
import com.github.libretube.extensions.TAG
import com.github.libretube.extensions.toastFromMainDispatcher
import com.github.libretube.helpers.PreferenceHelper
import com.github.libretube.obj.update.ReleaseAsset
import com.github.libretube.obj.update.UpdateInfo
import com.github.libretube.ui.dialogs.UpdateAvailableDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

class UpdateChecker(private val context: Context) {
    suspend fun checkUpdate(isManualCheck: Boolean = false) {
        // builds of the fork look for new builds of the fork, not of the original LibreTube
        val forkRepo = context.getString(R.string.fork_repo)
        if (forkRepo.isNotBlank()) {
            checkForkUpdate(forkRepo, isManualCheck)
            return
        }

        val currentAppVersion = BuildConfig.VERSION_NAME.filter { it.isDigit() }.toInt()

        try {
            val response = RetrofitInstance.externalApi.getLatestRelease()
            // version would be in the format "0.21.1"
            val update = response.name.filter { it.isDigit() }.toInt()

            if (currentAppVersion != update) {
                withContext(Dispatchers.Main) {
                    showUpdateAvailableDialog(response.body, response.htmlUrl)
                }
                Log.i(TAG(), response.toString())
            } else if (isManualCheck) {
                context.toastFromMainDispatcher(R.string.app_uptodate)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    /**
     * Compares the build number of this app with the one of the latest release of the fork. The
     * automatic check (isManualCheck = false) runs at most once a month.
     */
    private suspend fun checkForkUpdate(repo: String, isManualCheck: Boolean) {
        val now = System.currentTimeMillis()
        val lastCheck = PreferenceHelper.getLong(LAST_UPDATE_CHECK_KEY, 0L)
        if (!isManualCheck && !ForkUpdateLogic.isCheckDue(lastCheck, now)) return

        try {
            val release = RetrofitInstance.externalApi.getLatestRelease(
                "https://api.github.com/repos/$repo/releases/latest"
            )

            val currentBuild = context.resources.getInteger(R.integer.fork_build_number)
            val latestBuild = ForkUpdateLogic.parseBuildNumber(release.name)
            // only remember the check if we could actually understand the release, so an unexpected
            // title doesn't suppress automatic checks for a whole month
            if (latestBuild != null) PreferenceHelper.putLong(LAST_UPDATE_CHECK_KEY, now)

            if (ForkUpdateLogic.isUpdateAvailable(currentBuild, latestBuild) &&
                ForkUpdateLogic.isTrustedReleaseUrl(release.htmlUrl, repo)
            ) {
                val apkAsset = ForkUpdateLogic.findApkAsset(release.assets)
                withContext(Dispatchers.Main) {
                    showUpdateAvailableDialog(release.body, release.htmlUrl, release, apkAsset)
                }
            } else if (isManualCheck) {
                context.toastFromMainDispatcher(R.string.app_uptodate)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG(), "Checking for updates failed", e)
            if (isManualCheck) context.toastFromMainDispatcher(R.string.unknown_error)
        }
    }

    private fun showUpdateAvailableDialog(
        changelog: String,
        url: String,
        release: UpdateInfo? = null,
        apkAsset: ReleaseAsset? = null
    ) {
        val dialog = UpdateAvailableDialog()
        val args =
            Bundle().apply {
                putString(appUpdateChangelog, sanitizeChangelog(changelog))
                putString(appUpdateURL, url)
                putParcelable(appUpdateInfo, release)
                putParcelable(appUpdateAsset, apkAsset)
            }
        dialog.arguments = args
        val fragmentManager = (context as? FragmentActivity)?.supportFragmentManager
        fragmentManager?.let {
            dialog.show(it, UpdateAvailableDialog::class.java.simpleName)
        }
    }

    private fun sanitizeChangelog(changelog: String): String {
        return changelog.substringBefore("\n---")
            .substringBeforeLast("**Full Changelog**")
            .replace(Regex("in https://github\\.com/\\S+"), "")
            .lines().joinToString("\n") { line ->
                val heading = Regex("^#{2,6}\\s+(.*)$").find(line)
                if (heading != null) heading.groupValues[1].uppercase(Locale.ROOT) + ":" else line
            }
            .replace(">", "")
            .replace("*", "•")
            .lines()
            .joinToString("\n") { it.trim() }
    }

    private companion object {
        const val LAST_UPDATE_CHECK_KEY = "last_update_check"
    }
}
