package com.miniichat.data

import com.miniichat.util.tr

/** Names and texts the app itself gives out. As long as the user has not changed them they follow the app language. */
object Defaults {
    /** English to German. */
    private val FOLDERS = listOf("Projects" to "Projekte", "Inbox" to "Eingang", "Experiments" to "Versuche")
    private val NEW_PROJECT = "New project" to "Neues Projekt"
    private val INBOX = "Inbox" to "Eingang"
    private val SYSTEM_PROMPT = "You are a helpful assistant." to "Du bist ein hilfreicher Assistent."

    private fun swap(text: String, pair: Pair<String, String>, german: Boolean): String =
        if (text == pair.first || text == pair.second) (if (german) pair.second else pair.first) else text

    val newProject: String get() = tr(NEW_PROJECT.first, NEW_PROJECT.second)
    val inbox: String get() = tr(INBOX.first, INBOX.second)

    fun systemPrompt(text: String, german: Boolean) = swap(text, SYSTEM_PROMPT, german)
    fun folder(name: String, german: Boolean) = FOLDERS.fold(name) { n, p -> swap(n, p, german) }

    /** The title of a project if it is still the one the app gave it, in the other language; else unchanged. */
    fun projectTitle(id: String, title: String, german: Boolean): String =
        if (id == com.miniichat.projects.INBOX_ID) swap(title, INBOX, german) else swap(title, NEW_PROJECT, german)

    /** Top-level wiki folders to rename when the app language becomes German (or stops being it): from to to. */
    fun folderRenames(german: Boolean): List<Pair<String, String>> =
        FOLDERS.map { (en, de) -> if (german) en to de else de to en }
}
