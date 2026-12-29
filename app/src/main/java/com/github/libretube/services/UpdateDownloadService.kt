package com.github.libretube.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.github.libretube.R
import com.github.libretube.api.RetrofitInstance
import com.github.libretube.extensions.TAG
import com.github.libretube.extensions.parcelableExtra
import com.github.libretube.obj.update.ReleaseAsset
import com.github.libretube.obj.update.UpdateInfo
import com.github.libretube.ui.activities.MainActivity
import com.github.libretube.util.ForkUpdateInstaller
import com.github.libretube.util.ForkUpdateLogic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Downloads the APK of a newer fork build, verifies it, and then asks the user to install it.
 *
 * Runs as a foreground service so the download continues if the app goes to the background, but
 * never installs anything by itself: Android's package installer always requires a user tap.
 */
class UpdateDownloadService : LifecycleService() {
    private val binder = LocalBinder()
    private var downloadJob: Job? = null

    private val _state = MutableStateFlow<UpdateDownloadState>(UpdateDownloadState.Idle)
    val state: StateFlow<UpdateDownloadState> = _state

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            progressNotification(-1),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_CANCEL) {
            downloadJob?.cancel()
            downloadJob = null
            File(cacheDir, APK_DIR).let { File(it, PART_FILE).delete() }
            _state.value = UpdateDownloadState.Idle
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val release = intent?.parcelableExtra<UpdateInfo>(EXTRA_RELEASE)
        val asset = intent?.parcelableExtra<ReleaseAsset>(EXTRA_ASSET)
        val repo = intent?.getStringExtra(EXTRA_REPO).orEmpty()
        if (release == null || asset == null || repo.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }

        startDownload(release, asset, repo)
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent): IBinder {
        super.onBind(intent)
        return binder
    }

    override fun onDestroy() {
        downloadJob?.cancel()
        File(cacheDir, APK_DIR).let { File(it, PART_FILE).delete() }
        super.onDestroy()
    }

    private fun startDownload(release: UpdateInfo, asset: ReleaseAsset, repo: String) {
        downloadJob?.cancel()
        downloadJob = lifecycleScope.launch(Dispatchers.IO) {
            val dir = File(cacheDir, APK_DIR).apply { mkdirs() }
            val partFile = File(dir, PART_FILE)
            val targetFile = File(dir, APK_FILE)
            partFile.delete()

            try {
                if (!ForkUpdateLogic.isTrustedReleaseUrl(release.htmlUrl, repo) ||
                    !ForkUpdateLogic.isTrustedAssetUrl(asset.browserDownloadUrl, repo)
                ) {
                    throw SecurityException("Untrusted update URL")
                }

                val call = RetrofitInstance.buildClient().newCall(
                    Request.Builder()
                        .url(asset.browserDownloadUrl)
                        .header("Accept", "application/octet-stream")
                        .build()
                )
                coroutineContext[Job]?.invokeOnCompletion { call.cancel() }

                var bytesRead = 0L
                call.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                    val body = response.body ?: throw IOException("Empty response")
                    val totalBytes = body.contentLength().takeIf { it > 0 } ?: asset.size
                    var lastNotifiedAt = 0L
                    var lastPercent = -1

                    FileOutputStream(partFile).use { out ->
                        body.byteStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (isActive) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                out.write(buffer, 0, read)
                                bytesRead += read

                                if (totalBytes > 0) {
                                    val percent =
                                        (bytesRead * 100 / totalBytes).toInt().coerceIn(0, 100)
                                    val now = System.currentTimeMillis()
                                    if (percent != lastPercent &&
                                        (now - lastNotifiedAt >= 500L || percent == 100)
                                    ) {
                                        lastPercent = percent
                                        lastNotifiedAt = now
                                        updateProgressNotification(percent)
                                        _state.value = UpdateDownloadState.Downloading(percent)
                                    }
                                }
                            }
                        }
                    }
                }
                if (!isActive) throw CancellationException()

                // sanity check matching the one used by the build workflow
                if (bytesRead < 3_000_000L || (asset.size > 0 && bytesRead != asset.size)) {
                    throw IOException("Unexpected APK size: $bytesRead")
                }
                ForkUpdateLogic.expectedSha256(asset)?.let { expected ->
                    if (ForkUpdateInstaller.sha256Of(partFile) != expected) {
                        throw IOException("APK digest mismatch")
                    }
                }
                if (!ForkUpdateInstaller.hasMatchingSignature(this@UpdateDownloadService, partFile)) {
                    throw IOException("APK signing certificate mismatch")
                }

                Files.move(
                    partFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
                _state.value = UpdateDownloadState.ReadyToInstall(targetFile)
                ServiceCompat.stopForeground(
                    this@UpdateDownloadService,
                    ServiceCompat.STOP_FOREGROUND_DETACH
                )
                showReadyNotification(targetFile)
                stopSelf()
            } catch (e: CancellationException) {
                partFile.delete()
                throw e
            } catch (e: Exception) {
                Log.w(TAG(), "App update download failed", e)
                partFile.delete()
                val failed = e is SecurityException ||
                    e is IOException &&
                    (e.message?.contains("mismatch") == true ||
                        e.message?.contains("Unexpected APK size") == true)
                val reason = if (failed) {
                    R.string.fork_update_verify_failed
                } else {
                    R.string.fork_update_download_failed
                }
                _state.value = UpdateDownloadState.Failed(reason)
                ServiceCompat.stopForeground(
                    this@UpdateDownloadService,
                    ServiceCompat.STOP_FOREGROUND_DETACH
                )
                showFailedNotification(release, asset, repo)
                stopSelf()
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.fork_update_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.fork_update_channel_description)
        }
        getSystemService<NotificationManager>()?.createNotificationChannel(channel)
    }

    private fun progressNotification(percent: Int): Notification {
        val cancelIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, UpdateDownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.fork_update_downloading))
            .setProgress(100, percent, percent < 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_close, getString(R.string.cancel), cancelIntent)
            .build()
    }

    private fun updateProgressNotification(percent: Int) {
        getSystemService<NotificationManager>()?.notify(NOTIFICATION_ID, progressNotification(percent))
    }

    private fun showReadyNotification(apkFile: File) {
        val installIntent = Intent(this, MainActivity::class.java).apply {
            putExtra(EXTRA_INSTALL_PATH, apkFile.absolutePath)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            installIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(getString(R.string.fork_update_ready_title))
            .setContentText(getString(R.string.fork_update_ready_body))
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .build()
        getSystemService<NotificationManager>()?.notify(NOTIFICATION_ID, notification)
    }

    private fun showFailedNotification(release: UpdateInfo, asset: ReleaseAsset, repo: String) {
        val retryIntent = Intent(this, UpdateDownloadService::class.java).apply {
            putExtra(EXTRA_RELEASE, release)
            putExtra(EXTRA_ASSET, asset)
            putExtra(EXTRA_REPO, repo)
        }
        val retryPendingIntent = PendingIntent.getService(
            this,
            1,
            retryIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val browserIntent = Intent(Intent.ACTION_VIEW, release.htmlUrl.toUri())
        val browserPendingIntent = PendingIntent.getActivity(
            this,
            2,
            browserIntent,
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(getString(R.string.fork_update_download_failed))
            .setContentIntent(browserPendingIntent)
            .addAction(R.drawable.ic_download_filled, getString(R.string.retry), retryPendingIntent)
            .setAutoCancel(true)
            .build()
        getSystemService<NotificationManager>()?.notify(NOTIFICATION_ID, notification)
    }

    inner class LocalBinder : Binder() {
        val service: UpdateDownloadService get() = this@UpdateDownloadService
    }

    companion object {
        const val EXTRA_RELEASE = "forkUpdateRelease"
        const val EXTRA_ASSET = "forkUpdateAsset"
        const val EXTRA_REPO = "forkUpdateRepo"
        const val EXTRA_INSTALL_PATH = "forkUpdateInstallPath"
        const val ACTION_CANCEL = "com.github.libretube.action.CANCEL_UPDATE_DOWNLOAD"

        private const val NOTIFICATION_ID = 4207
        private const val CHANNEL_ID = "fork_app_update"
        private const val APK_DIR = "app_update"
        private const val PART_FILE = "update.apk.part"
        private const val APK_FILE = "LibreTube-Recommended.apk"

        fun start(context: Context, release: UpdateInfo, asset: ReleaseAsset, repo: String) {
            val intent = Intent(context, UpdateDownloadService::class.java).apply {
                putExtra(EXTRA_RELEASE, release)
                putExtra(EXTRA_ASSET, asset)
                putExtra(EXTRA_REPO, repo)
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }
}

sealed interface UpdateDownloadState {
    data object Idle : UpdateDownloadState
    data class Downloading(val percent: Int) : UpdateDownloadState
    data class ReadyToInstall(val file: File) : UpdateDownloadState
    data class Failed(val reasonRes: Int) : UpdateDownloadState
}
