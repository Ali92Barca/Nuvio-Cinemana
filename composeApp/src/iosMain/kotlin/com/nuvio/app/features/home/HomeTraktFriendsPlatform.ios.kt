// iOS port of the Android source; keep in sync with
// composeApp/src/androidMain/kotlin/com/nuvio/app/features/home/HomeTraktFriendsPlatform.android.kt
package com.nuvio.app.features.home

import com.nuvio.android.trakt.loadTraktFriendActivity
import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.trakt.TraktAuthRepository
import kotlinx.coroutines.CancellationException

internal actual suspend fun loadHomeTraktFriends(profileId: Int): List<HomeTraktFriend> {
    val headers = TraktAuthRepository.authorizedHeaders(profileId) ?: return emptyList()
    return loadTraktFriendActivity { path ->
        try {
            httpGetTextWithHeaders("https://api.trakt.tv/$path", headers).takeIf { it.isNotBlank() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }.orEmpty().map {
        HomeTraktFriend(it.friend, it.episode, it.watching, MetaPreview(
            id = it.id, type = if (it.series) "series" else "movie", name = it.title, poster = it.poster, banner = it.backdrop,
            releaseInfo = it.year?.toString(), genres = it.genres,
            imdbId = it.id.takeIf { id -> id.startsWith("tt") },
        ), slug = it.slug, avatar = it.avatar, timestamp = it.timestamp, tmdbId = it.tmdbId,
            episodeTitle = it.episodeTitle, season = it.season, episodeNumber = it.episodeNumber,
            episodeStill = it.episodeStill, year = it.year, rating = it.rating,
            runtimeMinutes = it.runtimeMinutes, genres = it.genres)
    }
}

private suspend fun friendRows(profileId: Int, path: String): org.json.JSONArray? {
    val headers = TraktAuthRepository.authorizedHeaders(profileId) ?: return null
    return try {
        org.json.JSONArray(httpGetTextWithHeaders("https://api.trakt.tv/$path", headers))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

internal actual suspend fun loadTraktFriendLists(profileId: Int, slug: String): List<TraktFriendList>? {
    if (!slug.matches(Regex("[a-zA-Z0-9_-]{1,128}"))) return null
    val rows = friendRows(profileId, "users/$slug/lists") ?: return null
    return (0 until rows.length()).mapNotNull { i ->
        val entry = rows.optJSONObject(i) ?: return@mapNotNull null
        val id = entry.optJSONObject("ids")?.optString("trakt")
            ?.takeIf { it.matches(Regex("[0-9]+")) } ?: return@mapNotNull null
        TraktFriendList(id, entry.optString("name").ifBlank { id })
    }
}

internal actual suspend fun loadTraktFriendListPage(profileId: Int, slug: String, listId: String, page: Int): TraktFriendListPage? {
    if (!slug.matches(Regex("[a-zA-Z0-9_-]{1,128}")) || page < 1) return null
    val section = listId.substringBefore(':')
    val filter = listId.substringAfter(':', "all").takeIf { it in setOf("all", "movies", "shows") } ?: return null
    val routes = when (section) {
        "history" -> listOf("history")
        "watched" -> if (filter == "all") listOf("watched/movies", "watched/shows") else listOf("watched/$filter")
        "watchlist" -> listOf("watchlist/$filter/added")
        "favorites" -> listOf("favorites/$filter/added")
        else -> if (section.matches(Regex("[0-9]+"))) listOf("lists/$section/items") else return null
    }
    val responses = routes.mapNotNull { route ->
        friendRows(profileId, "users/$slug/$route?extended=full,images&page=$page&limit=40")
    }
    if (responses.isEmpty()) return null
    val rows = org.json.JSONArray()
    for (response in responses) for (index in 0 until response.length()) rows.put(response.opt(index))
    val media = (0 until rows.length()).mapNotNull { i ->
        val item = rows.optJSONObject(i) ?: return@mapNotNull null
        val show = item.optJSONObject("show")
        val details = show ?: item.optJSONObject("movie") ?: return@mapNotNull null
        val ids = details.optJSONObject("ids") ?: return@mapNotNull null
        val imdb = ids.optString("imdb").takeIf { it.matches(Regex("tt[0-9]+")) }
        val id = imdb ?: ids.optInt("tmdb").takeIf { it > 0 }?.let { "tmdb:$it" } ?: return@mapNotNull null
        val title = details.optString("title").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        MetaPreview(id, if (show != null) "series" else "movie", title,
            poster = details.optJSONObject("images")?.optJSONArray("poster")?.optString(0)
                ?.takeIf { it.isNotBlank() }?.let { if (it.startsWith("https://")) it else "https://$it" }
                ?: imdb?.let { "https://images.metahub.space/poster/medium/$it/img" },
            // Keep the full identity so tap/long-press open the same details
            // and action sheet as a normal poster card.
            releaseInfo = details.optInt("year").takeIf { it > 0 }?.toString(),
            imdbId = imdb)
    }
    return TraktFriendListPage(media.distinctBy { it.id }, responses.any { it.length() >= 40 })
}

internal actual suspend fun loadTraktFriendPeople(profileId: Int, page: Int): List<TraktFriendPerson>? {
    if (page < 1) return null
    val rows = friendRows(profileId, "users/me/following?extended=full&page=$page&limit=40") ?: return null
    return (0 until rows.length()).mapNotNull { index ->
        val user = rows.optJSONObject(index)?.optJSONObject("user") ?: return@mapNotNull null
        val slug = user.optJSONObject("ids")?.optString("slug")
            ?.takeIf { it.matches(Regex("[a-zA-Z0-9_-]{1,128}")) } ?: return@mapNotNull null
        val name = user.optString("name").ifBlank { user.optString("username").ifBlank { slug } }
        val avatar = user.optJSONObject("images")?.optJSONObject("avatar")?.optString("full")
            ?.takeIf { it.startsWith("https://") }
        TraktFriendPerson(slug, name, avatar)
    }.distinctBy { it.slug }
}