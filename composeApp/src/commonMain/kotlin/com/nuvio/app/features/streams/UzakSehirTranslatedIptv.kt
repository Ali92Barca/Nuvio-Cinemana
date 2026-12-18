package com.nuvio.app.features.streams

import com.nuvio.app.features.addons.AddonCatalog
import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.encodeAddonPathSegment
import com.nuvio.app.features.addons.httpGetText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

internal val translatedLabel = Regex(
    """(?:^|[^\p{L}])(?:مترجم[ةه]?|translated|subtitled|ar[^\p{L}\p{N}]+tr[^\p{L}\p{N}]+s)(?=$|[^\p{L}])""",
    RegexOption.IGNORE_CASE,
)
private val showNames = setOf("المدينةالبعيدة", "uzaksehir", "faraway")
private val persianLabel = Regex("""(?i)(?<![\p{L}])(?:فارسی|فارسي(?:ة|ه)?|persian|farsi)(?![\p{L}])""")
private val nonLetters = Regex("""[^\p{L}\p{N}]""")

internal fun AddonManifest.usesUzakSehirTranslatedCatalog(
    type: String, parentMetaId: String?, videoId: String, season: Int?, episode: Int?,
    searchTitle: String? = null,
): Boolean = type == "series" &&
    (isUzakSehir(parentMetaId, videoId) || normalizedUzakTitle(searchTitle.orEmpty()) in showNames) &&
    uzakSehirCoordinates(videoId, season, episode) != null &&
    (verifiedUzakSehirNativeIds().isNotEmpty() || catalogs.any { it.type == type && it.isTranslated() } ||
        ((id.startsWith("org.betterstream.") || idPrefixes.any { it.startsWith("xt_") } ||
            resources.any { resource -> resource.idPrefixes.any { it.startsWith("xt_") } }) &&
            catalogs.any { it.type == type && it.extra.any { extra -> extra.name == "search" } })) &&
    resources.any { it.name == "stream" && (it.types.isEmpty() || type in it.types) }

