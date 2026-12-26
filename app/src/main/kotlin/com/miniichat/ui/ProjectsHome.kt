package com.miniichat.ui

import com.miniichat.util.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.miniichat.R
import com.miniichat.data.Conversation
import com.miniichat.projects.INBOX_ID
import com.miniichat.projects.Project
import com.miniichat.projects.ProjectItem
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** True on the top-level tabs: the bottom bar takes care of the system navigation inset and there is no back arrow. */
val LocalInTabs = compositionLocalOf { false }

/** Bottom padding for the system navigation bar, unless the tab bar already sits below. */
@Composable
fun navBarBottom(): Dp = if (LocalInTabs.current) 0.dp else WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

/**
 * The one header of the app. On the tabs (Projects, Today, Mail, Wiki) a large title at the same place,
 * same size and font; on other screens a back arrow with the title. Actions sit on the right.
 * Callers add the status-bar padding.
 */
@Composable
fun AppTopBar(title: String, onBack: (() -> Unit)?, actions: @Composable () -> Unit = {}) {
    val tab = LocalInTabs.current || onBack == null
    Row(
        Modifier.fillMaxWidth().height(if (tab) 64.dp else 56.dp).padding(start = if (tab) 20.dp else 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (!tab) IconButton(onClick = { onBack?.invoke() }) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
        }
        Text(
            title,
            style = if (tab) MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold)
                else MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = if (tab) 0.dp else 4.dp)
        )
        actions()
    }
}

/** The four top-level modules. Settings is behind the gear on the Projects tab. */
enum class HomeTab { PROJECTS, TODAY, MAIL, WIKI }

@Composable
fun HomeBottomBar(tab: HomeTab, todayCount: Int, mailCount: Int, onTab: (HomeTab) -> Unit) {
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
        @Composable
        fun item(t: HomeTab, icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, badge: Int) {
            NavigationBarItem(
                selected = tab == t,
                onClick = { onTab(t) },
                icon = {
                    BadgedBox(badge = { if (badge > 0) Badge { Text(if (badge > 99) "99+" else badge.toString()) } }) {
                        Icon(icon, contentDescription = label)
                    }
                },
                label = { Text(label, maxLines = 1) }
            )
        }
        item(HomeTab.PROJECTS, Icons.Default.Folder, stringResource(R.string.tab_projects), 0)
        item(HomeTab.TODAY, Icons.Default.Today, stringResource(R.string.projects_today), todayCount)
        item(HomeTab.MAIL, Icons.Default.Mail, stringResource(R.string.mail_title), mailCount)
        item(HomeTab.WIKI, Icons.AutoMirrored.Filled.MenuBook, stringResource(R.string.wiki), 0)
    }
}

/** Numbers shown on a project row. */
private data class ProjectStats(val open: Int, val next: LocalDate?, val dueNow: Boolean, val chats: Int, val lastActive: Long)

private fun statsFor(p: Project, items: List<ProjectItem>, chats: List<Conversation>, today: LocalDate): ProjectStats {
    val open = items.filter { it.projectId == p.id && it.isOpen }
    val dates = open.mapNotNull { it.localDate }
    val pc = chats.filter { it.projectId == p.id && !it.archived }
    return ProjectStats(
        open = open.size,
        next = dates.filter { !it.isBefore(today) }.minOrNull() ?: dates.minOrNull(),
        dueNow = dates.any { !it.isAfter(today) },
        chats = pc.size,
        lastActive = maxOf(p.updated, pc.maxOfOrNull { it.updatedAt } ?: 0L)
    )
}

/**
 * Start screen: the Inbox, the active projects and a way to everything else.
 * Every chat lives in a project; the "New chat" button asks where.
 */
