package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.AddonSubtitle
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.StreamSubtitle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BatchDownloadLogicTest {
    private fun candidate(
        season: Int,
        episode: Int,
        watched: Boolean = false,
        downloaded: Boolean = false,
    ) = BatchEpisodeCandidate(season, episode, watched, downloaded)

    @Test fun selectionPresetsSkipDownloaded() {
        val episodes = listOf(
            candidate(1, 1, watched = true),
            candidate(1, 2),
            candidate(1, 3, downloaded = true),
            candidate(2, 1),
            candidate(2, 2, watched = true, downloaded = true),
        )
        assertEquals(setOf(0, 1, 3), batchSelection(episodes, BatchSelectionPreset.All))
        assertEquals(
            setOf(0, 1),
            batchSelection(episodes, BatchSelectionPreset.Season, season = 1),
        )
        assertEquals(
            setOf(1, 3),
            batchSelection(episodes, BatchSelectionPreset.UnwatchedOnly),
        )
        assertEquals(
            setOf(0, 1, 3),
            batchSelection(episodes, BatchSelectionPreset.NotDownloadedOnly),
        )
        assertEquals(
            setOf(1),
            batchSelection(episodes, BatchSelectionPreset.Range, season = 1, range = 2..3),
        )
    }

    @Test fun rangeParsing() {
        assertEquals(3..12, parseEpisodeRange("3-12"))
        assertEquals(3..12, parseEpisodeRange("12..3"))
        assertEquals(5..5, parseEpisodeRange("5"))
        assertNull(parseEpisodeRange(""))
        assertNull(parseEpisodeRange("a-b"))
        assertNull(parseEpisodeRange("0-3"))
    }

    private fun option(
        provider: String,
        addonId: String,
        quality: String,
        label: String = "$provider $quality",
        description: String? = null,
        subtitles: List<StreamSubtitle> = emptyList(),
    ) = DownloadSourceOption(
        providerName = provider,
        providerAddonId = addonId,
        qualityKey = quality,
        qualityLabel = quality,
        stream = StreamItem(
            name = label,
            description = description,
            url = "https://example.com/$addonId/$quality.mkv",
            addonName = provider,
            addonId = addonId,
            externalSubtitles = subtitles,
        ),
    )

    @Test fun sourceRankingExactThenSameProviderThenSameQuality() {
        val options = listOf(
            option("Other", "other", "1080p"),
            option("Cinemana", "org.nuvio.cinemana.builtin", "720p"),
            option("Cinemana", "org.nuvio.cinemana.builtin", "1080p"),
            option("Other", "other", "480p"),
        )
        val ranked = rankBatchSourceOptions(
            options,
            BatchSourcePattern(
                providerAddonId = "org.nuvio.cinemana.builtin",
                providerName = "Cinemana",
                qualityKey = "1080p",
                qualityHeight = 1080,
            ),
        )
        assertEquals(
            listOf("Cinemana 1080p", "Cinemana 720p", "Other 1080p", "Other 480p"),
            ranked.map { it.stream.streamLabel },
        )
    }

    @Test fun sourceRankingExcludesFailedAndAutoPrefersQuality() {
        val failed = option("Cinemana", "org.nuvio.cinemana.builtin", "1080p")
        val options = listOf(
            failed,
            option("Cinemana", "org.nuvio.cinemana.builtin", "720p"),
            option("Other", "other", "2160p"),
        )
        val ranked = rankBatchSourceOptions(
            options,
            BatchSourcePattern(
                providerAddonId = "org.nuvio.cinemana.builtin",
                qualityKey = "1080p",
                qualityHeight = 1080,
            ),
            excludedKeys = setOf(failed.batchSourceKey()),
        )
        assertEquals("Cinemana 720p", ranked.first().stream.streamLabel)

        val auto = rankBatchSourceOptions(
            options,
            BatchSourcePattern(preferredQualityHeight = 720),
        )
        assertEquals("Cinemana 720p", auto.first().stream.streamLabel)
    }

    @Test fun queueRunsExactlyOneInOrder() {
        val entries = listOf(
            BatchQueueEntry("c", DownloadStatus.Waiting, 30),
            BatchQueueEntry("a", DownloadStatus.Waiting, 10),
            BatchQueueEntry("b", DownloadStatus.Waiting, 20),
        )
        assertEquals("a", nextBatchQueueEntry(entries)?.id)
        assertEquals(2, batchQueuePosition(entries, "b"))
        val running = entries.map {
            if (it.id == "a") it.copy(status = DownloadStatus.Downloading) else it
        }
        assertNull(nextBatchQueueEntry(running))
        assertNull(batchQueuePosition(running, "a"))
    }

    @Test fun stallDecisionsRetryThenFallbackThenFail() {
        val start = 1_000_000L
        assertEquals(
            StallAction.None,
            stallAction(start + 10_000, start, downloadedBytes = 0, 0, 0),
        )
        assertEquals(
            StallAction.RetrySameSource,
            stallAction(start + DOWNLOAD_CONNECT_TIMEOUT_MS, start, 0, 0, 0),
        )
        assertEquals(
            StallAction.RetrySameSource,
            stallAction(start + DOWNLOAD_STALL_TIMEOUT_MS, start, 5_000, 1, 0),
        )
        assertEquals(
            StallAction.FallbackSource,
            stallAction(
                start + DOWNLOAD_STALL_TIMEOUT_MS,
                start,
                5_000,
                DOWNLOAD_MAX_STALL_RETRIES,
                0,
            ),
        )
        assertEquals(
            StallAction.FailEpisode,
            stallAction(
                start + DOWNLOAD_STALL_TIMEOUT_MS,
                start,
                5_000,
                DOWNLOAD_MAX_STALL_RETRIES,
                DOWNLOAD_MAX_FALLBACK_ATTEMPTS,
            ),
        )
    }

    @Test fun subtitleChoiceMatchesAddonAndLanguagePerEpisode() {
        fun sub(id: String, lang: String, addon: String) = AddonSubtitle(
            id = id,
            url = "https://example.com/$id.srt",
            language = lang,
            display = "$lang • $addon",
            addonName = addon,
            addonId = addon,
        )
        val choice = BatchSubtitleChoice(
            mode = BatchSubtitleMode.ExternalAddon,
            addonId = "opensubtitles",
            language = "ar",
        )
        val picked = pickBatchAddonSubtitle(
            listOf(sub("1", "ar", "other"), sub("2", "en", "opensubtitles"), sub("3", "ara", "opensubtitles")),
            choice,
        )
        assertEquals("3", picked?.id)
        // Same language from another add-on when the chosen one has none.
        assertEquals(
            "1",
            pickBatchAddonSubtitle(listOf(sub("1", "ar", "other")), choice)?.id,
        )
        assertNull(pickBatchAddonSubtitle(listOf(sub("1", "ar", "other")), BatchSubtitleChoice.NONE))
    }

    @Test fun arabicSubtitlePresenceAndDetailLines() {
        val withArabic = option(
            "Cinemana",
            "org.nuvio.cinemana.builtin",
            "1080p",
            description = "1080p WEB-DL",
            subtitles = listOf(StreamSubtitle("https://example.com/ar.srt", "ar", "Arabic")),
        )
        assertTrue(streamHasArabicSubtitle(withArabic.stream))
        val lines = downloadSourceDetailLines(withArabic)
        assertTrue(lines.any { it.contains("توجد ترجمة عربية") })

        val without = option("Other", "other", "720p", description = "720p HDTV")
        assertEquals(false, streamHasArabicSubtitle(without.stream))
    }

    @Test fun progressSegmentsAreBidiIsolated() {
        // LTR sizes/percent/speed inside Arabic progress text must stay in
        // order: wrapped in U+2066..U+2069 isolates.
        assertEquals("\u206658.0 MB / 1.2 GB\u2069", ltrIsolate("58.0 MB / 1.2 GB"))
        assertEquals("\u20664%\u2069", ltrIsolate("4%"))
    }

    @Test fun embeddedSubtitleInfoTextCases() {
        // Explicit favorite present in the chosen source.
        assertEquals(
            "تحتوي على ترجمة عربية مضمنة.",
            embeddedSubtitleInfoText(listOf("ar", "en"), "ar", null),
        )
        // No explicit favorite: every embedded language is listed.
        assertEquals(
            "تحتوي على ترجمة مضمنة: عربية، إنجليزية.",
            embeddedSubtitleInfoText(listOf("ar", "en"), null, null),
        )
        assertEquals(
            "تحتوي على ترجمة مضمنة: عربية، إنجليزية.",
            embeddedSubtitleInfoText(listOf("ara", "eng"), "device", "none"),
        )
        // Favorite absent but others exist.
        assertEquals(
            "لا توجد ترجمة مضمنة بلغتك المفضلة. المتوفر بالمصدر: إنجليزية.",
            embeddedSubtitleInfoText(listOf("en"), "ar", null),
        )
        // None embedded.
        assertEquals(
            "لا توجد ترجمة مضمنة بالمصدر المختار.",
            embeddedSubtitleInfoText(emptyList(), "ar", null),
        )
        assertEquals(
            "ترجمة عربية متوفرة من نفس المصدر.",
            embeddedSubtitleInfoText(emptyList(), "ar", null, sourceMatchedAvailable = true),
        )
        // Auto source not known yet.
        assertEquals(
            "الترجمة المضمنة تعتمد على مصدر كل حلقة اللي ينختار تلقائياً.",
            embeddedSubtitleInfoText(emptyList(), "ar", null, sourceKnown = false),
        )
    }

    @Test
    fun frontQueueSequenceGoesAheadOfEverything() {
        assertEquals(4L, frontQueueSequence(listOf(5L, 9L, 7L)))
        assertEquals(0L, frontQueueSequence(emptyList()))
    }

    @Test
    fun queueStateLabelNeverClaimsStartingWhileBlocked() {
        // Paused queue.
        assertTrue(
            batchQueueStateLabel(true, false, 5, 0, null, 0L, null, null)
                .contains("متوقفة"),
        )
        // Runner busy resolving (e.g. slow debrid): activity wins.
        assertEquals(
            "جارٍ تجهيز S01E31 من StremThru…",
            batchQueueStateLabel(
                false, false, 5, 0, null, 0L,
                "جارٍ تجهيز S01E31 من StremThru…", null,
            ),
        )
        // Retry backoff shows the wait and the reason.
        val backoff = batchQueueStateLabel(
            false, false, 5, 0, 90_000L, 0L, null, "المصدر غير متاح",
        )
        assertTrue(backoff.contains("إعادة محاولة"))
        assertTrue(backoff.contains("المصدر غير متاح"))
        // All waiting episodes user-paused.
        assertTrue(
            batchQueueStateLabel(false, false, 0, 3, null, 0L, null, null)
                .contains("متوقفة مؤقتاً"),
        )
        // Downloading: next starts automatically.
        assertTrue(
            batchQueueStateLabel(false, true, 4, 0, null, 0L, null, null)
                .contains("جارية"),
        )
    }
}
