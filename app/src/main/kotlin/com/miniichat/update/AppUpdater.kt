package com.miniichat.update

import com.miniichat.util.tr
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * In-app update from the GitHub releases of this fork. CI publishes a release `v<versionName>` with
 * the signed release APKs and `versionCode=<n>` in its notes whenever the version on the app branch
 * changes. Releases are public, so no GitHub token is needed (Actions artifacts would need one).
 */
object AppUpdater {
    const val REPO = "christoph2307/miniichat"
    private const val API = "https://api.github.com/repos/$REPO/releases?per_page=30"
    private const val PREFS = "app_updater"
    private const val KEY_LAST_CHECK = "last_check"
    private const val KEY_AUTO = "auto_check"
    private const val KEY_SKIPPED = "skipped_code"
    private const val AUTO_INTERVAL_MS = 20L * 60 * 60 * 1000

    data class Release(
        val versionName: String,
        val versionCode: Long,
        val apkUrl: String,
        val apkName: String,
        val sizeBytes: Long,
        val notes: String,
        val pageUrl: String
    )

    sealed class State {
        data object Idle : State()
        data object Checking : State()
        data object UpToDate : State()
        data class Available(val release: Release) : State()
        data class Downloading(val release: Release, val bytes: Long, val total: Long) : State()
        /** Downloaded; the system installer was opened (or needs the "install unknown apps" permission). */
        data class Downloaded(val release: Release, val file: File) : State()
        data class Error(val message: String) : State()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun autoCheck(c: Context): Boolean = prefs(c).getBoolean(KEY_AUTO, true)
    fun setAutoCheck(c: Context, on: Boolean) { prefs(c).edit().putBoolean(KEY_AUTO, on).apply() }

    fun installedVersionCode(c: Context): Long = runCatching {
        PackageInfoCompat.getLongVersionCode(c.packageManager.getPackageInfo(c.packageName, 0))
    }.getOrDefault(0L)

    fun installedVersionName(c: Context): String = runCatching {
        c.packageManager.getPackageInfo(c.packageName, 0).versionName
    }.getOrNull() ?: "?"

    /** Debug builds have their own package name: a release APK installs next to them, not over them. */
    fun isDebugBuild(c: Context): Boolean = c.packageName.endsWith(".debug")

    private fun deviceAbi(): String =
        Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "armeabi-v7a" } ?: "arm64-v8a"

    /**
     * Check GitHub for a newer release. [manual] = user tapped the button (always checks and also
     * shows versions the user skipped before).
     */
    fun check(c: Context, manual: Boolean) {
        val app = c.applicationContext
        if (!manual) {
            if (!autoCheck(app)) return
            if (System.currentTimeMillis() - prefs(app).getLong(KEY_LAST_CHECK, 0) < AUTO_INTERVAL_MS) return
        }
        if (_state.value is State.Checking || _state.value is State.Downloading) return
        _state.value = State.Checking
        scope.launch {
            _state.value = try {
                val latest = fetchLatest()
                prefs(app).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                val skipped = prefs(app).getLong(KEY_SKIPPED, 0)
                when {
                    latest == null || latest.versionCode <= installedVersionCode(app) -> if (manual) State.UpToDate else State.Idle
                    !manual && latest.versionCode == skipped -> State.Idle
                    else -> State.Available(latest)
                }
            } catch (e: Exception) {
                if (manual) State.Error(e.message ?: tr("Update check failed", "Suche nach Updates fehlgeschlagen")) else State.Idle
            }
        }
    }

    private fun fetchLatest(): Release? {
        val req = Request.Builder().url(API)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "MiniiChat-Lab-Updater")
            .build()
        val body = http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException(tr("GitHub answered HTTP ${resp.code}", "GitHub antwortete mit HTTP ${resp.code}"))
            resp.body?.string() ?: throw RuntimeException(tr("Empty answer from GitHub", "Leere Antwort von GitHub"))
        }
        val abi = deviceAbi()
        val codeRe = Regex("""versionCode\s*[=:]\s*(\d+)""")
        return json.parseToJsonElement(body).jsonArray.mapNotNull { el ->
            val r = el.jsonObject
            if (r.bool("draft") || r.bool("prerelease")) return@mapNotNull null
            val tag = r.str("tag_name")
            if (!tag.startsWith("v")) return@mapNotNull null
            val notes = r.str("body")
            val code = codeRe.find(notes)?.groupValues?.get(1)?.toLongOrNull() ?: return@mapNotNull null
            val asset = (r["assets"] as? JsonArray).orEmpty().map { it.jsonObject }.firstOrNull {
                val n = it.str("name")
                n.endsWith(".apk") && n.contains("-$abi-") && n.contains("release")
            } ?: return@mapNotNull null
            Release(
                versionName = tag.removePrefix("v"),
                versionCode = code,
                apkUrl = asset.str("browser_download_url"),
                apkName = asset.str("name"),
                sizeBytes = asset["size"]?.jsonPrimitive?.longOrNull ?: 0L,
                notes = notes.lines().filterNot { codeRe.containsMatchIn(it) }.joinToString("\n").trim(),
                pageUrl = r.str("html_url")
            )
        }.maxByOrNull { it.versionCode }
    }

    private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content.orEmpty()
    private fun JsonObject.bool(k: String) = this[k]?.jsonPrimitive?.booleanOrNull ?: false

    /** Don't offer this version again automatically. */
    fun skip(c: Context, release: Release) {
        prefs(c).edit().putLong(KEY_SKIPPED, release.versionCode).apply()
        _state.value = State.Idle
    }

    fun dismiss() {
        if (_state.value !is State.Downloading) _state.value = State.Idle
    }

    fun download(c: Context, release: Release) {
        val app = c.applicationContext
        if (downloadJob?.isActive == true) return
        downloadJob = scope.launch {
            val dir = File(app.cacheDir, "updates").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val target = File(dir, release.apkName)
            try {
                _state.value = State.Downloading(release, 0, release.sizeBytes)
                val req = Request.Builder().url(release.apkUrl).header("User-Agent", "MiniiChat-Lab-Updater").build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw RuntimeException(tr("Download failed: HTTP ${resp.code}", "Download fehlgeschlagen: HTTP ${resp.code}"))
                    val body = resp.body ?: throw RuntimeException(tr("Empty download", "Leerer Download"))
                    val total = body.contentLength().takeIf { it > 0 } ?: release.sizeBytes
                    var done = 0L
                    var lastEmit = 0L
                    FileOutputStream(target).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(128 * 1024)
                            while (isActive) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                val now = System.currentTimeMillis()
                                if (now - lastEmit > 200) {
                                    _state.value = State.Downloading(release, done, total)
                                    lastEmit = now
                                }
                            }
                        }
                    }
                    if (total > 0 && done < total) throw RuntimeException(tr("Download incomplete", "Download unvollständig"))
                }
                _state.value = State.Downloaded(release, target)
                withContext(Dispatchers.Main) { install(app, target) }
            } catch (e: Exception) {
                target.delete()
                _state.value = State.Error(e.message ?: tr("Download failed", "Download fehlgeschlagen"))
            }
        }
    }

    /**
     * Open the system installer for [file]. Android asks once for "install unknown apps" for
     * this app; it then shows its own confirmation. The app data stays (same signing key).
     */
    fun install(c: Context, file: File) {
        if (!c.packageManager.canRequestPackageInstalls()) {
            c.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val uri = FileProvider.getUriForFile(c, "${c.packageName}.fileprovider", file)
        c.startActivity(Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
