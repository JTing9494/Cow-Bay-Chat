package com.example

import com.example.data.local.UserProfileEntity
import com.example.data.network.ReconnectPolicy
import com.example.data.network.WebSocketRelayClient
import com.example.data.network.WsConnectionState
import com.example.data.network.WsWireEvent
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random

/** F-04 / F-05 / F-06 against a scripted relay running in-process. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RelayConnectionTest {

    private lateinit var server: MockWebServer
    private val auths = AtomicInteger()

    /** What the fake relay does when the Nth AUTH (1-based) arrives. */
    @Volatile
    private var onAuth: (socket: WebSocket, count: Int) -> Unit = { ws, _ -> ws.send(AUTH_OK) }

    private val user = UserProfileEntity("usr_bob", "bob", "Bob", "@bob", "h", "s")
    private val clients = mutableListOf<WebSocketRelayClient>()
    private val serverSockets = CopyOnWriteArrayList<WebSocket>()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        serverSockets += webSocket
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        if (text.contains("\"type\":\"AUTH\"")) onAuth(webSocket, auths.incrementAndGet())
                    }

                    // Answer the client's close frame so the session ends and shutdown() can finish.
                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                    }
                })
        }
        server.start()
    }

    @After
    fun tearDown() {
        clients.forEach { it.disconnect(silent = true) }
        // Server-side sockets cannot be cancel()ed in MockWebServer; a normal close ends them.
        serverSockets.forEach { it.close(1001, "test over") }
        server.shutdown()
    }

    private fun relayUrl() = server.url("/ws").toString().replaceFirst("http", "ws")

    private fun newClient(baseDelayMs: Long = 20, maxDelayMs: Long = 50) =
        WebSocketRelayClient(
            allowCleartext = true,
            reconnectPolicy = ReconnectPolicy(baseDelayMs, maxDelayMs),
        ).also { clients += it }

    private fun waitUntil(timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "condition not met within ${timeoutMs}ms" }
            Thread.sleep(20)
        }
    }

    @Test
    fun `reconnects after the relay drops the connection`() {
        onAuth = { ws, count ->
            ws.send(AUTH_OK)
            if (count == 1) ws.close(1011, "relay restarting")
        }
        val client = newClient()

        client.connect(relayUrl(), user, TOKEN)

        waitUntil { auths.get() == 2 && client.connectionState.value is WsConnectionState.Connected }
    }

    @Test
    fun `AUTH_ERROR stops retrying and keeps the relay's reason`() {
        onAuth = { ws, _ ->
            ws.send("""{"type":"AUTH_ERROR","status":"BAD_CREDENTIALS","body":"@bob is registered to a different device."}""")
            ws.close(4403, "BAD_CREDENTIALS")
        }
        val client = newClient()

        client.connect(relayUrl(), user, TOKEN)
        waitUntil { client.connectionState.value is WsConnectionState.Error }
        Thread.sleep(400)

        assertEquals(1, auths.get())
        val state = client.connectionState.value as WsConnectionState.Error
        assertTrue(state.message.contains("different device"))
    }

    @Test
    fun `disconnect cancels a pending retry`() {
        onAuth = { ws, _ ->
            ws.send(AUTH_OK)
            ws.close(1011, "relay restarting")
        }
        val client = newClient(baseDelayMs = 1_000, maxDelayMs = 1_000)

        client.connect(relayUrl(), user, TOKEN)
        waitUntil { client.connectionState.value is WsConnectionState.Reconnecting }
        client.disconnect()
        Thread.sleep(1_500)

        assertEquals(1, auths.get())
        assertEquals(WsConnectionState.Disconnected, client.connectionState.value)
    }

    @Test
    fun `closing the replaced socket does not disturb the new one`() {
        val client = newClient()

        client.connect(relayUrl(), user, TOKEN)
        waitUntil { client.connectionState.value is WsConnectionState.Connected }
        client.connect(relayUrl(), user, TOKEN)
        waitUntil { auths.get() == 2 && client.connectionState.value is WsConnectionState.Connected }
        Thread.sleep(400)

        // The first socket's late onClosing must neither flip the state nor trigger a reconnect.
        assertTrue(client.connectionState.value is WsConnectionState.Connected)
        assertEquals(2, auths.get())
    }

    @Test
    fun `wire log JSON stays valid when the close reason has quotes`() = runBlocking {
        val reason = "say \"hi\" \\ bye"
        onAuth = { ws, _ ->
            ws.send(AUTH_OK)
            ws.close(1000, reason)
        }
        val client = newClient()
        val mapAdapter = Moshi.Builder().build().adapter<Map<String, Any?>>(
            Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
        )

        client.connect(relayUrl(), user, TOKEN)
        val close: WsWireEvent = withTimeout(5_000) {
            client.wireEvents.first { it.frameType == "CLOSE" }
        }

        assertEquals(reason, mapAdapter.fromJson(close.payloadJson)!!["reason"])
    }

    @Test
    fun `backoff grows, is capped, and keeps jitter in range`() {
        val policy = ReconnectPolicy(baseDelayMs = 1_000, maxDelayMs = 30_000, random = Random(42))
        repeat(50) {
            assertTrue(policy.delayMs(0) in 500L..1_000L)
            assertTrue(policy.delayMs(3) in 4_000L..8_000L)
            assertTrue(policy.delayMs(10) in 15_000L..30_000L)
            assertTrue(policy.delayMs(Int.MAX_VALUE) in 15_000L..30_000L)
        }
        assertTrue(ReconnectPolicy.shouldReconnect(null))
        assertTrue(ReconnectPolicy.shouldReconnect(1011))
        assertTrue(ReconnectPolicy.shouldReconnect(4429))
        assertFalse(ReconnectPolicy.shouldReconnect(1000))
        assertFalse(ReconnectPolicy.shouldReconnect(4401))
        assertFalse(ReconnectPolicy.shouldReconnect(4403))
    }

    private companion object {
        const val AUTH_OK = """{"type":"AUTH_OK","status":"VERIFIED"}"""
        val TOKEN = "ab".repeat(32)
    }
}
