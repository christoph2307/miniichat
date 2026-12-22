package com.miniichat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SyncDisabled
import androidx.compose.material.icons.filled.ViewKanban
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.miniichat.ChatViewModel.LinkServer
import com.miniichat.R
import com.miniichat.mcp.McpKind
import com.miniichat.mcp.sync.LinkMatch
import com.miniichat.mcp.sync.LinkMode
import com.miniichat.mcp.sync.ProjectTarget
import com.miniichat.mcp.sync.RemoteSection
import com.miniichat.projects.Project

/**
 * Which project belongs to which Kaneo project and to which place in Outline: one card per project
 * with its destinations; a tap on a destination opens the picker sheet.
 */
@Composable
fun ProjectLinksDialog(
    servers: List<LinkServer>,
    projects: List<Project>,
    onSet: (server: String, project: String, ProjectTarget) -> Unit,
    onRetry: (server: String) -> Unit,
    onLoadPages: (server: String, collection: String, (List<RemoteSection>) -> Unit) -> Unit,
    onClose: () -> Unit
) {
    // a full-screen window (not a screen), so the company login can open on top of it
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        ProjectLinksContent(servers, projects, onSet, onRetry, onLoadPages, onClose)
    }
}

@Composable
internal fun ProjectLinksContent(
    servers: List<LinkServer>,
    projects: List<Project>,
    onSet: (server: String, project: String, ProjectTarget) -> Unit,
    onRetry: (server: String) -> Unit,
    onLoadPages: (server: String, collection: String, (List<RemoteSection>) -> Unit) -> Unit,
    onClose: () -> Unit
) {
    var picking by remember { mutableStateOf<Pair<String, String>?>(null) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf<LinkMode?>(null) }
    fun has(p: Project, m: LinkMode) = servers.any { it.target(p).mode == m }
    val shown = projects.filter { p -> (filter == null || has(p, filter!!)) && p.title.contains(query.trim(), ignoreCase = true) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
        AppTopBar(stringResource(R.string.links_title), onClose)
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            if (servers.any { it.loading }) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(key = "head") {
                Column {
                    Text(stringResource(R.string.links_hint), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp))
                    if (projects.size > 6) SearchField(query) { query = it }
                    if (projects.isNotEmpty()) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(null to R.string.links_filter_all, LinkMode.AUTO to R.string.links_auto,
                            LinkMode.FIXED to R.string.links_chosen, LinkMode.OFF to R.string.links_off_short).forEach { (m, label) ->
                            val n = if (m == null) projects.size else projects.count { has(it, m) }
                            FilterChip(selected = filter == m, onClick = { filter = m }, enabled = n > 0 || filter == m,
                                label = { Text(stringResource(label) + " · $n") })
                        }
                    }
                }
            }
            items(servers.filter { it.error != null }, key = { "e-" + it.id }) { s -> ErrorCard(s) { onRetry(s.id) } }
            if (shown.isEmpty()) item(key = "none") {
                Text(stringResource(if (projects.isEmpty()) R.string.links_no_projects else R.string.links_no_match),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp, vertical = 24.dp))
            }
            items(shown, key = { "p-" + it.id }) { p ->
                ProjectCard(p, servers, onPick = { s -> picking = s.id to p.id }, onUse = { s, t -> onSet(s.id, p.id, t) })
            }
        }
    }
    picking?.let { (sid, pid) ->
        val s = servers.firstOrNull { it.id == sid }
        val p = projects.firstOrNull { it.id == pid }
        if (s != null && p != null) PlaceSheet(s, p, projects, onRetry = { onRetry(s.id) }, onLoadPages = { c, cb -> onLoadPages(s.id, c, cb) },
            onPick = { picking = null; onSet(s.id, p.id, it) }, onDismiss = { picking = null })
    }
}

private fun LinkServer.target(p: Project) = targets[p.id] ?: ProjectTarget()
/** Kaneo projects that were chosen for a project (each belongs to one project only). */
private fun LinkServer.taken() = targets.values.filter { it.mode == LinkMode.FIXED }.map { it.id }.toSet()
private val LinkServer.icon: ImageVector get() = if (kind == McpKind.KANEO) Icons.Default.ViewKanban else Icons.AutoMirrored.Filled.MenuBook

/** Where the project goes when nothing is chosen. */
@Composable
private fun automatic(s: LinkServer, p: Project): String = when {
    s.kind == McpKind.OUTLINE -> s.defaultName
    s.sections == null -> stringResource(R.string.links_auto_kaneo)
    else -> LinkMatch.auto(p.title, s.sections, s.taken())?.name ?: stringResource(R.string.links_auto_new)
}

@Composable
private fun ProjectCard(p: Project, servers: List<LinkServer>, onPick: (LinkServer) -> Unit, onUse: (LinkServer, ProjectTarget) -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.fillMaxWidth().clip(shape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(p.icon, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.width(12.dp))
            Text(p.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).semantics { heading() })
        }
        servers.forEach { s -> Destination(s, p, onPick = { onPick(s) }, onUse = { onUse(s, it) }) }
        Spacer(Modifier.height(6.dp))
    }
}

