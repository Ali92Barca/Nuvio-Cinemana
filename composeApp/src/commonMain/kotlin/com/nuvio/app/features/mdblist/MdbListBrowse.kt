package com.nuvio.app.features.mdblist

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.home.MetaPreview
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class MdbBrowseList(val id: Long?, val name: String, val external: Boolean = false)
internal data class MdbBrowseCursor(val offset: Int? = null, val token: String? = null)
internal data class MdbBrowsePage(val items: List<MetaPreview>, val next: MdbBrowseCursor?)

private fun JsonObject.value(name: String) = (get(name) as? JsonPrimitive)?.takeUnless { it.toString() == "null" }?.content
private fun JsonObject.number(name: String) = value(name)?.toLongOrNull()?.takeIf { it > 0 }
private fun JsonArray?.objects() = orEmpty().mapNotNull { it as? JsonObject }

internal fun parseMdbBrowseLists(payload: String, external: Boolean = false): List<MdbBrowseList> {
    val root = Json.parseToJsonElement(payload)
    val rows = root as? JsonArray ?: (root as? JsonObject)?.get("lists") as? JsonArray
    return rows.objects().mapNotNull { row ->
        val id = row.number("id") ?: ((row["ids"] as? JsonArray)?.singleOrNull() as? JsonPrimitive)
            ?.content?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        val name = row.value("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        MdbBrowseList(id, name, external)
    }.distinctBy { it.id }
}

internal fun parseMdbBrowseItems(payload: String): MdbBrowsePage {
    val root = Json.parseToJsonElement(payload)
    val obj = root as? JsonObject
    val direct = root as? JsonArray ?: obj?.get("items") as? JsonArray
    val rows = if (direct != null) direct.objects().map { it to null } else
        ((obj?.get("movies") as? JsonArray).objects().map { it to "movie" } +
            (obj?.get("shows") as? JsonArray).objects().map { it to "show" })
    val items = rows.mapNotNull { (row, bucket) ->
        val type = when (row.value("mediatype") ?: row.value("type") ?: bucket) {
            "movie", "movies" -> "movie"
            "show", "shows", "series", "tv" -> "series"
            else -> return@mapNotNull null
        }
        val ids = row["ids"] as? JsonObject
        val imdb = (ids?.value("imdb") ?: row.value("imdb_id"))?.takeIf { it.matches(Regex("tt[0-9]+")) }
        val tmdb = ids?.number("tmdb") ?: row.number("id")
        val id = imdb ?: tmdb?.let { if (type == "movie") "tmdb:movie:$it" else "tmdb:tv:$it" } ?: return@mapNotNull null
        val title = (row.value("title") ?: row.value("name"))?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val poster = row.value("poster")?.let {
            when {
                it.startsWith("https://") -> it
                it.startsWith("/") && !it.startsWith("//") -> "https://image.tmdb.org/t/p/w500$it"
                else -> null
            }
        } ?: imdb?.let { "https://images.metahub.space/poster/medium/$it/img" }
        MetaPreview(id, type, title, poster = poster, releaseInfo = row.value("release_year") ?: row.value("year"))
    }.distinctBy { it.type to it.id }
    val pagination = obj?.get("pagination") as? JsonObject ?: obj
    val offset = pagination?.value("offset")?.toIntOrNull()?.takeIf { it >= 0 }
    val limit = pagination?.value("limit")?.toIntOrNull()?.takeIf { it > 0 }
    val total = pagination?.number("total")
    val nextOffset = if (offset != null && limit != null && offset <= Int.MAX_VALUE - limit) offset + limit else null
    val hasMore = pagination?.value("has_more")?.let { it == "true" }
        ?: (nextOffset != null && total != null && nextOffset < total)
    val token = pagination?.value("next_cursor")?.takeIf { it.isNotBlank() && it.length <= 1024 }
    val next = when {
        token != null -> MdbBrowseCursor(token = token)
        hasMore && nextOffset != null -> MdbBrowseCursor(offset = nextOffset)
        else -> null
    }
    return MdbBrowsePage(items, next)
}

internal class MdbListBrowseClient(private val apiKey: String) {
    private suspend fun get(path: String, query: String = ""): String? = try {
        httpGetTextWithHeaders("https://api.mdblist.com$path?apikey=${apiKey.encodeURLParameter()}$query", emptyMap())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    suspend fun lists(): List<MdbBrowseList> = coroutineScope {
        val own = async { listsFor("/lists/user", "&unified=false&sort=ranked") }
        val liked = async { listsFor("/lists/liked", "&limit=100") }
        val external = async { listsFor("/external/lists/user", external = true) }
        (own.await() + liked.await() + external.await()).distinctBy { it.external to it.id }
    }

    private suspend fun listsFor(path: String, query: String = "", external: Boolean = false) =
        get(path, query)?.let { runCatching { parseMdbBrowseLists(it, external) }.getOrNull() }.orEmpty()

    suspend fun page(list: MdbBrowseList, cursor: MdbBrowseCursor?): MdbBrowsePage? {
        val path = when {
            list.id == null -> "/watchlist/items"
            list.external -> "/external/lists/${list.id}/items"
            else -> "/lists/${list.id}/items"
        }
        val pageQuery = cursor?.token?.let { "&cursor=${it.encodeURLParameter()}" }
            ?: cursor?.offset?.let { "&offset=$it" }.orEmpty()
        return get(path, "&unified=true&limit=50&append_to_response=poster$pageQuery")?.let { runCatching { parseMdbBrowseItems(it) }.getOrNull() }
    }
}
