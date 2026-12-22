package com.saad.homecam.relay

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CloudRelayClient(
    endpoint: String,
    private val pairingCode: String,
    private val role: Role,
    private val onState: (String) -> Unit = {},
    private val onFrame: (ByteArray) -> Unit = {}
) {
    enum class Role(val path: String) {
        CAMERA("camera"),
        VIEWER("viewer")
    }

    companion object {
        private const val MAX_FRAME_BYTES = 160 * 1024
    }

    private val requestUrl: String
    private val authToken: String
    private val client = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .build()
    private val reconnectExecutor = Executors.newSingleThreadScheduledExecutor()

    @Volatile private var running = false
    @Volatile var viewerConnected: Boolean = false
        private set
    @Volatile private var socket: WebSocket? = null
    @Volatile private var reconnectDelayMs = 1000L

    init {
        require(RelayCrypto.isValidPairingCode(pairingCode)) { "Invalid relay pairing code" }
        val uri = URI(endpoint.trim())
        require(uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()) {
            "Relay endpoint must be an HTTPS URL"
        }
        require(uri.userInfo == null && uri.query == null && uri.fragment == null &&
            (uri.path.isNullOrEmpty() || uri.path == "/")
        ) { "Enter the relay's HTTPS base URL without a path" }
        requestUrl = "wss://${uri.rawAuthority}/relay/v1/${RelayCrypto.roomId(pairingCode)}/${role.path}"
        authToken = RelayCrypto.authToken(pairingCode)
    }

    @Synchronized
    fun start() {
        if (running) return
        running = true
        connect()
    }

    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        viewerConnected = false
        socket?.close(1000, "Disconnected")
        socket = null
        reconnectExecutor.shutdownNow()
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
        onState("Disconnected")
    }

    fun sendFrame(jpeg: ByteArray) {
        if (role != Role.CAMERA || !running || !viewerConnected) return
        try {
            val encrypted = RelayCrypto.encryptFrame(pairingCode, jpeg)
            if (encrypted.size > MAX_FRAME_BYTES) {
                onState("Relay frame too large; lower camera resolution")
                return
            }
            if (socket?.send(ByteString.of(*encrypted)) != true) {
                viewerConnected = false
                onState("Relay send failed; reconnecting")
            }
        } catch (e: Exception) {
            onState("Could not encrypt relay frame")
        }
    }

    private fun connect() {
        if (!running || reconnectExecutor.isShutdown) return
        val request = Request.Builder()
            .url(requestUrl)
            .header("Authorization", "Bearer $authToken")
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                reconnectDelayMs = 1000L
                onState(if (role == Role.CAMERA) "Relay connected; waiting for viewer" else "Relay connected; waiting for camera")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (role == Role.CAMERA) {
                    viewerConnected = text == "VIEWER_CONNECTED"
                    onState(if (viewerConnected) "Viewer connected through relay" else "Relay connected; waiting for viewer")
                } else {
                    onState(
                        when (text) {
                            "CAMERA_CONNECTED" -> "Camera connected; waiting for video"
                            "CAMERA_DISCONNECTED" -> "Camera disconnected"
                            else -> text
                        }
                    )
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (role != Role.VIEWER) return
                try {
                    onFrame(RelayCrypto.decryptFrame(pairingCode, bytes.toByteArray()))
                } catch (e: Exception) {
                    onState("Relay frame failed authentication")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                viewerConnected = false
                val state = when (response?.code) {
                    401 -> "Relay rejected the pairing code"
                    404 -> if (role == Role.VIEWER) "Camera is not connected to the relay" else "Relay room not found"
                    429 -> "Relay viewer limit reached"
                    else -> "Relay disconnected; retrying"
                }
                onState(state)
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                viewerConnected = false
                if (running) {
                    onState("Relay disconnected; retrying")
                    scheduleReconnect()
                }
            }
        })
    }

    @Synchronized
    private fun scheduleReconnect() {
        if (!running || reconnectExecutor.isShutdown) return
        val delay = reconnectDelayMs
        reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(30_000L)
        try {
            reconnectExecutor.schedule({ connect() }, delay, TimeUnit.MILLISECONDS)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
        }
    }
}
