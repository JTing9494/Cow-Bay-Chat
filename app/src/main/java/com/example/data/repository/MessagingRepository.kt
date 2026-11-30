package com.example.data.repository

import androidx.room.withTransaction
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
import kotlinx.coroutines.CancellationException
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
                        flushReadReceipts(activeId)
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
        val cleanUsername = InputRules.normalizeUsername(username)
        val cleanName = displayName.trim()
        val cleanPhone = phone.trim()
        val cleanBio = bio.trim().ifBlank { "Hey there! I am using CowBay Chat." }

        val invalid = InputRules.displayNameError(displayName)
            ?: InputRules.usernameError(username)
            ?: InputRules.newPasswordError(password)
        if (invalid != null) return Result.failure(IllegalArgumentException(invalid))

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
            avatarColorIndex = Math.floorMod(cleanUsername.hashCode(), 8),
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        userDao.upsertUser(user)
        prefs.setActiveUserId(user.id)
        return Result.success(user)
    }

    suspend fun loginUser(username: String, password: String): Result<UserProfileEntity> {
        val cleanUsername = InputRules.normalizeUsername(username)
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
        InputRules.displayNameError(displayName)?.let { return Result.failure(IllegalArgumentException(it)) }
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
        val peerUsername = InputRules.normalizeUsername(peerUsernameRaw)
        InputRules.usernameError(peerUsernameRaw)?.let { return Result.failure(IllegalArgumentException(it)) }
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
        val colorIndex = registeredPeer?.avatarColorIndex ?: Math.floorMod(peerUsername.hashCode(), 8)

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

    /** Clears the unread badge and tells the sender which messages were read (F-07). */
    suspend fun markConversationRead(conversationId: String) {
        conversationDao.markConversationRead(conversationId)
        val conversation = conversationDao.getConversationById(conversationId) ?: return
        sendReadReceipts(conversation)
    }

    /**
     * Sends a read receipt for each incoming message in [conversation] not yet acknowledged.
     * A sender on this device is updated directly; a remote sender gets READ_RECEIPT via the
     * relay, and messages stay pending (and are retried on reconnect) if the relay is offline.
     */
    private suspend fun sendReadReceipts(conversation: ConversationEntity) {
        val awaiting = messageDao.getIncomingAwaitingReadReceipt(conversation.id)
        if (awaiting.isEmpty()) return
        val reader = userDao.getUserById(conversation.ownerUserId) ?: return
        val localSender = userDao.getUserByUsername(conversation.peerUsername)
        for (message in awaiting) {
            val acknowledged = if (localSender != null) {
                messageDao.updateOwnOutgoingStatus(message.id.removeSuffix("_rx"), localSender.id, "READ")
                true
            } else {
                wsClient.sendEnvelope(
                    WsEnvelope(
                        type = "READ_RECEIPT",
                        id = message.id,
                        senderId = reader.id,
                        senderUsername = reader.username,
                        recipientUsername = conversation.peerUsername,
                        status = "READ",
                    )
                )
            }
            if (acknowledged) messageDao.updateDeliveryStatus(message.id, "READ")
        }
    }

    private suspend fun flushReadReceipts(ownerUserId: String) {
        for (conversation in conversationDao.getReadConversations(ownerUserId)) {
            sendReadReceipts(conversation)
        }
    }

    suspend fun togglePinConversation(conversationId: String, isPinned: Boolean) {
        conversationDao.setPinned(conversationId, isPinned)
    }

    /** Deletes the chat and its messages together; the result tells the UI whether to confirm it (F-09). */
    suspend fun deleteConversation(conversationId: String): Result<Unit> = catchingFailures {
        db.withTransaction {
            messageDao.deleteMessagesForConversation(conversationId)
            conversationDao.deleteConversation(conversationId)
        }
    }

    suspend fun deleteMessage(messageId: String): Result<Unit> = catchingFailures {
        messageDao.deleteMessage(messageId)
    }

    suspend fun sendMessage(
        sender: UserProfileEntity,
        conversation: ConversationEntity,
        body: String,
        replyToBody: String? = null,
    ): Result<Unit> {
        InputRules.messageError(body)?.let { return Result.failure(IllegalArgumentException(it)) }
        return catchingFailures { storeAndSend(sender, conversation, body.trim(), replyToBody) }
    }

    private suspend fun storeAndSend(
        sender: UserProfileEntity,
        conversation: ConversationEntity,
        cleanBody: String,
        replyToBody: String?,
    ) {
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

        // A peer registered on this same device is delivered locally only. Its username on the
        // relay (if any) belongs to this device too, so relaying would just create a duplicate.
        val localPeer = userDao.getUserByUsername(conversation.peerUsername)

        // Store first, send second: an ACK can then never arrive for a row that does not exist yet.
        db.withTransaction {
            messageDao.insertMessage(
                MessageEntity(
                    id = messageId,
                    conversationId = conversation.id,
                    senderId = sender.id,
                    recipientId = conversation.peerUserId,
                    body = cleanBody,
                    replyToBody = replyToBody,
                    payloadJson = payloadJson,
                    deliveryStatus = if (localPeer != null) "DELIVERED" else "PENDING_LOCAL",
                    timestampMs = now,
                    isOutgoing = true,
                )
            )
            conversationDao.upsertConversation(
                conversation.copy(
                    lastMessagePreview = cleanBody,
                    lastMessageTimestamp = now,
                    unreadCount = 0,
                )
            )
            if (localPeer != null) {
                deliverToLocalPeer(sender, localPeer, messageId, cleanBody, replyToBody, payloadJson, now)
            }
        }

        if (localPeer == null && wsClient.sendEnvelope(envelope)) {
            // Forward-only update: if the relay's ACK already marked it DELIVERED, this is a no-op.
            messageDao.updateOwnOutgoingStatus(messageId, sender.id, "SENT_WS")
        }
    }

    private suspend fun deliverToLocalPeer(
        sender: UserProfileEntity,
        localPeer: UserProfileEntity,
        messageId: String,
        body: String,
        replyToBody: String?,
        payloadJson: String,
        now: Long,
    ) {
        val peerConvId = "${localPeer.id}__${sender.id}"
        val inserted = messageDao.insertMessageIfAbsent(
            MessageEntity(
                id = "${messageId}_rx",
                conversationId = peerConvId,
                senderId = sender.id,
                recipientId = localPeer.id,
                body = body,
                replyToBody = replyToBody,
                payloadJson = payloadJson,
                deliveryStatus = "DELIVERED",
                timestampMs = now,
                isOutgoing = false,
            )
        )
        if (inserted == -1L) return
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
            lastMessagePreview = body,
            lastMessageTimestamp = now,
            unreadCount = (existingPeerConv?.unreadCount ?: 0) + 1,
        )
        conversationDao.upsertConversation(peerConv)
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
                messageDao.updateOwnOutgoingStatus(msg.id, senderId, "SENT_WS")
            }
        }
    }

    /** Like runCatching, but never swallows coroutine cancellation. */
    private inline fun <T> catchingFailures(block: () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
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
                val msgId = envelope.id.ifBlank { "ws_${UUID.randomUUID().toString().take(12)}" }
                // One transaction: a redelivered id changes nothing, a new one adds exactly one
                // message and one unread (F-07). IGNORE also stops a frame overwriting a stored message.
                db.withTransaction {
                    // Reuse the chat opened by username (peer_<name>) so a remote reply lands in it.
                    val existingConv = conversationDao.getConversationByPeerUsername(activeUser.id, peerUsername)
                    val peerId = existingConv?.peerUserId
                        ?: envelope.senderId.ifBlank { EnvelopeRouting.remotePeerId(peerUsername) }
                    val convId = existingConv?.id ?: "${activeUser.id}__$peerId"
                    val inserted = messageDao.insertMessageIfAbsent(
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
                    if (inserted == -1L) return@withTransaction
                    val conv = (existingConv ?: ConversationEntity(
                        id = convId,
                        ownerUserId = activeUser.id,
                        peerUserId = peerId,
                        peerUsername = peerUsername,
                        peerDisplayName = envelope.senderDisplayName.ifBlank { peerUsername },
                        peerAvatarColorIndex = Math.floorMod(peerUsername.hashCode(), 8),
                    )).copy(
                        lastMessagePreview = envelope.body,
                        lastMessageTimestamp = envelope.timestamp,
                        unreadCount = (existingConv?.unreadCount ?: 0) + 1,
                    )
                    conversationDao.upsertConversation(conv)
                }
            }
        }
    }
}
