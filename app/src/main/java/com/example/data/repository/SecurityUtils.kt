package com.example.data.repository

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * Local password storage.
 *
 * New hashes use PBKDF2-HMAC-SHA256 and are stored as `pbkdf2_sha256$<iterations>$<hex>` so the
 * work factor can be raised later. Hashes written by version 1 of the app (one round of salted
 * SHA-256, bare hex) still verify, and [needsRehash] tells the caller to upgrade them after a
 * successful login.
 */
object SecurityUtils {
    /** OWASP Password Storage Cheat Sheet recommendation for PBKDF2-HMAC-SHA256. */
    const val PBKDF2_ITERATIONS = 600_000
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_PREFIX = "pbkdf2_sha256"
    private const val KEY_LENGTH_BITS = 256

    private val random = SecureRandom()

    fun generateSaltHex(): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        return bytes.toHex()
    }

    fun hashPassword(password: String, saltHex: String, iterations: Int = PBKDF2_ITERATIONS): String {
        val derived = pbkdf2(password, saltHex, iterations)
        return "$PBKDF2_PREFIX$$iterations$${derived.toHex()}"
    }

    fun verifyPassword(password: String, saltHex: String, storedHash: String): Boolean {
        val parts = storedHash.split('$')
        val (expected, actual) = if (parts.size == 3 && parts[0] == PBKDF2_PREFIX) {
            val iterations = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return false
            parts[2].lowercase().toByteArray() to pbkdf2(password, saltHex, iterations).toHex().toByteArray()
        } else {
            storedHash.lowercase().toByteArray() to legacySha256(password, saltHex).toByteArray()
        }
        // Constant-time comparison so response timing does not reveal how much of the hash matched.
        return MessageDigest.isEqual(expected, actual)
    }

    /** True for v1 SHA-256 hashes and for PBKDF2 hashes below the current work factor. */
    fun needsRehash(storedHash: String): Boolean {
        val parts = storedHash.split('$')
        if (parts.size != 3 || parts[0] != PBKDF2_PREFIX) return true
        val iterations = parts[1].toIntOrNull() ?: return true
        return iterations < PBKDF2_ITERATIONS
    }

    private fun pbkdf2(password: String, saltHex: String, iterations: Int): ByteArray {
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, saltHex.toByteArray(Charsets.UTF_8), iterations, KEY_LENGTH_BITS)
        try {
            return SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    /** Version 1 scheme, kept only so existing accounts can sign in once and be upgraded. */
    private fun legacySha256(password: String, saltHex: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return digest.digest("$saltHex:$password".toByteArray(Charsets.UTF_8)).toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
