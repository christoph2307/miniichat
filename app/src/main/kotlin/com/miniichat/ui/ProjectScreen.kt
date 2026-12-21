package com.miniichat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.miniichat.R
import com.miniichat.projects.ProjectItem
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** The three parts of a project, one tab each. */
enum class ProjectTab { TASKS, CHATS, MAILS, FILES }

/**
 * A project at a glance: what is to do (Tasks), what was talked about (Chats) and what it is
 * based on (Files: project page, emails, notes, imports). The bar at the bottom starts a chat.
 */
@Composable
fun ProjectScreen(
    data: ProjectOverview,
    cb: ProjectCallbacks,
    tab: ProjectTab,
    onTab: (ProjectTab) -> Unit,
    onBack: () -> Unit,
    /** Start a chat about the project; true = start with a voice recording. */
    onTalk: (record: Boolean) -> Unit,
    onNewChat: () -> Unit,
    /** Set when a Kaneo connection exists: opens the sync review. */
    onSyncKaneo: (() -> Unit)? = null
) {
    val p = data.project
    val open = remember(data.items) { data.items.filter { it.isOpen } }
    val done = remember(data.items) { data.items.filter { !it.isOpen } }
    val chats = remember(data.chats) { data.chats.filter { it.messages.isNotEmpty() }.sortedByDescending { it.updatedAt } }
    val notes = remember(data.notes) { data.notes.filter { it.extra["type"] != "email" && it.id != p.id }.sortedByDescending { it.updated } }
    // emails shared into the app or imported as .eml are notes without a mailbox entry: list them with the mails
    val mailKeys = remember(data.mails) { data.mails.map { it.key }.toSet() }
    val importedMails = remember(data.notes, mailKeys) {
        data.notes.filter { it.extra["type"] == "email" && it.extra["mail"].let { k -> k == null || k !in mailKeys } }
            .sortedByDescending { it.updated }
    }
    var menu by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        // ── top bar: back · name · more ──
        Box(Modifier.padding(WindowInsets.statusBars.asPaddingValues())) {
          AppTopBar("${p.icon} ${p.title}", onBack) {
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, stringResource(R.string.more_options)) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    @Composable fun entry(icon: androidx.compose.ui.graphics.vector.ImageVector, label: Int, danger: Boolean = false, action: () -> Unit) =
                        DropdownMenuItem(
                            text = { Text(stringResource(label), color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) },
                            leadingIcon = { Icon(icon, null, tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                            onClick = { menu = false; action() })
                    onSyncKaneo?.let { entry(Icons.Default.Sync, R.string.kaneo_sync_title, action = it) }
                    entry(Icons.Default.Edit, R.string.rename, action = cb.onRename)
                    entry(Icons.Default.IosShare, R.string.project_export, action = cb.onExport)
                    entry(Icons.Default.Archive, if (p.archived) R.string.unarchive else R.string.archive, action = cb.onArchive)
                    entry(Icons.Default.Delete, R.string.delete, danger = true, action = cb.onDelete)
                }
            }
          }
        }

        // ── short summary + progress ──
        Column(Modifier.padding(horizontal = 20.dp)) {
            if (p.description.isNotBlank()) Text(p.description.trim(), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 8.dp).clip(RoundedCornerShape(6.dp)).clickable(onClick = cb.onOpenPage))
            val total = open.size + done.size
            if (total > 0) {
                Text(stringResource(R.string.project_progress, done.size, total), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(progress = { done.size.toFloat() / total }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    trackColor = MaterialTheme.colorScheme.surfaceVariant, drawStopIndicator = {})
            }
        }

        // ── tabs ──
        // four fixed tabs that always fit the width: name on one line, count small below it
        TabRow(selectedTabIndex = tab.ordinal, containerColor = MaterialTheme.colorScheme.background,
            modifier = Modifier.padding(top = 8.dp)) {
            listOf(
                Triple(ProjectTab.TASKS, R.string.project_tab_tasks, open.size),
                Triple(ProjectTab.CHATS, R.string.project_tab_chats, chats.size),
                Triple(ProjectTab.MAILS, R.string.project_tab_mails, data.mails.size + importedMails.size),
                Triple(ProjectTab.FILES, R.string.project_tab_files, notes.size)
            ).forEach { (t, res, count) ->
                // the strings read "Name (%d)": show the name alone, the count separately
                val name = stringResource(res, count).substringBefore(" (").substringBefore("（").trim()
                Tab(selected = tab == t, onClick = { onTab(t) }, text = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(name, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelLarge)
                        Text(count.toString(), maxLines = 1, style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                })
            }
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
            when (tab) {
                ProjectTab.TASKS -> tasksTab(open, done, data.hasPlan, cb)
                ProjectTab.CHATS -> chatsTab(chats, p, onNewChat, cb)
                ProjectTab.MAILS -> mailsTab(data, importedMails, cb)
                ProjectTab.FILES -> filesTab(data, notes, cb)
            }
        }

        // ── talk to the project: like the chat input, opens the project chat ──
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
        Row(
            Modifier.fillMaxWidth().padding(WindowInsets.navigationBars.asPaddingValues()).padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(22.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).clickable { onTalk(false) }.padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(stringResource(R.string.project_ask_hint), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary).clickable { onTalk(true) },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Mic, stringResource(R.string.record_voice), tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(22.dp))
            }
        }
    }
}

