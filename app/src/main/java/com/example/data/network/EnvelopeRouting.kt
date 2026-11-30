package com.example.data.network

/**
 * Recipient checks for relayed envelopes. The relay may broadcast frames, so the client must
 * never trust that a CHAT_MESSAGE it receives is meant for the signed-in account.
 */
object EnvelopeRouting {

    /** Placeholder id used for peers that are not registered on this device. */
    fun remotePeerId(username: String): String = "peer_${username.lowercase()}"

    /**
     * True only when the envelope names [userId]/[username] as its recipient. A remote sender
     * may only know us as `peer_<username>`, so that alias is accepted for the id. Any recipient
     * field that is present must match; an envelope with no recipient at all is rejected.
     */
    fun isAddressedTo(envelope: WsEnvelope, userId: String, username: String): Boolean {
        val recipientId = envelope.recipientId.trim()
        val recipientUsername = envelope.recipientUsername.trim().removePrefix("@")
        if (recipientId.isEmpty() && recipientUsername.isEmpty()) return false

        val idMatches = recipientId.isEmpty() ||
            recipientId == userId ||
            recipientId.equals(remotePeerId(username), ignoreCase = true)
        val usernameMatches = recipientUsername.isEmpty() ||
            recipientUsername.equals(username, ignoreCase = true)
        return idMatches && usernameMatches
    }

    /**
     * Copy of [envelope] that is safe to keep in the wire log: message text is replaced by its
     * length and the relay token is masked, so the log never stores content or credentials.
     */
    fun redactForLog(envelope: WsEnvelope): WsEnvelope = envelope.copy(
        body = if (envelope.body.isEmpty()) "" else "[redacted ${envelope.body.length} chars]",
        replyToBody = envelope.replyToBody?.let { "[redacted ${it.length} chars]" },
        authToken = envelope.authToken?.let { "[redacted]" },
    )
}
