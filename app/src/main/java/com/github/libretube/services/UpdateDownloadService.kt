package com.github.libretube.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.core.net.toUri
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.github.libretube.R
import com.github.libretube.extensions.TAG
import com.github.libretube.extensions.parcelableExtra
import com.github.libretube.obj.update.ReleaseAsset
import com.github.libretube.obj.update.UpdateInfo
import com.github.libretube.ui.activities.MainActivity
import com.github.libretube.util.ForkUpdateInstaller
import com.github.libretube.util.ForkUpdateLogic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/**
 * Downloads the APK of a newer fork build, verifies it, and then asks the user to install it.
 *
 * Runs as a foreground service so the download continues if the app goes to the background, but
 * never installs anything by itself: Android's package installer always requires a user tap.
 */
class UpdateDownloadService : LifecycleService() {
    private var downloadJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            progressNotification(-1),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
        if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) {
            Toast.makeText(this, R.string.fork_update_downloading, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_CANCEL) {
            downloadJob?.cancel()
            deletePartFiles()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val release = intent?.parcelableExtra<UpdateInfo>(EXTRA_RELEASE)
        val asset = intent?.parcelableExtra<ReleaseAsset>(EXTRA_ASSET)
        val repo = intent?.getStringExtra(EXTRA_REPO).orEmpty()
        if (release == null || asset == null || repo.isBlank()) {
            stopSelf(startId)
            return START_NOT_STICKY
        }

        // never let an old download coroutine overlap with the new one (they share the .part path)
        val previousJob = downloadJob
        downloadJob = lifecycleScope.launch(Dispatchers.IO) {
            previousJob?.cancelAndJoin()
            download(release, asset, repo, startId)
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        downloadJob?.cancel()
        deletePartFiles()
        super.onDestroy()
    }

    /**
     * Android 15+ limits dataSync foreground services; stop cleanly when the system calls this.
     * The two-argument callback is the one used for dataSync services on API 35+; the one-argument
     * overload is kept for completeness (short-service timeouts on API 34).
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            super.onTimeout(startId, fgsType)
        }
        handleTimeout(startId)
    }

    override fun onTimeout(startId: Int) {
        super.onTimeout(startId)
        handleTimeout(startId)
    }

    private fun handleTimeout(startId: Int) {
        downloadJob?.cancel()
        deletePartFiles()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    @OptIn(InternalCoroutinesApi::class)
    private suspend fun CoroutineScope.download(
        release: UpdateInfo,
        asset: ReleaseAsset,
        repo: String,
        startId: Int
    ) {
        val dir = File(cacheDir, ForkUpdateInstaller.UPDATE_APK_DIR).apply { mkdirs() }
        // clear stale files from an earlier update, including a completed APK left in cache
        runCatching { dir.listFiles()?.forEach { it.delete() } }
        val partFile = File(dir, PART_FILE)
        val targetFile = File(dir, APK_FILE)

        val call = DOWNLOAD_CLIENT.newCall(
            Request.Builder()
                .url(asset.browserDownloadUrl)
                .header("Accept", "application/octet-stream")
                .build()
        )
        // cancel the blocking HTTP read as soon as the coroutine starts cancelling
        coroutineContext[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) {
            call.cancel()
        }

        try {
            if (!ForkUpdateLogic.isTrustedReleaseUrl(release.htmlUrl, repo) ||
                !ForkUpdateLogic.isTrustedAssetUrl(asset.browserDownloadUrl, repo)
            ) {
                throw SecurityException("Untrusted update URL")
            }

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
                                }
                            }
                        }
                    }
                }
            }
            ensureActive()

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
            ServiceCompat.stopForeground(
                this@UpdateDownloadService,
                ServiceCompat.STOP_FOREGROUND_REMOVE
            )
            showReadyNotification(targetFile, release.htmlUrl)
            stopSelf(startId)
        } catch (e: CancellationException) {
            partFile.delete()
            throw e
        } catch (e: Exception) {
            partFile.delete()
            // a cancelled call can throw a network exception while unwinding; don't report it
            if (!isActive) throw CancellationException()
            Log.w(TAG(), "App update download failed", e)
            val verifyError = e is SecurityException ||
                e is IOException &&
                (e.message?.contains("mismatch") == true ||
                    e.message?.contains("Unexpected APK size") == true)
            val reason = if (verifyError) {
                R.string.fork_update_verify_failed
            } else {
                R.string.fork_update_download_failed
            }
            ServiceCompat.stopForeground(
                this@UpdateDownloadService,
                ServiceCompat.STOP_FOREGROUND_REMOVE
            )
            showFailedNotification(release, asset, repo, reason)
            stopSelf(startId)
        }
    }

    private fun deletePartFiles() {
        runCatching {
            File(cacheDir, ForkUpdateInstaller.UPDATE_APK_DIR)
                .listFiles()?.filter { it.name.endsWith(".part") }
                ?.forEach { it.delete() }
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
        val cancelIntent = PendingIntent.getForegroundService(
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

    private fun showReadyNotification(apkFile: File, releaseUrl: String) {
        val installIntent = Intent(this, MainActivity::class.java).apply {
            putExtra(EXTRA_INSTALL_PATH, apkFile.absolutePath)
            putExtra(EXTRA_RELEASE_URL, releaseUrl)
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

    private fun showFailedNotification(
        release: UpdateInfo,
        asset: ReleaseAsset,
        repo: String,
        reasonRes: Int
    ) {
        val retryIntent = Intent(this, UpdateDownloadService::class.java).apply {
            putExtra(EXTRA_RELEASE, release)
            putExtra(EXTRA_ASSET, asset)
            putExtra(EXTRA_REPO, repo)
        }
        val retryPendingIntent = PendingIntent.getForegroundService(
            this,
            1,
            retryIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val browserPendingIntent = PendingIntent.getActivity(
            this,
            2,
            Intent(Intent.ACTION_VIEW, release.htmlUrl.toUri()),
            PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(getString(reasonRes))
            .setContentIntent(browserPendingIntent)
            .addAction(R.drawable.ic_download_filled, getString(R.string.retry), retryPendingIntent)
            .setAutoCancel(true)
            .build()
        getSystemService<NotificationManager>()?.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        const val EXTRA_RELEASE = "forkUpdateRelease"
        const val EXTRA_ASSET = "forkUpdateAsset"
        const val EXTRA_REPO = "forkUpdateRepo"
        const val EXTRA_INSTALL_PATH = "forkUpdateInstallPath"
        const val EXTRA_RELEASE_URL = "forkUpdateReleaseUrl"
        const val ACTION_CANCEL = "com.github.libretube.action.CANCEL_UPDATE_DOWNLOAD"

        private const val NOTIFICATION_ID = 4207
        private const val CHANNEL_ID = "fork_app_update"
        private const val PART_FILE = "update.apk.part"
        private const val APK_FILE = "LibreTube-Recommended.apk"

        // no HttpLoggingInterceptor: debug builds must not dump the APK binary to logcat
        private val DOWNLOAD_CLIENT = OkHttpClient.Builder()
            .callTimeout(15, TimeUnit.MINUTES)
            .build()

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
