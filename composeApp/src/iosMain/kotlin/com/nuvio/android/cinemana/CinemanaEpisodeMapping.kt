// iOS port of the Android provider source; keep in sync with
// composeApp/src/androidMain/kotlin/com/nuvio/android/cinemana/CinemanaEpisodeMapping.kt
package com.nuvio.android.cinemana

import com.nuvio.android.IosText


/**
 * Pure normalization for merging Cinemana series/episodes with TMDB metadata.
 * Stream selection must always resolve to [videoId], never a TMDB ID.
 */
object CinemanaEpisodeMapping {
    data class EpisodeRef(
        val videoId: String,
        val season: Int,
        val episode: Int,
        val title: String
    )
    data class TmdbEpisode(val season: Int, val episode: Int, val title: String)

    fun merge(
        seasonEndpoint: List<EpisodeRef>,
        searchFallback: List<EpisodeRef>,
        tmdbEpisodes: List<TmdbEpisode> = emptyList()
    ): List<EpisodeRef> {
        val byVideoId = linkedMapOf<String, EpisodeRef>()
        for (entry in seasonEndpoint + searchFallback) {
            if (!validId(entry.videoId) || entry.season < 1 || entry.episode < 1) continue
            if (entry.videoId !in byVideoId) byVideoId[entry.videoId] = entry
        }
        val officialTitles = tmdbEpisodes.associateBy { it.season to it.episode }
        return byVideoId.values.map { item ->
            val official = officialTitles[item.season to item.episode]
            if (official != null && official.title.isNotBlank())
                item.copy(title = official.title)
            else item
        }.sortedWith(compareBy(EpisodeRef::season, EpisodeRef::episode, EpisodeRef::videoId))
    }

    /** The title identity is already resolved. Equal total counts use source order. */
    fun matchEpisodeCount(episodes: List<EpisodeRef>, seasonCounts: Map<Int, Int>): List<EpisodeRef>? {
        val counts = seasonCounts.filterKeys { it > 0 }.sortedByKey()
        if (counts.isEmpty() || counts.values.any { it <= 0 } ||
            counts.values.sum() != episodes.size || episodes.isEmpty() ||
            episodes.map { it.videoId }.distinct().size != episodes.size ||
            episodes.map { it.season to it.episode }.distinct().size != episodes.size
        ) return null
        val official = counts.flatMap { (season, count) -> (1..count).map { season to it } }
        return episodes.sortedWith(compareBy(EpisodeRef::season, EpisodeRef::episode)).zip(official) { source, target ->
            source.copy(season = target.first, episode = target.second)
        }
    }

    fun sharedEpisodeLayout(
        episodes: List<EpisodeRef>,
        seasonCounts: Map<Int, Int>,
        originalLanguage: String?
    ): List<EpisodeRef>? = matchEpisodeCount(episodes, seasonCounts)
        ?: if (originalLanguage == "ar") normalizeContinuous(episodes, seasonCounts) else null

    /** Original Turkish audio, with work identity already verified: an available
     * contiguous prefix need not wait for every planned TMDB episode or its runtime. */
    fun translatedTurkishPrefix(episodes: List<EpisodeRef>, seasonCounts: Map<Int, Int>): List<EpisodeRef>? {
        val counts = seasonCounts.filterKeys { it > 0 }.sortedByKey()
        if (episodes.isEmpty() || counts.isEmpty() || counts.keys.toList() != (1..counts.size).toList() ||
            counts.values.any { it <= 0 } || episodes.map { it.videoId }.distinct().size != episodes.size ||
            episodes.any { !validId(it.videoId) } || episodes.size > counts.values.sum()) return null
        val normalized = normalizeContinuous(episodes, counts)
        val coordinates = normalized.map { it.season to it.episode }.sortedWith(compareBy({ it.first }, { it.second }))
        val expected = counts.flatMap { (season, count) -> (1..count).map { season to it } }.take(episodes.size)
        return normalized.takeIf { coordinates == expected }
    }

    /**
     * Convert a merged-season layout onto the canonical season structure:
     * fewer native seasons than canonical (e.g. CEE shows Uzak Şehir in 2
     * seasons, Cinemana/TMDB in 3), every native season boundary landing
     * exactly on a canonical boundary, episodes contiguous in source order
     * (reset or cumulative numbering inside each native season). Mapping is
     * by source position, so a partial last season is fine. A single native
     * season spanning several canonical seasons is rejected: with no
     * internal boundary it is indistinguishable from a recut edition.
     * Already-correct layouts map to themselves.
     */
    fun prefixEpisodeLayout(
        episodes: List<EpisodeRef>,
        seasonCounts: Map<Int, Int>
    ): List<EpisodeRef>? {
        val counts = seasonCounts.filterKeys { it > 0 }.sortedByKey()
        if (episodes.isEmpty() || counts.isEmpty() ||
            counts.keys.toList() != (1..counts.size).toList() ||
            counts.values.any { it <= 0 } ||
            episodes.size > counts.values.sum() ||
            episodes.map { it.videoId }.distinct().size != episodes.size ||
            episodes.map { it.season to it.episode }.distinct().size != episodes.size ||
            episodes.any { !validId(it.videoId) || it.season < 1 || it.episode < 1 }
        ) return null
        val groups = episodes.groupBy { it.season }.sortedByKey()
        if (groups.size < 2 || groups.keys.toList() != (1..groups.size).toList()) return null
        val canonicalBoundaries = counts.values
            .runningReduce { total, count -> total + count }
            .dropLast(1)
            .toSet()
        val ordered = mutableListOf<EpisodeRef>()
        var sourceCumulative = 0
        for ((index, entry) in groups.entries.withIndex()) {
            val group = entry.value.sortedBy { it.episode }
            val numbers = group.map { it.episode }
            if (numbers != (numbers.first() until numbers.first() + numbers.size).toList()) {
                return null
            }
            if (numbers.first() != 1 && numbers.first() != sourceCumulative + 1) return null
            ordered += group
            sourceCumulative += group.size
            if (index < groups.size - 1 && sourceCumulative !in canonicalBoundaries) return null
        }
        val canonical = counts.flatMap { (season, count) -> (1..count).map { season to it } }
        return ordered.zip(canonical.take(ordered.size)) { source, target ->
            source.copy(season = target.first, episode = target.second)
        }
    }