@Composable
private fun GroupTitle(text: String, count: Int? = null) {
    Text(text + (count?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 18.dp, bottom = 2.dp).semantics { heading() })
}

/** A full-width row with an icon, a title, an optional second line and a chevron. */
@Composable
private fun NavRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String? = null,
                   accent: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, modifier = Modifier.size(22.dp),
            tint = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            if (!sub.isNullOrBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun EmptyHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 20.dp))
}

// ───────────────────────────── Tasks ─────────────────────────────

private fun LazyListScope.tasksTab(open: List<ProjectItem>, done: List<ProjectItem>, hasPlan: Boolean, cb: ProjectCallbacks) {
    item(key = "add") {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = cb.onAddItem) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.project_add_task))
            }
            TextButton(onClick = cb.onOpenPlan) {
                Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text(stringResource(if (hasPlan) R.string.project_plan_open else R.string.project_plan_create))
            }
        }
    }
    if (open.isEmpty() && done.isEmpty()) {
        item(key = "empty") { EmptyHint(stringResource(R.string.project_tasks_empty)) }
        return
    }
    val today = LocalDate.now()
    val overdue = open.filter { it.localDate?.isBefore(today) == true }.sortedBy { it.sortKey }
    val dueToday = open.filter { it.localDate == today }.sortedBy { it.sortKey }
    val later = open.filter { it.localDate?.isAfter(today) == true }.sortedBy { it.sortKey }
    val noDate = open.filter { it.localDate == null }.sortedBy { it.sortKey }
    fun group(key: String, title: Int, list: List<ProjectItem>) {
        if (list.isEmpty()) return
        item(key = "h-$key") { GroupTitle(stringResource(title), list.size) }
        items(list, key = { "$key-" + it.id }) { i -> ItemRow(i, null, { cb.onToggle(i) }, { cb.onEditItem(i) }) }
    }
    if (open.isEmpty()) item(key = "all-done") { EmptyHint(stringResource(R.string.project_all_done)) }
    group("over", R.string.project_overdue, overdue)
    group("today", R.string.date_today, dueToday)
    group("later", R.string.project_later, later)
    group("none", R.string.project_someday, noDate)
    if (done.isNotEmpty()) item(key = "done") {
        var show by rememberSaveable { mutableStateOf(false) }
        Column {
            Text(stringResource(R.string.project_done_count, done.size) + if (show) "  ▴" else "  ▾",
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(top = 18.dp).clip(RoundedCornerShape(8.dp))
                    .clickable { show = !show }.padding(horizontal = 4.dp, vertical = 8.dp))
            if (show) done.sortedByDescending { it.completedAt ?: it.updated }.take(50).forEach { i ->
                ItemRow(i, null, { cb.onToggle(i) }, { cb.onEditItem(i) })
            }
        }
    }
}

// ───────────────────────────── Chats ─────────────────────────────

