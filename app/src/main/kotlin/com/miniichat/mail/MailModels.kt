package com.miniichat.mail

import com.miniichat.util.tr
import kotlinx.serialization.Serializable

enum class MailKind { IMAP, EWS }

/**
 * A mail account. The password is stored with the account in encrypted preferences.
 * IMAP: [host], [port], [ssl]. Exchange (EWS): [ewsUrl], e.g. https://mail.firma.de/EWS/Exchange.asmx.
 */
@Serializable
data class MailAccount(
    val id: String,
    val name: String,
    val kind: MailKind,
    val user: String = "",
    val password: String = "",
    val host: String = "",
    val port: Int = 993,
    val ssl: Boolean = true,
    val ewsUrl: String = "",
    /** IMAP folder name; EWS uses the inbox. */
    val folder: String = "INBOX",
    /** How many of the newest mails one "Fetch" lists. */
    val fetchLimit: Int = 50,
    val lastFetch: Long = 0,
    val lastStatus: String = ""
) {
    val label: String get() = name.ifBlank { user.ifBlank { host.ifBlank { ewsUrl } } }

    companion object {
        /** Exchange endpoint from a host or URL as typed by the user. */
        fun ewsEndpoint(input: String): String {
            val t = input.trim().trimEnd('/')
            if (t.isEmpty()) return t
            val withScheme = if (t.startsWith("http://") || t.startsWith("https://")) t else "https://$t"
            return if (withScheme.lowercase().endsWith(".asmx")) withScheme else "$withScheme/EWS/Exchange.asmx"
        }
    }
}

/**
 * A mail as listed: only sender, subject and date are known until it is downloaded.
 * [remoteId] is the IMAP UID (as text, with the UIDVALIDITY in front) or the EWS ItemId.
 */
@Serializable
data class MailHeader(
    val accountId: String,
    val remoteId: String,
    val from: String,
    val subject: String,
    val date: Long,
    val hasAttachments: Boolean = false,
    /** EWS needs the change key only for updates; kept for completeness. */
    val changeKey: String = "",
    val projectId: String? = null,
    /** Wiki note with the downloaded content. */
    val noteId: String? = null,
    val downloadedAt: Long = 0,
    val error: String = "",
    /** Hidden from the list: the user marked it as not belonging to any project. */
    val ignored: Boolean = false
) {
    val key: String get() = "$accountId/$remoteId"
    val downloaded: Boolean get() = noteId != null
}

/** Reading side of an account; implemented for IMAP (JavaMail) and Exchange (EWS). */
interface MailSource {
    /** Newest [limit] mails of the inbox, headers only. */
    suspend fun list(limit: Int): List<MailHeader>

    /** The whole message as RFC 822 bytes (MIME), for [com.miniichat.email.EmailParser]. */
    suspend fun download(remoteId: String): ByteArray
}

class MailAuthFailed(message: String = tr("Login failed", "Anmeldung fehlgeschlagen")) : Exception(message)
class MailUnreachable(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Merge a fresh listing into the stored headers: keeps assignments and downloads, adds new mails. */
fun mergeHeaders(stored: List<MailHeader>, accountId: String, fresh: List<MailHeader>): List<MailHeader> {
    val byKey = stored.associateBy { it.key }
    val merged = fresh.map { f ->
        byKey[f.key]?.let { old -> old.copy(from = f.from, subject = f.subject, date = f.date, hasAttachments = f.hasAttachments, changeKey = f.changeKey) } ?: f
    }
    val freshKeys = merged.map { it.key }.toSet()
    // keep older mails of this account only when they were assigned or downloaded; others drop out of the list
    val keptOld = stored.filter { it.accountId == accountId && it.key !in freshKeys && (it.projectId != null || it.downloaded) }
    val others = stored.filter { it.accountId != accountId }
    return (others + merged + keptOld).sortedByDescending { it.date }
}
