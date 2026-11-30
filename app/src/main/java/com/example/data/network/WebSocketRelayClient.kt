package com.example.data.network

import android.util.Log
import com.example.BuildConfig
import com.example.data.local.UserProfileEntity
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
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

/**
 * One relay connection at a time, owned by one local account.
 *
 * Every socket gets a generation number when it is opened. Callbacks from a socket whose
 * generation is no longer current (it was replaced or disconnected) are ignored, so a late
 * onClosing/onFailure from an old socket can never clear or overwrite the new one (F-05).
 * Unexpected drops reconnect with [ReconnectPolicy] backoff until AUTH_OK, an AUTH rejection,
 * or an explicit [disconnect] (F-04).
 */
class WebSocketRelayClient(
    private val moshi: Moshi = Moshi.Builder().build(),
    /** Plain ws:// is only allowed in debug builds; release builds require wss://. */
    private val allowCleartext: Boolean = BuildConfig.DEBUG,
    private val reconnectPolicy: ReconnectPolicy = ReconnectPolicy(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val client: OkHttpClient = OkHttpClient.Builder()
        .pingInterval(25, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build(),
) {
    private data class Session(val url: String, val user: UserProfileEntity, val authToken: String)

    private val envelopeAdapter = moshi.adapter(WsEnvelope::class.java)
    private val mapAdapter: JsonAdapter<Map<String, Any?>> = moshi.adapter(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    )

    private val _connectionState = MutableStateFlow<WsConnectionState>(WsConnectionState.Disconnected)
    val connectionState: StateFlow<WsConnectionState> = _connectionState.asStateFlow()

    // Unlimited channels: frames are never dropped when the consumer falls behind (F-06).
    private val incomingChannel = Channel<WsEnvelope>(Channel.UNLIMITED)
    val incomingEnvelopes: Flow<WsEnvelope> = incomingChannel.receiveAsFlow()

    private val wireChannel = Channel<WsWireEvent>(Channel.UNLIMITED)
    val wireEvents: Flow<WsWireEvent> = wireChannel.receiveAsFlow()

    private val lock = Any()

    // All fields below are guarded by [lock].
    private var generation = 0
    private var session: Session? = null
    private var activeSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var reconnectAllowed = false

    fun serializeEnvelope(envelope: WsEnvelope): String = envelopeAdapter.toJson(envelope)

    /** Builds a JSON object for the wire log with Moshi, so quotes and backslashes stay valid. */
    private fun jsonOf(vararg pairs: Pair<String, Any?>): String = mapAdapter.toJson(linkedMapOf(*pairs))

    private fun emitWire(ownerId: String, direction: String, frameType: String, payloadJson: String, note: String) {
        if (ownerId.isBlank()) return
        wireChannel.trySend(WsWireEvent(ownerId, direction, frameType, payloadJson, note))
    }

    /**
     * Opens the relay socket and sends AUTH with this device's [authToken]. The state only
     * becomes [WsConnectionState.Connected] (which releases queued messages) once the relay
     * answers AUTH_OK; AUTH_ERROR closes the socket and reports the reason.
     */
    fun connect(url: String, user: UserProfileEntity, authToken: String) {
        val trimmed = url.trim()
        val schemeError = when {
            trimmed.startsWith("wss://") -> null
            trimmed.startsWith("ws://") && allowCleartext -> null
            trimmed.startsWith("ws://") -> "Release builds only allow encrypted wss:// endpoints"
            else -> "WebSocket URL must start with ws:// or wss://"
        }
        if (schemeError != null) {
            _connectionState.value = WsConnectionState.Error(url = trimmed, message = schemeError)
            emitWire(user.id, "SYSTEM", "URL_ERROR", jsonOf("url" to trimmed), schemeError)
            return
        }
        val request = try {
            Request.Builder().url(trimmed).build()
        } catch (e: Exception) {
            _connectionState.value = WsConnectionState.Error(
                url = trimmed,
                message = e.localizedMessage ?: "Invalid WebSocket endpoint"
            )
            return
        }

        synchronized(lock) {
            closeCurrentLocked()
            session = Session(trimmed, user, authToken)
            reconnectAttempt = 0
            reconnectAllowed = true
            openLocked(request)
        }
    }

    /** Ends the session on purpose: no reconnect until [connect] is called again. */
    fun disconnect(silent: Boolean = false) {
        val ended = synchronized(lock) {
            val previous = session
            closeCurrentLocked()
            session = null
            reconnectAllowed = false
            previous
        }
        _connectionState.value = WsConnectionState.Disconnected
        if (!silent && ended != null) {
            emitWire(ended.user.id, "SYSTEM", "DISCONNECT", jsonOf("url" to ended.url), "Switched to local SQLite mode")
        }
    }

    fun sendEnvelope(envelope: WsEnvelope): Boolean {
        val (socket, current) = synchronized(lock) { activeSocket to session }
        if (socket == null || current == null) return false
        if (_connectionState.value !is WsConnectionState.Connected) return false
        val sent = socket.send(serializeEnvelope(envelope))
        if (sent) {
            emitWire(
                current.user.id,
                "OUTBOUND",
                envelope.type,
                serializeEnvelope(EnvelopeRouting.redactForLog(envelope)),
                "Transmitted to ${current.url}"
            )
        }
        return sent
    }

    /** Invalidates the current socket and any scheduled reconnect. Caller holds [lock]. */
    private fun closeCurrentLocked() {
        generation++
        reconnectJob?.cancel()
        reconnectJob = null
        activeSocket?.close(1000, "Client disconnected")
        activeSocket = null
    }

    /** Opens a socket for the current [session] under a fresh generation. Caller holds [lock]. */
    private fun openLocked(request: Request) {
        val current = session ?: return
        val socketGeneration = ++generation
        _connectionState.value = WsConnectionState.Connecting(current.url)
        activeSocket = client.newWebSocket(request, Listener(socketGeneration, current))
    }

    private fun isCurrent(socketGeneration: Int) = synchronized(lock) { socketGeneration == generation }

    /** The current socket dropped without us asking: report it and maybe schedule a retry. */
    private fun handleDrop(socketGeneration: Int, current: Session, closeCode: Int?, reason: String) {
        var authRejected = false
        val retryInMs: Long? = synchronized(lock) {
            if (socketGeneration != generation) return
            activeSocket = null
            authRejected = !reconnectAllowed
            if (!reconnectAllowed || !ReconnectPolicy.shouldReconnect(closeCode)) {
                null
            } else {
                val wait = reconnectPolicy.delayMs(reconnectAttempt++)
                val scheduledGeneration = generation
                reconnectJob = scope.launch {
                    delay(wait)
                    synchronized(lock) {
                        // Skip if connect()/disconnect() happened while we were waiting.
                        if (scheduledGeneration == generation && session == current) {
                            openLocked(Request.Builder().url(current.url).build())
                        }
                    }
                }
                wait
            }
        }
        // Keep the relay's own AUTH_ERROR message rather than the bare close code that follows it.
        if (authRejected && _connectionState.value is WsConnectionState.Error) return
        _connectionState.value = if (retryInMs != null) {
            WsConnectionState.Reconnecting(
                current.url,
                "$reason — retrying in ${(retryInMs + 999) / 1000}s",
                retryInMs
            )
        } else if (closeCode == 1000) {
            WsConnectionState.Disconnected
        } else {
            WsConnectionState.Error(current.url, reason)
        }
    }

    private inner class Listener(
        private val socketGeneration: Int,
        private val current: Session,
    ) : WebSocketListener() {
        private val ownerId = current.user.id

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (!isCurrent(socketGeneration)) {
                webSocket.close(1000, "Superseded")
                return
            }
            val authEnvelope = WsEnvelope(
                type = "AUTH",
                id = "auth_${System.currentTimeMillis()}",
                senderId = current.user.id,
                senderUsername = current.user.username,
                senderDisplayName = current.user.displayName,
                status = current.user.statusText,
                timestamp = System.currentTimeMillis(),
                authToken = current.authToken,
            )
            webSocket.send(serializeEnvelope(authEnvelope))
            emitWire(
                ownerId,
                "OUTBOUND",
                "AUTH",
                serializeEnvelope(EnvelopeRouting.redactForLog(authEnvelope)),
                "Sent AUTH as @${current.user.username}; waiting for relay"
            )
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (!isCurrent(socketGeneration)) return
            val parsed = try {
                envelopeAdapter.fromJson(text)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to parse incoming WS frame", e)
                null
            }
            if (parsed == null) {
                emitWire(ownerId, "INBOUND", "RAW_TEXT", jsonOf("length" to text.length), "Non-envelope payload")
                return
            }

            when (parsed.type.uppercase()) {
                "AUTH_OK" -> {
                    synchronized(lock) { if (socketGeneration == generation) reconnectAttempt = 0 }
                    _connectionState.value = WsConnectionState.Connected(
                        url = current.url,
                        connectedAtMs = System.currentTimeMillis()
                    )
                }
                "AUTH_ERROR" -> {
                    // The relay will not accept this device for this username; retrying cannot help.
                    synchronized(lock) { if (socketGeneration == generation) reconnectAllowed = false }
                    _connectionState.value = WsConnectionState.Error(
                        url = current.url,
                        message = parsed.body.ifBlank { "Relay rejected the sign-in (${parsed.status})" }
                    )
                    webSocket.close(1000, null)
                }
            }

            val isChat = parsed.type.equals("CHAT_MESSAGE", ignoreCase = true)
            if (isChat && !EnvelopeRouting.isAddressedTo(parsed, current.user.id, current.user.username)) {
                // Not ours: drop it and keep no trace of its sender, recipient or text.
                emitWire(ownerId, "SYSTEM", "DROPPED", "{}", "Ignored a message addressed to another account")
                return
            }
            incomingChannel.trySend(parsed)
            emitWire(
                ownerId,
                "INBOUND",
                parsed.type,
                serializeEnvelope(EnvelopeRouting.redactForLog(parsed)),
                "Received ${parsed.type} frame"
            )
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            if (!isCurrent(socketGeneration)) return
            emitWire(ownerId, "SYSTEM", "CLOSE", jsonOf("code" to code, "reason" to reason), "Connection closing ($code)")
            handleDrop(socketGeneration, current, code, "Relay closed the connection ($code)")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (!isCurrent(socketGeneration)) return
            val msg = t.localizedMessage ?: "Connection failed"
            emitWire(ownerId, "SYSTEM", "ERROR", jsonOf("error" to msg), "Socket error — messages queued in SQLite")
            handleDrop(socketGeneration, current, null, msg)
        }
    }

    private companion object {
        const val TAG = "WebSocketRelayClient"
    }
}
