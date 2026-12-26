package com.miniichat.llm

import com.miniichat.util.tr

/** A downloadable GGUF chat model for on-device generation. */
data class LocalModel(
    val fileName: String,
    val label: String,
    val sizeMb: Int,
    val url: String,
    /** RAM the phone should have for this model to run comfortably. */
    val minRamGb: Int,
    val note: String = ""
)

object LocalModels {
    private const val HF = "https://huggingface.co"

    val catalog: List<LocalModel> get() = listOf(
        LocalModel("qwen2.5-1.5b-instruct-q4_k_m.gguf", "Qwen 2.5 · 1.5B", 1120,
            "$HF/Qwen/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/qwen2.5-1.5b-instruct-q4_k_m.gguf", 4,
            tr("Good default: fast, follows templates, decent German", "Gute Standardwahl: schnell, hält sich an Vorlagen, ordentliches Deutsch")),
        LocalModel("gemma-3-1b-it-Q4_K_M.gguf", "Gemma 3 · 1B", 806,
            "$HF/unsloth/gemma-3-1b-it-GGUF/resolve/main/gemma-3-1b-it-Q4_K_M.gguf", 4,
            tr("Small and multilingual; good for the 'organise dictation' step", "Klein und mehrsprachig; gut für den Schritt „Diktat ordnen“")),
        LocalModel("qwen2.5-0.5b-instruct-q4_k_m.gguf", "Qwen 2.5 · 0.5B", 491,
            "$HF/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/qwen2.5-0.5b-instruct-q4_k_m.gguf", 3,
            tr("Fastest; only for simple clean-up, too weak for full documents", "Am schnellsten; nur für einfaches Aufräumen, zu schwach für ganze Dokumente")),
        LocalModel("Llama-3.2-3B-Instruct-Q4_K_M.gguf", "Llama 3.2 · 3B", 2020,
            "$HF/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_K_M.gguf", 6,
            tr("Better documents, slower", "Bessere Dokumente, langsamer")),
        LocalModel("qwen2.5-3b-instruct-q4_k_m.gguf", "Qwen 2.5 · 3B", 2100,
            "$HF/Qwen/Qwen2.5-3B-Instruct-GGUF/resolve/main/qwen2.5-3b-instruct-q4_k_m.gguf", 6,
            tr("Better documents and tables, slower", "Bessere Dokumente und Tabellen, langsamer")),
        LocalModel("gemma-3-4b-it-Q4_K_M.gguf", "Gemma 3 · 4B", 2490,
            "$HF/unsloth/gemma-3-4b-it-GGUF/resolve/main/gemma-3-4b-it-Q4_K_M.gguf", 8,
            tr("Best German quality of the list; flagship phones (8 GB+ RAM)", "Bestes Deutsch der Liste; Spitzengeräte (ab 8 GB RAM)")),
        LocalModel("Qwen3-4B-Instruct-2507-Q4_K_M.gguf", "Qwen 3 · 4B Instruct", 2500,
            "$HF/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q4_K_M.gguf", 8,
            tr("Strong instruction following; flagship phones (8 GB+ RAM)", "Befolgt Anweisungen sehr gut; Spitzengeräte (ab 8 GB RAM)")),
    )

    fun byFile(name: String): LocalModel? = catalog.firstOrNull { it.fileName == name }

    /** Short name for chips / pickers. */
    fun label(fileName: String): String = if (fileName == SystemModel.ID) SystemModel.LABEL else byFile(fileName)?.label ?: fileName.removeSuffix(".gguf")
}
