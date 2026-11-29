package com.example.volumemouse

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

class VolumeAccessibilityService : AccessibilityService() {
    private val downAt = mutableMapOf<Int, Long>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceInfo = serviceInfo.apply {
            flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyEvent(event)
        }
        val prefs = SettingsStore.preferences(this)
        if (!prefs.getBoolean(SettingsStore.KEY_CAPTURE_ENABLED, false) ||
            !prefs.getBoolean(SettingsStore.KEY_CONNECTED, false) ||
            !prefs.getBoolean(SettingsStore.KEY_PC_ONLINE, false)) {
            return false
        }
        val mappingKey = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
            SettingsStore.KEY_UP_ACTION
        } else {
            SettingsStore.KEY_DOWN_ACTION
        }
        val action = prefs.getString(
            mappingKey,
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) "left_click" else "right_click"
        ) ?: "disabled"
        if (action == "disabled") return false

        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    downAt[keyCode] = event.eventTime
                }
                return true
            }
            KeyEvent.ACTION_UP -> {
                val heldMillis = event.eventTime - (downAt.remove(keyCode) ?: event.eventTime)
                if (heldMillis >= LONG_PRESS_MILLIS) {
                    sendClick("double_click", action)
                } else {
                    sendClick(action, action)
                }
                return true
            }
        }
        return true
    }

    private fun sendClick(action: String, mappedAction: String) {
        if (action == "disabled") return
        val clickAction = action
        val button = when (mappedAction) {
            "right_click" -> "right"
            "middle_click" -> "middle"
            else -> "left"
        }
        val intent = Intent(SettingsStore.ACTION_CLICK)
            .setPackage(packageName)
            .putExtra(SettingsStore.EXTRA_ACTION, clickAction)
            .putExtra(SettingsStore.EXTRA_BUTTON, button)
        sendBroadcast(intent)

        @Suppress("DEPRECATION")
        val vibrator = if (android.os.Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            getSystemService(VIBRATOR_SERVICE) as Vibrator
        }
        if (vibrator.hasVibrator()) {
            val timings = if (clickAction == "double_click") longArrayOf(0, 20, 55, 20) else longArrayOf(0, 20)
            vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
        }
    }

    companion object {
        private const val LONG_PRESS_MILLIS = 500L
    }
}
