package com.miniichat.ui

import com.miniichat.util.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.miniichat.ChatViewModel
import com.miniichat.R
import com.miniichat.data.ProviderConfig
import kotlinx.coroutines.launch

private enum class Screen { Chat, Settings, Providers, ProviderEdit, Assistants, Speech, NpuTest, Wiki, Note, Export, ExportTargets,
    Templates, Vocabulary, LocalModels, Today, Connections, Mail, Plan, Project, KaneoSync, Home, MailAccounts, ErrorLog }

/** The top-level tabs; everything else opens over them. */
private val TabScreens = setOf(Screen.Home, Screen.Today, Screen.Mail, Screen.Wiki)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(vm: ChatViewModel) {
    val scope = rememberCoroutineScope()
    var screen by rememberSaveable { mutableStateOf(Screen.Home) }
    var showModelPicker by rememberSaveable { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<ProviderConfig?>(null) }

    androidx.activity.compose.BackHandler(enabled = showModelPicker) {
        showModelPicker = false
    }
    var settingsPage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var settingsBack by rememberSaveable { mutableStateOf(Screen.Home) }
    fun openSettings() { if (screen != Screen.Settings) settingsBack = screen; settingsPage = null; screen = Screen.Settings }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Settings) {
        screen = settingsBack
    }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Providers) {
        screen = Screen.Settings
    }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.ProviderEdit) {
        screen = Screen.Providers
    }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Assistants) {
        screen = Screen.Settings
    }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.NpuTest) { screen = Screen.Speech }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Speech) {
        screen = Screen.Settings
    }
    var showTemplatePicker by rememberSaveable { mutableStateOf(false) }
    var settingsReturn by rememberSaveable { mutableStateOf(Screen.Settings) }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Templates || screen == Screen.Vocabulary ||
        screen == Screen.LocalModels) { screen = settingsReturn }

    // ── wiki navigation state ──
    var noteId by rememberSaveable { mutableStateOf<String?>(null) }
    var noteBackStack by rememberSaveable { mutableStateOf(listOf<String>()) }
    var noteReturn by rememberSaveable { mutableStateOf(Screen.Wiki) }
    var wikiFolder by rememberSaveable { mutableStateOf("") }
    var wikiQuery by rememberSaveable { mutableStateOf("") }
    var exportPreselect by rememberSaveable { mutableStateOf(listOf<String>()) }
    var exportReturn by rememberSaveable { mutableStateOf(Screen.Wiki) }
    var exportTargetsReturn by rememberSaveable { mutableStateOf(Screen.Export) }

    fun openNote(id: String, from: Screen) {
        if (screen == Screen.Note && noteId != null && noteId != id) noteBackStack = noteBackStack + noteId!!
        else if (screen != Screen.Note) { noteBackStack = emptyList(); noteReturn = from }
        noteId = id
        screen = Screen.Note
    }
    fun closeNote() {
        val prev = noteBackStack.lastOrNull()
        if (prev != null) { noteBackStack = noteBackStack.dropLast(1); noteId = prev }
        else screen = noteReturn
    }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Wiki) { screen = Screen.Home }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Note) { closeNote() }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Export) { screen = exportReturn }

    // ── projects navigation state ──
    var editingItem by remember { mutableStateOf<com.miniichat.projects.ProjectItem?>(null) }
    var editingIsNew by remember { mutableStateOf(false) }
    var renamingProject by remember { mutableStateOf<com.miniichat.projects.Project?>(null) }
    var deletingProject by remember { mutableStateOf<com.miniichat.projects.Project?>(null) }
    // a project opens its own screen: Tasks · Chats · Files, with a chat bar at the bottom
    var projectScreenId by rememberSaveable { mutableStateOf<String?>(null) }
    var projectTab by rememberSaveable { mutableStateOf(ProjectTab.TASKS) }
    var projectReturn by rememberSaveable { mutableStateOf(Screen.Home) }
    fun openProject(id: String, tab: ProjectTab? = null) {
        if (screen != Screen.Project) projectReturn = if (screen in TabScreens) screen else Screen.Home
        if (projectScreenId != id) projectTab = ProjectTab.TASKS
        tab?.let { projectTab = it }
        projectScreenId = id
        screen = Screen.Project
    }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Project) { screen = projectReturn }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Today) { screen = Screen.Home }

    // ── back in the chat: return to where the chat was opened from, otherwise ask for a second press ──
    var chatReturn by rememberSaveable { mutableStateOf<Screen?>(null) }
    /** Open (or start) a chat of the project; back returns to the project screen. */
    fun talkToProject(id: String, record: Boolean = false, fresh: Boolean = false) {
        if (fresh) vm.startProjectChat(id) else vm.openProjectHome(id, record)
        chatReturn = Screen.Project
        screen = Screen.Chat
    }
    var exitArmed by remember { mutableStateOf(false) }
    val backCtx = androidx.compose.ui.platform.LocalContext.current
    // back in a chat: where it was opened from, otherwise its project's chats
    fun chatBack() {
        val back = chatReturn
        chatReturn = null
        val pid = vm.conversations.value.firstOrNull { it.id == vm.activeId.value }?.projectId
        when {
            back != null -> screen = back
            pid != null -> { openProject(pid, ProjectTab.CHATS); projectReturn = Screen.Home }
            else -> screen = Screen.Home
        }
    }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Chat && !showModelPicker) { chatBack() }
    // on the Projects tab, back twice leaves the app
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Home && !exitArmed) {
        exitArmed = true
        vm.showToast(backCtx.getString(R.string.back_again_to_exit))
        scope.launch { kotlinx.coroutines.delay(2500); exitArmed = false }
    }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.ExportTargets) { screen = exportTargetsReturn }

    val conversations by vm.conversations.collectAsState()
    val activeId by vm.activeId.collectAsState()
    val settings by vm.settings.collectAsState()
    val providers by vm.providers.collectAsState()
    val isStreaming by vm.isStreaming.collectAsState()
    val streamingOverlay by vm.streamingOverlay.collectAsState()
    val error by vm.error.collectAsState()
    val toast by vm.toast.collectAsState()
    val fetchingId by vm.fetchingModelsFor.collectAsState()
    val transcription by vm.transcription.collectAsState()
    val draft by vm.draft.collectAsState()
    val installedModels by vm.modelManager.installed.collectAsState()
    val systemSpeech by com.miniichat.whisper.SystemSpeech.state.collectAsState()
    val hasSpeechModel = (settings.whisperModel.isNotBlank() && settings.whisperModel in installedModels) ||
        systemSpeech is com.miniichat.whisper.SystemSpeech.State.Ready
    val wikiIndex by vm.wikiIndex.collectAsState()
    val wikiFolders by vm.wikiFolders.collectAsState()
    val aiLink by vm.aiLink.collectAsState()
    val exportRun by vm.exportRun.collectAsState()
    val projects by vm.projects.collectAsState()
    val projectItems by vm.projectItems.collectAsState()
    val openProjectRequest by vm.openProject.collectAsState()
    val pendingEmail by vm.pendingEmail.collectAsState()
    val pendingBundle by vm.pendingBundle.collectAsState()
    val mcpServers by vm.mcpServers.collectAsState()
    val syncing by vm.syncing.collectAsState()
    val clientCert by vm.connections.clientCert.collectAsState()
    val toolApproval by vm.toolApproval.collectAsState()
    val browserRequest by vm.browserRequest.collectAsState()
    val appCtx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(browserRequest) {
        browserRequest?.let { url ->
            vm.consumeBrowserRequest()
            runCatching { appCtx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                .onFailure { vm.showToast(it.message ?: tr("No browser", "Kein Browser")) }
        }
    }
    val gatewayLogin by vm.gatewayLogin.collectAsState()
    val links by vm.links.collectAsState()
    links?.let { l ->
        val linkProjects by vm.projectStore.projects.collectAsState()
        ProjectLinksDialog(l, linkProjects.filter { !it.archived }, onSet = vm::setProjectTarget, onRetry = { vm.retryLinks(it) },
            onLoadPages = vm::loadOutlinePages, onClose = { vm.closeLinks() })
    }
    // after the dialog above: the login opens on top of it
    gatewayLogin?.let { r ->
        if (r.window) GatewayLoginDialog(r.url, clientCert, check = { page -> vm.checkGatewayWindow(r.url, page) }) { ok -> vm.finishGatewayLogin(ok) }
        else CompanyLoginDialog(r, onSubmit = { u, pw, code -> vm.submitGatewayLogin(u, pw, code) },
            onWindow = { vm.openGatewayLoginWindow() }, onCancel = { vm.finishGatewayLogin(false) })
    }
    val companyLoginUser by vm.connections.authentikUser.collectAsState()
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Connections) { screen = Screen.Settings }
    var mailAccountsReturn by rememberSaveable { mutableStateOf(Screen.Settings) }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.MailAccounts) { screen = mailAccountsReturn }
    val mailAccounts by vm.mailAccounts.collectAsState()
    val mailHeaders by vm.mailHeaders.collectAsState()
    val mailBusy by vm.mailBusy.collectAsState()
    val plan by vm.plan.collectAsState()
    val planRun by vm.planRun.collectAsState()
    var planProjectId by rememberSaveable { mutableStateOf<String?>(null) }
    var mailReturn by rememberSaveable { mutableStateOf(Screen.Home) }
    fun openMail() { if (screen != Screen.Mail) mailReturn = if (screen in TabScreens) Screen.Home else screen; screen = Screen.Mail }
    var planReturn by rememberSaveable { mutableStateOf(Screen.Home) }
    fun openPlan(pid: String) { vm.loadPlan(pid); planProjectId = pid; planReturn = screen; screen = Screen.Plan }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Mail) { screen = mailReturn }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.Plan) { screen = planReturn }
    val mailActions = MailActions(
        onSave = { vm.saveMailAccount(it) },
        onDelete = { vm.deleteMailAccount(it) },
        onTest = { vm.testMailAccount(it) },
        onFetch = { vm.fetchMail(it) },
        onAssign = { keys, pid, dl -> vm.assignMail(keys, pid, dl) },
        onClearUnassigned = { vm.clearUnassignedMail() },
        onIgnore = { vm.ignoreMail(it) },
        onOpenNote = { openNote(it, Screen.Mail) },
        onOpenAccounts = { mailAccountsReturn = screen; screen = Screen.MailAccounts }
    )
    var emailTargetProject by rememberSaveable { mutableStateOf<String?>(null) }
    val emailPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        val pid = emailTargetProject
        emailTargetProject = null
        // the import runs as a chat in the project (the AI picks up its tasks)
        if (uri != null && pid != null) {
            vm.importEmailUri(uri, pid)
            if (screen == Screen.Project) chatReturn = Screen.Project
            screen = Screen.Chat
        }
    }
    // Outline export (zip / textpack): "" = into the wiki, else the project id
    var bundleTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val bundlePicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        val target = bundleTarget
        bundleTarget = null
        if (uri != null && target != null) vm.importOutline(uri, target.ifBlank { null })
    }
    fun pickBundle(target: String) {
        bundleTarget = target
        bundlePicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*"))
    }
    LaunchedEffect(openProjectRequest) {
        openProjectRequest?.let { id ->
            vm.consumeOpenProject()
            if (id.isBlank()) screen = Screen.Today else openProject(id)
        }
    }
    val openNoteRequest by vm.openNote.collectAsState()
    LaunchedEffect(openNoteRequest) {
        openNoteRequest?.let { id ->
            vm.consumeOpenNote()
            openNote(id, if (screen == Screen.Note) noteReturn else screen)
        }
    }
    val chatMarkdownActions = MarkdownActions(
        onWikiLink = { target, _ -> wikiIndex.resolve(target)?.let { openNote(it.id, Screen.Chat) } },
        linkExists = { wikiIndex.resolve(it) != null },
        onTag = { t -> wikiQuery = "#$t"; screen = Screen.Wiki },
        resolveAsset = { vm.wikiStore.assetFile(it) },
        onOpenDocument = { vm.openDocumentFile(it) }
    )
    fun openAppLink(url: String) {
        val chatId = url.removePrefix("miniichat://chat/").substringBefore('/').takeIf { url.startsWith("miniichat://chat/") }
        if (chatId != null) {
            if (conversations.any { it.id == chatId }) {
                if (screen != Screen.Chat) chatReturn = screen
                vm.openConversation(chatId); screen = Screen.Chat
            }
            else vm.showToast(tr("The source chat was deleted", "Der Ursprungs-Chat wurde gelöscht"))
        }
    }
    val savedMessageIds = remember(wikiIndex, activeId) {
        wikiIndex.notes.mapNotNull { n ->
            n.source.removePrefix("chat:").takeIf { n.source.startsWith("chat:${activeId}/") }?.substringAfter('/')
        }.toSet()
    }

    val activeConv = conversations.firstOrNull { it.id == activeId }
    val activeProject = activeConv?.projectId?.let { pid -> projects.firstOrNull { it.id == pid } }
    val activeProjectNotes = remember(wikiIndex, activeProject) {
        activeProject?.let { vm.projectNotes(it, wikiIndex.notes) } ?: emptyList()
    }
    val recordRequest by vm.recordRequest.collectAsState()
    // Kaneo sync review: opens over whatever screen started it and returns there
    val kaneoReview by vm.kaneoReview.collectAsState()
    var kaneoReturn by rememberSaveable { mutableStateOf(Screen.Home) }
    LaunchedEffect(kaneoReview != null) {
        if (kaneoReview != null && screen != Screen.KaneoSync) { kaneoReturn = screen; screen = Screen.KaneoSync }
        else if (kaneoReview == null && screen == Screen.KaneoSync) screen = kaneoReturn
    }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.KaneoSync) { vm.closeKaneoReview() }

    fun projectCallbacks(p: com.miniichat.projects.Project?, from: Screen) = ProjectCallbacks(
        onToggle = { vm.toggleItem(it) },
        onEditItem = { editingItem = it; editingIsNew = false },
        onOpenNote = { openNote(it, from) },
        onOpenChat = { if (from == Screen.Project) chatReturn = Screen.Project; vm.openConversation(it); screen = Screen.Chat },
        onOpenToday = { screen = Screen.Today },
        onChooseProject = { openProject(it) },
        onOpenPage = { p?.let { openNote(it.id, from) } },
        onAddItem = {
            p?.let { pr ->
                editingItem = com.miniichat.projects.ProjectItem(
                    id = com.miniichat.projects.ProjectItem.newId(com.miniichat.projects.ItemKind.TASK),
                    projectId = pr.id, kind = com.miniichat.projects.ItemKind.TASK, title = "")
                editingIsNew = true
            }
        },
        onRename = { renamingProject = p },
        onExport = {
            p?.let { pr ->
                exportPreselect = listOf(pr.id) + vm.projectNotes(pr, wikiIndex.notes).map { it.id }
                exportReturn = from; screen = Screen.Export
            }
        },
        onImportEmail = {
            p?.let { pr ->
                emailTargetProject = pr.id
                emailPicker.launch(arrayOf("message/rfc822", "text/plain", "application/octet-stream", "*/*"))
            }
        },
        onImportOutline = { p?.let { pickBundle(it.id) } },
        onOpenMail = { openMail() },
        onDownloadMail = { p?.let { vm.downloadProjectMail(it.id) } },
        onOpenPlan = { p?.let { openPlan(it.id) } },
        onArchive = { p?.let { vm.setProjectArchived(it.id, !it.archived) } },
        onDelete = { deletingProject = p },
        onOpenProject = { p?.let { openProject(it.id) } }
    )
    val templates by vm.templates.collectAsState()
    val templateLanguage by vm.templateLanguage.collectAsState()
    val vocabulary by vm.vocabulary.collectAsState()
    val allProviders by vm.allProviders.collectAsState()
    val streamPhase by vm.streamPhase.collectAsState()
    val localModels by vm.localModelManager.installed.collectAsState()
    val activeTemplateId = activeConv?.templateId ?: settings.activeTemplateId
    val activeTemplate = templates.firstOrNull { it.id == activeTemplateId }
    fun openSub(target: Screen, from: Screen) { settingsReturn = from; screen = target }
    val activeProvider = allProviders.firstOrNull { it.id == settings.activeProviderId }
    val assistants by vm.assistants.collectAsState()

    // new chat / new project / chat menu dialogs
    var showNewChat by rememberSaveable { mutableStateOf(false) }
    var newProjectPrompt by rememberSaveable { mutableStateOf(0) }   // 0 none, 1 open its screen, 2 start a chat in it
    var renamingChat by remember { mutableStateOf<com.miniichat.data.Conversation?>(null) }
    var movingChat by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingChat by remember { mutableStateOf<com.miniichat.data.Conversation?>(null) }
    val todayCount = remember(projectItems, projects) { todayEntries(projectItems, projects).size }
    val mailCount = mailHeaders.count { it.projectId == null && !it.ignored }

    @Composable
    fun Tabbed(content: @Composable () -> Unit) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                androidx.compose.runtime.CompositionLocalProvider(LocalInTabs provides true) { content() }
            }
            HomeBottomBar(
                tab = when (screen) { Screen.Today -> HomeTab.TODAY; Screen.Mail -> HomeTab.MAIL; Screen.Wiki -> HomeTab.WIKI; else -> HomeTab.PROJECTS },
                todayCount = todayCount,
                mailCount = mailCount
            ) { t ->
                screen = when (t) {
                    HomeTab.PROJECTS -> Screen.Home
                    HomeTab.TODAY -> Screen.Today
                    HomeTab.MAIL -> { mailReturn = Screen.Home; Screen.Mail }
                    HomeTab.WIKI -> Screen.Wiki
                }
            }
        }
    }

    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(toast) {
        toast?.let {
            snackbar.showSnackbar(it, duration = SnackbarDuration.Short)
            vm.clearToast()
        }
    }

    // quick menu: swipe in from the left edge on the main screens
    val quickMenu = androidx.compose.material3.rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    androidx.activity.compose.BackHandler(enabled = quickMenu.isOpen) { scope.launch { quickMenu.close() } }
    androidx.activity.compose.BackHandler(enabled = screen == Screen.ErrorLog) { screen = Screen.Settings }
    fun go(target: Screen) {
        scope.launch { quickMenu.close() }
        if (target == Screen.Mail) mailReturn = Screen.Home
        if (target == Screen.Settings) openSettings() else screen = target
    }
    androidx.compose.material3.ModalNavigationDrawer(
        drawerState = quickMenu,
        gesturesEnabled = quickMenu.isOpen || screen in TabScreens || screen == Screen.Chat || screen == Screen.Project,
        drawerContent = {
            QuickMenu(
                current = screen.name,
                todayCount = todayCount,
                mailCount = mailCount,
                onProjects = { go(Screen.Home) },
                onToday = { go(Screen.Today) },
                onMail = { go(Screen.Mail) },
                onWiki = { go(Screen.Wiki) },
                onNewChat = { scope.launch { quickMenu.close() }; showNewChat = true },
                onSettings = { go(Screen.Settings) }
            )
        }
    ) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        when (screen) {
            Screen.Chat -> {
                    ChatScreen(
                        conversation = activeConv,
                        settings = settings,
                        activeProvider = activeProvider,
                        isStreaming = isStreaming,
                        streamingOverlay = streamingOverlay,
                        onBack = { chatBack() },
                        onSend = { text, atts -> vm.sendMessage(text, atts) },
                        onStop = { vm.stopStreaming() },
                        onRegenerate = { vm.regenerate() },
                        onRegenerateFrom = { msgId -> vm.regenerateFrom(msgId) },
                        onDeleteMessage = { msgId -> vm.deleteMessage(msgId) },
                        onEditMessage = { msgId, newText -> vm.editMessage(msgId, newText) },
                        onOpenSettings = { openSettings() },
                        onPickModel = {
                            if (allProviders.isEmpty()) {
                                editingProvider = null
                                screen = Screen.ProviderEdit
                            } else showModelPicker = true
                        },
                        transcription = transcription,
                        draft = draft,
                        draftKey = vm.draftKey(activeId),
                        onDraftTextChange = { vm.setDraftText(it) },
                        onDraftAttachmentsChange = { vm.setDraftAttachments(it) },
                        onSendDraft = { vm.sendDraft() },
                        hasSpeechModel = hasSpeechModel,
                        onRecordingFinished = { rec, tr -> vm.onRecordingFinished(rec, tr) },
                        onImportAudio = { uri -> vm.importAudio(uri) },
                        onAttachFile = { uri -> vm.attachFile(uri) },
                        onOpenAttachment = { vm.openAttachment(it) },
                        onOpenSource = { s ->
                            val id = s.id.substringAfter(':')
                            when (s.id.substringBefore(':')) {
                                "note" -> if (wikiIndex.byId[id] != null) openNote(id, Screen.Chat) else vm.showToast(backCtx.getString(R.string.search_source_gone))
                                "chat" -> if (conversations.any { it.id == id }) vm.openConversation(id) else vm.showToast(backCtx.getString(R.string.search_source_gone))
                                "item", "project" -> id.substringBefore('/').let { pid ->
                                    if (projects.any { it.id == pid }) openProject(pid) else vm.showToast(backCtx.getString(R.string.search_source_gone))
                                }
                                else -> vm.openSourceFile(s)
                            }
                        },
                        onTranscribe = { vm.transcribe(it) },
                        onCancelTranscription = { vm.cancelTranscription() },
                        onSaveToWiki = { vm.saveMessageToWiki(it) },
                        markdownActions = chatMarkdownActions,
                        onOpenWiki = { screen = Screen.Wiki },
                        onAccept = { vm.acceptReply(it) },
                        onReject = { id, fb -> vm.rejectReply(id, fb) },
                        savedMessageIds = savedMessageIds,
                        onOpenSavedNote = { msgId ->
                            wikiIndex.notes.firstOrNull { it.source == "chat:$activeId/$msgId" }?.let { openNote(it.id, Screen.Chat) }
                        },
                        template = activeTemplate,
                        templates = templates,
                        onPickTemplate = { showTemplatePicker = true },
                        onChooseTemplate = { vm.selectTemplate(it) },
                        streamPhase = streamPhase,
                        onResendPrompt = { vm.resendLastPrompt() },
                        onEditPrompt = { vm.editLastPrompt() },
                        onOpenSpeechSettings = { screen = Screen.Speech },
                        vocabTerms = vocabulary.map { it.term },
                        projectLabel = activeConv?.projectId?.let { pid -> projects.firstOrNull { it.id == pid } }
                            ?.let { "${it.icon} ${it.title}" },
                        onOpenProject = { activeConv?.projectId?.let { openProject(it) } },
                        onSetChangesUndone = { id, u -> vm.setChangesUndone(id, u) },
                        projectOverview = activeProject?.takeIf { activeConv?.messages.isNullOrEmpty() }?.let { p ->
                            ProjectOverview(
                                project = p,
                                items = projectItems.filter { it.projectId == p.id },
                                notes = activeProjectNotes,
                                chats = conversations.filter { it.projectId == p.id },
                                mails = mailHeaders.filter { it.projectId == p.id },
                                hasPlan = remember(p.id, plan) { vm.hasPlan(p.id) },
                                mailBusy = mailBusy != null
                            )
                        },
                        projectCallbacks = projectCallbacks(activeProject, Screen.Chat),
                        todayEntries = remember(projectItems, projects) { todayEntries(projectItems, projects) },
                        onSyncNow = if (mcpServers.any { it.syncs && it.enabled }) ({ vm.syncNow() }) else null,
                        syncing = syncing,
                        chipProjects = remember(projects) { projects.filter { !it.archived } },
                        recordRequest = recordRequest,
                        onRecordRequestHandled = { vm.consumeRecordRequest() },
                        onMoveChat = activeConv?.let { c -> { movingChat = c.id } },
                        onRenameChat = activeConv?.let { c -> { renamingChat = c } },
                        onArchiveChat = activeConv?.let { c -> { vm.archiveConversation(c.id); chatBack() } },
                        onDeleteChat = activeConv?.let { c -> { deletingChat = c } },
                        isInbox = activeConv?.projectId == com.miniichat.projects.INBOX_ID
                    )
            }
            Screen.Home -> Tabbed {
                ProjectsHome(
                    projects = projects,
                    items = projectItems,
                    chats = conversations,
                    cb = projectCallbacks(null, Screen.Home),
                    onOpenProject = { openProject(it) },
                    onOpenInbox = { openProject(com.miniichat.projects.INBOX_ID, ProjectTab.CHATS) },
                    onOpenChat = { chatReturn = Screen.Home; vm.openConversation(it); screen = Screen.Chat },
                    onNewProject = { newProjectPrompt = 1 },
                    onNewChat = { showNewChat = true },
                    onOpenSettings = { openSettings() }
                )
            }
            Screen.ErrorLog -> ErrorLogScreen(onBack = { screen = Screen.Settings })
            Screen.MailAccounts -> {
                MailAccountsScreen(mailAccounts, mailActions, onBack = { screen = mailAccountsReturn })
            }
            Screen.Settings -> {
                SettingsScreen(
                    settings = settings,
                    providers = providers,
                    assistants = assistants,
                    onBack = { screen = settingsBack },
                    onChange = { vm.updateSettings(it) },
                    onOpenProviders = { screen = Screen.Providers },
                    onOpenAssistants = { screen = Screen.Assistants },
                    onOpenSpeech = { screen = Screen.Speech },
                    onOpenExportTargets = { exportTargetsReturn = Screen.Settings; screen = Screen.ExportTargets },
                    onOpenConnections = { screen = Screen.Connections },
                    onOpenMailAccounts = { mailAccountsReturn = Screen.Settings; screen = Screen.MailAccounts },
                    onOpenErrorLog = { screen = Screen.ErrorLog },
                    onOpenTemplates = { openSub(Screen.Templates, Screen.Settings) },
                    onOpenVocabulary = { openSub(Screen.Vocabulary, Screen.Settings) },
                    onOpenLocalModels = { openSub(Screen.LocalModels, Screen.Settings) },
                    templateCount = templates.size,
                    vocabCount = vocabulary.size,
                    localModels = localModels.sorted(),
                    connectionsSummary = mcpServers.joinToString(" · ") { it.name },
                    mailSummary = mailAccounts.joinToString(" · ") { it.label },
                    searchSection = {
                        val search by vm.searchState.collectAsState()
                        SearchSection(settings.searchInChat, { on -> vm.updateSettings { it.copy(searchInChat = on) } }, search,
                            vm.embeddingModels, onReadAll = { vm.readAllIntoSearchIndex() }, onRebuild = { vm.rebuildSearchIndex() })
                    },
                    page = settingsPage,
                    onPage = { settingsPage = it }
                )
            }
            Screen.Templates -> {
                TemplatesScreen(
                    templates = templates,
                    onBack = { screen = settingsReturn },
                    onUpsert = { vm.upsertTemplate(it) },
                    onDelete = { vm.deleteTemplate(it) },
                    onReset = { vm.resetTemplate(it) },
                    language = templateLanguage,
                    languageSetting = settings.templateLanguage,
                    onLanguageChange = { v -> vm.updateSettings { it.copy(templateLanguage = v) } }
                )
            }
            Screen.Vocabulary -> {
                VocabularyScreen(
                    entries = vocabulary,
                    audioDir = vm.vocabStore.dir,
                    hasSpeechModel = hasSpeechModel,
                    defaultLanguage = settings.whisperLanguage,
                    onBack = { screen = settingsReturn },
                    onUpsert = { vm.upsertVocab(it) },
                    onDelete = { vm.deleteVocab(it) },
                    onImport = { vm.importVocab(it) },
                    onUpdateVariant = { id, v -> vm.updateVocabVariant(id, v) },
                    onDeleteVariant = { id, v -> vm.deleteVocabVariant(id, v) },
                    onRecorded = { id, lang, wav, done -> vm.addRecordedVariant(id, lang, wav, done) }
                )
            }
            Screen.LocalModels -> {
                LocalModelsScreen(
                    settings = settings,
                    manager = vm.localModelManager,
                    onBack = { screen = settingsReturn },
                    onChange = { vm.updateSettings(it) },
                    onUseModel = { file ->
                        vm.selectModel(com.miniichat.llm.LocalLlm.PROVIDER_ID, file)
                        vm.showToast(tr("On-device model selected for chat", "Modell auf dem Gerät für den Chat ausgewählt"))
                    },
                    onUnload = { vm.unloadLocalModel() }
                )
            }
            Screen.Wiki -> Tabbed {
                WikiScreen(
                    index = wikiIndex,
                    explicitFolders = wikiFolders,
                    folder = wikiFolder,
                    onFolderChange = { wikiFolder = it },
                    query = wikiQuery,
                    onQueryChange = { wikiQuery = it },
                    onBack = { screen = Screen.Home },
                    onOpenNote = { openNote(it, Screen.Wiki) },
                    onCreateNote = { t, f -> vm.createNote(t, f) },
                    onCreateFolder = { vm.createFolder(it) },
                    onRenameFolder = { a, b -> vm.renameFolder(a, b) },
                    onDeleteFolder = { vm.deleteFolder(it) },
                    onMoveNote = { id, f -> vm.moveNote(id, f) },
                    onDeleteNote = { vm.deleteNote(it) },
                    onAutoLinkAll = { vm.autoLinkAll() },
                    onExport = { exportPreselect = emptyList(); exportReturn = Screen.Wiki; screen = Screen.Export },
                    onImportOutline = { pickBundle("") }
                )
            }
            Screen.Note -> {
                val note = noteId?.let { wikiIndex.byId[it] }
                if (note == null) {
                    LaunchedEffect(noteId, wikiIndex) {
                        // note may still be loading right after creation; give up if it vanished
                        kotlinx.coroutines.delay(400)
                        if (noteId?.let { vm.wikiStore.get(it) } == null) closeNote()
                    }
                } else {
                    NoteScreen(
                        note = note,
                        index = wikiIndex,
                        explicitFolders = wikiFolders,
                        assetResolver = { vm.wikiStore.assetFile(it) },
                        onOpenDocument = { vm.openDocumentFile(it) },
                        aiLink = aiLink,
                        onBack = { closeNote() },
                        onSave = { vm.saveNote(it) },
                        onOpenNote = { openNote(it, noteReturn) },
                        onCreateLinkedNote = { t -> vm.createNote(t, note.folder) },
                        onTag = { t -> wikiQuery = "#$t"; screen = Screen.Wiki },
                        onToggleTask = { line, c -> vm.toggleTask(note.id, line, c) },
                        onAutoLink = { vm.autoLinkNote(note.id) },
                        onAiLinks = { vm.requestAiLinks(note.id) },
                        onDismissAi = { vm.dismissAiLinks() },
                        onApplyAi = { acc, tg, fo, al, st -> vm.applyAiLinks(acc, tg, fo, al, st) },
                        onDelete = { vm.deleteNote(note.id); closeNote() },
                        onExport = { exportPreselect = listOf(note.id); exportReturn = Screen.Note; screen = Screen.Export },
                        onAppLink = { openAppLink(it) },
                        onContinueInChat = {
                            chatReturn = Screen.Note
                            if (projects.any { it.id == note.id }) vm.openProjectHome(note.id) else vm.continueNoteInChat(note.id)
                            screen = Screen.Chat
                        }
                    )
                }
            }
            Screen.KaneoSync -> {
                kaneoReview?.let { ui ->
                    KaneoSyncScreen(
                        ui = ui,
                        projects = projects,
                        onApply = { vm.applyKaneoReview(it) },
                        onRetry = { vm.startKaneoReview(ui.serverId, ui.focus) },
                        onClose = { vm.closeKaneoReview() }
                    )
                } ?: LaunchedEffect(Unit) { screen = kaneoReturn }
            }
            Screen.Project -> {
                val pr = projectScreenId?.let { id -> projects.firstOrNull { it.id == id } }
                if (pr == null) { LaunchedEffect(Unit) { screen = projectReturn } } else {
                    val prNotes = remember(wikiIndex, pr) { vm.projectNotes(pr, wikiIndex.notes) }
                    ProjectScreen(
                        data = ProjectOverview(
                            project = pr,
                            items = projectItems.filter { it.projectId == pr.id },
                            notes = prNotes,
                            chats = conversations.filter { it.projectId == pr.id && !it.archived },
                            mails = mailHeaders.filter { it.projectId == pr.id },
                            hasPlan = remember(pr.id, plan) { vm.hasPlan(pr.id) },
                            mailBusy = mailBusy != null
                        ),
                        cb = projectCallbacks(pr, Screen.Project),
                        tab = projectTab,
                        onTab = { projectTab = it },
                        onBack = { screen = projectReturn },
                        onTalk = { record -> talkToProject(pr.id, record) },
                        onNewChat = { talkToProject(pr.id, fresh = true) },
                        onSyncKaneo = if (mcpServers.any { it.enabled && it.kind == com.miniichat.mcp.McpKind.KANEO }) ({ vm.startKaneoReview(focus = pr.id) }) else null
                    )
                }
            }
            Screen.Today -> Tabbed {
                TodayScreen(
                    projects = projects,
                    items = projectItems,
                    onBack = { screen = Screen.Home },
                    onToggle = { vm.toggleItem(it) },
                    onEditItem = { editingItem = it; editingIsNew = false },
                    onAdd = { record -> vm.openInbox(record); chatReturn = Screen.Today; screen = Screen.Chat }
                )
            }
            Screen.Export -> {
                ExportScreen(
                    index = wikiIndex,
                    preselected = exportPreselect.toSet(),
                    exportRun = exportRun,
                    onBack = { screen = exportReturn },
                    buildBundle = { ids, o -> vm.buildExportBundle(ids, o) },
                    onExportToTarget = { t, ids, o -> vm.exportToTarget(t, ids, o) },
                    onClearRun = { vm.clearExportRun() },
                    onOpenTargets = { exportTargetsReturn = Screen.Export; screen = Screen.ExportTargets }
                )
            }
            Screen.Connections -> {
                ConnectionsScreen(
                    servers = mcpServers,
                    syncing = syncing,
                    actions = ConnectionActions(
                        onSave = { vm.saveServer(it) },
                        onDelete = { vm.deleteServer(it) },
                        onTest = { vm.testServer(it) },
                        onSignIn = { vm.signInServer(it) },
                        onSync = { vm.syncNow(it) },
                        onLinks = { vm.openLinks() },
                        onLoadWorkspaces = { id, cb -> vm.loadKaneoWorkspaces(id, onResult = cb) }
                    ),
                    onBack = { screen = Screen.Settings },
                    clientCert = clientCert,
                    onClientCert = { vm.connections.setClientCert(it) },
                    companyLoginUser = companyLoginUser,
                    onForgetCompanyLogin = { vm.forgetGatewayLogin() }
                )
            }
            Screen.Mail -> Tabbed {
                MailScreen(
                    accounts = mailAccounts, headers = mailHeaders, projects = projects, busy = mailBusy,
                    actions = mailActions, onBack = { screen = mailReturn }
                )
            }
            Screen.Plan -> {
                val pp = planProjectId?.let { id -> projects.firstOrNull { it.id == id } }
                if (pp == null) { LaunchedEffect(Unit) { screen = Screen.Home } } else {
                    val run = planRun?.takeIf { it.projectId == pp.id }
                    PlanScreen(
                        project = pp,
                        plan = plan?.takeIf { it.projectId == pp.id },
                        phase = run?.phase,
                        phaseSources = run?.sources.orEmpty(),
                        error = run?.error,
                        kaneo = remember(mcpServers) { vm.kaneoTargets() },
                        busy = syncing,
                        actions = PlanActions(
                            onGenerate = { vm.generatePlan(pp.id) },
                            onCancel = { vm.cancelPlan() },
                            onDiscard = { vm.discardPlan(pp.id) },
                            onReview = { k, r -> vm.setPlanReview(k, r) },
                            onReviewTree = { k, r -> vm.setPlanReviewTree(k, r) },
                            onEdit = { vm.updatePlanTask(it) },
                            onSchedule = { d, h -> vm.setPlanSchedule(d, h) },
                            onApply = { vm.applyPlan() },
                            onPushKaneo = { vm.pushPlanToKaneo(it) }
                        ),
                        onBack = { screen = planReturn }
                    )
                }
            }
            Screen.ExportTargets -> {
                ExportTargetsScreen(store = vm.exportConfig, onBack = { screen = exportTargetsReturn })
            }
            Screen.Speech -> {
                SpeechSettingsScreen(
                    settings = settings,
                    manager = vm.modelManager,
                    onBack = { screen = Screen.Settings },
                    onChange = { vm.updateSettings(it) },
                    recordingsUsage = { vm.recordingsUsage() },
                    onDeleteUnusedRecordings = { vm.deleteUnusedRecordings() },
                    onNpuTest = { screen = Screen.NpuTest }
                )
            }
            Screen.NpuTest -> {
                NpuTestScreen(settings = settings, manager = vm.modelManager, onBack = { screen = Screen.Speech })
            }
            Screen.Assistants -> {
                AssistantsScreen(
                    assistants = assistants,
                    activeId = settings.activeAssistantId,
                    onBack = { screen = Screen.Settings },
                    onSelect = { vm.selectAssistant(it) },
                    onUpsert = { vm.upsertAssistant(it) },
                    onDelete = { vm.deleteAssistant(it) }
                )
            }
            Screen.Providers -> {
                ProvidersScreen(
                    providers = providers,
                    fetchingId = fetchingId,
                    activeProviderId = settings.activeProviderId,
                    activeModel = settings.activeModel,
                    onBack = { screen = Screen.Settings },
                    onCreate = {
                        editingProvider = null
                        screen = Screen.ProviderEdit
                    },
                    onEdit = { p ->
                        editingProvider = p
                        screen = Screen.ProviderEdit
                    },
                    onDelete = { vm.deleteProvider(it) },
                    onFetchModels = { vm.fetchModels(it) },
                    onAddManualModel = { id, m -> vm.addManualModel(id, m) },
                    onRemoveModel = { id, m -> vm.removeModel(id, m) },
                    onSelectModel = { id, m -> vm.selectModel(id, m) }
                )
            }
            Screen.ProviderEdit -> {
                ProviderEditorScreen(
                    initial = editingProvider,
                    onCancel = { screen = Screen.Providers },
                    onSave = { p ->
                        vm.upsertProvider(p)
                        screen = Screen.Providers
                    }
                )
            }
        }

        // the reader lies over the screen it was opened from
        val openDocument by vm.openDocument.collectAsState()
        openDocument?.let { doc ->
            androidx.activity.compose.BackHandler { vm.closeDocument() }
            DocumentScreen(doc, onClose = { vm.closeDocument() },
                onAskAi = { vm.askAboutDocument { chatReturn = if (screen == Screen.Chat) null else screen; screen = Screen.Chat } },
                onPassword = { vm.unlockDocument(it) })
        }

        // messages stay inside the app: above the system navigation bar, the tab bar and the keyboard
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(bottom = when (screen) { in TabScreens -> 80.dp; Screen.Chat, Screen.Project, Screen.Today -> 64.dp; else -> 8.dp })
                .padding(horizontal = 8.dp)
        )
    }
    }

    // in-app update: check GitHub releases at most every 20 h, offer the update on the chat screen
    val updateCtx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) { com.miniichat.update.AppUpdater.check(updateCtx, manual = false) }
    if (screen == Screen.Chat || screen == Screen.Home) UpdateDialog()

    editingItem?.let { item ->
        ItemEditDialog(
            item = item,
            isNew = editingIsNew,
            onDismiss = { editingItem = null },
            onSave = { edited ->
                // a kind change needs a matching id prefix (T-/A-/D-) for new items
                val fixed = if (editingIsNew && edited.kind != item.kind)
                    edited.copy(id = com.miniichat.projects.ProjectItem.newId(edited.kind)) else edited
                vm.saveItem(fixed); editingItem = null
            },
            onDelete = { vm.deleteItem(item); editingItem = null }
        )
    }

    renamingProject?.let { p ->
        TextPromptDialog(stringResource(R.string.rename), stringResource(R.string.project_title_hint), p.title,
            onDismiss = { renamingProject = null }) { t -> renamingProject = null; if (t.isNotBlank()) vm.renameProject(p.id, t) }
    }
    deletingProject?.let { p ->
        AlertDialog(
            onDismissRequest = { deletingProject = null },
            confirmButton = {
                TextButton(onClick = {
                    deletingProject = null; vm.deleteProject(p.id)
                    if (screen == Screen.Project || screen == Screen.Chat) screen = Screen.Home
                }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { deletingProject = null }) { Text(stringResource(R.string.cancel)) } },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(stringResource(R.string.project_delete_confirm, p.title)) }
        )
    }

    if (showNewChat) NewChatSheet(
        projects = projects,
        chats = conversations,
        onPick = { pid -> showNewChat = false; vm.startProjectChat(pid); chatReturn = null; screen = Screen.Chat },
        onNewProject = { showNewChat = false; newProjectPrompt = 2 },
        onDismiss = { showNewChat = false }
    )
    if (newProjectPrompt != 0) {
        val mode = newProjectPrompt
        TextPromptDialog(stringResource(R.string.new_project), stringResource(R.string.project_title_hint), "",
            onDismiss = { newProjectPrompt = 0 }) { t ->
            newProjectPrompt = 0
            if (t.isNotBlank()) {
                vm.createProject(t, startChat = mode == 2)
                if (mode == 2) { chatReturn = null; screen = Screen.Chat }
            }
        }
    }
    renamingChat?.let { c ->
        TextPromptDialog(stringResource(R.string.rename), stringResource(R.string.chat_title_hint), c.title,
            onDismiss = { renamingChat = null }) { t -> renamingChat = null; if (t.isNotBlank()) vm.renameConversation(c.id, t) }
    }
    movingChat?.let { id ->
        MoveChatDialog(
            projects = projects,
            currentId = conversations.firstOrNull { it.id == id }?.projectId,
            onPick = { pid -> movingChat = null; vm.moveConversation(id, pid) },
            onDismiss = { movingChat = null }
        )
    }
    deletingChat?.let { c ->
        AlertDialog(
            onDismissRequest = { deletingChat = null },
            confirmButton = {
                TextButton(onClick = {
                    deletingChat = null
                    val pid = c.projectId
                    vm.deleteConversation(c.id)
                    if (screen == Screen.Chat) {
                        val back = chatReturn; chatReturn = null
                        if (back != null) screen = back
                        else if (pid != null) { openProject(pid, ProjectTab.CHATS); projectReturn = Screen.Home }
                        else screen = Screen.Home
                    }
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deletingChat = null }) { Text(stringResource(R.string.cancel)) } },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(stringResource(R.string.chat_delete_confirm, c.title)) }
        )
    }

    toolApproval?.let { a ->
        ToolApprovalDialog(a.server, a.tool, a.args, a.destructive) { vm.answerToolApproval(it) }
    }

    val openText by vm.openText.collectAsState()
    openText?.let { (name, text) ->
        AlertDialog(
            onDismissRequest = { vm.closeText() },
            confirmButton = { TextButton(onClick = { vm.closeText() }) { Text(stringResource(R.string.ok)) } },
            title = { Text(name) },
            text = {
                // by lines: a long file as one text would take seconds to lay out
                val lines = androidx.compose.runtime.remember(text) { text.lines() }
                androidx.compose.foundation.lazy.LazyColumn {
                    items(lines.size) { Text(lines[it], style = MaterialTheme.typography.bodyMedium) }
                }
            }
        )
    }

    pendingEmail?.let { email ->
        EmailImportDialog(
            email = email,
            projects = projects.filter { !it.archived },
            onPick = { pid -> vm.importEmail(pid, email); screen = Screen.Chat },
            onNewProject = { vm.importEmailNewProject(email); screen = Screen.Chat },
            onNormalChat = { vm.emailToNewChat(email); screen = Screen.Chat },
            onDismiss = { vm.clearPendingEmail() }
        )
    }

    pendingBundle?.let { uri ->
        BundleImportDialog(
            name = remember(uri) { vm.displayName(uri) ?: "Outline" },
            projects = projects.filter { !it.archived },
            onPick = { pid -> vm.importOutline(uri, pid) },
            onDismiss = { vm.dismissBundle() }
        )
    }

    if (showTemplatePicker) {
        TemplatePickerSheet(
            templates = templates,
            selectedId = activeTemplateId,
            onPick = { vm.selectTemplate(it) },
            onManage = { openSub(Screen.Templates, Screen.Chat) },
            onDismiss = { showTemplatePicker = false }
        )
    }

    if (showModelPicker) {
        ModelPickerSheet(
            providers = allProviders,
            activeProviderId = settings.activeProviderId,
            activeModel = settings.activeModel,
            onPick = { pid, m -> vm.selectModel(pid, m) },
            onDismiss = { showModelPicker = false }
        )
    }

    error?.let { msg ->
        val needsProviderFix = msg.contains("provider", ignoreCase = true) || msg.contains("Anbieter")
            || msg.contains("api key", ignoreCase = true) || msg.contains("API-Schlüssel")
            || msg.contains("model", ignoreCase = true)
            || msg.contains("401")
            || msg.contains("403")
        AlertDialog(
            onDismissRequest = { vm.clearError() },
            confirmButton = {
                if (needsProviderFix) {
                    TextButton(onClick = {
                        vm.clearError()
                        screen = Screen.Providers
                    }) { Text(stringResource(R.string.error_open_providers)) }
                } else {
                    TextButton(onClick = { vm.clearError() }) {
                        Text(stringResource(R.string.ok))
                    }
                }
            },
            dismissButton = if (needsProviderFix) {
                {
                    TextButton(onClick = { vm.clearError() }) {
                        Text(stringResource(R.string.ok))
                    }
                }
            } else null,
            title = { Text(stringResource(R.string.error_dialog_title)) },
            text = { Text(msg) }
        )
    }
}

