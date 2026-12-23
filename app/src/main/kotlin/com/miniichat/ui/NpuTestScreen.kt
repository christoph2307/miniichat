package com.miniichat.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.miniichat.R
import com.miniichat.data.AppSettings
import com.miniichat.llm.LocalLlm
import com.miniichat.llm.LocalModels
import com.miniichat.npu.NpuTest
import com.miniichat.whisper.WhisperModelManager
import java.io.File

/** Measures which NPU engine works on this phone, and how fast (see npu/NpuTest). */
@Composable
fun NpuTestScreen(settings: AppSettings, manager: WhisperModelManager, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val state by NpuTest.state.collectAsState()
    val busy = state.running != null
    val qnn = remember(state.running) { NpuTest.qnnInstalled(ctx) }
    val whisper = settings.whisperModel.takeIf { it.isNotBlank() }?.let(manager::fileFor)?.takeIf { it.exists() }
    val llms = remember { LocalLlm.dir.listFiles { f -> f.name.endsWith(".gguf") }.orEmpty().sortedBy { it.length() } }
    var llm by remember { mutableStateOf<File?>(null) }

    // the test needs the app in the foreground
    DisposableEffect(busy) { view.keepScreenOn = busy; onDispose { view.keepScreenOn = false } }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .padding(WindowInsets.statusBars.asPaddingValues())
    ) {
        SettingsTopBar(title = stringResource(R.string.npu_test), onBack = onBack)
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(stringResource(R.string.npu_intro), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            SectionCard {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.npu_qnn), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (NpuTest.qnnFits) stringResource(R.string.npu_qnn_hint) else stringResource(R.string.npu_qnn_unfit, NpuTest.chip),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (qnn) {
                        Text(stringResource(R.string.npu_installed), color = MaterialTheme.colorScheme.primary)
                    } else if (NpuTest.qnnFits) {
                        Button(enabled = !busy, onClick = { NpuTest.downloadQnn(ctx) }) { Text(stringResource(R.string.npu_download)) }
                    }
                }
            }
            if (whisper == null) Text(stringResource(R.string.npu_no_whisper), color = MaterialTheme.colorScheme.error)
            if (llms.isEmpty()) {
                Text(stringResource(R.string.npu_no_llm), style = MaterialTheme.typography.bodySmall)
            } else {
                Text(stringResource(R.string.npu_llm), style = MaterialTheme.typography.labelLarge)
                llms.forEach { f ->
                    FilterChip(selected = f == llm, enabled = !busy, onClick = { llm = if (llm == f) null else f }, label = { Text(LocalModels.label(f.name)) })
                }
            }
            if (busy) {
                Text(state.running.orEmpty())
                state.progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
                    ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = { NpuTest.cancel() }) { Text(stringResource(R.string.npu_cancel)) }
            } else {
                Button(enabled = whisper != null || llm != null, onClick = { NpuTest.run(ctx, whisper, llm) }) {
                    Text(stringResource(R.string.npu_start))
                }
            }
            if (state.report.isNotBlank()) {
                SelectionContainer { Text(state.report.trim(), style = MaterialTheme.typography.bodySmall) }
                if (!busy) TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "MiniiChat NPU test").putExtra(Intent.EXTRA_TEXT, NpuTest.fullReport(ctx))
                    ctx.startActivity(Intent.createChooser(send, null))
                }) { Text(stringResource(R.string.npu_share)) }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}
