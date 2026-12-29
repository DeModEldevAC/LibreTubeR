package com.github.libretube.util

import android.content.Intent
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
    private var permissionDialogShown = false

    fun handleIntent(intent: Intent?) {
        val path = intent?.getStringExtra(UpdateDownloadService.EXTRA_INSTALL_PATH) ?: return
        pendingApkPath = path
        tryInstall()
    }

    fun onResume() {
        if (pendingApkPath != null) tryInstall()
    }

    private fun tryInstall() {
        val path = pendingApkPath ?: return
        val apkFile = File(path)
        if (!apkFile.isFile) {
            pendingApkPath = null
            permissionDialogShown = false
            return
        }

        if (!ForkUpdateInstaller.canRequestInstalls(activity)) {
            if (!permissionDialogShown) {
                permissionDialogShown = true
                MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.fork_update_install_permission_title)
                    .setMessage(R.string.fork_update_install_permission_body)
                    .setPositiveButton(R.string.fork_open_settings) { _, _ ->
                        ForkUpdateInstaller.openUnknownAppsSettings(activity)
                    }
                    .setNegativeButton(R.string.tooltip_dismiss, null)
                    .show()
            }
            return
        }

        pendingApkPath = null
        permissionDialogShown = false
        ForkUpdateInstaller.launchInstall(activity, apkFile)
    }
}
