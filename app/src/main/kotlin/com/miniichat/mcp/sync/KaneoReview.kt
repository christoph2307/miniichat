package com.miniichat.mcp.sync

import com.miniichat.projects.Project
import com.miniichat.projects.ProjectItem

/** Which way a difference goes. */
enum class Dir { FROM_KANEO, TO_KANEO }

enum class DiffKind {
    NEW, CHANGED, DONE, REOPENED, DELETED, NEW_PROJECT,
    /** Gone on both sides: only the link is forgotten (not shown). */
    FORGET
}

enum class Field { TITLE, DUE, STATUS, LOCATION, LIST, NOTES }

data class FieldChange(val field: Field, val old: String, val new: String)

/** What to do with one phone change. */
enum class Choice {
    /** Leave it on the phone; it is listed again at the next sync. */
    SKIP,
    /** Write it to Kaneo (create, update or delete the task). */
    PUSH,
    /** Throw it away and take Kaneo's version. */
    DISCARD
}

/**
 * One difference between the phone and Kaneo.
 * FROM_KANEO differences are always taken over (Kaneo wins); TO_KANEO ones only when chosen.
 */
data class TaskDiff(
    /** Stable key for the choice: "out:<itemId>", "in:<taskId>", "proj:<projectId>". */
    val key: String,
    val projectId: String,
    val dir: Dir,
    val kind: DiffKind,
    val title: String,
    /** For NEW: the task's fields; otherwise old → new. */
    val changes: List<FieldChange> = emptyList(),
    /** FROM_KANEO: the phone had changed (or deleted) this task too; Kaneo's version replaces it. */
    val overridesPhone: Boolean = false,
    /** TO_KANEO: the project has to be created in Kaneo first (key of that difference). */
    val needsProject: String? = null,
    /** The phone's item as it is now. */
    val item: ProjectItem? = null,
    /** The item as Kaneo has it (applied for FROM_KANEO and for a discarded phone change). */
    val result: ProjectItem? = null,
    val taskId: String? = null,
    val remote: KaneoSync.RemoteTask? = null
) {
    /** Worth showing: real changes, not just "remember the same state". */
    val visible: Boolean get() = kind != DiffKind.FORGET && (kind != DiffKind.CHANGED || changes.isNotEmpty() || overridesPhone)
    /** A phone change that can only be pushed or skipped (projects cannot be discarded). */
    val discardable: Boolean get() = dir == Dir.TO_KANEO && kind != DiffKind.NEW_PROJECT
}

data class ProjectLink(
    val project: Project,
    val kaneoId: String?,
    val cols: KaneoSync.Columns?,
    /** Not linked before: found in Kaneo by its name (linked when the review is applied). */
    val foundByName: Boolean,
    /** Its name in Kaneo, "" when not known. */
    val kaneoName: String = ""
)

/** The result of comparing the phone with Kaneo; nothing has been changed yet. */
data class KaneoReview(
    val links: List<ProjectLink>,
    val diffs: List<TaskDiff>,
    val errors: List<String> = emptyList(),
    val at: Long = System.currentTimeMillis()
) {
    val incoming: List<TaskDiff> get() = diffs.filter { it.dir == Dir.FROM_KANEO }
    val outgoing: List<TaskDiff> get() = diffs.filter { it.dir == Dir.TO_KANEO }
    val isEmpty: Boolean get() = diffs.none { it.visible }

    /** The choices for [KaneoSync.apply]: a project missing in Kaneo is created exactly when one of its tasks is sent. */
    fun complete(choices: Map<String, Choice>): Map<String, Choice> {
        val needed = outgoing.filter { choices[it.key] == Choice.PUSH }.mapNotNull { it.needsProject }.toSet()
        return choices + outgoing.filter { it.kind == DiffKind.NEW_PROJECT }
            .associate { it.key to if (it.key in needed) Choice.PUSH else Choice.SKIP }
    }
}