internal suspend fun AddonManifest.fetchUzakSehirTranslatedStreams(
    directUrl: String, videoId: String, season: Int?, episode: Int?,
): String {
    val (requestedSeason, requestedEpisode) = uzakSehirCoordinates(videoId, season, episode)
        ?: return """{"streams":[]}"""
    suspend fun getJson(url: String): JsonObject? = try {
        withTimeoutOrNull(5_000) { Json.parseToJsonElement(httpGetText(url)) as? JsonObject }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun fetch(resource: String, id: String, extra: String? = null): JsonObject? =
        getJson(buildAddonResourceUrl(transportUrl, resource, "series", id, extra))

    val candidateCatalogs = catalogs.filter { catalog ->
        catalog.type == "series" && !dubbedEditionLabel.containsMatchIn(catalog.name) &&
            (catalog.isTranslated() || catalog.extra.any { it.name == "search" }) &&
            catalog.extra.none { it.isRequired && it.name != "search" }
    }.sortedByDescending { it.isTranslated() }
    val seen = mutableSetOf<String>()
    val accepted = linkedSetOf<JsonObject>()
    withTimeoutOrNull(20_000) {
        val directPersian = getJson(directUrl)?.objects("streams").orEmpty().filter {
            val labels = it.streamLabels()
            labels.none(dubbedEditionLabel::containsMatchIn) && labels.any(persianLabel::containsMatchIn)
        }
        // These two provider IDs were verified by the TV matcher for canonical S03E12.
        for (nativeId in verifiedUzakSehirNativeIds()) {
            val cached = verifiedUzakSehirEpisode(nativeId, requestedSeason, requestedEpisode)
            val nativeVideo = if (cached != null) cached else {
                val meta = fetch("meta", nativeId)?.get("meta") as? JsonObject ?: continue
                if (!matchesUzakSehir(meta) || editionLabels(meta).any(dubbedEditionLabel::containsMatchIn)) continue
                learnUzakSehirLayout(nativeId, meta.objects("videos"))
                translatedUzakSehirEpisodeId(meta.objects("videos"), requestedSeason, requestedEpisode) ?: continue
            }
            val streams = fetch("stream", nativeVideo)?.objects("streams").orEmpty()
                .filter { it.streamLabels().none(dubbedEditionLabel::containsMatchIn) }
            accepted.addAll(streams)
        }
        val foundVerifiedRoute = accepted.isNotEmpty()
        accepted.addAll(directPersian)
        if (foundVerifiedRoute) return@withTimeoutOrNull
        discover@ for (catalog in candidateCatalogs) {
            val catalogRows = if (catalog.isTranslated() && catalog.extra.none { it.isRequired }) {
                fetch("catalog", catalog.id)?.objects("metas").orEmpty()
            } else emptyList()
            val members = catalogRows.filter(::matchesUzakSehir).mapNotNull { it.text("id") }.toSet()
            val searchRows = if (catalog.extra.any { it.name == "search" }) {
                kotlinx.coroutines.coroutineScope {
                    listOf("المدينة البعيدة", "Uzak Şehir", "Far Away").map { title ->
                        async { fetch("catalog", catalog.id, "search=${title.encodeAddonPathSegment()}")?.objects("metas").orEmpty() }
                    }.awaitAll().flatten()
                }
            } else emptyList()
            for (row in (catalogRows + searchRows).filter(::matchesUzakSehir).distinctBy { it.text("id") }) {
                val id = row.text("id") ?: continue
                if (!seen.add(id) && id !in members) continue
                val meta = fetch("meta", id)?.get("meta") as? JsonObject ?: continue
                val labels = editionLabels(row) + editionLabels(meta)
                if (!matchesUzakSehir(meta) || labels.any(dubbedEditionLabel::containsMatchIn)) continue
                val videos = meta.objects("videos")
                val videoId = translatedUzakSehirEpisodeId(videos, requestedSeason, requestedEpisode) ?: continue
                // Sharing stream links is not enough: teach the identity
                // graph the native cumulative numbering so progress,
                // checkmarks and Continue Watching merge both directions.
                learnUzakSehirLayout(id, videos)
                val data = fetch("stream", videoId) ?: continue
                val streams = data.objects("streams")
                val cleanStreams = streams.filter { it.streamLabels().none(dubbedEditionLabel::containsMatchIn) }
                if (cleanStreams.isEmpty()) continue
                val taggedStreams = cleanStreams.filter { it.streamLabels().any(translatedLabel::containsMatchIn) }
                val declaredTranslated = id in members || labels.any(translatedLabel::containsMatchIn)
                val sample = if (!declaredTranslated && taggedStreams.isEmpty()) {
                    videos.sortedWith(compareBy({ it.text("season")?.toIntOrNull() ?: Int.MAX_VALUE },
                        { it.text("episode")?.toIntOrNull() ?: Int.MAX_VALUE }))
                        .firstOrNull { (it.text("season")?.toIntOrNull() ?: 0) > 0 && (it.text("episode")?.toIntOrNull() ?: 0) > 0 }
                        ?.text("id")?.takeIf { it != videoId }
                        ?.let { fetch("stream", it)?.objects("streams") }
                } else null
                val sampleTranslated = sample.orEmpty().any {
                    val text = it.streamLabels()
                    text.none(dubbedEditionLabel::containsMatchIn) && text.any(translatedLabel::containsMatchIn)
                }
                val persianEdition = labels.any(persianLabel::containsMatchIn)
                val playable = if (declaredTranslated || sampleTranslated || persianEdition) cleanStreams else {
                    (taggedStreams + cleanStreams.filter { it.streamLabels().any(persianLabel::containsMatchIn) }).distinct()
                }
                accepted.addAll(playable)
                if (accepted.any { it.streamLabels().any(persianLabel::containsMatchIn) } &&
                    accepted.any { it.streamLabels().any(translatedLabel::containsMatchIn) }) break@discover
            }
        }
    }
    return JsonObject(mapOf("streams" to JsonArray(accepted.toList()))).toString()
}

internal fun translatedUzakSehirEpisodeId(videos: List<JsonObject>, season: Int, episode: Int): String? {
    val seasons = videos.groupBy { it.text("season")?.toIntOrNull() }
    val requested = seasons[season].orEmpty()
    val numbered = requested.map { it.text("episode")?.toIntOrNull() ?: return null }
    if (numbered.isEmpty()) return null
    var offset = 0
    if (numbered.min() != 1) {
        for (previous in 1 until season) {
            val earlier = seasons[previous].orEmpty().map { it.text("episode")?.toIntOrNull() ?: return null }
            if (earlier.isEmpty() ||
                (earlier.sorted() != (1..earlier.size).toList() &&
                    earlier.sorted() != (offset + 1..offset + earlier.size).toList())) return null
            offset += earlier.size
        }
    }
    if (numbered.sorted() != (offset + 1..offset + numbered.size).toList()) return null
    return requested.getOrNull(numbered.indexOf(offset + episode))?.text("id")
}

private fun matchesUzakSehir(meta: JsonObject): Boolean {
    val imdb = meta.text("imdbId")
    val tmdb = meta.text("tmdbId")
    if (imdb != null && imdb != "tt34063491" || tmdb != null && tmdb != "274556") return false
    val name = meta.text("name").orEmpty()
    if (dubbedEditionLabel.containsMatchIn(name)) return false
    return imdb != null || tmdb != null || normalizedUzakTitle(name) in showNames
}

private fun normalizedUzakTitle(name: String): String =
    persianLabel.replace(translatedLabel.replace(name, ""), "")
        .lowercase().replace('ş', 's').replace('ı', 'i').replace(nonLetters, "")

private fun AddonManifest.verifiedUzakSehirNativeIds(): List<String> {
    val prefixes = idPrefixes + resources.filter { it.name == "stream" || it.name == "meta" }.flatMap { it.idPrefixes }
    return listOf("xt_s_juxzgf_27735", "ghostvod_series_27735_0").filter { nativeId ->
        prefixes.any { it.isNotBlank() && (it.startsWith("xt") || it.startsWith("ghostvod")) && nativeId.startsWith(it) } ||
            (nativeId.startsWith("xt_") && id.startsWith("org.betterstream.")) ||
            (nativeId.startsWith("ghostvod_") && id.contains("ghostvod", ignoreCase = true))
    }
}

private fun AddonCatalog.isTranslated(): Boolean =
    translatedLabel.containsMatchIn(name) && !dubbedEditionLabel.containsMatchIn(name)

private fun JsonObject.streamLabels(): List<String> =
    listOfNotNull(text("name"), text("title"), text("description"),
        (this["behaviorHints"] as? JsonObject)?.text("filename"))

private fun editionLabels(meta: JsonObject): List<String> =
    listOfNotNull(meta.text("name")) + (meta["genres"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

private fun JsonObject.objects(key: String): List<JsonObject> =
    (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

private fun JsonObject.text(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
private fun uzakSehirCoordinates(videoId: String, season: Int?, episode: Int?): Pair<Int, Int>? {
    if (season != null && episode != null) return (season to episode).takeIf { season > 0 && episode > 0 }
    val parts = videoId.split(':')
    if (parts.size < 3) return null
    val parsedSeason = parts[parts.lastIndex - 1].toIntOrNull() ?: return null
    val parsedEpisode = parts.last().toIntOrNull() ?: return null
    return (parsedSeason to parsedEpisode).takeIf {
        parsedSeason > 0 && parsedEpisode > 0 && (season == null || season == parsedSeason) &&
            (episode == null || episode == parsedEpisode)
    }
}
internal fun verifiedUzakSehirEpisode(nativeId: String, season: Int, episode: Int): String? {
    if (nativeId !in com.nuvio.app.features.watchprogress.uzakNativeIds) return null
    // These offsets were found in the TV's verified episode bindings. No
    // upper bound: canonical S03E14 is native S03E77 and keeps growing.
    val (offset, _) = com.nuvio.app.features.watchprogress.uzakXtreamLayout(season) ?: return null
    return episode.takeIf { it >= 1 }?.let { "$nativeId:$season:${offset + it}" }
}

private fun learnUzakSehirLayout(nativeId: String, videos: List<JsonObject>) {
    val native = videos.mapNotNull { video ->
        val season = video.text("season")?.toIntOrNull()?.takeIf { it > 0 }
            ?: return@mapNotNull null
        val episode = video.text("episode")?.toIntOrNull()?.takeIf { it > 0 }
            ?: return@mapNotNull null
        season to episode
    }
    val pairs = com.nuvio.app.features.watchprogress.cumulativeLayoutPairs(native)
        ?: native.mapNotNull { (season, episode) ->
            val offset = com.nuvio.app.features.watchprogress.uzakXtreamLayout(season)?.first
                ?: return@mapNotNull null
            if (episode > offset) (season to episode) to (season to episode - offset)
            else (season to episode) to (season to episode)
        }
    if (pairs.isNotEmpty()) {
        com.nuvio.app.features.watchprogress.VerifiedSeriesRoutes.learnExternalLayout(
            nativeId, "tt34063491", 274556, pairs,
        )
    }
}