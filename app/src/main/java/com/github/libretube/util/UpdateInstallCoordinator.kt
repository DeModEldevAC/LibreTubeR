package com.github.libretube.util

import android.content.Intent
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import com.github.libretube.R
import com.github.libretube.services.UpdateDownloadService
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

/**
 * Handles the "tap to install" handoff from the update download service while MainActivity is
 * available, including the Android "Install unknown apps" permission flow.
 *
 * Kept separate so that the changes to upstream's MainActivity stay minimal.
 */
class UpdateInstallCoordinator(private val activity: FragmentActivity) {
    private var pendingApkPath: String? = null
    private var releaseUrl: String? = null
    private var permissionDialogShown = false
    private var permissionDialog: AlertDialog? = null

    fun handleIntent(intent: Intent?) {
        val path = intent?.getStringExtra(UpdateDownloadService.EXTRA_INSTALL_PATH) ?: return
        // consume the extra so activity recreation never re-launches the installer out of nowhere
        intent.removeExtra(UpdateDownloadService.EXTRA_INSTALL_PATH)
        pendingApkPath = path
        releaseUrl = intent?.getStringExtra(UpdateDownloadService.EXTRA_RELEASE_URL)
        intent?.removeExtra(UpdateDownloadService.EXTRA_RELEASE_URL)
        tryInstall()
    }

    fun onResume() {
        if (pendingApkPath != null) tryInstall()
    }

    fun onDestroy() {
        permissionDialog?.dismiss()
        permissionDialog = null
    }

    private fun tryInstall() {
        val path = pendingApkPath ?: return
        val apkFile = File(path)
        if (!apkFile.isFile) {
            pendingApkPath = null
            releaseUrl = null
            permissionDialogShown = false
            return
        }

        // Re-check the origin and signature right before handing the file to the installer: the
        // path arrives through an intent, and cache contents may have changed since the download.
        if (!ForkUpdateInstaller.isUpdateApk(activity, apkFile) ||
            !ForkUpdateInstaller.hasMatchingSignature(activity, apkFile)
        ) {
            pendingApkPath = null
            releaseUrl = null
            permissionDialogShown = false
            Toast.makeText(activity, R.string.fork_update_verify_failed, Toast.LENGTH_LONG).show()
            return
        }

        if (!ForkUpdateInstaller.canRequestInstalls(activity)) {
            if (!permissionDialogShown) {
                permissionDialogShown = true
                permissionDialog = MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.fork_update_install_permission_title)
                    .setMessage(R.string.fork_update_install_permission_body)
                    .setPositiveButton(R.string.fork_open_settings) { _, _ ->
                        ForkUpdateInstaller.openUnknownAppsSettings(activity)
                    }
                    .setNegativeButton(R.string.tooltip_dismiss, null)
                    .setOnDismissListener { permissionDialogShown = false }
                    .show()
            }
            return
        }

        if (ForkUpdateInstaller.launchInstall(activity, apkFile)) {
            pendingApkPath = null
            releaseUrl = null
            permissionDialogShown = false
        } else {
            // no working package installer: fall back to the release page once, never on every resume
            val url = releaseUrl
            pendingApkPath = null
            releaseUrl = null
            permissionDialogShown = false
            Toast.makeText(activity, R.string.fork_update_install_failed, Toast.LENGTH_LONG).show()
            if (url != null) {
                runCatching {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                }
            }
        }
    }
}
