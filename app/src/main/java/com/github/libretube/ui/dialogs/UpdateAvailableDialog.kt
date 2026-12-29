package com.github.libretube.ui.dialogs

import android.app.Dialog
import android.content.Intent
import android.os.Bundle
import androidx.core.net.toUri
import androidx.core.os.BundleCompat
import androidx.fragment.app.DialogFragment
import com.github.libretube.R
import com.github.libretube.constants.IntentData.appUpdateAsset
import com.github.libretube.constants.IntentData.appUpdateChangelog
import com.github.libretube.constants.IntentData.appUpdateInfo
import com.github.libretube.constants.IntentData.appUpdateURL
import com.github.libretube.obj.update.ReleaseAsset
import com.github.libretube.obj.update.UpdateInfo
import com.github.libretube.services.UpdateDownloadService
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class UpdateAvailableDialog : DialogFragment() {
    private var changelog: String? = null
    private var releaseUrl: String? = null
    private var release: UpdateInfo? = null
    private var apkAsset: ReleaseAsset? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.run {
            changelog = getString(appUpdateChangelog)
            releaseUrl = getString(appUpdateURL)
            release = BundleCompat.getParcelable(this, appUpdateInfo, UpdateInfo::class.java)
            apkAsset = BundleCompat.getParcelable(this, appUpdateAsset, ReleaseAsset::class.java)
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val builder = MaterialAlertDialogBuilder(requireContext())
            .setTitle(release?.name ?: getString(R.string.update_available))
            .setMessage(changelog)

        if (release != null && apkAsset != null) {
            builder.setPositiveButton(R.string.fork_download_and_install) { _, _ ->
                UpdateDownloadService.start(
                    requireContext(),
                    release!!,
                    apkAsset!!,
                    getString(R.string.fork_repo)
                )
            }
            builder.setNeutralButton(R.string.fork_open_on_github) { _, _ ->
                openReleasePage()
            }
        } else {
            builder.setPositiveButton(R.string.download) { _, _ ->
                openReleasePage()
            }
        }

        return builder
            .setNegativeButton(R.string.tooltip_dismiss, null)
            .setCancelable(false)
            .show()
    }

    private fun openReleasePage() {
        releaseUrl?.let { startActivity(Intent(Intent.ACTION_VIEW, it.toUri())) }
    }
}
