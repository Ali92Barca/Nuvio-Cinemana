package com.nuvio.app.features.search

import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.addons.httpRequestRaw
import com.nuvio.app.features.home.MetaPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Mobile adaptation of TV SearchSeriesAvailability: confirms an unusable
 * Cinemana series result against a visible, playable CEE series before the
 * search row hides it. Conservative like TV — any transient/unknown failure
 * keeps the Cinemana result visible:
 *  - same native numeric id, same year, same normalized title and edition;
 *  - CEE episode list has >= 2 distinct episodes;
 *  - first and last CEE episodes expose a playable http(s) stream;
 *  - Cinemana allVideoInfo AND videoSeason both answer 400/404/410.
 */
internal object SearchSeriesAvailability {
    private const val REQUEST_TIMEOUT_MS = 4_000L

    fun sameSeries(cinemana: MetaPreview, ceeItem: MetaPreview): Boolean {
        val nativeId = cinemana.id.removePrefix("cinemana-series:")
        val ceeId = ceeItem.id.removePrefix("cee:")
        if (!cinemana.id.startsWith("cinemana-series:") ||
            !ceeItem.id.startsWith("cee:") ||
            !nativeId.matches(Regex("[0-9]+")) || nativeId != ceeId
        ) return false
        val year = cinemana.releaseInfo?.take(4)?.toIntOrNull()
        val ceeYear = ceeItem.releaseInfo?.take(4)?.toIntOrNull()
        if (year != null && ceeYear != null && year != ceeYear) return false
        if (editionLabel(cinemana.name) != editionLabel(ceeItem.name)) return false
        val normalized = normalizeArabicSearchText(cinemana.name)
        val ceeNormalized = normalizeArabicSearchText(ceeItem.name)
        if (normalized.isEmpty() || ceeNormalized.isEmpty()) return false
        // Same native id + edition; titles may carry a year/edition suffix
        // on one side only («مناعة» vs «مناعة2026»).
        return normalized == ceeNormalized ||
            ceeNormalized.removeSuffix(year?.toString().orEmpty()) == normalized ||
            normalized.removeSuffix(ceeYear?.toString().orEmpty()) == ceeNormalized
    }

    private fun editionLabel(name: String): String {
        val normalized = normalizeArabicSearchText(name)
        return when {
            "مدبلج" in normalized || "dubbed" in normalized -> "dubbed"
            "مترجم" in normalized || "subtitled" in normalized -> "subtitled"
            else -> "original"
        }
    }

    suspend fun shouldHide(
        cinemana: MetaPreview,
        alternate: MetaPreview,
        fetchRaw: suspend (String) -> RawHttpResponse = { url ->
            httpRequestRaw("GET", url, emptyMap(), "")
        },
    ): Boolean {
        if (!sameSeries(cinemana, alternate)) return false
        val id = cinemana.id.removePrefix("cinemana-series:")
        return try {
            val episodesBody = fetchCeeOk(fetchRaw, "videoSeason/id/$id") ?: return false
            val episodes = parseCeeEpisodes(episodesBody, id)
            if (episodes.size < 2 ||
                episodes.map { it.season to it.episode }.distinct().size != episodes.size
            ) return false
            val samples = listOf(episodes.first(), episodes.last()).distinctBy { it.videoId }
            for (episode in samples) {
                val streamsBody = fetchCeeOk(
                    fetchRaw,
                    "transcoddedFiles/id/${episode.videoId}",
                ) ?: return false
                // The real CEE/Cinemana JSON escapes slashes in URLs
                // ("https:\/\/cdn.cee.buzz\/..."), unlike the unescaped form
                // a hand-written fixture suggests. TV parses the JSON, which
                // unescapes them; this raw-body check must accept both, or a
                // playable CEE alternate («مناعة») never confirms and the
                // unusable Cinemana result stays visible.
                val playable = Regex(""""videoUrl"\s*:\s*"(https?:\\?/\\?/[^"]+)"""")
                    .containsMatchIn(streamsBody)
                if (!playable) return false
            }
            val base = "https://cinemana.shabakaty.com/api/android"
            listOf("allVideoInfo", "videoSeason").all { route ->
                val status = withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                    fetchRaw("$base/$route/id/$id").status
                }
                status in setOf(400, 404, 410)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    // cee.buzz intermittently 502s (same failure the Discover fallback
    // handles); retry the identical path on cinemana.shabakaty.com so a
    // playable CEE alternate («مناعة») still confirms and the empty
    // Cinemana result hides instead of staying forever.
    private suspend fun fetchCeeOk(
        fetchRaw: suspend (String) -> RawHttpResponse,
        path: String,
    ): String? = fetchOk(fetchRaw, "https://cee.buzz/api/android/$path")
        ?: fetchOk(fetchRaw, "https://cinemana.shabakaty.com/api/android/$path")

    private suspend fun fetchOk(
        fetchRaw: suspend (String) -> RawHttpResponse,
        url: String,
    ): String? {
        val response = withTimeoutOrNull(REQUEST_TIMEOUT_MS) { fetchRaw(url) } ?: return null
        return response.body.takeIf { response.status in 200..299 }
    }

    internal data class CeeEpisode(val videoId: String, val season: Int, val episode: Int)

    internal fun parseCeeEpisodes(body: String, rootId: String): List<CeeEpisode> {
        val objectPattern = Regex("""\{[^{}]*\}""")
        fun field(obj: String, name: String): String? =
            Regex(""""$name"\s*:\s*"?([^",}]+)"?""").find(obj)?.groupValues?.get(1)?.trim()
        return objectPattern.findAll(body).mapNotNull { match ->
            val obj = match.value
            val videoId = field(obj, "nb")?.takeIf { it.matches(Regex("[0-9]+")) }
                ?: return@mapNotNull null
            val root = field(obj, "rootSeries")
            if (videoId != rootId && root != rootId) return@mapNotNull null
            val season = field(obj, "season")?.toIntOrNull() ?: return@mapNotNull null
            val episode = field(obj, "episodeNummer")?.toIntOrNull() ?: return@mapNotNull null
            if (season < 1 || episode < 1) return@mapNotNull null
            CeeEpisode(videoId, season, episode)
        }.distinctBy { it.videoId }
            .sortedWith(compareBy(CeeEpisode::season, CeeEpisode::episode))
            .toList()
    }
}