@Composable
fun ProjectsHome(
    projects: List<Project>,
    items: List<ProjectItem>,
    chats: List<Conversation>,
    cb: ProjectCallbacks,
    onOpenProject: (String) -> Unit,
    onOpenInbox: () -> Unit,
    onOpenChat: (String) -> Unit,
    onNewProject: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val today = remember { LocalDate.now() }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    val stats = remember(projects, items, chats) { projects.associate { it.id to statsFor(it, items, chats, today) } }
    val active = remember(projects, stats) {
        projects.filter { !it.archived && it.id != INBOX_ID }.sortedByDescending { stats[it.id]?.lastActive ?: 0L }
    }
    val archived = remember(projects) { projects.filter { it.archived && it.id != INBOX_ID }.sortedBy { it.title.lowercase() } }
    val byId = remember(projects) { projects.associateBy { it.id } }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            // header: title · search · settings (the search field replaces it while searching)
            if (searching) Row(
                Modifier.fillMaxWidth().padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                    .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                run {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        placeholder = { Text(stringResource(R.string.home_search_hint)) },
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = { searching = false; query = "" }) { Icon(Icons.Default.Close, stringResource(R.string.cancel)) }
                }
            }
            if (!searching) Box(Modifier.padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())) {
                AppTopBar(stringResource(R.string.tab_projects), null) {
                    IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, stringResource(R.string.home_search_hint)) }
                    IconButton(onClick = onOpenSettings) { Icon(Icons.Default.Settings, stringResource(R.string.settings)) }
                }
            }

            if (searching && query.isNotBlank()) {
                val q = query.trim().lowercase()
                val ps = projects.filter { it.id != INBOX_ID && it.title.lowercase().contains(q) }
                val cs = chats.filter { c ->
                    c.title.lowercase().contains(q) || c.messages.any { it.content.lowercase().contains(q) }
                }.sortedByDescending { it.updatedAt }.take(50)
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                    if (ps.isEmpty() && cs.isEmpty()) item {
                        Text(stringResource(R.string.home_search_empty), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(8.dp))
                    }
                    if (ps.isNotEmpty()) item { HomeLabel(stringResource(R.string.tab_projects)) }
                    items(ps, key = { "p" + it.id }) { p ->
                        ProjectRow(p, stats[p.id], today) { if (p.id == INBOX_ID) onOpenInbox() else onOpenProject(p.id) }
                    }
                    if (cs.isNotEmpty()) item { HomeLabel(stringResource(R.string.home_chats)) }
                    items(cs, key = { "c" + it.id }) { c ->
                        val p = c.projectId?.let { byId[it] }
                        SimpleRow(icon = p?.icon ?: "💬", title = c.title.ifBlank { "…" },
                            sub = p?.title ?: "", onClick = { onOpenChat(c.id) })
                    }
                }
            } else {
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp)) {
                    item { HomeLabel(stringResource(R.string.home_active)) }
                    if (active.isEmpty()) item {
                        Text(stringResource(R.string.home_no_projects), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                    }
                    items(active, key = { it.id }) { p -> ProjectRow(p, stats[p.id], today) { onOpenProject(p.id) } }
                    item {
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onNewProject)
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(R.string.new_project), color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.titleSmall)
                        }
                    }
                    if (archived.isNotEmpty()) {
                        item {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                            Row(
                                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { showArchived = !showArchived }
                                    .padding(horizontal = 8.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(stringResource(R.string.home_archived, archived.size), style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                                Icon(if (showArchived) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (showArchived) items(archived, key = { "a" + it.id }) { p -> ProjectRow(p, stats[p.id], today) { onOpenProject(p.id) } }
                    }
                }
            }
        }
        if (!searching) ExtendedFloatingActionButton(
            onClick = onNewChat,
            icon = { Icon(Icons.Outlined.ChatBubbleOutline, null) },
            text = { Text(stringResource(R.string.new_chat)) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp)
        )
    }
}

@Composable
private fun HomeLabel(text: String) {
    Text(text.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 6.dp))
}

@Composable
private fun IconTile(icon: String) {
    Box(
        Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(12.dp)),
        contentAlignment = Alignment.Center
    ) { Text(icon, fontSize = 20.sp) }
}

