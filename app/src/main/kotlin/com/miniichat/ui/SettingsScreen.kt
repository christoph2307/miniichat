package com.miniichat.ui

import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Spellcheck
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.miniichat.R
import com.miniichat.data.AppSettings
import com.miniichat.data.Assistant
import com.miniichat.data.ProviderConfig

/** Settings categories; each opens its own page. */
enum class SettingsPage { AI, SPEECH, MAIL_ACCOUNTS, MCP, PROJECTS, WIKI, APPEARANCE, ABOUT }

/** These open their own screen directly, without a page in between. */
private val SettingsPage.direct get() = this == SettingsPage.MAIL_ACCOUNTS || this == SettingsPage.MCP

/**
 * Settings: a short list of categories (with the current state as subtitle) and a search box;
 * each category opens one page. [page] is kept by the caller, so returning from a sub screen
 * (providers, speech, …) lands on the same page.
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    providers: List<ProviderConfig>,
    assistants: List<Assistant>,
    onBack: () -> Unit,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    onOpenProviders: () -> Unit,
    onOpenAssistants: () -> Unit,
    onOpenSpeech: () -> Unit = {},
    onOpenExportTargets: () -> Unit = {},
    onOpenConnections: () -> Unit = {},
    onOpenMailAccounts: () -> Unit = {},
    onOpenTemplates: () -> Unit = {},
    onOpenVocabulary: () -> Unit = {},
    onOpenLocalModels: () -> Unit = {},
    templateCount: Int = 0,
    vocabCount: Int = 0,
    localModels: List<String> = emptyList(),
    connectionsSummary: String = "",
    mailSummary: String = "",
    page: SettingsPage? = null,
    onPage: (SettingsPage?) -> Unit = {}
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val version = remember {
        (runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?") +
            " (" + ctx.getString(R.string.build_sha) + ")"
    }
    androidx.activity.compose.BackHandler(enabled = page != null) { onPage(null) }
    val open: (SettingsPage) -> Unit = { p ->
        when (p) {
            SettingsPage.MAIL_ACCOUNTS -> onOpenMailAccounts()
            SettingsPage.MCP -> onOpenConnections()
            else -> onPage(p)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(WindowInsets.statusBars.asPaddingValues())
    ) {
        if (page == null) {
            SettingsTopBar(title = stringResource(R.string.settings), onBack = onBack)
            SettingsHub(
                settings, providers, localModels, templateCount, connectionsSummary, mailSummary, version,
                onOpen = open
            )
            return@Column
        }
        if (page.direct) { androidx.compose.runtime.LaunchedEffect(page) { onPage(null) }; return@Column }
        SettingsTopBar(title = stringResource(page.titleRes), onBack = { onPage(null) })
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            when (page) {
                SettingsPage.AI -> AiPage(settings, providers, assistants, localModels, onChange,
                    onOpenProviders, onOpenLocalModels, onOpenAssistants)
                SettingsPage.SPEECH -> SpeechPage(settings, localModels, vocabCount, onChange, onOpenSpeech, onOpenVocabulary)
                SettingsPage.PROJECTS -> ProjectsPage(settings, onChange)
                SettingsPage.WIKI -> WikiPage(settings, templateCount, onChange, onOpenTemplates, onOpenExportTargets)
                SettingsPage.MAIL_ACCOUNTS, SettingsPage.MCP -> {}
                SettingsPage.APPEARANCE -> AppearancePage(settings, onChange)
                SettingsPage.ABOUT -> SectionCard {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Text(stringResource(R.string.about_text), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Version $version", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(12.dp))
                        UpdateSection()
                    }
                }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
}

private val SettingsPage.titleRes: Int get() = when (this) {
    SettingsPage.AI -> R.string.settings_cat_ai
    SettingsPage.SPEECH -> R.string.settings_cat_speech
    SettingsPage.PROJECTS -> R.string.settings_cat_projects
    SettingsPage.WIKI -> R.string.settings_cat_wiki
    SettingsPage.MAIL_ACCOUNTS -> R.string.settings_cat_mail_accounts
    SettingsPage.MCP -> R.string.settings_cat_mcp
    SettingsPage.APPEARANCE -> R.string.settings_cat_appearance
    SettingsPage.ABOUT -> R.string.settings_cat_about
}

private val SettingsPage.icon: androidx.compose.ui.graphics.vector.ImageVector get() = when (this) {
    SettingsPage.AI -> Icons.Default.AutoAwesome
    SettingsPage.SPEECH -> Icons.Default.Mic
    SettingsPage.PROJECTS -> Icons.Default.Folder
    SettingsPage.WIKI -> Icons.AutoMirrored.Filled.MenuBook
    SettingsPage.MAIL_ACCOUNTS -> Icons.Default.Mail
    SettingsPage.MCP -> Icons.Default.Hub
    SettingsPage.APPEARANCE -> Icons.Default.Palette
    SettingsPage.ABOUT -> Icons.Default.Info
}

/** Overview: search box, then the categories in three groups. */
@Composable
private fun SettingsHub(
    settings: AppSettings,
    providers: List<ProviderConfig>,
    localModels: List<String>,
    templateCount: Int,
    connectionsSummary: String,
    mailSummary: String,
    version: String,
    onOpen: (SettingsPage) -> Unit
) {
    var query by rememberSaveable { mutableStateOf("") }
    val summaries = mapOf(
        SettingsPage.AI to listOfNotNull(
            settings.activeModel.takeIf { it.isNotBlank() },
            stringResource(R.string.providers_sub, providers.size),
            localModels.size.takeIf { it > 0 }?.let { stringResource(R.string.settings_local_count, it) }
        ).joinToString(" · "),
        SettingsPage.SPEECH to settings.whisperModel.removePrefix("ggml-").removeSuffix(".bin")
            .ifBlank { stringResource(R.string.speech_no_model) },
        SettingsPage.PROJECTS to if (settings.remindersEnabled)
            stringResource(R.string.settings_reminders_on) + (settings.digestTime.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
            else stringResource(R.string.settings_reminders_off),
        SettingsPage.WIKI to stringResource(R.string.templates_count, templateCount) + " · " + stringResource(R.string.export_targets),
        SettingsPage.MAIL_ACCOUNTS to mailSummary.ifBlank { stringResource(R.string.settings_cat_mail_accounts_sub) },
        SettingsPage.MCP to connectionsSummary.ifBlank { stringResource(R.string.settings_cat_mcp_sub) },
        SettingsPage.APPEARANCE to listOf(
            when (settings.themeMode) { "light" -> stringResource(R.string.setting_theme_light); "dark" -> stringResource(R.string.setting_theme_dark)
                else -> stringResource(R.string.setting_theme_system) },
            when (settings.language) { "en" -> stringResource(R.string.setting_language_en); "de" -> "Deutsch"
                "zh" -> stringResource(R.string.setting_language_zh); else -> stringResource(R.string.setting_language_system) }
        ).joinToString(" · "),
        SettingsPage.ABOUT to "Version $version"
    )
    // every setting by name, for the search box
    val index = listOf(
        SettingsPage.AI to listOf(R.string.providers, R.string.local_models, R.string.assistants, R.string.setting_system,
            R.string.setting_send_temperature, R.string.setting_temperature, R.string.setting_stream),
        SettingsPage.SPEECH to listOf(R.string.speech_recognition, R.string.vocabulary, R.string.dictation_cleanup,
            R.string.dictation_organize, R.string.dictation_organize_engine, R.string.speech_delete_after_reply),
        SettingsPage.PROJECTS to listOf(R.string.set_project_autosend, R.string.set_reminders, R.string.set_digest_time),
        SettingsPage.WIKI to listOf(R.string.templates, R.string.wiki_set_context, R.string.wiki_set_autolink,
            R.string.wiki_set_images, R.string.wiki_set_audio, R.string.wiki_set_transcript, R.string.wiki_set_default_folder,
            R.string.export_targets),
        SettingsPage.MAIL_ACCOUNTS to listOf(R.string.mail_accounts, R.string.mail_ews_server, R.string.mail_host),
        SettingsPage.MCP to listOf(R.string.connections_title, R.string.sync_now),
        SettingsPage.APPEARANCE to listOf(R.string.setting_dynamic_color, R.string.setting_theme_mode, R.string.setting_language),
        SettingsPage.ABOUT to listOf(R.string.section_about)
    ).flatMap { (p, ids) -> ids.map { p to stringResource(it) } + (p to stringResource(p.titleRes)) }
    val q = query.trim()
    val hits = if (q.isEmpty()) emptyList() else index.filter { it.second.contains(q, ignoreCase = true) }.distinctBy { it.second }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.height(4.dp))
        androidx.compose.material3.OutlinedTextField(
            value = query, onValueChange = { query = it },
            placeholder = { Text(stringResource(R.string.settings_search)) },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, stringResource(R.string.cancel)) }
            },
            singleLine = true, shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth()
        )
        if (q.isNotEmpty()) {
            if (hits.isEmpty()) Text(stringResource(R.string.settings_no_results), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp))
            else SectionCard {
                Column {
                    hits.forEachIndexed { i, (p, title) ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
                        NavEntry(p.icon, title, stringResource(p.titleRes)) { query = ""; onOpen(p) }
                    }
                }
            }
            return@Column
        }
        val groups = listOf(
            R.string.settings_group_assistant to listOf(SettingsPage.AI, SettingsPage.SPEECH),
            R.string.settings_group_accounts to listOf(SettingsPage.MAIL_ACCOUNTS, SettingsPage.MCP),
            R.string.settings_group_work to listOf(SettingsPage.PROJECTS, SettingsPage.WIKI),
            R.string.settings_group_app to listOf(SettingsPage.APPEARANCE, SettingsPage.ABOUT)
        )
        groups.forEach { (title, pages) ->
            SectionHeader(stringResource(title).uppercase())
            SectionCard {
                Column {
                    pages.forEachIndexed { i, p ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
                        NavEntry(p.icon, stringResource(p.titleRes), summaries[p].orEmpty()) { onOpen(p) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AiPage(
    settings: AppSettings, providers: List<ProviderConfig>, assistants: List<Assistant>, localModels: List<String>,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    onOpenProviders: () -> Unit, onOpenLocalModels: () -> Unit, onOpenAssistants: () -> Unit
) {
    // local state seeded once; resynced only when the stored value changes
    var system by rememberSaveable { mutableStateOf(settings.systemPrompt) }
    var temperature by rememberSaveable { mutableStateOf(settings.temperature) }
    androidx.compose.runtime.LaunchedEffect(settings.systemPrompt) { if (settings.systemPrompt != system) system = settings.systemPrompt }
    androidx.compose.runtime.LaunchedEffect(settings.temperature) { if (settings.temperature != temperature) temperature = settings.temperature }

    SectionHeader(stringResource(R.string.settings_models).uppercase())
    SectionCard {
        Column {
            NavEntry(Icons.Default.Storage, stringResource(R.string.providers),
                stringResource(R.string.providers_sub, providers.size), onOpenProviders)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
            NavEntry(Icons.Default.PhoneAndroid, stringResource(R.string.local_models),
                if (localModels.isEmpty()) stringResource(R.string.local_models_sub)
                else localModels.joinToString { com.miniichat.llm.LocalModels.label(it) }, onOpenLocalModels)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
            val active = assistants.firstOrNull { it.id == settings.activeAssistantId }
            NavEntry(Icons.Default.Person, stringResource(R.string.assistants),
                active?.let { "${it.avatar}  ${it.name}" } ?: "${assistants.size}", onOpenAssistants)
        }
    }
    SectionHeader(stringResource(R.string.section_behavior).uppercase())
    SectionCard {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(stringResource(R.string.setting_system), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(8.dp))
            OutlinedFieldBox {
                BasicTextField(
                    value = system,
                    onValueChange = { system = it; onChange { s -> s.copy(systemPrompt = it) } },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = LocalTextStyle.current.copy(color = LocalContentColor.current, fontSize = 14.sp, lineHeight = 20.sp),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    minLines = 2, maxLines = 5
                )
            }
            Spacer(Modifier.height(8.dp))
            WikiToggle(stringResource(R.string.setting_send_temperature), stringResource(R.string.setting_send_temperature_hint),
                settings.sendTemperature) { v -> onChange { s -> s.copy(sendTemperature = v) } }
            if (settings.sendTemperature) {
                Text("${stringResource(R.string.setting_temperature)}: ${"%.2f".format(temperature)}", style = MaterialTheme.typography.labelLarge)
                Slider(value = temperature, onValueChange = { temperature = it; onChange { s -> s.copy(temperature = it) } },
                    valueRange = 0f..2f, steps = 19)
            }
            WikiToggle(stringResource(R.string.setting_stream), "Server-Sent Events", settings.stream) { v -> onChange { s -> s.copy(stream = v) } }
        }
    }
}

@Composable
private fun SpeechPage(
    settings: AppSettings, localModels: List<String>, vocabCount: Int,
    onChange: ((AppSettings) -> AppSettings) -> Unit, onOpenSpeech: () -> Unit, onOpenVocabulary: () -> Unit
) {
    SectionCard {
        Column {
            NavEntry(Icons.Default.Mic, stringResource(R.string.speech_recognition),
                settings.whisperModel.removePrefix("ggml-").removeSuffix(".bin").ifBlank { stringResource(R.string.speech_no_model) }, onOpenSpeech)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
            NavEntry(Icons.Default.Spellcheck, stringResource(R.string.vocabulary),
                if (vocabCount == 0) stringResource(R.string.vocabulary_sub) else stringResource(R.string.vocabulary_count, vocabCount), onOpenVocabulary)
        }
    }
    SectionHeader(stringResource(R.string.section_dictation))
    SectionCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            WikiToggle(stringResource(R.string.dictation_cleanup), stringResource(R.string.dictation_cleanup_hint),
                settings.transcriptCleanup) { v -> onChange { it.copy(transcriptCleanup = v) } }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.dictation_organize), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.dictation_organize_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            SegmentedRow(
                options = listOf(
                    "off" to stringResource(R.string.dictation_organize_off),
                    "auto" to stringResource(R.string.dictation_organize_auto),
                    "always" to stringResource(R.string.dictation_organize_always)
                ),
                selectedKey = settings.organizeMode,
                onSelect = { k -> onChange { it.copy(organizeMode = k) } }
            )
            if (settings.organizeMode != "off") {
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.dictation_organize_engine), style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))
                SegmentedRow(
                    options = listOf(
                        "main" to stringResource(R.string.dictation_engine_main),
                        "local" to stringResource(R.string.dictation_engine_local)
                    ),
                    selectedKey = settings.organizeEngine,
                    onSelect = { k -> onChange { it.copy(organizeEngine = k) } }
                )
                if (settings.organizeEngine == "local") {
                    Text(
                        if (localModels.isEmpty()) stringResource(R.string.dictation_engine_local_none)
                        else com.miniichat.llm.LocalModels.label(settings.organizeLocalModel.takeIf { it in localModels } ?: localModels.first()),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (localModels.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun ProjectsPage(settings: AppSettings, onChange: ((AppSettings) -> AppSettings) -> Unit) {
    SectionCard {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            WikiToggle(stringResource(R.string.set_project_autosend), stringResource(R.string.set_project_autosend_hint),
                settings.projectAutoSend) { v -> onChange { it.copy(projectAutoSend = v) } }
            WikiToggle(stringResource(R.string.set_reminders), stringResource(R.string.set_reminders_hint),
                settings.remindersEnabled) { v -> onChange { it.copy(remindersEnabled = v) } }
            Spacer(Modifier.height(10.dp))
            var digest by rememberSaveable { mutableStateOf(settings.digestTime) }
            val digestOk = digest.isBlank() || com.miniichat.projects.Dates.normTime(digest) != null
            androidx.compose.material3.OutlinedTextField(
                value = digest,
                onValueChange = { v ->
                    digest = v
                    val t = if (v.isBlank()) "" else com.miniichat.projects.Dates.normTime(v)
                    if (t != null) onChange { it.copy(digestTime = t) }
                },
                label = { Text(stringResource(R.string.set_digest_time)) },
                supportingText = { Text(stringResource(R.string.set_digest_hint)) },
                isError = !digestOk,
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun WikiPage(
    settings: AppSettings, templateCount: Int, onChange: ((AppSettings) -> AppSettings) -> Unit,
    onOpenTemplates: () -> Unit, onOpenExportTargets: () -> Unit
) {
    SectionCard {
        Column {
            NavEntry(Icons.Default.Description, stringResource(R.string.templates),
                stringResource(R.string.templates_count, templateCount), onOpenTemplates)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
            NavEntry(Icons.Default.CloudUpload, stringResource(R.string.export_targets),
                stringResource(R.string.settings_export_sub), onOpenExportTargets)
        }
    }
    SectionHeader(stringResource(R.string.wiki).uppercase())
    SectionCard {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            WikiToggle(stringResource(R.string.wiki_set_context), stringResource(R.string.wiki_set_context_hint),
                settings.wikiContextInChat) { v -> onChange { it.copy(wikiContextInChat = v) } }
            WikiToggle(stringResource(R.string.wiki_set_autolink), stringResource(R.string.wiki_set_autolink_hint),
                settings.wikiAutoLinkOnSave) { v -> onChange { it.copy(wikiAutoLinkOnSave = v) } }
            Spacer(Modifier.height(10.dp))
            var defFolder by rememberSaveable { mutableStateOf(settings.wikiDefaultFolder) }
            androidx.compose.material3.OutlinedTextField(
                value = defFolder,
                onValueChange = { v -> defFolder = v; onChange { it.copy(wikiDefaultFolder = v) } },
                label = { Text(stringResource(R.string.wiki_set_default_folder)) },
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
        }
    }
    SectionHeader(stringResource(R.string.settings_wiki_save).uppercase())
    SectionCard {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            WikiToggle(stringResource(R.string.wiki_set_images), "", settings.wikiSaveImages) { v -> onChange { it.copy(wikiSaveImages = v) } }
            WikiToggle(stringResource(R.string.wiki_set_audio), "", settings.wikiSaveAudio) { v -> onChange { it.copy(wikiSaveAudio = v) } }
            WikiToggle(stringResource(R.string.wiki_set_transcript), "", settings.wikiSaveTranscript) { v -> onChange { it.copy(wikiSaveTranscript = v) } }
        }
    }
}

@Composable
private fun AppearancePage(settings: AppSettings, onChange: ((AppSettings) -> AppSettings) -> Unit) {
    SectionCard {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(stringResource(R.string.setting_theme_mode), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            SegmentedRow(
                options = listOf(
                    "system" to stringResource(R.string.setting_theme_system),
                    "light" to stringResource(R.string.setting_theme_light),
                    "dark" to stringResource(R.string.setting_theme_dark)
                ),
                selectedKey = settings.themeMode,
                onSelect = { k -> onChange { s -> s.copy(themeMode = k) } }
            )
            Spacer(Modifier.height(10.dp))
            WikiToggle(stringResource(R.string.setting_dynamic_color), stringResource(R.string.setting_dynamic_color_hint),
                settings.dynamicColor) { v -> onChange { s -> s.copy(dynamicColor = v) } }
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.setting_language), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(6.dp))
            SegmentedRow(
                options = listOf(
                    "system" to stringResource(R.string.setting_language_system),
                    "en" to stringResource(R.string.setting_language_en),
                    "de" to "Deutsch",
                    "zh" to stringResource(R.string.setting_language_zh)
                ),
                selectedKey = settings.language,
                onSelect = { k -> onChange { s -> s.copy(language = k) } }
            )
        }
    }
}

@Composable
private fun NavEntry(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)
            .clickable(onClickLabel = title, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center
        ) { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(20.dp)) }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SegmentedRow(
    options: List<Pair<String, String>>,
    selectedKey: String,
    onSelect: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(3.dp)
            .selectableGroup()
    ) {
        options.forEach { (key, label) ->
            val selected = key == selectedKey
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (selected) MaterialTheme.colorScheme.surface
                        else androidx.compose.ui.graphics.Color.Transparent
                    )
                    .selectable(selected = selected, role = androidx.compose.ui.semantics.Role.RadioButton) { onSelect(key) }
                    .heightIn(min = 44.dp)
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (selected) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun SectionCard(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(16.dp))
    ) { content() }
}

@Composable
fun SectionHeader(text: String) {
    Text(
        text,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
fun OutlinedFieldBox(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) { content() }
}

@Composable
fun SettingsTopBar(title: String, onBack: () -> Unit) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).semantics { heading() }
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, thickness = 0.5.dp)
    }
}

@Composable
private fun WikiToggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    // the whole row toggles, and screen readers announce it as one switch
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(10.dp))
            .toggleable(value = checked, role = androidx.compose.ui.semantics.Role.Switch, onValueChange = onChange)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}
