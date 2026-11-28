package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.data.local.ConversationEntity
import com.example.data.local.MessageEntity
import com.example.data.local.UserProfileEntity
import com.example.data.network.WsConnectionState
import com.example.data.repository.MessagingRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class ChatDetailViewModel(
    private val repository: MessagingRepository,
    private val conversationId: String,
) : ViewModel() {

    val conversation: StateFlow<ConversationEntity?> = repository.observeConversation(conversationId)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = null,
        )

    val messages: StateFlow<List<MessageEntity>> = repository.observeMessages(conversationId)
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000L),
            initialValue = emptyList(),
        )

    val wsConnectionState: StateFlow<WsConnectionState> = repository.wsConnectionState

    init {
        viewModelScope.launch {
            repository.markConversationRead(conversationId)
        }
    }

    fun markRead() {
        viewModelScope.launch {
            repository.markConversationRead(conversationId)
        }
    }

    fun sendMessage(sender: UserProfileEntity, body: String, replyToBody: String?) {
        val currentConv = conversation.value ?: return
        viewModelScope.launch {
            repository.sendMessage(
                sender = sender,
                conversation = currentConv,
                body = body,
                replyToBody = replyToBody,
            )
        }
    }

    fun deleteMessage(messageId: String) {
        viewModelScope.launch {
            repository.deleteMessage(messageId)
        }
    }

    fun clearConversationHistory() {
        viewModelScope.launch {
            repository.deleteConversation(conversationId)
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
