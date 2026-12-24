package com.miniichat.search

import com.miniichat.data.Attachment
import com.miniichat.data.Conversation
import com.miniichat.data.Message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    @Test fun passagesKeepTheirHeadingAndSize() {
        val text = "# Küche\n" + (1..60).joinToString("\n") { "Satz $it über die neue Küche und ihre Schränke." } + "\n# Bad\n" + "Fliesen kommen später. ".repeat(100)
        val p = Passages.split(text)
        assertTrue(p.size > 3)
        assertTrue(p.all { it.length <= Passages.SIZE + 200 })
        assertTrue(p.first().startsWith("Küche\nSatz 1 "))
        assertTrue(p.last().startsWith("Bad\n"))
        (1..60).forEach { n -> assertTrue("Satz $n", p.any { "Satz $n " in it }) }
    }

    @Test fun nothingIsLost() {
        val words = (1..4000).joinToString(" ") { "wort$it" }
        val all = Passages.split(words).joinToString(" ").split(Regex("\\s+")).toSet()
        assertTrue((1..4000).all { "wort$it" in all })
        assertEquals(1, Passages.split("kurz").size)
        assertEquals(emptyList<String>(), Passages.split("\n \n"))
        assertTrue(Passages.split("x".repeat(5000)).joinToString("").count { it == 'x' } >= 5000)
    }

    @Test fun vectors() {
        val v = Vectors.shorten(FloatArray(768) { if (it % 2 == 0) 1f else -1f }, 384)
        assertEquals(384, v.size)
        assertEquals(1f, Vectors.similarity(Vectors.pack(v), 0, v), 0.03f)
        val other = Vectors.shorten(FloatArray(384) { 1f }, 384)
        assertEquals(0f, Vectors.similarity(Vectors.pack(other), 0, v), 0.03f)
    }

    @Test fun terms() {
        assertEquals(listOf("kostet", "neue", "küche"), Ranking.terms("Was kostet die neue Küche?"))
        assertEquals("kostet* OR neue* OR abc", Ranking.match(listOf("kostet", "neue", "abc")))
        assertEquals(emptyList<String>(), Ranking.terms("und dann?"))
    }

    @Test fun rareWordsCountMore() {
        // p, c, n, a, l, then per term: here, everywhere, rows
        val rare = Ranking.bm25(intArrayOf(2, 1, 1000, 100, 100, 1, 2, 2, 0, 900, 600))
        val common = Ranking.bm25(intArrayOf(2, 1, 1000, 100, 100, 0, 2, 2, 1, 900, 600))
        assertTrue(rare > 4 && common < 1)
        assertEquals(listOf("b", "a", "c"), Ranking.fuse(listOf("a", "b"), listOf("b", "c")).map { it.first })
    }

    @Test fun onlyRelevantPassages() {
        assertEquals(listOf(1L, 2L), Relevance.near(listOf(1L to 0.52f, 2L to 0.45f, 3L to 0.33f)).map { it.first })
        assertEquals(emptyList<Long>(), Relevance.near(listOf(1L to 0.25f)).map { it.first })
    }

    @Test fun readsWhatIsNewChangedOrEmpty() {
        fun s(id: String, version: String = "1", title: String = id) = Source(id, title, null, version)
        val known = listOf(s("note:same"), s("note:old"), s("note:renamed"), s("file:empty"), s("note:gone"), s("chat:gone")).associateBy { it.id }
        val wanted = listOf(s("note:same"), s("note:old", "2"), s("note:renamed", title = "x"), s("file:empty"), s("chat:new"))
        val auto = IndexPlan.of(known, wanted, emptySet()) { false }
        assertEquals(listOf("note:old", "chat:new"), auto.read.map { it.id })
        assertEquals(listOf("note:renamed"), auto.rename.map { it.id })
        assertEquals(setOf("note:gone", "chat:gone"), auto.delete)
        val all = IndexPlan.of(known, wanted, setOf("file:empty")) { it.startsWith("chat:") }
        assertEquals(listOf("note:old", "file:empty", "chat:new"), all.read.map { it.id })
        assertEquals(setOf("note:gone"), all.delete)
    }

    @Test fun chatsWithTranscripts() {
        fun chat(transcript: String?) = Conversation("c", "t", listOf(
            Message("1", "user", "Hallo", listOf(Attachment("audio", "u", "audio/wav", "a.wav", transcript = transcript))), Message("2", "assistant", "Gut")))
        assertEquals("User: Hallo\n\nRecording: Probe drei\n\nGut", ChatText.of(chat("Probe drei")))
        // already in the message: not twice
        assertEquals("User: Hallo\n\nGut", ChatText.of(chat("Hallo")))
        assertTrue(ChatText.version(chat(null)) != ChatText.version(chat("Probe drei")))
        // chats without recordings keep the version they were indexed with
        assertEquals("${(7 * 31 + "Hallo".hashCode()) * 31 + "Gut".hashCode()}", ChatText.version(chat(null)))
    }

    @Test fun promptNumbersSources() {
        val a = Source("note:1", "Angebot", null, ""); val b = Source("file:x", "vertrag.pdf", null, "")
        val t = PassagePrompt.build(listOf(Passage(5, b, 3, "drei"), Passage(1, a, 0, "null"), Passage(2, b, 1, "eins")))
        assertTrue(t.contains("[1] vertrag.pdf\neins\n…\ndrei\n") && t.contains("[2] Angebot\nnull"))
        assertEquals("", PassagePrompt.build(emptyList()))
    }
}
