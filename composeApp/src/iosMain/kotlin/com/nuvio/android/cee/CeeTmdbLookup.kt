// iOS port of the Android provider source; keep in sync with
// composeApp/src/androidMain/kotlin/com/nuvio/android/cee/CeeTmdbLookup.kt
package com.nuvio.android.cee

import com.nuvio.android.cinemana.TmdbCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class CeeTmdbLookup(
    private val fetch: suspend (String) -> String,
    private val credentials: () -> TmdbCredentials
) {
    suspend fun movieQuery(videoId: String): CeeResolver.Query? = query(videoId, false)

    /** TV CeeTmdbLookup.matchEpisodeLayout: convert native CEE numbering to
     * the canonical TMDB season structure on entering details. */
    internal suspend fun matchEpisodeLayout(
        tmdbId: Int,
        episodes: List<CeeClient.Episode>,
    ): List<CeeClient.Episode>? = withContext(Dispatchers.Default) {
        try {
            val key = credentials().apiKey
            if (key.isBlank() || tmdbId <= 0 || episodes.isEmpty()) return@withContext null
            val details = fetchJson(
                "https://api.themoviedb.org/3/tv/$tmdbId?api_key=<redacted>"
            )
            if (details.optInt("id") != tmdbId) return@withContext null
            mapSharedEpisodes(
                episodes,
                seasonCounts(details),
                details.optString("original_language").takeIf { it.isNotBlank() },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    internal suspend fun tmdbIdForImdb(imdbId: String, series: Boolean): Int? =
        withContext(Dispatchers.Default) {
            val key = credentials().apiKey
            if (key.isBlank()) return@withContext null
            try {
                resolveTmdbId(imdbId, key, series)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    suspend fun query(videoId: String, series: Boolean): CeeResolver.Query? =
        withContext(Dispatchers.Default) {
            val kind = if (series) "tv" else "movie"
            val imdbId = Regex("(?:imdb:)?(tt[0-9]+)").matchEntire(videoId)?.groupValues?.get(1)
            val tmdbId = Regex("(?:tmdb:$kind:|" + (if (series) "tmdb:series:|" else "") + "tmdb:)([0-9]+)")
                .matchEntire(videoId)?.groupValues?.getOrNull(1)?.toIntOrNull()

            val key = credentials().apiKey
            if (key.isBlank()) return@withContext null

            try {
                val id = tmdbId ?: imdbId?.let { resolveTmdbId(it, key, series) }
                    ?: return@withContext null

                val details = fetchJson(
                    "https://api.themoviedb.org/3/$kind/$id" +
                        "?api_key=$key&language=ar"
                )

                val arabicTitle = details.optString(if (series) "name" else "title")
                    .takeIf { it.isNotBlank() }

                val englishTitle = try {
                    fetchJson(
                        "https://api.themoviedb.org/3/$kind/$id" +
                            "?api_key=$key&language=en-US"
                    ).optString(if (series) "name" else "title").takeIf { it.isNotBlank() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    details.optString(if (series) "original_name" else "original_title")
                        .takeIf { it.isNotBlank() }
                }

                if (arabicTitle == null && englishTitle == null) {
                    return@withContext null
                }

                val resolvedImdb = details.optString("imdb_id")
                    .takeIf { it.matches(Regex("tt[0-9]+")) }
                    ?: imdbId

                val year = details.optString(if (series) "first_air_date" else "release_date")
                    .take(4).toIntOrNull()

                CeeResolver.Query(
                    imdbId = resolvedImdb,
                    arabicTitle = arabicTitle,
                    englishTitle = englishTitle,
                    year = year,
                    type = if (series) "series" else "movie",
                    seasonCounts = if (series) seasonCounts(details) else emptyMap(),
                    originalLanguage = details.optString("original_language").takeIf { it.isNotBlank() }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    private fun seasonCounts(details: JSONObject): Map<Int, Int> {
        val seasons = details.optJSONArray("seasons") ?: return emptyMap()
        return (0 until seasons.length()).mapNotNull { index ->
            val row = seasons.optJSONObject(index) ?: return@mapNotNull null
            val season = row.optInt("season_number")
            val count = row.optInt("episode_count")
            if (season > 0 && count > 0) season to count else null
        }.toMap()
    }

    private suspend fun resolveTmdbId(imdbId: String, key: String, series: Boolean): Int? {
        val json = fetchJson(
            "https://api.themoviedb.org/3/find/$imdbId" +
                "?api_key=$key&external_source=imdb_id"
        )
        return json.optJSONArray(if (series) "tv_results" else "movie_results")
            ?.optJSONObject(0)?.optInt("id")?.takeIf { it > 0 }
    }

    private suspend fun fetchJson(url: String): JSONObject = JSONObject(fetch(url))
}
