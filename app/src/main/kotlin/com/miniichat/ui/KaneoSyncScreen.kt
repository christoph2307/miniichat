package com.miniichat.ui

import com.miniichat.util.tr
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.miniichat.ChatViewModel
import com.miniichat.R
import com.miniichat.mcp.sync.Choice
import com.miniichat.mcp.sync.DiffKind
import com.miniichat.mcp.sync.Dir
import com.miniichat.mcp.sync.Field
import com.miniichat.mcp.sync.FieldChange
import com.miniichat.mcp.sync.KaneoReview
import com.miniichat.mcp.sync.ProjectLink
import com.miniichat.mcp.sync.TaskDiff
import com.miniichat.projects.Project
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Sync with Kaneo in one list: what to send (phone changes, ticked per task or per project; only
 * those are written to Kaneo) and below it what comes from Kaneo (always taken over, Kaneo wins).
 * The button says exactly what will happen. A phone change can also be thrown away (⋮).
 */
@Composable
fun KaneoSyncScreen(
    ui: ChatViewModel.KaneoReviewUi,
    projects: List<Project>,
    onApply: (Map<String, Choice>) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit
) {
    val review = ui.review
    val applying = ui.phase == ChatViewModel.ReviewPhase.APPLYING

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(WindowInsets.statusBars.asPaddingValues()).padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose, enabled = !applying) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.kaneo_sync_title), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium),
                    modifier = Modifier.semantics { heading() })
                Text(ui.serverName, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        when {
            ui.phase == ChatViewModel.ReviewPhase.LOADING -> Centered {
                CircularProgressIndicator()
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.kaneo_sync_comparing), style = MaterialTheme.typography.bodyLarge)
            }
            ui.error != null && review == null -> Centered {
                Icon(Icons.Default.CloudOff, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.height(12.dp))
                Text(ui.error, style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.kaneo_sync_offline_hint), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                Button(onClick = onRetry) { Text(stringResource(R.string.kaneo_sync_retry)) }
            }
            review == null -> Unit
            else -> ReviewBody(ui, review, projects, applying, onApply, Modifier.weight(1f))
        }
    }
}

