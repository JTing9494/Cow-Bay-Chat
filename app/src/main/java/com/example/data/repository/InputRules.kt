package com.example.data.repository

import java.net.URI

/**
 * Form rules shared by the screens (inline hints) and the repository (final check), so the
 * two can never disagree. Each check returns a user-facing message, or null when the input is OK.
 */
object InputRules {
    const val MIN_PASSWORD_LENGTH = 8
    const val MAX_DISPLAY_NAME_LENGTH = 40
    const val MAX_MESSAGE_LENGTH = 4_000

    private val USERNAME = Regex("^[a-z0-9_]{3,24}$")

    fun normalizeUsername(raw: String): String = raw.trim().removePrefix("@").lowercase()

    fun usernameError(raw: String): String? = when {
        normalizeUsername(raw).isEmpty() -> "Enter a username."
        !USERNAME.matches(normalizeUsername(raw)) -> "Use 3–24 letters, numbers or underscores."
        else -> null
    }

    fun displayNameError(raw: String): String? {
        val name = raw.trim()
        return when {
            name.length < 2 -> "Display name must be at least 2 characters."
            name.length > MAX_DISPLAY_NAME_LENGTH -> "Display name must be at most $MAX_DISPLAY_NAME_LENGTH characters."
            else -> null
        }
    }

    /** Only for new passwords; sign-in accepts whatever an existing account was created with. */
    fun newPasswordError(password: String): String? = when {
        password.length < MIN_PASSWORD_LENGTH -> "Password must be at least $MIN_PASSWORD_LENGTH characters."
        password.isBlank() -> "Password cannot be only spaces."
        else -> null
    }

    fun messageError(body: String): String? = when {
        body.isBlank() -> "Message is empty."
        body.trim().length > MAX_MESSAGE_LENGTH -> "Message is longer than $MAX_MESSAGE_LENGTH characters."
        else -> null
    }

    /** wss:// always; ws:// only when cleartext is allowed (debug builds). */
    fun relayUrlError(raw: String, allowCleartext: Boolean): String? {
        val url = raw.trim()
        if (url.isEmpty()) return "Enter the relay address, e.g. wss://relay.example.com/ws."
        val uri = runCatching { URI(url) }.getOrNull()
            ?: return "That is not a valid address."
        return when {
            uri.scheme.equals("wss", ignoreCase = true) -> if (uri.host.isNullOrBlank()) "The address has no host." else null
            uri.scheme.equals("ws", ignoreCase = true) -> when {
                !allowCleartext -> "Use wss:// — unencrypted ws:// is only allowed in debug builds."
                uri.host.isNullOrBlank() -> "The address has no host."
                else -> null
            }
            else -> "The address must start with wss://" + if (allowCleartext) " or ws://." else "."
        }
    }
}
