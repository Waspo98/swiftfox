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

class DownloadForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val id = intent.getStringExtra(EXTRA_DOWNLOAD_ID).orEmpty()
                val name = intent.getStringExtra(EXTRA_FILE_NAME).orEmpty().ifBlank { "File" }
                if (id.isNotEmpty()) {
                    activeDownloads[id] = name
                }
                updateForegroundNotification()
            }
            ACTION_FINISH -> {
                val id = intent.getStringExtra(EXTRA_DOWNLOAD_ID).orEmpty()
                if (id.isNotEmpty()) {
                    activeDownloads.remove(id)
                }
                if (activeDownloads.isEmpty()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                } else {
                    updateForegroundNotification()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun updateForegroundNotification() {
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
            count <= 0 -> "Preparing download…"
            count == 1 -> "Downloading ${activeDownloads.values.firstOrNull().orEmpty()}"
            else -> "Downloading $count files"
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Swiftfox Downloads")
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        activeDownloads.clear()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "swiftfox_downloads"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_START = "app.overbay.swiftfox.action.DOWNLOAD_START"
        private const val ACTION_FINISH = "app.overbay.swiftfox.action.DOWNLOAD_FINISH"
        private const val EXTRA_DOWNLOAD_ID = "download_id"
        private const val EXTRA_FILE_NAME = "file_name"

        private val activeDownloads = ConcurrentHashMap<String, String>()

        fun startDownload(context: Context, downloadId: String, fileName: String) {
            activeDownloads[downloadId] = fileName
            runCatching {
                val intent = Intent(context, DownloadForegroundService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_DOWNLOAD_ID, downloadId)
                    putExtra(EXTRA_FILE_NAME, fileName)
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun finishDownload(context: Context, downloadId: String) {
            activeDownloads.remove(downloadId)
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
