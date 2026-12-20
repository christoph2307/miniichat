package com.miniichat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.miniichat.R
import com.miniichat.data.Conversation
import com.miniichat.data.Message
import com.miniichat.projects.Agenda
import com.miniichat.projects.ItemKind
import com.miniichat.projects.Project
import com.miniichat.projects.ProjectActions
import com.miniichat.projects.ProjectItem
import com.miniichat.wiki.WikiNote
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** What the start screen of an empty project chat shows. */
data class ProjectOverview(
    val project: Project,
    val items: List<ProjectItem>,
    val notes: List<WikiNote>,
    val chats: List<Conversation>,
    /** Mails assigned to the project (downloaded or not). */
    val mails: List<com.miniichat.mail.MailHeader> = emptyList(),
    val hasPlan: Boolean = false,
    val mailBusy: Boolean = false
)

private const val OPEN_SHOWN = 8

/** Everything the project parts of the chat screen can do. */
data class ProjectCallbacks(
    val onToggle: (ProjectItem) -> Unit = {},
    val onEditItem: (ProjectItem) -> Unit = {},
    val onOpenNote: (String) -> Unit = {},
    val onOpenChat: (String) -> Unit = {},
    val onOpenToday: () -> Unit = {},
    val onChooseProject: (String) -> Unit = {},
    val onOpenPage: () -> Unit = {},
    val onAddItem: () -> Unit = {},
    val onRename: () -> Unit = {},
    val onExport: () -> Unit = {},
    val onImportEmail: () -> Unit = {},
    val onImportOutline: () -> Unit = {},
    val onOpenMail: () -> Unit = {},
    val onDownloadMail: () -> Unit = {},
    val onOpenPlan: () -> Unit = {},
    val onArchive: () -> Unit = {},
    val onDelete: () -> Unit = {}
)

@Composable
private fun SmallLabel(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(top = 20.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f))
        if (action != null) Text(action, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onAction).padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@Composable
private fun LinkRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(14.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurface)
    }
}

/**
 * Start screen of an empty project chat: next item, open items, recent chats and notes.
 * The input bar below it starts the conversation, so there is no extra button.
 */
@Composable
fun ProjectOverviewContent(data: ProjectOverview, cb: ProjectCallbacks, modifier: Modifier = Modifier) {
    var showDone by rememberSaveable(data.project.id) { mutableStateOf(false) }
    var showAllOpen by rememberSaveable(data.project.id) { mutableStateOf(false) }
    var section by rememberSaveable(data.project.id) { mutableStateOf<String?>(null) }
    val open = remember(data.items) { data.items.filter { it.isOpen }.sortedBy { it.sortKey } }
    val done = remember(data.items) { data.items.filter { !it.isOpen }.sortedByDescending { it.completedAt ?: it.updated } }
    val next = open.filter { it.localDate != null }.minByOrNull { it.sortKey }
    val chats = remember(data.chats) { data.chats.filter { it.messages.isNotEmpty() }.sortedByDescending { it.updatedAt } }
    val notes = remember(data.notes) { data.notes.filter { it.extra["type"] != "email" }.sortedByDescending { it.updated } }

    // chat and note titles repeat the project name ("📁 Moving · Call landlord"): show only the rest
    val prefixes = listOf("${data.project.icon} ${data.project.title}", data.project.title)
    fun short(t: String): String {
        var r = t
        prefixes.forEach { p -> if (r.startsWith(p)) r = r.removePrefix(p).trimStart(' ', '·', '-', ':') }
        return r.ifBlank { t }
    }

    LazyColumn(modifier.fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
        data.project.description.takeIf { it.isNotBlank() }?.let { d ->
            item(key = "summary") {
                Text(d.trim(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
            }
        }
        if (open.isEmpty() && done.isEmpty()) item(key = "hint") {
            Text(stringResource(R.string.project_chat_hint), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
        }
        if (open.isNotEmpty()) {
            item(key = "h-open") {
                SmallLabel(stringResource(R.string.project_open_label) + " · " + open.size,
                    action = if (open.size > OPEN_SHOWN) (if (showAllOpen) "▴" else stringResource(R.string.project_show_all)) else null,
                    onAction = { showAllOpen = !showAllOpen })
            }
            items(if (showAllOpen) open else open.take(OPEN_SHOWN), key = { "o-" + it.id }) { i ->
                ItemRow(i, null, { cb.onToggle(i) }, { cb.onEditItem(i) }, next = i.id == next?.id)
            }
        }
        if (done.isNotEmpty()) {
            item(key = "h-done") {
                SmallLabel(stringResource(R.string.project_done_count, done.size),
                    action = if (showDone) "▴" else "▾", onAction = { showDone = !showDone })
            }
            if (showDone) items(done.take(30), key = { "d-" + it.id }) { i -> ItemRow(i, null, { cb.onToggle(i) }, { cb.onEditItem(i) }) }
        }
        // plan, emails, notes and chats: one row of chips; a tap opens that one list below
        item(key = "sources") {
            SourceChips(
                hasPlan = data.hasPlan, mails = data.mails.size, mailsMissing = data.mails.count { !it.downloaded },
                notes = notes.size, chats = chats.size, open = section,
                onPlan = cb.onOpenPlan, onToggle = { k -> section = if (section == k) null else k }
            )
        }
        when (section) {
            "mails" -> {
                val missing = data.mails.count { !it.downloaded }
                if (missing > 0) item(key = "m-dl") {
                    SmallLabel(stringResource(R.string.mail_not_downloaded, missing),
                        action = if (!data.mailBusy) stringResource(R.string.mail_download_n, missing) else null, onAction = cb.onDownloadMail)
                }
                items(data.mails.sortedByDescending { it.date }, key = { "m-" + it.key }) { h ->
                    ProjectMailRow(h) { h.noteId?.let(cb.onOpenNote) ?: cb.onDownloadMail() }
                }
            }
            "notes" -> items(notes.take(30), key = { "n-" + it.id }) { n -> LinkRow(Icons.Outlined.Description, short(n.title)) { cb.onOpenNote(n.id) } }
            "chats" -> items(chats.take(30), key = { "c-" + it.id }) { c -> LinkRow(Icons.Outlined.ChatBubbleOutline, short(c.title)) { cb.onOpenChat(c.id) } }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SourceChips(
    hasPlan: Boolean, mails: Int, mailsMissing: Int, notes: Int, chats: Int, open: String?,
    onPlan: () -> Unit, onToggle: (String) -> Unit
) {
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        androidx.compose.material3.AssistChip(
            onClick = onPlan,
            label = { Text(stringResource(if (hasPlan) R.string.plan_title else R.string.plan_generate)) },
            leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp)) }
        )
        if (mails > 0) androidx.compose.material3.FilterChip(
            selected = open == "mails", onClick = { onToggle("mails") },
            label = { Text("✉️ $mails" + if (mailsMissing > 0) " · $mailsMissing ↓" else "") }
        )
        if (notes > 0) androidx.compose.material3.FilterChip(
            selected = open == "notes", onClick = { onToggle("notes") },
            label = { Text(stringResource(R.string.project_notes) + " · $notes") }
        )
        if (chats > 0) androidx.compose.material3.FilterChip(
            selected = open == "chats", onClick = { onToggle("chats") },
            label = { Text(stringResource(R.string.project_chats) + " · $chats") }
        )
    }
}

/** Small "Today" box on the start screen of a new chat: at most three entries. */
@Composable
fun TodayBox(entries: List<Agenda.Entry>, cb: ProjectCallbacks) {
    if (entries.isEmpty()) return
    val today = remember { LocalDate.now() }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (stringResource(R.string.projects_today) + " · " +
                    today.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault()))).uppercase(),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Text(stringResource(R.string.today_open_all), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = cb.onOpenToday).padding(horizontal = 6.dp, vertical = 4.dp))
        }
        entries.take(3).forEach { e -> ItemRow(e.item, e.project, { cb.onToggle(e.item) }, { cb.onEditItem(e.item) }, compact = true) }
    }
}