@Composable
private fun ProjectRow(p: Project, s: ProjectStats?, today: LocalDate, onClick: () -> Unit) {
    val fmt = remember { DateTimeFormatter.ofPattern(tr("d MMM", "d. MMM"), Locale.getDefault()) }
    val parts = buildList {
        if (s != null) {
            add(stringResource(R.string.home_chat_count, s.chats))
        }
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(p.icon)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(p.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (parts.isNotEmpty()) Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Pill(text: String, strong: Boolean) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = if (strong) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clip(RoundedCornerShape(10.dp))
            .background(if (strong) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

@Composable
private fun SimpleRow(icon: String, title: String, sub: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(icon, fontSize = 20.sp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** "New chat in…": the Inbox first, then the recent projects, then all of them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewChatSheet(
    projects: List<Project>,
    chats: List<Conversation>,
    onPick: (String) -> Unit,
    onNewProject: () -> Unit,
    onDismiss: () -> Unit
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showAll by remember { mutableStateOf(false) }
    val inbox = projects.firstOrNull { it.id == INBOX_ID }
    val open = remember(projects, chats) {
        projects.filter { !it.archived && it.id != INBOX_ID }.sortedByDescending { p ->
            maxOf(p.updated, chats.filter { it.projectId == p.id }.maxOfOrNull { it.updatedAt } ?: 0L)
        }
    }
    val recent = open.take(4)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 24.dp)
        ) {
            Text(stringResource(R.string.new_chat_in), style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 4.dp, bottom = 8.dp))
            SimpleRow(inbox?.icon ?: "📥", inbox?.title ?: stringResource(R.string.inbox),
                stringResource(R.string.new_chat_inbox_sub)) { onPick(INBOX_ID) }
            if (recent.isNotEmpty()) {
                HomeLabel(stringResource(R.string.new_chat_recent))
                recent.forEach { p -> SimpleRow(p.icon, p.title, "") { onPick(p.id) } }
            }
            if (open.size > recent.size) {
                if (!showAll) Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { showAll = true }
                        .padding(horizontal = 6.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(stringResource(R.string.new_chat_all_projects), modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyLarge)
                    Icon(Icons.Default.KeyboardArrowDown, null)
                } else open.drop(recent.size).forEach { p -> SimpleRow(p.icon, p.title, "") { onPick(p.id) } }
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onNewProject)
                    .padding(horizontal = 6.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Add, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.new_project), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

/** "Move to project…" for a chat. */
@Composable
fun MoveChatDialog(projects: List<Project>, currentId: String?, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val list = remember(projects) {
        projects.filter { !it.archived }.sortedWith(compareBy({ it.id != INBOX_ID }, { it.title.lowercase() }))
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(R.string.chat_move)) },
        text = {
            Column(Modifier.height(380.dp).verticalScroll(rememberScrollState())) {
                list.forEach { p ->
                    val here = p.id == currentId
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = !here) { onPick(p.id) }.padding(horizontal = 6.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(p.icon, fontSize = 18.sp)
                        Spacer(Modifier.width(10.dp))
                        Text(p.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (here) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                        if (here) Text("✓", color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
    )
}

/** Swipe in from the left: the main places of the app, one tap away. */
@Composable
fun QuickMenu(
    current: String,
    todayCount: Int,
    mailCount: Int,
    onProjects: () -> Unit,
    onToday: () -> Unit,
    onMail: () -> Unit,
    onWiki: () -> Unit,
    onNewChat: () -> Unit,
    onSettings: () -> Unit
) {
    androidx.compose.material3.ModalDrawerSheet(Modifier.width(300.dp)) {
        Text("MiniiChat", style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
            modifier = Modifier.padding(start = 28.dp, top = 24.dp, bottom = 16.dp))
        @Composable
        fun entry(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, selected: Boolean, badge: Int, onClick: () -> Unit) {
            androidx.compose.material3.NavigationDrawerItem(
                label = { Text(label, maxLines = 1) },
                icon = { Icon(icon, null) },
                selected = selected,
                onClick = onClick,
                badge = if (badge > 0) ({ Text(badge.toString()) }) else null,
                modifier = Modifier.padding(horizontal = 12.dp)
            )
        }
        entry(stringResource(R.string.tab_projects), Icons.Default.Folder, current == "Home", 0, onProjects)
        entry(stringResource(R.string.projects_today), Icons.Default.Today, current == "Today", todayCount, onToday)
        entry(stringResource(R.string.mail_title), Icons.Default.Mail, current == "Mail", mailCount, onMail)
        entry(stringResource(R.string.wiki), Icons.AutoMirrored.Filled.MenuBook, current == "Wiki", 0, onWiki)
        HorizontalDivider(Modifier.padding(horizontal = 28.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        entry(stringResource(R.string.new_chat), Icons.Outlined.ChatBubbleOutline, false, 0, onNewChat)
        entry(stringResource(R.string.settings), Icons.Default.Settings, current == "Settings", 0, onSettings)
    }
}
