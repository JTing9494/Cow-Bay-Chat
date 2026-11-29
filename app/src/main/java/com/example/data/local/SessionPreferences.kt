package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.security.SecureRandom

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "pulsechat_prefs")

class SessionPreferences(private val context: Context) {
    private object Keys {
        val ACTIVE_USER_ID = stringPreferencesKey("active_user_id")
        val WS_SERVER_URL = stringPreferencesKey("ws_server_url")
        val DARK_MODE = booleanPreferencesKey("dark_mode")
    }

    val activeUserIdFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[Keys.ACTIVE_USER_ID]?.takeIf { it.isNotBlank() }
    }

    val wsServerUrlFlow: Flow<String> = context.dataStore.data.map { prefs ->
        prefs[Keys.WS_SERVER_URL] ?: "ws://10.0.2.2:8080/ws"
    }

    val darkModeFlow: Flow<Boolean?> = context.dataStore.data.map { prefs ->
        prefs[Keys.DARK_MODE]
    }

    suspend fun setActiveUserId(userId: String?) {
        context.dataStore.edit { prefs ->
            if (userId.isNullOrBlank()) {
                prefs.remove(Keys.ACTIVE_USER_ID)
            } else {
                prefs[Keys.ACTIVE_USER_ID] = userId
            }
        }
    }

    /**
     * Random 256-bit secret that proves to the relay this device owns [userId]'s username.
     * Created on first connect and reused afterwards; DataStore is excluded from backups.
     */
    suspend fun getOrCreateRelayToken(userId: String): String {
        val key = stringPreferencesKey("relay_token_$userId")
        var token = ""
        context.dataStore.edit { prefs ->
            token = prefs[key] ?: ByteArray(32)
                .also { SecureRandom().nextBytes(it) }
                .joinToString("") { "%02x".format(it) }
                .also { prefs[key] = it }
        }
        return token
    }

    suspend fun setWsServerUrl(url: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.WS_SERVER_URL] = url.trim()
        }
    }

    suspend fun setDarkMode(enabled: Boolean?) {
        context.dataStore.edit { prefs ->
            if (enabled == null) {
                prefs.remove(Keys.DARK_MODE)
            } else {
                prefs[Keys.DARK_MODE] = enabled
            }
        }
    }
}
