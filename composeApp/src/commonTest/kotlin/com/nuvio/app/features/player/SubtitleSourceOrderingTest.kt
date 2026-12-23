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

    @Test
    fun classifySubtitleSourceRecognizesBundledIptvAndExternal() {
        // Bundled ids win, in instance-id form too.
        assertEquals(
            SubtitleSourceKind.CINEMANA,
            classifySubtitleSource("addon:$CINEMANA_SUBTITLE_ADDON_ID:https://example.test/manifest.json"),
        )
        assertEquals(SubtitleSourceKind.CEE, classifySubtitleSource(CEE_SUBTITLE_ADDON_ID))
        // Even with a native-looking video id, a bundled source stays bundled.
        assertEquals(
            SubtitleSourceKind.CEE,
            classifySubtitleSource(CEE_SUBTITLE_ADDON_ID, videoId = "xt_s_1:1:1"),
        )

        // IPTV by manifest id (instance form), by name, by manifest id
        // prefixes, and by native video/parent id.
        assertEquals(
            SubtitleSourceKind.IPTV,
            classifySubtitleSource("addon:org.betterstream.iptv:https://example.test/manifest.json"),
        )
        assertEquals(
            SubtitleSourceKind.IPTV,
            classifySubtitleSource("addon:com.ghostvod.addon:https://example.test/manifest.json"),
        )
        assertEquals(
            SubtitleSourceKind.IPTV,
            classifySubtitleSource("addon:com.example.iptv:https://x", providerName = "Better Stream"),
        )
        assertEquals(
            SubtitleSourceKind.IPTV,
            classifySubtitleSource("addon:com.example.iptv:https://x", providerName = "GhostVod"),
        )
        assertEquals(
            SubtitleSourceKind.IPTV,
            classifySubtitleSource(
                "addon:com.example.iptv:https://x",
                manifestIdPrefixes = listOf("xt_s_", "xt_m_"),
            ),
        )
        assertEquals(
            SubtitleSourceKind.IPTV,
            classifySubtitleSource(
                "addon:com.example.iptv:https://x",
                manifestIdPrefixes = listOf("ghostvod_series_"),
            ),
        )
        assertEquals(
            SubtitleSourceKind.IPTV,
            classifySubtitleSource(null, videoId = "xt_s_27735:1:2"),
        )
        assertEquals(
            SubtitleSourceKind.IPTV,
            classifySubtitleSource(null, parentMetaId = "ghostvod_series_27735_0"),
        )

        // Ordinary external add-ons and unknown sources are external.
        assertEquals(
            SubtitleSourceKind.EXTERNAL,
            classifySubtitleSource("addon:com.example.aiostreams:https://x", providerName = "AIOStreams"),
        )
        assertEquals(SubtitleSourceKind.EXTERNAL, classifySubtitleSource(null))
        assertEquals(
            SubtitleSourceKind.EXTERNAL,
            classifySubtitleSource("plugin:scraper-1", videoId = "tt123:1:1"),
        )
    }

    @Test
    fun iptvSourceNeverAutoSelectsExternalSubtitle() {
        val iptvSource = "addon:org.betterstream.iptv:https://example.test/manifest.json"
        // No embedded track: external and pinned bundled Arabic subtitles
        // are all available, yet nothing is auto-selected (burned-in rule).
        assertIs<AutoSubtitleChoice.None>(
            resolveAutoSubtitleChoice(
                embeddedTracks = emptyList(),
                addonSubtitles = orderAddonSubtitlesForDisplay(listOf(external, cee, cinemana)),
                sourceProviderAddonId = iptvSource,
                targets = listOf("ar", "en"),
                forcedOnly = false,
                selectedAudioTrack = null,
            ),
        )
        assertNull(
            selectAutoAddonSubtitle(
                subtitles = listOf(external, cinemana, cee),
                sourceProviderAddonId = iptvSource,
                targets = listOf("ar"),
                forcedOnly = false,
                selectedAudioTrack = null,
            ),
        )
        // Same when IPTV is only known from the provider name / video id,
        // which is how the player passes it in.
        assertIs<AutoSubtitleChoice.None>(
            resolveAutoSubtitleChoice(
                embeddedTracks = emptyList(),
                addonSubtitles = listOf(external),
                sourceProviderAddonId = "addon:com.example.iptv:https://x",
                targets = listOf("ar"),
                forcedOnly = false,
                selectedAudioTrack = null,
                sourceKind = classifySubtitleSource(
                    providerAddonId = "addon:com.example.iptv:https://x",
                    providerName = "Better Stream",
                    videoId = "xt_s_1:1:1",
                ),
            ),
        )
    }

    @Test
    fun iptvSourceAutoSelectsEmbeddedTrackOnly() {
        val iptvSource = "addon:com.ghostvod.addon:https://example.test/manifest.json"
        val embeddedEnglish = SubtitleTrack(index = 0, id = "embedded-en", label = "English", language = "eng")
        val embeddedArabic = SubtitleTrack(index = 1, id = "embedded-ar", label = "Arabic", language = "ara")
        val targets = listOf("ar", "en")

        // Arabic embedded wins; the external Arabic subtitle is not used.
        assertEquals(
            AutoSubtitleChoice.Embedded(1),
            resolveAutoSubtitleChoice(
                listOf(embeddedEnglish, embeddedArabic),
                listOf(external, cinemana),
                iptvSource, targets, forcedOnly = false, selectedAudioTrack = null,
            ),
        )
        // No Arabic embedded: English embedded beats Arabic external —
        // the language-tier rule does not pull an external subtitle in.
        assertEquals(
            AutoSubtitleChoice.Embedded(0),
            resolveAutoSubtitleChoice(
                listOf(embeddedEnglish),
                listOf(external, cinemana),
                iptvSource, targets, forcedOnly = false, selectedAudioTrack = null,
            ),
        )
        // Forced-only mode: a forced embedded track may auto-select, a
        // forced external subtitle may not.
        val forcedEmbedded = embeddedEnglish.copy(id = "embedded-en-forced", isForced = true)
        val audioEnglish = AudioTrack(index = 0, id = "audio-en", label = "English", language = "eng")
        val forcedExternal = external.copy(
            id = "external-en-forced",
            url = "https://subs.example/external-en-forced.srt",
            language = "en",
        )
        assertEquals(
            AutoSubtitleChoice.Embedded(0),
            resolveAutoSubtitleChoice(
                listOf(forcedEmbedded),
                listOf(forcedExternal),
                iptvSource, listOf("en"), forcedOnly = true, selectedAudioTrack = audioEnglish,
            ),
        )
        assertIs<AutoSubtitleChoice.None>(
            resolveAutoSubtitleChoice(
                emptyList(),
                listOf(forcedExternal),
                iptvSource, listOf("en"), forcedOnly = true, selectedAudioTrack = audioEnglish,
            ),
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
