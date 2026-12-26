package com.miniichat.ui

import com.miniichat.util.tr
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Mic
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.rotate
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.miniichat.R
import com.miniichat.data.AppSettings
import com.miniichat.data.Conversation
import com.miniichat.data.Message
import com.miniichat.data.ProviderConfig

@Composable
fun ChatScreen(
    conversation: Conversation?,
    settings: AppSettings,
    activeProvider: ProviderConfig?,
    isStreaming: Boolean,
    streamingOverlay: Pair<String, String>? = null,
    /** Back: to the chat's project (or wherever the chat was opened from). */
    onBack: () -> Unit,
    onSend: (String, List<com.miniichat.data.Attachment>) -> Unit,
    onStop: () -> Unit,
    onRegenerate: () -> Unit,
    onRegenerateFrom: (String) -> Unit = {},
    onDeleteMessage: (String) -> Unit = {},
    onEditMessage: (String, String) -> Unit = { _, _ -> },
    onOpenSettings: () -> Unit,
    onPickModel: () -> Unit,
    transcription: com.miniichat.TranscriptionUi? = null,
    draft: com.miniichat.data.Draft = com.miniichat.data.Draft(),
    draftKey: String = "",
    onDraftTextChange: (String) -> Unit = {},
    onDraftAttachmentsChange: (List<com.miniichat.data.Attachment>) -> Unit = {},
    onSendDraft: () -> Unit = {},
    hasSpeechModel: Boolean = false,
    onRecordingFinished: (com.miniichat.audio.FinishedRecording, Boolean) -> Unit = { _, _ -> },
    onImportAudio: (android.net.Uri) -> Unit = {},
    onAttachFile: (android.net.Uri) -> Unit = {},
    /** A source below a reply was tapped. */
    onOpenSource: (com.miniichat.data.MessageSource) -> Unit = {},
    /** Read an attached document. */
    onOpenAttachment: (com.miniichat.data.Attachment) -> Unit = {},
    onTranscribe: (com.miniichat.data.Attachment) -> Unit = {},
    onCancelTranscription: () -> Unit = {},
    onSaveToWiki: (String) -> Unit = {},
    markdownActions: MarkdownActions = MarkdownActions(),
    onOpenWiki: () -> Unit = {},
    onAccept: (String) -> Unit = {},
    onReject: (String, String?) -> Unit = { _, _ -> },
    savedMessageIds: Set<String> = emptySet(),
    onOpenSavedNote: (String) -> Unit = {},
    template: com.miniichat.data.DocTemplate? = null,
    templates: List<com.miniichat.data.DocTemplate> = emptyList(),
    onPickTemplate: () -> Unit = {},
    onChooseTemplate: (String) -> Unit = {},
    streamPhase: String? = null,
    onResendPrompt: () -> Unit = {},
    onEditPrompt: () -> Unit = {},
    onOpenSpeechSettings: () -> Unit = {},
    vocabTerms: List<String> = emptyList(),
    /** Set for chats that belong to a project ("🚚 Moving house"). */
    projectLabel: String? = null,
    onOpenProject: () -> Unit = {},
    onSetChangesUndone: (String, Boolean) -> Unit = { _, _ -> },
    /** Start screen of an empty project chat. */
    projectOverview: ProjectOverview? = null,
    projectCallbacks: ProjectCallbacks = ProjectCallbacks(),
    /** Start screen of a new chat: today's entries and the projects to choose from. */
    todayEntries: List<com.miniichat.projects.Agenda.Entry> = emptyList(),
    chipProjects: List<com.miniichat.projects.Project> = emptyList(),
    recordRequest: Boolean = false,
    onRecordRequestHandled: () -> Unit = {},
    /** Set when Outline / Kaneo are connected: manual sync from the + menu. */
    onSyncNow: (() -> Unit)? = null,
    syncing: Boolean = false,
    /** The chat's ⋮ menu. */
    onMoveChat: (() -> Unit)? = null,
    onRenameChat: (() -> Unit)? = null,
    onArchiveChat: (() -> Unit)? = null,
    onDeleteChat: (() -> Unit)? = null,
    /** Inbox chats start with the template choice instead of a project overview. */
    isInbox: Boolean = false
) {
    val isProjectChat = projectLabel != null
    // Text lives in the ViewModel draft (persisted); a local mirror keeps typing smooth.
    var input by remember(draftKey) { mutableStateOf(draft.text) }
    LaunchedEffect(draft.text) { if (draft.text != input) input = draft.text }
    var feedbackFor by remember { mutableStateOf<String?>(null) }
    val playback = rememberAudioPlayback()

    // Merge finished local transcripts into the draft so they can be edited before sending.
    val listState = rememberLazyListState()
    val rawMessages = conversation?.messages ?: emptyList()
    // Apply in-memory streaming overlay so the assistant message updates per-token
    // without DataStore writes.
    val messages = remember(rawMessages, streamingOverlay) {
        val ov = streamingOverlay
        if (ov == null) rawMessages
        else rawMessages.map { if (it.id == ov.first) it.copy(content = ov.second) else it }
    }
    var editingMessageId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingDraft by rememberSaveable { mutableStateOf("") }

    // the decision bar (accept / revise / reject) only for document-like replies;
    // in project chats ordinary answers stay plain
    val lastMessage = messages.lastOrNull()
    val decisionVisible = lastMessage != null && lastMessage.role == "assistant" && !isStreaming &&
        lastMessage.content.isNotEmpty() && (!isProjectChat ||
        com.miniichat.projects.ProjectActions.stripForDisplay(lastMessage.content).let { t ->
            t.startsWith("---") || t.startsWith("# ") || t.contains("\n## ") || t.length > 1200 })

    LaunchedEffect(messages.size, isStreaming) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .imePadding()
    ) {
        val modelLabel = if (activeProvider != null && com.miniichat.llm.LocalLlm.isLocalProvider(activeProvider))
            com.miniichat.llm.LocalModels.label(settings.activeModel)
            else settings.activeModel.ifBlank { stringResource(R.string.select_model) }
        ChatTopBar(
            title = conversation?.title?.takeIf { it.isNotBlank() }
                ?: projectOverview?.project?.let { "${it.icon} ${it.title}" }
                ?: stringResource(R.string.app_name),
            // project chats: a second line names the project and opens it
            projectLabel = projectLabel,
            onOpenProject = onOpenProject,
            onBack = onBack,
            menu = listOfNotNull(
                onMoveChat?.let { stringResource(R.string.chat_move) to it },
                onRenameChat?.let { stringResource(R.string.rename) to it },
                onArchiveChat?.let { stringResource(R.string.archive) to it },
                onDeleteChat?.let { stringResource(R.string.delete) to it }
            )
        )

        // everything the chat can do lives in the + sheet of the input bar (like the Claude app)
        val chatSection = ChatMenuSection(stringResource(R.string.menu_chat_section), listOfNotNull(
            ChatMenuEntry(Icons.AutoMirrored.Filled.NoteAdd, stringResource(R.string.menu_template),
                template?.let { "${it.icon} ${it.name}" } ?: stringResource(R.string.template_none), onClick = onPickTemplate),
            ChatMenuEntry(Icons.Default.AutoAwesome, stringResource(R.string.menu_model), modelLabel, onClick = onPickModel),
            ChatMenuEntry(Icons.AutoMirrored.Filled.MenuBook, stringResource(R.string.wiki), onClick = onOpenWiki),
            onSyncNow?.let { ChatMenuEntry(Icons.Default.Sync, stringResource(R.string.sync_now),
                if (syncing) stringResource(R.string.sync_running) else stringResource(R.string.sync_targets), onClick = it) }
        ))
        val projectSection = if (!isProjectChat) null else ChatMenuSection(
            projectOverview?.project?.let { "${it.icon} ${it.title}" } ?: projectLabel,
            listOf(
                ChatMenuEntry(Icons.Default.Folder, stringResource(R.string.project_open), onClick = onOpenProject),
                ChatMenuEntry(Icons.Default.Add, stringResource(R.string.project_add_task), onClick = projectCallbacks.onAddItem),
                ChatMenuEntry(Icons.Default.AutoAwesome, stringResource(R.string.plan_title), onClick = projectCallbacks.onOpenPlan)
            )
        )
        val menuSections = listOfNotNull(projectSection, chatSection)

        if (messages.isEmpty() && isInbox) {
            EmptyState(
                templates = templates,
                selectedTemplateId = template?.id ?: "",
                onChooseTemplate = onChooseTemplate,
                modifier = Modifier.weight(1f)
            )
        } else if (messages.isEmpty() && isProjectChat) {
            if (projectOverview != null) ProjectChatStart(projectOverview, projectCallbacks.copy(onOpenProject = onOpenProject),
                modifier = Modifier.weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState()))
            else ProjectEmptyState(modifier = Modifier.weight(1f))
        } else if (messages.isEmpty()) {
            EmptyState(
                templates = templates,
                selectedTemplateId = template?.id ?: "",
                onChooseTemplate = onChooseTemplate,
                modifier = Modifier.weight(1f),
                todayEntries = todayEntries,
                projects = chipProjects,
                cb = projectCallbacks
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                items(messages, key = { it.id }) { msg ->
                    MessageItem(
                        message = msg,
                        playback = playback,
                        onTranscribeAudio = onTranscribe,
                        onOpenAttachment = onOpenAttachment,
                        onOpenSource = onOpenSource,
                        transcribingUri = transcription?.attachmentUri,
                        markdownActions = markdownActions,
                        onSaveToWiki = { onSaveToWiki(msg.id) },
                        isLastAssistant = msg.id == messages.lastOrNull()?.id && msg.role == "assistant",
                        isStreaming = isStreaming,
                        streamPhase = streamPhase,
                        editing = editingMessageId == msg.id,
                        editingDraft = if (editingMessageId == msg.id) editingDraft else "",
                        onEditingDraftChange = { editingDraft = it },
                        onStartEdit = {
                            editingMessageId = msg.id
                            editingDraft = msg.content
                        },
                        onCommitEdit = {
                            editingMessageId?.let { id ->
                                onEditMessage(id, editingDraft)
                            }
                            editingMessageId = null
                            editingDraft = ""
                        },
                        onCancelEdit = {
                            editingMessageId = null
                            editingDraft = ""
                        },
                        onDelete = { onDeleteMessage(msg.id) },
                        onRegenerateFrom = { onRegenerateFrom(msg.id) },
                        isProjectChat = isProjectChat,
                        onSetChangesUndone = { u -> onSetChangesUndone(msg.id, u) },
                        onOpenProject = onOpenProject,
                        projectName = projectLabel,
                        // copy / save only under the newest reply, and not twice when the decision bar shows
                        showActions = msg.id == lastMessage?.id && !decisionVisible
                    )
                }
            }
        }

        // ── prompt without answer (discarded, stopped, failed): the user decides whether to send again ──
        val lastMsg = messages.lastOrNull()
        AnimatedVisibility(
            visible = !isStreaming && lastMsg != null && lastMsg.role == "user",
            enter = fadeIn(), exit = fadeOut()
        ) {
            PendingPromptBar(onResend = onResendPrompt, onEdit = onEditPrompt)
        }

        // ── decision bar: save the generated Markdown into the wiki, or discard it ──
        val last = lastMessage
        AnimatedVisibility(
            visible = decisionVisible,
            enter = fadeIn(), exit = fadeOut()
        ) {
            if (last != null) DecisionBar(
                saved = last.id in savedMessageIds,
                onAccept = { onAccept(last.id) },
                onReject = { onReject(last.id, null) },
                onRejectWithFeedback = { feedbackFor = last.id },
                onOpenNote = { onOpenSavedNote(last.id) },
                onRegenerate = onRegenerate
            )
        }
        feedbackFor?.let { id ->
            TextPromptDialog(
                title = stringResource(R.string.decision_revise),
                label = stringResource(R.string.decision_feedback_hint),
                initial = "",
                onDismiss = { feedbackFor = null }
            ) { fb -> feedbackFor = null; onReject(id, fb.ifBlank { null }) }
        }

        if (transcription != null) {
            TranscriptionBanner(state = transcription, onCancel = onCancelTranscription)
        }

        InputBar(
            value = input,
            onValueChange = { input = it; onDraftTextChange(it) },
            attachments = draft.attachments,
            onAttachmentsChange = onDraftAttachmentsChange,
            onSend = {
                // the field empties itself when the draft is gone; it stays if sending is refused
                onSendDraft()
            },
            onStop = onStop,
            isStreaming = isStreaming,
            enabled = activeProvider != null && settings.activeModel.isNotBlank(),
            playback = playback,
            autoTranscribe = settings.autoTranscribe,
            hasSpeechModel = hasSpeechModel,
            onRecordingFinished = onRecordingFinished,
            onImportAudio = onImportAudio,
            onAttachFile = onAttachFile,
            onOpenAttachment = onOpenAttachment,
            onTranscribe = onTranscribe,
            vocabulary = vocabTerms,
            placeholder = if (isProjectChat && messages.isEmpty())
                stringResource(R.string.project_input_hint, projectOverview?.project?.title ?: "") else null,
            startRecordingRequest = recordRequest,
            onStartRecordingHandled = onRecordRequestHandled,
            menuSections = menuSections
        )
    }
}

