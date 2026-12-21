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
import androidx.compose.material.icons.filled.Event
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
            if (LocalInTabs.current) Spacer(Modifier.width(16.dp))
            else IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "back") }
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 18.dp, bottom = 6.dp))
}

/** One task / appointment / to-do: large checkbox, title, when. */
@Composable
internal fun ItemRow(item: ProjectItem, project: Project? = null, onToggle: () -> Unit, onClick: () -> Unit, compact: Boolean = false,
                     /** The next thing due in the project: the date is shown in the accent colour. */
                     next: Boolean = false) {
    val locale = Locale.getDefault()
    val box = if (compact) 40.dp else 48.dp
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .padding(vertical = if (compact) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (item.kind == ItemKind.APPOINTMENT) {
            Box(Modifier.size(box), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Event, contentDescription = null,
                    modifier = Modifier.size(if (compact) 20.dp else 22.dp), tint = MaterialTheme.colorScheme.primary)
            }
        } else {
            Checkbox(checked = !item.isOpen, onCheckedChange = { onToggle() }, modifier = Modifier.size(box))
        }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(
                item.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge.copy(fontSize = if (compact) 15.sp else 16.sp,
                    textDecoration = if (item.isOpen) null else TextDecoration.LineThrough),
                color = if (item.isOpen) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
            )
            val sub = listOfNotNull(
                (item.date ?: item.time)?.let { ProjectActions.formatDate(item.localDate, item.time, locale) + (item.endTime?.let { "–$it" } ?: "") },
                item.location.takeIf { it.isNotBlank() }?.let { "📍 $it" },
                item.repeat.takeIf { it != Repeat.NONE }?.let { "🔁" },
                project?.let { if (compact) it.icon else "${it.icon} ${it.title}" }
            ).joinToString(" · ")
            if (sub.isNotBlank()) Text(sub, style = MaterialTheme.typography.bodySmall,
                color = if (next) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ───────────────────────────── Today ─────────────────────────────

/**
 * Everything due across all projects. The bar at the bottom looks like the chat input:
 * tapping it (or the mic) opens the Inbox chat, where whatever is said gets saved.
 */
@Composable
fun TodayScreen(
    projects: List<Project>,
    items: List<ProjectItem>,
    onBack: () -> Unit,
    onToggle: (ProjectItem) -> Unit,
    onEditItem: (ProjectItem) -> Unit,
    onAdd: (record: Boolean) -> Unit
) {
    RequestNotificationPermission()
    val today = remember { LocalDate.now() }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        ScreenTopBar(stringResource(R.string.projects_today), onBack)
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp)
        ) { todayContent(projects, items, today, onToggle, onEditItem) }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
        Row(
            Modifier.fillMaxWidth().padding(bottom = navBarBottom())
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.weight(1f).height(40.dp).clip(RoundedCornerShape(20.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).clickable { onAdd(false) }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(stringResource(R.string.today_add_hint), color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge)
            }
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(40.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary)
                    .clickable { onAdd(true) },
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Mic, contentDescription = stringResource(R.string.record_voice),
                    tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(20.dp))
            }
        }
    }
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
