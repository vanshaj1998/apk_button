package com.example.volumemouse

import android.content.Context
import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

class WebSocketManager(
    context: Context,
    private val statusChanged: () -> Unit
) {
    private val appContext = context.applicationContext
    private val prefs = SettingsStore.preferences(appContext)
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    @Volatile private var socket: WebSocket? = null
    @Volatile private var started = false
    private var retryAttempt = 0
    private var reconnectTask: ScheduledFuture<*>? = null
    private var appPingTask: ScheduledFuture<*>? = null

    @Synchronized
    fun start() {
        if (started) {
            if (socket == null && reconnectTask == null) openSocket()
            return
        }
        started = true
        setConnectionState(false, "Connecting")
        openSocket()
    }

    @Synchronized
    fun stop() {
        started = false
        reconnectTask?.cancel(false)
        appPingTask?.cancel(false)
        reconnectTask = null
        appPingTask = null
        socket?.close(1000, "Disconnected by user")
        socket = null
        setConnectionState(false, "Disconnected")
    }

    @Synchronized
    private fun openSocket() {
        if (!started) return
        val url = prefs.getString(SettingsStore.KEY_RELAY_URL, "")?.trim().orEmpty()
        val secret = prefs.getString(SettingsStore.KEY_PAIRING_SECRET, "")?.trim().orEmpty()
        val request = try {
            val uri = Uri.parse(url)
            require(uri.scheme == "wss" && !uri.host.isNullOrBlank())
            require(uri.path.isNullOrEmpty() || uri.path == "/")
            require(uri.query == null && uri.fragment == null && uri.userInfo == null)
            require(secret.matches(Regex("^[A-Za-z0-9_-]{43}$")))
            Request.Builder().url("${url.trimEnd('/')}/ws").build()
        } catch (error: IllegalArgumentException) {
            setConnectionState(false, "Invalid relay URL or pairing secret")
            return
        }

        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!started) {
                    webSocket.close(1000, "Stopped")
                    return
                }
                socket = webSocket
                val auth = JSONObject()
                    .put("type", "auth")
                    .put("role", "phone")
                    .put("token", secret)
                if (!webSocket.send(auth.toString())) {
                    scheduleReconnect("Could not send authentication")
                    return
                }
                startAppPings(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    return
                }
                when (message.optString("type")) {
                    "authenticated" -> {
                        if (message.optString("role") == "phone") {
                            retryAttempt = 0
                            setConnectionState(true, "Connected")
                        }
                    }
                    "pc_status" -> {
                        prefs.edit().putBoolean(SettingsStore.KEY_PC_ONLINE, message.optBoolean("online")).apply()
                        statusChanged()
                    }
                    "pong" -> {
                        val sentAt = message.optLong("ts", -1)
                        if (sentAt >= 0) {
                            val elapsed = (System.currentTimeMillis() - sentAt).coerceAtLeast(0).toInt()
                            prefs.edit().putInt(SettingsStore.KEY_LATENCY_MS, elapsed).apply()
                            statusChanged()
                        }
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (socket === webSocket) {
                    socket = null
                    scheduleReconnect("Connection closed")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (socket === webSocket || socket == null) {
                    socket = null
                    scheduleReconnect("Connection lost: ${t.message ?: "network error"}")
                }
            }
        })
    }

    fun sendClick(action: String, button: String) {
        if (!started ||
            !prefs.getBoolean(SettingsStore.KEY_CONNECTED, false) ||
            !prefs.getBoolean(SettingsStore.KEY_PC_ONLINE, false)) return
        val message = JSONObject().put("action", action).put("ts", System.currentTimeMillis())
        if (action == "double_click") message.put("button", button)
        if (socket?.send(message.toString()) != true) {
            scheduleReconnect("Connection interrupted")
        }
    }

    @Synchronized
    private fun startAppPings(webSocket: WebSocket) {
        if (!started) return
        appPingTask?.cancel(false)
        appPingTask = scheduler.scheduleAtFixedRate({
            if (started && socket === webSocket) {
                webSocket.send(
                    JSONObject()
                        .put("type", "ping")
                        .put("ts", System.currentTimeMillis())
                        .toString()
                )
            }
        }, 0, 15, TimeUnit.SECONDS)
    }

    @Synchronized
    private fun scheduleReconnect(status: String) {
        if (!started || reconnectTask?.isDone == false) return
        appPingTask?.cancel(false)
        appPingTask = null
        setConnectionState(false, status)
        val base = min(60L, 1L shl min(retryAttempt, 6))
        retryAttempt++
        val delaySeconds = base + Random.nextLong(0, 2)
        reconnectTask = scheduler.schedule({
            synchronized(this) {
                reconnectTask = null
                openSocket()
            }
        }, delaySeconds, TimeUnit.SECONDS)
    }

    private fun setConnectionState(connected: Boolean, status: String) {
        val editor = prefs.edit()
            .putBoolean(SettingsStore.KEY_CONNECTED, connected)
            .putString(SettingsStore.KEY_STATUS, status)
        if (!connected) {
            editor.putBoolean(SettingsStore.KEY_PC_ONLINE, false)
                .putInt(SettingsStore.KEY_LATENCY_MS, -1)
        }
        editor.apply()
        statusChanged()
    }

    fun shutdown() {
        stop()
        scheduler.shutdownNow()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
