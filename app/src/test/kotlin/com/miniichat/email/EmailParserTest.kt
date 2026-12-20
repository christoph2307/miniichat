package com.miniichat.email

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmailParserTest {

    @Test fun simplePlainMail() {
        val eml = "From: Anna <anna@example.com>\r\nTo: me@example.com\r\nSubject: Movers\r\n" +
            "Date: Thu, 19 Dec 2026 10:00:00 +0100\r\n\r\nThey come on 14 Jan at 8.\r\nBest, Anna\r\n"
        val m = EmailParser.parse(eml.toByteArray())!!
        assertEquals("Movers", m.subject)
        assertEquals("Anna <anna@example.com>", m.from)
        assertEquals("They come on 14 Jan at 8.\nBest, Anna", m.body)
    }

    @Test fun encodedSubjectAndQuotedPrintableUtf8() {
        val eml = "From: =?UTF-8?Q?J=C3=BCrgen?= <j@example.com>\nSubject: =?UTF-8?B?VW16dWcgw7xiZXJtb3JnZW4=?=\n" +
            "Content-Type: text/plain; charset=utf-8\nContent-Transfer-Encoding: quoted-printable\n\n" +
            "Gr=C3=BC=C3=9Fe, der Umzug ist am Freitag =\num 9 Uhr.\n"
        val m = EmailParser.parse(eml.toByteArray())!!
        assertEquals("Umzug übermorgen", m.subject)
        assertEquals("Jürgen <j@example.com>", m.from)
        assertEquals("Grüße, der Umzug ist am Freitag um 9 Uhr.", m.body)
    }

    @Test fun multipartPrefersPlainAndListsAttachments() {
        val eml = """
            From: office@example.com
            Subject: Invoice
            Content-Type: multipart/mixed; boundary="X1"

            --X1
            Content-Type: multipart/alternative; boundary="X2"

            --X2
            Content-Type: text/plain; charset=utf-8

            Please pay by 2 Jan.
            --X2
            Content-Type: text/html; charset=utf-8

            <p>Please <b>pay</b> by 2 Jan.</p>
            --X2--
            --X1
            Content-Type: application/pdf; name="invoice.pdf"
            Content-Disposition: attachment; filename="invoice.pdf"
            Content-Transfer-Encoding: base64

            JVBERi0xLjQK
            --X1--
        """.trimIndent()
        val m = EmailParser.parse(eml.toByteArray())!!
        assertEquals("Please pay by 2 Jan.", m.body)
        assertEquals(listOf("invoice.pdf"), m.attachments)
        assertTrue(m.asText().contains("Attachments: invoice.pdf"))
    }

    @Test fun htmlOnlyBecomesText() {
        val eml = "From: a@b.c\nSubject: Hi\nContent-Type: text/html; charset=utf-8\n\n" +
            "<html><head><style>p{}</style></head><body><p>Line&nbsp;one</p><ul><li>Boxes</li><li>Tape</li></ul></body></html>"
        val m = EmailParser.parse(eml.toByteArray())!!
        assertTrue(m.body, m.body.contains("Line one"))
        assertTrue(m.body, m.body.contains("• Boxes"))
        assertTrue(m.body, !m.body.contains("p{}"))
    }

    @Test fun base64Latin1Body() {
        val body = java.util.Base64.getEncoder().encodeToString("Größe".toByteArray(Charsets.ISO_8859_1))
        val eml = "Subject: x\nContent-Type: text/plain; charset=ISO-8859-1\nContent-Transfer-Encoding: base64\n\n$body\n"
        assertEquals("Größe", EmailParser.parse(eml.toByteArray())!!.body)
    }

    @Test fun notAnEmail() {
        assertNull(EmailParser.parse("just some text\nwithout headers".toByteArray()))
    }

    @Test fun sharedTextWithHeaderLines() {
        val m = EmailParser.fromShared(null, "From: Bob\nSubject: Keys\n\nPick up the keys on Monday.")
        assertEquals("Keys", m.subject)
        assertEquals("Bob", m.from)
        assertEquals("Pick up the keys on Monday.", m.body)
        val plain = EmailParser.fromShared("Lunch", "See you at 12.")
        assertNotNull(plain)
        assertEquals("Lunch", plain.subject)
        assertEquals("See you at 12.", plain.body)
    }

    @Test fun longBodyIsCut() {
        val m = Email(subject = "s", body = "a".repeat(20_000))
        assertTrue(m.asText(maxBody = 100).endsWith("[…]"))
    }
}
