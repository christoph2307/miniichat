package com.miniichat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow

private val Context.assistantsDataStore: DataStore<Preferences> by preferencesDataStore(name = "assistants")

class AssistantStore(context: Context) {
    private val list = JsonListStore(context.assistantsDataStore, "assistants_json", Assistant.serializer()) { AssistantPresets.defaults() }

    val assistantsFlow: Flow<List<Assistant>> = list.flow

    suspend fun snapshot(): List<Assistant> = list.snapshot()

    suspend fun upsert(a: Assistant) = list.edit { cur -> cur.upserted(a) { it.id == a.id } }

    suspend fun delete(id: String) = list.edit { cur -> cur.filterNot { it.id == id } }
}
