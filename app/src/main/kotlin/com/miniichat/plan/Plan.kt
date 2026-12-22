package com.miniichat.plan

import com.miniichat.util.tr
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.time.DayOfWeek
import java.time.LocalDate

/** How a planned task relates to what already exists (local items or Kaneo tasks). */
@Serializable
enum class MatchKind { NEW, SAME, ENHANCE }

/** Nothing leaves the phone or changes the project before the user has reviewed a task. */
@Serializable
enum class Review { PENDING, ACCEPTED, REJECTED }

@Serializable
data class PlanTask(
    val key: String,
    val title: String,
    val description: String = "",
    /** Key of the parent task (Kaneo "subtask" relation). */
    val parent: String? = null,
    val estimateHours: Double? = null,
    /** Keys of tasks that must be finished first (Kaneo "blocks" relation). */
    val dependsOn: List<String> = emptyList(),
    /** yyyy-MM-dd, only when a source names a deadline. */
    val due: String? = null,
    /** Kaneo priority: no-priority, low, medium, high, urgent. */
    val priority: String = "no-priority",
    val match: MatchKind = MatchKind.NEW,
    /** "L:<itemId>" (task in the app) or "K:<kaneoTaskId>" (task only in Kaneo). */
    val existingRef: String? = null,
    /** For [MatchKind.ENHANCE]: only the information the existing task lacks. */
    val enhancement: String = "",
    /** Where the task comes from, e.g. "Mail: Angebot Pumpe". */
    val sources: List<String> = emptyList(),
    val review: Review = Review.PENDING,
    /** Set when applied to the project / pushed to Kaneo. */
    val itemId: String? = null,
    val kaneoTaskId: String? = null
)

@Serializable
data class Plan(
    val projectId: String,
    val created: Long,
    val summary: String = "",
    val tasks: List<PlanTask>,
    /** yyyy-MM-dd; with estimates this gives start and due dates. Null = no schedule. */
    val startDate: String? = null,
    val hoursPerDay: Double = 6.0,
    val sourcesUsed: List<String> = emptyList(),
    val warnings: List<String> = emptyList()
) {
    val accepted: List<PlanTask> get() = tasks.filter { it.review == Review.ACCEPTED }
    val pending: Int get() = tasks.count { it.review == Review.PENDING }
}

/** A task that exists already and that the model may match against. */
data class ExistingTask(val ref: String, val title: String, val description: String, val done: Boolean, val where: String)

// ───────────────────────── parsing ─────────────────────────

object PlanParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    val PRIORITIES = listOf("no-priority", "low", "medium", "high", "urgent")

    /** The first JSON object in a model answer (```json fences, prose around it). */
    fun extractJson(text: String): JsonObject? {
        val fenced = Regex("```(?:json)?\\s*(\\{[\\s\\S]*?\\})\\s*```").findAll(text).map { it.groupValues[1] }.toList()
        val candidates = fenced + listOfNotNull(
            text.indexOf('{').takeIf { it >= 0 }?.let { s -> text.lastIndexOf('}').takeIf { it > s }?.let { text.substring(s, it + 1) } }
        )
        for (c in candidates) {
            val o = runCatching { json.parseToJsonElement(c) as? JsonObject }.getOrNull()
            if (o != null) return o
        }
        return null
    }

    private fun JsonObject.s(vararg keys: String): String? = keys.firstNotNullOfOrNull { k ->
        (this[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun JsonElement?.strings(): List<String> = when (this) {
        is JsonArray -> mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() } }
        is JsonPrimitive -> contentOrNull?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        else -> emptyList()
    }

    /**
     * Parse and repair the model's plan: unique keys, known parents and dependencies only,
     * no cycles, valid matches against [existing]. Problems that were fixed are listed in warnings.
     */
    fun parse(text: String, projectId: String, existing: List<ExistingTask>, now: Long): Plan? {
        val root = extractJson(text) ?: return null
        val arr = (root["tasks"] as? JsonArray) ?: return null
        val warnings = mutableListOf<String>()
        val refs = existing.associateBy { it.ref }
        val raw = mutableListOf<PlanTask>()
        val keys = mutableSetOf<String>()
        for ((i, e) in arr.withIndex()) {
            val o = e as? JsonObject ?: continue
            val title = o.s("title", "name")?.take(300) ?: continue
            var key = o.s("key", "id") ?: "T${i + 1}"
            if (key in keys) { var n = 2; while ("$key-$n" in keys) n++; key = "$key-$n" }
            keys += key
            var match = when (o.s("match", "status")?.lowercase()) {
                "same", "exists", "existing", "duplicate" -> MatchKind.SAME
                "enhance", "extend", "update" -> MatchKind.ENHANCE
                else -> MatchKind.NEW
            }
            var ref = o.s("existing", "existingRef", "existingId")
            if (match != MatchKind.NEW && (ref == null || ref !in refs)) {
                if (ref != null) warnings += tr("\"$title\": unknown existing task $ref, treated as new", "„$title“: unbekannte vorhandene Aufgabe $ref, als neu behandelt")
                match = MatchKind.NEW; ref = null
            }
            if (match == MatchKind.NEW) ref = null
            raw += PlanTask(
                key = key, title = title,
                description = o.s("description", "details").orEmpty().take(4000),
                parent = o.s("parent", "parentKey"),
                estimateHours = (o["estimateHours"] ?: o["hours"] ?: o["estimate"])?.let { (it as? JsonPrimitive)?.doubleOrNull }
                    ?.takeIf { it > 0 && it <= 5000 },
                dependsOn = (o["dependsOn"] ?: o["blockedBy"] ?: o["after"]).strings(),
                due = o.s("due", "dueDate")?.take(10)?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess },
                priority = o.s("priority")?.lowercase()?.let { p -> PRIORITIES.firstOrNull { it == p } ?: if (p == "none") "no-priority" else null } ?: "no-priority",
                match = match,
                existingRef = ref,
                enhancement = if (match == MatchKind.ENHANCE) o.s("enhancement", "addition").orEmpty().take(4000) else "",
                sources = o["sources"].strings().take(6)
            )
        }
        if (raw.isEmpty()) return null
        val repaired = repair(raw, warnings)
        return Plan(projectId = projectId, created = now, summary = root.s("summary").orEmpty().take(2000), tasks = repaired, warnings = warnings)
    }

    /** Drop unknown/self/cyclic parents and dependencies. */
    fun repair(tasks: List<PlanTask>, warnings: MutableList<String> = mutableListOf()): List<PlanTask> {
        val keys = tasks.map { it.key }.toSet()
        val parent = HashMap<String, String?>()
        for (t in tasks) {
            var p = t.parent?.takeIf { it in keys && it != t.key }
            if (p != null) {
                // walk up: a cycle through the parents drops this link
                var cur: String? = p
                var steps = 0
                while (cur != null && steps++ < tasks.size) {
                    if (cur == t.key) { warnings += tr("\"${t.title}\": circular parent removed", "„${t.title}“: kreisförmige Zuordnung entfernt"); p = null; break }
                    val c = cur
                    cur = if (parent.containsKey(c)) parent[c] else tasks.firstOrNull { it.key == c }?.parent?.takeIf { it in keys && it != c }
                }
            }
            parent[t.key] = p
        }
        fun ancestors(k: String): Set<String> {
            val out = LinkedHashSet<String>(); var c = parent[k]
            while (c != null && out.add(c)) c = parent[c]
            return out
        }
        // dependencies: known keys, not self, not an own ancestor or descendant, no cycles
        val deps = LinkedHashMap<String, MutableList<String>>()
        tasks.forEach { deps[it.key] = mutableListOf() }
        fun reaches(from: String, to: String): Boolean {
            val seen = HashSet<String>(); val stack = ArrayDeque(listOf(from))
            while (stack.isNotEmpty()) {
                val c = stack.removeLast()
                if (c == to) return true
                if (seen.add(c)) deps[c]?.let { stack.addAll(it) }
            }
            return false
        }
        for (t in tasks) {
            val anc = ancestors(t.key)
            for (d in t.dependsOn.distinct()) {
                if (d !in keys || d == t.key || d in anc || t.key in ancestors(d)) continue
                if (reaches(d, t.key)) { warnings += tr("\"${t.title}\": circular dependency on $d removed", "„${t.title}“: kreisförmige Abhängigkeit von $d entfernt"); continue }
                deps[t.key]!!.add(d)
            }
        }
        return tasks.map { it.copy(parent = parent[it.key], dependsOn = deps[it.key]!!.toList()) }
    }
}

// ───────────────────────── critical path ─────────────────────────

