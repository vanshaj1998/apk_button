package com.example.volumemouse

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private var connectAfterNotificationPermission = false
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted && connectAfterNotificationPermission) {
                startConnectionService()
            }
            connectAfterNotificationPermission = false
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    VolumeMouseScreen(
                        onConnect = { connect() },
                        onDisconnect = { stopService(Intent(this, ConnectionService::class.java)) }
                    )
                }
            }
        }
    }

    private fun connect() {
        val prefs = SettingsStore.preferences(this)
        val url = prefs.getString(SettingsStore.KEY_RELAY_URL, "")?.trim().orEmpty()
        val secret = prefs.getString(SettingsStore.KEY_PAIRING_SECRET, "")?.trim().orEmpty()
        if (!url.startsWith("wss://") || !Regex("^[A-Za-z0-9_-]{43}$").matches(secret)) {
            prefs.edit().putString(SettingsStore.KEY_STATUS, "Enter a secure relay URL and 43-character pairing secret").apply()
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            connectAfterNotificationPermission = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            startConnectionService()
        }
    }

    private fun startConnectionService() {
        val intent = Intent(this, ConnectionService::class.java).setAction(ConnectionService.ACTION_START)
        ContextCompat.startForegroundService(this, intent)
    }
}

@Composable
private fun VolumeMouseScreen(onConnect: () -> Unit, onDisconnect: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { SettingsStore.preferences(context) }
    var relayUrl by remember {
        mutableStateOf(prefs.getString(SettingsStore.KEY_RELAY_URL, SettingsStore.DEFAULT_RELAY_URL)
            ?: SettingsStore.DEFAULT_RELAY_URL)
    }
    var secret by remember { mutableStateOf(prefs.getString(SettingsStore.KEY_PAIRING_SECRET, "") ?: "") }
    var capture by remember { mutableStateOf(prefs.getBoolean(SettingsStore.KEY_CAPTURE_ENABLED, false)) }
    var upAction by remember { mutableStateOf(prefs.getString(SettingsStore.KEY_UP_ACTION, "left_click") ?: "left_click") }
    var downAction by remember { mutableStateOf(prefs.getString(SettingsStore.KEY_DOWN_ACTION, "right_click") ?: "right_click") }
    var connected by remember { mutableStateOf(false) }
    var pcOnline by remember { mutableStateOf(false) }
    var latency by remember { mutableStateOf(-1) }
    var status by remember { mutableStateOf("Disconnected") }

    LaunchedEffect(Unit) {
        while (true) {
            connected = prefs.getBoolean(SettingsStore.KEY_CONNECTED, false)
            pcOnline = prefs.getBoolean(SettingsStore.KEY_PC_ONLINE, false)
            latency = prefs.getInt(SettingsStore.KEY_LATENCY_MS, -1)
            status = prefs.getString(SettingsStore.KEY_STATUS, "Disconnected") ?: "Disconnected"
            delay(700)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("VolumeMouse", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Use your phone's physical volume buttons to click the paired computer.")
        OutlinedTextField(
            value = relayUrl,
            onValueChange = {
                relayUrl = it
                prefs.edit().putString(SettingsStore.KEY_RELAY_URL, it).apply()
            },
            enabled = !connected,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Relay server URL") },
            supportingText = { Text("Use your deployed wss:// address.") },
            singleLine = true
        )
        OutlinedTextField(
            value = secret,
            onValueChange = {
                secret = it.trim()
                prefs.edit().putString(SettingsStore.KEY_PAIRING_SECRET, it.trim()).apply()
            },
            enabled = !connected,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Pairing secret") },
            supportingText = { Text("Paste the 43-character secret shown by the PC client.") },
            singleLine = true
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onConnect, enabled = !connected) { Text("Connect") }
            OutlinedButton(onClick = onDisconnect, enabled = connected) { Text("Disconnect") }
        }
        Text(
            text = "Status: ${if (connected) "Connected" else status} · PC ${if (pcOnline) "online" else "offline"}" +
                if (latency >= 0) " · ${latency} ms" else "",
            style = MaterialTheme.typography.bodyLarge
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Capture volume buttons", fontWeight = FontWeight.SemiBold)
                Text("Only captures while the relay and PC are online; otherwise volume works normally.")
            }
            Switch(
                checked = capture,
                onCheckedChange = {
                    capture = it
                    prefs.edit().putBoolean(SettingsStore.KEY_CAPTURE_ENABLED, it).apply()
                }
            )
        }
        Text("Button remapping", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        MappingSelector("Volume Up", upAction) {
            upAction = it
            prefs.edit().putString(SettingsStore.KEY_UP_ACTION, it).apply()
        }
        MappingSelector("Volume Down", downAction) {
            downAction = it
            prefs.edit().putString(SettingsStore.KEY_DOWN_ACTION, it).apply()
        }
        Text("A long press sends a double-click. Two quick presses send two immediate clicks, which the computer recognizes as a double-click within its configured interval.")
        Spacer(Modifier.height(2.dp))
        OutlinedButton(
            onClick = {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Open Accessibility Settings") }
        Text("Enable “VolumeMouse button capture” there. Android requires this system permission to read physical keys.")
        OutlinedButton(
            onClick = {
                val powerManager = context.getSystemService(PowerManager::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    !powerManager.isIgnoringBatteryOptimizations(context.packageName)) {
                    context.startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                            .setData(Uri.parse("package:${context.packageName}"))
                    )
                } else {
                    context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Battery optimization settings") }
        Text("Kill switch: turn off capture or tap Disconnect. You can also disable the service in Android Accessibility Settings.")
    }
}

@Composable
private fun MappingSelector(label: String, action: String, onAction: (String) -> Unit) {
    val options = listOf(
        "left_click" to "Left click",
        "right_click" to "Right click",
        "middle_click" to "Middle click",
        "disabled" to "Disabled"
    )
    var expanded by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == action }?.second ?: "Disabled"
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label)
        OutlinedButton(onClick = { expanded = true }) {
            Text(selectedLabel)
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                options.forEach { (value, title) ->
                    DropdownMenuItem(
                        text = { Text(title) },
                        onClick = {
                            onAction(value)
                            expanded = false
                        }
                    )
                }
            }
        }
    }
}
