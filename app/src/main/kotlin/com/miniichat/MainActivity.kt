package com.miniichat

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.miniichat.ui.AppRoot
import com.miniichat.ui.theme.MiniiChatTheme
import java.util.Locale

class MainActivity : ComponentActivity() {

    private val vm: ChatViewModel by viewModels()

    override fun attachBaseContext(newBase: Context?) {
        if (newBase == null) { super.attachBaseContext(null); return }
        // Read language synchronously from a tiny SharedPreferences mirror written by SettingsRepository.
        val lang = newBase.getSharedPreferences("locale_cache", MODE_PRIVATE)
            .getString("language", "system") ?: "system"
        val ctx = if (lang == "system") newBase else applyLocale(newBase, lang)
        super.attachBaseContext(ctx)
    }

    private fun applyLocale(base: Context, lang: String): Context {
        val locale = when (lang) {
            "zh" -> Locale.SIMPLIFIED_CHINESE
            "en" -> Locale.ENGLISH
            "de" -> Locale.GERMAN
            else -> Locale.getDefault()
        }
        Locale.setDefault(locale)
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(locale)
        return base.createConfigurationContext(cfg)
    }

    override fun onStop() {
        vm.flushDrafts() // standby / app switch: make sure the unsent draft is on disk
        super.onStop()
    }

    /** A reminder notification was tapped: open its project ("" = the Today view). */
    private fun handleIntent(intent: android.content.Intent?) {
        intent?.getStringExtra(com.miniichat.projects.Reminders.EXTRA_OPEN_PROJECT)?.let {
            vm.requestOpenProject(it)
            intent.removeExtra(com.miniichat.projects.Reminders.EXTRA_OPEN_PROJECT)
        }
        // an email (or text) shared from another app, or an opened .eml file → "import into a project"
        if (intent == null) return
        when (intent.action) {
            android.content.Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val stream = if (android.os.Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java)
                else intent.getParcelableExtra(android.content.Intent.EXTRA_STREAM) as? android.net.Uri
                val text = intent.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT)?.toString()
                val subject = intent.getStringExtra(android.content.Intent.EXTRA_SUBJECT)
                if (stream != null && vm.isBundleUri(stream)) vm.receiveBundleUri(stream)
                else if (stream != null && vm.isDocument(stream)) vm.openDocumentUri(stream)
                else if (stream != null) vm.receiveEmailUri(stream, fallbackSubject = subject, fallbackText = text)
                else if (!text.isNullOrBlank()) vm.receiveEmailText(subject, text)
                intent.action = null
            }
            android.content.Intent.ACTION_VIEW -> intent.data?.let {
                if (it.scheme == "miniichat" && it.host == "oauth") vm.completeSignIn(it)
                else if (vm.isBundleUri(it)) vm.receiveBundleUri(it)
                else if (vm.isDocument(it)) vm.openDocumentUri(it)
                else vm.receiveEmailUri(it)
                intent.action = null
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.miniichat.util.AppLog.init(filesDir,
            runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?")
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            val s by vm.settings.collectAsState()
            // Mirror language to SharedPreferences so attachBaseContext can pick it up next launch
            val prefs = getSharedPreferences("locale_cache", MODE_PRIVATE)
            if (prefs.getString("language", "system") != s.language) {
                prefs.edit().putString("language", s.language).apply()
            }
            MiniiChatTheme(themeMode = s.themeMode, dynamicColor = s.dynamicColor) {
                AppRoot(vm)
            }
        }
    }
}
