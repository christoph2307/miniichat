package com.miniichat.mcp.sync

import com.miniichat.mcp.McpKind

/** A place on the server a project can be linked to: a Kaneo project, an Outline collection or a page in one. */
data class RemoteSection(val id: String, val name: String, val depth: Int = 0)

enum class LinkMode {
    /** Kaneo: the project of the same name (or a new one). Outline: the collection from the server settings. */
    AUTO,
    /** Not synced; what is already on the server stays there. */
    OFF,
    FIXED
}

data class ProjectTarget(
    val mode: LinkMode = LinkMode.AUTO,
    /** Kaneo project or Outline collection. */
    val id: String = "",
    val name: String = "",
    /** Outline: the page the project goes under. */
    val pageId: String = "",
    val pageName: String = ""
)

/** Which project belongs to which section of a server, kept with the server's sync state. */
object ProjectLinks {
    fun get(kind: McpKind, state: SyncState, projectId: String): ProjectTarget {
        if (state.get("off:$projectId") != null) return ProjectTarget(LinkMode.OFF)
        val id = state.get(key(kind) + projectId) ?: return ProjectTarget()
        return ProjectTarget(LinkMode.FIXED, id, state.get("ln:$projectId").orEmpty(),
            state.get("op:$projectId").orEmpty(), state.get("opn:$projectId").orEmpty())
    }

    fun set(kind: McpKind, state: SyncState, projectId: String, t: ProjectTarget) {
        if (t.mode == LinkMode.OFF) { state.put("off:$projectId", "1"); return }   // the link is kept for later
        state.remove("off:$projectId")
        val old = state.get(key(kind) + projectId)
        // another Kaneo project: its tasks are other tasks. Without this, the old ones would count as deleted in Kaneo
        if (kind == McpKind.KANEO && old != null && old != t.id) forgetTasks(state, projectId)
        listOf(key(kind), "ln:", "op:", "opn:").forEach { state.remove(it + projectId) }
        if (t.mode != LinkMode.FIXED || t.id.isBlank()) return
        state.put(key(kind) + projectId, t.id)
        state.put("ln:$projectId", t.name)
        if (t.pageId.isNotBlank()) { state.put("op:$projectId", t.pageId); state.put("opn:$projectId", t.pageName) }
    }

    private fun forgetTasks(state: SyncState, projectId: String) {
        for (k in state.keys("ip:")) {
            if (state.get(k) != projectId) continue
            val item = k.removePrefix("ip:")
            state.get("i:$item")?.let { state.remove("t:$it") }
            listOf("i:", "h:", "s:", "ip:", "rf:").forEach { state.remove(it + item) }
        }
    }

    private fun key(kind: McpKind) = if (kind == McpKind.KANEO) "p:" else "oc:"
}
