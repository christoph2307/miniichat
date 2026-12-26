package com.miniichat.util

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Text in the app's language for code without a Context: messages, generated notes, prompts.
 * Screens use string resources; both follow [AppLocale], which sets the default locale.
 */
fun tr(en: String, de: String): String = if (Locale.getDefault().language == "de") de else en

/**
 * The language chosen in Settings ("system", "en", "de", "zh"), for the whole process: activity,
 * notifications, alarms and services. Mirrored to SharedPreferences because it is needed before
 * the settings store can be read.
 */
object AppLocale {
    private const val PREFS = "locale_cache"
    private const val KEY = "language"

    /** The phone's own language, from before [apply] changed the default. */
    @Volatile private var system: Locale = Locale.getDefault()
    /** What the phone is set to, whatever language the app is shown in. */
    val phone: Locale get() = system

    private val _language = MutableStateFlow("system")
    val language: StateFlow<String> = _language.asStateFlow()

    fun localeFor(language: String): Locale? = when (language) {
        "zh" -> Locale.SIMPLIFIED_CHINESE
        "en" -> Locale.ENGLISH
        "de" -> Locale.GERMAN
        else -> null
    }

    /** True when the app speaks German with this language setting. */
    fun isGerman(language: String): Boolean = (localeFor(language) ?: system).language == "de"

    /** Process start: before any text is made. */
    fun init(base: Context) {
        system = Locale.getDefault()
        apply(base.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "system") ?: "system")
    }

    /** The phone's language changed while the app was running. */
    fun systemChanged(config: Configuration) {
        if (config.locales.size() > 0) system = config.locales[0]
        apply(_language.value)
    }

    fun set(context: Context, language: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, language).apply()
        apply(language)
    }

    private fun apply(language: String) {
        Locale.setDefault(localeFor(language) ?: system)
        _language.value = language
    }

    /** [base] with resources in the chosen language. */
    fun wrap(base: Context): Context {
        val locale = localeFor(_language.value) ?: return base
        return base.createConfigurationContext(Configuration(base.resources.configuration).apply { setLocale(locale) })
    }

    @Volatile private var cached: Pair<String, Resources>? = null

    /** Resources for the application context, which outlives a language change. */
    fun resources(base: Context, original: Resources): Resources {
        val lang = _language.value
        if (localeFor(lang) == null) return original
        val key = lang + original.configuration
        cached?.takeIf { it.first == key }?.let { return it.second }
        return wrap(base).resources.also { cached = key to it }
    }
}
