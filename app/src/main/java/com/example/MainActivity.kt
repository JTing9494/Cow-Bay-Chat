package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.data.local.AppDatabase
import com.example.data.local.SessionPreferences
import com.example.data.network.WebSocketRelayClient
import com.example.data.repository.MessagingRepository
import com.example.ui.AuthScreen
import com.example.ui.ChatDetailScreen
import com.example.ui.ChatDetailViewModel
import com.example.ui.HomeScreen
import com.example.ui.PulseChatViewModel
import com.example.ui.SessionUiState
import com.example.ui.theme.CowBayChatTheme
import java.net.URLDecoder
import java.net.URLEncoder

const val ROUTE_HOME = "home"
const val ROUTE_CHAT_DETAIL = "chat/{conversationId}"

class MainActivity : ComponentActivity() {
    private val repository by lazy {
        val db = AppDatabase.getInstance(applicationContext)
        val prefs = SessionPreferences(applicationContext)
        val wsClient = WebSocketRelayClient()
        MessagingRepository(db, prefs, wsClient)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CowBayChatApp(repository = repository)
        }
    }
}

@Composable
fun CowBayChatApp(repository: MessagingRepository) {
    val mainViewModel: PulseChatViewModel = viewModel(
        factory = remember(repository) { PulseChatViewModel.Factory(repository) }
    )
    val sessionState by mainViewModel.sessionState.collectAsStateWithLifecycle()
    val darkModePref by mainViewModel.darkModePref.collectAsStateWithLifecycle()
    val allUsers by mainViewModel.allLocalUsers.collectAsStateWithLifecycle()
    val authError by mainViewModel.authError.collectAsStateWithLifecycle()
    val isAuthBusy by mainViewModel.isAuthBusy.collectAsStateWithLifecycle()

    val isDark = darkModePref ?: isSystemInDarkTheme()

    CowBayChatTheme(darkTheme = isDark) {
        when (val state = sessionState) {
            SessionUiState.Loading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            SessionUiState.Unauthenticated -> {
                AuthScreen(
                    existingUsers = allUsers,
                    authError = authError,
                    isBusy = isAuthBusy,
                    onClearError = mainViewModel::clearAuthError,
                    onLogin = mainViewModel::login,
                    onRegister = mainViewModel::register,
                )
            }
            is SessionUiState.Authenticated -> {
                val user = state.user
                key(user.id) {
                    AuthenticatedNavHost(
                        currentUser = user,
                        repository = repository,
                        mainViewModel = mainViewModel,
                        darkModePref = darkModePref,
                    )
                }
            }
        }
    }
}

@Composable
private fun AuthenticatedNavHost(
    currentUser: com.example.data.local.UserProfileEntity,
    repository: MessagingRepository,
    mainViewModel: PulseChatViewModel,
    darkModePref: Boolean?,
) {
    val navController = rememberNavController()
    val conversations by mainViewModel.conversations.collectAsStateWithLifecycle()
    val allLocalUsers by mainViewModel.allLocalUsers.collectAsStateWithLifecycle()
    val wsConnectionState by mainViewModel.wsConnectionState.collectAsStateWithLifecycle()
    val wsServerUrl by mainViewModel.wsServerUrl.collectAsStateWithLifecycle()
    val wsLogs by mainViewModel.wsLogs.collectAsStateWithLifecycle()
    val statusBanner by mainViewModel.statusBanner.collectAsStateWithLifecycle()

    NavHost(
        navController = navController,
        startDestination = ROUTE_HOME,
    ) {
        composable(ROUTE_HOME) {
            HomeScreen(
                currentUser = currentUser,
                conversations = conversations,
                allLocalUsers = allLocalUsers,
                wsConnectionState = wsConnectionState,
                wsServerUrl = wsServerUrl,
                wsLogs = wsLogs,
                darkModePref = darkModePref,
                statusBanner = statusBanner,
                onClearStatusBanner = mainViewModel::clearStatusBanner,
                onOpenConversation = { convId ->
                    val encoded = URLEncoder.encode(convId, "UTF-8")
                    navController.navigate("chat/$encoded")
                },
                onStartChat = { peerUsername, peerDisplayName, peerPhone ->
                    mainViewModel.startOrOpenChat(
                        owner = currentUser,
                        peerUsername = peerUsername,
                        peerDisplayName = peerDisplayName,
                        peerPhone = peerPhone,
                        onOpened = { convId ->
                            val encoded = URLEncoder.encode(convId, "UTF-8")
                            navController.navigate("chat/$encoded")
                        }
                    )
                },
                onTogglePin = mainViewModel::togglePin,
                onDeleteConversation = mainViewModel::deleteConversation,
                onUpdateProfile = { displayName, phone, bio, statusText, colorIndex ->
                    mainViewModel.updateProfile(
                        userId = currentUser.id,
                        displayName = displayName,
                        phone = phone,
                        bio = bio,
                        statusText = statusText,
                        avatarColorIndex = colorIndex,
                    )
                },
                relayUrlError = mainViewModel::relayUrlError,
                onConnectWebSocket = { url -> mainViewModel.connectWebSocket(url, currentUser) },
                onDisconnectWebSocket = mainViewModel::disconnectWebSocket,
                onClearWsLogs = mainViewModel::clearWsLogs,
                onSetDarkMode = mainViewModel::setDarkMode,
                onSignOut = mainViewModel::logout,
            )
        }

        composable(
            route = ROUTE_CHAT_DETAIL,
            arguments = listOf(navArgument("conversationId") { type = NavType.StringType }),
        ) { backStackEntry ->
            val encodedId = backStackEntry.arguments?.getString("conversationId").orEmpty()
            val conversationId = remember(encodedId) {
                URLDecoder.decode(encodedId, "UTF-8")
            }
            val detailViewModel: ChatDetailViewModel = viewModel(
                key = conversationId,
                factory = remember(repository, conversationId) {
                    ChatDetailViewModel.Factory(repository, conversationId)
                }
            )
            val conversationLoad by detailViewModel.conversationLoad.collectAsStateWithLifecycle()
            val messages by detailViewModel.messages.collectAsStateWithLifecycle()
            val detailWsState by detailViewModel.wsConnectionState.collectAsStateWithLifecycle()
            val draft by detailViewModel.draft.collectAsStateWithLifecycle()
            val replyTarget by detailViewModel.replyTarget.collectAsStateWithLifecycle()
            val isSending by detailViewModel.isSending.collectAsStateWithLifecycle()
            val notice by detailViewModel.notice.collectAsStateWithLifecycle()

            ChatDetailScreen(
                currentUser = currentUser,
                conversationLoad = conversationLoad,
                messages = messages,
                wsConnectionState = detailWsState,
                messageDraft = draft,
                replyTargetBody = replyTarget,
                isSending = isSending,
                notice = notice,
                onClearNotice = detailViewModel::clearNotice,
                onDraftChange = detailViewModel::updateDraft,
                onReplyTargetChange = detailViewModel::setReplyTarget,
                onBack = { navController.popBackStack() },
                onSend = { detailViewModel.sendDraft(currentUser) },
                onDeleteMessage = detailViewModel::deleteMessage,
                onDeleteConversation = {
                    detailViewModel.deleteConversation(onDeleted = {
                        // Only leave if the user is still on this chat; never pop the home screen.
                        if (navController.currentBackStackEntry?.id == backStackEntry.id) {
                            navController.popBackStack()
                        }
                    })
                },
            )
        }
    }
}
