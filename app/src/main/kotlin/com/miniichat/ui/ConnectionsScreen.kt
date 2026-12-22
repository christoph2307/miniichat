package com.miniichat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.miniichat.R
import com.miniichat.mcp.ChatScope
import com.miniichat.mcp.McpAuthType
import com.miniichat.mcp.McpKind
import com.miniichat.mcp.McpServerConfig
import java.text.DateFormat
import java.util.Date

/** What the Connections screen can do (all handled by the ViewModel). */
data class ConnectionActions(
    val onSave: (McpServerConfig) -> Unit = {},
    val onDelete: (String) -> Unit = {},
    val onTest: (String) -> Unit = {},
    val onSignIn: (String) -> Unit = {},
    val onSync: (String?) -> Unit = {},
    val onLinks: () -> Unit = {},
    val onLoadWorkspaces: (String, (List<Pair<String, String>>) -> Unit) -> Unit = { _, _ -> }
)

/**
 * Settings → Connections: Outline, Kaneo and other MCP servers. Company servers are only reachable
 * on the company network, so syncing is manual ("Sync now"); automatic sync on app start is opt-in.
 */
@Composable
fun ConnectionsScreen(
    servers: List<McpServerConfig>,
    syncing: Boolean,
    actions: ConnectionActions,
    onBack: () -> Unit,
    /** Further sections below the servers (mail accounts). */
    extra: @Composable () -> Unit = {},
    /** The company's client certificate (alias in the Android certificate store). */
    clientCert: String? = null,
    onClientCert: (String?) -> Unit = {},
    /** Username of the saved company login (Authentik), or null. */
    companyLoginUser: String? = null,
    onForgetCompanyLogin: () -> Unit = {}
) {
    var editing by remember { mutableStateOf<McpServerConfig?>(null) }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(Modifier.padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())) {
          AppTopBar(stringResource(R.string.connections_title), onBack) {
            if (servers.any { it.syncs && it.enabled }) {
                if (syncing) CircularProgressIndicator(Modifier.size(22.dp).padding(end = 4.dp), strokeWidth = 2.dp)
                TextButton(onClick = { actions.onSync(null) }, enabled = !syncing) {
                    Icon(Icons.Default.Sync, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.sync_now))
                }
            }
          }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)
                .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 16.dp)
        ) {
            Text(stringResource(R.string.connections_intro), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            Text(stringResource(R.string.connections_no_mail), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
            servers.forEach { s -> ServerCard(s, syncing, actions, onEdit = { editing = s }) }
            if (servers.any { it.syncs && it.enabled }) OutlinedButton(onClick = actions.onLinks, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                Text(stringResource(R.string.links_open))
            }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.connections_add).uppercase(), style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { editing = newServer(McpKind.OUTLINE) }) { Text("Outline") }
                OutlinedButton(onClick = { editing = newServer(McpKind.KANEO) }) { Text("Kaneo") }
                OutlinedButton(onClick = { editing = newServer(McpKind.OTHER) }) { Text(stringResource(R.string.connections_other)) }
            }
            if (companyLoginUser != null) {
                Spacer(Modifier.height(16.dp))
                Label(stringResource(R.string.company_login_saved))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Text(companyLoginUser, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    TextButton(onClick = onForgetCompanyLogin) { Text(stringResource(R.string.company_login_forget)) }
                }
            }
            ClientCertRow(clientCert, onClientCert)
            extra()
        }
    }
    editing?.let { s ->
        ServerEditDialog(
            initial = s, isNew = servers.none { it.id == s.id }, actions = actions,
            onDismiss = { editing = null },
            onSave = { actions.onSave(it); editing = null }
        )
    }
}

private fun newServer(kind: McpKind) = McpServerConfig(
    id = com.miniichat.util.newId(),
    name = when (kind) { McpKind.OUTLINE -> "Outline"; McpKind.KANEO -> "Kaneo"; McpKind.OTHER -> "" },
    kind = kind, url = "",
    auth = if (kind == McpKind.KANEO) McpAuthType.OAUTH else McpAuthType.BEARER,
    chatScope = if (kind == McpKind.OTHER) ChatScope.ALL else ChatScope.OFF
)