data class Slot(val es: Double, val ef: Double, val ls: Double, val lf: Double, val estimated: Boolean) {
    val slack: Double get() = ls - es
    val critical: Boolean get() = slack < 1e-6
}

object CriticalPath {
    /**
     * Critical path method over the leaf tasks (tasks without children). A dependency on a parent
     * means "all its subtasks"; a parent's own dependencies apply to all its subtasks. Parents get
     * the span of their subtasks. Tasks without an estimate count [defaultHours].
     */
    fun compute(tasks: List<PlanTask>, defaultHours: Double = 1.0): Map<String, Slot> {
        if (tasks.isEmpty()) return emptyMap()
        val byKey = tasks.associateBy { it.key }
        val children = tasks.filter { it.parent != null && it.parent in byKey }.groupBy { it.parent!! }
        fun leaves(k: String): List<String> = children[k]?.flatMap { leaves(it.key) } ?: listOf(k)
        fun chain(k: String): List<PlanTask> { // the task and its ancestors
            val out = mutableListOf<PlanTask>(); var c = byKey[k]; val seen = HashSet<String>()
            while (c != null && seen.add(c.key)) { out += c; c = c.parent?.let { byKey[it] } }
            return out
        }
        val leafKeys = tasks.map { it.key }.filter { children[it].isNullOrEmpty() }
        val dur = leafKeys.associateWith { byKey[it]!!.estimateHours ?: defaultHours }
        val preds = leafKeys.associateWith { k ->
            chain(k).flatMap { it.dependsOn }.flatMap { d -> if (d in byKey) leaves(d) else emptyList() }.filter { it != k }.toSet()
        }
        val succs = HashMap<String, MutableSet<String>>()
        preds.forEach { (k, ps) -> ps.forEach { succs.getOrPut(it) { mutableSetOf() }.add(k) } }

        // Kahn; whatever is left in a cycle is appended in input order
        val indeg = preds.mapValues { it.value.size }.toMutableMap()
        val queue = ArrayDeque(leafKeys.filter { indeg[it] == 0 })
        val order = mutableListOf<String>()
        while (queue.isNotEmpty()) {
            val k = queue.removeFirst(); order += k
            succs[k]?.forEach { s -> indeg[s] = indeg[s]!! - 1; if (indeg[s] == 0) queue += s }
        }
        leafKeys.filter { it !in order }.forEach { order += it }

        val es = HashMap<String, Double>(); val ef = HashMap<String, Double>()
        for (k in order) {
            val s = preds[k]!!.mapNotNull { ef[it] }.maxOrNull() ?: 0.0
            es[k] = s; ef[k] = s + dur[k]!!
        }
        val end = ef.values.maxOrNull() ?: 0.0
        val ls = HashMap<String, Double>(); val lf = HashMap<String, Double>()
        for (k in order.asReversed()) {
            val f = succs[k]?.mapNotNull { ls[it] }?.minOrNull() ?: end
            lf[k] = f; ls[k] = f - dur[k]!!
        }
        val out = HashMap<String, Slot>()
        leafKeys.forEach { k -> out[k] = Slot(es[k]!!, ef[k]!!, ls[k]!!, lf[k]!!, byKey[k]!!.estimateHours != null) }
        // parents: span of their leaves; critical when one of them is
        for (t in tasks) if (!children[t.key].isNullOrEmpty()) {
            val ls2 = leaves(t.key).mapNotNull { out[it] }
            if (ls2.isEmpty()) continue
            val minSlack = ls2.minOf { it.slack }
            val e = ls2.minOf { it.es }
            out[t.key] = Slot(e, ls2.maxOf { it.ef }, e + minSlack, ls2.maxOf { it.lf }, ls2.all { it.estimated })
        }
        return out
    }

    /** Leaf tasks on the critical path, in order. */
    fun criticalChain(tasks: List<PlanTask>, slots: Map<String, Slot>): List<String> {
        val parents = tasks.mapNotNull { it.parent }.toSet()
        return tasks.filter { it.key !in parents && slots[it.key]?.critical == true }
            .sortedWith(compareBy({ slots[it.key]!!.es }, { slots[it.key]!!.ef })).map { it.key }
    }

    fun totalHours(slots: Map<String, Slot>): Double = slots.values.maxOfOrNull { it.ef } ?: 0.0
}

// ───────────────────────── calendar ─────────────────────────

