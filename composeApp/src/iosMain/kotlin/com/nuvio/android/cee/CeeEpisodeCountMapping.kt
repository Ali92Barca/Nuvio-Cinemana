// iOS port of the Android provider source; keep in sync with
// composeApp/src/androidMain/kotlin/com/nuvio/android/cee/CeeEpisodeCountMapping.kt
package com.nuvio.android.cee

import com.nuvio.android.cinemana.CinemanaEpisodeMapping

/**
 * Shared CEE episode layout, the way Cinemana converts numbering on entering
 * details: equal-total count mapping, Arabic continuous numbering, then the
 * boundary-aligned merged-season conversion (CEE 2 seasons -> canonical 3).
 */
internal fun mapSharedEpisodes(
    episodes: List<CeeClient.Episode>,
    seasonCounts: Map<Int, Int>,
    originalLanguage: String? = null
): List<CeeClient.Episode>? {
    val refs = episodes.map {
        CinemanaEpisodeMapping.EpisodeRef(it.videoId, it.season, it.episode, "")
    }
    val mapped = CinemanaEpisodeMapping.sharedEpisodeLayout(refs, seasonCounts, originalLanguage)
        ?: CinemanaEpisodeMapping.prefixEpisodeLayout(refs, seasonCounts)
        ?: return null
    return mapped.map { CeeClient.Episode(it.videoId, it.season, it.episode) }
}
