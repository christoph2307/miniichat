package com.miniichat.ui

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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.miniichat.R
import com.miniichat.mail.MailAccount
import com.miniichat.mail.MailHeader
import com.miniichat.mail.MailKind
import com.miniichat.projects.Project
import java.text.DateFormat
import java.util.Date

data class MailActions(
    val onSave: (MailAccount) -> Unit = {},
    val onDelete: (String) -> Unit = {},
    val onTest: (MailAccount) -> Unit = {},
    val onFetch: (String?) -> Unit = {},
    /** keys, project (null = remove), download right away */
    val onAssign: (Set<String>, String?, Boolean) -> Unit = { _, _, _ -> },
    val onClearUnassigned: () -> Unit = {},
    val onOpenNote: (String) -> Unit = {},
    val onOpenAccounts: () -> Unit = {}
)

// ───────────────────────── accounts (in Connections) ─────────────────────────

/** Settings → Email accounts: Exchange and IMAP accounts on their own screen. */
@Composable
fun MailAccountsScreen(accounts: List<MailAccount>, actions: MailActions, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) }
            Text(stringResource(R.string.settings_cat_mail_accounts), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f))
        }
        Column(
            Modifier.weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 16.dp)
                .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 16.dp)
        ) {
            MailAccountsSection(accounts, actions)
        }
    }
}