/** One destination of a project: the service, where it goes there, and whether that was chosen. */
@Composable
private fun Destination(s: LinkServer, p: Project, onPick: () -> Unit, onUse: (ProjectTarget) -> Unit) {
    val t = s.target(p)
    val off = t.mode == LinkMode.OFF
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onPick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconTile(if (off) Icons.Default.SyncDisabled else s.icon, active = !off)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.name, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when (t.mode) {
                    LinkMode.OFF -> stringResource(R.string.links_off)
                    LinkMode.AUTO -> automatic(s, p)
                    LinkMode.FIXED -> s.sections?.firstOrNull { it.id == t.id }?.name ?: t.name.ifBlank { t.id }
                },
                style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (off) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
            if (t.mode == LinkMode.FIXED && t.pageName.isNotBlank()) Text("↳ ${t.pageName}", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!off) {
            Spacer(Modifier.width(8.dp))
            Tag(stringResource(if (t.mode == LinkMode.AUTO) R.string.links_auto else R.string.links_chosen), strong = t.mode == LinkMode.FIXED)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    // nothing of the same name in Kaneo, but something close: one tap instead of a duplicate project
    if (s.kind == McpKind.KANEO && t.mode == LinkMode.AUTO && s.sections != null && LinkMatch.auto(p.title, s.sections, s.taken()) == null)
        LinkMatch.suggest(p.title, s.sections, s.taken())?.let { r ->
            Row(Modifier.fillMaxWidth().padding(start = 60.dp, end = 12.dp, bottom = 6.dp).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.AutoAwesome, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.links_suggest, r.name), style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                TextButton(onClick = { onUse(ProjectTarget(LinkMode.FIXED, r.id, r.name)) }) { Text(stringResource(R.string.links_use)) }
            }
        }
}

@Composable
private fun ErrorCard(s: LinkServer, onRetry: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
        .padding(start = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Default.CloudOff, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.error)
        Spacer(Modifier.width(12.dp))
        Text("${s.name}: ${s.error}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
            maxLines = 6, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = onRetry, enabled = !s.loading) { Text(stringResource(R.string.links_retry)) }
    }
}

