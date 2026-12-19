package com.miniichat.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.miniichat.R
import com.miniichat.data.Conversation
import com.miniichat.projects.Agenda
import com.miniichat.projects.Dates
import com.miniichat.projects.ItemKind
import com.miniichat.projects.Project
import com.miniichat.projects.ProjectActions
import com.miniichat.projects.ProjectItem
import com.miniichat.projects.Repeat
import com.miniichat.wiki.WikiNote
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Ask once for the notification permission (Android 13+), needed for reminders. */
@Composable
private fun RequestNotificationPermission() {
    if (Build.VERSION.SDK_INT < 33) return
    val ctx = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@Composable
private fun ScreenTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Column(Modifier.padding(WindowInsets.statusBars.asPaddingValues())) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "back") }
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
    }
}

/** Big, friendly primary button (one tap to talk). */
@Composable
private fun BigButton(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, primary: Boolean = true, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center
    ) {
        val fg = if (primary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, color = fg, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 18.dp, bottom = 6.dp))
}

/** One task / appointment / to-do: large checkbox, title, when. */
@Composable
private fun ItemRow(item: ProjectItem, project: Project? = null, onToggle: () -> Unit, onClick: () -> Unit) {
    val locale = Locale.getDefault()
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (item.kind == ItemKind.APPOINTMENT) {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { Text("📅", fontSize = 22.sp) }
        } else {
            Checkbox(checked = !item.isOpen, onCheckedChange = { onToggle() }, modifier = Modifier.size(48.dp))
        }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(
                item.title, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp,
                    textDecoration = if (item.isOpen) null else TextDecoration.LineThrough),
                color = if (item.isOpen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            val sub = listOfNotNull(
                (item.date ?: item.time)?.let { ProjectActions.formatDate(item.localDate, item.time, locale) + (item.endTime?.let { "–$it" } ?: "") },
                item.location.takeIf { it.isNotBlank() }?.let { "📍 $it" },
                item.repeat.takeIf { it != Repeat.NONE }?.let { "🔁" },
                project?.let { "${it.icon} ${it.title}" }
            ).joinToString(" · ")
            if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ───────────────────────────── list + Today ─────────────────────────────

@Composable
fun ProjectsScreen(
    projects: List<Project>,
    items: List<ProjectItem>,
    tab: Int,
    onTab: (Int) -> Unit,
    onBack: () -> Unit,
    onOpenProject: (String) -> Unit,
    onToggle: (ProjectItem) -> Unit,
    onEditItem: (ProjectItem) -> Unit,
    onNewByChat: () -> Unit,
    onCreate: (String) -> Unit
) {
    RequestNotificationPermission()
    var askTitle by remember { mutableStateOf(false) }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    val today = remember { LocalDate.now() }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenTopBar(stringResource(R.string.projects), onBack)
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { onTab(0) }, text = { Text(stringResource(R.string.projects_today)) })
            Tab(selected = tab == 1, onClick = { onTab(1) }, text = { Text(stringResource(R.string.projects_list)) })
        }
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)
        ) {
            if (tab == 0) todayContent(projects, items, today, onToggle, onEditItem)
            else {
                val shown = projects.filter { it.archived == showArchived }
                if (shown.isEmpty()) item {
                    Text(stringResource(R.string.projects_empty), style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 24.dp))
                }
                items(shown, key = { it.id }) { p -> ProjectCard(p, items.filter { it.projectId == p.id }) { onOpenProject(p.id) } }
                if (projects.any { it.archived } || showArchived) item {
                    TextButton(onClick = { showArchived = !showArchived }) {
                        Text(stringResource(if (showArchived) R.string.project_show_active else R.string.project_show_archived))
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp).padding(WindowInsets.navigationBars.asPaddingValues()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            BigButton(stringResource(R.string.project_new_voice), Icons.Default.Mic, onClick = onNewByChat)
            if (tab == 1) BigButton(stringResource(R.string.project_new), Icons.Default.Add, primary = false) { askTitle = true }
        }
    }
    if (askTitle) TextPromptDialog(
        title = stringResource(R.string.project_new), label = stringResource(R.string.project_title_hint),
        initial = "", onDismiss = { askTitle = false }
    ) { t -> askTitle = false; if (t.isNotBlank()) onCreate(t) }
}

