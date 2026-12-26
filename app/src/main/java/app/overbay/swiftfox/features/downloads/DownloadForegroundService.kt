package app.overbay.swiftfox.features.downloads

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.overbay.swiftfox.R
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class DownloadForegroundService : Service() {

    private var isForeground: Boolean = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isServiceRunning.set(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val expectForeground = intent?.getBooleanExtra(EXTRA_EXPECT_FOREGROUND, false) == true
        when (intent?.action) {
            ACTION_START -> {
                if (activeDownloads.isEmpty()) {
                    if (expectForeground && !isForeground) {
                        // Satisfy Android's startForegroundService() contract before stopping
                        // if the download completed before onStartCommand ran.
                        promoteToForegroundSafe(buildNotification())
                    }
                    stopForegroundAndSelf(startId)
                } else {
                    updateOrPromoteNotification(mustStartForeground = expectForeground || !isForeground)
                }
            }
            ACTION_FINISH -> {
                val id = intent.getStringExtra(EXTRA_DOWNLOAD_ID).orEmpty()
                if (id.isNotEmpty()) {
                    activeDownloads.remove(id)
                }
                if (activeDownloads.isEmpty()) {
                    if (expectForeground && !isForeground) {
                        promoteToForegroundSafe(buildNotification())
                    }
                    stopForegroundAndSelf(startId)
                } else {
                    updateOrPromoteNotification(mustStartForeground = expectForeground || !isForeground)
                }
            }
            else -> {
                if (activeDownloads.isEmpty()) {
                    if (expectForeground && !isForeground) {
                        promoteToForegroundSafe(buildNotification())
                    }
                    stopForegroundAndSelf(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(): android.app.Notification {
        val mgr = getSystemService(NotificationManager::class.java)
        if (mgr != null && mgr.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Active Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows progress while Swiftfox downloads files"
                setShowBadge(false)
            }
            mgr.createNotificationChannel(channel)
        }
        val count = activeDownloads.size
        val contentText = when {
            count <= 0 -> "Finishing download…"
            count == 1 -> "Downloading ${activeDownloads.values.firstOrNull().orEmpty()}"
            else -> "Downloading $count files"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_swiftfox)
            .setContentTitle("Swiftfox Downloads")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateOrPromoteNotification(mustStartForeground: Boolean) {
        val notification = buildNotification()
        if (mustStartForeground) {
            promoteToForegroundSafe(notification)
        } else {
            val mgr = getSystemService(NotificationManager::class.java)
            runCatching { mgr?.notify(NOTIFICATION_ID, notification) }
        }
    }

    private fun promoteToForegroundSafe(notification: android.app.Notification): Boolean =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isForeground = true
            true
        }.getOrDefault(false)

    private fun stopForegroundAndSelf(startId: Int) {
        if (isForeground) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            isForeground = false
        }
        stopSelfResult(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopForegroundAndSelf(startId)
    }

    override fun onDestroy() {
        isForeground = false
        isServiceRunning.set(false)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "swiftfox_downloads"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_START = "app.overbay.swiftfox.action.DOWNLOAD_START"
        private const val ACTION_FINISH = "app.overbay.swiftfox.action.DOWNLOAD_FINISH"
        private const val EXTRA_DOWNLOAD_ID = "download_id"
        private const val EXTRA_FILE_NAME = "file_name"
        private const val EXTRA_EXPECT_FOREGROUND = "expect_foreground"

        private val activeDownloads = ConcurrentHashMap<String, String>()
        private val isServiceRunning = AtomicBoolean(false)

        fun startDownload(context: Context, downloadId: String, fileName: String) {
            if (downloadId.isBlank()) return
            activeDownloads[downloadId] = fileName.ifBlank { "File" }
            runCatching {
                val intent = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_DOWNLOAD_ID, downloadId)
                    putExtra(EXTRA_FILE_NAME, fileName)
                    putExtra(EXTRA_EXPECT_FOREGROUND, true)
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun finishDownload(context: Context, downloadId: String) {
            if (downloadId.isNotBlank()) {
                activeDownloads.remove(downloadId)
            }
            if (!isServiceRunning.get()) return
            runCatching {
                val intent = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_FINISH
                    putExtra(EXTRA_DOWNLOAD_ID, downloadId)
                }
                context.startService(intent)
            }
        }
    }
}