@Composable
private fun ReviewBody(
    ui: ChatViewModel.KaneoReviewUi, review: KaneoReview, projects: List<Project>, applying: Boolean,
    onApply: (Map<String, Choice>) -> Unit, modifier: Modifier
) {
    val choices = remember(review.at) { mutableStateMapOf<String, Choice>() }
    val byId = remember(projects) { projects.associateBy { it.id } }
    val links = remember(review.at) { review.links.associateBy { it.project.id } }
    fun label(id: String) = byId[id]?.let { "${it.icon} ${it.title}" } ?: id
    /** By project, the one the sync was started from first. */
    fun List<TaskDiff>.grouped() = groupBy { it.projectId }.toList().sortedByDescending { it.first == ui.focus }

    val incoming = remember(review.at) { review.incoming.filter { it.visible } }
    // a project missing in Kaneo is no row of its own: it is created with the first task sent (KaneoReview.complete)
    val outgoing = remember(review.at) { review.outgoing.filter { it.visible && it.kind != DiffKind.NEW_PROJECT } }
    var showIncoming by remember(review.at) { mutableStateOf(outgoing.isEmpty() || incoming.any { it.overridesPhone }) }
    fun set(list: List<TaskDiff>, push: Boolean) = list.forEach {
        if (choices[it.key] != Choice.DISCARD) choices[it.key] = if (push) Choice.PUSH else Choice.SKIP
    }

    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp)) {
        if (review.isEmpty) item(key = "same") {
            Column(Modifier.fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.DoneAll, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.kaneo_sync_same), style = MaterialTheme.typography.bodyLarge)
            }
        }
        items(review.errors.distinct(), key = { "err-$it" }) { e ->
            Text("⚠ $e", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(4.dp))
        }

        // ── to Kaneo: only what is ticked ──
        if (outgoing.isNotEmpty()) {
            item(key = "h-out") {
                val open = outgoing.filter { choices[it.key] != Choice.DISCARD }
                val all = open.isNotEmpty() && open.all { choices[it.key] == Choice.PUSH }
                SectionHeader(Icons.Default.CloudUpload, stringResource(R.string.kaneo_sync_to_kaneo), stringResource(R.string.kaneo_sync_to_kaneo_hint)) {
                    TextButton(onClick = { set(outgoing, !all) }, enabled = open.isNotEmpty() && !applying) {
                        Text(stringResource(if (all) R.string.kaneo_sync_select_none else R.string.kaneo_sync_select_all))
                    }
                }
            }
            items(outgoing.grouped(), key = { "o-" + it.first }) { (pid, list) ->
                OutgoingCard(label(pid), links[pid], list, choices, !applying, onAll = { set(list, it) }) { d, c -> choices[d.key] = c }
            }
        }

        // ── from Kaneo: always taken over ──
        if (incoming.isNotEmpty()) {
            item(key = "h-in") {
                SectionHeader(Icons.Default.CloudDownload, stringResource(R.string.kaneo_sync_from_kaneo, incoming.size),
                    stringResource(R.string.kaneo_sync_from_kaneo_hint), Modifier.clickable { showIncoming = !showIncoming }) {
                    Icon(if (showIncoming) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        stringResource(if (showIncoming) R.string.kaneo_sync_hide else R.string.kaneo_sync_show),
                        Modifier.padding(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (showIncoming) items(incoming.grouped(), key = { "i-" + it.first }) { (pid, list) ->
                Card {
                    Text(label(pid), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
                    list.forEach { d -> IncomingRow(d) }
                    Spacer(Modifier.height(6.dp))
                }
            }
        }
    }

    ApplyBar(incoming, outgoing, choices, applying) { onApply(review.complete(choices)) }
}

/** What will happen, in words, and the button that does it. */
@Composable
private fun ApplyBar(incoming: List<TaskDiff>, outgoing: List<TaskDiff>, choices: Map<String, Choice>, applying: Boolean, onApply: () -> Unit) {
    if (incoming.isEmpty() && outgoing.isEmpty()) return
    val push = outgoing.filter { choices[it.key] == Choice.PUSH }
    val discard = outgoing.filter { choices[it.key] == Choice.DISCARD }
    val later = outgoing.size - push.size - discard.size
    val deletedThere = push.count { it.kind == DiffKind.DELETED }
    val deletedHere = incoming.count { it.kind == DiffKind.DELETED } + discard.count { it.kind == DiffKind.NEW }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
    Column(Modifier.fillMaxWidth().padding(WindowInsets.navigationBars.asPaddingValues()).padding(horizontal = 16.dp, vertical = 10.dp)) {
        if (deletedThere > 0) Text(stringResource(R.string.kaneo_sync_deletes_kaneo, deletedThere), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
        if (deletedHere > 0) Text(stringResource(R.string.kaneo_sync_deletes_phone, deletedHere), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error)
        if (later > 0) Text(stringResource(R.string.kaneo_sync_later, later), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        Button(onClick = onApply, enabled = !applying && (push.isNotEmpty() || discard.isNotEmpty() || incoming.isNotEmpty()),
            modifier = Modifier.fillMaxWidth().height(48.dp)) {
            if (applying) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(when {
                push.isNotEmpty() && incoming.isNotEmpty() -> stringResource(R.string.kaneo_sync_do_both, push.size, incoming.size)
                push.isNotEmpty() -> stringResource(R.string.kaneo_sync_do_send, push.size)
                incoming.isNotEmpty() -> stringResource(R.string.kaneo_sync_do_take, incoming.size)
                discard.isNotEmpty() -> stringResource(R.string.kaneo_sync_apply)
                else -> stringResource(R.string.kaneo_sync_do_nothing)
            }, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
    }
}

@Composable
private fun SectionHeader(icon: ImageVector, title: String, hint: String, modifier: Modifier = Modifier, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(12.dp)).then(modifier).padding(start = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action()
    }
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
        .animateContentSize()) { content() }
}

/** The phone changes of one project; the box in its header ticks them all. */
@Composable
private fun OutgoingCard(title: String, link: ProjectLink?, list: List<TaskDiff>, choices: Map<String, Choice>, enabled: Boolean,
                         onAll: (Boolean) -> Unit, onChoice: (TaskDiff, Choice) -> Unit) {
    val open = list.filter { choices[it.key] != Choice.DISCARD }
    val ticked = open.count { choices[it.key] == Choice.PUSH }
    val state = when { ticked == 0 -> ToggleableState.Off; ticked == open.size -> ToggleableState.On; else -> ToggleableState.Indeterminate }
    val canTick = enabled && open.isNotEmpty()
    Card {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant)
            .triStateToggleable(state, enabled = canTick, role = Role.Checkbox) { onAll(state != ToggleableState.On) }
            .padding(end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            TriStateCheckbox(state, onClick = null, enabled = canTick, modifier = Modifier.padding(14.dp).size(24.dp))
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val target = when {
                    link == null -> null
                    link.kaneoId == null -> stringResource(R.string.kaneo_sync_creates_project)
                    link.kaneoName.isBlank() -> null
                    else -> "→ ${link.kaneoName}"
                }
                if (target != null) Text(target, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("$ticked/${open.size}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        list.forEach { d -> OutgoingRow(d, choices[d.key] ?: Choice.SKIP, enabled) { onChoice(d, it) } }
        Spacer(Modifier.height(4.dp))
    }
}

/** What happened to the task: a small coloured symbol with a word. */
@Composable
private fun KindTag(d: TaskDiff) {
    val (icon, text) = when (d.kind) {
        DiffKind.NEW -> Icons.Default.Add to if (d.overridesPhone) R.string.kaneo_kind_restored else R.string.kaneo_kind_new
        DiffKind.CHANGED -> Icons.Default.Edit to R.string.kaneo_kind_changed
        DiffKind.DONE -> Icons.Default.Check to R.string.kaneo_kind_done
        DiffKind.REOPENED -> Icons.Default.Replay to R.string.kaneo_kind_reopened
        DiffKind.DELETED, DiffKind.FORGET -> Icons.Default.Delete to
            if (d.dir == Dir.TO_KANEO) R.string.kaneo_kind_deleted_phone else R.string.kaneo_kind_deleted
        DiffKind.NEW_PROJECT -> Icons.Default.Add to R.string.kaneo_kind_new
    }
    val color = when (d.kind) {
        DiffKind.DELETED -> MaterialTheme.colorScheme.error
        DiffKind.DONE -> Color(0xFF22A45D)
        else -> MaterialTheme.colorScheme.primary
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(14.dp), tint = color)
        Spacer(Modifier.width(4.dp))
        Text(stringResource(text), style = MaterialTheme.typography.labelMedium, color = color)
    }
}

@Composable
private fun fieldLabel(f: Field): String = stringResource(when (f) {
    Field.TITLE -> R.string.kaneo_field_title
    Field.DUE -> R.string.kaneo_field_due
    Field.STATUS -> R.string.kaneo_field_status
    Field.LOCATION -> R.string.kaneo_field_location
    Field.LIST -> R.string.kaneo_field_list
    Field.NOTES -> R.string.kaneo_field_notes
})

/** "2027-01-10 09:00" → "Sun, 10 Jan 2027 09:00". */
private fun readableDue(s: String): String = runCatching {
    LocalDate.parse(s.take(10)).format(DateTimeFormatter.ofPattern(tr("EEE, d MMM yyyy", "EEE, d. MMM yyyy"))) + s.drop(10)
}.getOrDefault(s)

/** Changed tasks: one line per field, old value struck through → new value. New tasks: their values on one line, then the notes. */
@Composable
private fun Changes(d: TaskDiff) {
    val none = stringResource(R.string.kaneo_value_none)
    fun v(c: FieldChange, s: String) = (if (c.field == Field.DUE) readableDue(s) else s.replace('\n', ' ')).trim()
        .let { if (it.length > 80) it.take(80) + "…" else it }
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val small = MaterialTheme.typography.bodySmall
    if (d.kind == DiffKind.NEW) {
        val line = d.changes.filter { it.new.isNotBlank() && it.field in setOf(Field.DUE, Field.LOCATION, Field.LIST) }.joinToString("  ·  ") {
            (when (it.field) { Field.DUE -> "📅 "; Field.LOCATION -> "📍 "; else -> "☑ " }) + v(it, it.new)
        }
        if (line.isNotEmpty()) Text(line, style = small, color = quiet, maxLines = 2, overflow = TextOverflow.Ellipsis)
        d.changes.firstOrNull { it.field == Field.STATUS && it.new == "done" }?.let {
            Text(stringResource(R.string.kaneo_status_done), style = small, color = quiet)
        }
        d.changes.firstOrNull { it.field == Field.NOTES && it.new.isNotBlank() }?.let {
            Text(v(it, it.new), style = small, color = quiet, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        return
    }
    d.changes.forEach { c ->
        if (c.field == Field.STATUS) {
            // done / open again is already said by the symbol unless something else changed too
            if (d.kind == DiffKind.CHANGED) Text(fieldLabel(c.field) + ": " +
                stringResource(if (c.new == "done") R.string.kaneo_status_done else R.string.kaneo_status_open), style = small, color = quiet)
            return@forEach
        }
        val label = fieldLabel(c.field)
        Text(buildAnnotatedString {
            append("$label: ")
            val old = v(c, c.old)
            if (old.isNotEmpty()) { withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(old) }; append("  →  ") }
            withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface)) { append(v(c, c.new).ifEmpty { none }) }
        }, style = small, color = quiet, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun IncomingRow(d: TaskDiff) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(d.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        KindTag(d)
        Changes(d)
        if (d.overridesPhone) Text(stringResource(R.string.kaneo_overrides_phone), style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun OutgoingRow(d: TaskDiff, choice: Choice, enabled: Boolean, onChoice: (Choice) -> Unit) {
    val discarded = choice == Choice.DISCARD
    var menu by remember { mutableStateOf(false) }
    // what "discard" does to this task on the phone
    val (discardLabel, discardedLabel) = when (d.kind) {
        DiffKind.NEW -> R.string.kaneo_discard_new to R.string.kaneo_discarded_new
        DiffKind.DELETED -> R.string.kaneo_discard_deleted to R.string.kaneo_discarded_deleted
        else -> R.string.kaneo_discard to R.string.kaneo_discarded
    }
    Row(
        Modifier.fillMaxWidth()
            .toggleable(value = choice == Choice.PUSH, enabled = enabled && !discarded, role = Role.Checkbox,
                onValueChange = { onChoice(if (it) Choice.PUSH else Choice.SKIP) }),
        verticalAlignment = Alignment.Top
    ) {
        Checkbox(checked = choice == Choice.PUSH, onCheckedChange = null, enabled = enabled && !discarded,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp).size(24.dp))
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text(d.title, style = MaterialTheme.typography.bodyLarge.copy(textDecoration = if (discarded) TextDecoration.LineThrough else null),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (discarded) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            if (discarded) Text(stringResource(discardedLabel), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
            else { KindTag(d); Changes(d) }
        }
        when {
            discarded -> TextButton(onClick = { onChoice(Choice.SKIP) }, enabled = enabled) { Text(stringResource(R.string.kaneo_keep)) }
            d.discardable -> Box {
                IconButton(onClick = { menu = true }, enabled = enabled) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.more_options), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(discardLabel)) }, onClick = { menu = false; onChoice(Choice.DISCARD) })
                }
            }
        }
    }
}
