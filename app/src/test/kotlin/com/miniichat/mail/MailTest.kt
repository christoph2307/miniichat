package com.miniichat.mail

import com.miniichat.email.EmailParser
import com.miniichat.mcp.HttpResponse
import com.miniichat.mcp.McpHttp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class EwsTest {
    private val findXml = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
<m:FindItemResponse xmlns:m="http://schemas.microsoft.com/exchange/services/2006/messages" xmlns:t="http://schemas.microsoft.com/exchange/services/2006/types">
<m:ResponseMessages><m:FindItemResponseMessage ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode>
<m:RootFolder TotalItemsInView="2" IncludesLastItemInRange="true"><t:Items>
<t:Message><t:ItemId Id="AAA=" ChangeKey="CK1"/><t:Subject>Angebot Pumpe</t:Subject><t:HasAttachments>true</t:HasAttachments>
<t:DateTimeReceived>2026-12-18T09:30:00Z</t:DateTimeReceived>
<t:From><t:Mailbox><t:Name>Max Muster</t:Name><t:EmailAddress>max@lieferant.de</t:EmailAddress></t:Mailbox></t:From></t:Message>
<t:Message><t:ItemId Id="BBB=" ChangeKey="CK2"/><t:Subject>Re: Termin &amp; Plan</t:Subject><t:HasAttachments>false</t:HasAttachments>
<t:DateTimeReceived>2026-12-17T08:00:00Z</t:DateTimeReceived>
<t:From><t:Mailbox><t:Name>Team</t:Name><t:EmailAddress>/O=FIRMA/OU=EXCHANGE/CN=RECIPIENTS/CN=TEAM</t:EmailAddress></t:Mailbox></t:From></t:Message>
</t:Items></m:RootFolder></m:FindItemResponseMessage></m:ResponseMessages></m:FindItemResponse></s:Body></s:Envelope>"""

    @Test fun parsesFindItem() {
        val h = EwsClient.parseFindItem(findXml, "acc")
        assertEquals(2, h.size)
        assertEquals("AAA=", h[0].remoteId)
        assertEquals("Max Muster <max@lieferant.de>", h[0].from)
        assertEquals("Angebot Pumpe", h[0].subject)
        assertTrue(h[0].hasAttachments)
        assertEquals("Re: Termin & Plan", h[1].subject)
        assertEquals("Team", h[1].from)   // legacy X.500 address is not shown
        assertEquals(java.time.Instant.parse("2026-12-17T08:00:00Z").toEpochMilli(), h[1].date)
    }

    @Test fun reportsErrors() {
        val err = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
<m:GetItemResponse xmlns:m="http://schemas.microsoft.com/exchange/services/2006/messages"><m:ResponseMessages>
<m:GetItemResponseMessage ResponseClass="Error"><m:MessageText>The specified object was not found in the store.</m:MessageText>
<m:ResponseCode>ErrorItemNotFound</m:ResponseCode></m:GetItemResponseMessage></m:ResponseMessages></m:GetItemResponse></s:Body></s:Envelope>"""
        assertEquals("ErrorItemNotFound: The specified object was not found in the store.", EwsClient.fault(err))
        assertEquals(null, EwsClient.fault(findXml))
    }

    @Test fun downloadsMimeWithBasicAuth() = runBlocking {
        val mime = "From: a@b.de\r\nSubject: Hallo\r\n\r\nText".toByteArray()
        val resp = """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body>
<m:GetItemResponse xmlns:m="http://schemas.microsoft.com/exchange/services/2006/messages" xmlns:t="http://schemas.microsoft.com/exchange/services/2006/types">
<m:ResponseMessages><m:GetItemResponseMessage ResponseClass="Success"><m:ResponseCode>NoError</m:ResponseCode><m:Items><t:Message>
<t:MimeContent CharacterSet="UTF-8">${Base64.getEncoder().encodeToString(mime)}</t:MimeContent><t:ItemId Id="AAA=" ChangeKey="x"/>
</t:Message></m:Items></m:GetItemResponseMessage></m:ResponseMessages></m:GetItemResponse></s:Body></s:Envelope>"""
        var sent: Pair<Map<String, String>, String?>? = null
        val http = object : McpHttp {
            override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, contentType: String?): HttpResponse {
                sent = headers to body
                return HttpResponse(200, emptyMap(), resp)
            }
        }
        val bytes = EwsClient("https://mail.firma.de/EWS/Exchange.asmx", "dom\\user", "pw", http, preemptiveBasic = true).download("AAA=")
        assertEquals("Hallo", EmailParser.parse(bytes)?.subject)
        assertEquals("Basic " + Base64.getEncoder().encodeToString("dom\\user:pw".toByteArray()), sent!!.first["Authorization"])
        assertTrue(sent!!.second!!.contains("<t:ItemId Id=\"AAA=\"/>"))
        assertTrue(sent!!.second!!.contains("IncludeMimeContent"))
    }

    @Test fun authFailure() {
        val http = object : McpHttp {
            override suspend fun request(method: String, url: String, headers: Map<String, String>, body: String?, contentType: String?) =
                HttpResponse(401, mapOf("WWW-Authenticate" to listOf("Negotiate")), "")
        }
        val e = runCatching { runBlocking { EwsClient("https://x/EWS/Exchange.asmx", "u", "p", http).list(10) } }.exceptionOrNull()
        assertTrue(e is MailAuthFailed)
        assertTrue(e!!.message!!.contains("Kerberos"))
    }

    @Test fun endpointFromHost() {
        assertEquals("https://mail.firma.de/EWS/Exchange.asmx", MailAccount.ewsEndpoint("mail.firma.de"))
        assertEquals("https://mail.firma.de/EWS/Exchange.asmx", MailAccount.ewsEndpoint("https://mail.firma.de/EWS/Exchange.asmx"))
        assertEquals("https://mail.firma.de/EWS/Exchange.asmx", MailAccount.ewsEndpoint("https://mail.firma.de/"))
    }
}

