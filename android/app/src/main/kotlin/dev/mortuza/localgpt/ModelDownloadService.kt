package dev.mortuza.localgpt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Foreground download service so Gemma model download continues with a
 * visible notification when the app is backgrounded.
 */
class ModelDownloadService : Service() {

    companion object {
        private const val TAG = "ModelDownloadService"
        private const val CHANNEL_ID = "localgpt_model_download"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "dev.mortuza.localgpt.action.START_DOWNLOAD"
        const val ACTION_CANCEL = "dev.mortuza.localgpt.action.CANCEL_DOWNLOAD"

        const val EXTRA_URL = "url"
        const val EXTRA_DEST_PATH = "destPath"

        const val DEFAULT_URL =
            "https://huggingface.co/shahariar007/gemma_model/resolve/main/gemma.task"

        fun start(context: Context, url: String = DEFAULT_URL, destPath: String) {
            val intent = Intent(context, ModelDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_DEST_PATH, destPath)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun cancel(context: Context) {
            val intent = Intent(context, ModelDownloadService::class.java).apply {
                action = ACTION_CANCEL
            }
            context.startService(intent)
        }
    }

    private val cancelRequested = AtomicBoolean(false)
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelRequested.set(true)
                ModelDownloadHub.markCancelled()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val url = intent.getStringExtra(EXTRA_URL) ?: DEFAULT_URL
                val destPath = intent.getStringExtra(EXTRA_DEST_PATH)
                if (destPath.isNullOrBlank()) {
                    ModelDownloadHub.markFailed("Destination path missing.")
                    stopSelf()
                    return START_NOT_STICKY
                }

                if (worker?.isAlive == true) {
                    Log.i(TAG, "Download already running")
                    return START_STICKY
                }

                cancelRequested.set(false)
                startAsForeground(0, indeterminate = true)
                ModelDownloadHub.markDownloading()

                worker = thread(name = "gemma-model-download", isDaemon = true) {
                    try {
                        download(url, File(destPath))
                    } catch (error: Throwable) {
                        Log.e(TAG, "Download failed", error)
                        if (cancelRequested.get()) {
                            ModelDownloadHub.markCancelled()
                        } else {
                            ModelDownloadHub.markFailed(
                                error.message ?: "Download failed.",
                            )
                        }
                    } finally {
                        stopForegroundCompat()
                        stopSelf()
                    }
                }
            }
        }
        return START_STICKY
    }

    private fun download(urlString: String, destination: File) {
        destination.parentFile?.mkdirs()
        val temp = File(destination.absolutePath + ".tmp")
        if (temp.exists()) {
            temp.delete()
        }

        var connection: HttpURLConnection? = null
        try {
            connection = openConnectionFollowingRedirects(urlString)
            val total = connection.contentLengthLong.takeIf { it > 0L }
            connection.inputStream.use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(256 * 1024)
                    var received = 0L
                    var lastNotifyAt = 0L
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        if (cancelRequested.get()) {
                            throw InterruptedException("Cancelled")
                        }
                        output.write(buffer, 0, read)
                        received += read

                        val now = System.currentTimeMillis()
                        if (now - lastNotifyAt >= 400L) {
                            lastNotifyAt = now
                            ModelDownloadHub.updateProgress(received, total)
                            val percent = if (total != null && total > 0L) {
                                ((received * 100) / total).toInt().coerceIn(0, 100)
                            } else {
                                0
                            }
                            updateNotification(percent, total == null)
                        }
                    }
                    output.flush()
                }
            }

            if (destination.exists()) {
                destination.delete()
            }
            if (!temp.renameTo(destination)) {
                temp.copyTo(destination, overwrite = true)
                temp.delete()
            }

            if (destination.length() <= 1_000_000L) {
                destination.delete()
                throw IllegalStateException("Downloaded file is too small.")
            }

            ModelDownloadHub.updateProgress(destination.length(), destination.length())
            ModelDownloadHub.markCompleted(destination.absolutePath)
            showCompletedNotification()
        } finally {
            connection?.disconnect()
            if (temp.exists() && (cancelRequested.get() || !destination.exists())) {
                temp.delete()
            }
        }
    }

    private fun openConnectionFollowingRedirects(urlString: String): HttpURLConnection {
        var current = urlString
        repeat(8) {
            val connection = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 30_000
                readTimeout = 60_000
                requestMethod = "GET"
                setRequestProperty("Accept", "*/*")
                setRequestProperty("User-Agent", "LocalGPT-Android/1.0")
            }
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                    ?: throw IllegalStateException("Redirect without Location header")
                connection.disconnect()
                current = if (location.startsWith("http")) {
                    location
                } else {
                    URL(URL(current), location).toString()
                }
            } else if (code in 200..299) {
                return connection
            } else {
                connection.disconnect()
                throw IllegalStateException("HTTP $code while downloading model")
            }
        }
        throw IllegalStateException("Too many redirects while downloading model")
    }

    private fun startAsForeground(percent: Int, indeterminate: Boolean) {
        val notification = buildProgressNotification(percent, indeterminate)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(percent: Int, indeterminate: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildProgressNotification(percent, indeterminate))
    }

    private fun showCompletedNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("LocalGPT")
            .setContentText("Gemma model download complete")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentIntent(openApp)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        manager.notify(NOTIFICATION_ID + 1, notification)
    }

    private fun buildProgressNotification(percent: Int, indeterminate: Boolean): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ModelDownloadService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val text = if (indeterminate) {
            "Downloading Gemma model…"
        } else {
            "Downloading Gemma model… $percent%"
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("LocalGPT")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp)
            .setProgress(100, percent, indeterminate)
            .addAction(0, "Cancel", cancelIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return
        }
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Model download",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Shows Gemma model download progress"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }
}