private fun LazyListScope.chatsTab(chats: List<com.miniichat.data.Conversation>, p: com.miniichat.projects.Project,
                                   onNewChat: () -> Unit, cb: ProjectCallbacks) {
    item(key = "new") {
        TextButton(onClick = onNewChat, modifier = Modifier.padding(top = 4.dp)) {
            Icon(Icons.Default.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.new_chat))
        }
    }
    if (chats.isEmpty()) { item(key = "empty") { EmptyHint(stringResource(R.string.project_chats_empty)) }; return }
    val fmt = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault())
    val prefixes = listOf("${p.icon} ${p.title}", p.title)
    items(chats, key = { "c-" + it.id }) { c ->
        var title = c.title
        prefixes.forEach { pre -> if (title.startsWith(pre)) title = title.removePrefix(pre).trimStart(' ', '·', '-', ':') }
        val last = c.messages.lastOrNull { it.role == "user" }?.content?.lineSequence()?.firstOrNull { it.isNotBlank() }
        val date = java.time.Instant.ofEpochMilli(c.updatedAt).atZone(java.time.ZoneId.systemDefault()).toLocalDate().format(fmt)
        NavRow(Icons.Outlined.ChatBubbleOutline, title.ifBlank { last ?: date }, listOfNotNull(date, last).joinToString(" · ")) { cb.onOpenChat(c.id) }
    }
}

// ───────────────────────────── Mails ─────────────────────────────

/** Mails of the project: from the mailbox (assigned there) and emails shared into the app or imported as .eml. */
private fun LazyListScope.mailsTab(data: ProjectOverview, imported: List<com.miniichat.wiki.WikiNote>, cb: ProjectCallbacks) {
    val missing = data.mails.count { !it.downloaded }
    if (missing > 0 && !data.mailBusy) item(key = "m-dl") {
        TextButton(onClick = cb.onDownloadMail) { Text(stringResource(R.string.project_mail_download, missing)) }
    }
    if (data.mails.isEmpty() && imported.isEmpty()) item(key = "m-empty") {
        Text(stringResource(R.string.project_emails_empty), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp))
    }
    items(data.mails.sortedByDescending { it.date }.take(200), key = { "m-" + it.key }) { h ->
        Box(Modifier.padding(horizontal = 8.dp)) { ProjectMailRow(h) { h.noteId?.let(cb.onOpenNote) ?: cb.onDownloadMail() } }
    }
    if (imported.isNotEmpty()) {
        item(key = "h-imported") { GroupTitle(stringResource(R.string.project_emails_imported), imported.size) }
        items(imported.take(200), key = { "e-" + it.id }) { n ->
            val date = java.time.Instant.ofEpochMilli(n.updated).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
                .format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.getDefault()))
            NavRow(Icons.Default.Email, n.title.removePrefix("✉️").trim(), date) { cb.onOpenNote(n.id) }
        }
    }
    item(key = "h-add-mail") { GroupTitle(stringResource(R.string.project_add_files)) }
    item(key = "add-mail") {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)).padding(4.dp)) {
            NavRow(Icons.Default.Inbox, stringResource(R.string.project_add_from_mailbox), onClick = cb.onOpenMail)
            NavRow(Icons.Default.Email, stringResource(R.string.email_import_menu), stringResource(R.string.project_add_eml_hint), onClick = cb.onImportEmail)
        }
        Spacer(Modifier.height(12.dp))
    }
}

// ───────────────────────────── Files ─────────────────────────────

private fun LazyListScope.filesTab(data: ProjectOverview, notes: List<com.miniichat.wiki.WikiNote>, cb: ProjectCallbacks) {
    item(key = "page") {
        NavRow(Icons.Outlined.Description, stringResource(R.string.project_page), stringResource(R.string.project_page_hint), accent = true, onClick = cb.onOpenPage)
    }
    item(key = "h-notes") { GroupTitle(stringResource(R.string.project_notes), notes.size.takeIf { it > 0 }) }
    if (notes.isEmpty()) item(key = "n-empty") {
        Text(stringResource(R.string.project_notes_empty), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp))
    }
    items(notes.take(100), key = { "n-" + it.id }) { n ->
        NavRow(Icons.Outlined.Description, n.title, n.body.lineSequence().map { it.trim() }
            .firstOrNull { it.isNotBlank() && !it.startsWith("#") && !it.startsWith("!") }) { cb.onOpenNote(n.id) }
    }
    item(key = "h-add") { GroupTitle(stringResource(R.string.project_add_files)) }
    item(key = "add") {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp)).padding(4.dp)) {
            NavRow(Icons.Default.Unarchive, stringResource(R.string.outline_import_menu), onClick = cb.onImportOutline)
        }
        Spacer(Modifier.height(12.dp))
    }
}
