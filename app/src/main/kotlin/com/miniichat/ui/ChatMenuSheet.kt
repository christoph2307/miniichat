package com.miniichat.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** One row of the chat menu (the sheet behind the + button). */
data class ChatMenuEntry(
    val icon: ImageVector,
    val label: String,
    /** Current value shown on the right ("gpt-5", "Meeting notes"); a chevron follows. */
    val value: String? = null,
    val danger: Boolean = false,
    val onClick: () -> Unit
)

data class ChatMenuSection(val title: String?, val entries: List<ChatMenuEntry>)

/**
 * The chat's bottom menu, like the + sheet of the Claude app: big tiles for camera / photos / files,
 * then everything else the chat can do (recording, template, model, wiki, project actions).
 * Every entry closes the sheet before it runs.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatMenuSheet(
    tiles: List<ChatMenuEntry>,
    sections: List<ChatMenuSection>,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).navigationBarsPadding()
        ) {
            if (tiles.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                tiles.forEach { t ->
                    Column(
                        Modifier.weight(1f).height(84.dp).clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { onDismiss(); t.onClick() }
                            .padding(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(t.icon, null, modifier = Modifier.size(26.dp), tint = MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(6.dp))
                        Text(t.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            sections.filter { it.entries.isNotEmpty() }.forEachIndexed { i, s ->
                if (i > 0 || tiles.isNotEmpty()) HorizontalDivider(
                    Modifier.padding(top = 10.dp, bottom = 4.dp),
                    color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp
                )
                s.title?.let {
                    Text(it.uppercase(), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp, top = 6.dp, bottom = 2.dp))
                }
                s.entries.forEach { e -> MenuRow(e) { onDismiss(); e.onClick() } }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun MenuRow(e: ChatMenuEntry, onClick: () -> Unit) {
    val fg = if (e.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(e.icon, null, modifier = Modifier.size(22.dp),
            tint = if (e.danger) fg else MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Text(e.label, style = MaterialTheme.typography.bodyLarge, color = fg, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = e.value == null))
        if (e.value != null) {
            Spacer(Modifier.width(12.dp))
            Text(e.value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.End)
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
