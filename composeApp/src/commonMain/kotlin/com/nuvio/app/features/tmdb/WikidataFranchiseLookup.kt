package com.nuvio.app.features.tmdb

import com.nuvio.app.features.addons.httpGetBytesWithHeaders
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.home.MetaPreview
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.time.TimeSource

internal object WikidataFranchiseLookup {
    val enabled = MutableStateFlow(true)
    val suggestNextMovie = MutableStateFlow(true)
    private val imdbId = Regex("tt[0-9]+")
    private val imdbUrl = Regex("https?://(?:www\\.)?imdb\\.com/title/(tt[0-9]+)(?:[/?#].*)?")
    private data class Collection(val name: String?, val items: List<MetaPreview>)
    private data class CacheEntry(val collection: Collection?, val started: kotlin.time.TimeMark)
    private val lock = Mutex()
    private val cache = linkedMapOf<String, CacheEntry>()

    suspend fun apply(
        meta: MetaDetails,
        language: String,
        resolveExternalId: suspend () -> String?,
    ): MetaDetails {
        if (!enabled.value || meta.collectionItems.size > 1) return meta
        val id = meta.id.removePrefix("imdb:").takeIf(imdbId::matches)
            ?: meta.links.firstNotNullOfOrNull { link -> imdbUrl.matchEntire(link.url)?.groupValues?.get(1) }
            ?: resolveExternalId()?.takeIf(imdbId::matches)
            ?: return meta
        val lang = language.substringBefore('-').takeIf { it.matches(Regex("[a-z]{2,3}")) } ?: "en"
        val key = "$id:$lang"
        val cached = lock.withLock { cache[key]?.takeIf { it.started.elapsedNow().inWholeSeconds < 600 } }
        val result = if (cached != null) cached.collection else {
            val loaded = try {
                withTimeout(8_000L) { fetch(id, lang) }
            } catch (_: TimeoutCancellationException) {
                return meta
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return meta
            }
            lock.withLock {
                cache[key] = CacheEntry(loaded, TimeSource.Monotonic.markNow())
                if (cache.size > 32) cache.remove(cache.keys.first())
            }
            loaded
        }
        return result?.let { meta.copy(collectionName = it.name, collectionItems = it.items) } ?: meta
    }

    private suspend fun fetch(imdb: String, language: String): Collection? {
        val sparql = """
            SELECT ?family ?familyLabel ?work ?workLabel ?imdb ?movie ?series (MIN(?date) AS ?released) WHERE {
              ?origin wdt:P345 "$imdb" .
              ?origin (wdt:P8345|wdt:P179) ?family .
              ?work (wdt:P8345|wdt:P179) ?family ; wdt:P345 ?imdb .
              OPTIONAL { ?work wdt:P4947 ?movie . }
              OPTIONAL { ?work wdt:P4983 ?series . }
              FILTER(BOUND(?movie) || BOUND(?series))
              OPTIONAL { ?work wdt:P577 ?date . }
              SERVICE wikibase:label { bd:serviceParam wikibase:language "$language,en". }
            } GROUP BY ?family ?familyLabel ?work ?workLabel ?imdb ?movie ?series
            ORDER BY ?released LIMIT 100
        """.trimIndent()
        val body = httpGetBytesWithHeaders(
            "https://query.wikidata.org/sparql?format=json&query=${sparql.encodeURLParameter()}",
            headers = mapOf(
                "Accept" to "application/sparql-results+json",
                "User-Agent" to "Nuvio-Cinemana-Mobile/1.0 (https://github.com/Ali92Barca/NuvioTV-Cinemana)",
            ),
            maxResponseBodyBytes = 1_000_000,
        ).decodeToString()
        val rows = Json.parseToJsonElement(body).jsonObject["results"]?.jsonObject
            ?.get("bindings")?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()
        val family = rows.firstOrNull { it.read("imdb") == imdb }?.read("family") ?: return null
        val matching = rows.filter { it.read("family") == family }
        val items = matching.mapNotNull { row ->
            val id = row.read("imdb")?.takeIf(imdbId::matches) ?: return@mapNotNull null
            val title = row.read("workLabel")?.takeUnless { it.matches(Regex("Q[0-9]+")) } ?: return@mapNotNull null
            val type = when {
                row.read("movie")?.toIntOrNull() != null -> "movie"
                row.read("series")?.toIntOrNull() != null -> "series"
                else -> return@mapNotNull null
            }
            val date = row.read("released")?.take(10)
            MetaPreview(
                id = id, type = type, name = title,
                poster = "https://images.metahub.space/poster/medium/$id/img",
                releaseInfo = date?.take(4), rawReleaseDate = date,
            )
        }.distinctBy { it.type to it.id }.sortedBy { it.rawReleaseDate ?: "9999" }
        return items.takeIf { it.size > 1 }?.let { Collection(matching.firstOrNull()?.read("familyLabel"), it) }
    }

    private fun JsonObject.read(key: String): String? =
        (get(key) as? JsonObject)?.get("value")?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
}