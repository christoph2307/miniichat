package com.miniichat.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.miniichat.ChatViewModel
import com.miniichat.R

/**
 * The company login (Authentik) as username and password: the app logs in by itself, no web page.
 * A one-time code field appears when Authentik asks for one. The web window stays as a fallback.
 */
@Composable
fun CompanyLoginDialog(
    r: ChatViewModel.GatewayLoginRequest,
    onSubmit: (user: String, password: String, code: String?) -> Unit,
    onWindow: () -> Unit,
    onCancel: () -> Unit
) {
    var user by remember(r.url) { mutableStateOf(r.user) }
    var password by remember(r.url) { mutableStateOf(r.password) }
    var code by remember(r.url) { mutableStateOf("") }
    val host = remember(r.url) { runCatching { java.net.URI(r.url).host }.getOrNull().orEmpty() }
    val ready = user.isNotBlank() && password.isNotBlank() && (!r.needsCode || code.isNotBlank()) && !r.busy
    AlertDialog(
        onDismissRequest = { if (!r.busy) onCancel() },
        title = { Text(stringResource(R.string.gateway_login_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.company_login_hint, host), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(user, { user = it }, singleLine = true, enabled = !r.busy,
                    label = { Text(stringResource(R.string.company_login_user)) }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(password, { password = it }, singleLine = true, enabled = !r.busy,
                    label = { Text(stringResource(R.string.company_login_password)) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                if (r.needsCode) OutlinedTextField(code, { code = it.filter { c -> c.isLetterOrDigit() } }, singleLine = true,
                    enabled = !r.busy, label = { Text(stringResource(R.string.company_login_code)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                r.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                if (r.busy) CircularProgressIndicator(Modifier.padding(top = 4.dp))
                TextButton(onClick = onWindow, enabled = !r.busy) { Text(stringResource(R.string.company_login_window)) }
            }
        },
        confirmButton = {
            TextButton(enabled = ready, onClick = { onSubmit(user, password, code.takeIf { r.needsCode && it.isNotBlank() }) }) {
                Text(stringResource(R.string.company_login_submit))
            }
        },
        dismissButton = { TextButton(onClick = onCancel, enabled = !r.busy) { Text(stringResource(R.string.cancel)) } }
    )
}
