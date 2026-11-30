package com.example.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Contacts
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SettingsBrightness
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.example.data.repository.InputRules
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.local.ConversationEntity
import com.example.data.local.UserProfileEntity
import com.example.data.local.WebSocketLogEntity
import com.example.data.network.WsConnectionState
import com.example.ui.theme.AvatarPalette
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalChatPalette

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    currentUser: UserProfileEntity,
    conversations: List<ConversationEntity>,
    allLocalUsers: List<UserProfileEntity>,
    wsConnectionState: WsConnectionState,
    wsServerUrl: String,
    wsLogs: List<WebSocketLogEntity>,
    darkModePref: Boolean?,
    statusBanner: String?,
    onClearStatusBanner: () -> Unit,
    onOpenConversation: (String) -> Unit,
    onStartChat: (peerUsername: String, peerDisplayName: String, peerPhone: String) -> Unit,
    onTogglePin: (conversationId: String, currentlyPinned: Boolean) -> Unit,
    onDeleteConversation: (conversationId: String) -> Unit,
    onUpdateProfile: (displayName: String, phone: String, bio: String, statusText: String, colorIndex: Int) -> Unit,
    relayUrlError: (String) -> String?,
    onConnectWebSocket: (String) -> Unit,
    onDisconnectWebSocket: () -> Unit,
    onClearWsLogs: () -> Unit,
    onSetDarkMode: (Boolean?) -> Unit,
    onSignOut: () -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showNewChatDialog by rememberSaveable { mutableStateOf(false) }
    var showPostgresSchema by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var isSearchActive by rememberSaveable { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(statusBanner) {
        if (!statusBanner.isNullOrBlank()) {
            snackbarHostState.showSnackbar(statusBanner)
            onClearStatusBanner()
        }
    }

    if (showNewChatDialog) {
        NewChatDialog(
            onDismiss = { showNewChatDialog = false },
            onConfirm = { uname, dname, phone ->
                showNewChatDialog = false
                onStartChat(uname, dname, phone)
            }
        )
    }

    if (showPostgresSchema) {
        PostgresSchemaDialog(onDismiss = { showPostgresSchema = false })
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    title = {
                        when {
                            isSearchActive && selectedTab == 0 -> {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    placeholder = { Text("Search chats or @username...") },
                                    singleLine = true,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(end = 8.dp),
                                )
                            }
                            selectedTab == 0 -> Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            selectedTab == 1 -> Text(
                                text = stringResource(R.string.tab_contacts),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            else -> Text(
                                text = stringResource(R.string.tab_sync_profile),
                                style = MaterialTheme.typography.titleLarge,
                            )
                        }
                    },
                    actions = {
                        if (selectedTab == 0) {
                            IconButton(
                                onClick = {
                                    if (isSearchActive) {
                                        searchQuery = ""
                                    }
                                    isSearchActive = !isSearchActive
                                },
                                modifier = Modifier.testTag("search_chats_button"),
                            ) {
                                Icon(
                                    imageVector = if (isSearchActive) Icons.Outlined.Close else Icons.Outlined.Search,
                                    contentDescription = if (isSearchActive) "Close search" else "Search chats",
                                )
                            }
                        }
                        WsStatusPill(
                            state = wsConnectionState,
                            onClick = { selectedTab = 2 },
                            modifier = Modifier.padding(end = 12.dp),
                        )
                    },
                )
            },
            floatingActionButton = {
                if (selectedTab == 0 || selectedTab == 1) {
                    FloatingActionButton(
                        onClick = { showNewChatDialog = true },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.testTag("new_chat_fab"),
                    ) {
                        Icon(
                            imageVector = if (selectedTab == 0) Icons.Filled.AddComment else Icons.Outlined.PersonAdd,
                            contentDescription = stringResource(R.string.action_new_chat),
                        )
                    }
                }
            },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(
                        modifier = Modifier.navigationBarsPadding(),
                    ) {
                        NavigationBarItem(
                            selected = selectedTab == 0,
                            onClick = { selectedTab = 0 },
                            icon = {
                                Icon(
                                    if (selectedTab == 0) Icons.Filled.Chat else Icons.AutoMirrored.Outlined.Chat,
                                    contentDescription = null,
                                )
                            },
                            label = { Text(stringResource(R.string.tab_chats)) },
                            modifier = Modifier.testTag("nav_tab_chats"),
                        )
                        NavigationBarItem(
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            icon = {
                                Icon(
                                    if (selectedTab == 1) Icons.Filled.Contacts else Icons.Outlined.Contacts,
                                    contentDescription = null,
                                )
                            },
                            label = { Text(stringResource(R.string.tab_contacts)) },
                            modifier = Modifier.testTag("nav_tab_contacts"),
                        )
                        NavigationBarItem(
                            selected = selectedTab == 2,
                            onClick = { selectedTab = 2 },
                            icon = {
                                Icon(
                                    if (selectedTab == 2) Icons.Filled.Hub else Icons.Outlined.Hub,
                                    contentDescription = null,
                                )
                            },
                            label = { Text(stringResource(R.string.tab_sync_profile)) },
                            modifier = Modifier.testTag("nav_tab_profile"),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useNavRail) {
                    NavigationRail(modifier = Modifier.fillMaxHeight()) {
                        NavigationRailItem(
                            selected = selectedTab == 0,
                            onClick = { selectedTab = 0 },
                            icon = {
                                Icon(
                                    if (selectedTab == 0) Icons.Filled.Chat else Icons.AutoMirrored.Outlined.Chat,
                                    contentDescription = null,
                                )
                            },
                            label = { Text(stringResource(R.string.tab_chats)) },
                        )
                        NavigationRailItem(
                            selected = selectedTab == 1,
                            onClick = { selectedTab = 1 },
                            icon = {
                                Icon(
                                    if (selectedTab == 1) Icons.Filled.Contacts else Icons.Outlined.Contacts,
                                    contentDescription = null,
                                )
                            },
                            label = { Text(stringResource(R.string.tab_contacts)) },
                        )
                        NavigationRailItem(
                            selected = selectedTab == 2,
                            onClick = { selectedTab = 2 },
                            icon = {
                                Icon(
                                    if (selectedTab == 2) Icons.Filled.Hub else Icons.Outlined.Hub,
                                    contentDescription = null,
                                )
                            },
                            label = { Text(stringResource(R.string.tab_sync_profile)) },
                        )
                    }
                }

                val chatPalette = LocalChatPalette.current
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(chatPalette.appBackdropTop, chatPalette.appBackdropBottom)
                            )
                        ),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    when (selectedTab) {
                        0 -> ChatsTabContent(
                            conversations = conversations,
                            searchQuery = searchQuery,
                            onOpenConversation = onOpenConversation,
                            onTogglePin = onTogglePin,
                            onDeleteConversation = onDeleteConversation,
                            onStartNewChat = { showNewChatDialog = true },
                        )
                        1 -> ContactsTabContent(
                            currentUser = currentUser,
                            allLocalUsers = allLocalUsers,
                            onStartChatWithUser = { peer ->
                                onStartChat(peer.username, peer.displayName, peer.phoneNumber)
                            },
                            onOpenNewChatDialog = { showNewChatDialog = true },
                        )
                        else -> SyncAndProfileTabContent(
                            currentUser = currentUser,
                            wsConnectionState = wsConnectionState,
                            wsServerUrl = wsServerUrl,
                            wsLogs = wsLogs,
                            darkModePref = darkModePref,
                            onUpdateProfile = onUpdateProfile,
                            relayUrlError = relayUrlError,
                            onConnectWebSocket = onConnectWebSocket,
                            onDisconnectWebSocket = onDisconnectWebSocket,
                            onClearWsLogs = onClearWsLogs,
                            onOpenPostgresSchema = { showPostgresSchema = true },
                            onSetDarkMode = onSetDarkMode,
                            onSignOut = onSignOut,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatsTabContent(
    conversations: List<ConversationEntity>,
    searchQuery: String,
    onOpenConversation: (String) -> Unit,
    onTogglePin: (String, Boolean) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onStartNewChat: () -> Unit,
) {
    var pendingDelete by remember { mutableStateOf<ConversationEntity?>(null) }
    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete this conversation?") },
            text = {
                Text("All messages with ${target.peerDisplayName} are removed from this device. This cannot be undone.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDelete = null
                        onDeleteConversation(target.id)
                    },
                    modifier = Modifier.testTag("confirm_delete_conversation_button"),
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            },
        )
    }

    val filtered = remember(conversations, searchQuery) {
        val q = searchQuery.trim().lowercase()
        if (q.isBlank()) conversations
        else conversations.filter {
            it.peerDisplayName.lowercase().contains(q) ||
                it.peerUsername.lowercase().contains(q) ||
                it.lastMessagePreview.lowercase().contains(q)
        }
    }

    if (filtered.isEmpty()) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .fillMaxSize()
                .padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(112.dp)
                    .clip(RoundedCornerShape(32.dp))
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.secondary,
                            )
                        )
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.Chat,
                    contentDescription = stringResource(R.string.cd_empty_chats),
                    tint = Color.White,
                    modifier = Modifier.size(52.dp),
                )
            }
            Spacer(Modifier.height(20.dp))
            Text(
                text = if (searchQuery.isBlank()) stringResource(R.string.empty_chats_title) else "No matching chats",
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = if (searchQuery.isBlank()) {
                    stringResource(R.string.empty_chats_subtitle)
                } else {
                    "Try searching a different display name, @username, or message snippet."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (searchQuery.isBlank()) {
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onStartNewChat,
                    modifier = Modifier.testTag("empty_start_chat_button"),
                ) {
                    Text(stringResource(R.string.action_new_chat))
                }
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 760.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            items(filtered, key = { it.id }) { conv ->
                ConversationRow(
                    conversation = conv,
                    onClick = { onOpenConversation(conv.id) },
                    onTogglePin = { onTogglePin(conv.id, conv.isPinned) },
                    onDelete = { pendingDelete = conv },
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 78.dp, end = 16.dp),
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                )
            }
        }
    }
}

