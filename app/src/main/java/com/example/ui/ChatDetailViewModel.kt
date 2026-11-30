package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.UserProfileEntity
import com.example.data.network.WsConnectionState
import com.example.data.repository.MessagingRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Whether the chat row has been read from Room yet, and whether it still exists. */
sealed interface ConversationLoad {
    data object Loading : ConversationLoad
    data object Missing : ConversationLoad
    data class Ready(val conversation: ConversationEntity) : ConversationLoad
}

class ChatDetailViewModel(
    private val repository: MessagingRepository,
    private val conversationId: String,
) : ViewModel() {

    val conversationLoad: StateFlow<ConversationLoad> = repository.observeConversation(conversationId)
        .map { if (it == null) ConversationLoad.Missing else ConversationLoad.Ready(it) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = ConversationLoad.Loading,
        )

    val messages: StateFlow<List<MessageEntity>> = repository.observeMessages(conversationId)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = emptyList(),
        )

    val wsConnectionState: StateFlow<WsConnectionState> = repository.wsConnectionState

    // The draft lives here, not in the screen, so it survives rotation and is cleared only by
    // a send that actually stored the message.
    private val _draft = MutableStateFlow("")
    val draft: StateFlow<String> = _draft.asStateFlow()

    private val _replyTarget = MutableStateFlow<String?>(null)
    val replyTarget: StateFlow<String?> = _replyTarget.asStateFlow()

    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    private val _notice = MutableStateFlow<String?>(null)
    /** One-off message for the snackbar (a failed send or delete). */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    init {
        viewModelScope.launch {
            try {
                repository.markConversationRead(conversationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The unread badge simply stays; opening a chat must never crash the app.
            }
        }
    }

    fun clearNotice() {
        _notice.value = null
    }

    fun updateDraft(text: String) {
        _draft.value = text
    }

    fun setReplyTarget(body: String?) {
        _replyTarget.value = body
    }

    /**
     * F-10: sends the current draft. The draft is cleared only once the message is safely in
     * Room; before the chat has loaded, or if storing fails, it stays in the box.
     */
    fun sendDraft(sender: UserProfileEntity) {
        val conversation = (conversationLoad.value as? ConversationLoad.Ready)?.conversation
        if (conversation == null) {
            _notice.value = "This chat is still loading; your message was not sent."
            return
        }
        val body = _draft.value
        if (body.isBlank() || _isSending.value) return
        val replyTo = _replyTarget.value
        _isSending.value = true
        viewModelScope.launch {
            try {
                repository.sendMessage(sender, conversation, body, replyTo)
                    .onSuccess {
                        // Keep anything typed while the send was in flight.
                        if (_draft.value == body) _draft.value = ""
                        if (_replyTarget.value == replyTo) _replyTarget.value = null
                    }
                    .onFailure { _notice.value = "Message not sent: ${it.message ?: "unknown error"}" }
            } finally {
                _isSending.value = false
            }
        }
    }

    fun deleteMessage(messageId: String) {
        viewModelScope.launch {
            repository.deleteMessage(messageId)
                .onFailure { _notice.value = "Could not delete the message: ${it.message ?: "unknown error"}" }
        }
    }

    /** F-09: leaves the chat only after the delete succeeded; otherwise says why it stayed. */
    fun deleteConversation(onDeleted: () -> Unit) {
        viewModelScope.launch {
            repository.deleteConversation(conversationId)
                .onSuccess { onDeleted() }
                .onFailure { _notice.value = "Could not delete the conversation: ${it.message ?: "unknown error"}" }
        }
    }

    class Factory(
        private val repository: MessagingRepository,
        private val conversationId: String,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ChatDetailViewModel(repository, conversationId) as T
        }
    }
}
