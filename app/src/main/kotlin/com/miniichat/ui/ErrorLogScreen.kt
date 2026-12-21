package com.miniichat.ui

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.miniichat.R
import com.miniichat.util.AppLog

/** Settings → About → Error log: messages, errors with stack traces and crashes, to share for bug fixing. */
@Composable
fun ErrorLogScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    var text by remember { mutableStateOf(AppLog.read()) }
    var confirmClear by remember { mutableStateOf(false) }
    val vScroll = rememberScrollState()
    LaunchedEffect(text) { vScroll.scrollTo(vScroll.maxValue) }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Box(Modifier.padding(WindowInsets.statusBars.asPaddingValues())) {
            AppTopBar(stringResource(R.string.error_log), onBack) {
                IconButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "MiniiChat error.log")
                        .putExtra(Intent.EXTRA_TEXT, text.takeLast(200_000))
                    runCatching { ctx.startActivity(Intent.createChooser(send, null)) }
                }, enabled = text.isNotBlank()) { Icon(Icons.Default.Share, stringResource(R.string.error_log_share)) }
                IconButton(onClick = { confirmClear = true }, enabled = text.isNotBlank()) {
                    Icon(Icons.Default.Delete, stringResource(R.string.error_log_clear))
                }
            }
        }
        if (text.isBlank()) {
            Text(stringResource(R.string.error_log_empty), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp))
        } else SelectionContainer(Modifier.weight(1f)) {
            Text(
                text,
                fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp,
                modifier = Modifier.fillMaxSize().verticalScroll(vScroll).horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp)
                    .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 12.dp)
            )
        }
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.error_log_clear)) },
        confirmButton = { TextButton(onClick = { AppLog.clear(); text = ""; confirmClear = false }) {
            Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.cancel)) } }
    )
}
