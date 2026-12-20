package com.miniichat.ui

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
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.NoteAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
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
    onMenu: () -> Unit,
    onSend: (String, List<com.miniichat.data.Attachment>) -> Unit,
    onStop: () -> Unit,
    onRegenerate: () -> Unit,
    onRegenerateFrom: (String) -> Unit = {},
    onDeleteMessage: (String) -> Unit = {},
    onEditMessage: (String, String) -> Unit = { _, _ -> },
    onNew: () -> Unit,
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
    onRecordRequestHandled: () -> Unit = {}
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
        ChatTopBar(
            title = conversation?.title?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.app_name),
            modelLabel = if (activeProvider != null && com.miniichat.llm.LocalLlm.isLocalProvider(activeProvider))
                com.miniichat.llm.LocalModels.label(settings.activeModel)
                else settings.activeModel.ifBlank { stringResource(R.string.select_model) },
            providerLabel = activeProvider?.name,
            templateLabel = when {
                isProjectChat && messages.isEmpty() && projectOverview != null ->
                    stringResource(R.string.project_open_count, projectOverview.items.count { it.isOpen })
                isProjectChat -> projectLabel!!
                else -> template?.let { "${it.icon} ${it.name}" } ?: "💬 ${stringResource(R.string.template_none)}"
            },
            onPickTemplate = if (isProjectChat) onOpenProject else onPickTemplate,
            onMenu = onMenu,
            onPickModel = onPickModel,
            onNew = onNew,
            onOpenWiki = onOpenWiki,
            projectMenu = if (isProjectChat) projectCallbacks else null
        )

        if (messages.isEmpty() && isProjectChat) {
            if (projectOverview != null) ProjectOverviewContent(projectOverview, projectCallbacks, modifier = Modifier.weight(1f))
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
                input = ""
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
            onTranscribe = onTranscribe,
            vocabulary = vocabTerms,
            placeholder = if (isProjectChat && messages.isEmpty())
                stringResource(R.string.project_input_hint, projectOverview?.project?.title ?: "") else null,
            startRecordingRequest = recordRequest,
            onStartRecordingHandled = onRecordRequestHandled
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

@Composable
private fun ChatTopBar(
    title: String,
    modelLabel: String,
    providerLabel: String?,
    templateLabel: String,
    onPickTemplate: () -> Unit,
    onMenu: () -> Unit,
    onPickModel: () -> Unit,
    onNew: () -> Unit,
    onOpenWiki: () -> Unit = {},
    /** Project chats: a ⋮ menu with the project actions replaces the wiki icon. */
    projectMenu: ProjectCallbacks? = null
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
    ) {
        // One row: menu · title with "template · model" underneath · wiki · new chat
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onMenu) {
                Icon(Icons.Default.Menu, contentDescription = "menu",
                    tint = MaterialTheme.colorScheme.onSurface)
            }
            Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SubtitleLink(templateLabel, onPickTemplate, Modifier.weight(1f, fill = false), primary = true)
                    SubtitleLink(modelLabel, onPickModel, Modifier.weight(1f, fill = false))
                }
            }
            if (projectMenu == null) IconButton(onClick = onOpenWiki) {
                Icon(Icons.AutoMirrored.Filled.MenuBook, contentDescription = stringResource(R.string.wiki),
                    tint = MaterialTheme.colorScheme.onSurface)
            } else Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Default.MoreVert, contentDescription = "more", tint = MaterialTheme.colorScheme.onSurface)
                }
                androidx.compose.material3.DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    val entries = listOf(
                        stringResource(R.string.project_page) to projectMenu.onOpenPage,
                        stringResource(R.string.item_add) to projectMenu.onAddItem,
                        stringResource(R.string.wiki) to onOpenWiki,
                        stringResource(R.string.rename) to projectMenu.onRename,
                        stringResource(R.string.email_import_menu) to projectMenu.onImportEmail,
                        stringResource(R.string.project_export) to projectMenu.onExport,
                        stringResource(R.string.archive) to projectMenu.onArchive,
                        stringResource(R.string.delete) to projectMenu.onDelete
                    )
                    entries.forEachIndexed { i, (label, action) ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = {
                                Text(label, color = if (i == entries.lastIndex) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.onSurface)
                            },
                            onClick = { menuOpen = false; action() }
                        )
                    }
                }
            }
            IconButton(onClick = onNew) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.new_chat_short),
                    tint = MaterialTheme.colorScheme.onSurface)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
    }
}

/** Tappable pill under the title (template / project, model): big enough to hit easily. */
@Composable
private fun SubtitleLink(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false) {
    val bg = if (primary) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (primary) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .heightIn(min = 34.dp)
            .clip(RoundedCornerShape(50))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(start = 12.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), color = fg,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(2.dp))
        Icon(Icons.Default.ExpandMore, contentDescription = null, modifier = Modifier.size(18.dp), tint = fg)
    }
}

@Composable
private fun MessageItem(
    message: Message,
    playback: AudioPlayback,
    onTranscribeAudio: (com.miniichat.data.Attachment) -> Unit = {},
    transcribingUri: String? = null,
    markdownActions: MarkdownActions = MarkdownActions(),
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
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (att.type == "image")
                                    Icons.Default.Image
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
                    stringResource(if (streamPhase == "organizing") R.string.phase_organizing else R.string.phase_writing),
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
                contentDescription = "copy",
                modifier = Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(4.dp))
            Text(
                if (copied) "Copied" else stringResource(R.string.copy),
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
