package com.pocketagent.service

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pocketagent.MainActivity
import com.pocketagent.PocketAgentApp

/**
 * Keeps multi-step Agent tasks alive when the user switches apps, and exposes a notification
 * emergency-stop action to immediately cancel the running loop.
 */
class AgentForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_AGENT -> {
                val app = application as? PocketAgentApp
                app?.container?.activeRunCanceller?.invoke()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_FINISH -> {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            ACTION_START, ACTION_UPDATE -> {
                val statusText = intent.getStringExtra(EXTRA_STATUS).orEmpty().ifBlank { "正在执行任务…" }
                val notification = buildNotification(statusText)
                val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                } else {
                    0
                }
                ServiceCompat.startForeground(this, NOTIF_ID, notification, fgType)
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Agent 任务状态",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "多步任务后台保活与急停控制"
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun buildNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, AgentForegroundService::class.java).apply {
            action = ACTION_STOP_AGENT
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("PocketAgent 执行中")
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "急停", stopPi)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "pocket_agent_running"
        private const val NOTIF_ID = 1001
        const val ACTION_START = "com.pocketagent.action.START"
        const val ACTION_UPDATE = "com.pocketagent.action.UPDATE"
        const val ACTION_STOP_AGENT = "com.pocketagent.action.STOP_AGENT"
        const val ACTION_FINISH = "com.pocketagent.action.FINISH"
        const val EXTRA_STATUS = "extra_status"

        fun start(context: Context, status: String) {
            runCatching {
                val intent = Intent(context, AgentForegroundService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_STATUS, status)
                }
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun update(context: Context, status: String) {
            runCatching {
                val intent = Intent(context, AgentForegroundService::class.java).apply {
                    action = ACTION_UPDATE
                    putExtra(EXTRA_STATUS, status)
                }
                context.startService(intent)
            }
        }

        fun finish(context: Context) {
            runCatching {
                val intent = Intent(context, AgentForegroundService::class.java).apply {
                    action = ACTION_FINISH
                }
                context.startService(intent)
            }
        }
    }
}
