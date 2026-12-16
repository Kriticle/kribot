package com.kribot.companion.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.kribot.companion.MainActivity

class CompanionForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_ROBOT -> {
                sendBroadcast(Intent(BROADCAST_URGENT_STOP).setPackage(packageName))
            }
            ACTION_SHUTDOWN -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startForeground(NOTIFICATION_ID, buildNotification())
            }
        }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Kribot Companion Active",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Persistent companion robot connection and emergency STOP control"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CompanionForegroundService::class.java).setAction(ACTION_STOP_ROBOT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val exitIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, CompanionForegroundService::class.java).setAction(ACTION_SHUTDOWN),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Kribot Companion Running")
            .setContentText("Tap STOP to halt & disarm robot immediately")
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_media_pause, "STOP", stopIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Exit", exitIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "kribot_companion_fg"
        const val NOTIFICATION_ID = 4201
        const val ACTION_START = "com.kribot.companion.action.START"
        const val ACTION_STOP_ROBOT = "com.kribot.companion.action.STOP_ROBOT"
        const val ACTION_SHUTDOWN = "com.kribot.companion.action.SHUTDOWN"
        const val BROADCAST_URGENT_STOP = "com.kribot.companion.URGENT_STOP"
    }
}
