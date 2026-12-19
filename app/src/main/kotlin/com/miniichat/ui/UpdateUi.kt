package com.miniichat.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.miniichat.R
import com.miniichat.update.AppUpdater
import com.miniichat.update.AppUpdater.State

private fun mb(bytes: Long) = "%.1f MB".format(bytes / 1_048_576.0)

/** Update block in Settings → About: auto check switch, check button, download / install. */
@Composable
fun UpdateSection() {
    val ctx = LocalContext.current
    val state by AppUpdater.state.collectAsState()
    var auto by remember { mutableStateOf(AppUpdater.autoCheck(ctx)) }

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.update_auto), style = MaterialTheme.typography.bodyLarge)
                Text(stringResource(R.string.update_auto_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            Switch(checked = auto, onCheckedChange = { auto = it; AppUpdater.setAutoCheck(ctx, it) })
        }
        Spacer(Modifier.height(10.dp))
        UpdateStateContent(state, inDialog = false)
    }
}

@Composable
private fun UpdateStateContent(state: State, inDialog: Boolean) {
    val ctx = LocalContext.current
    when (state) {
        is State.Idle, is State.UpToDate, is State.Error -> {
            if (state is State.UpToDate) Text(stringResource(R.string.update_up_to_date),
                style = MaterialTheme.typography.bodyMedium)
            if (state is State.Error) Text(stringResource(R.string.update_failed, state.message),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            if (!inDialog) {
                Spacer(Modifier.height(6.dp))
                OutlinedButton(onClick = { AppUpdater.check(ctx, manual = true) }) {
                    Text(stringResource(R.string.update_check))
                }
            }
        }
        is State.Checking -> {
            Text(stringResource(R.string.update_checking), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        is State.Available -> {
            ReleaseInfo(state.release)
            if (AppUpdater.isDebugBuild(ctx)) {
                Spacer(Modifier.height(4.dp))
                Text(stringResource(R.string.update_debug_note), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!inDialog) {
                Spacer(Modifier.height(6.dp))
                Button(onClick = { AppUpdater.download(ctx, state.release) }) {
                    Text(stringResource(R.string.update_install, mb(state.release.sizeBytes)))
                }
            }
        }
        is State.Downloading -> {
            Text(stringResource(R.string.update_downloading, state.release.versionName, mb(state.bytes)),
                style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            if (state.total > 0) LinearProgressIndicator(progress = { state.bytes.toFloat() / state.total },
                modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        is State.Downloaded -> {
            Text(stringResource(R.string.update_ready, state.release.versionName), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.update_permission_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!inDialog) {
                Spacer(Modifier.height(6.dp))
                Button(onClick = { AppUpdater.install(ctx, state.file) }) { Text(stringResource(R.string.update_install_now)) }
            }
        }
    }
}

@Composable
private fun ReleaseInfo(r: AppUpdater.Release) {
    val ctx = LocalContext.current
    Text(stringResource(R.string.update_available, r.versionName, AppUpdater.installedVersionName(ctx)),
        style = MaterialTheme.typography.titleSmall)
    if (r.notes.isNotBlank()) {
        Spacer(Modifier.height(4.dp))
        Text(r.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()))
    }
}

/** Shown on the chat screen when the automatic check found a newer version. */
@Composable
fun UpdateDialog() {
    val ctx = LocalContext.current
    val state by AppUpdater.state.collectAsState()
    val s = state
    var hidden by remember { mutableStateOf(false) }
    if (hidden || (s !is State.Available && s !is State.Downloading && s !is State.Downloaded)) return
    AlertDialog(
        onDismissRequest = { hidden = true; AppUpdater.dismiss() },
        title = { Text(stringResource(R.string.update_title)) },
        text = { Column { UpdateStateContent(s, inDialog = true) } },
        confirmButton = {
            when (s) {
                is State.Available -> TextButton(onClick = { AppUpdater.download(ctx, s.release) }) {
                    Text(stringResource(R.string.update_install, mb(s.release.sizeBytes)))
                }
                is State.Downloaded -> TextButton(onClick = { AppUpdater.install(ctx, s.file) }) {
                    Text(stringResource(R.string.update_install_now))
                }
                else -> {}
            }
        },
        dismissButton = {
            Row {
                if (s is State.Available) TextButton(onClick = { AppUpdater.skip(ctx, s.release) }) {
                    Text(stringResource(R.string.update_skip))
                }
                TextButton(onClick = { hidden = true; AppUpdater.dismiss() }) { Text(stringResource(R.string.update_later)) }
            }
        }
    )
}
