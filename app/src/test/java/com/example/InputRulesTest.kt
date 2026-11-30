package com.example

import com.example.data.repository.InputRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/** F-11: the rules both the forms and the repository use. */
class InputRulesTest {

    @Test
    fun `usernames are normalised and checked`() {
        assertEquals("alice_01", InputRules.normalizeUsername("  @Alice_01 "))
        assertNull(InputRules.usernameError("@Alice_01"))
        assertNotNull(InputRules.usernameError(""))
        assertNotNull(InputRules.usernameError("ab"))
        assertNotNull(InputRules.usernameError("has space"))
        assertNotNull(InputRules.usernameError("a".repeat(25)))
    }

    @Test
    fun `display names need 2 to 40 characters`() {
        assertNotNull(InputRules.displayNameError(" A "))
        assertNull(InputRules.displayNameError("Al"))
        assertNotNull(InputRules.displayNameError("x".repeat(41)))
    }

    @Test
    fun `new passwords need 8 characters that are not all spaces`() {
        assertNotNull(InputRules.newPasswordError("short"))
        assertNotNull(InputRules.newPasswordError(" ".repeat(8)))
        assertNull(InputRules.newPasswordError("long enough"))
    }

    @Test
    fun `messages must not be blank or oversized`() {
        assertNotNull(InputRules.messageError("   "))
        assertNull(InputRules.messageError("hi"))
        assertNotNull(InputRules.messageError("x".repeat(InputRules.MAX_MESSAGE_LENGTH + 1)))
    }

    @Test
    fun `relay address must be wss, or ws only when cleartext is allowed`() {
        assertNull(InputRules.relayUrlError("wss://relay.example.com/ws", allowCleartext = false))
        assertNotNull(InputRules.relayUrlError("ws://192.168.1.5:8080/ws", allowCleartext = false))
        assertNull(InputRules.relayUrlError(" ws://127.0.0.1:8080/ws ", allowCleartext = true))
        assertNotNull(InputRules.relayUrlError("http://relay.example.com", allowCleartext = true))
        assertNotNull(InputRules.relayUrlError("wss:///ws", allowCleartext = true))
        assertNotNull(InputRules.relayUrlError("not a url", allowCleartext = true))
        assertNotNull(InputRules.relayUrlError("", allowCleartext = true))
    }
}