@Composable
private fun ConversationRow(
    conversation: ConversationEntity,
    onClick: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("conversation_row_${conversation.peerUsername}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarBadge(
            displayName = conversation.peerDisplayName,
            colorIndex = conversation.peerAvatarColorIndex,
            size = 52.dp,
            showOnlineDot = true,
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = conversation.peerDisplayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (conversation.isPinned) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Filled.PushPin,
                            contentDescription = "Pinned",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Text(
                    text = formatChatListTimestamp(conversation.lastMessageTimestamp),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (conversation.unreadCount > 0) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }
            Spacer(Modifier.height(3.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = conversation.lastMessagePreview.ifBlank { "@${conversation.peerUsername} • Tap to message" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (conversation.unreadCount > 0) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primary,
                        ) {
                            Text(
                                text = conversation.unreadCount.toString(),
                                color = MaterialTheme.colorScheme.onPrimary,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                    IconButton(
                        onClick = onTogglePin,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = if (conversation.isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                            contentDescription = "Pin chat",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription = "Delete chat",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ContactsTabContent(
    currentUser: UserProfileEntity,
    allLocalUsers: List<UserProfileEntity>,
    onStartChatWithUser: (UserProfileEntity) -> Unit,
    onOpenNewChatDialog: () -> Unit,
) {
    val peers = remember(allLocalUsers, currentUser.id) {
        allLocalUsers.filter { it.id != currentUser.id }
    }

    LazyColumn(
        modifier = Modifier
            .widthIn(max = 760.dp)
            .fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                ),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Add Remote or Local Contact",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Message any registered local SQLite profile or enter a peer @username for WebSocket relay.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Button(onClick = onOpenNewChatDialog) {
                        Text("Add")
                    }
                }
            }
        }

        if (peers.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 1.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "No other local profiles yet",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Tap Add above to message any peer @username, or create a second SQLite account on the Sign In screen to test real two-way local delivery.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            item {
                Text(
                    text = "Registered SQLite Profiles (${peers.size})",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            items(peers, key = { it.id }) { peer ->
                Card(
                    onClick = { onStartChatWithUser(peer) },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AvatarBadge(
                            displayName = peer.displayName,
                            colorIndex = peer.avatarColorIndex,
                            size = 46.dp,
                            showOnlineDot = true,
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(peer.displayName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = "@${peer.username} • ${peer.bio}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Chat,
                            contentDescription = "Start chat",
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SyncAndProfileTabContent(
    currentUser: UserProfileEntity,
    wsConnectionState: WsConnectionState,
    wsServerUrl: String,
    wsLogs: List<WebSocketLogEntity>,
    darkModePref: Boolean?,
    onUpdateProfile: (displayName: String, phone: String, bio: String, statusText: String, colorIndex: Int) -> Unit,
    relayUrlError: (String) -> String?,
    onConnectWebSocket: (String) -> Unit,
    onDisconnectWebSocket: () -> Unit,
    onClearWsLogs: () -> Unit,
    onOpenPostgresSchema: () -> Unit,
    onSetDarkMode: (Boolean?) -> Unit,
    onSignOut: () -> Unit,
) {
    var displayName by remember(currentUser.id, currentUser.displayName) { mutableStateOf(currentUser.displayName) }
    var phone by remember(currentUser.id, currentUser.phoneNumber) { mutableStateOf(currentUser.phoneNumber) }
    var bio by remember(currentUser.id, currentUser.bio) { mutableStateOf(currentUser.bio) }
    var statusText by remember(currentUser.id, currentUser.statusText) { mutableStateOf(currentUser.statusText) }
    var colorIndex by remember(currentUser.id, currentUser.avatarColorIndex) { mutableIntStateOf(currentUser.avatarColorIndex) }
    var wsUrlInput by remember(wsServerUrl) { mutableStateOf(wsServerUrl) }

    Column(
        modifier = Modifier
            .widthIn(max = 720.dp)
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Profile Card
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AvatarBadge(
                        displayName = displayName.ifBlank { currentUser.displayName },
                        colorIndex = colorIndex,
                        size = 60.dp,
                        showOnlineDot = true,
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(currentUser.displayName, style = MaterialTheme.typography.titleLarge)
                        Text(
                            text = "@${currentUser.username} • ID ${currentUser.id}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    AvatarPalette.forEachIndexed { idx, swatch ->
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(swatch)
                                .border(
                                    width = if (colorIndex == idx) 3.dp else 0.dp,
                                    color = if (colorIndex == idx) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                    shape = CircleShape,
                                )
                                .clickable { colorIndex = idx }
                        )
                    }
                }

                val displayNameError = InputRules.displayNameError(displayName)
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { displayName = it },
                    label = { Text(stringResource(R.string.auth_display_name_label)) },
                    isError = displayNameError != null,
                    supportingText = displayNameError?.let { { Text(it) } },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = phone,
                    onValueChange = { phone = it },
                    label = { Text(stringResource(R.string.auth_phone_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = statusText,
                    onValueChange = { statusText = it },
                    label = { Text("Presence Status") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = bio,
                    onValueChange = { bio = it },
                    label = { Text(stringResource(R.string.auth_bio_label)) },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )

                Button(
                    onClick = { onUpdateProfile(displayName, phone, bio, statusText, colorIndex) },
                    enabled = displayNameError == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_profile_button"),
                ) {
                    Icon(Icons.Outlined.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Save Profile to SQLite")
                }
            }
        }

        // WebSocket & PostgreSQL Relay Bridge Card
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "WebSocket + PostgreSQL Bridge",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    WsStatusPill(state = wsConnectionState, onClick = {})
                }
                Text(
                    text = "Messages persist locally in Room SQLite immediately and transmit live JSON envelopes over OkHttp WebSocket when connected to your backend.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                // While retrying, the button offers Disconnect so the user can stop the retries.
                val isConnected = wsConnectionState is WsConnectionState.Connected ||
                    wsConnectionState is WsConnectionState.Connecting ||
                    wsConnectionState is WsConnectionState.Reconnecting
                val urlError = relayUrlError(wsUrlInput)
                OutlinedTextField(
                    value = wsUrlInput,
                    onValueChange = { wsUrlInput = it },
                    label = { Text("WebSocket Server Endpoint") },
                    placeholder = { Text("ws://127.0.0.1:8080/ws") },
                    isError = urlError != null && !isConnected,
                    supportingText = if (urlError != null && !isConnected) {
                        { Text(urlError) }
                    } else {
                        null
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { if (!isConnected && urlError == null) onConnectWebSocket(wsUrlInput) }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("ws_url_input"),
                )

                val socketNote = when (wsConnectionState) {
                    is WsConnectionState.Error -> wsConnectionState.message
                    is WsConnectionState.Reconnecting -> wsConnectionState.message
                    else -> null
                }
                if (socketNote != null) {
                    Text(
                        text = "Socket note: $socketNote",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Button(
                        onClick = {
                            if (isConnected) onDisconnectWebSocket() else onConnectWebSocket(wsUrlInput)
                        },
                        enabled = isConnected || urlError == null,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ws_connect_button"),
                    ) {
                        Text(
                            if (isConnected) stringResource(R.string.action_disconnect)
                            else stringResource(R.string.action_connect)
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenPostgresSchema,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("postgres_schema_button"),
                    ) {
                        Icon(Icons.Outlined.Storage, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Postgres SQL")
                    }
                }

                if (wsLogs.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Recent Wire Frames (${wsLogs.size})",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        TextButton(onClick = onClearWsLogs) {
                            Text("Clear")
                        }
                    }
                    wsLogs.take(6).forEach { log ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(
                                    text = "${log.direction} • ${log.frameType} • ${formatMessageTime(log.timestampMs)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = log.statusNote,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    text = log.payloadJson,
                                    fontFamily = JetBrainsMonoFontFamily,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Appearance & Account Actions
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Appearance", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = darkModePref == null,
                        onClick = { onSetDarkMode(null) },
                        label = { Text("System") },
                        leadingIcon = { Icon(Icons.Outlined.SettingsBrightness, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                    FilterChip(
                        selected = darkModePref == false,
                        onClick = { onSetDarkMode(false) },
                        label = { Text("Light") },
                        leadingIcon = { Icon(Icons.Outlined.LightMode, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                    FilterChip(
                        selected = darkModePref == true,
                        onClick = { onSetDarkMode(true) },
                        label = { Text("Dark") },
                        leadingIcon = { Icon(Icons.Outlined.DarkMode, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    )
                }

                HorizontalDivider()

                OutlinedButton(
                    onClick = onSignOut,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("sign_out_button"),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.action_sign_out))
                }
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}
