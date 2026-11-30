package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.MessageEntity
import com.example.data.local.SessionPreferences
import com.example.data.local.UserProfileEntity
import com.example.data.network.WebSocketRelayClient
import com.example.data.network.WsEnvelope
import com.example.data.repository.MessagingRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** F-07: duplicate frames, receipt ordering and read receipts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DeliveryReliabilityTest {

    private lateinit var db: AppDatabase
    private lateinit var prefs: SessionPreferences
    private lateinit var repository: MessagingRepository

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        prefs = SessionPreferences(context)
        repository = MessagingRepository(db, prefs, WebSocketRelayClient(allowCleartext = true))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun insertUser(id: String, username: String): UserProfileEntity {
        val user = UserProfileEntity(id, username, username.replaceFirstChar { it.uppercase() }, "@$username", "h", "s")
        db.userDao().upsertUser(user)
        return user
    }

    private fun fromRemoteAlice(id: String) = WsEnvelope(
        type = "CHAT_MESSAGE",
        id = id,
        senderId = "acct_alice",
        senderUsername = "alice",
        recipientUsername = "bob",
        body = "hello",
        timestamp = 1_000L,
    )

    @Test
    fun `the same message delivered twice is stored once with one unread`() = runTest {
        insertUser("usr_bob", "bob")
        prefs.setActiveUserId("usr_bob")

        repository.handleIncomingEnvelope(fromRemoteAlice("msg_dup"))
        repository.handleIncomingEnvelope(fromRemoteAlice("msg_dup"))

        val conv = db.conversationDao().observeConversations("usr_bob").first().single()
        assertEquals(1, conv.unreadCount)
        assertEquals(1, repository.observeMessages(conv.id).first().size)
    }

    @Test
    fun `an incoming frame cannot overwrite an existing message`() = runTest {
        insertUser("usr_bob", "bob")
        prefs.setActiveUserId("usr_bob")
        repository.handleIncomingEnvelope(fromRemoteAlice("msg_keep"))

        repository.handleIncomingEnvelope(fromRemoteAlice("msg_keep").copy(body = "tampered"))

        val conv = db.conversationDao().observeConversations("usr_bob").first().single()
        assertEquals(listOf("hello"), repository.observeMessages(conv.id).first().map { it.body })
    }

    @Test
    fun `a late DELIVERED receipt does not downgrade READ`() = runTest {
        insertUser("usr_bob", "bob")
        db.messageDao().insertMessage(
            MessageEntity(
                id = "msg_out",
                conversationId = "usr_bob__peer_alice",
                senderId = "usr_bob",
                recipientId = "peer_alice",
                body = "hi",
                payloadJson = "{}",
                deliveryStatus = "SENT_WS",
                timestampMs = 1L,
                isOutgoing = true,
            )
        )
        prefs.setActiveUserId("usr_bob")

        repository.handleIncomingEnvelope(WsEnvelope(type = "READ_RECEIPT", id = "msg_out"))
        repository.handleIncomingEnvelope(WsEnvelope(type = "DELIVERED", id = "msg_out"))
        repository.handleIncomingEnvelope(WsEnvelope(type = "ACK", id = "msg_out"))

        val msg = repository.observeMessages("usr_bob__peer_alice").first().single()
        assertEquals("READ", msg.deliveryStatus)
    }

    @Test
    fun `reading a chat on this device marks the local sender's message READ`() = runTest {
        val alice = insertUser("usr_alice", "alice")
        val bob = insertUser("usr_bob", "bob")
        val aliceConvId = repository.startOrOpenConversation(alice, "bob", "Bob").getOrThrow()
        val aliceConv = db.conversationDao().getConversationById(aliceConvId)!!
        repository.sendMessage(alice, aliceConv, "lunch?")
        assertEquals("DELIVERED", repository.observeMessages(aliceConvId).first().single().deliveryStatus)

        val bobConvId = "${bob.id}__${alice.id}"
        repository.markConversationRead(bobConvId)

        assertEquals("READ", repository.observeMessages(aliceConvId).first().single().deliveryStatus)
        assertEquals(0, db.conversationDao().getConversationById(bobConvId)!!.unreadCount)
    }

    @Test
    fun `remote read receipt stays pending while the relay is offline`() = runTest {
        insertUser("usr_bob", "bob")
        prefs.setActiveUserId("usr_bob")
        repository.handleIncomingEnvelope(fromRemoteAlice("msg_remote"))
        val conv = db.conversationDao().observeConversations("usr_bob").first().single()

        repository.markConversationRead(conv.id)

        assertEquals(0, db.conversationDao().getConversationById(conv.id)!!.unreadCount)
        // No socket: the receipt could not be sent, so it is retried on the next AUTH_OK.
        assertEquals("DELIVERED", repository.observeMessages(conv.id).first().single().deliveryStatus)
    }

    @Test
    fun `a message to a remote peer while offline is stored as pending`() = runTest {
        val bob = insertUser("usr_bob", "bob")
        val convId = repository.startOrOpenConversation(bob, "carol_remote", "Carol").getOrThrow()
        val conv = db.conversationDao().getConversationById(convId)!!

        repository.sendMessage(bob, conv, "are you there?")

        assertEquals("PENDING_LOCAL", repository.observeMessages(convId).first().single().deliveryStatus)
    }
}
