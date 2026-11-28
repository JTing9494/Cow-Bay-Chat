package com.example.data.network

import android.util.Log
import com.example.data.local.UserProfileEntity
import com.squareup.moshi.Moshi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

data class WsWireEvent(
    val direction: String,
    val frameType: String,
    val payloadJson: String,
    val statusNote: String,
)

class WebSocketRelayClient(
    private val moshi: Moshi = Moshi.Builder().build(),
) {
    private val client = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    private val envelopeAdapter = moshi.adapter(WsEnvelope::class.java)

    private val _connectionState = MutableStateFlow<WsConnectionState>(WsConnectionState.Disconnected)
    val connectionState: StateFlow<WsConnectionState> = _connectionState.asStateFlow()

    private val _incomingEnvelopes = MutableSharedFlow<WsEnvelope>(extraBufferCapacity = 64)
    val incomingEnvelopes: SharedFlow<WsEnvelope> = _incomingEnvelopes.asSharedFlow()

    private val _wireEvents = MutableSharedFlow<WsWireEvent>(extraBufferCapacity = 64)
    val wireEvents: SharedFlow<WsWireEvent> = _wireEvents.asSharedFlow()

    @Volatile
    private var activeSocket: WebSocket? = null

    @Volatile
    private var currentUrl: String = ""

    fun serializeEnvelope(envelope: WsEnvelope): String = envelopeAdapter.toJson(envelope)

    fun connect(url: String, user: UserProfileEntity) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("ws://") && !trimmed.startsWith("wss://")) {
            _connectionState.value = WsConnectionState.Error(
                url = trimmed,
                message = "WebSocket URL must start with ws:// or wss://"
            )
            _wireEvents.tryEmit(
                WsWireEvent(
                    direction = "SYSTEM",
                    frameType = "URL_ERROR",
                    payloadJson = "{\"url\":\"$trimmed\"}",
                    statusNote = "Invalid WebSocket URL scheme"
                )
            )
            return
        }

        disconnect(silent = true)
        currentUrl = trimmed
        _connectionState.value = WsConnectionState.Connecting(trimmed)

        val request = try {
            Request.Builder().url(trimmed).build()
        } catch (e: Exception) {
            _connectionState.value = WsConnectionState.Error(
                url = trimmed,
                message = e.localizedMessage ?: "Invalid WebSocket endpoint"
            )
            return
        }

        activeSocket = client.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    _connectionState.value = WsConnectionState.Connected(
                        url = trimmed,
                        connectedAtMs = System.currentTimeMillis()
                    )
                    val authEnvelope = WsEnvelope(
                        type = "AUTH",
                        id = "auth_${System.currentTimeMillis()}",
                        senderId = user.id,
                        senderUsername = user.username,
                        senderDisplayName = user.displayName,
                        status = user.statusText,
                        timestamp = System.currentTimeMillis(),
                    )
                    val json = serializeEnvelope(authEnvelope)
                    webSocket.send(json)
                    _wireEvents.tryEmit(
                        WsWireEvent(
                            direction = "OUTBOUND",
                            frameType = "AUTH",
                            payloadJson = json,
                            statusNote = "Handshake authenticated as @${user.username}"
                        )
                    )
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        val parsed = envelopeAdapter.fromJson(text)
                        if (parsed != null) {
                            _incomingEnvelopes.tryEmit(parsed)
                            _wireEvents.tryEmit(
                                WsWireEvent(
                                    direction = "INBOUND",
                                    frameType = parsed.type,
                                    payloadJson = text,
                                    statusNote = "Received ${parsed.type} frame"
                                )
                            )
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to parse incoming WS frame", e)
                        _wireEvents.tryEmit(
                            WsWireEvent(
                                direction = "INBOUND",
                                frameType = "RAW_TEXT",
                                payloadJson = text,
                                statusNote = "Non-envelope payload"
                            )
                        )
                    }
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    _connectionState.value = WsConnectionState.Disconnected
                    _wireEvents.tryEmit(
                        WsWireEvent(
                            direction = "SYSTEM",
                            frameType = "CLOSE",
                            payloadJson = "{\"code\":$code,\"reason\":\"$reason\"}",
                            statusNote = "Connection closing ($code)"
                        )
                    )
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    val msg = t.localizedMessage ?: "Connection failed"
                    _connectionState.value = WsConnectionState.Error(trimmed, msg)
                    _wireEvents.tryEmit(
                        WsWireEvent(
                            direction = "SYSTEM",
                            frameType = "ERROR",
                            payloadJson = "{\"error\":\"${msg.replace("\"", "'")}\"}",
                            statusNote = "Socket error — messages queued in SQLite"
                        )
                    )
                }
            }
        )
    }

    fun sendEnvelope(envelope: WsEnvelope): Boolean {
        val socket = activeSocket ?: return false
        if (_connectionState.value !is WsConnectionState.Connected) return false
        val json = serializeEnvelope(envelope)
        val sent = socket.send(json)
        if (sent) {
            _wireEvents.tryEmit(
                WsWireEvent(
                    direction = "OUTBOUND",
                    frameType = envelope.type,
                    payloadJson = json,
                    statusNote = "Transmitted to $currentUrl"
                )
            )
        }
        return sent
    }

    fun disconnect(silent: Boolean = false) {
        activeSocket?.close(1000, "Client disconnected")
        activeSocket = null
        _connectionState.value = WsConnectionState.Disconnected
        if (!silent && currentUrl.isNotBlank()) {
            _wireEvents.tryEmit(
                WsWireEvent(
                    direction = "SYSTEM",
                    frameType = "DISCONNECT",
                    payloadJson = "{\"url\":\"$currentUrl\"}",
                    statusNote = "Switched to local SQLite mode"
                )
            )
        }
    }

    private companion object {
        const val TAG = "WebSocketRelayClient"
    }
}