@Composable
private fun ServerCard(s: McpServerConfig, syncing: Boolean, actions: ConnectionActions, onEdit: () -> Unit) {
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(16.dp))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
            .clickable(onClick = onEdit).padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val recent = s.lastReachable > 0 && System.currentTimeMillis() - s.lastReachable < 15 * 60_000
            Spacer(Modifier.size(10.dp).clip(CircleShape).background(when {
                !s.enabled -> MaterialTheme.colorScheme.outlineVariant
                !s.signedIn -> MaterialTheme.colorScheme.error
                recent -> Color(0xFF22A45D)
                else -> MaterialTheme.colorScheme.outline
            }))
            Spacer(Modifier.width(10.dp))
            Text(s.name.ifBlank { s.url }, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(when (s.kind) { McpKind.OUTLINE -> "Outline"; McpKind.KANEO -> "Kaneo"; McpKind.OTHER -> "MCP" },
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(s.url, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 20.dp, top = 2.dp))
        val status = buildList {
            if (!s.signedIn) add(stringResource(R.string.mcp_sign_in_needed))
            if (s.lastSync > 0) add(stringResource(R.string.connections_last_sync, fmt.format(Date(s.lastSync))))
            if (s.lastStatus.isNotBlank()) add(s.lastStatus)
            if (s.chatScope != ChatScope.OFF) add(stringResource(R.string.connections_in_chat))
        }.joinToString(" · ")
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 20.dp, top = 4.dp))
        Row(Modifier.padding(start = 12.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { actions.onTest(s.id) }) { Text(stringResource(R.string.connections_test)) }
            if (s.auth == McpAuthType.OAUTH) TextButton(onClick = { actions.onSignIn(s.id) }) {
                Text(stringResource(if (s.signedIn) R.string.connections_sign_in_again else R.string.connections_sign_in))
            }
            if (s.syncs && s.enabled) TextButton(onClick = { actions.onSync(s.id) }, enabled = !syncing && s.signedIn) {
                Text(stringResource(R.string.sync_now))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ServerEditDialog(
    initial: McpServerConfig,
    isNew: Boolean,
    actions: ConnectionActions,
    onDismiss: () -> Unit,
    onSave: (McpServerConfig) -> Unit
) {
    var s by remember { mutableStateOf(initial) }
    var address by remember { mutableStateOf(initial.url) }
    var workspaces by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    fun result() = s.copy(url = McpServerConfig.endpointFor(s.kind, address, s.useApi).takeIf { address.isNotBlank() } ?: "",
        name = s.name.ifBlank { address.substringAfter("://").substringBefore('/') })

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) stringResource(R.string.connections_add_title) else s.name) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(s.name, { s = s.copy(name = it) }, label = { Text(stringResource(R.string.connections_name)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                // Outline and Kaneo: MCP, or their normal REST API with an API key
                if (s.kind != McpKind.OTHER) {
                    Label(stringResource(R.string.connections_via))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(selected = !s.useApi, onClick = { s = s.copy(useApi = false) }, label = { Text("MCP") })
                        FilterChip(selected = s.useApi, onClick = { s = s.copy(useApi = true, auth = McpAuthType.BEARER) },
                            label = { Text(stringResource(R.string.connections_via_api)) })
                    }
                }
                OutlinedTextField(address, { address = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(if (s.kind == McpKind.OTHER) R.string.connections_url else R.string.connections_address)) },
                    placeholder = { Text(when (s.kind) { McpKind.OUTLINE -> "https://wiki.firma.de"; McpKind.KANEO -> "https://kaneo.firma.de"
                        McpKind.OTHER -> "https://server/mcp" }) },
                    supportingText = if (s.kind != McpKind.OTHER && address.isNotBlank()) ({
                        Text("→ " + McpServerConfig.endpointFor(s.kind, address, s.useApi) + if (s.useApi) "/api/…" else "") }) else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))

                if (!s.useApi) Label(stringResource(R.string.connections_auth))
                if (!s.useApi) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(McpAuthType.BEARER to R.string.connections_auth_token, McpAuthType.OAUTH to R.string.connections_auth_oauth,
                        McpAuthType.HEADER to R.string.connections_auth_header, McpAuthType.NONE to R.string.connections_auth_none).forEach { (a, l) ->
                        FilterChip(selected = s.auth == a, onClick = { s = s.copy(auth = a) }, label = { Text(stringResource(l)) })
                    }
                }
                when (s.auth) {
                    McpAuthType.BEARER, McpAuthType.HEADER -> {
                        if (s.auth == McpAuthType.HEADER) OutlinedTextField(s.headerName, { s = s.copy(headerName = it) }, singleLine = true,
                            label = { Text(stringResource(R.string.connections_header_name)) }, placeholder = { Text("X-Api-Key") }, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(s.token, { s = s.copy(token = it) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(if (s.useApi) R.string.connections_api_key else R.string.connections_token)) },
                            visualTransformation = PasswordVisualTransformation(),
                            supportingText = when {
                                s.kind == McpKind.OUTLINE -> ({ Text(stringResource(R.string.connections_outline_token_hint)) })
                                s.kind == McpKind.KANEO -> ({ Text(stringResource(R.string.connections_kaneo_key_hint)) })
                                else -> null
                            })
                    }
                    McpAuthType.OAUTH -> Text(stringResource(R.string.connections_oauth_hint), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    McpAuthType.NONE -> {}
                }

                if (s.kind == McpKind.OUTLINE) OutlinedTextField(s.outlineCollection, { s = s.copy(outlineCollection = it) }, singleLine = true,
                    label = { Text(stringResource(R.string.connections_outline_collection)) }, modifier = Modifier.fillMaxWidth())

                if (s.kind == McpKind.KANEO) {
                    Label(stringResource(R.string.connections_kaneo_workspace))
                    Text(s.kaneoWorkspaceName.ifBlank { s.kaneoWorkspaceId.ifBlank { "—" } }, style = MaterialTheme.typography.bodyLarge)
                    TextButton(onClick = {
                        // save first so the server can be reached with the entered address and sign-in
                        val r = result(); s = r; actions.onSave(r)
                        actions.onLoadWorkspaces(r.id) { workspaces = it }
                    }, enabled = address.isNotBlank()) { Text(stringResource(R.string.connections_kaneo_choose)) }
                    workspaces?.let { list ->
                        if (list.isEmpty()) Text(stringResource(R.string.connections_kaneo_none), style = MaterialTheme.typography.bodySmall)
                        list.forEach { (id, name) ->
                            Text(name, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                .background(if (id == s.kaneoWorkspaceId) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                                .clickable { s = s.copy(kaneoWorkspaceId = id, kaneoWorkspaceName = name) }.padding(10.dp))
                        }
                    }
                }

                if (s.api) Text(stringResource(R.string.connections_api_no_chat), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!s.useApi) Label(stringResource(R.string.connections_chat_scope))
                if (!s.useApi) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(ChatScope.OFF to R.string.connections_scope_off, ChatScope.PROJECTS to R.string.connections_scope_projects,
                        ChatScope.ALL to R.string.connections_scope_all).forEach { (c, l) ->
                        FilterChip(selected = s.chatScope == c, onClick = { s = s.copy(chatScope = c) }, label = { Text(stringResource(l)) })
                    }
                }
                if (s.kind == McpKind.OUTLINE) SwitchRow(stringResource(R.string.connections_auto_sync), stringResource(R.string.connections_auto_sync_hint),
                    s.autoSync) { s = s.copy(autoSync = it) }
                // Kaneo: the source of truth for tasks, synced only by hand with a review
                if (s.kind == McpKind.KANEO) Text(stringResource(R.string.connections_kaneo_truth),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp))
                SwitchRow(stringResource(R.string.connections_enabled), "", s.enabled) { s = s.copy(enabled = it) }
                if (s.trustedTools.isNotEmpty()) TextButton(onClick = { s = s.copy(trustedTools = emptyList()) }) {
                    Text(stringResource(R.string.connections_reset_trust, s.trustedTools.size))
                }
                if (!isNew) TextButton(onClick = { confirmDelete = true }) {
                    Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(result()) }, enabled = address.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.delete)) },
        text = { Text(stringResource(R.string.connections_delete_confirm, s.name)) },
        confirmButton = { TextButton(onClick = { confirmDelete = false; actions.onDelete(s.id); onDismiss() }) {
            Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.cancel)) } }
    )
}

