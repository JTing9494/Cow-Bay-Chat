package com.example.data.network

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class WsEnvelope(
    // AUTH, AUTH_OK, AUTH_ERROR, CHAT_MESSAGE, ACK, QUEUED, DELIVERED, READ_RECEIPT, TYPING, ERROR
    val type: String,
    val id: String = "",
    val conversationId: String = "",
    val senderId: String = "",
    val senderUsername: String = "",
    val senderDisplayName: String = "",
    val recipientId: String = "",
    val recipientUsername: String = "",
    val body: String = "",
    val replyToBody: String? = null,
    val status: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    /** Per-device relay secret, sent only in AUTH. Never logged. */
    val authToken: String? = null,
)

sealed interface WsConnectionState {
    data object Disconnected : WsConnectionState
    data class Connecting(val url: String) : WsConnectionState
    data class Connected(val url: String, val connectedAtMs: Long) : WsConnectionState
    data class Error(val url: String, val message: String) : WsConnectionState
    /** The connection dropped unexpectedly; the next attempt starts in [retryInMs]. */
    data class Reconnecting(val url: String, val message: String, val retryInMs: Long) : WsConnectionState
}
