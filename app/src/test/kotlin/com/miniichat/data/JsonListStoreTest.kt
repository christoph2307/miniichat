package com.miniichat.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JsonListStoreTest {
    @Serializable
    data class Item(val id: String, val n: Int = 0)

    @get:Rule val tmp = TemporaryFolder()
    private val key = stringPreferencesKey("items")
    private val backup = stringPreferencesKey("items_unreadable")

    private fun ds(): DataStore<Preferences> = PreferenceDataStoreFactory.create { File(tmp.root, "t.preferences_pb") }

    @Test fun parallelChangesAreAllKept() = runBlocking {
        val s = JsonListStore(ds(), "items", Item.serializer())
        val jobs = (1..100).map { i -> launch(Dispatchers.Default) { s.edit { it + Item("i$i", i) } } }
        jobs.forEach { it.join() }
        assertEquals(100, s.snapshot().size)
    }

    @Test fun unreadableDataIsKept() = runBlocking {
        val ds = ds()
        val raw = """[{"id":"a","n":1},{"id":"b","n":"not a number"},{"id":"c","n":3}]"""
        ds.edit { it[key] = raw }
        val s = JsonListStore(ds, "items", Item.serializer())
        assertEquals(listOf("a", "c"), s.snapshot().map { it.id })
        assertNull(s.completeSnapshot())
        s.edit { it + Item("d", 4) }
        assertEquals(listOf("a", "c", "d"), s.snapshot().map { it.id })
        assertEquals(raw, ds.data.first()[backup])
        assertNull("still not certain what is in use", s.completeSnapshot())
    }

    @Test fun garbageIsKept() = runBlocking {
        val ds = ds()
        ds.edit { it[key] = "{oops" }
        val s = JsonListStore(ds, "items", Item.serializer())
        s.edit { it + Item("new") }
        assertEquals("{oops", ds.data.first()[backup])
        assertEquals(listOf(Item("new")), s.snapshot())
    }

    @Test fun defaultsUntilFirstSave() = runBlocking {
        val s = JsonListStore(ds(), "items", Item.serializer()) { listOf(Item("preset")) }
        assertEquals(listOf("preset"), s.snapshot().map { it.id })
        s.edit { it.upserted(Item("preset", 5)) { x -> x.id == "preset" } }
        assertEquals(listOf(Item("preset", 5)), s.completeSnapshot())
    }
}
