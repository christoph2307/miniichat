package com.miniichat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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

    private fun decode(prefs: Preferences): List<DocTemplate> = prefs[key]?.let {
        runCatching { json.decodeFromString(ListSerializer(DocTemplate.serializer()), it) }.getOrNull()
    }.orEmpty()

    private fun deleted(prefs: Preferences): Set<String> = prefs[deletedKey]?.let {
        runCatching { json.decodeFromString(ListSerializer(String.serializer()), it) }.getOrNull()
    }.orEmpty().toSet()

    private suspend fun storedList(): List<DocTemplate> = decode(context.templatesDataStore.data.first())

    suspend fun upsert(t: DocTemplate) {
        val list = storedList().toMutableList()
        val i = list.indexOfFirst { it.id == t.id && it.language == t.language }
        val v = t.copy(updatedAt = System.currentTimeMillis())
        if (i >= 0) list[i] = v else list.add(v)
        context.templatesDataStore.edit { it[key] = json.encodeToString(ListSerializer(DocTemplate.serializer()), list) }
    }

    suspend fun delete(id: String) {
        val list = storedList().filterNot { it.id == id }
        context.templatesDataStore.edit { p ->
            p[key] = json.encodeToString(ListSerializer(DocTemplate.serializer()), list)
            if (DocTemplates.defaults().any { it.id == id }) {
                p[deletedKey] = json.encodeToString(ListSerializer(String.serializer()), (deleted(p) + id).toList())
            }
        }
    }

    /** Restore a built-in template to its shipped version in [language] (also un-deletes it). */
    suspend fun resetBuiltIn(id: String, language: String) {
        val list = storedList().filterNot { it.id == id && (it.language == language || it.language.isBlank()) }
        context.templatesDataStore.edit { p ->
            p[key] = json.encodeToString(ListSerializer(DocTemplate.serializer()), list)
            p[deletedKey] = json.encodeToString(ListSerializer(String.serializer()), (deleted(p) - id).toList())
        }
    }
}
