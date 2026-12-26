package com.miniichat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow

private val Context.providersDataStore: DataStore<Preferences> by preferencesDataStore(name = "providers")

class ProviderStore(context: Context) {
    private val list = JsonListStore(context.providersDataStore, "providers_json", ProviderConfig.serializer())

    val providersFlow: Flow<List<ProviderConfig>> = list.flow

    suspend fun snapshot(): List<ProviderConfig> = list.snapshot()

    suspend fun upsert(p: ProviderConfig) = list.edit { cur -> cur.upserted(p) { it.id == p.id } }

    suspend fun delete(id: String) = list.edit { cur -> cur.filterNot { it.id == id } }
}
