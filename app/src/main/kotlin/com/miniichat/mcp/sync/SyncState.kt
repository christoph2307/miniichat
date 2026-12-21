package com.miniichat.mcp.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** Remembers remote ids and what was last synced, so syncing again updates instead of duplicating. */
interface SyncState {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
    fun keys(prefix: String): List<String>
}

open class MemorySyncState : SyncState {
    val map = linkedMapOf<String, String>()
    override fun get(key: String) = map[key]
    override fun put(key: String, value: String) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
    override fun keys(prefix: String) = map.keys.filter { it.startsWith(prefix) }
}

/** JSON file, written once per [save] (call after a sync run). */
class FileSyncState(private val file: File) : MemorySyncState() {
    init {
        runCatching {
            (Json.parseToJsonElement(file.readText()) as JsonObject).forEach { (k, v) ->
                v.jsonPrimitive.contentOrNull?.let { map[k] = it }
            }
        }
    }

    fun save() {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(JsonObject(map.mapValues { JsonPrimitive(it.value) }).toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }
}

/** What one sync run did, for the status line ("Kaneo: 3 sent, 1 done in Kaneo"). */
data class SyncReport(
    var created: Int = 0,
    var updated: Int = 0,
    var deletedRemote: Int = 0,
    var pulledDone: Int = 0,
    var pulledNew: Int = 0,
    var deletedLocal: Int = 0,
    var pulledChanged: Int = 0,
    var createdProjects: Int = 0,
    var discarded: Int = 0,
    val errors: MutableList<String> = mutableListOf()
) {
    val changed get() = created + updated + deletedRemote + pulledDone + pulledNew + deletedLocal + pulledChanged + createdProjects + discarded

    fun summary(): String = buildList {
        if (created > 0) add("$created new")
        if (updated > 0) add("$updated updated")
        if (deletedRemote > 0) add("$deletedRemote removed")
        if (pulledDone > 0) add("$pulledDone ticked off there")
        if (pulledNew > 0) add("$pulledNew new from there")
        if (deletedLocal > 0) add("$deletedLocal deleted there")
        if (pulledChanged > 0) add("$pulledChanged changed there")
        if (createdProjects > 0) add("$createdProjects projects created")
        if (discarded > 0) add("$discarded phone changes discarded")
        if (errors.isNotEmpty()) add("${errors.size} errors")
    }.joinToString(", ").ifBlank { "up to date" }
}

/** Short stable hash (FNV-1a, hex) to detect local changes since the last sync. */
fun stableHash(s: String): String {
    var h = 0xcbf29ce484222325uL
    for (b in s.toByteArray()) { h = h xor b.toUByte().toULong(); h *= 0x100000001b3uL }
    return h.toString(16)
}