private fun LazyListScope.todayContent(
    projects: List<Project>, items: List<ProjectItem>, today: LocalDate,
    onToggle: (ProjectItem) -> Unit, onEditItem: (ProjectItem) -> Unit
) {
    val day = Agenda.day(items, projects, today)
    item {
        Text(today.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(Locale.getDefault())),
            style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
    }
    if (day.appointments.isEmpty() && day.due.isEmpty() && day.stillOpen.isEmpty()) item {
        Text(stringResource(R.string.today_empty), style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
    }
    fun section(titleRes: Int, list: List<Agenda.Entry>) {
        if (list.isEmpty()) return
        item(key = "h$titleRes") { SectionTitle(stringResource(titleRes)) }
        items(list, key = { "$titleRes-" + it.item.id }) { e -> ItemRow(e.item, e.project, { onToggle(e.item) }, { onEditItem(e.item) }) }
    }
    section(R.string.project_appointments_today, day.appointments)
    section(R.string.project_due_today, day.due)
    section(R.string.project_still_open, day.stillOpen)
    section(R.string.project_upcoming, day.upcoming)
    section(R.string.project_someday, day.someday)
}

@Composable
private fun ProjectCard(p: Project, items: List<ProjectItem>, onClick: () -> Unit) {
    val open = items.filter { it.isOpen }
    val next = open.filter { it.localDate != null }.minByOrNull { it.sortKey }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 5.dp).clip(RoundedCornerShape(16.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .clickable(onClick = onClick).padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.icon, fontSize = 24.sp)
            Spacer(Modifier.width(10.dp))
            Text(p.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.project_open_count, open.size) +
                (next?.let { " · " + stringResource(R.string.project_next) + " " + ProjectActions.describe(it) } ?: ""),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis
        )
    }
}

// ───────────────────────────── one project ─────────────────────────────