/** "Where should this Outline export go?" — shown when a zip / textpack is shared or opened. */
@Composable
private fun BundleImportDialog(
    name: String,
    projects: List<com.miniichat.projects.Project>,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onPick(null) }) { Text(stringResource(R.string.outline_import_wiki)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(R.string.outline_import_title)) },
        text = {
            androidx.compose.foundation.layout.Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())
            ) {
                Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                Text(stringResource(R.string.outline_import_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
                projects.forEach { p ->
                    TextButton(onClick = { onPick(p.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text("${p.icon} ${p.title}", modifier = Modifier.fillMaxWidth(), maxLines = 1)
                    }
                }
            }
        }
    )
}

/** "Which project does this email belong to?" — shown when an email is shared into the app. */
@Composable
private fun EmailImportDialog(
    email: com.miniichat.email.Email,
    projects: List<com.miniichat.projects.Project>,
    onPick: (String) -> Unit,
    onNewProject: () -> Unit,
    onNormalChat: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onNormalChat) { Text(stringResource(R.string.email_import_normal_chat)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(R.string.email_import_title)) },
        text = {
            androidx.compose.foundation.layout.Column(
                Modifier.heightIn(max = 420.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())
            ) {
                Text(email.subject.ifBlank { "—" }, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                if (email.from.isNotBlank()) Text(email.from, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                androidx.compose.foundation.layout.Spacer(Modifier.height(12.dp))
                TextButton(onClick = onNewProject, modifier = Modifier.fillMaxWidth()) {
                    Text("＋ " + stringResource(R.string.email_import_new_project), modifier = Modifier.fillMaxWidth())
                }
                projects.forEach { p ->
                    TextButton(onClick = { onPick(p.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text("${p.icon} ${p.title}", modifier = Modifier.fillMaxWidth(), maxLines = 1)
                    }
                }
            }
        }
    )
}
