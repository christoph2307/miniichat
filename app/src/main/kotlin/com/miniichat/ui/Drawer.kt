package com.miniichat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.miniichat.R
import com.miniichat.data.Conversation
import java.util.Calendar
@Composable
fun GlassDrawer(
    conversations: List<Conversation>,
    activeId: String?,
    onSelect: (String) -> Unit,
    onNew: () -> Unit,
    onDelete: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenWiki: () -> Unit = {},
    onArchive: (String, Boolean) -> Unit = { _, _ -> },
    projects: List<com.miniichat.projects.Project> = emptyList(),
    projectItems: List<com.miniichat.projects.ProjectItem> = emptyList(),
    /** Project of the open chat: its chats are listed under it. */
    activeProjectId: String? = null,
    onOpenToday: () -> Unit = {},
    /** Shown when a mail account exists; badge = mails not assigned yet. */
    onOpenMail: (() -> Unit)? = null,
    mailBadge: Int = 0,
    onOpenProject: (String) -> Unit = {},
    onNewProjectByVoice: () -> Unit = {},
    onNewProject: (String) -> Unit = {}
) {
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    var showArchived by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Conversation?>(null) }
    var query by remember { mutableStateOf("") }

    var projectMenu by remember { mutableStateOf(false) }
    var projectsCollapsed by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var expandedProjects by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    // the project you are in opens its folder by itself (you can still close it)
    androidx.compose.runtime.LaunchedEffect(activeProjectId) {
        val id = activeProjectId ?: return@LaunchedEffect
        val set = expandedProjects.split(',').filter { it.isNotBlank() }.toSet()
        if (id !in set) expandedProjects = (set + id).joinToString(",")
    }
    var askProjectTitle by remember { mutableStateOf(false) }
    val archived = remember(conversations) { conversations.filter { it.archived } }
    // project chats live under their project; a search still finds them all
    val listedProjectIds = remember(projects) { projects.filter { !it.archived }.map { it.id }.toSet() }
    val filtered = remember(conversations, query, showArchived, listedProjectIds) {
        val base = (if (showArchived) archived else conversations.filter { !it.archived })
            .filter { it.projectId == null || it.messages.isNotEmpty() }   // a project's empty start chat is not a chat yet
        if (query.isBlank()) base.filter { showArchived || it.projectId == null || it.projectId !in listedProjectIds }
        else base.filter { it.title.contains(query, ignoreCase = true) }
    }
    val today = remember { java.time.LocalDate.now() }
    val shownProjects = remember(projects) { projects.filter { !it.archived } }
    val todayCount = remember(projectItems, projects) {
        com.miniichat.projects.Agenda.day(projectItems, projects, today).let { it.appointments.size + it.due.size + it.stillOpen.size }
    }
    val showProjects = query.isBlank() && !showArchived
    val grouped = remember(filtered) { groupConversationsByDate(filtered) }

    ModalDrawerSheet(
        drawerContainerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize().width(312.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(WindowInsets.statusBars.asPaddingValues())
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(MaterialTheme.colorScheme.primary),
                    contentAlignment = Alignment.Center
                ) {
                    Text("M", color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                    color = MaterialTheme.colorScheme.onSurface
                )
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = stringResource(R.string.settings),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onNew) {
                    Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.new_chat))
                }
            }

            // Projects and Wiki: always one tap away, side by side
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                DrawerShortcut(Icons.Default.Today, stringResource(R.string.projects_today), onOpenToday, Modifier.weight(1f),
                    badge = todayCount.takeIf { it > 0 }?.toString())
                DrawerShortcut(Icons.AutoMirrored.Filled.MenuBook, stringResource(R.string.wiki), onOpenWiki, Modifier.weight(1f))
                onOpenMail?.let {
                    DrawerShortcut(Icons.Default.Inbox, stringResource(R.string.mail_title), it, Modifier.weight(1f),
                        badge = mailBadge.takeIf { n -> n > 0 }?.toString())
                }
            }
            Spacer(Modifier.height(4.dp))

            // Search box
            Box(
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.Search, contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    BasicTextField(
                        value = query, onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = LocalTextStyle.current.copy(
                            color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        singleLine = true,
                        decorationBox = { inner ->
                            if (query.isEmpty()) {
                                Text(
                                    stringResource(R.string.search_chats),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 14.sp
                                )
                            }
                            inner()
                        }
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            if (filtered.isEmpty() && !(showProjects && shownProjects.isNotEmpty())) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Outlined.ChatBubbleOutline, contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(40.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (query.isBlank()) "No chats yet" else "No matches",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f)) {
                    if (showProjects) {
                        // which project folders are open (saved as "id,id"); the active project opens by itself
                        val expanded = expandedProjects.split(',').filter { it.isNotBlank() }.toSet()
                        item(key = "h-projects") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                                        .clickable { projectsCollapsed = !projectsCollapsed }.padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(stringResource(R.string.projects) + if (projectsCollapsed) " · ${shownProjects.size}" else "",
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Icon(if (projectsCollapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess, null,
                                        modifier = Modifier.padding(start = 2.dp).size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Box {
                                    IconButton(onClick = { projectMenu = true }, modifier = Modifier.size(32.dp)) {
                                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.project_new),
                                            modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    DropdownMenu(expanded = projectMenu, onDismissRequest = { projectMenu = false }) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.project_new_voice)) },
                                            leadingIcon = { Icon(Icons.Default.Mic, null) },
                                            onClick = { projectMenu = false; onNewProjectByVoice() }
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.project_new)) },
                                            leadingIcon = { Icon(Icons.Default.Edit, null) },
                                            onClick = { projectMenu = false; askProjectTitle = true }
                                        )
                                    }
                                }
                            }
                        }
                        if (!projectsCollapsed && shownProjects.isEmpty()) item(key = "p-empty") {
                            Text(stringResource(R.string.drawer_projects_empty),
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!projectsCollapsed) shownProjects.forEach { p ->
                            val chats = conversations
                                .filter { it.projectId == p.id && !it.archived && it.messages.isNotEmpty() }
                                .sortedByDescending { it.updatedAt }
                            val isOpen = p.id in expanded
                            val open = projectItems.filter { it.projectId == p.id && it.isOpen }
                            val dueToday = open.any { it.localDate != null && !it.localDate!!.isAfter(today) }
                            item(key = "p-${p.id}") {
                                ProjectRow(
                                    project = p,
                                    badge = if (dueToday) stringResource(R.string.date_today) else open.size.takeIf { it > 0 }?.toString(),
                                    highlight = dueToday,
                                    selected = p.id == activeProjectId,
                                    onClick = { onOpenProject(p.id) },
                                    expanded = if (chats.isEmpty()) null else isOpen,
                                    onToggleExpand = {
                                        expandedProjects = (if (isOpen) expanded - p.id else expanded + p.id).joinToString(",")
                                    }
                                )
                            }
                            if (isOpen) {
                                items(chats.take(10), key = { "pc-" + it.id }) { c ->
                                    val prefix = "${p.icon} ${p.title}"
                                    val label = c.title.removePrefix(prefix).removePrefix(" · ").ifBlank { c.title }
                                    Text(
                                        label,
                                        modifier = Modifier
                                            .padding(start = 56.dp, end = 8.dp, top = 1.dp, bottom = 1.dp)
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(if (c.id == activeId) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                                            .clickable { onSelect(c.id) }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (c.id == activeId) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                        if (grouped.isNotEmpty()) item(key = "h-chats") {
                            Text(stringResource(R.string.drawer_chats),
                                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    grouped.forEach { (labelKey, items) ->
                        item(key = "h-$labelKey") {
                            Text(
                                stringResource(labelKey),
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        items(items, key = { it.id }) { conv ->
                            ChatRow(
                                conv = conv,
                                selected = conv.id == activeId,
                                onClick = { onSelect(conv.id) },
                                onRename = { renameTarget = conv },
                                onDelete = { deleteTarget = conv },
                                onArchive = { onArchive(conv.id, !conv.archived) }
                            )
                        }
                    }
                }
            }

            if (archived.isNotEmpty() || showArchived) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { showArchived = !showArchived }
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Archive, contentDescription = null, modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        if (showArchived) stringResource(R.string.archive_back) else stringResource(R.string.archive_show, archived.size),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(Modifier.padding(WindowInsets.navigationBars.asPaddingValues()))
        }
    }

    if (askProjectTitle) TextPromptDialog(
        title = stringResource(R.string.project_new), label = stringResource(R.string.project_title_hint),
        initial = "", onDismiss = { askProjectTitle = false }
    ) { t -> askProjectTitle = false; if (t.isNotBlank()) onNewProject(t) }

    renameTarget?.let { conv ->
        var newTitle by remember(conv.id) { mutableStateOf(conv.title) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            confirmButton = {
                TextButton(onClick = {
                    onRename(conv.id, newTitle.ifBlank { "Untitled" })
                    renameTarget = null
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
            title = { Text(stringResource(R.string.rename)) },
            text = {
                OutlinedTextField(value = newTitle, onValueChange = { newTitle = it }, singleLine = true)
            }
        )
    }
    deleteTarget?.let { conv ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            confirmButton = {
                TextButton(onClick = { onDelete(conv.id); deleteTarget = null }) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text(stringResource(R.string.cancel)) }
            },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text("Delete \"${conv.title}\"?") }
        )
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    conv: Conversation,
    selected: Boolean,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onArchive: () -> Unit = {}
) {
    var menuOpen by remember { mutableStateOf(false) }
    val bg = if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent
    // long-press opens rename / archive / delete; no extra icon on every row
    Box {
        Text(
            conv.title.ifBlank { "Untitled" },
            modifier = Modifier
                .padding(horizontal = 8.dp, vertical = 1.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(bg)
                .combinedClickable(onClick = onClick, onLongClick = { menuOpen = true })
                .padding(horizontal = 12.dp, vertical = 11.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface
        )
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.rename)) },
                leadingIcon = { Icon(Icons.Default.Edit, null) },
                onClick = { menuOpen = false; onRename() }
            )
            DropdownMenuItem(
                text = { Text(stringResource(if (conv.archived) R.string.unarchive else R.string.archive)) },
                leadingIcon = { Icon(if (conv.archived) Icons.Default.Unarchive else Icons.Default.Archive, null) },
                onClick = { menuOpen = false; onArchive() }
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.delete)) },
                leadingIcon = { Icon(Icons.Default.Delete, null) },
                onClick = { menuOpen = false; onDelete() }
            )
        }
    }
}