object Schedule {
    fun isWorkday(d: LocalDate) = d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY

    /** The working day [n] working days after [start] (start itself moves to the next workday). */
    fun addWorkdays(start: LocalDate, n: Int): LocalDate {
        var d = start
        while (!isWorkday(d)) d = d.plusDays(1)
        var left = n
        while (left > 0) { d = d.plusDays(1); if (isWorkday(d)) left-- }
        return d
    }

    /** Start and end day of a slot with [hoursPerDay] working hours per day. */
    fun dates(slot: Slot, start: LocalDate, hoursPerDay: Double): Pair<LocalDate, LocalDate> {
        val h = hoursPerDay.coerceAtLeast(0.5)
        val s = addWorkdays(start, (slot.es / h + 1e-9).toInt())
        val endIdx = maxOf(0, kotlin.math.ceil(slot.ef / h - 1e-9).toInt() - 1)
        val e = addWorkdays(start, endIdx)
        return s to (if (e.isBefore(s)) s else e)
    }

    /** Due dates: an explicit deadline wins, else the scheduled end (when a start date is set). */
    fun due(task: PlanTask, slot: Slot?, plan: Plan): LocalDate? {
        task.due?.let { return runCatching { LocalDate.parse(it) }.getOrNull() }
        val start = plan.startDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        return slot?.let { dates(it, start, plan.hoursPerDay).second }
    }

    fun start(task: PlanTask, slot: Slot?, plan: Plan): LocalDate? {
        val start = plan.startDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        return slot?.let { dates(it, start, plan.hoursPerDay).first }
    }
}

// ───────────────────────── prompt ─────────────────────────

/** One block of project information for the model ("Mail: …", "Kaneo tasks", "Outline: …", "Chat: …"). */
data class PlanSource(val label: String, val text: String)

object PlanPrompt {
    val SYSTEM: String get() = tr(ENGLISH, GERMAN)

    private const val ENGLISH = """You are a project planner. You get everything known about one project from several sources (project summary, notes, downloaded emails and attachments, chats, Outline documents) and the list of tasks that already exist (in the app or in Kaneo).
Produce a to-do plan for the project.

Rules:
- Tasks must be concrete, actionable work items. Use the language of the sources for titles and descriptions.
- Structure: top-level tasks with subtasks. A subtask names its parent with "parent" (the parent's key). Keep at most two levels.
- Dependencies: "dependsOn" lists keys of tasks that must be FINISHED before this one can start (Kaneo knows only "blocks" / "blocked by"). Only add real dependencies; no cycles.
- Existing tasks: before you create a task, check whether an existing task already covers it, even when it is worded differently.
  - It is covered and nothing is missing → "match": "same", "existing": its ref. Include it so the plan is complete (it may have subtasks and dependencies).
  - It is covered but the sources add information (deadline, scope, contact, numbers, decisions) → "match": "enhance", "existing": its ref, "enhancement": only the new information, short.
  - Otherwise → "match": "new".
  - Do not repeat finished existing tasks as new work.
- "estimateHours": your estimate of the working hours, only when the sources give enough to judge; else null.
- "due": yyyy-MM-dd only when a source states or clearly implies a deadline; else null.
- "priority": one of no-priority, low, medium, high, urgent.
- "sources": short labels of the sources the task is based on, as given in the headings (e.g. "Mail: Angebot Pumpe").
- Do not invent work that no source supports, except obvious preparation or follow-up steps.

Answer with ONE JSON object only, no prose:
{"summary": "two or three sentences: goal, state, next milestone",
 "tasks": [{"key": "T1", "title": "...", "description": "...", "parent": null, "dependsOn": [], "estimateHours": 4, "due": null, "priority": "medium", "match": "new", "existing": null, "enhancement": "", "sources": ["..."]}]}"""

