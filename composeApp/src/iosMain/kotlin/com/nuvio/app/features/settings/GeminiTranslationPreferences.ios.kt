package com.nuvio.app.features.settings

import kotlinx.cinterop.ExperimentalForeignApi
import org.json.JSONObject
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSHomeDirectory
import platform.Foundation.NSLock
import platform.Foundation.NSString
import platform.Foundation.NSTimeZone
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.timeZoneWithName
import platform.Foundation.writeToFile

// iOS counterpart of the Android GeminiTranslationPreferences: same language
// list, same daily request budget semantics (Gemini quota resets on the
// America/Los_Angeles day), stored in NSUserDefaults instead of
// SharedPreferences. Keys keep the Android names so behaviour stays obvious.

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

internal class GeminiTranslationPreferences {
    private val defaults = NSUserDefaults.standardUserDefaults

    var language: GeminiTranslationLanguage
        get() = geminiTranslationLanguages.firstOrNull {
            it.code == defaults.stringForKey("gemini_translation_language")
        } ?: geminiTranslationLanguages.first()
        set(value) {
            defaults.setObject(value.code, forKey = "gemini_translation_language")
        }

    var limit: Int
        get() = defaults.integerForKey("gemini_translation_daily_limit")
            .toInt().takeIf { it > 0 } ?: 500
        set(value) {
            defaults.setInteger(value.coerceAtLeast(1).toLong(), forKey = "gemini_translation_daily_limit")
        }

    fun used(): Int {
        lock.lock()
        try {
            return usedOn(day())
        } finally {
            lock.unlock()
        }
    }

    fun reserve(): Boolean {
        lock.lock()
        try {
            val today = day()
            val used = usedOn(today)
            if (used >= limit) return false
            defaults.setInteger(today, forKey = "gemini_translation_day")
            defaults.setInteger((used + 1).toLong(), forKey = "gemini_translation_used")
            return true
        } finally {
            lock.unlock()
        }
    }

    private fun usedOn(day: Long): Int =
        if (defaults.integerForKey("gemini_translation_day") == day) {
            defaults.integerForKey("gemini_translation_used").toInt()
        } else {
            0
        }

    /** Los Angeles calendar-day number; only equality with the stored day matters. */
    private fun day(): Long {
        val now = NSDate()
        val zone = NSTimeZone.timeZoneWithName("America/Los_Angeles")
        val offsetSeconds = zone?.secondsFromGMTForDate(now) ?: 0L
        return ((now.timeIntervalSince1970.toLong() + offsetSeconds) / 86_400L)
    }

    private companion object {
        val lock = NSLock()
    }
}

/**
 * Saved Gemini translation files, mirroring Android's
 * filesDir/gemini-subtitles/<profileId> layout under Application Support.
 * The player writes the SRT + `.progress.json` checkpoint here; settings
 * lists and deletes them.
 */
@OptIn(ExperimentalForeignApi::class)
internal object GeminiTranslationFiles {
    fun directory(profileId: Int): String =
        NSHomeDirectory().trimEnd('/') +
            "/Library/Application Support/gemini-subtitles/$profileId"

    fun ensureDirectory(profileId: Int): String {
        val dir = directory(profileId)
        NSFileManager.defaultManager.createDirectoryAtPath(dir, true, null, null)
        return dir
    }

    fun exists(path: String): Boolean =
        NSFileManager.defaultManager.fileExistsAtPath(path)

    fun fileSize(path: String): Long {
        val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, null)
        return when (val value = attrs?.get("NSFileSize")) {
            is Long -> value
            is Number -> value.toLong()
            else -> 0L
        }
    }

    fun modifiedAtEpochMs(path: String): Long {
        val attrs = NSFileManager.defaultManager.attributesOfItemAtPath(path, null)
        val date = attrs?.get("NSFileModificationDate") as? NSDate ?: return 0L
        return (date.timeIntervalSince1970 * 1_000.0).toLong()
    }

    fun readText(path: String): String? =
        NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)

    /** Atomic write (NSString writes via a temp file when atomically=true). */
    fun writeText(path: String, text: String) {
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty()) {
            NSFileManager.defaultManager.createDirectoryAtPath(parent, true, null, null)
        }
        check(NSString.create(string = text).writeToFile(path, true, NSUTF8StringEncoding, null)) {
            "تعذّر حفظ ملف ترجمة Gemini"
        }
    }

    fun listNames(profileId: Int): List<String> =
        NSFileManager.defaultManager.contentsOfDirectoryAtPath(directory(profileId), null)
            ?.mapNotNull { it as? String }
            .orEmpty()

    fun delete(path: String) {
        NSFileManager.defaultManager.removeItemAtPath(path, null)
    }
}

internal data class GeminiSavedTranslation(
    val title: String,
    val complete: Boolean,
    val percent: Int,
    val files: List<String>,
    val modifiedAt: Long,
)

/** Saved Gemini translations for the profile, with completion state. */
internal fun loadGeminiSavedTranslations(profileId: Int): List<GeminiSavedTranslation> {
    val dir = GeminiTranslationFiles.directory(profileId)
    val names = GeminiTranslationFiles.listNames(profileId)
    val fromProgress = names
        .filter { it.endsWith(".srt.progress.json") }
        .mapNotNull { name ->
            runCatching {
                val progressPath = "$dir/$name"
                val data = JSONObject(
                    GeminiTranslationFiles.readText(progressPath) ?: return@runCatching null,
                )
                val complete = data.optBoolean("complete")
                val lines = data.optJSONArray("lines")?.length() ?: 0
                val total = data.optJSONArray("cues")?.length()?.takeIf { it > 0 } ?: lines
                val percent = when {
                    complete -> 100
                    total > 0 -> (lines * 100 / total).coerceIn(0, 99)
                    else -> 0
                }
                val display = data.optString("display").ifBlank { "ترجمة Gemini" }
                val language = data.optString("language")
                GeminiSavedTranslation(
                    title = listOf(display, language)
                        .filter(String::isNotBlank).joinToString(" · "),
                    complete = complete,
                    percent = percent,
                    files = listOf(progressPath, progressPath.removeSuffix(".progress.json")),
                    modifiedAt = GeminiTranslationFiles.modifiedAtEpochMs(progressPath),
                )
            }.getOrNull()
        }
    val covered = fromProgress.flatMap { it.files }
        .map { it.substringAfterLast('/') }.toSet()
    val orphans = names
        .filter { it.endsWith(".srt") && it !in covered }
        .map { name ->
            val path = "$dir/$name"
            GeminiSavedTranslation(
                title = "ترجمة Gemini محفوظة",
                complete = true,
                percent = 100,
                files = listOf(path),
                modifiedAt = GeminiTranslationFiles.modifiedAtEpochMs(path),
            )
        }
    return (fromProgress + orphans).sortedByDescending { it.modifiedAt }
}
