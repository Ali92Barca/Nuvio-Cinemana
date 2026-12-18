package com.nuvio.app.features.settings

import android.content.Context
import java.util.Calendar
import java.util.TimeZone

internal data class GeminiTranslationLanguage(val code: String, val label: String, val prompt: String)

internal val geminiTranslationLanguages = listOf(
    GeminiTranslationLanguage("ar", "العربية", "Arabic"),
    GeminiTranslationLanguage("en", "English", "English"),
    GeminiTranslationLanguage("tr", "Türkçe", "Turkish"),
    GeminiTranslationLanguage("fa", "فارسی", "Persian"),
    GeminiTranslationLanguage("es", "Español", "Spanish"),
    GeminiTranslationLanguage("fr", "Français", "French"),
    GeminiTranslationLanguage("de", "Deutsch", "German"),
    GeminiTranslationLanguage("it", "Italiano", "Italian"),
    GeminiTranslationLanguage("ku", "کوردی", "Kurdish"),
)

internal class GeminiTranslationPreferences(context: Context) {
    private val storage = context.applicationContext.getSharedPreferences("gemini_translation", Context.MODE_PRIVATE)

    var language: GeminiTranslationLanguage
        get() = geminiTranslationLanguages.firstOrNull { it.code == storage.getString("language", "ar") }
            ?: geminiTranslationLanguages.first()
        set(value) { storage.edit().putString("language", value.code).apply() }

    var limit: Int
        get() = storage.getInt("daily_limit", 500).coerceAtLeast(1)
        set(value) { storage.edit().putInt("daily_limit", value.coerceAtLeast(1)).apply() }

    fun used(): Int = synchronized(lock) { usedOn(day()) }

    fun reserve(): Boolean = synchronized(lock) {
        val today = day()
        val used = usedOn(today)
        if (used >= limit) return@synchronized false
        storage.edit().putInt("day", today).putInt("used", used + 1).commit()
    }

    private fun usedOn(day: Int): Int =
        if (storage.getInt("day", 0) == day) storage.getInt("used", 0) else 0

    private fun day(): Int = Calendar.getInstance(TimeZone.getTimeZone("America/Los_Angeles")).let {
        it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR)
    }

    private companion object { val lock = Any() }
}