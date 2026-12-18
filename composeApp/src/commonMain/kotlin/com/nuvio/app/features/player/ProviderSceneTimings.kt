package com.nuvio.app.features.player

import com.nuvio.app.features.player.skip.SkipInterval

internal interface ProviderSceneTimings {
    val hasCuts: Boolean
    val nativeIntervals: List<SkipInterval>
    fun matchesDuration(durationMs: Long): Boolean
    fun nextSeek(positionMs: Long, durationMs: Long, enabled: Boolean): Long?
}

internal expect fun providerSceneTimings(url: String, provider: String?, payload: String?): ProviderSceneTimings?

/**
 * Whether the Cinemana/CEE scene-cut button (المقص) shows for a source.
 * Manifest id is primary; provider name covers resume/download paths that
 * lose the addon id, and present timings/payload always show it.
 */
internal fun providerCutsVisible(
    isLiveTv: Boolean,
    providerAddonId: String?,
    providerName: String,
    hasTimings: Boolean,
    hasSceneSkipPayload: Boolean,
): Boolean = !isLiveTv && (
    normalizeSubtitleProviderAddonId(providerAddonId) in
        setOf(CINEMANA_SUBTITLE_ADDON_ID, CEE_SUBTITLE_ADDON_ID) ||
        providerName.trim().lowercase() in setOf("cinemana", "cee") ||
        hasTimings || hasSceneSkipPayload
    )
