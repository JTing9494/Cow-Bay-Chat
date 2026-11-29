package com.example.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "users",
    indices = [Index(value = ["username"], unique = true)]
)
data class UserProfileEntity(
    @PrimaryKey val id: String,
    val username: String,
    val displayName: String,
    val phoneNumber: String,
    val passwordHash: String,
    val passwordSalt: String,
    val bio: String = "Hey there! I am using CowBay Chat.",
    val statusText: String = "Available",
    val avatarColorIndex: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "conversations",
    indices = [Index(value = ["ownerUserId", "peerUserId"], unique = true)]
)
data class ConversationEntity(
    @PrimaryKey val id: String,
    val ownerUserId: String,
    val peerUserId: String,
    val peerUsername: String,
    val peerDisplayName: String,
    val peerPhone: String = "",
    val peerBio: String = "",
    val peerAvatarColorIndex: Int = 0,
    val lastMessagePreview: String = "",
    val lastMessageTimestamp: Long = System.currentTimeMillis(),
    val unreadCount: Int = 0,
    val isPinned: Boolean = false,
)

@Entity(
    tableName = "messages",
    indices = [Index(value = ["conversationId", "timestampMs"])]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val senderId: String,
    val recipientId: String,
    val body: String,
    val replyToBody: String? = null,
    val payloadJson: String,
    val deliveryStatus: String, // PENDING_LOCAL, SENT_WS, DELIVERED, READ
    val timestampMs: Long,
    val isOutgoing: Boolean,
)

@Entity(
    tableName = "ws_logs",
    indices = [Index(value = ["ownerUserId", "timestampMs"])]
)
data class WebSocketLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Local account the frame belongs to; each account only ever sees its own wire log. */
    @ColumnInfo(defaultValue = "") val ownerUserId: String,
    val direction: String, // OUTBOUND, INBOUND, SYSTEM
    val frameType: String,
    val payloadJson: String,
    val statusNote: String,
    val timestampMs: Long = System.currentTimeMillis(),
)
