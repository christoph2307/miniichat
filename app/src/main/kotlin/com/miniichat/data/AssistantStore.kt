package com.miniichat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.assistantsDataStore: DataStore<Preferences> by preferencesDataStore(name = "assistants")

class AssistantStore(context: Context) {
    private val list = JsonListStore(context.assistantsDataStore, "assistants_json", Assistant.serializer()) { AssistantPresets.defaults() }

    /** Built-in assistants that were not edited follow the app language. */
    val assistantsFlow: Flow<List<Assistant>> =
        combine(list.flow, SettingsRepository(context).settings.map { it.language }.distinctUntilChanged()) { all, language ->
            AssistantPresets.localized(all, com.miniichat.util.AppLocale.isGerman(language))
        }

    suspend fun snapshot(): List<Assistant> = assistantsFlow.first()

    suspend fun upsert(a: Assistant) = list.edit { cur -> cur.upserted(a) { it.id == a.id } }

    suspend fun delete(id: String) = list.edit { cur -> cur.filterNot { it.id == id } }
}
