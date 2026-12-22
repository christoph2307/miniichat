package com.miniichat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.miniichat.ChatViewModel.LinkServer
import com.miniichat.R
import com.miniichat.mcp.McpKind
import com.miniichat.mcp.sync.LinkMode
import com.miniichat.mcp.sync.ProjectTarget
import com.miniichat.mcp.sync.RemoteSection
import com.miniichat.projects.Project

/** Which project belongs to which Kaneo project and to which place in Outline. */
@Composable
fun ProjectLinksDialog(
    servers: List<LinkServer>,
    projects: List<Project>,
    onSet: (server: String, project: String, ProjectTarget) -> Unit,
    onRetry: (server: String) -> Unit,
    onLoadPages: (server: String, collection: String, (List<RemoteSection>) -> Unit) -> Unit,
    onClose: () -> Unit
) {
    var picking by remember { mutableStateOf<Pair<String, Project>?>(null) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).systemBarsPadding()) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.links_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                TextButton(onClick = onClose) { Text(stringResource(R.string.company_login_done)) }
            }
            if (servers.any { it.loading }) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f).padding(horizontal = 16.dp)) {
                item {
                    Text(stringResource(R.string.links_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                }
                items(servers.filter { it.error != null }, key = { "e" + it.id }) { s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${s.name}: ${s.error}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f))
                        TextButton(onClick = { onRetry(s.id) }) { Text(stringResource(R.string.links_retry)) }
                    }
                }
                if (projects.isEmpty()) item { Text(stringResource(R.string.links_no_projects)) }
                items(projects, key = { it.id }) { p ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text("${p.icon} ${p.title}", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        servers.forEach { s ->
                            Row(Modifier.fillMaxWidth().clickable { picking = s.id to p }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text(s.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.35f))
                                Text(describe(s, p), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(0.65f))
                            }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
        picking?.let { (sid, p) ->
            servers.firstOrNull { it.id == sid }?.let { s ->
                SectionPicker(s, p, projects, onLoadPages = { c, cb -> onLoadPages(s.id, c, cb) },
                    onPick = { onSet(s.id, p.id, it); picking = null }, onDismiss = { picking = null })
            }
        }
    }
}

@Composable
private fun describe(s: LinkServer, p: Project): String {
    val t = s.targets[p.id] ?: ProjectTarget()
    return when (t.mode) {
        LinkMode.OFF -> stringResource(R.string.links_off)
        LinkMode.AUTO -> automatic(s, p)
        LinkMode.FIXED -> (s.sections?.firstOrNull { it.id == t.id }?.name ?: t.name.ifBlank { t.id }) +
            if (t.pageName.isNotBlank()) " › ${t.pageName}" else ""
    }
}

@Composable
private fun automatic(s: LinkServer, p: Project): String = when {
    s.kind == McpKind.OUTLINE -> stringResource(R.string.links_auto_outline, s.defaultName)
    s.sections == null -> stringResource(R.string.links_auto_kaneo)
    s.sections.any { r -> r.name.equals(p.title, ignoreCase = true) && s.targets.none { it.value.id == r.id } } ->
        stringResource(R.string.links_auto_found, p.title)
    else -> stringResource(R.string.links_auto_new)
}

@Composable
private fun SectionPicker(
    s: LinkServer, p: Project, projects: List<Project>,
    onLoadPages: (String, (List<RemoteSection>) -> Unit) -> Unit,
    onPick: (ProjectTarget) -> Unit, onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    /** Outline: the chosen collection, whose pages are listed next. */
    var collection by remember { mutableStateOf<RemoteSection?>(null) }
    var pages by remember { mutableStateOf<List<RemoteSection>?>(null) }
    val list = if (collection == null) s.sections else pages
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${p.title} → ${collection?.name ?: s.name}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                val c = collection
                if (c == null) {
                    Entry(automatic(s, p)) { onPick(ProjectTarget()) }
                    Entry(stringResource(R.string.links_off)) { onPick(ProjectTarget(LinkMode.OFF)) }
                } else {
                    Entry(stringResource(R.string.links_top_level)) { onPick(ProjectTarget(LinkMode.FIXED, c.id, c.name)) }
                    Text(stringResource(R.string.links_below_page), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
                if (list != null && list.size > 8) OutlinedTextField(query, { query = it }, singleLine = true,
                    label = { Text(stringResource(R.string.links_search)) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                if (list == null && (s.loading || c != null)) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 12.dp))
                if (list == null && !s.loading && c == null) Text(s.error.orEmpty(), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(list.orEmpty().filter { it.name.contains(query.trim(), ignoreCase = true) }, key = { it.id }) { r ->
                        // a Kaneo project holds the tasks of one project only
                        val usedBy = if (s.kind == McpKind.KANEO) projects.firstOrNull { it.id != p.id && s.targets[it.id]?.id == r.id } else null
                        Entry(r.name + (usedBy?.let { " (${it.title})" } ?: ""), depth = if (query.isBlank()) r.depth else 0, enabled = usedBy == null) {
                            when {
                                s.kind != McpKind.OUTLINE -> onPick(ProjectTarget(LinkMode.FIXED, r.id, r.name))
                                c == null -> { collection = r; query = ""; pages = null; onLoadPages(r.id) { pages = it } }
                                else -> onPick(ProjectTarget(LinkMode.FIXED, c.id, c.name, r.id, r.name))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

@Composable
private fun Entry(text: String, depth: Int = 0, enabled: Boolean = true, onClick: () -> Unit) {
    Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis,
        color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
        modifier = Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)
            .padding(start = (depth.coerceAtMost(6) * 14).dp, top = 12.dp, bottom = 12.dp))
}