class MailMergeTest {
    private fun h(id: String, date: Long, project: String? = null, note: String? = null, acc: String = "a") =
        MailHeader(acc, id, "x", "s$id", date, projectId = project, noteId = note)

    @Test fun keepsAssignmentsAndDropsUnassignedOld() {
        val stored = listOf(h("1", 1, project = "p"), h("2", 2), h("3", 3), h("9", 9, acc = "b"))
        val fresh = listOf(h("3", 3).copy(subject = "new subject"), h("4", 4))
        val m = mergeHeaders(stored, "a", fresh)
        assertEquals(listOf("9", "4", "3", "1"), m.map { it.remoteId })
        assertEquals("new subject", m.first { it.remoteId == "3" }.subject)
        assertEquals("p", m.first { it.remoteId == "1" }.projectId)
    }

    @Test fun refreshKeepsProject() {
        val m = mergeHeaders(listOf(h("1", 1, project = "p", note = "n")), "a", listOf(h("1", 1)))
        assertEquals("p", m.single().projectId)
        assertEquals("n", m.single().noteId)
    }
}

class AttachmentTest {
    @Test fun keepsAttachmentBytes() {
        val pdf = byteArrayOf(0x25, 0x50, 0x44, 0x46, 1, 2, 3)
        val eml = """From: a@b.de
Subject: Anhang
Content-Type: multipart/mixed; boundary="XX"

--XX
Content-Type: text/plain; charset=utf-8

Siehe Anhang.
--XX
Content-Type: application/pdf; name="Angebot.pdf"
Content-Disposition: attachment; filename="Angebot.pdf"
Content-Transfer-Encoding: base64

${Base64.getEncoder().encodeToString(pdf)}
--XX
Content-Type: text/csv; name="liste.csv"
Content-Disposition: attachment; filename="liste.csv"

a;b
1;2
--XX--
""".replace("\n", "\r\n")
        val e = EmailParser.parse(eml.toByteArray())
        assertNotNull(e)
        assertEquals("Siehe Anhang.", e!!.body)
        assertEquals(listOf("Angebot.pdf", "liste.csv"), e.attachments)
        assertTrue(pdf.contentEquals(e.files[0].bytes))
        assertEquals(false, e.files[0].isText)
        assertTrue(e.files[1].isText)
        assertEquals("a;b\n1;2", e.files[1].text()!!.replace("\r\n", "\n").trim())
    }
}
