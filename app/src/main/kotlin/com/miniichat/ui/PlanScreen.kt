package com.miniichat.ui

import com.miniichat.util.tr
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.miniichat.R
import com.miniichat.mcp.McpServerConfig
import com.miniichat.plan.CriticalPath
import com.miniichat.plan.MatchKind
import com.miniichat.plan.Plan
import com.miniichat.plan.PlanApply
import com.miniichat.plan.PlanParser
import com.miniichat.plan.PlanTask
import com.miniichat.plan.Review
import com.miniichat.plan.Schedule
import com.miniichat.projects.Project
import java.time.LocalDate

data class PlanActions(
    val onGenerate: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onDiscard: () -> Unit = {},
    val onReview: (String, Review) -> Unit = { _, _ -> },
    val onReviewTree: (String, Review) -> Unit = { _, _ -> },
    val onEdit: (PlanTask) -> Unit = {},
    val onSchedule: (String?, Double) -> Unit = { _, _ -> },
    val onApply: () -> Unit = {},
    val onPushKaneo: (String) -> Unit = {}
)

/**
 * Review screen of a generated task plan. Every task starts as "to review"; only accepted tasks are
 * added to the project or pushed to Kaneo, and only when the user presses the button.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlanScreen(
    project: Project,
    plan: Plan?,
    phase: String?,
    phaseSources: List<String>,
    error: String?,
    kaneo: List<McpServerConfig>,
    busy: Boolean,
    actions: PlanActions,
    onBack: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PlanTask?>(null) }
    var confirmPush by remember { mutableStateOf<McpServerConfig?>(null) }
    var confirmRegenerate by remember { mutableStateOf(false) }
    val active = plan?.tasks?.filter { it.review != Review.REJECTED }.orEmpty()
    val slots = remember(plan) { CriticalPath.compute(active) }
    val chain = remember(plan, slots) { CriticalPath.criticalChain(active, slots).toSet() }
    val running = phase == "gathering" || phase == "thinking"

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.plan_title), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium))
                Text("${project.icon} ${project.title}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (busy) CircularProgressIndicator(Modifier.size(22.dp).padding(end = 4.dp), strokeWidth = 2.dp)
            if (plan != null) Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, null) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.plan_regenerate)) }, onClick = { menu = false; confirmRegenerate = true })
                    DropdownMenuItem({ Text(stringResource(R.string.plan_discard), color = MaterialTheme.colorScheme.error) },
                        onClick = { menu = false; actions.onDiscard() })
                }
            }
        }

        when {
            running -> Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Spacer(Modifier.height(16.dp))
                Text(stringResource(if (phase == "gathering") R.string.plan_gathering else R.string.plan_thinking),
                    style = MaterialTheme.typography.bodyLarge)
                if (phaseSources.isNotEmpty()) Text(phaseSources.joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                TextButton(onClick = actions.onCancel, modifier = Modifier.padding(top = 12.dp)) { Text(stringResource(R.string.cancel)) }
            }
            plan == null -> Column(Modifier.fillMaxWidth().padding(24.dp)) {
                Text(stringResource(R.string.plan_intro), style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(8.dp))
                Text(stringResource(R.string.plan_review_note), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                error?.let {
                    Text("⚠ $it", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(top = 12.dp))
                }
                Spacer(Modifier.height(16.dp))
                Button(onClick = actions.onGenerate) {
                    Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.plan_generate))
                }
            }
            else -> PlanBody(plan, slots, chain, error, actions, onEditTask = { editing = it }, modifier = Modifier.weight(1f))
        }

        if (plan != null && !running) {
            val accepted = plan.accepted
            val toAdd = accepted.count { it.itemId == null && (it.match == MatchKind.NEW || it.match == MatchKind.ENHANCE) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
            ) {
                Text(
                    stringResource(R.string.plan_counts, accepted.size, plan.pending, plan.tasks.count { it.review == Review.REJECTED }),
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = actions.onApply, enabled = toAdd > 0 && !busy, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.plan_apply, toAdd), maxLines = 1)
                    }
                    if (kaneo.isNotEmpty()) Button(
                        onClick = { confirmPush = kaneo.first() },
                        enabled = accepted.isNotEmpty() && !busy, modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.plan_push_kaneo, accepted.size), maxLines = 1) }
                }
            }
        }
    }

    editing?.let { t ->
        PlanTaskDialog(t, plan?.tasks.orEmpty(), onDismiss = { editing = null }, onSave = { actions.onEdit(it); editing = null })
    }
    confirmPush?.let { s ->
        val acc = plan?.accepted.orEmpty()
        AlertDialog(
            onDismissRequest = { confirmPush = null },
            title = { Text(stringResource(R.string.plan_push_title, s.name)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.plan_push_text,
                        acc.count { it.match == MatchKind.NEW && it.kaneoTaskId == null },
                        acc.count { it.match == MatchKind.ENHANCE },
                        acc.count { it.parent != null } + acc.sumOf { it.dependsOn.size }))
                    if ((plan?.pending ?: 0) > 0) Text(stringResource(R.string.plan_push_pending, plan!!.pending),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    if (kaneo.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        kaneo.forEach { k -> FilterChip(k.id == s.id, { confirmPush = k }, { Text(k.name) }) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { actions.onPushKaneo(s.id); confirmPush = null }) { Text(stringResource(R.string.plan_push_confirm)) } },
            dismissButton = { TextButton(onClick = { confirmPush = null }) { Text(stringResource(R.string.cancel)) } }
        )
    }
    if (confirmRegenerate) AlertDialog(
        onDismissRequest = { confirmRegenerate = false },
        text = { Text(stringResource(R.string.plan_regenerate_confirm)) },
        confirmButton = { TextButton(onClick = { confirmRegenerate = false; actions.onGenerate() }) { Text(stringResource(R.string.plan_regenerate)) } },
        dismissButton = { TextButton(onClick = { confirmRegenerate = false }) { Text(stringResource(R.string.cancel)) } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlanBody(
    plan: Plan,
    slots: Map<String, com.miniichat.plan.Slot>,
    chain: Set<String>,
    error: String?,
    actions: PlanActions,
    onEditTask: (PlanTask) -> Unit,
    modifier: Modifier
) {
    var scheduleOpen by remember { mutableStateOf(false) }
    val byKey = remember(plan) { plan.tasks.associateBy { it.key } }
    // parents first, each followed by its subtasks
    val ordered = remember(plan) {
        val children = plan.tasks.groupBy { it.parent }
        val out = mutableListOf<Pair<PlanTask, Int>>()
        fun add(t: PlanTask, depth: Int) { if (out.none { it.first.key == t.key }) { out += t to depth; children[t.key]?.forEach { add(it, depth + 1) } } }
        plan.tasks.filter { it.parent == null || it.parent !in byKey }.forEach { add(it, 0) }
        plan.tasks.filter { t -> out.none { it.first.key == t.key } }.forEach { add(it, 0) }
        out
    }
    val total = CriticalPath.totalHours(slots)
    val estimated = plan.tasks.any { it.estimateHours != null }

    LazyColumn(modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
        if (plan.summary.isNotBlank()) item(key = "summary") {
            Text(plan.summary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 6.dp))
        }
        item(key = "meta") {
            Column(Modifier.padding(bottom = 8.dp)) {
                if (plan.sourcesUsed.isNotEmpty()) Text(stringResource(R.string.plan_sources, plan.sourcesUsed.joinToString(" · ")),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                plan.warnings.take(3).forEach {
                    Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                error?.let { Text("⚠ $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text(
                        if (estimated) stringResource(R.string.plan_total, PlanApply.formatHours(total), chain.size)
                        else stringResource(R.string.plan_no_estimates),
                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { scheduleOpen = true }) {
                        Text(plan.startDate?.let { stringResource(R.string.plan_start_at, it) } ?: stringResource(R.string.plan_schedule))
                    }
                }
            }
        }
        items(ordered, key = { it.first.key }) { (t, depth) ->
            PlanTaskRow(t, depth, slots[t.key], plan, critical = t.key in chain || (slots[t.key]?.critical == true && depth == 0 &&
                plan.tasks.any { it.parent == t.key }), byKey, actions, onEditTask)
        }
    }
    if (scheduleOpen) ScheduleDialog(plan, onDismiss = { scheduleOpen = false }, onSave = { s, h -> actions.onSchedule(s, h); scheduleOpen = false })
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlanTaskRow(
    t: PlanTask, depth: Int, slot: com.miniichat.plan.Slot?, plan: Plan, critical: Boolean,
    byKey: Map<String, PlanTask>, actions: PlanActions, onEdit: (PlanTask) -> Unit
) {
    val rejected = t.review == Review.REJECTED
    val done = t.itemId != null || t.kaneoTaskId != null
    val hasChildren = byKey.values.any { it.parent == t.key }
    Row(
        Modifier.fillMaxWidth().padding(start = (depth * 22).dp, top = 4.dp, bottom = 4.dp).clip(RoundedCornerShape(12.dp))
            .border(1.dp, when {
                t.review == Review.ACCEPTED -> MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                else -> MaterialTheme.colorScheme.outlineVariant
            }, RoundedCornerShape(12.dp))
            .clickable { onEdit(t) }
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                when (t.match) {
                    MatchKind.NEW -> Badge(stringResource(R.string.plan_badge_new), MaterialTheme.colorScheme.primary)
                    MatchKind.SAME -> Badge(stringResource(R.string.plan_badge_exists), MaterialTheme.colorScheme.outline)
                    MatchKind.ENHANCE -> Badge(stringResource(R.string.plan_badge_enhance), Color(0xFFB7791F))
                }
                if (critical && !rejected) Badge(stringResource(R.string.plan_badge_critical), MaterialTheme.colorScheme.error)
                if (t.existingRef?.startsWith("K:") == true) Badge("Kaneo", MaterialTheme.colorScheme.outline)
                if (done) Badge("✓", MaterialTheme.colorScheme.primary)
            }
            Text(t.title, style = MaterialTheme.typography.bodyLarge.copy(
                textDecoration = if (rejected) TextDecoration.LineThrough else null,
                fontWeight = if (hasChildren) FontWeight.SemiBold else FontWeight.Normal),
                color = if (rejected) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            if (t.match == MatchKind.ENHANCE && t.enhancement.isNotBlank())
                Text("+ " + t.enhancement, style = MaterialTheme.typography.bodySmall, color = Color(0xFFB7791F), maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            val meta = buildList {
                t.estimateHours?.let { add("⏱ " + PlanApply.formatHours(it)) }
                Schedule.due(t, slot, plan)?.let { add("📅 $it") }
                if (t.priority != "no-priority") add(t.priority)
                t.dependsOn.mapNotNull { byKey[it]?.title }.takeIf { it.isNotEmpty() }?.let { add("⛓ " + it.joinToString(", ") { s -> s.take(30) }) }
                if (t.sources.isNotEmpty()) add("📎 " + t.sources.joinToString(", ") { it.take(30) })
            }
            if (meta.isNotEmpty()) Text(meta.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (!done) {
            IconButton(onClick = {
                val r = if (t.review == Review.ACCEPTED) Review.PENDING else Review.ACCEPTED
                if (hasChildren) actions.onReviewTree(t.key, r) else actions.onReview(t.key, r)
            }) {
                Icon(Icons.Default.Check, stringResource(R.string.plan_accept),
                    tint = if (t.review == Review.ACCEPTED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline)
            }
            IconButton(onClick = {
                val r = if (t.review == Review.REJECTED) Review.PENDING else Review.REJECTED
                if (hasChildren) actions.onReviewTree(t.key, r) else actions.onReview(t.key, r)
            }) {
                Icon(Icons.Default.Close, stringResource(R.string.plan_reject),
                    tint = if (t.review == Review.REJECTED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline)
            }
        }
    }
}

@Composable
private fun Badge(text: String, color: Color) {
    Text(text, style = MaterialTheme.typography.labelSmall, color = color,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(color.copy(alpha = 0.12f)).padding(horizontal = 6.dp, vertical = 1.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlanTaskDialog(initial: PlanTask, all: List<PlanTask>, onDismiss: () -> Unit, onSave: (PlanTask) -> Unit) {
    var t by remember { mutableStateOf(initial) }
    var hours by remember { mutableStateOf(initial.estimateHours?.let { PlanApply.formatHours(it).removeSuffix(" h") } ?: "") }
    var due by remember { mutableStateOf(initial.due.orEmpty()) }
    val dueOk = due.isBlank() || runCatching { LocalDate.parse(due.trim()) }.isSuccess
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plan_edit_task)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(t.title, { t = t.copy(title = it) }, label = { Text(stringResource(R.string.item_title)) },
                    modifier = Modifier.fillMaxWidth())
                OutlinedTextField(t.description, { t = t.copy(description = it) }, label = { Text(stringResource(R.string.item_notes)) },
                    minLines = 2, modifier = Modifier.fillMaxWidth())
                if (t.match == MatchKind.ENHANCE) OutlinedTextField(t.enhancement, { t = t.copy(enhancement = it) },
                    label = { Text(stringResource(R.string.plan_enhancement)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(hours, { hours = it.replace(',', '.').filter { c -> c.isDigit() || c == '.' }.take(6) },
                        label = { Text(stringResource(R.string.plan_hours)) }, singleLine = true, modifier = Modifier.weight(1f),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                    OutlinedTextField(due, { due = it.take(10) }, label = { Text(stringResource(R.string.plan_due)) },
                        placeholder = { Text(tr("yyyy-mm-dd", "JJJJ-MM-TT")) }, singleLine = true, isError = !dueOk, modifier = Modifier.weight(1f))
                }
                Text(stringResource(R.string.plan_priority), style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PlanParser.PRIORITIES.forEach { p -> FilterChip(t.priority == p, { t = t.copy(priority = p) }, { Text(p) }) }
                }
                val existing = t.existingRef
                if (t.match != MatchKind.NEW && existing != null) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.plan_as_new), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(false, { if (it) t = t.copy(match = MatchKind.NEW, existingRef = null, enhancement = "") })
                }
                val deps = t.dependsOn.mapNotNull { k -> all.firstOrNull { it.key == k } }
                if (deps.isNotEmpty()) {
                    Text(stringResource(R.string.plan_after), style = MaterialTheme.typography.labelMedium)
                    deps.forEach { d ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(d.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            IconButton(onClick = { t = t.copy(dependsOn = t.dependsOn - d.key) }) { Icon(Icons.Default.Close, null, Modifier.size(16.dp)) }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = t.title.isNotBlank() && dueOk, onClick = {
                onSave(t.copy(title = t.title.trim(), estimateHours = hours.toDoubleOrNull()?.takeIf { it > 0 },
                    due = due.trim().ifBlank { null }))
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
private fun ScheduleDialog(plan: Plan, onDismiss: () -> Unit, onSave: (String?, Double) -> Unit) {
    var enabled by remember { mutableStateOf(plan.startDate != null) }
    var start by remember { mutableStateOf(plan.startDate ?: LocalDate.now().plusDays(1).toString()) }
    var hpd by remember { mutableStateOf(PlanApply.formatHours(plan.hoursPerDay).removeSuffix(" h")) }
    val ok = !enabled || runCatching { LocalDate.parse(start.trim()) }.isSuccess
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plan_schedule)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.plan_schedule_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.plan_schedule_on), modifier = Modifier.weight(1f))
                    Switch(enabled, { enabled = it })
                }
                if (enabled) {
                    OutlinedTextField(start, { start = it.take(10) }, label = { Text(stringResource(R.string.plan_start)) },
                        singleLine = true, isError = !ok, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(hpd, { hpd = it.replace(',', '.').filter { c -> c.isDigit() || c == '.' }.take(4) },
                        label = { Text(stringResource(R.string.plan_hours_per_day)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ok, onClick = { onSave(if (enabled) start.trim() else null, hpd.toDoubleOrNull() ?: 6.0) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}
