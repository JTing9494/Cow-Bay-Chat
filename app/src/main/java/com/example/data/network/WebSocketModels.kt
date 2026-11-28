package com.example.data.network

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class WsEnvelope(
    val type: String, // AUTH, CHAT_MESSAGE, ACK, READ_RECEIPT, TYPING, PROFILE_SYNC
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
)

sealed interface WsConnectionState {
    data object Disconnected : WsConnectionState
    data class Connecting(val url: String) : WsConnectionState
    data class Connected(val url: String, val connectedAtMs: Long) : WsConnectionState
    data class Error(val url: String, val message: String) : WsConnectionState
}
