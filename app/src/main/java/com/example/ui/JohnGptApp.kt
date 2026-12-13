package com.example.ui

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Quiz
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.data.model.Conversation
import com.example.data.model.PdfProcessingStatus
import com.example.ui.auth.authorizeGoogleDriveReadonly
import com.example.ui.auth.extractDriveTokenFromIntent
import com.example.ui.auth.findActivity
import com.example.ui.components.PdfViewerDialog
import com.example.ui.screens.ExamGeneratorScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SourcesScreen
import com.example.ui.screens.SummarizerScreen
import com.example.ui.screens.TutorChatScreen
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.util.Calendar
import java.util.concurrent.TimeUnit

sealed interface AppRoute {
    @Serializable data object Chat : AppRoute
    @Serializable data object Sources : AppRoute
    @Serializable data object Exams : AppRoute
    @Serializable data object Summaries : AppRoute
    @Serializable data object Settings : AppRoute
}

private enum class HistoryBucket(val label: String) {
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    PREVIOUS_7_DAYS("Previous 7 Days"),
    OLDER("Older")
}

@OptIn(ExperimentalMaterial3WindowSizeClassApi::class, ExperimentalMaterial3Api::class)
@Composable
fun JohnGptApp(
    currentUser: FirebaseUser,
    viewModel: StudyViewModel,
    onSignOut: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val widthSizeClass = activity?.let { calculateWindowSizeClass(it).widthSizeClass }
        ?: WindowWidthSizeClass.Compact
    val isCompact = widthSizeClass == WindowWidthSizeClass.Compact

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    val themePreference by viewModel.themePreference.collectAsStateWithLifecycle()
    val driveFolderUrl by viewModel.driveFolderUrl.collectAsStateWithLifecycle()
    val sources by viewModel.sources.collectAsStateWithLifecycle()
    val conversationsState by viewModel.conversationsState.collectAsStateWithLifecycle()
    val chatUiState by viewModel.chatUiState.collectAsStateWithLifecycle()
    val messagesState by viewModel.activeMessagesState.collectAsStateWithLifecycle()
    val sourcesUiState by viewModel.sourcesUiState.collectAsStateWithLifecycle()
    val examsState by viewModel.examsState.collectAsStateWithLifecycle()
    val examUiState by viewModel.examUiState.collectAsStateWithLifecycle()
    val summariesState by viewModel.summariesState.collectAsStateWithLifecycle()
    val summaryUiState by viewModel.summaryUiState.collectAsStateWithLifecycle()
    val pdfViewerTarget by viewModel.pdfViewerTarget.collectAsStateWithLifecycle()
    val autoImportRequested by viewModel.autoImportRequested.collectAsStateWithLifecycle()

    val readyCount = remember(sources) {
        sources.count { it.status == PdfProcessingStatus.READY.name }
    }
    val conversations = (conversationsState as? DataState.Success)?.data.orEmpty()

    var renamingConversation by remember { mutableStateOf<Conversation?>(null) }
    var deletingConversation by remember { mutableStateOf<Conversation?>(null) }
    var pendingDriveUrl by remember { mutableStateOf<String?>(null) }

    val driveAuthLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val url = pendingDriveUrl ?: driveFolderUrl
        pendingDriveUrl = null
        val token = if (result.resultCode == Activity.RESULT_OK) {
            extractDriveTokenFromIntent(context, result.data)
        } else {
            null
        }
        viewModel.importFromGoogleDrive(url, token)
    }

    fun requestDriveImport(url: String) {
        val clean = url.trim()
        if (clean.isBlank()) return
        if (activity == null) {
            viewModel.importFromGoogleDrive(clean, null)
            return
        }
        authorizeGoogleDriveReadonly(
            activity = activity,
            onTokenReady = { token ->
                viewModel.importFromGoogleDrive(clean, token)
            },
            onResolutionRequired = { pendingIntent ->
                pendingDriveUrl = clean
                driveAuthLauncher.launch(
                    IntentSenderRequest.Builder(pendingIntent.intentSender).build()
                )
            },
            onFallbackWithoutToken = {
                viewModel.importFromGoogleDrive(clean, null)
            }
        )
    }

    LaunchedEffect(autoImportRequested) {
        if (autoImportRequested) {
            viewModel.consumeAutoImportRequest()
            requestDriveImport(driveFolderUrl)
        }
    }

    fun navigateTo(route: AppRoute) {
        navController.navigate(route) {
            popUpTo(AppRoute.Chat) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
        if (isCompact) {
            scope.launch { drawerState.close() }
        }
    }

    val isChatRoute = currentDestination?.hasRoute<AppRoute.Chat>() != false
    val isSourcesRoute = currentDestination?.hasRoute<AppRoute.Sources>() == true
    val isExamsRoute = currentDestination?.hasRoute<AppRoute.Exams>() == true
    val isSummariesRoute = currentDestination?.hasRoute<AppRoute.Summaries>() == true
    val isSettingsRoute = currentDestination?.hasRoute<AppRoute.Settings>() == true

    val activeTitle = when {
        isSourcesRoute -> "Sources"
        isExamsRoute -> "AI Exams"
        isSummariesRoute -> "Study Notes"
        isSettingsRoute -> "Settings"
        else -> "johnGPT"
    }

    val sidebarContent: @Composable () -> Unit = {
        StudySidebarContent(
            readySourcesCount = readyCount,
            totalSourcesCount = sources.size,
            conversations = conversations,
            activeConversationId = if (isChatRoute) chatUiState.activeConversationId else null,
            isChatSelected = isChatRoute,
            isSourcesSelected = isSourcesRoute,
            isExamsSelected = isExamsRoute,
            isSummariesSelected = isSummariesRoute,
            isSettingsSelected = isSettingsRoute,
            onNewChat = {
                viewModel.startNewChat()
                navigateTo(AppRoute.Chat)
            },
            onNavigate = { navigateTo(it) },
            onSelectConversation = { convId ->
                viewModel.selectConversation(convId)
                navigateTo(AppRoute.Chat)
            },
            onRequestRename = { renamingConversation = it },
            onRequestDelete = { deletingConversation = it }
        )
    }

    val mainScaffold: @Composable () -> Unit = {
        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    ),
                    navigationIcon = {
                        if (isCompact) {
                            IconButton(
                                onClick = { scope.launch { drawerState.open() } },
                                modifier = Modifier.testTag("open_drawer_button")
                            ) {
                                Icon(Icons.Outlined.Menu, contentDescription = "Open navigation menu")
                            }
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = activeTitle,
                                style = MaterialTheme.typography.titleLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (readyCount > 0) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                },
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { navigateTo(AppRoute.Sources) }
                            ) {
                                Text(
                                    text = "$readyCount/6 PDFs",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (readyCount > 0) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                viewModel.startNewChat()
                                navigateTo(AppRoute.Chat)
                            },
                            modifier = Modifier.testTag("topbar_new_chat_button")
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = "New chat")
                        }
                    }
                )
            }
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = AppRoute.Chat,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding)
            ) {
                composable<AppRoute.Chat> {
                    TutorChatScreen(
                        chatUiState = chatUiState,
                        messagesState = messagesState,
                        sources = sources,
                        sourcesUiState = sourcesUiState,
                        onSendMessage = viewModel::sendChatMessage,
                        onSelectTeachingMode = viewModel::setTeachingMode,
                        onRegenerate = viewModel::regenerateAnswer,
                        onFeedback = viewModel::setMessageFeedback,
                        onCitationClick = viewModel::openCitation,
                        onNavigateToSources = { navigateTo(AppRoute.Sources) },
                        onNavigateToExams = { navigateTo(AppRoute.Exams) },
                        onNavigateToSummaries = { navigateTo(AppRoute.Summaries) },
                        onDismissError = viewModel::dismissChatError
                    )
                }

                composable<AppRoute.Sources> {
                    SourcesScreen(
                        sources = sources,
                        uiState = sourcesUiState,
                        defaultDriveUrl = driveFolderUrl,
                        onImportDriveLink = { url -> requestDriveImport(url) },
                        onImportDeviceUris = { uris -> viewModel.importDevicePdfs(uris) },
                        onReplacePdf = { pdfId, uri ->
                            viewModel.importDevicePdfs(listOf(uri), replacePdfId = pdfId)
                        },
                        onRemovePdf = viewModel::removeSource,
                        onPreviewPdf = { source -> viewModel.openPdfViewer(source.pdfId, 1) },
                        onDismissError = viewModel::dismissSourcesError
                    )
                }

                composable<AppRoute.Exams> {
                    BackHandler(enabled = examUiState.activeExamId != null) {
                        viewModel.selectExam(null)
                    }
                    ExamGeneratorScreen(
                        sources = sources,
                        examsState = examsState,
                        uiState = examUiState,
                        onGenerateExam = viewModel::generateExam,
                        onSelectExam = viewModel::selectExam,
                        onSetAnswer = viewModel::setExamAnswer,
                        onSetQuestionIndex = viewModel::setExamQuestionIndex,
                        onSetLayoutMode = viewModel::setExamLayoutMode,
                        onSetReviewIncorrectOnly = viewModel::setReviewIncorrectOnly,
                        onSubmitExam = viewModel::submitExam,
                        onDeleteExam = viewModel::deleteExam,
                        onCitationClick = viewModel::openCitation
                    )
                }

                composable<AppRoute.Summaries> {
                    SummarizerScreen(
                        sources = sources,
                        summariesState = summariesState,
                        uiState = summaryUiState,
                        renderPdfPage = viewModel::renderPdfBitmap,
                        onGenerate = viewModel::generateSummaryOrPdfNotes,
                        onOpenSaved = viewModel::openSavedSummary,
                        onConvertToPdfNotes = viewModel::convertSummaryToPdfNotes,
                        onSavePdfToUri = viewModel::saveGeneratedPdfToUri,
                        onDeleteSummary = viewModel::deleteSummary,
                        onCitationClick = viewModel::openCitation,
                        onDismissError = viewModel::dismissSummaryError
                    )
                }

                composable<AppRoute.Settings> {
                    SettingsScreen(
                        currentUser = currentUser,
                        themePreference = themePreference,
                        defaultDriveUrl = driveFolderUrl,
                        sourcesCount = sources.size,
                        onSelectTheme = viewModel::setThemePreference,
                        onSaveDriveUrl = viewModel::saveDriveFolderUrl,
                        onClearPdfCache = viewModel::clearLocalPdfCache,
                        onSignOut = onSignOut
                    )
                }
            }
        }
    }

    if (isCompact) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.width(308.dp)
                ) {
                    sidebarContent()
                }
            },
            content = mainScaffold
        )
    } else {
        PermanentNavigationDrawer(
            drawerContent = {
                PermanentDrawerSheet(
                    drawerContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.width(300.dp)
                ) {
                    sidebarContent()
                }
            },
            content = mainScaffold
        )
    }

    pdfViewerTarget?.let { target ->
        PdfViewerDialog(
            target = target,
            renderPage = viewModel::renderPdfBitmap,
            onDismiss = viewModel::closePdfViewer
        )
    }

    renamingConversation?.let { conv ->
        RenameConversationDialog(
            initialTitle = conv.title,
            onDismiss = { renamingConversation = null },
            onConfirm = { newTitle ->
                viewModel.renameConversation(conv.id, newTitle)
                renamingConversation = null
            }
        )
    }

    deletingConversation?.let { conv ->
        AlertDialog(
            onDismissRequest = { deletingConversation = null },
            title = { Text("Delete chat?") },
            text = { Text("Delete \"${conv.title}\" and all its messages permanently?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteConversation(conv.id)
                        deletingConversation = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingConversation = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun StudySidebarContent(
    readySourcesCount: Int,
    totalSourcesCount: Int,
    conversations: List<Conversation>,
    activeConversationId: String?,
    isChatSelected: Boolean,
    isSourcesSelected: Boolean,
    isExamsSelected: Boolean,
    isSummariesSelected: Boolean,
    isSettingsSelected: Boolean,
    onNewChat: () -> Unit,
    onNavigate: (AppRoute) -> Unit,
    onSelectConversation: (String) -> Unit,
    onRequestRename: (Conversation) -> Unit,
    onRequestDelete: (Conversation) -> Unit
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }

    val groupedHistory = remember(conversations, searchQuery) {
        val q = searchQuery.trim()
        val filtered = if (q.isEmpty()) {
            conversations
        } else {
            conversations.filter {
                it.title.contains(q, ignoreCase = true) ||
                    it.lastMessagePreview.contains(q, ignoreCase = true)
            }
        }
        groupConversationsByTime(filtered)
    }

    Column(
        modifier = Modifier
            .fillMaxHeight()
            .padding(horizontal = 12.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoStories,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = "johnGPT",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            Text(
                text = "$readySourcesCount/6 PDFs",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Button(
            onClick = onNewChat,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("new_chat_button")
        ) {
            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("New Chat", style = MaterialTheme.typography.labelLarge)
        }

        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SidebarNavItem(
                label = "AI Tutor Chat",
                icon = Icons.Outlined.ChatBubbleOutline,
                selected = isChatSelected && activeConversationId == null,
                onClick = { onNavigate(AppRoute.Chat) },
                testTag = "nav_chat"
            )
            SidebarNavItem(
                label = "Sources ($totalSourcesCount/6)",
                icon = Icons.Outlined.Description,
                selected = isSourcesSelected,
                onClick = { onNavigate(AppRoute.Sources) },
                testTag = "nav_sources"
            )
            SidebarNavItem(
                label = "AI Exams",
                icon = Icons.Outlined.Quiz,
                selected = isExamsSelected,
                onClick = { onNavigate(AppRoute.Exams) },
                testTag = "nav_exams"
            )
            SidebarNavItem(
                label = "Summaries & PDF Notes",
                icon = Icons.Outlined.PictureAsPdf,
                selected = isSummariesSelected,
                onClick = { onNavigate(AppRoute.Summaries) },
                testTag = "nav_summaries"
            )
            SidebarNavItem(
                label = "Settings",
                icon = Icons.Outlined.Settings,
                selected = isSettingsSelected,
                onClick = { onNavigate(AppRoute.Settings) },
                testTag = "nav_settings"
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search chat history...", style = MaterialTheme.typography.bodySmall) },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(Icons.Outlined.Close, contentDescription = "Clear search", modifier = Modifier.size(16.dp))
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("history_search_input")
        )

        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (groupedHistory.isEmpty()) {
                item {
                    Text(
                        text = if (searchQuery.isBlank()) "No saved conversations yet." else "No matching chats.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp)
                    )
                }
            } else {
                groupedHistory.forEach { (bucket, itemsInBucket) ->
                    item(key = "header_${bucket.name}") {
                        Text(
                            text = bucket.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        )
                    }
                    items(itemsInBucket, key = { it.id }) { conv ->
                        ConversationHistoryRow(
                            conversation = conv,
                            selected = conv.id == activeConversationId,
                            onSelect = { onSelectConversation(conv.id) },
                            onRename = { onRequestRename(conv) },
                            onDelete = { onRequestDelete(conv) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SidebarNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    NavigationDrawerItem(
        label = { Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) },
        selected = selected,
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        colors = NavigationDrawerItemDefaults.colors(
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedIconColor = MaterialTheme.colorScheme.primary,
            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
            unselectedContainerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        modifier = Modifier
            .height(48.dp)
            .testTag(testTag)
    )
}

@Composable
private fun ConversationHistoryRow(
    conversation: Conversation,
    selected: Boolean,
    onSelect: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.surface
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)) else null,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onSelect)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 2.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = conversation.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (conversation.lastMessagePreview.isNotBlank()) {
                    Text(
                        text = conversation.lastMessagePreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = "Chat options",
                        modifier = Modifier.size(18.dp)
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Rename") },
                        leadingIcon = { Icon(Icons.Outlined.Edit, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            onRename()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(
                                Icons.Outlined.DeleteOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun RenameConversationDialog(
    initialTitle: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var text by remember(initialTitle) { mutableStateOf(initialTitle) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename chat") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                label = { Text("Title") },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text.trim()) },
                enabled = text.isNotBlank()
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

private fun groupConversationsByTime(
    conversations: List<Conversation>
): List<Pair<HistoryBucket, List<Conversation>>> {
    val startOfToday = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val startOfYesterday = startOfToday - TimeUnit.DAYS.toMillis(1)
    val startOfWeek = startOfToday - TimeUnit.DAYS.toMillis(7)

    val grouped = conversations.groupBy { conv ->
        val tsMs = (conv.updatedAt ?: conv.createdAt)?.toDate()?.time ?: System.currentTimeMillis()
        when {
            tsMs >= startOfToday -> HistoryBucket.TODAY
            tsMs >= startOfYesterday -> HistoryBucket.YESTERDAY
            tsMs >= startOfWeek -> HistoryBucket.PREVIOUS_7_DAYS
            else -> HistoryBucket.OLDER
        }
    }
    return HistoryBucket.entries.mapNotNull { bucket ->
        grouped[bucket]?.takeIf { it.isNotEmpty() }?.let { bucket to it }
    }
}
