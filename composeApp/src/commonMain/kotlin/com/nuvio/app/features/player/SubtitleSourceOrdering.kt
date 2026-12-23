package com.nuvio.app.features.player

/**
 * Cinemana/CEE subtitle ordering and automatic-selection policy.
 *
 * Display order is unconditional: bundled Cinemana subtitles first, then
 * bundled CEE subtitles, then every external add-on subtitle, preserving the
 * existing relative order inside each group. Pinning is only about where the
 * bundled subtitles appear in the list; it must not make them the automatic
 * choice for a video that came from somewhere else.
 *
 * Automatic selection is language-tier first, across embedded and add-on
 * subtitles alike. With Arabic primary and English secondary the order is:
 * Arabic embedded, Arabic add-on, English embedded, English add-on. A
 * secondary-language embedded track therefore never beats a primary-language
 * external subtitle.
 *
 * Inside one language tier, provider order is source-aware:
 *  - Cinemana source: Cinemana, then CEE, then external add-ons.
 *  - CEE source: CEE, then Cinemana, then external add-ons.
 *  - Any other source: external add-ons inside the language tier; the pinned
 *    Cinemana/CEE subtitles are a last resort after every language tier
 *    (Cinemana before CEE, primary language before secondary), so they only
 *    win when no embedded/external subtitle matches a preferred language.
 *
 * IPTV add-on videos (Better Stream, GhostVod, other Xtream-style add-ons)
 * are the exception, matching the TV rule: they usually carry burned-in
 * Arabic, so no external/add-on subtitle is ever auto-selected for them.
 * An embedded track may still auto-select, and a subtitle the user picks
 * manually (or picked before, restored from the track preference) stays.
 */

internal const val CINEMANA_SUBTITLE_ADDON_ID = "org.nuvio.cinemana.builtin"
internal const val CEE_SUBTITLE_ADDON_ID = "org.nuvio.cee"

internal enum class SubtitleProviderTier {
    CINEMANA,
    CEE,
    EXTERNAL,
}

/** Normalizes "addon:<manifest-id>:..." provider ids to the manifest id. */
internal fun normalizeSubtitleProviderAddonId(providerAddonId: String?): String? =
    providerAddonId
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?.removePrefix("addon:")
        ?.substringBefore(':')
        ?.takeIf { it.isNotBlank() }

internal fun subtitleProviderTier(addonId: String?, addonName: String?): SubtitleProviderTier =
    when (normalizeSubtitleProviderAddonId(addonId)) {
        CINEMANA_SUBTITLE_ADDON_ID -> SubtitleProviderTier.CINEMANA
        CEE_SUBTITLE_ADDON_ID -> SubtitleProviderTier.CEE
        else -> when (addonName?.trim()?.lowercase()) {
            // Subtitles restored or supplied without a manifest id still carry
            // the bundled add-on's display name.
            "cinemana" -> SubtitleProviderTier.CINEMANA
            "cee" -> SubtitleProviderTier.CEE
            else -> SubtitleProviderTier.EXTERNAL
        }
    }

internal val AddonSubtitle.providerTier: SubtitleProviderTier
    get() = subtitleProviderTier(addonId, addonName)

/** Stable display ordering: Cinemana, then CEE, then external add-ons. */
internal fun orderAddonSubtitlesForDisplay(
    subtitles: List<AddonSubtitle>,
): List<AddonSubtitle> = subtitles.sortedBy { subtitle ->
    when (subtitle.providerTier) {
        SubtitleProviderTier.CINEMANA -> 0
        SubtitleProviderTier.CEE -> 1
        SubtitleProviderTier.EXTERNAL -> 2
    }
}