/** Pick the device certificate from the Android certificate store (the same list the browser offers). */
@Composable
private fun ClientCertRow(alias: String?, onChange: (String?) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Spacer(Modifier.height(16.dp))
    Label(stringResource(R.string.client_cert_title))
    Text(stringResource(R.string.client_cert_hint), style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(alias ?: stringResource(R.string.client_cert_none), modifier = Modifier.weight(1f),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (alias != null) TextButton(onClick = { onChange(null) }) { Text(stringResource(R.string.client_cert_remove)) }
        OutlinedButton(onClick = {
            val activity = generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }
                .filterIsInstance<android.app.Activity>().firstOrNull() ?: return@OutlinedButton
            android.security.KeyChain.choosePrivateKeyAlias(activity, { chosen -> if (chosen != null) onChange(chosen) },
                null, null, null, -1, alias)
        }) { Text(stringResource(R.string.client_cert_choose)) }
    }
}

@Composable
private fun Label(t: String) = Text(t.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (hint.isNotBlank()) Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** "Allow Kaneo · Create task?" — asked before a chat tool changes something. */
@Composable
fun ToolApprovalDialog(server: String, tool: String, args: String, destructive: Boolean, onAnswer: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = { onAnswer(0) },
        title = { Text(stringResource(R.string.tool_approval_title, server, tool)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                if (destructive) Text(stringResource(R.string.tool_approval_destructive), color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 8.dp))
                Text(args.ifBlank { "—" }, style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace))
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { onAnswer(2) }) { Text(stringResource(R.string.tool_approval_always)) }
            }
        },
        confirmButton = { TextButton(onClick = { onAnswer(1) }) { Text(stringResource(R.string.tool_approval_allow)) } },
        dismissButton = { TextButton(onClick = { onAnswer(0) }) { Text(stringResource(R.string.tool_approval_deny)) } }
    )
}
