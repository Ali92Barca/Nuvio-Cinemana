package com.nuvio.app.features.watchprogress

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

internal data class PlaybackWorkCoordinate(val id: String, val season: Int?, val episode: Int?)

private val uzakCanonicalIds = setOf(
    "tt34063491", "imdb:tt34063491", "tmdb:274556",
    "tmdb:tv:274556", "tmdb:series:274556", "tvdb:452840", "cinemana-series:1196261",
)
private const val uzakXtream = "xt_s_juxzgf_27735"
private const val uzakGhostVod = "ghostvod_series_27735_0"
/** Verified translated IPTV editions of Uzak Şehir. Both number episodes
 * cumulatively inside each season (S02 starts at 29, S03 at 64), so the
 * canonical episode is the native number minus the preceding seasons. */
internal val uzakNativeIds = setOf(uzakXtream, uzakGhostVod)
private val imdbQualified = Regex("imdb:(tt[0-9]+)")

internal fun verifiedPlaybackCoordinate(id: String, season: Int?, episode: Int?): PlaybackWorkCoordinate {
    if (id in uzakCanonicalIds) return PlaybackWorkCoordinate("tt34063491", season, episode)
    if (id in uzakNativeIds) {
        if (season == null && episode == null) return PlaybackWorkCoordinate("tt34063491", null, null)
        val layout = uzakXtreamLayout(season)
        // No upper bound: the verified season counts grow as episodes air
        // (S03E77 is canonical S03E14), so only the offset is fixed.
        if (episode != null && layout != null && episode > layout.first) {
            return PlaybackWorkCoordinate("tt34063491", season, episode - layout.first)
        }
    }
    val normal = imdbQualified.matchEntire(id)?.groupValues?.get(1) ?: id
    if (season == null && episode == null) {
        val movie = VerifiedMovieAliases.canonical(normal)
        if (movie != normal) return PlaybackWorkCoordinate(movie, null, null)
    }
    return VerifiedSeriesRoutes.canonical(PlaybackWorkCoordinate(normal, season, episode))
}

internal fun verifiedWatchedCoordinates(
    id: String,
    season: Int?,
    episode: Int?,
    movie: Boolean = false,
): Set<PlaybackWorkCoordinate> {
    val original = PlaybackWorkCoordinate(id, season, episode)
    val canonical = verifiedPlaybackCoordinate(id, season, episode)
    if (canonical.id != "tt34063491") {
        if (season != null && episode != null) return VerifiedSeriesRoutes.aliases(original)
        if (movie) {
            return VerifiedMovieAliases.aliases(canonical.id)
                .mapTo(linkedSetOf(original, canonical)) { PlaybackWorkCoordinate(it, null, null) }
        }
        if (VerifiedMovieAliases.canonical(id) != id.removePrefix("imdb:")) return setOf(original)
        return VerifiedSeriesRoutes.aliases(original) + original + canonical
    }
    val aliases = uzakCanonicalIds.mapTo(linkedSetOf(original, canonical)) {
        PlaybackWorkCoordinate(it, canonical.season, canonical.episode)
    }
    // Learned exact routes (CEE native numbering, other IPTV editions) are
    // aliases too; the special case must not hide them from checkmarks.
    aliases += VerifiedSeriesRoutes.aliases(original)
    val layout = uzakXtreamLayout(canonical.season)
    if (canonical.season == null && canonical.episode == null) {
        aliases += uzakNativeIds.map { PlaybackWorkCoordinate(it, null, null) }
    } else if (layout != null && canonical.episode != null && canonical.episode >= 1) {
        aliases += uzakNativeIds.map {
            PlaybackWorkCoordinate(it, canonical.season, layout.first + canonical.episode)
        }
    }
    return aliases
}

internal fun uzakXtreamLayout(season: Int?): Pair<Int, Int>? = when (season) {
    1 -> 0 to 28
    2 -> 28 to 35
    3 -> 63 to 13
    else -> null
}

/**
 * Mobile adaptation of the TV external/native movie identity graph.
 *
 * A native Cinemana, CEE or Xtream movie can be learned from IMDb, TMDB, or
 * both. IMDb is the preferred canonical identity; TMDB is used when IMDb is
 * not known yet, and later public links upgrade the projection to IMDb
 * without rewriting stored progress rows.
 */
