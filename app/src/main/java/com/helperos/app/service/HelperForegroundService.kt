package com.helperos.app.service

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
import com.helperos.app.R
import com.helperos.app.audio.WakeWordManager
import com.helperos.app.ui.MainActivity

class HelperForegroundService : Service() {

    private lateinit var wakeWordManager: WakeWordManager

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        wakeWordManager = WakeWordManager(
            context = applicationContext,
            onWakeDetected = {
                notifyWakeTriggered()
            },
            onStatusChanged = { status ->
                latestStatus = status
                updateNotification(status)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                isServiceRunning = false
                wakeWordManager.stop()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_CAPTURE -> {
                wakeWordManager.pauseForSpeechCapture()
                return START_STICKY
            }
            ACTION_RESUME_CAPTURE -> {
                if (wakeWordManager.isRunning()) {
                    wakeWordManager.resumeAfterSpeechCapture()
                }
                return START_STICKY
            }
            else -> {
                startForeground(NOTIFICATION_ID, buildNotification("Starting offline wake-word…"))
                val started = wakeWordManager.start()
                isServiceRunning = started
                if (!started) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return START_NOT_STICKY
                }
                return START_STICKY
            }
        }
    }

    private fun notifyWakeTriggered() {
        val uiIntent = Intent(this, MainActivity::class.java).apply {
            action = ACTION_WAKE_TRIGGERED
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(uiIntent)
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(statusText: String): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            101,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            102,
            Intent(this, HelperForegroundService::class.java).apply { action = ACTION_STOP_SERVICE },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_helper_core)
            .setContentTitle("HELPER OS Voice Core")
            .setContentText(statusText)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openAppIntent)
            .addAction(R.drawable.ic_stop, "Stop Wake", stopIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "HELPER Offline Wake-Word",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Transparent foreground status while offline 'Hey Helper' detection is active."
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        isServiceRunning = false
        wakeWordManager.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "helper_wake_channel"
        const val NOTIFICATION_ID = 4401

        const val ACTION_START_SERVICE = "com.helperos.app.action.START_WAKE"
        const val ACTION_STOP_SERVICE = "com.helperos.app.action.STOP_WAKE"
        const val ACTION_PAUSE_CAPTURE = "com.helperos.app.action.PAUSE_WAKE"
        const val ACTION_RESUME_CAPTURE = "com.helperos.app.action.RESUME_WAKE"
        const val ACTION_WAKE_TRIGGERED = "com.helperos.app.action.WAKE_TRIGGERED"

        @Volatile
        var isServiceRunning: Boolean = false
            private set

        @Volatile
        var latestStatus: String = "Wake-word service idle"
            private set

        fun start(context: Context) {
            val intent = Intent(context, HelperForegroundService::class.java).apply {
                action = ACTION_START_SERVICE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, HelperForegroundService::class.java).apply {
                    action = ACTION_STOP_SERVICE
                }
            )
        }

        fun pauseMic(context: Context) {
            if (!isServiceRunning) return
            context.startService(
                Intent(context, HelperForegroundService::class.java).apply {
                    action = ACTION_PAUSE_CAPTURE
                }
            )
        }

        fun resumeMic(context: Context) {
            if (!isServiceRunning) return
            context.startService(
                Intent(context, HelperForegroundService::class.java).apply {
                    action = ACTION_RESUME_CAPTURE
                }
            )
        }
    }
}
