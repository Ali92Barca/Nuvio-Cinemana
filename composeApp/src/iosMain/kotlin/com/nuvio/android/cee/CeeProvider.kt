// iOS port of the Android provider source; keep in sync with
// composeApp/src/androidMain/kotlin/com/nuvio/android/cee/CeeProvider.kt
package com.nuvio.android.cee

import com.nuvio.android.cinemana.TmdbCredentials
import com.nuvio.android.cinemana.CinemanaClient
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.player.ProviderSceneTimingCache
import org.json.JSONObject

internal object CeeProvider {
    private val lookup = CeeTmdbLookup(::httpGetText) {
        val settings = TmdbSettingsRepository.snapshot()
        TmdbCredentials(if (settings.enabled) settings.apiKey else "", settings.language)
    }
    private val cinemanaClient = CinemanaClient(transport = ::httpGetText)
    private val layoutCache = mutableMapOf<String, CeeDetailsLayout>()
    private val resources = CeeResources(
        client = CeeClient(::httpGetText),
        onSceneTiming = ProviderSceneTimingCache::record,
        cinemanaEpisode = ::findCinemanaEpisode,
        externalQuery = lookup::query,
        detailsTmdbId = { info, series ->
            val settings = TmdbSettingsRepository.snapshot()
            val id = Regex("tt[0-9]+").find(info.optString("imdbUrlRef"))?.value
            if (!settings.enabled || settings.apiKey.isBlank() || id != null) null else ceeOptional {
                com.nuvio.android.cinemana.CinemanaTmdbMatcher(settings.apiKey, settings.language, ::httpGetText)
                    .match(listOf(info.optString("en_title"), info.optString("ar_title")),
                        info.optString("year").take(4).toIntOrNull(), series)?.tmdbId
            }
        },
        posterForImdb = com.nuvio.app.features.settings.BuiltinPosterPreference::url,
        onMovieIdentity = com.nuvio.app.features.watchprogress.VerifiedMovieAliases::remember,
        onSeriesIdentity = { id, imdb ->
            com.nuvio.app.features.watchprogress.VerifiedSeriesRoutes.learnWork(id, imdb, null)
        },
        detailsLayout = ::detailsLayout,
        onEpisodeLayout = { id, imdb, tmdbId, pairs ->
            com.nuvio.app.features.watchprogress.VerifiedSeriesRoutes
                .learnExternalLayout(id, imdb, tmdbId, pairs)
        },
    )

    /**
     * Resolve the canonical season structure for a CEE series on entering
     * details, the way Cinemana does: TMDB identity from IMDb or an exact
     * title match, then the shared layout conversion (merged 2 seasons ->
     * canonical 3). Cached per native layout so stream requests do not
     * re-query TMDB. The verified Uzak Şehir boundaries stay usable without
     * TMDB, mirroring Cinemana's known-original fallback.
     */
    private suspend fun detailsLayout(
        info: JSONObject,
        episodes: List<CeeClient.Episode>,
    ): CeeDetailsLayout? {
        if (episodes.isEmpty()) return null
        val root = info.optString("nb").ifBlank { info.optString("id") }
        val fingerprint = episodes.joinToString(",") { "${it.videoId}:${it.season}:${it.episode}" }
        val cacheKey = "$root|$fingerprint"
        layoutCache[cacheKey]?.let { return it }
        val imdb = Regex("tt[0-9]+")
            .find(info.optString("imdbUrlRef").ifBlank { info.optString("imdb_id") })?.value
        val settings = TmdbSettingsRepository.snapshot()
        var tmdbId: Int? = null
        var mapped: List<CeeClient.Episode>? = null
        if (settings.enabled && settings.apiKey.isNotBlank()) {
            tmdbId = imdb?.let { lookup.tmdbIdForImdb(it, series = true) }
                ?: ceeOptional {
                    com.nuvio.android.cinemana.CinemanaTmdbMatcher(
                        settings.apiKey, settings.language, ::httpGetText,
                    ).match(
                        listOf(info.optString("en_title"), info.optString("ar_title")),
                        info.optString("year").take(4).toIntOrNull(),
                        series = true,
                    )?.tmdbId
                }
            mapped = tmdbId?.let { lookup.matchEpisodeLayout(it, episodes) }
        }
        if (mapped == null && imdb == "tt34063491") {
            tmdbId = tmdbId ?: 274556
            mapped = mapSharedEpisodes(episodes, mapOf(1 to 28, 2 to 35, 3 to 35), "tr")
        }
        val layout = CeeDetailsLayout(tmdbId, mapped ?: episodes, verified = mapped != null)
        if (layoutCache.size > 128) layoutCache.clear()
        layoutCache[cacheKey] = layout
        return layout
    }

    private suspend fun findCinemanaEpisode(root: String, season: Int, episode: Int): CeeCinemanaEpisode? =
        ceeOptional {
            val info = cinemanaClient.info(root)
            val source = cinemanaClient.episodes(root).singleOrNull { it.season == season && it.episode == episode }
                ?: return@ceeOptional null
            val track = cinemanaClient.info(source.videoId)
            if (track.optString("nb", track.optString("id")) != source.videoId) return@ceeOptional null
            val seconds = track.optString("duration").toDoubleOrNull()?.takeIf { it in 600.0..18000.0 }
                ?: return@ceeOptional null
            val titles = listOf(info.optString("ar_title"), info.optString("en_title"))
            if (titles.all(String::isBlank)) return@ceeOptional null
            CeeCinemanaEpisode(
                CeeResolver.Query(
                    Regex("tt[0-9]+").find(info.optString("imdbUrlRef"))?.value,
                    titles[0], titles[1], info.optString("year").take(4).toIntOrNull(), "series"
                ),
                seconds,
            )
        }

    suspend fun handle(url: String): String? = resources.handle(url)
}