    private const val GERMAN = """Du bist Projektplaner. Du bekommst alles, was über ein Projekt bekannt ist, aus mehreren Quellen (Projektzusammenfassung, Notizen, heruntergeladene E-Mails und Anhänge, Chats, Outline-Dokumente) und die Liste der Aufgaben, die es schon gibt (in der App oder in Kaneo).
Erstelle einen Aufgabenplan für das Projekt.

Regeln:
- Aufgaben sind konkrete, umsetzbare Arbeitsschritte. Schreibe alle Titel, Beschreibungen, Ergänzungen und die Zusammenfassung auf Deutsch, auch wenn eine Quelle in einer anderen Sprache ist; Eigennamen und Fachbegriffe bleiben, wie sie sind.
- Aufbau: Hauptaufgaben mit Unteraufgaben. Eine Unteraufgabe nennt ihre Hauptaufgabe mit "parent" (deren key). Höchstens zwei Ebenen.
- Abhängigkeiten: "dependsOn" nennt die keys der Aufgaben, die FERTIG sein müssen, bevor diese beginnen kann (Kaneo kennt nur „blockiert“ / „blockiert durch“). Nur echte Abhängigkeiten; keine Kreise.
- Vorhandene Aufgaben: Prüfe vor jeder neuen Aufgabe, ob eine vorhandene sie schon abdeckt, auch bei anderer Formulierung oder in einer anderen Sprache.
  - Abgedeckt und nichts fehlt → "match": "same", "existing": deren ref. Nimm sie auf, damit der Plan vollständig ist (sie darf Unteraufgaben und Abhängigkeiten haben).
  - Abgedeckt, aber die Quellen ergänzen etwas (Frist, Umfang, Kontakt, Zahlen, Entscheidungen) → "match": "enhance", "existing": deren ref, "enhancement": nur das Neue, kurz.
  - Sonst → "match": "new".
  - Wiederhole erledigte Aufgaben nicht als neue Arbeit.
- "estimateHours": deine Schätzung der Arbeitsstunden, nur wenn die Quellen dafür reichen; sonst null.
- "due": yyyy-MM-dd nur, wenn eine Quelle eine Frist nennt oder klar erkennen lässt; sonst null.
- "priority": eins von no-priority, low, medium, high, urgent.
- "sources": kurze Bezeichnungen der Quellen, auf denen die Aufgabe beruht, wie in den Überschriften (z. B. "Mail: Angebot Pumpe").
- Erfinde keine Arbeit, die keine Quelle stützt, außer naheliegender Vor- und Nacharbeit.

Antworte nur mit EINEM JSON-Objekt, ohne weiteren Text (Feldnamen und Schlüsselwörter bleiben englisch):
{"summary": "zwei oder drei Sätze: Ziel, Stand, nächster Meilenstein",
 "tasks": [{"key": "T1", "title": "...", "description": "...", "parent": null, "dependsOn": [], "estimateHours": 4, "due": null, "priority": "medium", "match": "new", "existing": null, "enhancement": "", "sources": ["..."]}]}"""

    /** User message: sources trimmed to [budget] characters (later sources are cut first, in order). */
    fun build(projectTitle: String, description: String, today: LocalDate, sources: List<PlanSource>,
              existing: List<ExistingTask>, budget: Int = 60_000): String = buildString {
        append(tr("Project: ", "Projekt: ")).append(projectTitle).append('\n')
        append(tr("Today: ", "Heute: ")).append(today).append(" (").append(tr(today.dayOfWeek.name.lowercase(), today.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.GERMAN))).append(")\n\n")
        if (description.isNotBlank()) append(tr("## Project summary\n", "## Projektzusammenfassung\n")).append(description.trim().take(4000)).append("\n\n")
        append(tr("## Existing tasks\n", "## Vorhandene Aufgaben\n"))
        if (existing.isEmpty()) append(tr("(none)\n", "(keine)\n"))
        existing.take(300).forEach { e ->
            append("- ref ").append(e.ref).append(" [").append(e.where).append(if (e.done) tr(", done", ", erledigt") else tr(", open", ", offen")).append("] ")
                .append(e.title.take(200))
            val d = e.description.trim().replace(Regex("\\s+"), " ")
            if (d.isNotEmpty()) append(" — ").append(d.take(240))
            append('\n')
        }
        append('\n')
        var left = budget - length
        for (s in sources) {
            if (left < 400) { append(tr("## (further sources omitted: ", "## (weitere Quellen weggelassen: ")).append(s.label).append(" …)\n"); break }
            val body = s.text.trim()
            val cut = if (body.length > left - 200) body.take(maxOf(0, left - 200)) + "\n[…]" else body
            append("## ").append(s.label).append('\n').append(cut).append("\n\n")
            left = budget - length
        }
        append(tr("Create the plan now as JSON.", "Erstelle jetzt den Plan als JSON."))
    }
}
