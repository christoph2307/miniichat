package com.miniichat.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray

/** @property complete false if some of the stored data could not be read */
internal class DecodedList<T>(val items: List<T>, val complete: Boolean)

/** Decode a JSON list; if that fails, keep every element that is still readable. */
internal fun <T> Json.decodeListLenient(serializer: KSerializer<T>, raw: String): DecodedList<T> {
    runCatching { return DecodedList(decodeFromString(ListSerializer(serializer), raw), true) }
    val items = runCatching {
        parseToJsonElement(raw).jsonArray.mapNotNull { runCatching { decodeFromJsonElement(serializer, it) }.getOrNull() }
    }.getOrDefault(emptyList())
    return DecodedList(items, false)
}

/**
 * A list kept as one JSON string in a Preferences DataStore. Changes read and write inside one
 * DataStore transaction, so two at the same time can't undo each other, and data that can't be read
 * (completely) is copied to "<key>_unreadable" before anything is written over it.
 */
internal class JsonListStore<T>(
    private val dataStore: DataStore<Preferences>,
    name: String,
    private val serializer: KSerializer<T>,
    /** Content while nothing has been saved yet. */
    private val default: () -> List<T> = { emptyList() }
) {
    private val key = stringPreferencesKey(name)
    private val backupKey = stringPreferencesKey("${name}_unreadable")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val flow: Flow<List<T>> = dataStore.data.map { decode(it).items }

    suspend fun snapshot(): List<T> = flow.first()

    /** null if some of the data can't be read: then "not in the list" doesn't mean "not there". */
    suspend fun completeSnapshot(): List<T>? =
        dataStore.data.first().let { p -> decode(p).takeIf { it.complete && p[backupKey] == null }?.items }

    suspend fun edit(change: (List<T>) -> List<T>) {
        dataStore.edit { p ->
            val cur = decode(p)
            if (!cur.complete && p[backupKey] == null) p[key]?.let { p[backupKey] = it }
            val next = change(cur.items)
            if (next !== cur.items) p[key] = json.encodeToString(ListSerializer(serializer), next)
        }
    }

    private fun decode(p: Preferences): DecodedList<T> {
        val raw = p[key]
        return if (raw.isNullOrBlank()) DecodedList(default(), true) else json.decodeListLenient(serializer, raw)
    }
}

/** Replace the first element matching [match], or add [item] at the end. */
internal fun <T> List<T>.upserted(item: T, match: (T) -> Boolean): List<T> {
    val i = indexOfFirst(match)
    return if (i >= 0) toMutableList().also { it[i] = item } else this + item
}
