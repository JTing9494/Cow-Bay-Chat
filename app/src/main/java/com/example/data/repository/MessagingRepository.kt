package com.example.data.repository

import com.example.data.local.AppDatabase
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.SessionPreferences
import com.example.data.local.UserProfileEntity
import com.example.data.local.WebSocketLogEntity
import com.example.data.network.EnvelopeRouting
import com.example.data.network.WsConnectionState
import com.example.data.network.WsEnvelope
import com.example.data.network.WebSocketRelayClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.abs

class MessagingRepository(
    private val db: AppDatabase,
    private val prefs: SessionPreferences,
    private val wsClient: WebSocketRelayClient,
) {
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val userDao = db.userDao()
    private val conversationDao = db.conversationDao()
    private val messageDao = db.messageDao()
    private val wsLogDao = db.webSocketLogDao()

    val activeUserIdFlow: Flow<String?> = prefs.activeUserIdFlow
    val wsServerUrlFlow: Flow<String> = prefs.wsServerUrlFlow
    val darkModeFlow: Flow<Boolean?> = prefs.darkModeFlow
    val wsConnectionState: StateFlow<WsConnectionState> = wsClient.connectionState

    init {
        repoScope.launch {
            wsClient.wireEvents.collect { event ->
                if (event.ownerUserId.isBlank()) return@collect
                wsLogDao.insertLog(
                    WebSocketLogEntity(
                        ownerUserId = event.ownerUserId,
                        direction = event.direction,
                        frameType = event.frameType,
                        payloadJson = event.payloadJson,
                        statusNote = event.statusNote,
                        timestampMs = System.currentTimeMillis(),
                    )
                )
            }
        }

        repoScope.launch {
            wsClient.incomingEnvelopes.collect { envelope ->
                handleIncomingEnvelope(envelope)
            }
        }

        repoScope.launch {
            wsClient.connectionState.collect { state ->
                if (state is WsConnectionState.Connected) {
                    val activeId = prefs.activeUserIdFlow.firstOrNull()
                    if (!activeId.isNullOrBlank()) {
                        flushPendingMessages(activeId)
                    }
                }
            }
        }
    }

    fun observeAllLocalUsers(): Flow<List<UserProfileEntity>> = userDao.observeAllUsers()

    fun observeUser(userId: String): Flow<UserProfileEntity?> = userDao.observeUserById(userId)

    fun observeConversations(ownerUserId: String): Flow<List<ConversationEntity>> =
        conversationDao.observeConversations(ownerUserId)

    fun observeConversation(conversationId: String): Flow<ConversationEntity?> =
        conversationDao.observeConversation(conversationId)

    fun observeMessages(conversationId: String): Flow<List<MessageEntity>> =
        messageDao.observeMessages(conversationId)

    /** Wire log of the signed-in account only; other local accounts' frames are never exposed. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeWsLogs(): Flow<List<WebSocketLogEntity>> =
        prefs.activeUserIdFlow.flatMapLatest { userId ->
            if (userId.isNullOrBlank()) flowOf(emptyList()) else wsLogDao.observeRecentLogs(userId)
        }

    suspend fun registerUser(
        displayName: String,
        username: String,
        phone: String,
        password: String,
        bio: String,
    ): Result<UserProfileEntity> {
        val cleanUsername = username.trim().removePrefix("@").lowercase()
        val cleanName = displayName.trim()
        val cleanPhone = phone.trim()
        val cleanBio = bio.trim().ifBlank { "Hey there! I am using CowBay Chat." }

        if (cleanName.length < 2) {
            return Result.failure(IllegalArgumentException("Display name must be at least 2 characters."))
        }
        if (!cleanUsername.matches(Regex("^[a-z0-9_]{3,24}$"))) {
            return Result.failure(
                IllegalArgumentException("Username must be 3–24 lowercase letters, numbers, or underscores.")
            )
        }
        if (password.length < 4) {
            return Result.failure(IllegalArgumentException("Password must be at least 4 characters."))
        }

        val existing = userDao.getUserByUsername(cleanUsername)
        if (existing != null) {
            return Result.failure(IllegalArgumentException("Username @$cleanUsername is already registered in SQLite."))
        }

        val salt = SecurityUtils.generateSaltHex()
        val hash = withContext(Dispatchers.Default) { SecurityUtils.hashPassword(password, salt) }
        val user = UserProfileEntity(
            id = "usr_${UUID.randomUUID().toString().take(12)}",
            username = cleanUsername,
            displayName = cleanName,
            phoneNumber = cleanPhone.ifBlank { "@$cleanUsername" },
            passwordHash = hash,
            passwordSalt = salt,
            bio = cleanBio,
            statusText = "Available",
            avatarColorIndex = abs(cleanUsername.hashCode()) % 8,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        userDao.upsertUser(user)
        prefs.setActiveUserId(user.id)
        return Result.success(user)
    }

    suspend fun loginUser(username: String, password: String): Result<UserProfileEntity> {
        val cleanUsername = username.trim().removePrefix("@").lowercase()
        if (cleanUsername.isBlank() || password.isBlank()) {
            return Result.failure(IllegalArgumentException("Enter both username and password."))
        }
        val user = userDao.getUserByUsername(cleanUsername)
            ?: return Result.failure(IllegalArgumentException("No local SQLite account found for @$cleanUsername."))
        val verified = withContext(Dispatchers.Default) {
            SecurityUtils.verifyPassword(password, user.passwordSalt, user.passwordHash)
        }
        if (!verified) {
            return Result.failure(IllegalArgumentException("Incorrect password for @$cleanUsername."))
        }
        val current = if (SecurityUtils.needsRehash(user.passwordHash)) {
            // Upgrade v1 SHA-256 (or an older work factor) now that we hold the plaintext.
            val newSalt = SecurityUtils.generateSaltHex()
            val newHash = withContext(Dispatchers.Default) { SecurityUtils.hashPassword(password, newSalt) }
            userDao.updatePasswordHash(user.id, newHash, newSalt)
            user.copy(passwordHash = newHash, passwordSalt = newSalt)
        } else {
            user
        }
        prefs.setActiveUserId(current.id)
        return Result.success(current)
    }

    suspend fun logout() {
        wsClient.disconnect()
        prefs.setActiveUserId(null)
    }

    suspend fun updateProfile(
        userId: String,
        displayName: String,
        phoneNumber: String,
        bio: String,
        statusText: String,
        avatarColorIndex: Int,
    ): Result<Unit> {
        val cleanName = displayName.trim()
        if (cleanName.length < 2) {
            return Result.failure(IllegalArgumentException("Display name must be at least 2 characters."))
        }
        userDao.updateProfile(
            userId = userId,
            displayName = cleanName,
            phoneNumber = phoneNumber.trim(),
            bio = bio.trim(),
            statusText = statusText.trim().ifBlank { "Available" },
            avatarColorIndex = avatarColorIndex,
            updatedAt = System.currentTimeMillis(),
        )
        return Result.success(Unit)
    }

    suspend fun startOrOpenConversation(
        ownerUser: UserProfileEntity,
        peerUsernameRaw: String,
        peerDisplayNameRaw: String,
        peerPhoneRaw: String = "",
    ): Result<String> {
        val peerUsername = peerUsernameRaw.trim().removePrefix("@").lowercase()
        if (!peerUsername.matches(Regex("^[a-z0-9_]{3,24}$"))) {
            return Result.failure(
                IllegalArgumentException("Peer username must be 3–24 lowercase letters, numbers, or underscores.")
            )
        }
        if (peerUsername == ownerUser.username.lowercase()) {
            return Result.failure(IllegalArgumentException("You cannot start a chat with yourself."))
        }

        val existing = conversationDao.getConversationByPeerUsername(ownerUser.id, peerUsername)
        if (existing != null) {
            return Result.success(existing.id)
        }

        val registeredPeer = userDao.getUserByUsername(peerUsername)
        val peerId = registeredPeer?.id ?: EnvelopeRouting.remotePeerId(peerUsername)
        val peerName = registeredPeer?.displayName
            ?: peerDisplayNameRaw.trim().ifBlank { peerUsername.replaceFirstChar { it.uppercase() } }
        val peerPhone = registeredPeer?.phoneNumber ?: peerPhoneRaw.trim()
        val peerBio = registeredPeer?.bio ?: "CowBay Chat Contact"
        val colorIndex = registeredPeer?.avatarColorIndex ?: (abs(peerUsername.hashCode()) % 8)

        val conversationId = "${ownerUser.id}__$peerId"
        val conversation = ConversationEntity(
            id = conversationId,
            ownerUserId = ownerUser.id,
            peerUserId = peerId,
            peerUsername = peerUsername,
            peerDisplayName = peerName,
            peerPhone = peerPhone,
            peerBio = peerBio,
            peerAvatarColorIndex = colorIndex,
            lastMessagePreview = "",
            lastMessageTimestamp = System.currentTimeMillis(),
            unreadCount = 0,
            isPinned = false,
        )
        conversationDao.upsertConversation(conversation)
        return Result.success(conversationId)
    }

    suspend fun markConversationRead(conversationId: String) {
        conversationDao.markConversationRead(conversationId)
    }

    suspend fun togglePinConversation(conversationId: String, isPinned: Boolean) {
        conversationDao.setPinned(conversationId, isPinned)
    }

    suspend fun deleteConversation(conversationId: String) {
        messageDao.deleteMessagesForConversation(conversationId)
        conversationDao.deleteConversation(conversationId)
    }

    suspend fun deleteMessage(messageId: String) {
        messageDao.deleteMessage(messageId)
    }

    suspend fun sendMessage(
        sender: UserProfileEntity,
        conversation: ConversationEntity,
        body: String,
        replyToBody: String? = null,
    ): Result<Unit> {
        val cleanBody = body.trim()
        if (cleanBody.isEmpty()) return Result.success(Unit)

        val now = System.currentTimeMillis()
        val messageId = "msg_${UUID.randomUUID().toString().take(12)}"
        val envelope = WsEnvelope(
            type = "CHAT_MESSAGE",
            id = messageId,
            conversationId = conversation.id,
            senderId = sender.id,
            senderUsername = sender.username,
            senderDisplayName = sender.displayName,
            recipientId = conversation.peerUserId,
            recipientUsername = conversation.peerUsername,
            body = cleanBody,
            replyToBody = replyToBody,
            status = "SENT",
            timestamp = now,
        )
        val payloadJson = wsClient.serializeEnvelope(envelope)
        val sentViaWs = wsClient.sendEnvelope(envelope)

        // Check if peer is also a registered local SQLite profile on this device for seamless local multi-account testing
        val localPeer = userDao.getUserByUsername(conversation.peerUsername)
        val status = when {
            sentViaWs -> "SENT_WS"
            localPeer != null -> "DELIVERED"
            else -> "PENDING_LOCAL"
        }

        val outgoingMessage = MessageEntity(
            id = messageId,
            conversationId = conversation.id,
            senderId = sender.id,
            recipientId = conversation.peerUserId,
            body = cleanBody,
            replyToBody = replyToBody,
            payloadJson = payloadJson,
            deliveryStatus = status,
            timestampMs = now,
            isOutgoing = true,
        )
        messageDao.insertMessage(outgoingMessage)
        conversationDao.upsertConversation(
            conversation.copy(
                lastMessagePreview = cleanBody,
                lastMessageTimestamp = now,
                unreadCount = 0,
            )
        )

        if (localPeer != null) {
            val peerConvId = "${localPeer.id}__${sender.id}"
            val existingPeerConv = conversationDao.getConversationById(peerConvId)
            val peerConv = (existingPeerConv ?: ConversationEntity(
                id = peerConvId,
                ownerUserId = localPeer.id,
                peerUserId = sender.id,
                peerUsername = sender.username,
                peerDisplayName = sender.displayName,
                peerPhone = sender.phoneNumber,
                peerBio = sender.bio,
                peerAvatarColorIndex = sender.avatarColorIndex,
            )).copy(
                lastMessagePreview = cleanBody,
                lastMessageTimestamp = now,
                unreadCount = (existingPeerConv?.unreadCount ?: 0) + 1,
            )
            conversationDao.upsertConversation(peerConv)
            messageDao.insertMessage(
                MessageEntity(
                    id = "${messageId}_rx",
                    conversationId = peerConvId,
                    senderId = sender.id,
                    recipientId = localPeer.id,
                    body = cleanBody,
                    replyToBody = replyToBody,
                    payloadJson = payloadJson,
                    deliveryStatus = "DELIVERED",
                    timestampMs = now,
                    isOutgoing = false,
                )
            )
        }

        return Result.success(Unit)
    }

    suspend fun connectWebSocket(url: String, user: UserProfileEntity) {
        prefs.setWsServerUrl(url)
        wsClient.connect(url, user, prefs.getOrCreateRelayToken(user.id))
    }

    fun disconnectWebSocket() {
        wsClient.disconnect()
    }

    suspend fun clearWsLogs() {
        val userId = prefs.activeUserIdFlow.firstOrNull()
        if (!userId.isNullOrBlank()) wsLogDao.clearLogs(userId)
    }

    suspend fun setDarkMode(enabled: Boolean?) {
        prefs.setDarkMode(enabled)
    }

    private suspend fun flushPendingMessages(senderId: String) {
        val sender = userDao.getUserById(senderId) ?: return
        val pending = messageDao.getPendingOutgoingMessages(senderId)
        for (msg in pending) {
            val conv = conversationDao.getConversationById(msg.conversationId) ?: continue
            val envelope = WsEnvelope(
                type = "CHAT_MESSAGE",
                id = msg.id,
                conversationId = msg.conversationId,
                senderId = msg.senderId,
                senderUsername = sender.username,
                senderDisplayName = sender.displayName,
                recipientId = msg.recipientId,
                recipientUsername = conv.peerUsername,
                body = msg.body,
                replyToBody = msg.replyToBody,
                status = "SYNC_RETRY",
                timestamp = msg.timestampMs,
            )
            if (wsClient.sendEnvelope(envelope)) {
                messageDao.updateDeliveryStatus(msg.id, "SENT_WS")
            }
        }
    }

    // Internal so tests can feed frames without a live socket.
    internal suspend fun handleIncomingEnvelope(envelope: WsEnvelope) {
        val activeUserId = prefs.activeUserIdFlow.firstOrNull() ?: return
        val activeUser = userDao.getUserById(activeUserId) ?: return

        when (envelope.type.uppercase()) {
            "ACK", "DELIVERED", "READ_RECEIPT" -> {
                if (envelope.id.isNotBlank()) {
                    val newStatus = if (envelope.type.uppercase() == "READ_RECEIPT") "READ" else "DELIVERED"
                    // Only receipts for messages this account sent may change a status.
                    messageDao.updateOwnOutgoingStatus(envelope.id, activeUser.id, newStatus)
                }
            }
            "CHAT_MESSAGE" -> {
                if (envelope.senderId == activeUser.id) return
                // Second check before anything reaches Room: the relay may broadcast frames.
                if (!EnvelopeRouting.isAddressedTo(envelope, activeUser.id, activeUser.username)) return
                val peerUsername = envelope.senderUsername.trim().removePrefix("@").lowercase()
                if (peerUsername.isBlank() || peerUsername == activeUser.username.lowercase()) return
                // Reuse the chat opened by username (peer_<name>) so a remote reply lands in it.
                val existingConv = conversationDao.getConversationByPeerUsername(activeUser.id, peerUsername)
                val peerId = existingConv?.peerUserId
                    ?: envelope.senderId.ifBlank { EnvelopeRouting.remotePeerId(peerUsername) }
                val convId = existingConv?.id ?: "${activeUser.id}__$peerId"
                val conv = (existingConv ?: ConversationEntity(
                    id = convId,
                    ownerUserId = activeUser.id,
                    peerUserId = peerId,
                    peerUsername = peerUsername,
                    peerDisplayName = envelope.senderDisplayName.ifBlank { peerUsername },
                    peerAvatarColorIndex = abs(peerUsername.hashCode()) % 8,
                )).copy(
                    lastMessagePreview = envelope.body,
                    lastMessageTimestamp = envelope.timestamp,
                    unreadCount = (existingConv?.unreadCount ?: 0) + 1,
                )
                conversationDao.upsertConversation(conv)
                val msgId = envelope.id.ifBlank { "ws_${UUID.randomUUID().toString().take(12)}" }
                messageDao.insertMessage(
                    MessageEntity(
                        id = msgId,
                        conversationId = convId,
                        senderId = peerId,
                        recipientId = activeUser.id,
                        body = envelope.body,
                        replyToBody = envelope.replyToBody,
                        payloadJson = wsClient.serializeEnvelope(envelope),
                        deliveryStatus = "DELIVERED",
                        timestampMs = envelope.timestamp,
                        isOutgoing = false,
                    )
                )
            }
        }
    }
}
