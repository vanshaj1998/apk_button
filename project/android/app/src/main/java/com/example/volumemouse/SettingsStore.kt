package com.example.volumemouse

import android.content.Context
import android.content.SharedPreferences

object SettingsStore {
    const val PREFS_NAME = "volumouse_prefs"
    const val KEY_RELAY_URL = "relay_url"
    const val KEY_PAIRING_SECRET = "pairing_secret"
    const val KEY_CAPTURE_ENABLED = "capture_enabled"
    const val KEY_UP_ACTION = "up_action"
    const val KEY_DOWN_ACTION = "down_action"
    const val KEY_CONNECTED = "connected"
    const val KEY_PC_ONLINE = "pc_online"
    const val KEY_LATENCY_MS = "latency_ms"
    const val KEY_STATUS = "connection_status"
    const val DEFAULT_RELAY_URL = "wss://your-relay.example.com"
    const val ACTION_CLICK = "com.example.volumemouse.CLICK"
    const val EXTRA_ACTION = "action"
    const val EXTRA_BUTTON = "button"

    fun preferences(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
