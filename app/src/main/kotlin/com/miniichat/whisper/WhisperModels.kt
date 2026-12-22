package com.miniichat.whisper

import com.miniichat.util.tr

/** A downloadable ggml whisper model. */
data class WhisperModel(
    val id: String,              // file stem, e.g. "base-q5_1" → ggml-base-q5_1.bin
    val label: String,
    val sizeMb: Int,
    val englishOnly: Boolean = false,
    val note: String = "",
    /** Download URL if the file isn't in the ggerganov/whisper.cpp repo. */
    val customUrl: String? = null
) {
    val fileName: String get() = "ggml-$id.bin"
    val url: String get() = customUrl ?: "$HF_BASE/$fileName"

    companion object {
        const val HF_BASE = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main"
    }
}

object WhisperModels {
    /** Built by .github/workflows/german-model.yml in this repository (release "whisper-models"). */
    const val GERMAN_RELEASE = "https://github.com/christoph2307/miniichat/releases/download/whisper-models"

    val catalog: List<WhisperModel> get() = listOf(
        WhisperModel("large-v3-turbo-german-q5_0", tr("Large v3 Turbo · Deutsch (quantized)", "Large v3 Turbo · Deutsch (quantisiert)"), 547,
            note = tr("Recommended for German: digits, units, punctuation; use with fast mode for short clips", "Empfohlen für Deutsch: Ziffern, Einheiten, Satzzeichen; für kurze Clips mit Schnellmodus"),
            customUrl = "$GERMAN_RELEASE/ggml-large-v3-turbo-german-q5_0.bin"),
        WhisperModel("medium-german-q5_0", tr("Medium · Deutsch (quantized)", "Medium · Deutsch (quantisiert)"), 539,
            note = tr("≈1.5× faster than Large v3 Turbo, but less accurate: spells out numbers (\"vier Komma zwei\"), misheard words in tests", "≈1,5× schneller als Large v3 Turbo, aber ungenauer: schreibt Zahlen aus (\"vier Komma zwei\"), in Tests verhörte Wörter"),
            customUrl = "$GERMAN_RELEASE/ggml-medium-german-q5_0.bin"),
        WhisperModel("medium-german-q8_0", "Medium · Deutsch (q8_0)", 823,
            note = tr("German Medium fine-tune, higher precision (same caveats as q5_0)", "Für Deutsch nachtrainiertes Medium, höhere Präzision (gleiche Einschränkungen wie q5_0)"),
            customUrl = "$GERMAN_RELEASE/ggml-medium-german-q8_0.bin"),
        WhisperModel("large-v3-turbo-german-q8_0", "Large v3 Turbo · Deutsch (q8_0)", 834,
            note = tr("German fine-tune, higher precision — slower than q5_0 on the CPU", "Für Deutsch nachtrainiert, höhere Präzision, auf der CPU langsamer als q5_0"),
            customUrl = "$GERMAN_RELEASE/ggml-large-v3-turbo-german-q8_0.bin"),
        WhisperModel("large-v3-turbo-german", "Large v3 Turbo · Deutsch", 1620,
            note = tr("German fine-tune, unquantized — most accurate, slow", "Für Deutsch nachtrainiert, unquantisiert: am genauesten, langsam"),
            customUrl = "https://huggingface.co/cstr/whisper-large-v3-turbo-german-ggml/resolve/main/ggml-model.bin"),
        WhisperModel("tiny-q5_1", tr("Tiny (quantized)", "Tiny (quantisiert)"), 31, note = tr("fastest, lowest accuracy", "am schnellsten, geringste Genauigkeit")),
        WhisperModel("tiny", "Tiny", 75),
        WhisperModel("tiny.en", "Tiny · English", 75, englishOnly = true),
        WhisperModel("base-q5_1", tr("Base (quantized)", "Base (quantisiert)"), 57, note = tr("good default for phones", "gute Standardwahl für Handys")),
        WhisperModel("base", "Base", 142),
        WhisperModel("base.en", "Base · English", 142, englishOnly = true),
        WhisperModel("small-q5_1", tr("Small (quantized)", "Small (quantisiert)"), 181, note = tr("recommended for German/technical speech", "empfohlen für Deutsch und Fachsprache")),
        WhisperModel("small", "Small", 466),
        WhisperModel("small.en", "Small · English", 466, englishOnly = true),
        WhisperModel("medium-q5_0", tr("Medium (quantized)", "Medium (quantisiert)"), 514, note = tr("slow on phones, high accuracy", "langsam auf Handys, hohe Genauigkeit")),
        WhisperModel("large-v3-turbo-q5_0", tr("Large v3 Turbo (quantized)", "Large v3 Turbo (quantisiert)"), 547, note = tr("best quality/speed trade-off on flagship phones", "bestes Verhältnis von Qualität und Tempo auf Spitzengeräten")),
        WhisperModel("large-v3-turbo-q8_0", "Large v3 Turbo (q8_0)", 834, note = tr("higher precision, slower than q5_0", "höhere Präzision, langsamer als q5_0")),
        WhisperModel("medium", "Medium", 1500),
        WhisperModel("large-v3-turbo", "Large v3 Turbo", 1620),
    )

    fun byId(id: String): WhisperModel? = catalog.firstOrNull { it.id == id }

    /** Languages offered in the picker (whisper code to display name). */
    val languages: List<Pair<String, String>> get() = listOf(
        "auto" to tr("Auto-detect", "Automatisch erkennen"),
        "de" to "Deutsch",
        "en" to "English",
        "fr" to "Français",
        "es" to "Español",
        "it" to "Italiano",
        "nl" to "Nederlands",
        "pl" to "Polski",
        "pt" to "Português",
        "cs" to "Čeština",
        "sv" to "Svenska",
        "da" to "Dansk",
        "fi" to "Suomi",
        "ru" to "Русский",
        "uk" to "Українська",
        "tr" to "Türkçe",
        "zh" to "中文",
        "ja" to "日本語",
        "ko" to "한국어",
    )
}