    /** Convert continuous episode numbering when source positions and verified
     * TMDB season boundaries agree. */
    fun normalizeContinuous(episodes: List<EpisodeRef>, seasonCounts: Map<Int, Int>): List<EpisodeRef> {
        if (episodes.isEmpty()) return episodes

        val counts = seasonCounts.filterKeys { it > 0 }.sortedByKey()
        if (counts.size < 2 ||
            counts.keys.toList() != (1..counts.size).toList() ||
            counts.values.any { it <= 0 } ||
            episodes.size > counts.values.sum()
        ) return episodes

        val numbers = episodes.map { it.episode }
        val absolute =
            numbers.toSet().size == numbers.size &&
            numbers.minOrNull() == 1 &&
            numbers.maxOrNull() == numbers.size

        val sourceGroups = episodes.groupBy { it.season }.sortedByKey()
        val sourceSeasons = sourceGroups.keys.toList()
        val orderedGroups = sourceGroups.values.toList()
        val officialBoundaries = counts.values
            .runningReduce { total, count -> total + count }
            .dropLast(1)
            .toSet()

        var cumulative = 0
        val resettingAligned =
            !absolute &&
            sourceSeasons.size >= 2 &&
            sourceSeasons == (1..sourceSeasons.size).toList() &&
            orderedGroups.first().size > counts.getValue(1) &&
            orderedGroups.all { group ->
                val groupNumbers = group.map { it.episode }
                groupNumbers.toSet().size == group.size &&
                groupNumbers.minOrNull() == 1 &&
                groupNumbers.maxOrNull() == group.size
            } &&
            orderedGroups.dropLast(1).all { group ->
                cumulative += group.size
                cumulative in officialBoundaries
            }

        // TV also maps sparse absolute episode numbers when the provider labels all rows season one.
        val sparseSeasonOne = sourceSeasons == listOf(1) &&
            numbers.all { it in 1..counts.values.sum() } &&
            numbers.toSet().size == numbers.size

        // A verified original edition can contain a complete absolute-numbered prefix,
        // a reset at a season boundary, and sparse absolute rows after the reset.
        val hybrid = if (sourceSeasons == listOf(1, 2)) {
            val first = sourceGroups.getValue(1).map { it.episode }.toSet()
            val reset = sourceGroups.getValue(2)
            val boundary = officialBoundaries.lastOrNull { it > counts.getValue(1) && (1..it).all(first::contains) }
            if (boundary != null && first.size == sourceGroups.getValue(1).size &&
                reset.map { it.episode }.sorted() == (1..reset.size).toList() &&
                first.none { it in (boundary + 1)..(boundary + reset.size) } &&
                first.all { it in 1..counts.values.sum() } && boundary + reset.size <= counts.values.sum()
            ) episodes.map { it to if (it.season == 2) boundary + it.episode else it.episode }
            else null
        } else null

        if (!absolute && !resettingAligned && !sparseSeasonOne && hybrid == null) return episodes

        val positioned = hybrid ?: if (absolute || sparseSeasonOne) {
            episodes.map { it to it.episode }
        } else {
            episodes.sortedWith(
                compareBy(EpisodeRef::season, EpisodeRef::episode, EpisodeRef::videoId)
            ).mapIndexed { index, entry -> entry to index + 1 }
        }

        if (positioned.maxOf { it.second } <= counts.getValue(1)) return episodes

        return positioned.map { (entry, absoluteNumber) ->
            var remaining = absoluteNumber
            var result = entry
            for ((season, count) in counts) {
                if (remaining <= count) {
                    result = entry.copy(season = season, episode = remaining)
                    break
                }
                remaining -= count
            }
            result
        }
    }

    fun rootlessSeriesKey(title: String, year: String?): String =
        normalizeTitle(title) + "|" + (year ?: "")

    fun normalizeTitle(title: String): String = IosText.normalizeNfkd(title)
        .replace(Regex("[\\p{M}ـ]"), "")
        .lowercase().replace('ı', 'i')
        .replace(Regex("[أإآٱ]"), "ا").replace('ى', 'ي').replace('ة', 'ه')
        .map { char ->
            when (char) {
                in '٠'..'٩' -> '0' + (char - '٠')
                in '۰'..'۹' -> '0' + (char - '۰')
                else -> char
            }
        }.joinToString("").replace("&", " and ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        .replace(Regex("\\s+"), " ")

    /** TreeMap stand-in: same iteration order, insertion-ordered map. */
    private fun <K : Comparable<K>, V> Map<K, V>.sortedByKey(): Map<K, V> =
        entries.sortedBy { it.key }.associate { it.key to it.value }

    private fun validId(id: String) = id.isNotBlank() && id.all(Char::isDigit)
}
