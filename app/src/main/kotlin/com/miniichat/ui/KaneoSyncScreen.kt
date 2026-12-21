package com.miniichat.ui

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.miniichat.ChatViewModel
import com.miniichat.R
import com.miniichat.mcp.sync.Choice
import com.miniichat.mcp.sync.DiffKind
import com.miniichat.mcp.sync.Field
import com.miniichat.mcp.sync.FieldChange
import com.miniichat.mcp.sync.TaskDiff
import com.miniichat.projects.Project

/**
 * Sync with Kaneo as a diff: Kaneo always wins, so everything changed there is taken over (listed
 * for information). Phone changes are only written to Kaneo when ticked; each can also be thrown
 * away (the phone takes Kaneo's version) or left for a later sync.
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
    val choices = remember(review?.at) { mutableStateMapOf<String, Choice>() }
    val byId = remember(projects) { projects.associateBy { it.id } }
    fun projectLabel(id: String) = byId[id]?.let { "${it.icon} ${it.title}" } ?: id

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(WindowInsets.statusBars.asPaddingValues()).padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onClose, enabled = ui.phase != ChatViewModel.ReviewPhase.APPLYING) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.kaneo_sync_title), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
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
            else -> {
                val incoming = review.incoming.filter { it.visible }
                val outgoing = review.outgoing.filter { it.visible }
                // phone changes whose project is not in Kaneo yet need that project ticked as well
                fun choose(d: TaskDiff, c: Choice) {
                    choices[d.key] = c
                    if (d.kind == DiffKind.NEW_PROJECT && c != Choice.PUSH)
                        outgoing.filter { it.needsProject == d.key && choices[it.key] == Choice.PUSH }.forEach { choices[it.key] = Choice.SKIP }
                    if (c == Choice.PUSH) d.needsProject?.let { choices[it] = Choice.PUSH }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                    item(key = "intro") {
                        Text(stringResource(R.string.kaneo_sync_intro), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
                    }
                    if (review.isEmpty) item(key = "same") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.DoneAll, null, Modifier.size(44.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.kaneo_sync_same), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                    review.errors.forEach { e -> item(key = "err-$e") {
                        Text("⚠ $e", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(4.dp))
                    } }

                    // ── from Kaneo: always taken over ──
                    if (incoming.isNotEmpty()) {
                        item(key = "h-in") {
                            SectionHeader(Icons.Default.CloudDownload, stringResource(R.string.kaneo_sync_from_kaneo, incoming.size),
                                stringResource(R.string.kaneo_sync_from_kaneo_hint))
                        }
                        incoming.groupBy { it.projectId }.forEach { (pid, list) ->
                            item(key = "pi-$pid") { ProjectLabel(projectLabel(pid)) }
                            items(list, key = { "i-" + it.key }) { d -> IncomingRow(d) }
                        }
                    }

                    // ── from the phone: only what is ticked ──
                    if (outgoing.isNotEmpty()) {
                        item(key = "h-out") {
                            SectionHeader(Icons.Default.CloudUpload, stringResource(R.string.kaneo_sync_from_phone, outgoing.size),
                                stringResource(R.string.kaneo_sync_from_phone_hint))
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = { outgoing.forEach { choices[it.key] = Choice.PUSH } }) { Text(stringResource(R.string.kaneo_sync_select_all)) }
                                TextButton(onClick = { outgoing.forEach { choices[it.key] = Choice.SKIP } }) { Text(stringResource(R.string.kaneo_sync_select_none)) }
                            }
                        }
                        outgoing.groupBy { it.projectId }.forEach { (pid, list) ->
                            item(key = "po-$pid") { ProjectLabel(projectLabel(pid)) }
                            items(list, key = { "o-" + it.key }) { d ->
                                OutgoingRow(d, choices[d.key] ?: Choice.SKIP) { c -> choose(d, c) }
                            }
                        }
                    }
                }

                // ── apply ──
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
                val push = outgoing.count { choices[it.key] == Choice.PUSH }
                val discard = outgoing.count { choices[it.key] == Choice.DISCARD }
                Column(Modifier.fillMaxWidth().padding(WindowInsets.navigationBars.asPaddingValues()).padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Text(
                        stringResource(R.string.kaneo_sync_summary, incoming.size, push, discard, outgoing.size - push - discard),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onClose, enabled = ui.phase != ChatViewModel.ReviewPhase.APPLYING) {
                            Text(stringResource(R.string.cancel))
                        }
                        Button(
                            onClick = { onApply(choices.toMap()) },
                            enabled = ui.phase == ChatViewModel.ReviewPhase.READY && !review.isEmpty,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (ui.phase == ChatViewModel.ReviewPhase.APPLYING) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(stringResource(R.string.kaneo_sync_apply))
                        }
                    }
                }
            }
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
private fun SectionHeader(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, hint: String) {
    Column(Modifier.fillMaxWidth().padding(start = 4.dp, top = 20.dp, bottom = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        }
        Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ProjectLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp, top = 12.dp, bottom = 2.dp))
}

@Composable
private fun kindLabel(d: TaskDiff): String = stringResource(when (d.kind) {
    DiffKind.NEW -> if (d.overridesPhone) R.string.kaneo_kind_restored else R.string.kaneo_kind_new
    DiffKind.CHANGED -> R.string.kaneo_kind_changed
    DiffKind.DONE -> R.string.kaneo_kind_done
    DiffKind.REOPENED -> R.string.kaneo_kind_reopened
    DiffKind.DELETED -> if (d.dir == com.miniichat.mcp.sync.Dir.TO_KANEO) R.string.kaneo_kind_deleted_phone else R.string.kaneo_kind_deleted
    DiffKind.NEW_PROJECT -> R.string.kaneo_kind_new_project
    DiffKind.FORGET -> R.string.kaneo_kind_deleted
})

@Composable
private fun fieldLabel(f: Field): String = stringResource(when (f) {
    Field.TITLE -> R.string.kaneo_field_title
    Field.DUE -> R.string.kaneo_field_due
    Field.STATUS -> R.string.kaneo_field_status
    Field.LOCATION -> R.string.kaneo_field_location
    Field.LIST -> R.string.kaneo_field_list
    Field.NOTES -> R.string.kaneo_field_notes
})

/** "Due: 2027-01-10 → 2027-01-12" — one line per changed field; for new tasks just the values. */
@Composable
private fun Changes(changes: List<FieldChange>, isNew: Boolean) {
    val none = stringResource(R.string.kaneo_value_none)
    fun v(s: String) = s.replace('\n', ' ').let { if (it.length > 80) it.take(80) + "…" else it }.ifBlank { none }
    changes.forEach { c ->
        val text = when {
            c.field == Field.STATUS -> fieldLabel(c.field) + ": " + stringResource(if (c.new == "done") R.string.kaneo_status_done else R.string.kaneo_status_open)
            isNew -> fieldLabel(c.field) + ": " + v(c.new)
            else -> fieldLabel(c.field) + ": " + v(c.old) + "  →  " + v(c.new)
        }
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun IncomingRow(d: TaskDiff) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp)) {
        Column(Modifier.weight(1f)) {
            Text(d.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(kindLabel(d), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Changes(d.changes, d.kind == DiffKind.NEW)
            if (d.overridesPhone) Text(stringResource(R.string.kaneo_overrides_phone), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun OutgoingRow(d: TaskDiff, choice: Choice, onChoice: (Choice) -> Unit) {
    val discarded = choice == Choice.DISCARD
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .toggleable(value = choice == Choice.PUSH, enabled = !discarded, role = Role.Checkbox,
                onValueChange = { onChoice(if (it) Choice.PUSH else Choice.SKIP) })
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.Top
    ) {
        Checkbox(checked = choice == Choice.PUSH, onCheckedChange = null, enabled = !discarded,
            modifier = Modifier.padding(12.dp).size(24.dp))
        Column(Modifier.weight(1f).padding(top = 10.dp)) {
            Text(d.title, style = MaterialTheme.typography.bodyLarge.copy(textDecoration = if (discarded) TextDecoration.LineThrough else null),
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (discarded) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            Text(if (discarded) stringResource(R.string.kaneo_discarded) else kindLabel(d), style = MaterialTheme.typography.labelMedium,
                color = if (discarded) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Changes(d.changes, d.kind == DiffKind.NEW)
        }
        if (d.discardable) TextButton(onClick = { onChoice(if (discarded) Choice.SKIP else Choice.DISCARD) }, modifier = Modifier.padding(top = 2.dp)) {
            Text(stringResource(if (discarded) R.string.kaneo_keep else R.string.kaneo_discard))
        }
    }
}
