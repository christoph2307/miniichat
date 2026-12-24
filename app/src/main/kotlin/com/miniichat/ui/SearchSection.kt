package com.miniichat.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.miniichat.R
import com.miniichat.llm.LlamaLib
import com.miniichat.search.Embedder
import com.miniichat.search.IndexState
import com.miniichat.whisper.WhisperModelManager

/** Settings: answers from the user's own notes, mails, documents and chats. */
@Composable
fun SearchSection(enabled: Boolean, onEnabled: (Boolean) -> Unit, state: IndexState, models: WhisperModelManager,
    onReadAll: () -> Unit, onRebuild: () -> Unit) {
    val installed by models.installed.collectAsState()
    val downloads by models.downloads.collectAsState()
    val hint = MaterialTheme.colorScheme.onSurfaceVariant
    SectionHeader(stringResource(R.string.search_section).uppercase())
    SectionCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            WikiToggle(stringResource(R.string.search_in_chat), stringResource(R.string.search_in_chat_hint), enabled, onEnabled)
            if (!enabled) return@Column
            Spacer(Modifier.height(8.dp))
            val there = Embedder.FILE in installed
            val dl = downloads[Embedder.FILE]
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.search_model), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(if (there) R.string.search_model_ready else R.string.search_model_hint, Embedder.SIZE_MB),
                        style = MaterialTheme.typography.bodySmall, color = hint)
                }
                when {
                    there -> IconButton(onClick = { models.delete(Embedder.FILE) }) {
                        Icon(Icons.Default.Delete, stringResource(R.string.delete), tint = MaterialTheme.colorScheme.error)
                    }
                    dl != null && dl.error == null -> IconButton(onClick = { models.cancel(Embedder.FILE) }) {
                        Icon(Icons.Default.Close, stringResource(R.string.cancel))
                    }
                    else -> IconButton(enabled = LlamaLib.cpuSupported, onClick = {
                        models.clearError(Embedder.FILE); models.download(Embedder.FILE, Embedder.URL)
                    }) { Icon(Icons.Default.Download, stringResource(R.string.search_model)) }
                }
            }
            if (dl != null && dl.error == null) LinearProgressIndicator(progress = { dl.fraction }, modifier = Modifier.fillMaxWidth())
            dl?.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Spacer(Modifier.height(8.dp))
            Column {
                val reading = state.toRead > 0
                Text(
                    if (reading) stringResource(R.string.search_reading, state.read, state.toRead)
                    else stringResource(R.string.search_status, state.sources, state.passages) +
                        if (there && state.vectors < state.passages) "\n" + stringResource(R.string.search_progress, state.vectors * 100 / state.passages.coerceAtLeast(1)) else "",
                    style = MaterialTheme.typography.bodySmall, color = hint)
                if (reading) LinearProgressIndicator(progress = { state.read.toFloat() / state.toRead }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                Row {
                    TextButton(onClick = onReadAll, enabled = !reading) { Text(stringResource(R.string.search_read_all)) }
                    TextButton(onClick = onRebuild, enabled = !reading) { Text(stringResource(R.string.search_rebuild)) }
                }
            }
        }
    }
}
