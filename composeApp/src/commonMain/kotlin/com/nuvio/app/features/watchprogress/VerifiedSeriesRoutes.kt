package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.details.MetaDetails
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Mobile adaptation of the TV shared-playback identity graph for series.
 *
 * Native Cinemana/CEE/IPTV identities are learned from verified metadata and
 * projected to one public work identity (IMDb when known, otherwise TMDB).
 * Exact episode routes are kept separately so editions whose numbering differs
 * from the public layout do not get merged by title or by a work-level alias.
 */
internal object VerifiedSeriesRoutes {
    private val lock = SynchronizedObject()
    private val routes = mutableMapOf<PlaybackWorkCoordinate, PlaybackWorkCoordinate>()
    private val reverseRoutes = mutableMapOf<PlaybackWorkCoordinate, MutableSet<PlaybackWorkCoordinate>>()
    private val publicIds = mutableMapOf<String, String>()
    private val workIds = mutableMapOf<String, String>()
    private val tmdbId = Regex("tmdb:(?:(?:tv|series):)?([0-9]+)")
    private val imdbId = Regex("tt[0-9]+")
    private val episodeLabel = Regex("(?i)S0*(\\d+)E0*(\\d+)")
    private var loaded = false
    val revision = kotlinx.coroutines.flow.MutableStateFlow(0)

    fun notifyIdentityChanged() {
        revision.value += 1
    }

    fun learnPublic(tmdb: Int, imdb: String) = synchronized(lock) {
        if (tmdb <= 0 || !imdbId.matches(imdb)) return@synchronized
        load()
        val key = "tmdb:tv:$tmdb"
        val existing = publicIds[key]
        if (existing == null) {
            publicIds[key] = imdb
            save()
        }
        // A conflicting public link is never allowed to join two histories.
    }

    fun learnWork(nativeId: String, imdb: String?, tmdb: Int?) = synchronized(lock) {
        load()
        learnWorkLocked(nativeId, imdb, tmdb)
    }

    private fun learnWorkLocked(nativeId: String, imdb: String?, tmdb: Int?): Boolean {
        val validImdb = imdb?.takeIf { imdbId.matches(it) }
        val validTmdb = tmdb?.takeIf { it > 0 }
        var changed = false
        if (validImdb != null && validTmdb != null) {
            val key = "tmdb:tv:$validTmdb"
            val existing = publicIds[key]
            if (existing != null && existing != validImdb) return false
            if (existing == null) {
                publicIds[key] = validImdb
                changed = true
            }
        }
        if (isPublicId(nativeId)) {
            if (changed) save()
            return true
        }
        val canonical = validImdb ?: validTmdb?.let { "tmdb:tv:$it" } ?: return false
        val existing = workIds[nativeId]
        if (existing != null && normalizeId(existing) != normalizeId(canonical)) return false
        if (existing == null) {
            workIds[nativeId] = canonical
            changed = true
        }
        if (changed) save()
        return true
    }

    /**
     * Learn exact native -> canonical episode routes for a verified external
     * layout (IPTV cumulative numbering, CEE merged seasons, ...). Existing
     * routes always win: a conflicting rematch must never join two histories.
     * Saving bumps [revision] so Home/Search/details checkmarks refresh
     * immediately when the link is learned.
     */
    fun learnExternalLayout(
        nativeId: String,
        imdb: String?,
        tmdb: Int?,
        pairs: List<Pair<Pair<Int, Int>, Pair<Int, Int>>>,
    ) = synchronized(lock) {
        load()
        if (isPublicId(nativeId)) return@synchronized
        if (!learnWorkLocked(nativeId, imdb, tmdb)) return@synchronized
        val canonicalId = imdb?.takeIf { imdbId.matches(it) }
            ?: tmdb?.takeIf { it > 0 }?.let { "tmdb:tv:$it" } ?: return@synchronized
        var changed = false
        for ((native, canonical) in pairs) {
            if (native.first < 1 || native.second < 1 ||
                canonical.first < 1 || canonical.second < 1) continue
            val key = PlaybackWorkCoordinate(nativeId, native.first, native.second)
            val target = PlaybackWorkCoordinate(canonicalId, canonical.first, canonical.second)
            val existing = routes[key]
            if (existing == null || isIdentityRoute(key, existing, target)) {
                if (existing != target) {
                    routes[key] = target
                    changed = true
                }
            }
        }
        if (changed) save()
    }

