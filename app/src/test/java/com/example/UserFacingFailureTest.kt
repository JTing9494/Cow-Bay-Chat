package com.example

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.SessionPreferences
import com.example.data.local.UserProfileEntity
import com.example.data.network.WebSocketRelayClient
import com.example.data.repository.MessagingRepository
import com.example.ui.ChatDetailViewModel
import com.example.ui.ConversationLoad
import com.example.ui.PulseChatViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** F-08 / F-09 / F-10 through the real ViewModels and repository. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UserFacingFailureTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: MessagingRepository
    private val collectors = mutableListOf<Job>()

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        repository = MessagingRepository(db, SessionPreferences(context), WebSocketRelayClient(allowCleartext = true))
    }

    @After
    fun tearDown() {
        collectors.forEach { it.cancel() }
        if (db.isOpen) db.close()
    }

    /** Runs main-thread work (viewModelScope) until [condition] holds. */
    private fun waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not met within ${timeoutMs}ms" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    /**
     * Makes every [op] (INSERT / DELETE) on [table] fail the way a full or broken disk would.
     * (Closing the database is no substitute: Room then cancels calls instead of throwing.)
     */
    private fun failWrites(table: String, op: String) {
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_${op.lowercase()}_$table BEFORE $op ON $table " +
                "BEGIN SELECT RAISE(ABORT, 'disk is full'); END"
        )
    }

    /** stateIn(WhileSubscribed) only runs while someone collects, as the screen would. */
    private fun keepSubscribed(vm: ChatDetailViewModel) {
        collectors += CoroutineScope(Dispatchers.Unconfined).launch { vm.conversationLoad.collect {} }
    }

    private fun bobWithChat(): Pair<UserProfileEntity, String> = runBlocking {
        val bob = repository.registerUser("Bob", "bob", "", "password-1", "").getOrThrow()
        val convId = repository.startOrOpenConversation(bob, "carol_remote", "Carol").getOrThrow()
        bob to convId
    }

    @Test
    fun `the sign-up spinner stops and shows an error when saving the account throws`() {
        val vm = PulseChatViewModel(repository, allowCleartext = true)
        failWrites("users", "INSERT")

        vm.register("Alice", "alice", "", "password-1", "")
        waitUntil { !vm.isAuthBusy.value }

        assertTrue(vm.authError.value.orEmpty().contains("disk is full"))
    }

    @Test
    fun `a second sign-in tap while busy is ignored`() {
        runBlocking { repository.registerUser("Alice", "alice", "", "password-1", "").getOrThrow() }
        runBlocking { repository.logout() }
        val vm = PulseChatViewModel(repository, allowCleartext = true)

        vm.login("alice", "wrong-password")
        vm.login("alice", "password-1") // ignored: the first attempt is still running
        waitUntil { !vm.isAuthBusy.value }

        assertTrue(vm.authError.value.orEmpty().contains("Incorrect password"))
    }

    @Test
    fun `send is refused until the chat has loaded, and the draft is kept`() {
        val (bob, convId) = bobWithChat()
        val vm = ChatDetailViewModel(repository, convId)
        vm.updateDraft("hello carol")

        vm.sendDraft(bob) // nobody has subscribed yet, so the chat is still Loading

        assertEquals(ConversationLoad.Loading, vm.conversationLoad.value)
        assertEquals("hello carol", vm.draft.value)
        assertNotNull(vm.notice.value)
        assertTrue(runBlocking { repository.observeMessages(convId).first() }.isEmpty())
    }

    @Test
    fun `a stored message clears the draft and reply target`() {
        val (bob, convId) = bobWithChat()
        val vm = ChatDetailViewModel(repository, convId)
        keepSubscribed(vm)
        waitUntil { vm.conversationLoad.value is ConversationLoad.Ready }
        vm.updateDraft("hello carol")
        vm.setReplyTarget("earlier message")

        vm.sendDraft(bob)
        waitUntil { !vm.isSending.value && vm.draft.value.isEmpty() }

        assertNull(vm.replyTarget.value)
        val stored = runBlocking { repository.observeMessages(convId).first() }.single()
        assertEquals("hello carol", stored.body)
        assertEquals("earlier message", stored.replyToBody)
    }

    @Test
    fun `a failed send keeps the draft and says why`() {
        val (bob, convId) = bobWithChat()
        val vm = ChatDetailViewModel(repository, convId)
        keepSubscribed(vm)
        waitUntil { vm.conversationLoad.value is ConversationLoad.Ready }
        vm.updateDraft("hello carol")
        failWrites("messages", "INSERT")

        vm.sendDraft(bob)
        waitUntil { vm.notice.value != null }

        assertFalse(vm.isSending.value)
        assertEquals("hello carol", vm.draft.value)
        assertTrue(vm.notice.value!!.startsWith("Message not sent"))
    }

    @Test
    fun `deleting a chat leaves the screen only after it succeeded`() {
        val (_, convId) = bobWithChat()
        val vm = ChatDetailViewModel(repository, convId)
        var left = false

        vm.deleteConversation(onDeleted = { left = true })
        waitUntil { left }

        assertNull(runBlocking { db.conversationDao().getConversationById(convId) })
    }

    @Test
    fun `a failed delete stays on the chat and reports the failure`() {
        val (bob, convId) = bobWithChat()
        val chatVm = ChatDetailViewModel(repository, convId)
        val homeVm = PulseChatViewModel(repository, allowCleartext = true)
        runBlocking { repository.sendMessage(bob, db.conversationDao().getConversationById(convId)!!, "keep me") }
        failWrites("conversations", "DELETE")
        var left = false

        chatVm.deleteConversation(onDeleted = { left = true })
        homeVm.deleteConversation(convId)
        waitUntil { chatVm.notice.value != null && homeVm.statusBanner.value != null }

        assertFalse(left)
        assertTrue(homeVm.statusBanner.value!!.startsWith("Could not delete"))
        // One transaction: the messages deleted before the failure are rolled back too.
        assertNotNull(runBlocking { db.conversationDao().getConversationById(convId) })
        assertEquals(listOf("keep me"), runBlocking { repository.observeMessages(convId).first() }.map { it.body })
    }

    @Test
    fun `connect refuses an invalid relay address without touching the socket`() {
        val (bob, _) = bobWithChat()
        val vm = PulseChatViewModel(repository, allowCleartext = false)

        vm.connectWebSocket("ws://192.168.1.5:8080/ws", bob)

        assertTrue(vm.statusBanner.value.orEmpty().contains("wss://"))
        assertEquals(com.example.data.network.WsConnectionState.Disconnected, vm.wsConnectionState.value)
    }
}
