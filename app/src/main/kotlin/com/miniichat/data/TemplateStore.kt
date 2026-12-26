package com.miniichat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

private val Context.templatesDataStore: DataStore<Preferences> by preferencesDataStore(name = "templates")

/**
 * User-editable document templates. Built-in templates the user never touched always come from
 * [DocTemplates.defaults] in the selected language (so improvements reach them); edited ones are
 * stored with their language; deleted built-ins are remembered so they don't come back.
 */
class TemplateStore(private val context: Context) {
    private val key = stringPreferencesKey("templates_json")
    private val unreadableKey = stringPreferencesKey("templates_json_unreadable")
    private val deletedKey = stringPreferencesKey("deleted_builtins")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * Templates for [language] ("de"/"en"): built-ins in that language, the user's edits of them,
     * and the user's own templates (which have no language and show up in both).
     */
    fun templatesFlow(language: Flow<String>): Flow<List<DocTemplate>> =
        kotlinx.coroutines.flow.combine(context.templatesDataStore.data, language) { prefs, lang ->
            // one entry per id: the edit in this language wins over an older language-less one
            val stored = decode(prefs).filter { it.language.isBlank() || it.language == lang }
                .groupBy { it.id }.values.map { v -> v.firstOrNull { it.language == lang } ?: v.first() }
            val deleted = deleted(prefs)
            val defaults = DocTemplates.defaults(lang).filter { d -> d.id !in deleted && stored.none { it.id == d.id } }
            defaults + stored
        }

    private fun decode(prefs: Preferences): List<DocTemplate> =
        prefs[key]?.let { json.decodeListLenient(DocTemplate.serializer(), it).items }.orEmpty()

    /** Change the stored templates; unreadable data is kept in a second key before it is written over. */
    private fun MutablePreferences.editStored(change: (List<DocTemplate>) -> List<DocTemplate>) {
        val raw = this[key]
        val cur = raw?.let { json.decodeListLenient(DocTemplate.serializer(), it) }
        if (raw != null && cur?.complete == false && this[unreadableKey] == null) this[unreadableKey] = raw
        this[key] = json.encodeToString(ListSerializer(DocTemplate.serializer()), change(cur?.items.orEmpty()))
    }

    private fun deleted(prefs: Preferences): Set<String> = prefs[deletedKey]?.let {
        runCatching { json.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull()
    }.orEmpty().toSet()

    suspend fun upsert(t: DocTemplate) {
        val v = t.copy(updatedAt = System.currentTimeMillis())
        context.templatesDataStore.edit { p ->
            p.editStored { cur -> cur.upserted(v) { it.id == t.id && it.language == t.language } }
        }
    }

    suspend fun delete(id: String) {
        context.templatesDataStore.edit { p ->
            p.editStored { cur -> cur.filterNot { it.id == id } }
            if (DocTemplates.defaults().any { it.id == id }) {
                p[deletedKey] = json.encodeToString(ListSerializer(String.serializer()), (deleted(p) + id).toList())
            }
        }
    }

    /** Restore a built-in template to its shipped version in [language] (also un-deletes it). */
    suspend fun resetBuiltIn(id: String, language: String) {
        context.templatesDataStore.edit { p ->
            p.editStored { cur -> cur.filterNot { it.id == id && (it.language == language || it.language.isBlank()) } }
            p[deletedKey] = json.encodeToString(ListSerializer(String.serializer()), (deleted(p) - id).toList())
        }
    }
}