@Composable
private fun PendingPromptBar(onResend: () -> Unit, onEdit: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DecisionChip(Icons.Default.Refresh, stringResource(R.string.pending_send_again),
                MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary, onResend)
            DecisionChip(Icons.Default.Edit, stringResource(R.string.pending_edit),
                Color.Transparent, MaterialTheme.colorScheme.onSurface, onEdit, outlined = true)
        }
    }
}

/** Calm top bar: back · title (and project link) · ⋮. All other controls are in the + sheet at the bottom. */
@Composable
private fun ChatTopBar(
    title: String,
    projectLabel: String?,
    onOpenProject: () -> Unit,
    onBack: () -> Unit,
    menu: List<Pair<String, () -> Unit>>
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
    ) {
        // same bar as every other screen: back · title (left) · actions; the project link sits under the title
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back), tint = MaterialTheme.colorScheme.onSurface)
            }
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .then(if (projectLabel != null) Modifier.clickable(onClick = onOpenProject) else Modifier)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                // "📁 Moving ›" under the title: the way back to the project's tasks, chats and files
                if (projectLabel != null) Text(
                    "$projectLabel  ›",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            var open by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { open = true }, enabled = menu.isNotEmpty()) {
                    Icon(Icons.Default.MoreVert, contentDescription = tr("more", "Mehr"), tint = MaterialTheme.colorScheme.onSurface)
                }
                androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    menu.forEach { (label, action) ->
                        androidx.compose.material3.DropdownMenuItem(text = { Text(label) }, onClick = { open = false; action() })
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageItem(
    message: Message,
    playback: AudioPlayback,
    onTranscribeAudio: (com.miniichat.data.Attachment) -> Unit = {},
    onOpenAttachment: (com.miniichat.data.Attachment) -> Unit = {},
    transcribingUri: String? = null,
    markdownActions: MarkdownActions = MarkdownActions(),
    onOpenSource: (com.miniichat.data.MessageSource) -> Unit = {},
    onSaveToWiki: () -> Unit = {},
    isLastAssistant: Boolean,
    isStreaming: Boolean,
    streamPhase: String? = null,
    editing: Boolean = false,
    editingDraft: String = "",
    onEditingDraftChange: (String) -> Unit = {},
    onStartEdit: () -> Unit = {},
    onCommitEdit: () -> Unit = {},
    onCancelEdit: () -> Unit = {},
    onDelete: () -> Unit = {},
    onRegenerateFrom: () -> Unit = {},
    isProjectChat: Boolean = false,
    onSetChangesUndone: (Boolean) -> Unit = {},
    onOpenProject: () -> Unit = {},
    showActions: Boolean = false,
    projectName: String? = null
) {
    val isUser = message.role == "user"
    if (isUser) {
        UserBubble(
            message = message,
            playback = playback,
            onTranscribeAudio = onTranscribeAudio,
            onOpenAttachment = onOpenAttachment,
            transcribingUri = transcribingUri,
            editing = editing,
            editingDraft = editingDraft,
            onEditingDraftChange = onEditingDraftChange,
            onStartEdit = onStartEdit,
            onCommitEdit = onCommitEdit,
            onCancelEdit = onCancelEdit,
            onDelete = onDelete,
            onRegenerateFrom = onRegenerateFrom
        )
    } else {
        AssistantRow(
            message = message,
            isLastAssistant = isLastAssistant,
            isStreaming = isStreaming,
            streamPhase = streamPhase,
            onDelete = onDelete,
            markdownActions = markdownActions,
            onSaveToWiki = onSaveToWiki,
            onOpenSource = onOpenSource,
            isProjectChat = isProjectChat,
            onSetChangesUndone = onSetChangesUndone,
            onOpenProject = onOpenProject,
            showActions = showActions,
            projectName = projectName
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun UserBubble(
    message: Message,
    playback: AudioPlayback,
    onTranscribeAudio: (com.miniichat.data.Attachment) -> Unit = {},
    onOpenAttachment: (com.miniichat.data.Attachment) -> Unit = {},
    transcribingUri: String? = null,
    editing: Boolean,
    editingDraft: String,
    onEditingDraftChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onCommitEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onDelete: () -> Unit,
    onRegenerateFrom: () -> Unit
) {
    var menuOpen by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(0.82f),
            horizontalAlignment = Alignment.End
        ) {
            if (message.attachments.isNotEmpty()) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    message.attachments.forEach { att ->
                        if (att.type == "audio") {
                            Column(horizontalAlignment = Alignment.End) {
                                AudioAttachmentChip(
                                    att = att,
                                    playback = playback,
                                    container = MaterialTheme.colorScheme.primaryContainer,
                                    content = MaterialTheme.colorScheme.onPrimaryContainer,
                                    // sent recordings without transcript can still be transcribed;
                                    // the text lands in this chat's input field
                                    onTranscribe = if (att.transcript.isNullOrBlank() && transcribingUri != att.uri)
                                        ({ onTranscribeAudio(att) }) else null
                                )
                                val t = att.transcript
                                if (!t.isNullOrBlank() && !message.content.contains(t.take(60))) {
                                    TranscriptPreview(t, MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        } else {
                        val document = att.type == "file" && com.miniichat.documents.DocKind.of(att.name, att.mimeType) != null
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .clickable(enabled = document, onClickLabel = stringResource(R.string.doc_read)) { onOpenAttachment(att) }
                                .padding(horizontal = 10.dp, vertical = if (document) 10.dp else 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (att.type == "image")
                                    Icons.Default.Image
                                else if (document) Icons.Default.Description
                                else
                                    Icons.Default.AttachFile,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                att.name,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                                maxLines = 1
                            )
                        }
                        }
                    }
                }
                if (message.content.isNotEmpty() || editing) Spacer(Modifier.height(4.dp))
            }

            if (editing) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(12.dp)
                ) {
                    androidx.compose.foundation.text.BasicTextField(
                        value = editingDraft,
                        onValueChange = onEditingDraftChange,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = androidx.compose.material3.LocalTextStyle.current.copy(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = 16.sp,
                            lineHeight = 22.sp
                        ),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(MaterialTheme.colorScheme.primary)
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        androidx.compose.material3.TextButton(onClick = onCancelEdit) {
                            Text(stringResource(R.string.cancel))
                        }
                        Spacer(Modifier.width(4.dp))
                        androidx.compose.material3.TextButton(onClick = onCommitEdit) {
                            Text(stringResource(R.string.save))
                        }
                    }
                }
            } else if (message.content.isNotEmpty()) {
                Box {
                    Box(
                        modifier = Modifier
                            .clip(
                                RoundedCornerShape(
                                    topStart = 18.dp,
                                    topEnd = 18.dp,
                                    bottomStart = 18.dp,
                                    bottomEnd = 4.dp
                                )
                            )
                            .background(MaterialTheme.colorScheme.primary)
                            .combinedClickable(
                                onClick = {},
                                onLongClick = { menuOpen = true }
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = message.content,
                                color = MaterialTheme.colorScheme.onPrimary,
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }
                    androidx.compose.material3.DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false }
                    ) {
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.copy)) },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                            onClick = {
                                clipboard.setText(AnnotatedString(message.content))
                                menuOpen = false
                            }
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.edit)) },
                            leadingIcon = { Icon(Icons.Default.Edit, null) },
                            onClick = {
                                menuOpen = false
                                onStartEdit()
                            }
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.regenerate_from_here)) },
                            leadingIcon = { Icon(Icons.Default.Refresh, null) },
                            onClick = {
                                menuOpen = false
                                onRegenerateFrom()
                            }
                        )
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete)) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            },
                            onClick = {
                                menuOpen = false
                                onDelete()
                            }
                        )
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun AssistantRow(
    message: Message,
    isLastAssistant: Boolean,
    isStreaming: Boolean,
    streamPhase: String? = null,
    onDelete: () -> Unit,
    markdownActions: MarkdownActions = MarkdownActions(),
    onOpenSource: (com.miniichat.data.MessageSource) -> Unit = {},
    onSaveToWiki: () -> Unit = {},
    isProjectChat: Boolean = false,
    onSetChangesUndone: (Boolean) -> Unit = {},
    onOpenProject: () -> Unit = {},
    showActions: Boolean = false,
    projectName: String? = null
) {
    var menuOpen by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    // project chats: the actions block is shown as a card, not as JSON
    val shown = if (isProjectChat) com.miniichat.projects.ProjectActions.stripForDisplay(message.content) else message.content

    Column(modifier = Modifier.fillMaxWidth()) {
        if (message.content.isEmpty() && isLastAssistant && isStreaming) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TypingDots()
                Spacer(Modifier.width(8.dp))
                Text(
                    stringResource(when (streamPhase) {
                        "organizing" -> R.string.phase_organizing
                        "searching" -> R.string.phase_searching
                        else -> R.string.phase_writing
                    }),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Box {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = {},
                            onLongClick = { if (message.content.isNotEmpty()) menuOpen = true }
                        )
                ) {
                    SelectionContainer {
                        MarkdownText(
                            text = shown,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth(),
                            actions = markdownActions
                        )
                    }
                }
                androidx.compose.material3.DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false }
                ) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.copy)) },
                        leadingIcon = { Icon(Icons.Default.ContentCopy, null) },
                        onClick = {
                            clipboard.setText(AnnotatedString(shown))
                            menuOpen = false
                        }
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.save_to_wiki)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.NoteAdd, null) },
                        onClick = {
                            menuOpen = false
                            onSaveToWiki()
                        }
                    )
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(stringResource(R.string.delete)) },
                        leadingIcon = {
                            Icon(
                                androidx.compose.material.icons.Icons.Default.Delete,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDelete()
                        }
                    )
                }
            }
        }
        if (message.sources.isNotEmpty() && message.content.isNotEmpty()) SourceList(message.sources, onOpenSource)
        if (isProjectChat && (message.projectChanges.isNotEmpty() || message.actionsError != null)) {
            Spacer(Modifier.height(10.dp))
            ProjectChangesBox(message, projectName, onSetChangesUndone)
        }
        if (showActions && message.content.isNotEmpty() && (!isLastAssistant || !isStreaming)) {
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CopyButton(content = shown)
                Spacer(Modifier.width(4.dp))
                SaveToWikiButton(onSaveToWiki)
            }
        }
    }
}