/** Tier priority for automatic selection, based on the video source itself. */
internal fun autoSubtitleTierOrder(sourceProviderAddonId: String?): List<SubtitleProviderTier> =
    when (normalizeSubtitleProviderAddonId(sourceProviderAddonId)) {
        CINEMANA_SUBTITLE_ADDON_ID -> listOf(
            SubtitleProviderTier.CINEMANA,
            SubtitleProviderTier.CEE,
            SubtitleProviderTier.EXTERNAL,
        )
        CEE_SUBTITLE_ADDON_ID -> listOf(
            SubtitleProviderTier.CEE,
            SubtitleProviderTier.CINEMANA,
            SubtitleProviderTier.EXTERNAL,
        )
        else -> listOf(
            SubtitleProviderTier.EXTERNAL,
            SubtitleProviderTier.CINEMANA,
            SubtitleProviderTier.CEE,
        )
    }

internal fun isBundledSubtitleSource(sourceProviderAddonId: String?): Boolean =
    normalizeSubtitleProviderAddonId(sourceProviderAddonId) in
        setOf(CINEMANA_SUBTITLE_ADDON_ID, CEE_SUBTITLE_ADDON_ID)

/** What kind of source is playing, for automatic subtitle selection. */
internal enum class SubtitleSourceKind {
    CINEMANA,
    CEE,
    IPTV,
    EXTERNAL,
}

/**
 * Classifies the playing source from everything known at selection time:
 * the stream's provider add-on id (`addon:<manifest-id>:<manifest-url>` for
 * installed add-ons, see streamAddonInstanceId), its display name, the
 * video/parent ids, and the source manifest's id prefixes when the caller
 * can look the manifest up.
 *
 * IPTV add-ons are recognized the same way the rest of the app recognizes
 * them (VioletNightIptv / UzakSehirTranslatedIptv): a Better Stream or
 * GhostVod manifest id or name, Xtream/GhostVod id prefixes (`xt_...`,
 * `ghostvod...`), or a native IPTV video/parent id (`xt_s_...`,
 * `ghostvod_series_...`). Bundled Cinemana/CEE ids win first, so a bundled
 * source is never misread as IPTV from its video id alone.
 */
internal fun classifySubtitleSource(
    providerAddonId: String?,
    providerName: String? = null,
    videoId: String? = null,
    parentMetaId: String? = null,
    manifestIdPrefixes: List<String> = emptyList(),
): SubtitleSourceKind {
    val manifestId = normalizeSubtitleProviderAddonId(providerAddonId)?.lowercase()
    when (manifestId) {
        CINEMANA_SUBTITLE_ADDON_ID -> return SubtitleSourceKind.CINEMANA
        CEE_SUBTITLE_ADDON_ID -> return SubtitleSourceKind.CEE
    }
    val name = providerName?.trim()?.lowercase().orEmpty()
    val isIptv = manifestId != null && (
        manifestId.contains("betterstream") ||
            manifestId.contains("better-stream") ||
            manifestId.contains("ghostvod") ||
            manifestId.contains("ghost-vod")
        ) ||
        name.contains("better stream") ||
        name.contains("betterstream") ||
        name.contains("ghostvod") ||
        name.contains("ghost vod") ||
        manifestIdPrefixes.any { prefix ->
            val normalized = prefix.trim().lowercase()
            normalized.startsWith("xt_") || normalized.startsWith("ghostvod")
        } ||
        listOfNotNull(videoId, parentMetaId).any { id ->
            val normalized = id.trim().lowercase()
            normalized.startsWith("xt_") || normalized.startsWith("ghostvod_") ||
                normalized.startsWith("ghostvod:")
        }
    return if (isIptv) SubtitleSourceKind.IPTV else SubtitleSourceKind.EXTERNAL
}

internal fun isIptvSubtitleSource(
    providerAddonId: String?,
    providerName: String? = null,
    videoId: String? = null,
    parentMetaId: String? = null,
    manifestIdPrefixes: List<String> = emptyList(),
): Boolean = classifySubtitleSource(
    providerAddonId = providerAddonId,
    providerName = providerName,
    videoId = videoId,
    parentMetaId = parentMetaId,
    manifestIdPrefixes = manifestIdPrefixes,
) == SubtitleSourceKind.IPTV

/**
 * Provider tiers that compete inside a language tier. For a non-bundled
 * source the bundled tiers are excluded here and only run as a last resort
 * after every language tier (see [selectAutoAddonSubtitle]).
 */
