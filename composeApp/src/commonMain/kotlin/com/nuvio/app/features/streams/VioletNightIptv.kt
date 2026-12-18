package com.nuvio.app.features.streams

import com.nuvio.app.features.addons.AddonManifest
import com.nuvio.app.features.addons.buildAddonResourceUrl
import com.nuvio.app.features.addons.encodeAddonPathSegment
import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.details.MetaDetailsParser
import com.nuvio.app.features.watchprogress.VerifiedSeriesRoutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.*

private const val violetTitle = "ليل البنفسج"
private val violetPrefixes = Regex("""(?i)^(?:AR(?:[- ]IRQ)?|IQ|IRAQ)\s*[-:|]\s*""")
private val violetTitleCharacters = Regex("""[^\p{L}\p{N}]""")

private fun violetPart(name: String?): Int? {
    val normalized = name.orEmpty().lowercase().replace('٢', '2')
        .replace(violetPrefixes, "").replace(violetTitleCharacters, "")
    return when (normalized) {
        "ليلالبنفسج", "violetnight", "lailalbanafsag", "laylalbanafsaj" -> 1
        "ليلالبنفسج2", "violetnight2", "lailalbanafsag2", "laylalbanafsaj2" -> 2
        else -> null
    }
}

internal fun violetRequestedSeason(parentId: String?, title: String?, season: Int): Int =
    if (season == 1 && (violetPart(title) == 2 || parentId?.substringAfterLast(':') == "338743")) 2 else season
private fun String?.isIptvNativeId() = this?.let {
    it.startsWith("xt_s_") || it.startsWith("ghostvod_series_")
} == true

internal fun AddonManifest.canDiscoverVioletNight(
    type: String, parentId: String?, title: String?, season: Int?, episode: Int?,
): Boolean {
    if (type != "series" || parentId.isIptvNativeId() || (season ?: 0) !in 1..2 || (episode ?: 0) <= 0) return false
    if (violetPart(title) == null && parentId?.substringAfterLast(':') !in setOf("313314", "338743")) return false
    val prefixes = idPrefixes + resources.flatMap { it.idPrefixes }
    val isIptv = id.contains("betterstream", ignoreCase = true) || id.contains("ghostvod", ignoreCase = true) ||
        name.contains("Better Stream", ignoreCase = true) ||
        prefixes.any { it.startsWith("xt_") || it.startsWith("ghostvod") }
    return isIptv && resources.any { it.name == "stream" && (it.types.isEmpty() || type in it.types) } &&
        catalogs.any { it.type == type && it.extra.any { extra -> extra.name == "search" } &&
            it.extra.none { extra -> extra.isRequired && extra.name != "search" } }
}

internal suspend fun AddonManifest.fetchVioletNightStreams(
    parentId: String?, originalSeason: Int, season: Int, episode: Int,
): String {
    suspend fun get(resource: String, id: String, extra: String? = null): String? = try {
        withTimeoutOrNull(4_000) {
            httpGetText(buildAddonResourceUrl(transportUrl, resource, "series", id, extra))
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    val searchCatalogs = catalogs.filter { catalog ->
        catalog.type == "series" && catalog.extra.any { it.name == "search" } &&
            catalog.extra.none { it.isRequired && it.name != "search" }
    }.take(10)
    val queries = if (season == 2) listOf(violetTitle, "$violetTitle 2") else listOf(violetTitle)
    val matches = coroutineScope {
        val permits = kotlinx.coroutines.sync.Semaphore(6)
        searchCatalogs.flatMap { catalog -> queries.map { catalog to it } }.map { (catalog, query) ->
            async {
                permits.acquire()
                val payload = try {
                    get("catalog", catalog.id, "search=" + query.encodeAddonPathSegment())
                } finally {
                    permits.release()
                } ?: return@async emptyList()
                val obj = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
                (obj?.get("metas") as? JsonArray).orEmpty().mapNotNull { row ->
                    val meta = row as? JsonObject ?: return@mapNotNull null
                    val name = (meta["name"] as? JsonPrimitive)?.contentOrNull?.trim()
                    val id = (meta["id"] as? JsonPrimitive)?.contentOrNull
                    val part = violetPart(name)
                    id?.takeIf { it.isIptvNativeId() && (part == 1 || (season == 2 && part == 2)) }
                }
            }
        }.awaitAll().flatten().distinct().take(4)
    }
    val rows = coroutineScope {
        matches.map { id ->
            async {
                val payload = get("meta", id) ?: return@async emptyList()
                val meta = runCatching { MetaDetailsParser.parse(payload) }.getOrNull()
                    ?: return@async emptyList()
                if (meta.id != id) return@async emptyList()
                val nativeSeason = when {
                    violetPart(meta.name) == 1 && meta.enrichmentTmdbId in setOf(null, 313314) -> {
                        VerifiedSeriesRoutes.learn(meta)
                        season
                    }
                    season == 2 && violetPart(meta.name) == 2 &&
                        meta.enrichmentTmdbId in setOf(null, 338743) -> {
                        val seasons = meta.videos.mapNotNull { it.season }.filter { it > 0 }.distinct()
                        if (2 in seasons) 2 else seasons.singleOrNull() ?: return@async emptyList()
                    }
                    else -> return@async emptyList()
                }
                val video = meta.videos.singleOrNull { it.season == nativeSeason && it.episode == episode }
                    ?: return@async emptyList()
                val streams = get("stream", video.id) ?: return@async emptyList()
                val obj = runCatching { Json.parseToJsonElement(streams) as? JsonObject }.getOrNull()
                (obj?.get("streams") as? JsonArray).orEmpty().also { links ->
                    if (links.isNotEmpty()) {
                        VerifiedSeriesRoutes.learnVioletEpisode(parentId, originalSeason, id, nativeSeason, season, episode)
                    }
                }
            }
        }.awaitAll().flatten().distinct()
    }
    return JsonObject(mapOf("streams" to JsonArray(rows))).toString()
}