internal object VerifiedMovieAliases {
    private val guard = SynchronizedObject()
    private val links = mutableMapOf<String, String>()
    private var loaded = false
    private val imdbPattern = Regex("tt[0-9]+")
    private val nativeMovie = Regex("(?:cee|cinemana):[0-9]+|xt_(?:v|m|vod)_[A-Za-z0-9]+_[0-9]+")
    private val tmdbMovie = Regex("tmdb:(?:movie:)?([0-9]+)")

    fun remember(nativeId: String, imdb: String?, tmdb: Int? = null) {
        if (!nativeMovie.matches(nativeId)) return
        rememberLinks(nativeId, imdb, tmdb)
    }

    fun rememberPublic(imdb: String, tmdb: Int?) {
        if (!imdbPattern.matches(imdb) || tmdb == null || tmdb <= 0) return
        rememberLinks(null, imdb, tmdb)
    }

    private fun rememberLinks(nativeId: String?, imdb: String?, tmdb: Int?) {
        val validImdb = imdb?.takeIf { imdbPattern.matches(it) }
        val validTmdb = tmdb?.takeIf { it > 0 }
        val canonical = validImdb ?: validTmdb?.let { "tmdb:movie:$it" } ?: return
        synchronized(guard) {
            load()
            if (nativeId != null) {
                val existing = links[nativeId]?.let { resolveLocked(it) }
                val upgradingTmdbOnly = validImdb != null && validTmdb != null &&
                    existing == "tmdb:movie:$validTmdb"
                if (existing != null && existing != resolveLocked(canonical) && !upgradingTmdbOnly) {
                    return@synchronized
                }
            }
            if (validImdb != null && validTmdb != null) {
                val existingPublic = links["tmdb:movie:$validTmdb"]?.let { resolveLocked(it) }
                if (existingPublic != null && existingPublic != validImdb &&
                    existingPublic != "tmdb:movie:$validTmdb") return@synchronized
            }
            var changed = false
            if (nativeId != null && links[nativeId] != canonical) {
                links[nativeId] = canonical
                changed = true
            }
            if (validTmdb != null) {
                for (key in listOf("tmdb:$validTmdb", "tmdb:movie:$validTmdb")) {
                    if (links[key] != canonical) {
                        links[key] = canonical
                        changed = true
                    }
                }
            }
            if (changed) {
                WatchProgressStorage.saveMovieAliases(
                    links.entries.joinToString("\n") { "${it.key}=${it.value}" },
                )
                VerifiedSeriesRoutes.notifyIdentityChanged()
            }
        }
    }

    fun canonical(id: String): String = synchronized(guard) {
        load()
        resolveLocked(id.removePrefix("imdb:"))
    }

    fun aliases(input: String): List<String> = synchronized(guard) {
        load()
        val canonical = resolveLocked(input.removePrefix("imdb:"))
        val result = linkedSetOf(input, canonical)
        for (key in links.keys) {
            if (resolveLocked(key) == canonical) result += key
        }
        if (imdbPattern.matches(canonical)) {
            result += "imdb:$canonical"
            for ((key, value) in links) {
                if (resolveLocked(value) != canonical) continue
                tmdbMovie.matchEntire(key)?.groupValues?.get(1)?.let { number ->
                    result += "tmdb:$number"
                    result += "tmdb:movie:$number"
                }
            }
        }
        tmdbMovie.matchEntire(canonical)?.groupValues?.get(1)?.let { number ->
            result += "tmdb:$number"
            result += "tmdb:movie:$number"
        }
        result.toList()
    }

    private fun resolveLocked(id: String): String {
        var current = id.removePrefix("imdb:")
        val visited = mutableSetOf<String>()
        while (visited.add(current)) {
            val next = links[current] ?: return current
            if (next == current) return current
            current = next.removePrefix("imdb:")
        }
        return current
    }

    private fun load() {
        if (loaded) return
        val raw = WatchProgressStorage.loadMovieAliases()
        loaded = true
        raw.orEmpty().lineSequence().forEach { row ->
            val key = row.substringBefore('=')
            val value = row.substringAfter('=', "")
            val validKey = nativeMovie.matches(key) || tmdbMovie.matches(key)
            val validValue = imdbPattern.matches(value) || value.matches(Regex("tmdb:movie:[0-9]+"))
            if (validKey && validValue) links[key] = value
        }
    }
}
