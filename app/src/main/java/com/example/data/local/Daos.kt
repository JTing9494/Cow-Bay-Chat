package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface UserDao {
    @Query("SELECT * FROM users ORDER BY displayName COLLATE NOCASE ASC")
    fun observeAllUsers(): Flow<List<UserProfileEntity>>

    @Query("SELECT * FROM users WHERE id = :userId LIMIT 1")
    fun observeUserById(userId: String): Flow<UserProfileEntity?>

    @Query("SELECT * FROM users WHERE id = :userId LIMIT 1")
    suspend fun getUserById(userId: String): UserProfileEntity?

    @Query("SELECT * FROM users WHERE LOWER(username) = LOWER(:username) LIMIT 1")
    suspend fun getUserByUsername(username: String): UserProfileEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertUser(user: UserProfileEntity)

    @Query("UPDATE users SET passwordHash = :passwordHash, passwordSalt = :passwordSalt WHERE id = :userId")
    suspend fun updatePasswordHash(userId: String, passwordHash: String, passwordSalt: String)

    @Query(
        """
        UPDATE users 
        SET displayName = :displayName, phoneNumber = :phoneNumber, bio = :bio, 
            statusText = :statusText, avatarColorIndex = :avatarColorIndex, updatedAt = :updatedAt 
        WHERE id = :userId
        """
    )
    suspend fun updateProfile(
        userId: String,
        displayName: String,
        phoneNumber: String,
        bio: String,
        statusText: String,
        avatarColorIndex: Int,
        updatedAt: Long,
    )
}

@Dao
interface ConversationDao {
    @Query(
        """
        SELECT * FROM conversations 
        WHERE ownerUserId = :ownerUserId 
        ORDER BY isPinned DESC, lastMessageTimestamp DESC
        """
    )
    fun observeConversations(ownerUserId: String): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :conversationId LIMIT 1")
    fun observeConversation(conversationId: String): Flow<ConversationEntity?>

    @Query("SELECT * FROM conversations WHERE id = :conversationId LIMIT 1")
    suspend fun getConversationById(conversationId: String): ConversationEntity?

    @Query(
        """
        SELECT * FROM conversations 
        WHERE ownerUserId = :ownerUserId AND LOWER(peerUsername) = LOWER(:peerUsername) 
        LIMIT 1
        """
    )
    suspend fun getConversationByPeerUsername(ownerUserId: String, peerUsername: String): ConversationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConversation(conversation: ConversationEntity)

    @Query("UPDATE conversations SET unreadCount = 0 WHERE id = :conversationId")
    suspend fun markConversationRead(conversationId: String)

    @Query("UPDATE conversations SET isPinned = :isPinned WHERE id = :conversationId")
    suspend fun setPinned(conversationId: String, isPinned: Boolean)

    @Query("DELETE FROM conversations WHERE id = :conversationId")
    suspend fun deleteConversation(conversationId: String)
}

@Dao
interface MessageDao {
    @Query("SELECT * FROM messages WHERE conversationId = :conversationId ORDER BY timestampMs ASC")
    fun observeMessages(conversationId: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE senderId = :senderId AND deliveryStatus = 'PENDING_LOCAL' ORDER BY timestampMs ASC")
    suspend fun getPendingOutgoingMessages(senderId: String): List<MessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMessage(message: MessageEntity)

    @Query("UPDATE messages SET deliveryStatus = :status WHERE id = :messageId")
    suspend fun updateDeliveryStatus(messageId: String, status: String)

    /** Receipt update that only touches a message this account sent. Returns rows changed. */
    @Query(
        """
        UPDATE messages SET deliveryStatus = :status
        WHERE id = :messageId AND senderId = :senderId AND isOutgoing = 1
        """
    )
    suspend fun updateOwnOutgoingStatus(messageId: String, senderId: String, status: String): Int

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessagesForConversation(conversationId: String)

    @Query("DELETE FROM messages WHERE id = :messageId")
    suspend fun deleteMessage(messageId: String)
}

@Dao
interface WebSocketLogDao {
    @Query(
        """
        SELECT * FROM ws_logs WHERE ownerUserId = :ownerUserId
        ORDER BY timestampMs DESC, id DESC LIMIT 100
        """
    )
    fun observeRecentLogs(ownerUserId: String): Flow<List<WebSocketLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: WebSocketLogEntity)

    @Query("DELETE FROM ws_logs WHERE ownerUserId = :ownerUserId")
    suspend fun clearLogs(ownerUserId: String)
}