    fun learn(meta: MetaDetails) {
        if (meta.type !in setOf("tv", "series")) return
        val id = meta.id
        val imdb = meta.enrichmentImdbId?.takeIf { imdbId.matches(it) }
            ?: imdbId.find(id)?.value
        val tmdbFromMeta = meta.enrichmentTmdbId ?: tmdbId.find(id)?.groupValues?.get(1)?.toIntOrNull()
        if (id in uzakNativeIds) {
            // Verified translated IPTV editions (Better Stream / GhostVod):
            // the meta may carry no public id and numbers episodes
            // cumulatively (S03E77 = canonical S03E14). Learn the exact
            // routes so progress/checkmarks/CW merge with the Nuvio record
            // instead of only sharing stream links.
            val native = meta.videos.mapNotNull { video ->
                val season = video.season?.takeIf { it > 0 } ?: return@mapNotNull null
                val episode = video.episode?.takeIf { it > 0 } ?: return@mapNotNull null
                season to episode
            }
            val pairs = cumulativeLayoutPairs(native) ?: native.mapNotNull { (season, episode) ->
                val offset = uzakXtreamLayout(season)?.first ?: return@mapNotNull null
                if (episode > offset) (season to episode) to (season to episode - offset)
                else (season to episode) to (season to episode)
            }
            learnExternalLayout(id, "tt34063491", 274556, pairs)
            return
        }
        val wholeVioletNight = meta.name.trim() == "ليل البنفسج" &&
            meta.videos.any { it.season == 1 } && meta.videos.any { it.season == 2 }
        val violetPartTwo = meta.name.trim() in setOf("ليل البنفسج 2", "Violet Night 2") ||
            tmdbFromMeta == 338743
        val tmdb = if (wholeVioletNight) 313314 else tmdbFromMeta
        synchronized(lock) {
            load()
            if (violetPartTwo && tmdbFromMeta in setOf(null, 338743)) {
                // TV numbered-part proof, adapted for the known Violet Night
                // split: Nuvio/Better Stream may expose part two as its own
                // work with season one, while the whole work uses season two.
                var changed = false
                for (video in meta.videos) {
                    val episode = video.episode?.takeIf { it > 0 } ?: continue
                    if (video.season != 1) continue
                    val native = PlaybackWorkCoordinate(id, 1, episode)
                    val target = PlaybackWorkCoordinate("tmdb:tv:313314", 2, episode)
                    if (routes[native] == null) {
                        routes[native] = target
                        changed = true
                    }
                }
                if (changed) save()
                return@synchronized
            }
            if (!learnWorkLocked(id, imdb, tmdb)) return@synchronized
            if (isPublicId(id)) return@synchronized
            val canonicalId = imdb ?: tmdb?.let { "tmdb:tv:$it" } ?: return@synchronized
            // Cumulative native numbering (S02E29.., S03E64..) must route to
            // the reset canonical coordinate, not to the same numbers.
            val layoutPairs = cumulativeLayoutPairs(meta.videos.mapNotNull { video ->
                val season = video.season?.takeIf { it > 0 } ?: return@mapNotNull null
                val episode = video.episode?.takeIf { it > 0 } ?: return@mapNotNull null
                season to episode
            })?.toMap().orEmpty()
            var changed = false
            for (video in meta.videos) {
                val season = video.season?.takeIf { it > 0 } ?: continue
                val episode = video.episode?.takeIf { it > 0 } ?: continue
                val canonical = layoutPairs[season to episode] ?: (season to episode)
                val label = episodeLabel.find(video.title.orEmpty())
                if (label != null &&
                    (label.groupValues[1].toIntOrNull() to label.groupValues[2].toIntOrNull()) !=
                    (season to episode) &&
                    (label.groupValues[1].toIntOrNull() to label.groupValues[2].toIntOrNull()) !=
                    canonical) continue
                val native = PlaybackWorkCoordinate(id, season, episode)
                val target = PlaybackWorkCoordinate(canonicalId, canonical.first, canonical.second)
                val existing = routes[native]
                if (existing == null || isIdentityRoute(native, existing, target)) {
                    if (existing != target) {
                        routes[native] = target
                        changed = true
                    }
                }
                // Conflicting provider rematches must never silently join two
                // watch histories, so an existing exact route always wins.
            }
            if (changed) save()
        }
    }

    fun learnVioletEpisode(
        parentId: String?, originalSeason: Int, nativeId: String, nativeSeason: Int, season: Int, episode: Int,
    ) = synchronized(lock) {
        load()
        val canonical = PlaybackWorkCoordinate("tmdb:tv:313314", season, episode)
        var changed = routes.put(PlaybackWorkCoordinate(nativeId, nativeSeason, episode), canonical) != canonical
        if (!parentId.isNullOrBlank() && parentId != canonical.id) {
            val key = PlaybackWorkCoordinate(parentId.removePrefix("imdb:"), originalSeason, episode)
            changed = (routes.put(key, canonical) != canonical) || changed
        }
        if (changed) save()
    }

    /** An earlier identity-shaped route (same numbers, same work) learned
     * before the numbering conversion was known may be corrected by a later
     * verified remap of the same work; any other conflict keeps the first. */
    private fun isIdentityRoute(
        key: PlaybackWorkCoordinate,
        existing: PlaybackWorkCoordinate,
        target: PlaybackWorkCoordinate,
    ): Boolean = existing.season == key.season && existing.episode == key.episode &&
        normalizeId(existing.id) == normalizeId(target.id) &&
        normalize(existing) != normalize(target)

