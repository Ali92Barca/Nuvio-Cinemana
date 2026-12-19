// iOS port of the Android source; keep in sync with
// composeApp/src/androidMain/kotlin/com/nuvio/android/trakt/TraktFriendsActivity.kt
package com.nuvio.android.trakt

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class TraktFriendActivity(
    val friend: String, val title: String, val id: String, val episode: String?,
    val series: Boolean, val watching: Boolean, val poster: String?,
    val backdrop: String?, val avatar: String?, val timestamp: String?, val tmdbId:String?=null, val slug: String? = null,
    // Richer card fields (TV parity + episode title): all optional so older payloads still parse.
    val episodeTitle: String? = null, val season: Int? = null, val episodeNumber: Int? = null,
    val episodeStill: String? = null, val year: Int? = null, val rating: Double? = null,
    val runtimeMinutes: Int? = null, val genres: List<String> = emptyList()
)

internal suspend fun loadTraktFriendActivity(request: suspend (String) -> String?): List<TraktFriendActivity>? =
    withContext(Dispatchers.Default) {
        // A historical activity feed is not an authoritative "watching now" snapshot.
        // Check followed accounts first on every refresh; use the feed only if that list is unavailable.
        val following = request("users/me/following?extended=full")?.asArray()
        if (following == null) {
            for (feed in listOf("friends", "following")) {
                val rows = request("users/me/$feed/activities?extended=full,images&page=1&limit=12")
                    ?.asArray()?.objects().orEmpty()
                val activity = rows.mapNotNull { it.activity(it.optJSONObject("user")) }
                if (activity.isNotEmpty()) return@withContext activity.distinctBy { it.friend }.map { it.copy(watching = false) }
            }
            return@withContext null
        }
        val people = following.objects().mapNotNull { it.optJSONObject("user") }
            .mapNotNull { user ->
                val slug = user.optJSONObject("ids")?.optString("slug")?.takeIf(SLUG::matches)
                    ?: user.optString("username").takeIf(SLUG::matches)
                slug?.let { it to user }
            }.distinctBy { it.first }.take(24)
        val permits = Semaphore(3)
        coroutineScope {
            people.map { (slug, user) -> async {
                permits.withPermit {
                    withTimeoutOrNull(8_000) {
                        val watching = request("users/$slug/watching?extended=full,images")
                            ?.let { runCatching { JSONObject(it) }.getOrNull() }?.activity(user, true)
                        watching ?: request("users/$slug/history?limit=1&extended=full,images")
                            ?.asArray()?.optJSONObject(0)?.activity(user)
                    }
                }
            } }.awaitAll().filterNotNull()
        }.sortedWith(compareByDescending<TraktFriendActivity> { it.watching }.thenByDescending { it.timestamp.orEmpty() })

    }

private val SLUG = Regex("[a-zA-Z0-9_-]{1,128}")
private val IMDB = Regex("tt[0-9]+")
private fun String.asArray() = runCatching { JSONArray(this) }.getOrNull()
private fun JSONArray.objects() = (0 until length()).mapNotNull(::optJSONObject)

private fun JSONObject.activity(user: JSONObject?, watching: Boolean = false): TraktFriendActivity? {
    val friend = user?.optString("name")?.takeIf { it.isNotBlank() }
        ?: user?.optString("username")?.takeIf { it.isNotBlank() } ?: return null
    val series = optJSONObject("show") != null
    val media = optJSONObject(if (series) "show" else "movie") ?: return null
    val ids = media.optJSONObject("ids") ?: return null
    val imdb = ids.optString("imdb").takeIf(IMDB::matches)
    val id = imdb ?: ids.optInt("tmdb").takeIf { it > 0 }?.let { "tmdb:$it" } ?: return null
    val title = media.optString("title").takeIf { it.isNotBlank() } ?: return null
    val episodeObject = optJSONObject("episode")
    val season = episodeObject?.optInt("season", -1)?.takeIf { it >= 0 }
    val episodeNumber = episodeObject?.optInt("number", -1)?.takeIf { it > 0 }
    val episode = if (season != null && episodeNumber != null) "S${season}E$episodeNumber" else null
    val episodeTitle = episodeObject?.stringOrNull("title")
    // Trakt's images extension carries the exact episode screenshot when available;
    // the UI falls back to cached/TMDB/addon episode stills, then the series backdrop.
    val episodeStill = episodeObject?.imageUrl("screenshot", "thumb", "fanart")
    val year = media.optInt("year", 0).takeIf { it > 0 }
    val rating = media.optDouble("rating", 0.0).takeIf { it > 0.0 }
    val runtimeMinutes = (episodeObject?.optInt("runtime", 0)?.takeIf { it > 0 }
        ?: media.optInt("runtime", 0).takeIf { it > 0 })
    val genres = media.optJSONArray("genres")?.let { array ->
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }.orEmpty().take(3)
    val isWatching = watching || optString("action") == "watching"
    val avatar = user?.optJSONObject("images")?.opt("avatar").let { image ->
        when (image) {
            is JSONObject -> image.stringOrNull("full")
            is JSONArray -> image.optString(0).takeIf { it.isNotBlank() }
            is String -> image
            else -> null
        }
    }?.let(::normalizeTraktImageUrl)
    val timestamp = if (isWatching) stringOrNull("started_at") else stringOrNull("watched_at")
    return TraktFriendActivity(
        friend, title, id, episode, series, isWatching,
        media.imageUrl("poster") ?: imdb?.let { "https://images.metahub.space/poster/medium/$it/img" },
        media.imageUrl("fanart", "background", "thumb")
            ?: imdb?.let { "https://images.metahub.space/background/medium/$it/img" },
        avatar, timestamp ?: stringOrNull("activity_at") ?: stringOrNull("created_at"),
        ids.optInt("tmdb").takeIf{it>0}?.toString(),
        user?.optJSONObject("ids")?.optString("slug")?.takeIf(SLUG::matches)
            ?: user?.optString("username")?.takeIf(SLUG::matches),
        episodeTitle = episodeTitle, season = season, episodeNumber = episodeNumber,
        episodeStill = episodeStill, year = year, rating = rating,
        runtimeMinutes = runtimeMinutes, genres = genres
    )
}

private fun JSONObject.stringOrNull(key: String): String? =
    (opt(key) as? String)?.takeIf { it.isNotBlank() }

private fun normalizeTraktImageUrl(url: String): String? = when {
    url.startsWith("https://") || url.startsWith("http://") -> url
    url.startsWith("//") -> "https:$url"
    '.' in url.substringBefore('/') -> "https://$url"
    else -> null
}

/** Trakt image values arrive as a string, an array of strings, or an object with a full/thumb URL. */
private fun JSONObject.imageUrl(vararg keys: String): String? {
    val images = optJSONObject("images") ?: return null
    for (key in keys) {
        val raw = when (val value = images.opt(key)) {
            is JSONArray -> value.optString(0).takeIf { it.isNotBlank() }
            is JSONObject -> value.stringOrNull("full") ?: value.stringOrNull("thumb")
            is String -> value.takeIf { it.isNotBlank() }
            else -> null
        }
        raw?.let(::normalizeTraktImageUrl)?.let { return it }
    }
    return null
}
