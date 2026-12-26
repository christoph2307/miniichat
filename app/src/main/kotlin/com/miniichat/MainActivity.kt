package com.miniichat

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.lifecycleScope
import com.miniichat.ui.AppRoot
import com.miniichat.ui.theme.MiniiChatTheme
import com.miniichat.util.AppLocale
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val vm: ChatViewModel by viewModels()

    /** The language this activity's texts are in. */
    private var shownLanguage = "system"

    override fun attachBaseContext(newBase: Context?) {
        shownLanguage = AppLocale.language.value
        super.attachBaseContext(newBase?.let { AppLocale.wrap(it) })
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
        // another language was chosen: rebuild the screens in it right away
        lifecycleScope.launch { AppLocale.language.collect { if (it != shownLanguage) recreate() } }
        setContent {
            val s by vm.settings.collectAsState()
            MiniiChatTheme(themeMode = s.themeMode, dynamicColor = s.dynamicColor) {
                AppRoot(vm)
            }
        }
    }
}