@Composable
fun ProjectDetailScreen(
    project: Project,
    items: List<ProjectItem>,
    notes: List<WikiNote>,
    chats: List<Conversation>,
    onBack: () -> Unit,
    onTalk: () -> Unit,
    onToggle: (ProjectItem) -> Unit,
    onEditItem: (ProjectItem) -> Unit,
    onNewItem: () -> Unit,
    onOpenNote: (String) -> Unit,
    onOpenChat: (String) -> Unit,
    onOpenPage: () -> Unit,
    onRename: (String) -> Unit,
    onArchive: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var showDone by rememberSaveable(project.id) { mutableStateOf(false) }
    val open = items.filter { it.isOpen }.sortedBy { it.sortKey }
    val done = items.filter { !it.isOpen }.sortedByDescending { it.completedAt ?: it.updated }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenTopBar("${project.icon} ${project.title}", onBack) {
            IconButton(onClick = onOpenPage) { Icon(Icons.Outlined.Description, contentDescription = stringResource(R.string.project_page)) }
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "more") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, onClick = { menu = false; rename = true })
                    DropdownMenuItem(text = { Text(stringResource(R.string.item_add)) }, onClick = { menu = false; onNewItem() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.project_export)) }, onClick = { menu = false; onExport() })
                    DropdownMenuItem(text = { Text(stringResource(if (project.archived) R.string.unarchive else R.string.archive)) },
                        onClick = { menu = false; onArchive(!project.archived) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; confirmDelete = true })
                }
            }
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)) {
            if (project.description.isNotBlank()) item {
                Text(project.description, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (items.isEmpty()) item {
                Text(stringResource(R.string.project_empty), style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp))
            }
            fun section(titleRes: Int, list: List<ProjectItem>, key: String) {
                if (list.isEmpty()) return
                item(key = "h-$key") { SectionTitle(stringResource(titleRes)) }
                items(list, key = { "$key-" + it.id }) { i -> ItemRow(i, null, { onToggle(i) }, { onEditItem(i) }) }
            }
            section(R.string.project_appointments, open.filter { it.kind == ItemKind.APPOINTMENT }, "a")
            section(R.string.project_tasks, open.filter { it.kind == ItemKind.TASK }, "t")
            val lists = open.filter { it.kind == ItemKind.TODO }.groupBy { it.list }
            for ((name, list) in lists.toSortedMap(String.CASE_INSENSITIVE_ORDER)) {
                item(key = "hl-$name") { SectionTitle("☑ " + name.ifBlank { stringResource(R.string.project_todos) }) }
                items(list.sortedBy { it.created }, key = { "l-" + it.id }) { i -> ItemRow(i, null, { onToggle(i) }, { onEditItem(i) }) }
            }
            if (done.isNotEmpty()) {
                item(key = "h-done") {
                    TextButton(onClick = { showDone = !showDone }, modifier = Modifier.padding(top = 12.dp)) {
                        Text(stringResource(R.string.project_done_count, done.size) + if (showDone) " ▴" else " ▾")
                    }
                }
                if (showDone) items(done.take(50), key = { "d-" + it.id }) { i -> ItemRow(i, null, { onToggle(i) }, { onEditItem(i) }) }
            }
            if (notes.isNotEmpty()) {
                item(key = "h-notes") { SectionTitle(stringResource(R.string.project_notes)) }
                items(notes.sortedByDescending { it.updated }, key = { "n-" + it.id }) { n ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onOpenNote(n.id) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Description, null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(10.dp))
                        Text(n.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (chats.isNotEmpty()) {
                item(key = "h-chats") { SectionTitle(stringResource(R.string.project_chats)) }
                items(chats.sortedByDescending { it.updatedAt }.take(20), key = { "c-" + it.id }) { c ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onOpenChat(c.id) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.ChatBubbleOutline, null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(10.dp))
                        Text(c.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Column(Modifier.padding(horizontal = 18.dp, vertical = 10.dp).padding(WindowInsets.navigationBars.asPaddingValues())) {
            BigButton(stringResource(R.string.project_talk), Icons.Default.Mic, onClick = onTalk)
        }
    }

    if (rename) TextPromptDialog(stringResource(R.string.rename), stringResource(R.string.project_title_hint), project.title,
        onDismiss = { rename = false }) { t -> rename = false; if (t.isNotBlank()) onRename(t) }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) {
            Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } },
        title = { Text(stringResource(R.string.delete)) },
        text = { Text(stringResource(R.string.project_delete_confirm, project.title)) }
    )
}

// ───────────────────────────── item editor ─────────────────────────────

/** Small manual editor for corrections; most changes are meant to happen by talking in the chat. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ItemEditDialog(
    item: ProjectItem,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (ProjectItem) -> Unit,
    onDelete: () -> Unit
) {
    var kind by remember(item.id) { mutableStateOf(item.kind) }
    var title by remember(item.id) { mutableStateOf(item.title) }
    var date by remember(item.id) { mutableStateOf(item.date.orEmpty()) }
    var time by remember(item.id) { mutableStateOf(item.time.orEmpty()) }
    var end by remember(item.id) { mutableStateOf(item.endTime.orEmpty()) }
    var location by remember(item.id) { mutableStateOf(item.location) }
    var list by remember(item.id) { mutableStateOf(item.list) }
    var notes by remember(item.id) { mutableStateOf(item.notes) }
    val dateOk = date.isBlank() || Dates.normDate(date) != null
    val timeOk = time.isBlank() || Dates.normTime(time) != null
    val today = LocalDate.now()

    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(enabled = title.isNotBlank() && dateOk && timeOk, onClick = {
                val d = date.takeIf { it.isNotBlank() }?.let { Dates.normDate(it) }
                onSave(item.copy(
                    kind = if (kind == ItemKind.APPOINTMENT && d == null) ItemKind.TASK else kind,
                    title = title.trim(), date = d,
                    time = time.takeIf { it.isNotBlank() }?.let { Dates.normTime(it) },
                    endTime = end.takeIf { it.isNotBlank() }?.let { Dates.normTime(it) },
                    location = location.trim(), list = if (kind == ItemKind.TODO) list.trim() else "",
                    notes = notes.trim(),
                    snoozedUntil = if (d != item.date || time != item.time.orEmpty()) null else item.snoozedUntil
                ))
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            Row {
                if (!isNew) TextButton(onClick = onDelete) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
        title = { Text(stringResource(if (isNew) R.string.item_add else R.string.edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(ItemKind.APPOINTMENT to R.string.item_kind_appointment, ItemKind.TASK to R.string.item_kind_task,
                        ItemKind.TODO to R.string.item_kind_todo).forEach { (k, res) ->
                        Chip(stringResource(res), selected = kind == k) { kind = k }
                    }
                }
                OutlinedTextField(title, { title = it }, label = { Text(stringResource(R.string.item_title)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(date, { date = it }, label = { Text(stringResource(R.string.item_date)) }, singleLine = true,
                    isError = !dateOk, placeholder = { Text("YYYY-MM-DD") }, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(stringResource(R.string.item_today), selected = date == today.toString()) { date = today.toString() }
                    Chip(stringResource(R.string.item_tomorrow), selected = date == today.plusDays(1).toString()) { date = today.plusDays(1).toString() }
                    Chip(stringResource(R.string.item_no_date), selected = date.isBlank()) { date = ""; time = ""; end = "" }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(time, { time = it }, label = { Text(stringResource(R.string.item_time)) }, singleLine = true,
                        isError = !timeOk, placeholder = { Text("09:00") }, modifier = Modifier.weight(1f))
                    if (kind == ItemKind.APPOINTMENT) OutlinedTextField(end, { end = it }, label = { Text(stringResource(R.string.item_end)) },
                        singleLine = true, placeholder = { Text("10:00") }, modifier = Modifier.weight(1f))
                }
                if (kind == ItemKind.APPOINTMENT) OutlinedTextField(location, { location = it },
                    label = { Text(stringResource(R.string.item_location)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (kind == ItemKind.TODO) OutlinedTextField(list, { list = it },
                    label = { Text(stringResource(R.string.item_list)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(notes, { notes = it }, label = { Text(stringResource(R.string.item_notes)) }, modifier = Modifier.fillMaxWidth())
            }
        }
    )
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.labelLarge
    )
}