private fun inLanguageTierOrder(sourceProviderAddonId: String?): List<SubtitleProviderTier> =
    if (isBundledSubtitleSource(sourceProviderAddonId)) {
        autoSubtitleTierOrder(sourceProviderAddonId)
    } else {
        listOf(SubtitleProviderTier.EXTERNAL)
    }

private fun addonSubtitleMatchesAutoTarget(
    subtitle: AddonSubtitle,
    target: String,
    forcedOnly: Boolean,
    selectedAudioTrack: AudioTrack?,
): Boolean =
    if (forcedOnly) {
        selectedAudioTrack != null &&
            addonSubtitleIsForced(subtitle) &&
            addonSubtitleMatchesLanguage(subtitle, target) &&
            addonSubtitleMatchesSelectedAudioLanguage(subtitle, selectedAudioTrack)
    } else {
        !addonSubtitleIsForced(subtitle) &&
            addonSubtitleMatchesLanguage(subtitle, target)
    }

private fun firstAutoAddonSubtitle(
    subtitles: List<AddonSubtitle>,
    tiers: List<SubtitleProviderTier>,
    target: String,
    forcedOnly: Boolean,
    selectedAudioTrack: AudioTrack?,
): AddonSubtitle? {
    for (tier in tiers) {
        val match = subtitles.firstOrNull { subtitle ->
            subtitle.providerTier == tier &&
                addonSubtitleMatchesAutoTarget(subtitle, target, forcedOnly, selectedAudioTrack)
        }
        if (match != null) return match
    }
    return null
}

/**
 * Picks the add-on subtitle to auto-select, or null when none matches.
 * Language tiers dominate provider tiers: every provider that competes
 * inside a language is tried for the primary target before any provider is
 * tried for the secondary. For a non-bundled source, bundled Cinemana/CEE
 * subtitles run only after all language tiers, primary language first.
 */
internal fun selectAutoAddonSubtitle(
    subtitles: List<AddonSubtitle>,
    sourceProviderAddonId: String?,
    targets: List<String>,
    forcedOnly: Boolean,
    selectedAudioTrack: AudioTrack?,
    sourceKind: SubtitleSourceKind = classifySubtitleSource(sourceProviderAddonId),
): AddonSubtitle? {
    // IPTV add-on video: no external subtitle is auto-selected, ever.
    if (sourceKind == SubtitleSourceKind.IPTV) return null
    if (targets.isEmpty()) return null
    val inTier = inLanguageTierOrder(sourceProviderAddonId)
    for (target in targets) {
        firstAutoAddonSubtitle(subtitles, inTier, target, forcedOnly, selectedAudioTrack)
            ?.let { return it }
    }
    if (!isBundledSubtitleSource(sourceProviderAddonId)) {
        val bundled = listOf(SubtitleProviderTier.CINEMANA, SubtitleProviderTier.CEE)
        for (target in targets) {
            firstAutoAddonSubtitle(subtitles, bundled, target, forcedOnly, selectedAudioTrack)
                ?.let { return it }
        }
    }
    return null
}

internal sealed interface AutoSubtitleChoice {
    data class Embedded(val trackIndex: Int) : AutoSubtitleChoice
    data class Addon(val subtitle: AddonSubtitle) : AutoSubtitleChoice
    data object None : AutoSubtitleChoice
}

/**
 * Whole-policy view mirroring the player wiring: language tier first across
 * embedded and add-on subtitles (primary embedded, primary add-on, secondary
 * embedded, secondary add-on, ...), with bundled subtitles as a last resort
 * after every language tier for a non-bundled source.
 */