/** What the reply could draw on; the numbers are those the model cites. */
@Composable
private fun SourceList(sources: List<com.miniichat.data.MessageSource>, onOpen: (com.miniichat.data.MessageSource) -> Unit) {
    var open by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    Column(Modifier.padding(top = 6.dp)) {
        Text(
            stringResource(R.string.search_sources, sources.size) + if (open) " ▴" else " ▾",
            Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(horizontal = 6.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (open) sources.forEachIndexed { i, s ->
            Text("[${i + 1}] ${s.title}",
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onOpen(s) }.padding(horizontal = 6.dp, vertical = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CopyButton(content: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { kotlinx.coroutines.delay(1200); copied = false } }

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable {
                clipboard.setText(AnnotatedString(content))
                copied = true
            }
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                contentDescription = tr("copy", "Kopieren"),
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(4.dp))
            Text(
                if (copied) tr("Copied", "Kopiert") else stringResource(R.string.copy),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TypingDots() {
    val infinite = rememberInfiniteTransition(label = "typing")
    val alpha by infinite.animateFloat(
        initialValue = 0.3f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "alpha"
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { i ->
            Box(
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(
                            alpha = if (i == 0) alpha
                            else if (i == 1) (1f - alpha)
                            else alpha * 0.7f + 0.3f
                        )
                    )
            )
        }
    }
}

/**
 * Start screen of a new chat: only the template choice, no explanatory text.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyState(
    templates: List<com.miniichat.data.DocTemplate>,
    selectedTemplateId: String,
    onChooseTemplate: (String) -> Unit,
    modifier: Modifier = Modifier,
    todayEntries: List<com.miniichat.projects.Agenda.Entry> = emptyList(),
    projects: List<com.miniichat.projects.Project> = emptyList(),
    cb: ProjectCallbacks = ProjectCallbacks()
) {
    Column(
        modifier = modifier.fillMaxWidth()
            .verticalScroll(androidx.compose.foundation.rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.Bottom
    ) {
        if (todayEntries.isNotEmpty()) {
            TodayBox(todayEntries, cb)
            Spacer(Modifier.height(14.dp))
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // templates, then the projects (choosing one turns this chat into a project chat)
            val options = templates.map { Triple(it.id, it.icon, it.name) } +
                projects.map { Triple("project:" + it.id, it.icon, it.title) } +
                Triple("", "💬", stringResource(R.string.template_none))
            options.forEach { (id, icon, name) ->
                val selected = id == selectedTemplateId
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                        .border(1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                            RoundedCornerShape(14.dp))
                        .clickable {
                            if (id.startsWith("project:")) cb.onChooseProject(id.removePrefix("project:")) else onChooseTemplate(id)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(icon, fontSize = 18.sp)
                    Spacer(Modifier.width(8.dp))
                    Text(name, style = MaterialTheme.typography.bodyMedium,
                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }
    }
}

@Composable
private fun SaveToWikiButton(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.AutoMirrored.Filled.NoteAdd,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(4.dp))
            Text(
                stringResource(R.string.save_to_wiki),
                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 12.sp),
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DecisionBar(
    saved: Boolean,
    onAccept: () -> Unit,
    onReject: () -> Unit,
    onRejectWithFeedback: () -> Unit,
    onOpenNote: () -> Unit,
    onRegenerate: () -> Unit
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (saved) {
            DecisionChip(Icons.Default.Check, stringResource(R.string.decision_in_wiki),
                MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, onOpenNote)
            DecisionChip(Icons.Default.Refresh, stringResource(R.string.regenerate),
                Color.Transparent, MaterialTheme.colorScheme.onSurface, onRegenerate, outlined = true)
        } else {
            DecisionChip(Icons.Default.Check, stringResource(R.string.decision_accept),
                MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary, onAccept)
            DecisionChip(Icons.Default.Edit, stringResource(R.string.decision_revise),
                Color.Transparent, MaterialTheme.colorScheme.onSurface, onRejectWithFeedback, outlined = true)
            DecisionChip(Icons.Default.Close, stringResource(R.string.decision_reject),
                MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, onReject)
        }
    }
}

@Composable
private fun DecisionChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    bg: Color,
    fg: Color,
    onClick: () -> Unit,
    outlined: Boolean = false
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(bg)
            .then(if (outlined) Modifier.border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(20.dp)) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = fg)
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = fg, maxLines = 1, softWrap = false)
    }
}

/** Start of a project chat: a short, calm hint instead of the template list. */
@Composable
private fun ProjectEmptyState(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(44.dp),
                tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.project_chat_hint), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}
