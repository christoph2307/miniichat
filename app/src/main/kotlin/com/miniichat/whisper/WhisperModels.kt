package com.miniichat.whisper

import com.miniichat.util.tr

/** A downloadable ggml whisper model. */
data class WhisperModel(
    val id: String,              // file stem, e.g. "base-q8_0" → ggml-base-q8_0.bin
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

    /**
     * q8_0 first: whisper.cpp has fast ARM code (dot product / i8mm) for q8_0, but not for q5_0 and q5_1.
     * Those are smaller, yet take about three times as long.
     */
    val catalog: List<WhisperModel> get() = listOf(
        WhisperModel("large-v3-turbo-german-q8_0", "Large v3 Turbo · Deutsch (q8_0)", 834,
            note = tr("Recommended for German: digits, units, punctuation; about 3× faster than q5_0", "Empfohlen für Deutsch: Ziffern, Einheiten, Satzzeichen; etwa 3× schneller als q5_0"),
            customUrl = "$GERMAN_RELEASE/ggml-large-v3-turbo-german-q8_0.bin"),
        WhisperModel("large-v3-turbo-q8_0", "Large v3 Turbo (q8_0)", 834, note = tr("best quality/speed trade-off on flagship phones", "bestes Verhältnis von Qualität und Tempo auf Spitzengeräten")),
        WhisperModel("medium-german-q8_0", "Medium · Deutsch (q8_0)", 785,
            note = tr("≈1.5× faster than Large v3 Turbo, but less accurate: spells out numbers (\"vier Komma zwei\"), misheard words in tests", "≈1,5× schneller als Large v3 Turbo, aber ungenauer: schreibt Zahlen aus (\"vier Komma zwei\"), in Tests verhörte Wörter"),
            customUrl = "$GERMAN_RELEASE/ggml-medium-german-q8_0.bin"),
        WhisperModel("small-q8_0", "Small (q8_0)", 252, note = tr("for phones with little memory", "für Handys mit wenig Speicher")),
        WhisperModel("base-q8_0", "Base (q8_0)", 78, note = tr("fast, rough", "schnell, grob")),
        WhisperModel("tiny-q8_0", "Tiny (q8_0)", 42, note = tr("fastest, lowest accuracy", "am schnellsten, geringste Genauigkeit")),
        WhisperModel("large-v3-turbo-german-q5_0", "Large v3 Turbo · Deutsch (q5_0)", 547,
            note = tr("smaller file, but slow", "kleinere Datei, aber langsam"),
            customUrl = "$GERMAN_RELEASE/ggml-large-v3-turbo-german-q5_0.bin"),
        WhisperModel("large-v3-turbo-q5_0", "Large v3 Turbo (q5_0)", 547, note = tr("smaller file, but slow", "kleinere Datei, aber langsam")),
        WhisperModel("medium-german-q5_0", "Medium · Deutsch (q5_0)", 514, note = tr("smaller file, but slow", "kleinere Datei, aber langsam"),
            customUrl = "$GERMAN_RELEASE/ggml-medium-german-q5_0.bin"),
        WhisperModel("medium-q5_0", "Medium (q5_0)", 514, note = tr("smaller file, but slow", "kleinere Datei, aber langsam")),
        WhisperModel("medium-q8_0", "Medium (q8_0)", 785),
        WhisperModel("small-q5_1", "Small (q5_1)", 181, note = tr("smaller file, but slow", "kleinere Datei, aber langsam")),
        WhisperModel("base-q5_1", "Base (q5_1)", 57),
        WhisperModel("tiny-q5_1", "Tiny (q5_1)", 31),
        WhisperModel("large-v3-turbo-german", "Large v3 Turbo · Deutsch", 1620,
            note = tr("German fine-tune, unquantized", "Für Deutsch nachtrainiert, unquantisiert"),
            customUrl = "https://huggingface.co/cstr/whisper-large-v3-turbo-german-ggml/resolve/main/ggml-model.bin"),
        WhisperModel("large-v3-turbo", "Large v3 Turbo", 1620),
        WhisperModel("medium", "Medium", 1500),
        WhisperModel("small", "Small", 466),
        WhisperModel("small.en", "Small · English", 466, englishOnly = true),
        WhisperModel("base", "Base", 142),
        WhisperModel("base.en", "Base · English", 142, englishOnly = true),
        WhisperModel("tiny", "Tiny", 75),
        WhisperModel("tiny.en", "Tiny · English", 75, englishOnly = true),
    )

    /** The q8_0 version of a q5 model from the catalog: same model, much faster on ARMv8.2 and newer. */
    fun fasterVersion(fileName: String): WhisperModel? {
        val id = catalog.firstOrNull { it.fileName == fileName }?.id ?: return null
        val base = id.removeSuffix("-q5_0").removeSuffix("-q5_1")
        return if (base == id) null else byId("$base-q8_0")
    }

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
