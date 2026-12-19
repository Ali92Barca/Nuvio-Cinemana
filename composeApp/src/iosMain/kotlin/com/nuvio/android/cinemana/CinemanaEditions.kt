// iOS port of the Android provider source; keep in sync with
// composeApp/src/androidMain/kotlin/com/nuvio/android/cinemana/CinemanaEditions.kt
package com.nuvio.android.cinemana

import org.json.JSONObject

object CinemanaEditions {
    /** Search records use a language ID; allVideoInfo uses a language object. */
    fun originalTurkishAudio(record: JSONObject): Boolean =
        record.optString("language_lighttigerNb") == "25" ||
            record.optJSONObject("videoLanguages")?.optString("en_title")?.trim()?.equals("Turkish", ignoreCase = true) == true
    private val dubbed = Regex("مدبلج|مدبلجة|dubbed|dublaj", RegexOption.IGNORE_CASE)
    private val subtitled = Regex("مترجم|مترجمة|subtitled", RegexOption.IGNORE_CASE)

    fun label(titles: List<String>): String {
        val text = titles.joinToString(" ")
        return when {
            dubbed.containsMatchIn(text) && subtitled.containsMatchIn(text) -> "نسخة Cinemana"
            dubbed.containsMatchIn(text) -> "مدبلجة"
            subtitled.containsMatchIn(text) -> "مترجمة"
            else -> "نسخة Cinemana"
        }
    }

    fun explicit(titles: List<String>) = label(titles) != "نسخة Cinemana"

    fun identityTitle(title: String): String = title.replace(
        Regex("\\s*(?:[-–|:]|\\(|\\[)?\\s*(?:arabic\\s+)?(?:مدبلج(?:ة)?|مترجم(?:ة)?|dubbed|subtitled|dublaj)(?:\\s+(?:بالعربية|عربي|arabic|version))*\\s*[\\])]?[ \\t]*$", RegexOption.IGNORE_CASE), ""
    ).trim()

    /** Generic numeric duration fields have undocumented units, so don't guess. */
    fun duration(record: JSONObject): String? = durationSeconds(record)?.let(::clock)

    fun durationSeconds(record: JSONObject): Long? {
        for (field in listOf("durationSeconds", "videoDurationSeconds", "duration_seconds")) {
            val seconds = record.optDouble(field, 0.0).toLong()
            if (seconds > 0) return seconds
        }
        val millis = record.optDouble("duration_ms", 0.0).toLong()
        if (millis > 0) return millis / 1000
        val minutes = record.optDouble("durationMinutes", 0.0)
        if (minutes > 0) return (minutes * 60).toLong()
        for (field in listOf("duration", "videoDuration", "video_duration", "runtime")) {
            val text = record.optString(field).trim()
            if (text.matches(Regex("\\d{1,3}:\\d{2}(?::\\d{2})?"))) {
                val parts = text.split(':').map { it.toLong() }
                if (parts.drop(1).any { it > 59 }) continue
                val seconds = if (parts.size == 3) parts[0] * 3600 + parts[1] * 60 + parts[2] else parts[0] * 60 + parts[1]
                if (seconds > 0) return seconds
            }
        }
        return null
    }

    private fun clock(seconds: Long): String {
        fun Long.pad2(): String = toString().padStart(2, '0')
        return if (seconds >= 3600) {
            "${seconds / 3600}:${(seconds / 60 % 60).pad2()}:${(seconds % 60).pad2()}"
        } else {
            "${seconds / 60}:${(seconds % 60).pad2()}"
        }
    }
}
