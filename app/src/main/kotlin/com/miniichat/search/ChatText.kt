package com.miniichat.search

import com.miniichat.data.Conversation
import com.miniichat.data.Message
import com.miniichat.projects.ProjectActions

/** What can be found of a chat: its messages and the transcripts of its recordings. */
object ChatText {
    /** Transcripts that were not taken over into the message already. */
    private fun transcripts(m: Message): List<String> = m.attachments.filter { it.type == "audio" }
        .mapNotNull { it.transcript?.trim() }.filter { it.isNotEmpty() && !m.content.contains(it.take(60)) }

    fun of(c: Conversation): String = c.messages.flatMap { m ->
        listOf(if (m.role == "user") m.content else ProjectActions.stripForDisplay(m.content)).filter { it.isNotBlank() }
            .map { if (m.role == "user") "User: $it" else it } + transcripts(m).map { "Recording: $it" }
    }.joinToString("\n\n")

    fun version(c: Conversation): String = c.messages.fold(7) { h, m ->
        transcripts(m).fold(h * 31 + m.content.hashCode()) { k, t -> k * 31 + t.hashCode() }
    }.toString()
}
