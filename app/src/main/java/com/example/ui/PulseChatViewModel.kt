package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.data.local.ConversationEntity
import com.example.data.local.UserProfileEntity
import com.example.data.local.WebSocketLogEntity
import com.example.data.network.WsConnectionState
import com.example.data.repository.InputRules
import com.example.data.repository.MessagingRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface SessionUiState {
    data object Loading : SessionUiState
    data object Unauthenticated : SessionUiState
    data class Authenticated(val user: UserProfileEntity) : SessionUiState
}

@OptIn(ExperimentalCoroutinesApi::class)
class PulseChatViewModel(
    private val repository: MessagingRepository,
    private val allowCleartext: Boolean = BuildConfig.DEBUG,
) : ViewModel() {

    val sessionState: StateFlow<SessionUiState> = repository.activeUserIdFlow
        .flatMapLatest { userId ->
            if (userId.isNullOrBlank()) {
                flowOf(SessionUiState.Unauthenticated)
            } else {
                repository.observeUser(userId).map { user ->
                    if (user != null) SessionUiState.Authenticated(user)
                    else SessionUiState.Unauthenticated
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = SessionUiState.Loading,
        )

    val allLocalUsers: StateFlow<List<UserProfileEntity>> = repository.observeAllLocalUsers()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = emptyList(),
        )

    val conversations: StateFlow<List<ConversationEntity>> = repository.activeUserIdFlow
        .flatMapLatest { userId ->
            if (userId.isNullOrBlank()) flowOf(emptyList())
            else repository.observeConversations(userId)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = emptyList(),
        )

    val wsConnectionState: StateFlow<WsConnectionState> = repository.wsConnectionState

    val wsServerUrl: StateFlow<String> = repository.wsServerUrlFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = "ws://10.0.2.2:8080/ws",
        )

    val wsLogs: StateFlow<List<WebSocketLogEntity>> = repository.observeWsLogs()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = emptyList(),
        )

    val darkModePref: StateFlow<Boolean?> = repository.darkModeFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = null,
        )

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    private val _isAuthBusy = MutableStateFlow(false)
    val isAuthBusy: StateFlow<Boolean> = _isAuthBusy.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    fun clearAuthError() {
        _authError.value = null
    }

    fun clearStatusBanner() {
        _statusBanner.value = null
    }

    fun login(username: String, password: String) {
        runAuth("Sign in failed.") { repository.loginUser(username, password) }
    }

    fun register(
        displayName: String,
        username: String,
        phone: String,
        password: String,
        bio: String,
    ) {
        runAuth("Registration failed.") {
            repository.registerUser(displayName, username, phone, password, bio)
        }
    }

    /**
     * F-08: the busy flag is cleared in `finally`, so a thrown exception (a database error, say)
     * can no longer leave the sign-in button spinning forever. A second tap while busy is ignored.
     */
    private fun runAuth(fallbackError: String, action: suspend () -> Result<*>) {
        if (_isAuthBusy.value) return
        _isAuthBusy.value = true
        _authError.value = null
        viewModelScope.launch {
            try {
                action().onFailure { _authError.value = it.message ?: fallbackError }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _authError.value = e.message ?: fallbackError
            } finally {
                _isAuthBusy.value = false
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            repository.logout()
        }
    }

    fun updateProfile(
        userId: String,
        displayName: String,
        phone: String,
        bio: String,
        statusText: String,
        avatarColorIndex: Int,
    ) {
        viewModelScope.launch {
            val result = repository.updateProfile(
                userId = userId,
                displayName = displayName,
                phoneNumber = phone,
                bio = bio,
                statusText = statusText,
                avatarColorIndex = avatarColorIndex,
            )
            result.onSuccess {
                _statusBanner.value = "Profile saved to SQLite"
            }.onFailure {
                _statusBanner.value = it.message ?: "Failed to update profile"
            }
        }
    }

    fun startOrOpenChat(
        owner: UserProfileEntity,
        peerUsername: String,
        peerDisplayName: String,
        peerPhone: String = "",
        onOpened: (String) -> Unit,
    ) {
        viewModelScope.launch {
            val result = repository.startOrOpenConversation(
                ownerUser = owner,
                peerUsernameRaw = peerUsername,
                peerDisplayNameRaw = peerDisplayName,
                peerPhoneRaw = peerPhone,
            )
            result.onSuccess { convId ->
                onOpened(convId)
            }.onFailure {
                _statusBanner.value = it.message ?: "Could not open chat"
            }
        }
    }

    fun togglePin(conversationId: String, currentlyPinned: Boolean) {
        viewModelScope.launch {
            repository.togglePinConversation(conversationId, !currentlyPinned)
        }
    }

    /** F-09: the banner reports what actually happened, only after the delete has finished. */
    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            repository.deleteConversation(conversationId)
                .onSuccess { _statusBanner.value = "Conversation deleted" }
                .onFailure { _statusBanner.value = "Could not delete the conversation: ${it.message ?: "unknown error"}" }
        }
    }

    /** Null when [url] may be used; otherwise the reason it cannot. */
    fun relayUrlError(url: String): String? = InputRules.relayUrlError(url, allowCleartext)

    fun connectWebSocket(url: String, user: UserProfileEntity) {
        relayUrlError(url)?.let {
            _statusBanner.value = it
            return
        }
        viewModelScope.launch {
            repository.connectWebSocket(url.trim(), user)
        }
    }

    fun disconnectWebSocket() {
        repository.disconnectWebSocket()
    }

    fun clearWsLogs() {
        viewModelScope.launch {
            repository.clearWsLogs()
        }
    }

    fun setDarkMode(enabled: Boolean?) {
        viewModelScope.launch {
            repository.setDarkMode(enabled)
        }
    }

    class Factory(private val repository: MessagingRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return PulseChatViewModel(repository) as T
        }
    }
}