internal fun resolveAutoSubtitleChoice(
    embeddedTracks: List<SubtitleTrack>,
    addonSubtitles: List<AddonSubtitle>,
    sourceProviderAddonId: String?,
    targets: List<String>,
    forcedOnly: Boolean,
    selectedAudioTrack: AudioTrack?,
    sourceKind: SubtitleSourceKind = classifySubtitleSource(sourceProviderAddonId),
): AutoSubtitleChoice {
    if (targets.isEmpty()) return AutoSubtitleChoice.None
    // IPTV add-on video: embedded tracks only, in language-tier order; the
    // burned-in subtitle (if any) is left alone and no add-on subtitle —
    // external or pinned Cinemana/CEE — is auto-selected over it.
    if (sourceKind == SubtitleSourceKind.IPTV) {
        val iptvMode = if (forcedOnly) {
            SubtitleAutoSelectionMode.FORCED_ONLY
        } else {
            SubtitleAutoSelectionMode.NORMAL_ONLY
        }
        for (target in targets) {
            val embeddedIndex = findPreferredSubtitleTrackIndex(
                tracks = embeddedTracks,
                targets = listOf(target),
                mode = iptvMode,
                selectedAudioTrack = selectedAudioTrack,
            )
            if (embeddedIndex >= 0) return AutoSubtitleChoice.Embedded(embeddedIndex)
        }
        return AutoSubtitleChoice.None
    }
    val mode = if (forcedOnly) {
        SubtitleAutoSelectionMode.FORCED_ONLY
    } else {
        SubtitleAutoSelectionMode.NORMAL_ONLY
    }
    val inTier = inLanguageTierOrder(sourceProviderAddonId)
    for (target in targets) {
        val embeddedIndex = findPreferredSubtitleTrackIndex(
            tracks = embeddedTracks,
            targets = listOf(target),
            mode = mode,
            selectedAudioTrack = selectedAudioTrack,
        )
        if (embeddedIndex >= 0) return AutoSubtitleChoice.Embedded(embeddedIndex)
        firstAutoAddonSubtitle(addonSubtitles, inTier, target, forcedOnly, selectedAudioTrack)
            ?.let { return AutoSubtitleChoice.Addon(it) }
    }
    if (!isBundledSubtitleSource(sourceProviderAddonId)) {
        val bundled = listOf(SubtitleProviderTier.CINEMANA, SubtitleProviderTier.CEE)
        for (target in targets) {
            firstAutoAddonSubtitle(addonSubtitles, bundled, target, forcedOnly, selectedAudioTrack)
                ?.let { return AutoSubtitleChoice.Addon(it) }
        }
    }
    return AutoSubtitleChoice.None
}

/**
 * The source-matched bundled subtitle for a Cinemana/CEE video, or null for
 * any other source / when none is available. Language tiers are preserved:
 * preferred targets first (in order), then Arabic, then English, then any
 * remaining non-forced source-matched subtitle — so a bundled source always
 * auto-selects its own subtitle even when the preferred-subtitle setting is
 * None or names a language the bundled subtitle does not carry.
 */
internal fun sourceMatchedBundledSubtitle(
    subtitles: List<AddonSubtitle>,
    sourceProviderAddonId: String?,
    targets: List<String>,
): AddonSubtitle? {
    val sourceTier = when (normalizeSubtitleProviderAddonId(sourceProviderAddonId)) {
        CINEMANA_SUBTITLE_ADDON_ID -> SubtitleProviderTier.CINEMANA
        CEE_SUBTITLE_ADDON_ID -> SubtitleProviderTier.CEE
        else -> return null
    }
    val candidates = subtitles.filter { subtitle ->
        subtitle.providerTier == sourceTier && !addonSubtitleIsForced(subtitle)
    }
    if (candidates.isEmpty()) return null
    val orderedTargets = (targets + listOf("ar", "en")).distinct()
    for (target in orderedTargets) {
        candidates.firstOrNull { addonSubtitleMatchesLanguage(it, target) }
            ?.let { return it }
    }
    return candidates.first()
}

/** Preferred targets, falling back to device languages + Arabic/English. */
internal fun bundledSourceSubtitleTargets(
    preferredTargets: List<String>,
    deviceLanguages: List<String>,
): List<String> = if (preferredTargets.isNotEmpty()) {
    preferredTargets
} else {
    (deviceLanguages + listOf("ar", "en")).distinct()
}
