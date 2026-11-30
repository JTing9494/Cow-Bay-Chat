package com.example.data.network

import kotlin.random.Random

/**
 * Exponential backoff with jitter for relay reconnects (F-04).
 *
 * Attempt 0 waits about [baseDelayMs], each later attempt doubles it up to [maxDelayMs]. Half of
 * each delay is random so many phones that lost the same relay do not all retry at once.
 */
class ReconnectPolicy(
    private val baseDelayMs: Long = 1_000,
    private val maxDelayMs: Long = 30_000,
    private val random: Random = Random.Default,
) {
    fun delayMs(attempt: Int): Long {
        val exponent = attempt.coerceIn(0, 20)
        val ceiling = (baseDelayMs shl exponent).coerceIn(baseDelayMs, maxDelayMs)
        val half = ceiling / 2
        return half + random.nextLong(half + 1)
    }

    companion object {
        /** Close codes after which retrying cannot help or was not wanted. */
        private val NO_RETRY_CODES = setOf(
            1000, // normal closure: the relay or this client ended the session on purpose
            4401, // AUTH required / timed out
            4403, // AUTH rejected: this device does not own the username
        )

        /** [closeCode] is null when the connection failed without a close frame (network loss). */
        fun shouldReconnect(closeCode: Int?): Boolean = closeCode == null || closeCode !in NO_RETRY_CODES
    }
}