@Composable
private fun DrawerShortcut(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: String? = null
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.secondaryContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSecondaryContainer)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (badge != null) {
            Spacer(Modifier.width(6.dp))
            Text(badge, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 7.dp, vertical = 1.dp))
        }
    }
}

/** A project in the side menu: emoji, name, open count (or "today" when something is due). */
@Composable
private fun ProjectRow(
    project: com.miniichat.projects.Project,
    badge: String?,
    highlight: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    /** null: no chats yet, nothing to fold; otherwise whether the folder shows its chats. */
    expanded: Boolean? = null,
    onToggleExpand: () -> Unit = {}
) {
    Row(
        modifier = Modifier
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = 2.dp, end = 12.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // chevron: opens / closes the folder without leaving the current chat
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(10.dp))
                .then(if (expanded != null) Modifier.clickable(onClick = onToggleExpand) else Modifier),
            contentAlignment = Alignment.Center
        ) {
            if (expanded != null) Icon(
                if (expanded) Icons.Default.ExpandMore else Icons.Default.ChevronRight, contentDescription = null,
                modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(project.icon, fontSize = 17.sp, modifier = Modifier.width(26.dp))
        Text(project.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        if (badge != null) Text(
            badge,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlight) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.clip(RoundedCornerShape(50))
                .background(if (highlight) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

private fun groupConversationsByDate(
    list: List<Conversation>
): List<Pair<Int, List<Conversation>>> {
    if (list.isEmpty()) return emptyList()
    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
    val todayStart = cal.timeInMillis
    val yStart = todayStart - 86_400_000L
    val sStart = todayStart - 7 * 86_400_000L
    val tStart = todayStart - 30 * 86_400_000L
    val today = mutableListOf<Conversation>(); val yest = mutableListOf<Conversation>()
    val sevenDays = mutableListOf<Conversation>(); val thirtyDays = mutableListOf<Conversation>()
    val older = mutableListOf<Conversation>()
    list.sortedByDescending { it.updatedAt }.forEach { c ->
        when {
            c.updatedAt >= todayStart -> today += c
            c.updatedAt >= yStart -> yest += c
            c.updatedAt >= sStart -> sevenDays += c
            c.updatedAt >= tStart -> thirtyDays += c
            else -> older += c
        }
    }
    val out = mutableListOf<Pair<Int, List<Conversation>>>()
    if (today.isNotEmpty()) out += R.string.date_today to today
    if (yest.isNotEmpty()) out += R.string.date_yesterday to yest
    if (sevenDays.isNotEmpty()) out += R.string.date_previous_7 to sevenDays
    if (thirtyDays.isNotEmpty()) out += R.string.date_previous_30 to thirtyDays
    if (older.isNotEmpty()) out += R.string.date_older to older
    return out
}
