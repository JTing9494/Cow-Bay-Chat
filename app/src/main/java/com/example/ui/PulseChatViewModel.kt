package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.ConversationEntity
import com.example.data.local.UserProfileEntity
import com.example.data.local.WebSocketLogEntity
import com.example.data.network.WsConnectionState
import com.example.data.repository.MessagingRepository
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
        viewModelScope.launch {
            _isAuthBusy.value = true
            _authError.value = null
            val result = repository.loginUser(username, password)
            result.onFailure { _authError.value = it.message ?: "Sign in failed." }
            _isAuthBusy.value = false
        }
    }

    fun register(
        displayName: String,
        username: String,
        phone: String,
        password: String,
        bio: String,
    ) {
        viewModelScope.launch {
            _isAuthBusy.value = true
            _authError.value = null
            val result = repository.registerUser(displayName, username, phone, password, bio)
            result.onFailure { _authError.value = it.message ?: "Registration failed." }
            _isAuthBusy.value = false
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

    fun deleteConversation(conversationId: String) {
        viewModelScope.launch {
            repository.deleteConversation(conversationId)
            _statusBanner.value = "Conversation removed from SQLite"
        }
    }

    fun connectWebSocket(url: String, user: UserProfileEntity) {
        viewModelScope.launch {
            repository.connectWebSocket(url, user)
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
