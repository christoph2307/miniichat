package com.miniichat.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutlineMarkdownTest {

    @Test fun calloutBecomesNotice() {
        val out = OutlineMarkdown.convert("> [!warning] Careful\n> Line one\n> Line two\n\nAfter")
        assertEquals(":::warning\n**Careful**\nLine one\nLine two\n:::\n\nAfter\n", out)
    }

    @Test fun plainQuoteStays() {
        assertEquals("> just a quote\n", OutlineMarkdown.convert("> just a quote"))
    }

    @Test fun hubInfoCalloutWithoutBody() {
        val out = OutlineMarkdown.convert("# 🚚 Moving\n\n> [!info] This page is generated.\n\n## Tasks")
        assertTrue(out, out.contains(":::info\n**This page is generated.**\n:::"))
    }

    @Test fun blockIdsAndRefsRemoved() {
        val out = OutlineMarkdown.convert("- [ ] Call landlord ^T-ab12cd\nSee [[Moving#^T-ab12cd|the call]]")
        assertEquals("- [ ] Call landlord\nSee [[Moving|the call]]\n", out)
    }

    @Test fun taskFieldsReadable() {
        val out = OutlineMarkdown.convert("- [ ] Movers 📍 Old flat 📅 2027-01-14 ⏰ 08:00–12:00 ^A-k3f9a2")
        assertEquals("- [ ] Movers 📍 Old flat · 14 Jan 2027, 08:00–12:00\n", out)
        val done = OutlineMarkdown.convert("- [x] Boxes 📅 2027-01-02 ✅ 2027-01-03")
        assertEquals("- [x] Boxes · 2 Jan 2027 (done 3 Jan 2027)\n", done)
    }

    @Test fun commentsAndQueriesGone() {
        val out = OutlineMarkdown.convert("Keep %%secret%% this\n\n```dataview\nTABLE x\n```\nEnd")
        assertFalse(out.contains("secret"))
        assertFalse(out.contains("TABLE"))
        assertTrue(out.contains("Keep  this"))
        assertTrue(out.contains("not available in Outline"))
    }

    @Test fun wikilinksUntouched() {
        assertEquals("See [[Packing list]] and ![[photo.jpg]]\n", OutlineMarkdown.convert("See [[Packing list]] and ![[photo.jpg]]"))
    }
}
