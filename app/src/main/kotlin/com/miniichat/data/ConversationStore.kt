package com.miniichat.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow

private val Context.conversationsDataStore: DataStore<Preferences> by preferencesDataStore(name = "conversations")

class ConversationStore(context: Context) {
    private val list = JsonListStore(context.conversationsDataStore, "conversations_json", Conversation.serializer())

    val conversationsFlow: Flow<List<Conversation>> = list.flow

    suspend fun snapshot(): List<Conversation> = list.snapshot()

    /** null if some chats can't be read (see [JsonListStore.completeSnapshot]). */
    suspend fun completeSnapshot(): List<Conversation>? = list.completeSnapshot()

    suspend fun upsert(conv: Conversation) = list.edit { cur ->
        (listOf(conv) + cur.filter { it.id != conv.id }).sortedByDescending { it.updatedAt }
    }

    suspend fun delete(id: String) = list.edit { cur -> cur.filterNot { it.id == id } }

    suspend fun update(id: String, transform: (Conversation) -> Conversation) = updateAll { if (it.id == id) transform(it) else it }

    suspend fun updateAll(transform: (Conversation) -> Conversation) = list.edit { cur ->
        val next = cur.map(transform)
        if (next.indices.all { next[it] === cur[it] }) cur else next
    }

    suspend fun rename(id: String, newTitle: String) =
        update(id) { it.copy(title = newTitle, updatedAt = System.currentTimeMillis()) }
}
