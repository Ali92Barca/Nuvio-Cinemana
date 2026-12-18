package com.nuvio.app.features.player

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class SubtitleSourceOrderingTest {

    private val cinemana = addonSubtitle(
        id = "cinemana-ar",
        addonId = CINEMANA_SUBTITLE_ADDON_ID,
        addonName = "Cinemana",
    )
    private val cee = addonSubtitle(
        id = "cee-ar",
        addonId = CEE_SUBTITLE_ADDON_ID,
        addonName = "Cee",
    )
    private val external = addonSubtitle(
        id = "aiostreams-ar",
        addonId = "com.example.aiostreams",
        addonName = "AIOStreams",
    )
    private val externalSecond = addonSubtitle(
        id = "opensubtitles-ar",
        addonId = "org.example.opensubtitles",
        addonName = "OpenSubtitles",
    )

    @Test
    fun displayOrderAlwaysPinsCinemanaThenCeeBeforeExternal() {
        val shuffled = listOf(external, cee, externalSecond, cinemana)

        assertEquals(
            listOf(cinemana, cee, external, externalSecond),
            orderAddonSubtitlesForDisplay(shuffled),
        )
        // Already-ordered and bundled-only lists stay untouched.
        assertEquals(
            listOf(cinemana, cee),
            orderAddonSubtitlesForDisplay(listOf(cinemana, cee)),
        )
        assertEquals(
            listOf(external, externalSecond),
            orderAddonSubtitlesForDisplay(listOf(external, externalSecond)),
        )
    }

    @Test
    fun displayOrderRecognizesBundledSubtitlesByNameWhenAddonIdMissing() {
        val unnamedCinemana = cinemana.copy(addonId = null)
        val unnamedCee = cee.copy(addonId = null)

        assertEquals(
            listOf(unnamedCinemana, unnamedCee, external),
            orderAddonSubtitlesForDisplay(listOf(external, unnamedCee, unnamedCinemana)),
        )
    }

    @Test
    fun cinemanaSourceAutoSelectsCinemanaSubtitle() {
        val choice = resolveAutoSubtitleChoice(
            embeddedTracks = emptyList(),
            addonSubtitles = orderAddonSubtitlesForDisplay(listOf(external, cee, cinemana)),
            sourceProviderAddonId = "addon:$CINEMANA_SUBTITLE_ADDON_ID:cinemana:42",
            targets = listOf("ar"),
            forcedOnly = false,
            selectedAudioTrack = null,
        )

        assertEquals(AutoSubtitleChoice.Addon(cinemana), choice)
    }

    @Test
    fun ceeSourceAutoSelectsCeeSubtitle() {
        val choice = resolveAutoSubtitleChoice(
            embeddedTracks = emptyList(),
            addonSubtitles = orderAddonSubtitlesForDisplay(listOf(external, cee, cinemana)),
            sourceProviderAddonId = "addon:$CEE_SUBTITLE_ADDON_ID:cee:42",
            targets = listOf("ar"),
            forcedOnly = false,
            selectedAudioTrack = null,
        )

        assertEquals(AutoSubtitleChoice.Addon(cee), choice)
    }

    @Test
    fun externalSourceWithEmbeddedTrackAutoSelectsEmbedded() {
        val embeddedFrench = SubtitleTrack(
            index = 0,
            id = "embedded-fr",
            label = "French",
            language = "fra",
        )
        val embeddedArabic = SubtitleTrack(
            index = 1,
            id = "embedded-ar",
            label = "Arabic",
            language = "ara",
        )

        val choice = resolveAutoSubtitleChoice(
            embeddedTracks = listOf(embeddedFrench, embeddedArabic),
            addonSubtitles = orderAddonSubtitlesForDisplay(listOf(external, cee, cinemana)),
            sourceProviderAddonId = "addon:com.example.aiostreams:tt123",
            targets = listOf("ar"),
            forcedOnly = false,
            selectedAudioTrack = null,
        )

        assertEquals(AutoSubtitleChoice.Embedded(1), choice)
    }

    @Test
    fun externalSourceWithoutEmbeddedAutoSelectsExternalBeforePinnedBundled() {
        val choice = resolveAutoSubtitleChoice(
            embeddedTracks = emptyList(),
            // Display order pins Cinemana/CEE first; selection must not follow it.
            addonSubtitles = orderAddonSubtitlesForDisplay(listOf(external, cee, cinemana)),
            sourceProviderAddonId = "addon:com.example.aiostreams:tt123",
            targets = listOf("ar"),
            forcedOnly = false,
            selectedAudioTrack = null,
        )

        assertEquals(AutoSubtitleChoice.Addon(external), choice)
    }

    @Test
    fun preferredLanguageOrderAppliesWithinTier() {
        val externalEnglish = external.copy(id = "external-en", url = "https://subs.example/external-en.srt", language = "en")
        val cinemanaEnglish = cinemana.copy(id = "cinemana-en", url = "https://subs.example/cinemana-en.srt", language = "en")

        // External tier dominates for an external source, and inside the tier
        // the primary target (ar) beats the secondary (en) even when the
        // secondary subtitle is listed first.
        val choice = selectAutoAddonSubtitle(
            subtitles = listOf(cinemana, externalEnglish, external, cinemanaEnglish),
            sourceProviderAddonId = "com.example.aiostreams",
            targets = listOf("ar", "en"),
            forcedOnly = false,
            selectedAudioTrack = null,
        )

        assertEquals(external, choice)
    }

    @Test
    fun bundledSubtitleIsLastResortForExternalSourceWithoutExternalMatch() {
        val externalEnglish = external.copy(id = "external-en", url = "https://subs.example/external-en.srt", language = "en")

        val choice = selectAutoAddonSubtitle(
            subtitles = listOf(externalEnglish, cee, cinemana),
            sourceProviderAddonId = "com.example.aiostreams",
            targets = listOf("ar"),
            forcedOnly = false,
            selectedAudioTrack = null,
        )

        assertEquals(cinemana, choice)
    }

    @Test
    fun primaryLanguageTierBeatsSecondaryAcrossEmbeddedAndExternal() {
        // Arabic primary, English secondary: Arabic embedded, Arabic
        // external, English embedded, English external — in that order.
        val embeddedEnglish = SubtitleTrack(index = 0, id = "embedded-en", label = "English", language = "eng")
        val embeddedArabic = SubtitleTrack(index = 1, id = "embedded-ar", label = "Arabic", language = "ara")
        val externalArabic = external
        val externalEnglish = external.copy(
            id = "external-en", url = "https://subs.example/external-en.srt", language = "en",
        )
        val targets = listOf("ar", "en")
        val source = "addon:com.example.aiostreams:tt123"

        // Arabic embedded wins over everything.
        assertEquals(
            AutoSubtitleChoice.Embedded(1),
            resolveAutoSubtitleChoice(
                listOf(embeddedEnglish, embeddedArabic),
                listOf(externalEnglish, externalArabic),
                source, targets, forcedOnly = false, selectedAudioTrack = null,
            ),
        )
        // No Arabic embedded: Arabic external beats English embedded.
        assertEquals(
            AutoSubtitleChoice.Addon(externalArabic),
            resolveAutoSubtitleChoice(
                listOf(embeddedEnglish),
                listOf(externalEnglish, externalArabic),
                source, targets, forcedOnly = false, selectedAudioTrack = null,
            ),
        )
        // No Arabic at all: English embedded beats English external.
        assertEquals(
            AutoSubtitleChoice.Embedded(0),
            resolveAutoSubtitleChoice(
                listOf(embeddedEnglish),
                listOf(externalEnglish),
                source, targets, forcedOnly = false, selectedAudioTrack = null,
            ),
        )
        // Only English external remains.
        assertEquals(
            AutoSubtitleChoice.Addon(externalEnglish),
            resolveAutoSubtitleChoice(
                emptyList(),
                listOf(externalEnglish),
                source, targets, forcedOnly = false, selectedAudioTrack = null,
            ),
        )
    }

    @Test
    fun bundledSourceMatchCompetesInsidePrimaryTierButLastResortAfterLanguageTiers() {
        val embeddedEnglish = SubtitleTrack(index = 0, id = "embedded-en", label = "English", language = "eng")
        val externalEnglish = external.copy(
            id = "external-en", url = "https://subs.example/external-en.srt", language = "en",
        )
        val targets = listOf("ar", "en")

        // Cinemana source: bundled Arabic (source match, primary tier) beats
        // English embedded/external.
        assertEquals(
            AutoSubtitleChoice.Addon(cinemana),
            resolveAutoSubtitleChoice(
                listOf(embeddedEnglish),
                listOf(externalEnglish, cinemana),
                CINEMANA_SUBTITLE_ADDON_ID, targets,
                forcedOnly = false, selectedAudioTrack = null,
            ),
        )
        // External source: bundled Arabic is only a last resort after the
        // language tiers, so English embedded wins first...
        assertEquals(
            AutoSubtitleChoice.Embedded(0),
            resolveAutoSubtitleChoice(
                listOf(embeddedEnglish),
                listOf(cinemana),
                "com.example.aiostreams", targets,
                forcedOnly = false, selectedAudioTrack = null,
            ),
        )
        // ...and English external wins over bundled Arabic too.
        assertEquals(
            AutoSubtitleChoice.Addon(externalEnglish),
            resolveAutoSubtitleChoice(
                emptyList(),
                listOf(cinemana, externalEnglish),
                "com.example.aiostreams", targets,
                forcedOnly = false, selectedAudioTrack = null,
            ),
        )
        // With nothing else matching, bundled Arabic is the last resort.
        assertEquals(
            AutoSubtitleChoice.Addon(cinemana),
            resolveAutoSubtitleChoice(
                emptyList(),
                listOf(cee, cinemana),
                "com.example.aiostreams", targets,
                forcedOnly = false, selectedAudioTrack = null,
            ),
        )
    }

    @Test
    fun noMatchingSubtitleSelectsNothing() {
        val choice = resolveAutoSubtitleChoice(
            embeddedTracks = emptyList(),
            addonSubtitles = listOf(external.copy(id = "external-fr", url = "https://subs.example/external-fr.srt", language = "fr")),
            sourceProviderAddonId = null,
            targets = listOf("ar"),
            forcedOnly = false,
            selectedAudioTrack = null,
        )

        assertIs<AutoSubtitleChoice.None>(choice)
        assertNull(
            selectAutoAddonSubtitle(
                subtitles = listOf(cinemana),
                sourceProviderAddonId = CINEMANA_SUBTITLE_ADDON_ID,
                targets = emptyList(),
                forcedOnly = false,
                selectedAudioTrack = null,
            ),
        )
    }

    @Test
    fun sourceMatchedBundledSubtitleAutoSelectsWithoutPreferredLanguage() {
        val all = listOf(external, cinemana, cee)
        // Preferred subtitle = None (no targets): CEE source still picks CEE,
        // Cinemana source still picks Cinemana.
        assertEquals(cee, sourceMatchedBundledSubtitle(all, CEE_SUBTITLE_ADDON_ID, emptyList()))
        assertEquals(
            cinemana,
            sourceMatchedBundledSubtitle(all, "addon:$CINEMANA_SUBTITLE_ADDON_ID:x:1", emptyList()),
        )
        // Language tiers preserved inside the source match.
        val ceeEnglish = cee.copy(id = "cee-en", url = "https://subs.example/cee-en.srt", language = "en")
        assertEquals(
            ceeEnglish,
            sourceMatchedBundledSubtitle(listOf(cee, ceeEnglish), CEE_SUBTITLE_ADDON_ID, listOf("en", "ar")),
        )
        assertEquals(
            cee,
            sourceMatchedBundledSubtitle(listOf(ceeEnglish, cee), CEE_SUBTITLE_ADDON_ID, listOf("ar", "en")),
        )
        // Preferred language the bundled subtitle does not carry: still picks it.
        assertEquals(cee, sourceMatchedBundledSubtitle(all, CEE_SUBTITLE_ADDON_ID, listOf("fr")))
        // External source never force-picks a bundled subtitle this way.
        assertNull(sourceMatchedBundledSubtitle(all, "com.example.aiostreams", listOf("ar")))
        assertNull(sourceMatchedBundledSubtitle(all, null, listOf("ar")))
    }

    @Test
    fun bundledSourceTargetsFallBackWhenPreferredIsNone() {
        assertEquals(listOf("ar"), bundledSourceSubtitleTargets(listOf("ar"), listOf("en")))
        assertEquals(
            listOf("ar", "en"),
            bundledSourceSubtitleTargets(emptyList(), listOf("ar")),
        )
    }

    private fun addonSubtitle(
        id: String,
        addonId: String,
        addonName: String,
        language: String = "ar",
    ): AddonSubtitle = AddonSubtitle(
        id = id,
        url = "https://subs.example/$id.srt",
        language = language,
        display = "$language - $addonName",
        addonName = addonName,
        addonId = addonId,
    )
}