@Composable
fun MailAccountsSection(accounts: List<MailAccount>, actions: MailActions) {
    var editing by remember { mutableStateOf<MailAccount?>(null) }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Spacer(Modifier.height(24.dp))
    Text(stringResource(R.string.mail_accounts).uppercase(), style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.mail_accounts_intro), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 4.dp))
    accounts.forEach { a ->
        Column(
            Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(16.dp))
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
                .clickable { editing = a }.padding(14.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(a.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                Text(if (a.kind == MailKind.EWS) "Exchange" else "IMAP", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(if (a.kind == MailKind.EWS) MailAccount.ewsEndpoint(a.ewsUrl) else "${a.host}:${a.port} · ${a.folder}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val status = listOfNotNull(
                a.lastFetch.takeIf { it > 0 }?.let { stringResource(R.string.mail_last_fetch, fmt.format(Date(it))) },
                a.lastStatus.takeIf { it.isNotBlank() && it.toIntOrNull() == null }
            ).joinToString(" · ")
            if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 4.dp))
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                TextButton(onClick = { actions.onTest(a) }) { Text(stringResource(R.string.connections_test)) }
                TextButton(onClick = { actions.onFetch(a.id) }) { Text(stringResource(R.string.mail_fetch)) }
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { editing = MailAccount(com.miniichat.util.newId(), "Exchange", MailKind.EWS) }) { Text("Exchange") }
        OutlinedButton(onClick = { editing = MailAccount(com.miniichat.util.newId(), "", MailKind.IMAP) }) { Text("IMAP") }
    }
    editing?.let { a ->
        MailAccountDialog(a, isNew = accounts.none { it.id == a.id }, actions = actions,
            onDismiss = { editing = null }, onSave = { actions.onSave(it); editing = null })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MailAccountDialog(initial: MailAccount, isNew: Boolean, actions: MailActions, onDismiss: () -> Unit, onSave: (MailAccount) -> Unit) {
    var a by remember { mutableStateOf(initial) }
    var confirmDelete by remember { mutableStateOf(false) }
    val valid = a.user.isNotBlank() && a.password.isNotBlank() &&
        (if (a.kind == MailKind.EWS) a.ewsUrl.isNotBlank() else a.host.isNotBlank())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (a.kind == MailKind.EWS) "Exchange (EWS)" else "IMAP") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(a.kind == MailKind.EWS, { a = a.copy(kind = MailKind.EWS) }, { Text("Exchange") })
                    FilterChip(a.kind == MailKind.IMAP, { a = a.copy(kind = MailKind.IMAP) }, { Text("IMAP") })
                }
                OutlinedTextField(a.name, { a = a.copy(name = it) }, label = { Text(stringResource(R.string.connections_name)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                if (a.kind == MailKind.EWS) {
                    OutlinedTextField(a.ewsUrl, { a = a.copy(ewsUrl = it.trim()) }, label = { Text(stringResource(R.string.mail_ews_server)) },
                        placeholder = { Text("mail.firma.de") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        supportingText = { Text(a.ewsUrl.takeIf { it.isNotBlank() }?.let { MailAccount.ewsEndpoint(it) }
                            ?: stringResource(R.string.mail_ews_hint)) })
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(a.host, { a = a.copy(host = it.trim()) }, label = { Text(stringResource(R.string.mail_host)) },
                            singleLine = true, modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                        OutlinedTextField(a.port.toString(), { v -> v.filter { it.isDigit() }.take(5).toIntOrNull()?.let { a = a.copy(port = it) } },
                            label = { Text("Port") }, singleLine = true, modifier = Modifier.width(90.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("SSL/TLS", modifier = Modifier.weight(1f))
                        Switch(a.ssl, { a = a.copy(ssl = it, port = if (it && a.port == 143) 993 else if (!it && a.port == 993) 143 else a.port) })
                    }
                    OutlinedTextField(a.folder, { a = a.copy(folder = it) }, label = { Text(stringResource(R.string.mail_folder)) },
                        singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                OutlinedTextField(a.user, { a = a.copy(user = it.trim()) }, label = { Text(stringResource(R.string.mail_user)) },
                    placeholder = { Text(if (a.kind == MailKind.EWS) "DOMAIN\\user / user@firma.de" else "user@example.com") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(a.password, { a = a.copy(password = it) }, label = { Text(stringResource(R.string.mail_password)) },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                OutlinedTextField(a.fetchLimit.toString(), { v -> v.filter { it.isDigit() }.take(3).toIntOrNull()?.let { a = a.copy(fetchLimit = it.coerceIn(1, 500)) } },
                    label = { Text(stringResource(R.string.mail_fetch_limit)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { actions.onTest(a) }, enabled = valid) { Text(stringResource(R.string.connections_test)) }
                    if (!isNew) TextButton(onClick = { confirmDelete = true }) {
                        Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(a) }, enabled = valid) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        text = { Text(stringResource(R.string.mail_delete_account, a.label)) },
        confirmButton = { TextButton(onClick = { actions.onDelete(a.id); confirmDelete = false; onDismiss() }) {
            Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } }
    )
}

// ───────────────────────── inbox ─────────────────────────

/**
 * The listed mails (sender, subject, date only). Select mails, assign them to a project
 * (optionally downloading them right away). Content is only fetched for assigned mails.
 */
@Composable
fun MailScreen(
    accounts: List<MailAccount>,
    headers: List<MailHeader>,
    projects: List<Project>,
    busy: String?,
    actions: MailActions,
    onBack: () -> Unit
) {
    var filter by rememberSaveable { mutableStateOf(0) }   // 0 unassigned, 1 all, 2 assigned
    var selected by remember { mutableStateOf(setOf<String>()) }
    var picking by remember { mutableStateOf(false) }
    val byProject = remember(projects) { projects.associateBy { it.id } }
    val shown = remember(headers, filter) {
        when (filter) { 0 -> headers.filter { it.projectId == null }; 2 -> headers.filter { it.projectId != null }; else -> headers }
    }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(
            Modifier.fillMaxWidth().padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (selected.isEmpty()) {
                if (LocalInTabs.current) Spacer(Modifier.width(16.dp))
                else IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) }
                Text(stringResource(R.string.mail_title), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f))
                if (busy != null) CircularProgressIndicator(Modifier.size(22.dp).padding(end = 4.dp), strokeWidth = 2.dp)
                TextButton(onClick = { actions.onFetch(null) }, enabled = busy == null && accounts.isNotEmpty()) {
                    Icon(Icons.Default.Refresh, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.mail_fetch))
                }
                IconButton(onClick = actions.onOpenAccounts) {
                    Icon(Icons.Default.ManageAccounts, contentDescription = stringResource(R.string.settings_cat_mail_accounts))
                }
            } else {
                IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Default.Close, null) }
                Text(stringResource(R.string.mail_selected, selected.size), style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f))
                TextButton(onClick = { selected = shown.map { it.key }.toSet() }) { Text(stringResource(R.string.select_all)) }
            }
        }
        if (accounts.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.mail_no_accounts), style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                Button(onClick = actions.onOpenAccounts) { Text(stringResource(R.string.mail_add_account)) }
            }
            return@Column
        }
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(filter == 0, { filter = 0; selected = emptySet() }, { Text(stringResource(R.string.mail_unassigned) + " · " + headers.count { it.projectId == null }) })
            FilterChip(filter == 2, { filter = 2; selected = emptySet() }, { Text(stringResource(R.string.mail_assigned) + " · " + headers.count { it.projectId != null }) })
            FilterChip(filter == 1, { filter = 1; selected = emptySet() }, { Text(stringResource(R.string.mail_all)) })
        }
        if (shown.isEmpty()) {
            Text(stringResource(if (headers.isEmpty()) R.string.mail_empty_fetch else R.string.mail_empty_filter),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(24.dp))
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp)) {
            items(shown, key = { it.key }) { h ->
                val sel = h.key in selected
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (sel) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background)
                        .clickable {
                            selected = if (sel) selected - h.key else selected + h.key
                        }
                        .padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(sel, { selected = if (sel) selected - h.key else selected + h.key })
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(h.from.substringBefore(" <").ifBlank { h.from }, style = MaterialTheme.typography.labelLarge,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            if (h.hasAttachments) Icon(Icons.Default.AttachFile, null, Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(" " + fmt.format(Date(h.date)), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(h.subject.ifBlank { "—" }, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val p = h.projectId?.let { byProject[it] }
                        if (p != null || h.error.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                            if (p != null) Text("${p.icon} ${p.title}", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (h.downloaded) {
                                Spacer(Modifier.width(6.dp))
                                Icon(Icons.Default.CheckCircle, null, Modifier.size(14.dp).clickable { h.noteId?.let(actions.onOpenNote) },
                                    tint = MaterialTheme.colorScheme.primary)
                            }
                            if (h.error.isNotBlank()) Text("  ⚠ " + h.error, style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.error, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }
        if (selected.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                    .padding(bottom = navBarBottom()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (headers.any { it.key in selected && it.projectId != null }) OutlinedButton(onClick = {
                    actions.onAssign(selected, null, false); selected = emptySet()
                }) { Text(stringResource(R.string.mail_unassign)) }
                Button(onClick = { picking = true }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.mail_assign)) }
            }
        } else if (filter == 0 && shown.isNotEmpty()) {
            TextButton(onClick = actions.onClearUnassigned, modifier = Modifier.padding(start = 8.dp)
                .padding(bottom = navBarBottom())) {
                Text(stringResource(R.string.mail_clear_unassigned))
            }
        }
    }
    if (picking) ProjectPickDialog(
        projects = projects.filter { !it.archived },
        onDismiss = { picking = false },
        onPick = { pid, download -> actions.onAssign(selected, pid, download); selected = emptySet(); picking = false }
    )
}

@Composable
private fun ProjectPickDialog(projects: List<Project>, onDismiss: () -> Unit, onPick: (String, Boolean) -> Unit) {
    var download by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mail_assign)) },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                    Icon(Icons.Default.Download, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.mail_download_now), modifier = Modifier.weight(1f))
                    Switch(download, { download = it })
                }
                if (projects.isEmpty()) Text(stringResource(R.string.mail_no_projects))
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(projects, key = { it.id }) { p ->
                        Text("${p.icon} ${p.title}", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onPick(p.id, download) }
                                .padding(vertical = 12.dp, horizontal = 4.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
}

/** Assigned mails on a project's start screen. */
@Composable
fun ProjectMailRow(h: MailHeader, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpen).padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
            if (h.downloaded) Icon(Icons.Default.CheckCircle, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            else Icon(Icons.Default.Download, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(h.subject.ifBlank { "—" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(h.from.substringBefore(" <") + (if (h.error.isNotBlank()) " · ⚠ ${h.error}" else ""),
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (h.error.isNotBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
