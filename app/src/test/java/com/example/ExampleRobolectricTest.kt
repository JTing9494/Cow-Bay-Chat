package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.SessionPreferences
import com.example.data.network.WebSocketRelayClient
import com.example.data.repository.MessagingRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: MessagingRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val prefs = SessionPreferences(context)
        val wsClient = WebSocketRelayClient()
        repository = MessagingRepository(db, prefs, wsClient)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `app name matches CowBay Chat`() {
        val appName = context.getString(R.string.app_name)
        assertEquals("CowBay Chat", appName)
    }

    @Test
    fun `register login and send message persists in SQLite`() = runTest {
        val alice = repository.registerUser(
            displayName = "Alice Chen",
            username = "alice_dev",
            phone = "+15550101",
            password = "secret-pass",
            bio = "Building chat"
        ).getOrThrow()

        val bob = repository.registerUser(
            displayName = "Bob Diaz",
            username = "bob_ops",
            phone = "+15550102",
            password = "secret-pass",
            bio = "Ops"
        ).getOrThrow()

        val loggedInAlice = repository.loginUser("alice_dev", "secret-pass").getOrThrow()
        assertEquals(alice.id, loggedInAlice.id)

        val convId = repository.startOrOpenConversation(
            ownerUser = alice,
            peerUsernameRaw = "bob_ops",
            peerDisplayNameRaw = "Bob Diaz"
        ).getOrThrow()

        val conv = db.conversationDao().getConversationById(convId)
        assertNotNull(conv)

        repository.sendMessage(alice, conv!!, "Hello Bob over SQLite!", null).getOrThrow()

        val aliceMessages = repository.observeMessages(convId).first()
        assertEquals(1, aliceMessages.size)
        assertEquals("Hello Bob over SQLite!", aliceMessages.first().body)
        assertTrue(aliceMessages.first().payloadJson.contains("CHAT_MESSAGE"))

        val bobConvId = "${bob.id}__${alice.id}"
        val bobMessages = repository.observeMessages(bobConvId).first()
        assertEquals(1, bobMessages.size)
        assertEquals("Hello Bob over SQLite!", bobMessages.first().body)
    }
}
