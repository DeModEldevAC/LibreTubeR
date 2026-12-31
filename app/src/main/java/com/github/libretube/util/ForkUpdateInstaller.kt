package com.github.libretube.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Android-side helpers for installing a downloaded update APK. The APK is only ever handed to
 * Android's package installer after its signing certificate has been checked against the one of
 * the running app, so a corrupted or differently signed file can't be installed over this build.
 */
object ForkUpdateInstaller {
    /** Cache subdirectory holding APKs downloaded by [com.github.libretube.services.UpdateDownloadService]. */
    const val UPDATE_APK_DIR = "app_update"
    private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    private const val MIN_APK_SIZE = 3_000_000L

    fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    fun canRequestInstalls(context: Context): Boolean {
        return context.packageManager.canRequestPackageInstalls()
    }

    fun openUnknownAppsSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    /**
     * Opens Android's package installer. Returns false if no installer can handle the file.
     *
     * Don't gate this on [Intent.resolveActivity]: package visibility rules can hide the installer
     * from queries even when the system can start it (notably for the "app that installed this app"
     * rule), so a null result would falsely block a working install handoff.
     */
    @Suppress("DEPRECATION") // ACTION_INSTALL_PACKAGE remains the standard way to open the installer
    fun launchInstall(context: Context, apkFile: File): Boolean {
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
            val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                // setType() clears the data URI and setData() clears the type; set both together.
                setDataAndType(uri, APK_MIME_TYPE)
                addCategory(Intent.CATEGORY_DEFAULT)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    /**
     * Only APKs placed by our own update download service in its private cache may be handed to
     * the installer. MainActivity receives a path from an intent, so reject anything else.
     */
    fun isUpdateApk(context: Context, apkFile: File): Boolean {
        if (!apkFile.isFile || apkFile.length() < MIN_APK_SIZE) return false
        val updateDir = File(context.cacheDir, UPDATE_APK_DIR)
        val canonicalDir = runCatching { updateDir.canonicalPath }.getOrNull() ?: return false
        val canonicalFile = runCatching { apkFile.canonicalPath }.getOrNull() ?: return false
        return canonicalFile.startsWith("$canonicalDir${File.separator}")
    }

    @Suppress("DEPRECATION") // GET_SIGNATURES is still needed for API 26/27 and as a fallback
    fun hasMatchingSignature(context: Context, apkFile: File): Boolean {
        val signingFlags = PackageManager.GET_SIGNATURES or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                0
            }
        val installed = runCatching {
            context.packageManager.getPackageInfo(context.packageName, signingFlags)
        }.getOrNull() ?: return false
        val candidate = context.packageManager.getPackageArchiveInfo(
            apkFile.absolutePath,
            signingFlags
        ) ?: return false

        val installedHashes = signingCertHashes(installed)
        return installedHashes.isNotEmpty() &&
            signingCertHashes(candidate).any { it in installedHashes }
    }

    private fun signingCertHashes(info: PackageInfo): List<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val modern = info.signingInfo?.signingCertificateHistory?.toList().orEmpty()
            modern.ifEmpty {
                @Suppress("DEPRECATION")
                info.signatures?.toList().orEmpty()
            }
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.toList().orEmpty()
        }
        return signatures.map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHex() }
    }

    private fun ByteArray.toHex(): String {
        return joinToString("") { "%02x".format(Locale.ROOT, it) }
    }
}
