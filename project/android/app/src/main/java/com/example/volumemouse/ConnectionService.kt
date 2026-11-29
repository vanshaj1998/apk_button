package com.example.volumemouse

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class ConnectionService : Service() {
    private lateinit var webSocketManager: WebSocketManager
    private var receiverRegistered = false

    private val clickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.getStringExtra(SettingsStore.EXTRA_ACTION) ?: return
            val button = intent.getStringExtra(SettingsStore.EXTRA_BUTTON) ?: "left"
            val prefs = SettingsStore.preferences(this@ConnectionService)
            if (prefs.getBoolean(SettingsStore.KEY_CAPTURE_ENABLED, false) &&
                prefs.getBoolean(SettingsStore.KEY_CONNECTED, false) &&
                prefs.getBoolean(SettingsStore.KEY_PC_ONLINE, false) &&
                action in setOf("left_click", "right_click", "middle_click", "double_click")) {
                webSocketManager.sendClick(action, button)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        webSocketManager = WebSocketManager(this) { refreshNotification() }
        val filter = IntentFilter(SettingsStore.ACTION_CLICK)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(clickReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(clickReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground(buildNotification())
        webSocketManager.start()
        return START_STICKY
    }

    private fun startInForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "VolumeMouse connection",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Shows the status of the secure VolumeMouse relay connection."
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val prefs = SettingsStore.preferences(this)
        val connected = prefs.getBoolean(SettingsStore.KEY_CONNECTED, false)
        val pcOnline = prefs.getBoolean(SettingsStore.KEY_PC_ONLINE, false)
        val contentIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, ConnectionService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = if (connected) {
            if (pcOnline) "Connected · PC online" else "Connected · waiting for PC"
        } else {
            prefs.getString(SettingsStore.KEY_STATUS, "Connecting") ?: "Connecting"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("VolumeMouse")
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Disconnect", stopIntent)
            .build()
    }

    private fun refreshNotification() {
        if (!::webSocketManager.isInitialized) return
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification())
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        if (receiverRegistered) {
            unregisterReceiver(clickReceiver)
            receiverRegistered = false
        }
        webSocketManager.shutdown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.example.volumemouse.START"
        const val ACTION_STOP = "com.example.volumemouse.STOP"
        private const val CHANNEL_ID = "volumemouse_connection"
        private const val NOTIFICATION_ID = 101
    }
}
