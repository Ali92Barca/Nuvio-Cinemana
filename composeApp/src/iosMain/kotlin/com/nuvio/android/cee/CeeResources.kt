// iOS port of the Android provider source; keep in sync with
// composeApp/src/androidMain/kotlin/com/nuvio/android/cee/CeeResources.kt
package com.nuvio.android.cee

import com.nuvio.android.IosUrlCodec
import com.nuvio.android.IosYear
import com.nuvio.android.IosUri

import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import com.nuvio.android.cinemana.ProviderSceneSkip

internal data class CeeCinemanaEpisode(val query: CeeResolver.Query, val durationSeconds: Double)

/** Canonical season structure for a CEE series, resolved on entering
 * details the way Cinemana does. [episodes] keep native video ids with
 * canonical season/episode coordinates. */
internal data class CeeDetailsLayout(
    val tmdbId: Int?,
    val episodes: List<CeeClient.Episode>,
    /** False when no canonical layout could be proven and [episodes] are the
     * native numbering unchanged; such a layout must not teach identity. */
    val verified: Boolean = true,
)

internal class CeeResources(
    private val client: CeeClient,
    private val onSceneTiming: (String, ProviderSceneSkip) -> Unit = { _, _ -> },
    private val cinemanaEpisode: suspend (String, Int, Int) -> CeeCinemanaEpisode? = { _, _, _ -> null },
    private val posterForImdb: (String?) -> String? = { null },
    private val detailsTmdbId: suspend (JSONObject, Boolean) -> Int? = { _, _ -> null },
    private val onMovieIdentity: (String, String?) -> Unit = { _, _ -> },
    private val onSeriesIdentity: (String, String?) -> Unit = { _, _ -> },
    private val detailsLayout: suspend (JSONObject, List<CeeClient.Episode>) -> CeeDetailsLayout? =
        { _, _ -> null },
    private val onEpisodeLayout: (
        String, String?, Int?, List<Pair<Pair<Int, Int>, Pair<Int, Int>>>,
    ) -> Unit = { _, _, _, _ -> },
    // Keep last: existing callers pass it as a trailing lambda.
    private val externalQuery: suspend (String, Boolean) -> CeeResolver.Query? = { _, _ -> null },
) {
    suspend fun handle(url: String): String? {
        if (!url.startsWith("$BASE/")) return null
        val path = IosUri.parse(url).rawPath.removePrefix("/").removeSuffix(".json")
            .split('/')
        val kind = path.getOrNull(1)
        val id = path.getOrNull(2)?.let { IosUrlCodec.decode(it) }.orEmpty()
        return when {
            path == listOf("manifest") -> manifest()
            kind !in TYPES -> JSONObject()
            path[0] == "catalog" -> catalog(kind!!, id, path.getOrNull(3).orEmpty())
            path[0] == "meta" -> meta(kind!!, id)
            path[0] == "stream" -> JSONObject().put("streams", playableId(kind!!, id)
                ?.let { streams(it) } ?: JSONArray())
            path[0] == "subtitles" -> JSONObject().put("subtitles", playableId(kind!!, id)
                ?.let { subtitles(it) } ?: JSONArray())
            else -> JSONObject()
        }.toString()
    }

    private suspend fun manifest(): JSONObject {
        val catalogs = TYPES.flatMap { kind ->
            val suffix = if (kind == "movie") "movies" else kind
            listOf(
                descriptor(kind, "cee-$suffix", "Cee • Latest $suffix", listOf(extra("skip"))),
                descriptor(kind, "cee-discover-$suffix", "Cee • Discover $suffix", listOf(
                    extra("skip"), extra("genre", CeeDiscoverFilters.categoryNames(series = kind == "series")),
                    extra("sort", CeeDiscoverFilters.sortKeys.toList()),
                    extra("year", (1900..IosYear.now() + 1).reversed().map(Int::toString))
                )),
                descriptor(kind, "cee-search-$suffix", "Cee • Search $suffix", listOf(extra("search", required = true), extra("skip")))
            )
        }
        val home = try {
            client.homeGroups().objects().mapNotNull { item ->
                val group = item.optString("groupsID").takeIf { it.matches(NUMERIC) } ?: return@mapNotNull null
                val title = item.optString("title").trim().takeIf(String::isNotEmpty) ?: return@mapNotNull null
                val kinds = item.optJSONArray("content")?.objects().orEmpty().map { it.optInt("kind") }
                val type = if (kinds.isNotEmpty() && kinds.all { it == 2 }) "series" else "movie"
                descriptor(type, "cee-home-$group", "Cee • $title", listOf(extra("skip")))
            }.distinctBy { it.getString("id") }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        return JSONObject().put("id", "org.nuvio.cee").put("name", "Cee").put("version", "0.2.0")
            .put("types", JSONArray(TYPES)).put("catalogs", JSONArray(home + catalogs))
            .put("resources", JSONArray(listOf("catalog") + listOf("meta", "stream", "subtitles").map {
                val prefixes = if (it == "meta") listOf("cee:") else listOf("cee:", "tt", "imdb:", "tmdb:", "cinemana-series:")
                JSONObject().put("name", it).put("types", JSONArray(TYPES)).put("idPrefixes", JSONArray(prefixes))
            }))
    }

    private fun descriptor(type: String, id: String, name: String, extras: List<JSONObject>) =
        JSONObject().put("type", type).put("id", id).put("name", name).put("extra", JSONArray(extras))

    private fun extra(name: String, options: List<String> = emptyList(), required: Boolean = false) =
        JSONObject().put("name", name).put("isRequired", required).apply {
            if (options.isNotEmpty()) put("options", JSONArray(options))
        }

    private suspend fun catalog(type: String, id: String, rawExtras: String): JSONObject {
        val args = rawExtras.split('&').mapNotNull {
            val pair = it.split('=', limit = 2)
            if (pair.size == 2) pair[0] to IosUrlCodec.decode(pair[1]) else null
        }.toMap()
        val series = type == "series"
        val suffix = if (series) "series" else "movies"
        val year = discoverYearRange(args["year"], IosYear.now() + 1)
        val sort = if (year == null) args["sort"] ?: "desc" else null
        val genre = args["genre"]
        val group = id.removePrefix("cee-home-").takeIf { id.startsWith("cee-home-") && it.matches(NUMERIC) }
        val size = when {
            group != null -> 12
            id == "cee-discover-$suffix" -> CeeDiscoverFilters.pageSize(year != null, genre, sort)
            else -> 24
        }
        val page = (args["skip"]?.toIntOrNull() ?: 0).coerceAtLeast(0) / size
        val rows = if (group != null) client.homeGroupPage(group, page) else when (id) {
            "cee-$suffix" -> if (series) client.latestSeries(page) else client.latestMovies(page)
            "cee-discover-$suffix" -> client.discover(series, page, year?.first ?: 1900,
                year?.last ?: IosYear.now() + 1, genre, sort, args["language"].takeIf { year == null })
            "cee-search-$suffix" -> args["search"]?.takeIf(String::isNotBlank)
                ?.let { query ->
                    // ه/ة equivalence (TV CEE search): merge spelling variants
                    // on the first page so «مناعه» and «مناعة» both find it.
                    val variants = if (page == 0) {
                        com.nuvio.app.features.search.arabicSearchVariants(query)
                    } else listOf(query)
                    val merged = JSONArray()
                    val seen = mutableSetOf<String>()
                    var firstFailure: Exception? = null
                    for (variant in variants) {
                        val variantRows = try {
                            client.search(variant, series, page)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            if (firstFailure == null) firstFailure = failure
                            JSONArray()
                        }
                        for (row in variantRows.objects()) {
                            val key = row.optString("nb").ifBlank { row.toString() }
                            if (seen.add(key)) merged.put(row)
                        }
                    }
                    if (merged.length() == 0) firstFailure?.let { throw it }
                    merged
                } ?: JSONArray()
            else -> JSONArray()
        }
        return JSONObject().put("metas", JSONArray(rows.objects().mapNotNull { item ->
            val itemType = if (group == null) type else when (item.optInt("kind")) {
                1 -> "movie"
                2 -> "series"
                else -> return@mapNotNull null
            }
            preview(item, itemType)
        }
            .distinctBy { it.getString("id") }))
            .put("nextSkip", if (rows.length() == 0) JSONObject.Null else (page + 1) * size)
    }

    private fun preview(item: JSONObject, type: String): JSONObject? {
        val native = item.optString("nb").takeIf { it.matches(NUMERIC) } ?: return null
        val root = item.optString("rootSeries").takeIf { it.matches(NUMERIC) && it != "0" }
        val title = item.optString("en_title").ifBlank { item.optString("ar_title") }
        if (title.isBlank()) return null
        val id = "cee:${if (type == "series") root ?: native else native}"
        val imdb = Regex("tt[0-9]+").find(item.optString("imdbUrlRef").ifBlank { item.optString("imdb_id") })?.value
        if (type == "movie") onMovieIdentity(id, imdb)
        if (type == "series") onSeriesIdentity(id, imdb)
        return JSONObject().put("id", id).put("imdbId", imdb)
            .put("type", type).put("name", title)
            .put("preferredPoster", posterForImdb(Regex("""\btt[0-9]+\b""").find(item.optString("imdbUrlRef"))?.value) )
            .put("poster", item.optString("imgObjUrl").takeIf { it.startsWith("https://") })
            .put("description", item.optString("ar_content").ifBlank { item.optString("en_content") })
            .put("releaseInfo", item.optString("year"))
    }

    private suspend fun meta(type: String, id: String): JSONObject {
        val native = id.removePrefix("cee:").takeIf { id.startsWith("cee:") && it.matches(NUMERIC) }
            ?: return JSONObject()
        val item = client.videoInfo(native)
        val detail = preview(item, type) ?: return JSONObject()
        detail.put("id", id)
        val imdb = Regex("tt[0-9]+").find(item.optString("imdbUrlRef").ifBlank { item.optString("imdb_id") })?.value
        if (type == "series") {
            val nativeEpisodes = client.episodes(native)
            // Entering CEE details converts merged-season numbering to the
            // canonical structure (CEE 2 seasons -> Cinemana/TMDB 3), like
            // Cinemana/TV. Video ids keep native coordinates for playback;
            // season/episode fields carry the canonical identity used for
            // progress, checkmarks and Continue Watching.
            val layout = ceeOptional { detailsLayout(item, nativeEpisodes) }
            val mapped = layout?.episodes?.takeIf { it.size == nativeEpisodes.size }
                ?: nativeEpisodes
            detail.put("imdbId", imdb)
                .put("moviedb_id", layout?.tmdbId ?: detailsTmdbId(item, true))
            val sourceById = nativeEpisodes.associateBy { it.videoId }
            if (layout != null && layout.verified) {
                val pairs = mapped.mapNotNull { episode ->
                    val source = sourceById[episode.videoId] ?: return@mapNotNull null
                    (source.season to source.episode) to (episode.season to episode.episode)
                }
                if (pairs.isNotEmpty()) onEpisodeLayout(id, imdb, layout.tmdbId, pairs)
            }
            detail.put("videos", JSONArray(mapped.map { episode ->
                val source = sourceById[episode.videoId] ?: episode
                JSONObject().put("id", "$id:${source.season}:${source.episode}")
                    .put("season", episode.season).put("episode", episode.episode)
                    .put("title", "Episode ${episode.episode}")
            }.distinctBy { it.getString("id") }))
        } else {
            detail.put("imdbId", imdb).put("moviedb_id", detailsTmdbId(item, false))
        }
        return JSONObject().put("meta", detail)
    }

    private suspend fun playableId(type: String, id: String): String? {
        val request = CeeVideoRequest.parse(id, type == "series") ?: return null
        val cinemana = request.externalId?.takeIf { it.startsWith("cinemana-series:") }?.let { root ->
            cinemanaEpisode(root.removePrefix("cinemana-series:"), request.season ?: return null, request.episode ?: return null)
                ?: return null
        }
        val query = if (request.nativeId == null) {
            val externalId = request.externalId ?: return null
            cinemana?.query ?: externalQuery(externalId, type == "series") ?: return null
        } else null
        val native = request.nativeId ?: query?.let { CeeResolver.resolve(client, it) } ?: return null
        if (type == "movie") return native
        val episodes = client.episodes(native)
        // External series must have a verified shared layout before offering their streams.
        val aligned = if (query == null || cinemana != null) episodes else {
            mapSharedEpisodes(episodes, query.seasonCounts, query.originalLanguage) ?: return null
        }
        val rawMatch = aligned.filter { it.season == request.season && it.episode == request.episode }
            .map { it.videoId }.distinct().singleOrNull()
        // Details expose canonical coordinates (cee:<root>:3:14 for native
        // S02E49), and playback builds stream ids from those fields, so a
        // native-id request may carry canonical season/episode. Resolve
        // through the same layout; the canonical interpretation wins over an
        // ambiguous native overlap (canonical S02E29 vs native S02E29 under
        // cumulative numbering are different episodes).
        val layoutMatch = if (request.nativeId != null || cinemana != null) {
            val info = ceeOptional { client.videoInfo(native) }
            val layout = info?.let { ceeOptional { detailsLayout(it, episodes) } }
            layout?.episodes
                ?.filter { it.season == request.season && it.episode == request.episode }
                ?.map { it.videoId }?.distinct()?.singleOrNull()
        } else null
        val matched = layoutMatch ?: rawMatch ?: return null
        if (cinemana != null) {
            val duration = ceeOptional { client.videoInfo(matched).optString("duration").toDoubleOrNull() } ?: return null
            if (duration !in 600.0..18000.0 || duration / cinemana.durationSeconds !in 0.70..1.30) return null
        }
        return matched
    }

    private suspend fun streams(native: String): JSONArray = coroutineScope {
        val timing = async {
            try {
                ProviderSceneSkip.fromSource("cee", native, client.videoInfo(native))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        val subtitleTask = async { subtitles(native) }
        val rows = client.streams(native)
        val tracks = subtitleTask.await()
        val sceneTiming = timing.await()
        JSONArray(rows.objects().mapNotNull { row ->
            val url = row.optString("videoUrl").takeIf(::webUrl) ?: return@mapNotNull null
            sceneTiming?.let { onSceneTiming(url, it) }
            val quality = row.optString("resolution")
            val height = Regex("[0-9]+").find(quality)?.value?.toIntOrNull() ?: 0
            height to JSONObject().put("name", "Cee").put("title", "Cee • $quality").put("url", url)
                .put("subtitles", tracks).put("sceneSkipData", sceneTiming?.toPayload())
                .put("behaviorHints", JSONObject().put("qualityGroup", "cee:$native"))
        }.sortedByDescending { it.first }.map { it.second })
    }

    private suspend fun subtitles(native: String): JSONArray {
        val info = try {
            client.subtitles(native)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return JSONArray()
        }
        val tracks = (info.optJSONArray("translations") ?: JSONArray()).objects().mapNotNull {
            val url = it.optString("file").takeIf(::webUrl) ?: return@mapNotNull null
            val lang = when (val code = it.optString("type").lowercase()) {
                "ar", "ara" -> "ara"
                "en", "eng" -> "eng"
                "es", "sp", "spa" -> "spa"
                else -> code.ifBlank { "und" }
            }
            lang to url
        }.toMutableList()
        for ((lang, key) in listOf("ara" to "arTranslationFilePath", "eng" to "enTranslationFilePath", "spa" to "spTranslationFilePath")) {
            val url = info.optString(key)
            if (webUrl(url) && tracks.none { it.first == lang }) tracks += lang to url
        }
        return JSONArray(tracks.groupBy({ it.first }, { it.second }).map { (lang, urls) ->
            JSONObject().put("id", "cee-$native-$lang").put("lang", lang)
                .put("url", urls.firstOrNull { it.substringBefore('?').endsWith(".vtt", true) } ?: urls.first())
        })
    }

    private fun webUrl(url: String) = url.startsWith("https://") || url.startsWith("http://")

    private fun JSONArray.objects() = (0 until length()).mapNotNull(::optJSONObject)

    companion object {
        private val NUMERIC = Regex("[0-9]+")
        private val TYPES = listOf("movie", "series")
        private const val BASE = "https://cee.nuvio.invalid"
        const val MANIFEST_URL = "$BASE/manifest.json"
    }
}

internal suspend fun <T> ceeOptional(block: suspend () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}