    fun canonical(input: PlaybackWorkCoordinate): PlaybackWorkCoordinate = synchronized(lock) {
        load()
        canonicalLocked(input)
    }

    private fun canonicalLocked(input: PlaybackWorkCoordinate): PlaybackWorkCoordinate {
        routes[input]?.let { return normalize(it) }
        val work = workIds[input.id]
        return if (work != null) normalize(input.copy(id = work)) else normalize(input)
    }

    fun aliases(input: PlaybackWorkCoordinate): Set<PlaybackWorkCoordinate> = synchronized(lock) {
        load()
        val target = canonicalLocked(input)
        buildSet {
            add(input)
            add(target)
            addAll(reverseRoutes[target].orEmpty())
            for ((nativeId, canonicalId) in workIds) {
                if (normalizeId(canonicalId) != target.id) continue
                val native = PlaybackWorkCoordinate(nativeId, target.season, target.episode)
                val exact = routes[native]
                if (exact == null || normalize(exact) == target) add(native)
            }
            addAll(publicVariants(target))
        }
    }

    private fun publicVariants(target: PlaybackWorkCoordinate): Set<PlaybackWorkCoordinate> = buildSet {
        val tmdbNumber = tmdbId.matchEntire(target.id)?.groupValues?.get(1)
        val numbers = if (tmdbNumber != null) listOf(tmdbNumber) else
            publicIds.filterValues { it == target.id }.keys.map { it.substringAfterLast(':') }
        for (number in numbers) {
            add(target.copy(id = "tmdb:$number"))
            add(target.copy(id = "tmdb:tv:$number"))
            add(target.copy(id = "tmdb:series:$number"))
            publicIds["tmdb:tv:$number"]?.let { imdb ->
                add(target.copy(id = imdb))
                add(target.copy(id = "imdb:$imdb"))
            }
        }
        if (imdbId.matches(target.id)) add(target.copy(id = "imdb:" + target.id))
    }

    private fun isPublicId(id: String): Boolean =
        id.startsWith("tt") || id.startsWith("tmdb:") || id.startsWith("imdb:")

    private fun normalizeId(id: String): String {
        val number = tmdbId.matchEntire(id)?.groupValues?.get(1)
        val normalized = if (number == null) id.removePrefix("imdb:") else "tmdb:tv:$number"
        return publicIds[normalized] ?: normalized
    }

    private fun normalize(input: PlaybackWorkCoordinate): PlaybackWorkCoordinate =
        input.copy(id = normalizeId(input.id))

    private fun load() {
        if (loaded) return
        loaded = true
        WatchProgressStorage.loadSeriesRoutes().orEmpty().lineSequence().forEach { line ->
            val fields = line.split('\t')
            when (fields.size) {
                2 -> publicIds[fields[0]] = fields[1]
                3 -> workIds[fields[0]] = fields[1]
                4, 6 -> {
                    val season = fields[1].toIntOrNull() ?: return@forEach
                    val episode = fields[2].toIntOrNull() ?: return@forEach
                    routes[PlaybackWorkCoordinate(fields[0], season, episode)] =
                        PlaybackWorkCoordinate(
                            fields[3],
                            fields.getOrNull(4)?.toIntOrNull() ?: season,
                            fields.getOrNull(5)?.toIntOrNull() ?: episode,
                        )
                }
            }
        }
        rebuildReverse()
    }

    private fun rebuildReverse() {
        reverseRoutes.clear()
        for ((native, target) in routes) {
            reverseRoutes.getOrPut(normalize(target)) { mutableSetOf() }.add(native)
        }
    }

    private fun save() {
        rebuildReverse()
        WatchProgressStorage.saveSeriesRoutes(buildString {
            for ((key, id) in publicIds) appendLine(listOf(key, id).joinToString("\t"))
            for ((native, canonical) in workIds) {
                appendLine(listOf(native, canonical, "series").joinToString("\t"))
            }
            for ((key, target) in routes) {
                appendLine(
                    listOf(key.id, key.season, key.episode, target.id, target.season, target.episode)
                        .joinToString("\t"),
                )
            }
        })
        revision.value += 1
    }
}

internal fun projectSeriesRouteProgress(
    meta: MetaDetails, entries: List<WatchProgressEntry>,
): Map<String, WatchProgressEntry> {
    if (meta.type != "series" && meta.type != "tv") return emptyMap()
    val index = mutableMapOf<PlaybackWorkCoordinate, WatchProgressEntry>()
    for (entry in entries) {
        if (!entry.isEpisode) continue
        val coordinate = verifiedPlaybackCoordinate(entry.parentMetaId, entry.seasonNumber, entry.episodeNumber)
        val old = index[coordinate]
        if (old == null || entry.isFresherThan(old)) index[coordinate] = entry
    }
    return buildMap {
        for (video in meta.videos) {
            val coordinate = verifiedPlaybackCoordinate(meta.id, video.season, video.episode)
            index[coordinate]?.let { put(video.id, it) }
        }
    }
}
