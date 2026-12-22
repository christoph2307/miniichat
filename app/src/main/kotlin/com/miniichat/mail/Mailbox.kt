package com.miniichat.mail

import com.miniichat.util.tr
import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import com.miniichat.email.Email
import com.miniichat.email.EmailParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Mail accounts (encrypted) and the listed mails (sender, subject, date, project assignment).
 * Mail content is only downloaded for assigned mails; the ViewModel stores it as a project note.
 */
class Mailbox(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val accSer = ListSerializer(MailAccount.serializer())
    private val headSer = ListSerializer(MailHeader.serializer())
    private val lock = Mutex()
    private val headersFile get() = File(context.filesDir, "mail/headers.json")

    private val prefs: SharedPreferences by lazy {
        runCatching {
            EncryptedSharedPreferences.create(
                "mail_accounts_secure", MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC), context,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }.getOrElse { context.getSharedPreferences("mail_accounts_fallback", Context.MODE_PRIVATE) }
    }

    private val _accounts = MutableStateFlow<List<MailAccount>>(emptyList())
    val accounts: StateFlow<List<MailAccount>> = _accounts.asStateFlow()
    private val _headers = MutableStateFlow<List<MailHeader>>(emptyList())
    val headers: StateFlow<List<MailHeader>> = _headers.asStateFlow()

    suspend fun load() = withContext(Dispatchers.IO) {
        _accounts.value = runCatching { json.decodeFromString(accSer, prefs.getString("accounts", null) ?: "[]") }.getOrElse { emptyList() }
        _headers.value = runCatching { json.decodeFromString(headSer, headersFile.readText()) }.getOrElse { emptyList() }
    }

    fun account(id: String) = _accounts.value.firstOrNull { it.id == id }

    suspend fun saveAccount(a: MailAccount) = lock.withLock {
        val list = _accounts.value.toMutableList()
        val i = list.indexOfFirst { it.id == a.id }
        if (i >= 0) list[i] = a else list += a
        persistAccounts(list)
    }

    suspend fun deleteAccount(id: String) = lock.withLock {
        persistAccounts(_accounts.value.filter { it.id != id })
        persistHeaders(_headers.value.filter { it.accountId != id || it.projectId != null })
    }

    private suspend fun updateAccount(id: String, f: (MailAccount) -> MailAccount) =
        persistAccounts(_accounts.value.map { if (it.id == id) f(it) else it })

    private suspend fun persistAccounts(list: List<MailAccount>) = withContext(Dispatchers.IO) {
        prefs.edit().putString("accounts", json.encodeToString(accSer, list)).apply()
        _accounts.value = list
    }

    private suspend fun persistHeaders(list: List<MailHeader>) = withContext(Dispatchers.IO) {
        headersFile.parentFile?.mkdirs()
        headersFile.writeText(json.encodeToString(headSer, list))
        _headers.value = list
    }

    private fun source(a: MailAccount): MailSource = when (a.kind) {
        MailKind.IMAP -> ImapSource(a)
        MailKind.EWS -> EwsClient(MailAccount.ewsEndpoint(a.ewsUrl), a.user, a.password, EwsTransport(a.user, a.password))
    }

    /** List the newest mails of every account (or one): sender and subject only. Returns errors per account. */
    suspend fun fetch(accountId: String? = null, now: Long = System.currentTimeMillis()): List<String> {
        val errors = mutableListOf<String>()
        for (a in _accounts.value.filter { accountId == null || it.id == accountId }) {
            val result = runCatching { source(a).list(a.fetchLimit).map { it.copy(accountId = a.id) } }
            lock.withLock {
                result.onSuccess { fresh ->
                    persistHeaders(mergeHeaders(_headers.value, a.id, fresh))
                    updateAccount(a.id) { it.copy(lastFetch = now, lastStatus = "${fresh.size}") }
                }.onFailure { e ->
                    com.miniichat.util.AppLog.e("mail fetch ${a.label}", e)
                    val msg = describe(e)
                    errors += "${a.label}: $msg"
                    updateAccount(a.id) { it.copy(lastStatus = msg) }
                }
            }
        }
        return errors
    }

    suspend fun assign(keys: Set<String>, projectId: String?) = lock.withLock {
        persistHeaders(_headers.value.map { if (it.key in keys) it.copy(projectId = projectId) else it })
    }

    suspend fun markDownloaded(key: String, noteId: String?, error: String = "", now: Long = System.currentTimeMillis()) = lock.withLock {
        persistHeaders(_headers.value.map {
            if (it.key != key) it else if (noteId != null) it.copy(noteId = noteId, downloadedAt = now, error = "") else it.copy(error = error)
        })
    }

    /** Hide mails that belong to no project (or show them again). */
    suspend fun ignore(keys: Set<String>, ignored: Boolean = true) = lock.withLock {
        persistHeaders(_headers.value.map { if (it.key in keys) it.copy(ignored = ignored, projectId = if (ignored) null else it.projectId) else it })
    }

    /** Drop listed mails that are neither assigned nor downloaded. */
    suspend fun clearUnassigned() = lock.withLock {
        persistHeaders(_headers.value.filter { it.projectId != null || it.downloaded })
    }

    /** Download and parse one mail (content and attachments). */
    suspend fun download(h: MailHeader): Email {
        val a = account(h.accountId) ?: throw MailUnreachable(tr("Account was removed", "Das Konto wurde entfernt"))
        val bytes = source(a).download(h.remoteId)
        return EmailParser.parse(bytes) ?: throw MailUnreachable(tr("Could not read the mail", "Die Mail lässt sich nicht lesen"))
    }

    /** Check login: lists one mail. */
    suspend fun test(a: MailAccount): Result<Int> = runCatching { source(a).list(1).size }

    companion object {
        fun describe(e: Throwable): String = when (e) {
            is MailAuthFailed -> e.message ?: tr("Login failed", "Anmeldung fehlgeschlagen")
            is MailUnreachable -> tr("Not reachable: ${e.message}", "Nicht erreichbar: ${e.message}")
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
