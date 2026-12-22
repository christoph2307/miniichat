package com.miniichat.mail

import com.miniichat.util.tr
import com.sun.mail.imap.IMAPFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Properties
import javax.mail.AuthenticationFailedException
import javax.mail.FetchProfile
import javax.mail.Folder
import javax.mail.Session
import javax.mail.Store
import javax.mail.UIDFolder
import javax.mail.internet.InternetAddress
import javax.mail.internet.MimeUtility

/** IMAP with JavaMail: lists envelopes only (no bodies) and downloads single messages by UID. */
class ImapSource(private val account: MailAccount) : MailSource {

    private fun <T> withFolder(block: (IMAPFolder) -> T): T {
        val proto = if (account.ssl) "imaps" else "imap"
        val props = Properties().apply {
            put("mail.$proto.host", account.host)
            put("mail.$proto.port", account.port.toString())
            put("mail.$proto.connectiontimeout", "8000")
            put("mail.$proto.timeout", "30000")
            put("mail.$proto.partialfetch", "false")
            if (!account.ssl) put("mail.imap.starttls.enable", "true")
        }
        val store: Store = Session.getInstance(props).getStore(proto)
        try {
            store.connect(account.host, account.port, account.user, account.password)
        } catch (e: AuthenticationFailedException) {
            throw MailAuthFailed(e.message ?: tr("Login failed", "Anmeldung fehlgeschlagen"))
        } catch (e: Exception) {
            throw MailUnreachable(e.message ?: e.javaClass.simpleName, e)
        }
        try {
            val folder = store.getFolder(account.folder.ifBlank { "INBOX" }) as IMAPFolder
            folder.open(Folder.READ_ONLY)
            try { return block(folder) } finally { runCatching { folder.close(false) } }
        } finally {
            runCatching { store.close() }
        }
    }

    override suspend fun list(limit: Int): List<MailHeader> = withContext(Dispatchers.IO) {
        withFolder<List<MailHeader>> { f ->
            val total = f.messageCount
            if (total == 0) return@withFolder emptyList()
            val msgs = f.getMessages(maxOf(1, total - limit + 1), total)
            f.fetch(msgs, FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE)
                add(FetchProfile.Item.CONTENT_INFO)
                add(UIDFolder.FetchProfileItem.UID)
            })
            val validity = f.uidValidity
            msgs.map { m ->
                val from = (m.from?.firstOrNull() as? InternetAddress)?.let { a ->
                    val p = a.personal?.let { runCatching { MimeUtility.decodeText(it) }.getOrDefault(it) }
                    if (!p.isNullOrBlank()) "$p <${a.address}>" else a.address.orEmpty()
                } ?: m.from?.firstOrNull()?.toString().orEmpty()
                val multipartMixed = runCatching { m.contentType?.lowercase()?.startsWith("multipart/mixed") == true }.getOrDefault(false)
                MailHeader(
                    accountId = account.id,
                    remoteId = "$validity:${f.getUID(m)}",
                    from = from,
                    subject = m.subject.orEmpty(),
                    date = (m.receivedDate ?: m.sentDate)?.time ?: 0L,
                    hasAttachments = multipartMixed
                )
            }.reversed()
        }
    }

    override suspend fun download(remoteId: String): ByteArray = withContext(Dispatchers.IO) {
        val (validity, uid) = remoteId.split(':').let { (it.getOrNull(0)?.toLongOrNull() ?: -1L) to (it.getOrNull(1)?.toLongOrNull() ?: -1L) }
        withFolder<ByteArray> { f ->
            if (validity >= 0 && f.uidValidity != validity) throw MailUnreachable(tr("Mailbox changed (UIDVALIDITY); fetch the list again", "Das Postfach hat sich geändert (UIDVALIDITY); rufe die Liste neu ab"))
            val m = f.getMessageByUID(uid) ?: throw MailUnreachable(tr("Mail no longer on the server", "Die Mail ist nicht mehr auf dem Server"))
            ByteArrayOutputStream().also { m.writeTo(it) }.toByteArray()
        }
    }
}