/** What a project-chat reply saved: one quiet line per change, then "Saved in …" with Undo / Redo. */
@Composable
fun ProjectChangesBox(message: Message, projectName: String?, onSetUndone: (Boolean) -> Unit) {
    val changes = message.projectChanges
    val undone = message.changesUndone
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val bg = when {
        undone -> MaterialTheme.colorScheme.surfaceVariant
        dark -> Color(0xFF16301F)
        else -> Color(0xFFEAF7EF)
    }
    val fg = when {
        undone -> MaterialTheme.colorScheme.onSurfaceVariant
        dark -> Color(0xFFBBF7D0)
        else -> Color(0xFF14532D)
    }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(bg)
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        changes.forEach { c ->
            val icon = when (c.op) {
                "add" -> if (c.after?.kind == ItemKind.APPOINTMENT) Icons.Default.Event else Icons.Default.CheckBoxOutlineBlank
                "update" -> Icons.Default.Edit
                "complete" -> Icons.Default.TaskAlt
                "reopen" -> Icons.Default.Replay
                "delete" -> Icons.Default.Delete
                "project" -> Icons.Default.Edit
                else -> Icons.Default.CheckCircle
            }
            val text = c.summary.removePrefix("+ ").removePrefix("✎ ").removePrefix("✗ ").removePrefix("↺ ").removePrefix("✓ ")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, modifier = Modifier.size(16.dp), tint = if (c.op == "skip") fg.copy(alpha = 0.6f) else fg)
                Spacer(Modifier.width(8.dp))
                Text(
                    text, style = MaterialTheme.typography.bodyMedium.copy(
                        textDecoration = if ((undone && c.op != "skip") || c.op == "delete") TextDecoration.LineThrough else null),
                    color = if (c.op == "skip") fg.copy(alpha = 0.6f) else fg
                )
            }
            c.warning?.takeIf { it != "duplicate" }?.let { WarningLine(it) }
        }
        message.actionsError?.let { WarningLine(it) }
        val real = changes.any { it.op != "skip" }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.CheckCircle, null, modifier = Modifier.size(14.dp), tint = fg)
            Spacer(Modifier.width(6.dp))
            Text(
                if (undone) stringResource(R.string.project_changes_undone)
                else projectName?.let { stringResource(R.string.project_changes_saved_in, it) } ?: stringResource(R.string.project_changes_saved),
                style = MaterialTheme.typography.labelMedium, color = fg, modifier = Modifier.weight(1f)
            )
            if (real) Text(
                stringResource(if (undone) R.string.project_redo else R.string.project_undo),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = fg,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onSetUndone(!undone) }.padding(horizontal = 8.dp, vertical = 6.dp)
            )
        }
    }
}

@Composable
private fun WarningLine(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.Warning, null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.error)
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

/** Quick list of the day for the Today screen sections (shared by screen and box). */
fun todayEntries(items: List<ProjectItem>, projects: List<Project>, today: LocalDate = LocalDate.now()): List<Agenda.Entry> =
    Agenda.day(items, projects, today).let { it.appointments + it.due + it.stillOpen }