@Composable
private fun IconTile(icon: ImageVector, active: Boolean) {
    Box(Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
        .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(20.dp),
            tint = if (active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Tag(text: String, strong: Boolean) {
    Text(text, style = MaterialTheme.typography.labelSmall, maxLines = 1,
        color = if (strong) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.clip(RoundedCornerShape(50))
            .background(if (strong) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 8.dp, vertical = 3.dp))
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, singleLine = true, shape = RoundedCornerShape(16.dp),
        leadingIcon = { Icon(Icons.Default.Search, null) }, placeholder = { Text(stringResource(R.string.links_search)) },
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
}

// ───────────────────────────── picker ─────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaceSheet(
    s: LinkServer, p: Project, projects: List<Project>,
    onRetry: () -> Unit,
    onLoadPages: (String, (List<RemoteSection>) -> Unit) -> Unit,
    onPick: (ProjectTarget) -> Unit, onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface) {
        PlacePicker(s, p, projects, onRetry, onLoadPages, onPick)
    }
}

/** Automatic, don't sync, or a place from the server: Kaneo projects, or Outline collections that unfold to their pages. */
@Composable
internal fun PlacePicker(
    s: LinkServer, p: Project, projects: List<Project>,
    onRetry: () -> Unit,
    onLoadPages: (String, (List<RemoteSection>) -> Unit) -> Unit,
    onPick: (ProjectTarget) -> Unit
) {
    val t = s.target(p)
    val kaneo = s.kind == McpKind.KANEO
    var query by remember { mutableStateOf("") }
    /** Outline: unfolded collections, and the pages of each once they are loaded. */
    val unfolded = remember { mutableStateMapOf<String, Boolean>() }
    val pages = remember { mutableStateMapOf<String, List<RemoteSection>>() }
    fun toggle(id: String) {
        val open = unfolded[id] != true
        unfolded[id] = open
        if (open && pages[id].isNullOrEmpty()) { pages.remove(id); onLoadPages(id) { pages[id] = it } }
    }
    LaunchedEffect(Unit) { if (!kaneo && t.pageId.isNotBlank()) toggle(t.id) }   // show where it is now

    val q = query.trim()
    fun hit(r: RemoteSection) = r.name.contains(q, ignoreCase = true)
    val sections = s.sections.orEmpty()
    val suggested = if (kaneo && q.isEmpty()) LinkMatch.suggest(p.title, sections, s.taken()) else null

    LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
        item(key = "title") {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconTile(s.icon, active = true)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(stringResource(R.string.links_where, s.name), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${p.icon} ${p.title}", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                }
            }
        }
        item(key = "auto") {
            PlaceRow(stringResource(R.string.links_auto), automatic(s, p), selected = t.mode == LinkMode.AUTO, icon = Icons.Default.AutoAwesome) { onPick(ProjectTarget()) }
        }
        item(key = "off") {
            PlaceRow(stringResource(R.string.links_off), stringResource(R.string.links_off_hint), selected = t.mode == LinkMode.OFF,
                icon = Icons.Default.SyncDisabled) { onPick(ProjectTarget(LinkMode.OFF)) }
        }
        item(key = "choose") {
            SheetLabel(stringResource(if (kaneo) R.string.links_choose_kaneo else R.string.links_choose_outline))
            if (sections.size > 8) SearchField(query) { query = it }
            if (s.sections == null) {
                if (s.loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 16.dp))
                else ErrorCard(s, onRetry)
            }
        }
        suggested?.let { r ->
            item(key = "suggested") {
                PlaceRow(r.name, stringResource(R.string.links_similar), selected = false, icon = s.icon) { onPick(ProjectTarget(LinkMode.FIXED, r.id, r.name)) }
            }
        }
        sections.forEach { r ->
            if (r.id == suggested?.id) return@forEach
            val own = pages[r.id]
            val open = unfolded[r.id] == true
            // a search also finds pages of the collections that were unfolded before
            val below = if (q.isEmpty() || hit(r)) own.orEmpty().takeIf { open }.orEmpty() else own.orEmpty().filter { hit(it) }
            if (q.isNotEmpty() && !hit(r) && below.isEmpty()) return@forEach
            item(key = "s-" + r.id) {
                // a Kaneo project holds the tasks of one project only
                val usedBy = if (kaneo) s.targets.entries.firstOrNull { it.key != p.id && it.value.mode == LinkMode.FIXED && it.value.id == r.id } else null
                val user = usedBy?.let { u -> projects.firstOrNull { it.id == u.key }?.let { "${it.icon} ${it.title}" } ?: stringResource(R.string.links_other_project) }
                PlaceRow(r.name, user?.let { stringResource(R.string.links_used_by, it) }, enabled = usedBy == null, icon = s.icon,
                    selected = t.mode == LinkMode.FIXED && t.id == r.id && t.pageId.isBlank(),
                    unfolded = open.takeIf { !kaneo }, onUnfold = { toggle(r.id) }) { onPick(ProjectTarget(LinkMode.FIXED, r.id, r.name)) }
            }
            if (open && own == null) item(key = "l-" + r.id) { LinearProgressIndicator(Modifier.fillMaxWidth().padding(start = 60.dp, top = 8.dp, bottom = 8.dp)) }
            if (open && own?.isEmpty() == true) item(key = "n-" + r.id) {
                Text(stringResource(R.string.links_no_pages), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 60.dp, top = 4.dp, bottom = 8.dp))
            }
            items(below, key = { "g-" + r.id + "-" + it.id }) { g ->
                PlaceRow(g.name, null, selected = t.mode == LinkMode.FIXED && t.pageId == g.id, depth = 1 + if (q.isEmpty()) g.depth else 0) {
                    onPick(ProjectTarget(LinkMode.FIXED, r.id, r.name, g.id, g.name))
                }
            }
        }
        if (s.sections != null && q.isNotEmpty() && sections.none { r -> hit(r) || pages[r.id].orEmpty().any { hit(it) } }) item(key = "nohit") {
            Text(stringResource(R.string.links_no_match), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp))
        }
    }
}

@Composable
private fun SheetLabel(text: String) = Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.padding(start = 4.dp, top = 16.dp, bottom = 4.dp).semantics { heading() })

/** A choice in the picker. [unfolded] null: nothing below it to unfold. */
@Composable
private fun PlaceRow(
    title: String, sub: String?, selected: Boolean, enabled: Boolean = true, icon: ImageVector? = null, depth: Int = 0,
    unfolded: Boolean? = null, onUnfold: () -> Unit = {}, onClick: () -> Unit
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp).padding(start = if (depth == 0) 0.dp else (16 + depth.coerceAtMost(6) * 20).dp).clip(RoundedCornerShape(14.dp))
        .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
        .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
        .padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val main = when {
            selected -> MaterialTheme.colorScheme.onPrimaryContainer
            enabled -> MaterialTheme.colorScheme.onSurface
            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
        }
        val quiet = if (enabled && !selected) MaterialTheme.colorScheme.onSurfaceVariant else main
        if (icon != null) { Icon(icon, null, Modifier.size(20.dp), tint = quiet); Spacer(Modifier.width(16.dp)) }
        Column(Modifier.weight(1f).padding(vertical = 11.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = main, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = quiet, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(Icons.Default.Check, null, Modifier.padding(horizontal = 8.dp).size(20.dp), tint = main)
        if (unfolded != null) IconButton(onClick = onUnfold) {
            Icon(if (unfolded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                stringResource(if (unfolded) R.string.links_hide_pages else R.string.links_show_pages), tint = quiet)
        }
    }
}
