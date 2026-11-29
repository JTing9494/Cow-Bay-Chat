package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.MessageEntity
import com.example.data.local.SessionPreferences
import com.example.data.local.UserProfileEntity
import com.example.data.local.WebSocketLogEntity
import com.example.data.network.EnvelopeRouting
import com.example.data.network.WebSocketRelayClient
import com.example.data.network.WsConnectionState
import com.example.data.network.WsEnvelope
import com.example.data.repository.MessagingRepository
import com.example.data.repository.SecurityUtils
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.MessageDigest

/** F-01 / F-03 acceptance: Alice → Bob traffic must never reach Carol's chats, unread count or log. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PrivacyIsolationTest {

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

    private suspend fun insertUser(id: String, username: String) {
        db.userDao().upsertUser(
            UserProfileEntity(
                id = id,
                username = username,
                displayName = username.replaceFirstChar { it.uppercase() },
                phoneNumber = "@$username",
                passwordHash = "unused",
                passwordSalt = "unused",
            )
        )
    }

    private fun aliceToBob(id: String) = WsEnvelope(
        type = "CHAT_MESSAGE",
        id = id,
        senderId = "usr_alice_remote",
        senderUsername = "alice",
        senderDisplayName = "Alice",
        recipientId = "peer_bob",
        recipientUsername = "bob",
        body = "secret for bob",
        timestamp = 1_000L,
    )

    @Test
    fun `message addressed to Bob is ignored while Carol is signed in`() = runTest {
        insertUser("usr_bob", "bob")
        insertUser("usr_carol", "carol")
        prefs.setActiveUserId("usr_carol")

        repository.handleIncomingEnvelope(aliceToBob("msg_1"))

        assertTrue(db.conversationDao().observeConversations("usr_carol").first().isEmpty())
        assertNull(db.conversationDao().getConversationByPeerUsername("usr_carol", "alice"))
    }

    @Test
    fun `message addressed to Bob is delivered once to Bob`() = runTest {
        insertUser("usr_bob", "bob")
        prefs.setActiveUserId("usr_bob")

        repository.handleIncomingEnvelope(aliceToBob("msg_2"))

        val convs = db.conversationDao().observeConversations("usr_bob").first()
        assertEquals(1, convs.size)
        assertEquals("alice", convs.single().peerUsername)
        assertEquals(1, convs.single().unreadCount)
        val messages = repository.observeMessages(convs.single().id).first()
        assertEquals(listOf("secret for bob"), messages.map { it.body })
    }

    @Test
    fun `remote reply lands in the chat opened by username`() = runTest {
        insertUser("usr_bob", "bob")
        val bob = db.userDao().getUserById("usr_bob")!!
        prefs.setActiveUserId("usr_bob")
        val convId = repository.startOrOpenConversation(bob, "alice", "Alice").getOrThrow()

        repository.handleIncomingEnvelope(aliceToBob("msg_3"))

        val convs = db.conversationDao().observeConversations("usr_bob").first()
        assertEquals(listOf(convId), convs.map { it.id })
    }

    @Test
    fun `envelope without recipient is rejected`() = runTest {
        insertUser("usr_bob", "bob")
        prefs.setActiveUserId("usr_bob")

        repository.handleIncomingEnvelope(aliceToBob("msg_4").copy(recipientId = "", recipientUsername = ""))

        assertTrue(db.conversationDao().observeConversations("usr_bob").first().isEmpty())
    }

    @Test
    fun `receipt cannot change another account's message`() = runTest {
        insertUser("usr_bob", "bob")
        insertUser("usr_carol", "carol")
        db.messageDao().insertMessage(
            MessageEntity(
                id = "msg_bob_out",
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
        prefs.setActiveUserId("usr_carol")

        repository.handleIncomingEnvelope(WsEnvelope(type = "READ_RECEIPT", id = "msg_bob_out"))

        val msg = db.messageDao().observeMessages("usr_bob__peer_alice").first().single()
        assertEquals("SENT_WS", msg.deliveryStatus)
    }

    @Test
    fun `wire log only shows the signed-in account's frames`() = runTest {
        insertUser("usr_bob", "bob")
        insertUser("usr_carol", "carol")
        val logDao = db.webSocketLogDao()
        logDao.insertLog(WebSocketLogEntity(ownerUserId = "usr_bob", direction = "INBOUND", frameType = "CHAT_MESSAGE", payloadJson = "{}", statusNote = "bob"))
        logDao.insertLog(WebSocketLogEntity(ownerUserId = "usr_carol", direction = "SYSTEM", frameType = "CLOSE", payloadJson = "{}", statusNote = "carol"))

        prefs.setActiveUserId("usr_carol")
        assertEquals(listOf("carol"), repository.observeWsLogs().first().map { it.statusNote })

        repository.clearWsLogs()
        assertTrue(repository.observeWsLogs().first().isEmpty())
        assertEquals(1, logDao.observeRecentLogs("usr_bob").first().size)
    }

    @Test
    fun `release client refuses cleartext ws endpoint`() = runTest {
        val client = WebSocketRelayClient(allowCleartext = false)
        val user = UserProfileEntity("usr_bob", "bob", "Bob", "@bob", "h", "s")

        client.connect("ws://192.168.1.10:8080/ws", user, "00".repeat(32))

        val state = client.connectionState.value
        assertTrue(state is WsConnectionState.Error)
        assertTrue((state as WsConnectionState.Error).message.contains("wss://"))
    }

    @Test
    fun `wire log copy never contains message text`() {
        val redacted = EnvelopeRouting.redactForLog(aliceToBob("msg_5").copy(replyToBody = "earlier"))
        val json = WebSocketRelayClient(allowCleartext = true).serializeEnvelope(redacted)

        assertFalse(json.contains("secret for bob"))
        assertFalse(json.contains("earlier"))
        assertTrue(json.contains("[redacted 14 chars]"))

        val auth = WsEnvelope(type = "AUTH", senderUsername = "bob", authToken = "ab".repeat(32))
        val authJson = WebSocketRelayClient(allowCleartext = true)
            .serializeEnvelope(EnvelopeRouting.redactForLog(auth))
        assertFalse(authJson.contains("ab".repeat(32)))
    }

    @Test
    fun `relay token is stable per account and distinct between accounts`() = runTest {
        val first = prefs.getOrCreateRelayToken("usr_bob")
        assertTrue(first.matches(Regex("^[0-9a-f]{64}$")))
        assertEquals(first, prefs.getOrCreateRelayToken("usr_bob"))
        assertTrue(first != prefs.getOrCreateRelayToken("usr_carol"))
    }

    @Test
    fun `relay-shaped message with blank recipientId is accepted by username`() = runTest {
        insertUser("usr_bob", "bob")
        prefs.setActiveUserId("usr_bob")

        repository.handleIncomingEnvelope(aliceToBob("msg_6").copy(recipientId = "", senderId = "acct_1"))

        assertEquals(1, db.conversationDao().observeConversations("usr_bob").first().size)
    }

    @Test
    fun `password hash uses PBKDF2 and rejects wrong password`() {
        val salt = SecurityUtils.generateSaltHex()
        val hash = SecurityUtils.hashPassword("correct horse", salt)

        assertTrue(hash.startsWith("pbkdf2_sha256$${SecurityUtils.PBKDF2_ITERATIONS}$"))
        assertTrue(SecurityUtils.verifyPassword("correct horse", salt, hash))
        assertFalse(SecurityUtils.verifyPassword("correct horsf", salt, hash))
        assertFalse(SecurityUtils.needsRehash(hash))
        assertTrue(SecurityUtils.needsRehash(SecurityUtils.hashPassword("x", salt, iterations = 1_000)))
    }

    @Test
    fun `legacy SHA-256 account signs in and is upgraded`() = runTest {
        val salt = "00112233445566778899aabbccddeeff"
        val legacyHash = MessageDigest.getInstance("SHA-256")
            .digest("$salt:hunter22".toByteArray())
            .joinToString("") { "%02x".format(it) }
        db.userDao().upsertUser(
            UserProfileEntity(
                id = "usr_legacy",
                username = "legacy",
                displayName = "Legacy",
                phoneNumber = "@legacy",
                passwordHash = legacyHash,
                passwordSalt = salt,
            )
        )

        assertTrue(repository.loginUser("legacy", "wrong-pass").isFailure)
        assertEquals(legacyHash, db.userDao().getUserById("usr_legacy")!!.passwordHash)

        repository.loginUser("legacy", "hunter22").getOrThrow()

        val upgraded = db.userDao().getUserById("usr_legacy")!!
        assertTrue(upgraded.passwordHash.startsWith("pbkdf2_sha256$"))
        assertTrue(SecurityUtils.verifyPassword("hunter22", upgraded.passwordSalt, upgraded.passwordHash))
        repository.loginUser("legacy", "hunter22").getOrThrow()
    }
}
