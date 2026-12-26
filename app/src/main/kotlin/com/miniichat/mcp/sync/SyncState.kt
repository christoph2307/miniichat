package com.miniichat.mcp.sync

import com.miniichat.util.tr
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
        if (created > 0) add(tr("$created new", "$created neu"))
        if (updated > 0) add(tr("$updated updated", "$updated aktualisiert"))
        if (deletedRemote > 0) add(tr("$deletedRemote removed", "$deletedRemote entfernt"))
        if (pulledDone > 0) add(tr("$pulledDone ticked off there", "$pulledDone dort abgehakt"))
        if (pulledNew > 0) add(tr("$pulledNew new from there", "$pulledNew neu von dort"))
        if (deletedLocal > 0) add(tr("$deletedLocal deleted there", "$deletedLocal dort gelöscht"))
        if (pulledChanged > 0) add(tr("$pulledChanged changed there", "$pulledChanged dort geändert"))
        if (createdProjects > 0) add(tr("$createdProjects projects created", "$createdProjects Projekte angelegt"))
        if (discarded > 0) add(tr("$discarded phone changes discarded", "$discarded Änderungen vom Handy verworfen"))
        if (errors.isNotEmpty()) add(tr("${errors.size} errors", "${errors.size} Fehler"))
    }.joinToString(", ").ifBlank { tr("up to date", "aktuell") }
}

/** Short stable hash (FNV-1a, hex) to detect local changes since the last sync. */
fun stableHash(s: String): String {
    var h = 0xcbf29ce484222325uL
    for (b in s.toByteArray()) { h = h xor b.toUByte().toULong(); h *= 0x100000001b3uL }
    return h.toString(16)
}
