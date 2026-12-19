package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.addons.httpGetText
import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.tmdb.TmdbSettingsRepository
import com.nuvio.app.features.tmdb.buildTmdbUrl
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Mobile adaptation of the TV ExternalAddonBridge identity feeder.
 *
 * External IPTV add-ons (Better Stream, GhostVod, ...) often expose a series
 * under a private native id with no IMDb/TMDB id in the meta, an edition
 * label in the title («AR-TR-S – Uzak Şehir (2024)») and cumulative episode
 * numbering (S03E77 for canonical S03E14). Opening such a title must still
 * feed the unified identity graph, otherwise progress, watched checkmarks
 * and Continue Watching stay split from the Nuvio/Cinemana/CEE record even
 * though the stream links are shared.
 *
 * A title alone is never proof (TV ExternalAddonTitleMatcher policy): the
 * cleaned title must match exactly one TMDB series (name or original name,
 * year within one when known) and the native episode layout must map onto
 * the TMDB season counts. Only then are exact native -> canonical episode
 * routes learned, which also re-interprets progress/checkmarks recorded
 * under the native numbering before the link existed.
 */
internal object ExternalSeriesIdentity {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val attemptLock = SynchronizedObject()
    private val attempted = mutableSetOf<String>()

    /** Fire-and-forget: details must not wait on TMDB. Learning bumps
     * [VerifiedSeriesRoutes.revision], which Home/Search/details collect, so
     * checkmarks and Continue Watching refresh as soon as the link lands. */
    fun learnAsync(meta: MetaDetails) {
        if (!shouldAttempt(meta)) return
        val key = "${meta.id}|${meta.name}|${meta.videos.size}"
        val fresh = synchronized(attemptLock) {
            if (attempted.size > 256) attempted.clear()
            attempted.add(key)
        }
        if (!fresh) return
        scope.launch {
            try {
                withTimeoutOrNull(20_000) { learn(meta) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Identity learning is best-effort; playback never depends on it.
            }
        }
    }

    internal fun shouldAttempt(meta: MetaDetails): Boolean {
        if (meta.type !in setOf("series", "tv")) return false
        if (meta.videos.none { (it.season ?: 0) > 0 && (it.episode ?: 0) > 0 }) return false
        if (meta.enrichmentImdbId != null || meta.enrichmentTmdbId != null) return false
        val id = meta.id
        if (id in uzakNativeIds) return false // verified special case in learn()
        return !id.startsWith("tt") && !id.startsWith("imdb:") && !id.startsWith("tmdb:") &&
            !id.startsWith("cee:") && !id.startsWith("cinemana")
    }

    private suspend fun learn(meta: MetaDetails) {
        TmdbSettingsRepository.ensureLoaded()
        val settings = TmdbSettingsRepository.snapshot()
        val apiKey = settings.apiKey.trim().takeIf(String::isNotBlank) ?: return
        val cleaned = cleanExternalSeriesTitle(meta.name)
        if (cleaned.title.length < 2) return
        // A numbered part («… 2») is a separate edition until proven otherwise
        // (TV splitPart policy); never merge it by title alone.
        val lastToken = cleaned.title.substringAfterLast(' ').toIntOrNull()
        if (lastToken != null && lastToken > 1) return
        val wanted = normalizeExternalTitle(cleaned.title)
        if (wanted.isEmpty()) return

        val locales = listOf(settings.language, "en-US", "ar-SA", "tr-TR")
            .filter(String::isNotBlank).distinctBy { it.substringBefore('-') }
        val candidates = linkedMapOf<Int, Int?>() // tmdb id -> first air year
        for (locale in locales) {
            val payload = runCatching {
                httpGetText(
                    buildTmdbUrl(
                        endpoint = "search/tv",
                        apiKey = apiKey,
                        query = mapOf(
                            "query" to cleaned.title,
                            "language" to locale,
                            "include_adult" to "false",
                        ),
                    ),
                )
            }.getOrNull() ?: continue
            val results = (Json.parseToJsonElement(payload) as? JsonObject)
                ?.get("results") as? JsonArray ?: continue
            for (row in results) {
                val item = row as? JsonObject ?: continue
                val id = (item["id"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 } ?: continue
                val names = listOf(item.text("name"), item.text("original_name"))
                if (names.none { it != null && normalizeExternalTitle(it) == wanted }) continue
                val year = item.text("first_air_date")?.take(4)?.toIntOrNull()
                if (cleaned.year != null && year != null &&
                    kotlin.math.abs(cleaned.year - year) > 1
                ) continue
                if (id !in candidates) candidates[id] = year
            }
        }
        // Identically named editions cannot be told apart by title + year.
        val tmdbId = candidates.keys.singleOrNull() ?: return

        val detailsPayload = runCatching {
            httpGetText(
                buildTmdbUrl(
                    endpoint = "tv/$tmdbId",
                    apiKey = apiKey,
                    query = mapOf(
                        "language" to "en-US",
                        "append_to_response" to "external_ids",
                    ),
                ),
            )
        }.getOrNull() ?: return
        val details = Json.parseToJsonElement(detailsPayload) as? JsonObject ?: return
        if ((details["id"] as? JsonPrimitive)?.intOrNull != tmdbId) return
        val detailNames = listOf(details.text("name"), details.text("original_name"))
        if (detailNames.none { it != null && normalizeExternalTitle(it) == wanted }) return
        val detailYear = details.text("first_air_date")?.take(4)?.toIntOrNull()
        if (cleaned.year != null && detailYear != null &&
            kotlin.math.abs(cleaned.year - detailYear) > 1
        ) return
        val seasonCounts = ((details["seasons"] as? JsonArray).orEmpty()).mapNotNull { row ->
            val season = row as? JsonObject ?: return@mapNotNull null
            val number = (season["season_number"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val count = (season["episode_count"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            if (number > 0 && count > 0) number to count else null
        }.toMap()
        val imdb = (details["external_ids"] as? JsonObject)?.text("imdb_id")
            ?.takeIf { it.matches(Regex("tt[0-9]+")) }
        val native = meta.videos.mapNotNull { video ->
            val season = video.season?.takeIf { it > 0 } ?: return@mapNotNull null
            val episode = video.episode?.takeIf { it > 0 } ?: return@mapNotNull null
            season to episode
        }
        val pairs = externalLayoutPairs(native, seasonCounts) ?: return
        VerifiedSeriesRoutes.learnExternalLayout(meta.id, imdb, tmdbId, pairs)
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
}

internal data class CleanedExternalTitle(val title: String, val year: Int?)

private val editionTokens = setOf(
    "ar", "tr", "en", "fa", "iq", "irq", "s", "d", "multi", "hd", "fhd", "4k",
    "sub", "subs", "dub", "vostfr", "ara", "tur", "eng",
)
private val editionWords = setOf(
    "مترجم", "مترجمة", "مترجمه", "مدبلج", "مدبلجة", "مدبلجه",
    "translated", "dubbed", "subtitled", "subtitle", "subtitles",
)
private val yearPattern = Regex("""\((19\d\d|20\d\d)\)""")
private val bracketPattern = Regex("""\[[^\]]*]""")
private val segmentSeparators = listOf(" - ", " – ", " — ", " | ", ": ")

/** «AR-TR-S – Uzak Şehir (2024)» -> («Uzak Şehir», 2024). Edition prefixes are
 * only dropped when every token is a known language/edition marker, so a real
 * title containing a dash is kept whole. */
internal fun cleanExternalSeriesTitle(raw: String): CleanedExternalTitle {
    var value = raw.trim()
    val year = yearPattern.find(value)?.groupValues?.get(1)?.toIntOrNull()
    value = yearPattern.replace(value, " ")
    value = bracketPattern.replace(value, " ")
    var changed = true
    while (changed) {
        changed = false
        for (separator in segmentSeparators) {
            val head = value.substringBefore(separator, "")
            val tail = value.substringAfter(separator, "")
            if (tail.isNotBlank() && isEditionSegment(head)) {
                value = tail.trim()
                changed = true
                break
            }
            if (head.isNotBlank() && tail.isNotBlank() && isEditionSegment(tail)) {
                value = head.trim()
                changed = true
                break
            }
        }
    }
    val words = value.split(Regex("""\s+""")).filter { word ->
        word.isNotBlank() && word.lowercase().trim('-', '–', '—', '|', ':') !in editionWords
    }
    return CleanedExternalTitle(
        title = words.joinToString(" ").trim(' ', '-', '–', '—', '|', ':', ','),
        year = year,
    )
}

private fun isEditionSegment(segment: String): Boolean {
    val tokens = segment.lowercase().split(Regex("""[-|\s]+""")).filter(String::isNotBlank)
    return tokens.isNotEmpty() && tokens.all { it in editionTokens || it in editionWords }
}

/** Fold script/diacritic variants so «Uzak Şehir», "UZAK SEHIR" and Arabic
 * ة/ه, ى/ي spellings compare equal; punctuation becomes spacing. */
internal fun normalizeExternalTitle(value: String): String {
    val folded = buildString {
        for (char in value.lowercase()) {
            when (char) {
                'ş' -> append('s')
                'ı', 'i', 'î', 'ï' -> append('i')
                'ğ' -> append('g')
                'ü', 'û' -> append('u')
                'ö', 'ô' -> append('o')
                'ç' -> append('c')
                'â', 'à', 'á', 'ä' -> append('a')
                'ê', 'è', 'é', 'ë' -> append('e')
                'أ', 'إ', 'آ', 'ٱ' -> append('ا')
                'ة' -> append('ه')
                'ى' -> append('ي')
                'ؤ' -> append('و')
                'ئ' -> append('ي')
                in '٠'..'٩' -> append('0' + (char - '٠'))
                in '\u064B'..'\u065F', '\u0670', '\u0640' -> Unit
                in '\u0300'..'\u036F' -> Unit
                else -> append(char)
            }
        }
    }
    return folded.replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
        .replace(Regex("""\s+"""), " ")
}

/**
 * Map native episode coordinates onto the canonical (TMDB) season layout.
 * Returns native -> canonical pairs, or null when the layout cannot be
 * proven. Accepted shapes, mirroring TV ExternalEpisodeNumbering:
 *  - per-season reset numbering (identity), possibly partial;
 *  - per-season cumulative numbering (S03E64.. for canonical S03E01..);
 *  - merged seasons: fewer native seasons whose boundaries land exactly on
 *    canonical season boundaries, episodes in source order (2 -> 3 seasons).
 * A single native season spanning several canonical seasons is rejected:
 * without an internal boundary it is indistinguishable from a recut edition.
 */
internal fun externalLayoutPairs(
    native: List<Pair<Int, Int>>,
    seasonCounts: Map<Int, Int>,
): List<Pair<Pair<Int, Int>, Pair<Int, Int>>>? {
    val counts = seasonCounts.filterKeys { it > 0 }.entries
        .sortedBy { it.key }.associate { it.key to it.value }
    if (native.isEmpty() || counts.isEmpty() || counts.values.any { it <= 0 }) return null
    if (counts.keys.toList() != (1..counts.size).toList()) return null
    if (native.distinct().size != native.size) return null
    if (native.any { it.first < 1 || it.second < 1 }) return null
    val groups = native.groupBy({ it.first }, { it.second })
        .mapValues { it.value.sorted() }.entries
        .sortedBy { it.key }.associate { it.key to it.value }
    if (groups.values.any { episodes ->
            episodes != (episodes.first() until episodes.first() + episodes.size).toList()
        }
    ) return null

    // Per-season reset or cumulative numbering.
    val perSeason = mutableListOf<Pair<Pair<Int, Int>, Pair<Int, Int>>>()
    var perSeasonOk = true
    for ((season, episodes) in groups) {
        val count = counts[season]
        if (count == null || episodes.size > count) {
            perSeasonOk = false
            break
        }
        val canonicalOffset = counts.entries.filter { it.key < season }.sumOf { it.value }
        val offset = when (episodes.first()) {
            1 -> 0
            canonicalOffset + 1 -> canonicalOffset
            else -> {
                perSeasonOk = false
                break
            }
        }
        if (offset == canonicalOffset && offset != 0 && episodes.first() == 1) {
            perSeasonOk = false
            break
        }
        episodes.forEach { episode ->
            perSeason += (season to episode) to (season to episode - offset)
        }
    }
    if (perSeasonOk && perSeason.isNotEmpty()) return perSeason

    // Merged seasons mapped by source order across canonical boundaries.
    if (groups.size < 2 || groups.keys.toList() != (1..groups.size).toList()) return null
    if (native.size > counts.values.sum()) return null
    val canonicalBoundaries = counts.values.runningReduce { total, count -> total + count }
        .dropLast(1).toSet()
    var sourceCumulative = 0
    val ordered = mutableListOf<Pair<Int, Int>>()
    for ((index, entry) in groups.entries.withIndex()) {
        val (season, episodes) = entry
        if (episodes.first() != 1 && episodes.first() != sourceCumulative + 1) return null
        ordered += episodes.map { season to it }
        sourceCumulative += episodes.size
        if (index < groups.size - 1 && sourceCumulative !in canonicalBoundaries) return null
    }
    val canonical = counts.flatMap { (season, count) -> (1..count).map { season to it } }
    return ordered.zip(canonical.take(ordered.size))
}

/** Cumulative numbering inside a native layout, without canonical counts:
 * each season group is contiguous and either resets to 1 or continues from
 * the previous groups' total. Returns native -> canonical pairs. */
internal fun cumulativeLayoutPairs(
    native: List<Pair<Int, Int>>,
): List<Pair<Pair<Int, Int>, Pair<Int, Int>>>? {
    if (native.isEmpty() || native.distinct().size != native.size) return null
    if (native.any { it.first < 1 || it.second < 1 }) return null
    val groups = native.groupBy({ it.first }, { it.second })
        .mapValues { it.value.sorted() }.entries
        .sortedBy { it.key }.associate { it.key to it.value }
    if (groups.keys.first() != 1) return null
    val pairs = mutableListOf<Pair<Pair<Int, Int>, Pair<Int, Int>>>()
    var preceding = 0
    for ((season, episodes) in groups) {
        if (episodes != (episodes.first() until episodes.first() + episodes.size).toList()) {
            return null
        }
        val offset = when (episodes.first()) {
            1 -> 0
            preceding + 1 -> preceding
            else -> return null
        }
        episodes.forEach { episode ->
            pairs += (season to episode) to (season to episode - offset)
        }
        preceding += episodes.size
    }
    return pairs
}
