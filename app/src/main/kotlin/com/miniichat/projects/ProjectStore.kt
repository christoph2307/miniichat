package com.miniichat.projects

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId

/**
 * File-backed projects, next to the wiki notes (git-friendly: one small file per item):
 *
 * ```
 * <wiki root>/projects/<projectId>/project.md       title, icon, description
 * <wiki root>/projects/<projectId>/items/<id>.md    one task / appointment / to-do
 * <wiki root>/projects/<projectId>/log.md           append-only history of every change
 * <wiki root>/notes/<projectId>.md                  generated hub page (see ProjectHub)
 * ```
 */
class ProjectStore(val root: File) {
    val projectsDir: File get() = File(root, "projects").apply { mkdirs() }
    private val mutex = Mutex()
    @Volatile private var loaded = false

    private val _projects = MutableStateFlow<List<Project>>(emptyList())
    val projects: StateFlow<List<Project>> = _projects.asStateFlow()
    private val _items = MutableStateFlow<List<ProjectItem>>(emptyList())
    val items: StateFlow<List<ProjectItem>> = _items.asStateFlow()

    private fun dir(pid: String) = File(projectsDir, pid)
    private fun itemsDir(pid: String) = File(dir(pid), "items")

    suspend fun load(force: Boolean = false) = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (loaded && !force) return@withLock
            val ps = mutableListOf<Project>()
            val its = mutableListOf<ProjectItem>()
            projectsDir.listFiles { f -> f.isDirectory }.orEmpty().forEach { d ->
                val pf = File(d, "project.md")
                val p = pf.takeIf { it.exists() }?.let { runCatching { ProjectFiles.parseProject(it.readText(), d.name) }.getOrNull() }
                    ?: return@forEach
                ps += p.copy(id = d.name)
                File(d, "items").listFiles { f -> f.isFile && f.name.endsWith(".md") }.orEmpty().forEach { f ->
                    runCatching { ProjectFiles.parseItem(f.readText(), f.nameWithoutExtension, d.name) }.getOrNull()
                        ?.let { its += it.copy(projectId = d.name) }
                }
            }
            _projects.value = ps.sortedByDescending { it.updated }
            _items.value = its
            loaded = true
        }
    }

    fun project(id: String): Project? = _projects.value.firstOrNull { it.id == id }
    fun itemsOf(pid: String): List<ProjectItem> = _items.value.filter { it.projectId == pid }
    fun item(id: String): ProjectItem? = _items.value.firstOrNull { it.id == id }

    suspend fun saveProject(p: Project): Project = withContext(Dispatchers.IO) {
        mutex.withLock {
            dir(p.id).mkdirs()
            writeAtomic(File(dir(p.id), "project.md"), ProjectFiles.writeProject(p))
            _projects.value = (listOf(p) + _projects.value.filter { it.id != p.id }).sortedByDescending { it.updated }
            p
        }
    }

    suspend fun deleteProject(pid: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            dir(pid).deleteRecursively()
            _projects.value = _projects.value.filter { it.id != pid }
            _items.value = _items.value.filter { it.projectId != pid }
        }
    }

    /**
     * Replace the items of [pid] with [newItems]: only changed files are written, removed ones deleted.
     * [log] lines are appended to the project's log.md.
     */
    suspend fun replaceItems(pid: String, newItems: List<ProjectItem>, log: List<String> = emptyList()) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val old = _items.value.filter { it.projectId == pid }.associateBy { it.id }
            val next = newItems.map { it.copy(projectId = pid) }.associateBy { it.id }
            val dir = itemsDir(pid).apply { mkdirs() }
            for ((id, it) in next) if (old[id] != it) writeAtomic(File(dir, "$id.md"), ProjectFiles.writeItem(it))
            for (id in old.keys - next.keys) File(dir, "$id.md").delete()
            _items.value = _items.value.filter { it.projectId != pid } + next.values
            if (log.isNotEmpty()) appendLogLocked(pid, log)
        }
    }

    /** Write one item (manual edit, notification action). */
    suspend fun saveItem(item: ProjectItem, log: String? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            writeAtomic(File(itemsDir(item.projectId).apply { mkdirs() }, "${item.id}.md"), ProjectFiles.writeItem(item))
            _items.value = _items.value.filterNot { it.projectId == item.projectId && it.id == item.id } + item
            if (log != null) appendLogLocked(item.projectId, listOf(log))
        }
    }

    suspend fun deleteItem(item: ProjectItem, log: String? = null) = withContext(Dispatchers.IO) {
        mutex.withLock {
            File(itemsDir(item.projectId), "${item.id}.md").delete()
            _items.value = _items.value.filterNot { it.projectId == item.projectId && it.id == item.id }
            if (log != null) appendLogLocked(item.projectId, listOf(log))
        }
    }

    suspend fun appendLog(pid: String, lines: List<String>) = withContext(Dispatchers.IO) {
        mutex.withLock { appendLogLocked(pid, lines) }
    }

    private fun appendLogLocked(pid: String, lines: List<String>) {
        val f = File(dir(pid).apply { mkdirs() }, "log.md")
        val stamp = Instant.now().atZone(ZoneId.systemDefault()).toLocalDateTime().withNano(0).toString().replace('T', ' ')
        if (!f.exists()) f.writeText("# Log\n\n")
        f.appendText(lines.joinToString("") { "- $stamp $it\n" })
    }

    fun logText(pid: String): String = File(dir(pid), "log.md").takeIf { it.exists() }?.readText().orEmpty()

    private fun writeAtomic(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) { target.delete(); tmp.renameTo(target) }
    }

    companion object {
        private val instances = HashMap<String, ProjectStore>()
        /** One store per wiki root and process (the UI and the reminder receiver share it). */
        @Synchronized fun get(root: File): ProjectStore = instances.getOrPut(root.absolutePath) { ProjectStore(root) }
    }
}
