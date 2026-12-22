package com.miniichat.mail

import com.miniichat.util.tr
import com.miniichat.mcp.McpHttp
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.time.Instant
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Exchange Web Services (on-premises Exchange) over SOAP with Basic authentication.
 * Lists the inbox with FindItem (subject, sender, date only) and downloads one mail with
 * GetItem + IncludeMimeContent, which gives the complete MIME message.
 */
class EwsClient(
    private val url: String,
    private val user: String,
    private val password: String,
    private val http: McpHttp,
    /** Send Basic credentials with every request. Off when the transport answers the server's challenge (NTLM). */
    private val preemptiveBasic: Boolean = false
) : MailSource {

    override suspend fun list(limit: Int): List<MailHeader> {
        val xml = post(findItemRequest(limit.coerceIn(1, 500)), "FindItem")
        return parseFindItem(xml, accountId = "")
    }

    override suspend fun download(remoteId: String): ByteArray {
        val xml = post(getItemRequest(remoteId), "GetItem")
        return parseMime(xml) ?: throw MailUnreachable(tr("Exchange returned no MIME content", "Exchange lieferte keinen MIME-Inhalt"))
    }

    private suspend fun post(body: String, action: String): String {
        val headers = buildMap {
            if (preemptiveBasic) put("Authorization", "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8)))
        }
        val r = try {
            http.request("POST", url, headers + mapOf(
                "SOAPAction" to "\"http://schemas.microsoft.com/exchange/services/2006/messages/$action\"",
                "Accept" to "text/xml"
            ), body, "text/xml; charset=utf-8")
        } catch (e: Exception) {
            throw MailUnreachable(e.message ?: e.javaClass.simpleName, e)
        }
        if (r.code == 401 || r.code == 403) throw MailAuthFailed(Ntlm.describeFailure(
            r.headers.entries.filter { it.key.equals("WWW-Authenticate", true) }.flatMap { it.value }))
        if (!r.ok && !r.body.contains("Envelope")) throw MailUnreachable("HTTP ${r.code}")
        fault(r.body)?.let { throw MailUnreachable(it) }
        return r.body
    }

    companion object {
        private const val T = "http://schemas.microsoft.com/exchange/services/2006/types"
        private const val M = "http://schemas.microsoft.com/exchange/services/2006/messages"

        private fun envelope(body: String) = """<?xml version="1.0" encoding="utf-8"?>
<soap:Envelope xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/" xmlns:t="$T" xmlns:m="$M">
  <soap:Header><t:RequestServerVersion Version="Exchange2010_SP2"/></soap:Header>
  <soap:Body>$body</soap:Body>
</soap:Envelope>"""

        fun findItemRequest(limit: Int) = envelope("""
    <m:FindItem Traversal="Shallow">
      <m:ItemShape>
        <t:BaseShape>IdOnly</t:BaseShape>
        <t:AdditionalProperties>
          <t:FieldURI FieldURI="item:Subject"/>
          <t:FieldURI FieldURI="message:From"/>
          <t:FieldURI FieldURI="item:DateTimeReceived"/>
          <t:FieldURI FieldURI="item:HasAttachments"/>
        </t:AdditionalProperties>
      </m:ItemShape>
      <m:IndexedPageItemView MaxEntriesReturned="$limit" Offset="0" BasePoint="Beginning"/>
      <m:SortOrder>
        <t:FieldOrder Order="Descending"><t:FieldURI FieldURI="item:DateTimeReceived"/></t:FieldOrder>
      </m:SortOrder>
      <m:ParentFolderIds><t:DistinguishedFolderId Id="inbox"/></m:ParentFolderIds>
    </m:FindItem>""")

        fun getItemRequest(itemId: String) = envelope("""
    <m:GetItem>
      <m:ItemShape>
        <t:BaseShape>IdOnly</t:BaseShape>
        <t:IncludeMimeContent>true</t:IncludeMimeContent>
      </m:ItemShape>
      <m:ItemIds><t:ItemId Id="${xmlEscape(itemId)}"/></m:ItemIds>
    </m:GetItem>""")

        fun xmlEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        private fun doc(xml: String): Element {
            val f = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                isExpandEntityReferences = false
            }
            return f.newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
        }

        private fun Element.all(ns: String, local: String): List<Element> {
            val nl = getElementsByTagNameNS(ns, local)
            return (0 until nl.length).map { nl.item(it) as Element }
        }

        private fun Element.first(ns: String, local: String): Element? = all(ns, local).firstOrNull()

        /** A SOAP fault or an EWS ResponseCode other than NoError, as text; null when fine. */
        fun fault(xml: String): String? {
            if (!xml.contains("Envelope")) return null
            val root = runCatching { doc(xml) }.getOrNull() ?: return null
            root.first("http://schemas.xmlsoap.org/soap/envelope/", "Fault")?.let { f ->
                return f.getElementsByTagName("faultstring").item(0)?.textContent?.trim() ?: tr("SOAP fault", "SOAP-Fehler")
            }
            val msgs = root.all(M, "ResponseCode").map { it.textContent.trim() }.filter { it != "NoError" }
            if (msgs.isEmpty()) return null
            val text = root.first(M, "MessageText")?.textContent?.trim()
            return listOfNotNull(msgs.first(), text).joinToString(": ")
        }

        fun parseFindItem(xml: String, accountId: String): List<MailHeader> {
            val root = doc(xml)
            return root.all(T, "Message").mapNotNull { m ->
                val id = m.first(T, "ItemId") ?: return@mapNotNull null
                val mailbox = m.first(T, "From")?.first(T, "Mailbox")
                val name = mailbox?.first(T, "Name")?.textContent?.trim().orEmpty()
                val addr = mailbox?.first(T, "EmailAddress")?.textContent?.trim().orEmpty()
                val from = when {
                    name.isNotEmpty() && addr.isNotEmpty() && !addr.equals(name, true) && addr.contains('@') -> "$name <$addr>"
                    name.isNotEmpty() -> name
                    else -> addr
                }
                val date = m.first(T, "DateTimeReceived")?.textContent?.trim()
                    ?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
                MailHeader(
                    accountId = accountId,
                    remoteId = id.getAttribute("Id"),
                    changeKey = id.getAttribute("ChangeKey"),
                    from = from,
                    subject = m.first(T, "Subject")?.textContent?.trim().orEmpty(),
                    date = date,
                    hasAttachments = m.first(T, "HasAttachments")?.textContent?.trim() == "true"
                )
            }
        }

        fun parseMime(xml: String): ByteArray? {
            val mime = doc(xml).first(T, "MimeContent")?.textContent?.trim() ?: return null
            return runCatching { Base64.getMimeDecoder().decode(mime) }.getOrNull()
        }
    }
}
