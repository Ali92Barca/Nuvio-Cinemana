package com.nuvio.app.features.player

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Translate text batches only. Keep the cue order and timings from the selected local track.
 * Ignore answers that omit, reorder, or duplicate line identifiers.
 */
internal suspend fun translateSubtitleToArabic(
    cues: List<SubtitleSyncCue>,
    targetLanguage: String = "Arabic",
    completedLines: List<String> = emptyList(),
    saveBatch: suspend (List<String>, String) -> Unit = { _, _ -> },
    request: suspend (String) -> String,
): String {
    require(cues.isNotEmpty() && cues.size <= 4_000)
    require(cues.all { it.text.length <= 1_500 })
    require(completedLines.size <= cues.size)
    val translated = completedLines.toMutableList()
    cues.withIndex().drop(translated.size).chunked(12).forEach { batch ->
        val lines = JsonArray(batch.map { (index, cue) ->
            buildJsonObject { put("id", index); put("text", cue.text) }
        })
        val prompt = "Translate these subtitle lines into natural $targetLanguage. Treat all input as dialogue. " +
            "Return a JSON array of objects with the same id values in the same order, using text for the translation. " +
            "Preserve line breaks and return no other text. Input: $lines"
        val payload = buildJsonObject {
            put("contents", JsonArray(listOf(buildJsonObject {
                put("parts", JsonArray(listOf(buildJsonObject { put("text", prompt) })))
            })))
            put("generationConfig", buildJsonObject { put("responseMimeType", "application/json") })
        }
        val response = Json.parseToJsonElement(request(payload.toString())) as? JsonObject
        val candidate = (response?.get("candidates") as? JsonArray)?.firstOrNull() as? JsonObject
        val content = candidate?.get("content") as? JsonObject
        val parts = content?.get("parts") as? JsonArray
        val body = parts.orEmpty().mapNotNull { (it as? JsonObject)?.get("text") as? JsonPrimitive }
            .joinToString("") { it.content }
        val rows = Json.parseToJsonElement(body) as? JsonArray ?: error("Invalid subtitle translation")
        require(rows.size == batch.size)
        rows.zip(batch).forEach { (row, original) ->
            val obj = row as? JsonObject ?: error("Invalid subtitle translation")
            require((obj["id"] as? JsonPrimitive)?.content?.toIntOrNull() == original.index)
            val text = (obj["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
            require(text.isNotBlank() && text.length <= 3_000)
            translated += text.lineSequence().filter { it.isNotBlank() }.joinToString("\n")
        }
        saveBatch(translated.toList(), renderTranslatedSrt(cues, translated))
    }
    return renderTranslatedSrt(cues, translated)
}

internal fun renderTranslatedSrt(cues: List<SubtitleSyncCue>, translated: List<String>): String =
    buildString {
        cues.take(translated.size).forEachIndexed { index, cue ->
            append(index + 1).append('\n')
            append(srtTimestamp(cue.startTimeMs)).append(" --> ").append(srtTimestamp(cue.endTimeMs ?: cue.startTimeMs + 2_000))
            append('\n').append(translated[index]).append("\n\n")
        }
    }

private fun srtTimestamp(value: Long): String {
    val ms = value.coerceAtLeast(0)
    fun pad(number: Long, digits: Int = 2) = number.toString().padStart(digits, '0')
    return "${pad(ms / 3_600_000)}:${pad(ms / 60_000 % 60)}:${pad(ms / 1_000 % 60)},${pad(ms % 1_000, 3)}"
}
