package com.nuvio.app.features.player

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GeminiSubtitleTranslationTest {
    private fun response(text: String) = buildJsonObject {
        put("candidates", JsonArray(listOf(buildJsonObject {
            put("content", buildJsonObject {
                put("parts", JsonArray(listOf(buildJsonObject { put("text", text) })))
            })
        })))
    }.toString()

    @Test fun translatedTextRetainsCueTimingWithoutSendingMediaMetadata() = runBlocking {
        val subtitles = translateSubtitleToArabic(listOf(SubtitleSyncCue(3210, 6500, "Hello"))) { payload ->
            check("3210" !in payload && "6500" !in payload)
            response("""[{"id":0,"text":"مرحبا"}]""")
        }
        assertEquals("1\n00:00:03,210 --> 00:00:06,500\nمرحبا\n\n", subtitles)
    }

    @Test fun resumeRequestsOnlyPendingCuesAndKeepsTheirOriginalTiming() = runBlocking {
        val cues = listOf(
            SubtitleSyncCue(1000, 2000, "Already translated"),
            SubtitleSyncCue(3000, 4000, "Pending dialogue"),
        )
        var savedLines = emptyList<String>()
        val srt = translateSubtitleToArabic(
            cues,
            completedLines = listOf("السطر الأول"),
            saveBatch = { lines, _ -> savedLines = lines },
        ) { payload ->
            check("Already translated" !in payload && "Pending dialogue" in payload)
            response("""[{"id":1,"text":"السطر الثاني"}]""")
        }
        assertEquals(listOf("السطر الأول", "السطر الثاني"), savedLines)
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\nالسطر الأول\n\n2\n00:00:03,000 --> 00:00:04,000\nالسطر الثاني\n\n", srt)
    }
    @Test fun refusesAResponseForAnotherCue() = runBlocking {
        assertFailsWith<IllegalArgumentException> {
            translateSubtitleToArabic(listOf(SubtitleSyncCue(10, 500, "Hello"))) {
                response("""[{"id":4,"text":"مرحبا"}]""")
            }
        }
        Unit
    }
}
