package com.example.data.network

import android.util.Log
import com.example.BuildConfig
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
    /** Local account that owned the socket when this frame was seen; logs are scoped to it. */
    val ownerUserId: String,
    val direction: String,
    val frameType: String,
    val payloadJson: String,
    val statusNote: String,
)

class WebSocketRelayClient(
    private val moshi: Moshi = Moshi.Builder().build(),
    /** Plain ws:// is only allowed in debug builds; release builds require wss://. */
    private val allowCleartext: Boolean = BuildConfig.DEBUG,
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

    /** Account the current socket authenticated as; wire events are attributed to it. */
    @Volatile
    private var currentOwnerId: String = ""

    fun serializeEnvelope(envelope: WsEnvelope): String = envelopeAdapter.toJson(envelope)

    /**
     * Opens the relay socket and sends AUTH with this device's [authToken]. The state only
     * becomes [WsConnectionState.Connected] (which releases queued messages) once the relay
     * answers AUTH_OK; AUTH_ERROR closes the socket and reports the reason.
     */
    fun connect(url: String, user: UserProfileEntity, authToken: String) {
        val trimmed = url.trim()
        val ownerId = user.id
        val schemeError = when {
            trimmed.startsWith("wss://") -> null
            trimmed.startsWith("ws://") && allowCleartext -> null
            trimmed.startsWith("ws://") -> "Release builds only allow encrypted wss:// endpoints"
            else -> "WebSocket URL must start with ws:// or wss://"
        }
        if (schemeError != null) {
            _connectionState.value = WsConnectionState.Error(
                url = trimmed,
                message = schemeError
            )
            _wireEvents.tryEmit(
                WsWireEvent(
                    ownerUserId = ownerId,
                    direction = "SYSTEM",
                    frameType = "URL_ERROR",
                    payloadJson = "{\"url\":\"$trimmed\"}",
                    statusNote = schemeError
                )
            )
            return
        }

        disconnect(silent = true)
        currentUrl = trimmed
        currentOwnerId = ownerId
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
                    val authEnvelope = WsEnvelope(
                        type = "AUTH",
                        id = "auth_${System.currentTimeMillis()}",
                        senderId = user.id,
                        senderUsername = user.username,
                        senderDisplayName = user.displayName,
                        status = user.statusText,
                        timestamp = System.currentTimeMillis(),
                        authToken = authToken,
                    )
                    webSocket.send(serializeEnvelope(authEnvelope))
                    _wireEvents.tryEmit(
                        WsWireEvent(
                            ownerUserId = ownerId,
                            direction = "OUTBOUND",
                            frameType = "AUTH",
                            payloadJson = serializeEnvelope(EnvelopeRouting.redactForLog(authEnvelope)),
                            statusNote = "Sent AUTH as @${user.username}; waiting for relay"
                        )
                    )
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    try {
                        val parsed = envelopeAdapter.fromJson(text)
                        if (parsed != null && webSocket === activeSocket) {
                            when (parsed.type.uppercase()) {
                                "AUTH_OK" -> _connectionState.value = WsConnectionState.Connected(
                                    url = trimmed,
                                    connectedAtMs = System.currentTimeMillis()
                                )
                                "AUTH_ERROR" -> {
                                    _connectionState.value = WsConnectionState.Error(
                                        url = trimmed,
                                        message = parsed.body.ifBlank { "Relay rejected the sign-in (${parsed.status})" }
                                    )
                                    webSocket.close(1000, null)
                                }
                            }
                        }
                        if (parsed != null) {
                            val isChat = parsed.type.equals("CHAT_MESSAGE", ignoreCase = true)
                            if (isChat && !EnvelopeRouting.isAddressedTo(parsed, user.id, user.username)) {
                                // Not ours: drop it and keep no trace of its sender, recipient or text.
                                _wireEvents.tryEmit(
                                    WsWireEvent(
                                        ownerUserId = ownerId,
                                        direction = "SYSTEM",
                                        frameType = "DROPPED",
                                        payloadJson = "{}",
                                        statusNote = "Ignored a message addressed to another account"
                                    )
                                )
                                return
                            }
                            _incomingEnvelopes.tryEmit(parsed)
                            _wireEvents.tryEmit(
                                WsWireEvent(
                                    ownerUserId = ownerId,
                                    direction = "INBOUND",
                                    frameType = parsed.type,
                                    payloadJson = serializeEnvelope(EnvelopeRouting.redactForLog(parsed)),
                                    statusNote = "Received ${parsed.type} frame"
                                )
                            )
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to parse incoming WS frame", e)
                        _wireEvents.tryEmit(
                            WsWireEvent(
                                ownerUserId = ownerId,
                                direction = "INBOUND",
                                frameType = "RAW_TEXT",
                                payloadJson = "{\"length\":${text.length}}",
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
                            ownerUserId = ownerId,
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
                            ownerUserId = ownerId,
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
                    ownerUserId = currentOwnerId,
                    direction = "OUTBOUND",
                    frameType = envelope.type,
                    payloadJson = serializeEnvelope(EnvelopeRouting.redactForLog(envelope)),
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
        if (!silent && currentUrl.isNotBlank() && currentOwnerId.isNotBlank()) {
            _wireEvents.tryEmit(
                WsWireEvent(
                    ownerUserId = currentOwnerId,
                    direction = "SYSTEM",
                    frameType = "DISCONNECT",
                    payloadJson = "{\"url\":\"$currentUrl\"}",
                    statusNote = "Switched to local SQLite mode"
                )
            )
        }
        currentOwnerId = ""
    }

    private companion object {
        const val TAG = "WebSocketRelayClient"
    }
}
