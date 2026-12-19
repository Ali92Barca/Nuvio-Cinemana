// iOS port of the Android provider source; keep in sync with
// composeApp/src/androidMain/kotlin/com/nuvio/android/cinemana/CinemanaClient.kt
package com.nuvio.android.cinemana

import com.nuvio.android.IosUrlCodec
import com.nuvio.android.IosYear

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android-native Cinemana API client. No Node, localhost or addon server.
 * This is a transport/data layer; UI and Nuvio provider wiring are separate.
 */
class CinemanaClient(
    private val baseUrl: String = "https://cinemana.shabakaty.com",
    private val transport: suspend (String) -> String = ::httpGet
) {
    data class Entry(
        val id: String, val title: String, val poster: String?,
        val year: String?, val isSeries: Boolean,
        val aliases: List<String> = listOf(title),
        val imdbId: String? = null
    )
    data class Episode(val videoId: String, val season: Int, val episode: Int, val title: String)
    data class Stream(val url: String, val quality: String, val container: String)
    data class Subtitle(val url: String, val language: String, val label: String)

    suspend fun search(query: String, series: Boolean, maxPages: Int = 5): List<Entry> {
        if (query.isBlank()) return emptyList()
        val results = linkedMapOf<String, Entry>()
        var previous = ""
        val seenVideoIds = mutableSetOf<String>()
        for (page in 0 until maxPages.coerceIn(1, 15)) {
            val path = "/api/android/AdvancedSearch?level=0&videoTitle=${enc(query)}&staffTitle=&page=$page&year=1900%2C${IosYear.now() + 1}&type=${if (series) "series" else "movies"}"
            val records = items(get(path))
            val signature = records.joinToString(",") { it.optString("nb", it.optString("id")) }
            if (records.isEmpty() || signature == previous) break
            previous = signature
            val newVideoIds = records.count { seenVideoIds.add(it.optString("nb", it.optString("id"))) }
            records.forEach { record ->
                val entry = toEntry(record, series) ?: return@forEach
                val root = numericId(record.optString("rootSeries"))?.takeIf { it != "0" }
                val key = if (series && root == null)
                    "rootless:" + CinemanaEpisodeMapping.rootlessSeriesKey(entry.title, entry.year) + "|" + CinemanaEditions.label(entry.aliases) else entry.id
                val old = results[key]
                results[key] = if (old == null) entry else old.copy(aliases = (old.aliases + entry.aliases).distinct())
            }
            if (newVideoIds == 0) break
        }
        return results.values.toList()
    }

    data class CategoryLanguage(val id: String, val name: String, val movieCount: Int, val seriesCount: Int)

    suspend fun categoryLanguages(categoryIds: String): List<CategoryLanguage> {
        val requestedIds = categoryIds.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toSet()

        if (requestedIds.isEmpty()) return emptyList()

        val raw = transport(baseUrl.trimEnd('/') + "/api/android/categoryLangFreqVideo")
        val categories = if (raw.trimStart().startsWith("[")) {
            JSONArray(raw)
        } else {
            JSONObject(raw).optJSONArray("info") ?: JSONArray()
        }
        val combined = linkedMapOf<String, CategoryLanguage>()

        for (i in 0 until categories.length()) {
            val category = categories.optJSONObject(i) ?: continue
            if (category.optString("nb") !in requestedIds) continue

            val languages = category.optJSONArray("langArray") ?: continue

            for (j in 0 until languages.length()) {
                val language = languages.optJSONObject(j) ?: continue
                val id = language.optString("langNb")
                if (id.isBlank()) continue

                val name = language.optString("lang_ar_title")
                    .ifBlank { language.optString("lang_en_title") }
                    .ifBlank { id }

                val previous = combined[id]

                combined[id] = CategoryLanguage(
                    id = id,
                    name = name,
                    movieCount = (previous?.movieCount ?: 0) +
                        language.optInt("langFreq", 0),
                    seriesCount = (previous?.seriesCount ?: 0) +
                        language.optInt("langFreqSeries", 0)
                )
            }
        }

        return combined.values.toList()
    }

    suspend fun allCatalogPage(series: Boolean, page: Int, yearRange: String? = null, categoryId: String? = null, sort: String = "desc"): List<Entry> {
        if (page !in 0..500) return emptyList()

        val type = if (series) "series" else "movies"
        val years = yearRange
            ?.split(',', ':', '-')
            ?.mapNotNull { it.trim().toIntOrNull() }
            .orEmpty()
        val startYear = years.firstOrNull()?.takeIf { it in 1900..2100 } ?: 1900
        val endYear = years.getOrNull(1)?.takeIf { it in startYear..2100 }
            ?: if (years.isNotEmpty()) startYear else IosYear.now() + 1
        val global = yearRange.isNullOrBlank() && categoryId == null
        val path = when {
            global && sort in setOf("desc", "asc", "r_desc", "r_asc", "stars_desc", "stars_asc",
                "views_desc", "views_asc", "rating_desc", "rating_asc") ->
                "/api/android/video/V/2/itemsPerPage/30/level/0/videoKind/${if (series) 2 else 1}/sortParam/$sort/pageNumber/$page"
            global && sort in setOf("title_asc", "title_desc") ->
                "/api/android/AdvancedSearch?level=0&staffTitle=&page=$page&year=$startYear%2C$endYear&type=$type&videoTitle=&orderby=$sort"
            categoryId != null ->
                "/api/android/AdvancedSearch?level=0&category_id=${enc(categoryId)}&type=$type&page=$page&year=$startYear%2C$endYear"
            else ->
                "/api/android/AdvancedSearch?level=0&staffTitle=&page=$page&year=$startYear%2C$endYear&type=$type&videoTitle="
        }

        return discoverEntries(path, series)
    }

    suspend fun discoverCategoryPage(
        category: String, series: Boolean, offset: Int, sort: String, language: String?
    ): List<Entry> {
        val kind = if (series) 2 else 1
        val order = sort.takeIf { it in setOf("desc", "asc", "r_desc", "r_asc", "stars_desc",
            "stars_asc", "views_desc", "views_asc", "rating_desc", "rating_asc", "title_asc", "title_desc") } ?: "desc"
        val path = if (language.isNullOrBlank()) {
            "/api/android/videosByCategory?categoryID=${enc(category)}&orderby=$order&videoKind=$kind&offset=$offset&level=0"
        } else {
            "/api/android/videosByCategoryAndLanguage?category_id=${enc(category)}&language_id=${enc(language)}&videoKind=$kind&orderby=$order&level=0&offset=$offset"
        }
        return discoverEntries(path, series)
    }

    private suspend fun discoverEntries(path: String, series: Boolean): List<Entry> {
        val records = items(get(path))
        val entries = linkedMapOf<String, Entry>()

        for (record in records) {
            val entry = toEntry(record, series) ?: continue
            val root = numericId(record.optString("rootSeries"))?.takeIf { it != "0" }
            val key = if (series && root == null)
                "rootless:" + CinemanaEpisodeMapping.rootlessSeriesKey(entry.title, entry.year) + "|" + CinemanaEditions.label(entry.aliases)
            else entry.id

            if (key !in entries) entries[key] = entry
        }

        return entries.values.toList()
    }

    suspend fun catalog(categoryId: String, series: Boolean, maxPages: Int = 3): List<Entry> {
        val results = linkedMapOf<String, Entry>()
        var offset = 0
        repeat(maxPages.coerceIn(1, 15)) {
            val kind = if (series) "2" else "1"
            val response = get("/api/android/videosByCategory?categoryID=${enc(categoryId)}&orderby=desc&videoKind=$kind&offset=$offset&level=0")
            val before = results.size
            items(response).mapNotNull { toEntry(it, series) }.forEach { if (it.id !in results) results[it.id] = it }
            val next = response.optInt("offset", -1)
            if (results.size == before || next <= offset) return results.values.toList()
            offset = next
        }
        return results.values.toList()
    }

    suspend fun episodes(seriesVideoId: String): List<Episode> {
        requireId(seriesVideoId)
        val found = linkedMapOf<String, Episode>()
        val pending = ArrayDeque<String>()
        val visited = mutableSetOf<String>()
        val seasons = mutableSetOf<Int>()
        pending.add(seriesVideoId)
        while (pending.isNotEmpty() && visited.size < 12) {
            val id = pending.removeFirst()
            if (!visited.add(id)) continue
            val records = try {
                items(get("/api/android/videoSeason/id/$id"))
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { continue }
            val current = records.firstOrNull { it.optString("nb", it.optString("id")) == id }
            val baseSeason = (current ?: records.firstOrNull())?.optInt("season", 1)?.coerceAtLeast(1) ?: 1
            seasons.add(baseSeason)
            for (record in records) {
                val videoId = numericId(record.optString("nb", record.optString("id"))) ?: continue
                val season = record.optInt("season", 1).coerceAtLeast(1)
                val episode = record.optInt("episodeNummer", 1).coerceAtLeast(1)
                if (videoId !in found) found[videoId] = Episode(videoId, season, episode,
                    title(record).ifBlank { "Episode $episode" }))
                val root = numericId(record.optString("rootSeries"))
                if (root != null && root != "0" && season != baseSeason && seasons.add(season) && !visited.contains(videoId)) {
                    pending.add(videoId)
                }
            }
        }
        return found.values.sortedWith(compareBy(Episode::season, Episode::episode))
    }

    /** The API returns an opaque next offset. Nuvio skips count visible series,
     * so walk API cursors and deduplicate before slicing the requested page. */
    suspend fun catalogPage(categoryId: String, series: Boolean, offset: Int): List<Entry> {
        val skip = offset.coerceAtLeast(0)
        if (skip > 10_000) return emptyList()
        val entries = linkedMapOf<String, Entry>()
        var cursor = 0
        repeat(30) {
            val kind = if (series) "2" else "1"
            val response = get("/api/android/videosByCategory?categoryID=${enc(categoryId)}&orderby=desc&videoKind=$kind&offset=$cursor&level=0")
            val before = entries.size
            for (record in items(response)) {
                val entry = toEntry(record, series) ?: continue
                val key = if (series && numericId(record.optString("rootSeries"))?.takeIf { it != "0" } == null)
                    "rootless:" + CinemanaEpisodeMapping.rootlessSeriesKey(entry.title, entry.year) + "|" + CinemanaEditions.label(entry.aliases) else entry.id
                if (key !in entries) entries[key] = entry
            }
            val next = response.optInt("offset", -1)
            if (entries.size >= skip + 30 || entries.size == before || next <= cursor)
                return entries.values.drop(skip).take(30)
            cursor = next
        }
        return entries.values.drop(skip).take(30)
    }

    suspend fun completeEpisodes(seriesVideoId: String, record: JSONObject? = null): List<Episode> {
        val base = episodes(seriesVideoId)
        val info = record ?: info(seriesVideoId)
        val names = listOf("en_title", "ar_title", "other_title", "title")
            .map { info.optString(it) }.filter { it.isNotBlank() }.distinct()
        val found = base.associateByTo(linkedMapOf()) { it.videoId }
        val owner = numericId(info.optString("rootSeries"))?.takeIf { it != "0" } ?: seriesVideoId
        val rootlessAliases = if (owner == seriesVideoId && base.size <= 1 && !CinemanaEditions.originalTurkishAudio(info))
            names.map(CinemanaEpisodeMapping::normalizeTitle).toSet() else emptySet()
        for (query in names.take(4)) {
            val seen = mutableSetOf<String>()
            for (page in 0 until 10) {
                val records = try {
                    items(get("/api/android/AdvancedSearch?level=0&videoTitle=${enc(query)}&staffTitle=&page=$page&year=1900%2C${IosYear.now() + 1}&type=series"))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    break
                }
                for (item in records) {
                    val id = numericId(item.optString("nb", item.optString("id"))) ?: continue
                    if (!seen.add(id)) continue
                    val root = numericId(item.optString("rootSeries"))?.takeIf { it != "0" }
                    if (root != null && root != owner && root != seriesVideoId) continue
                    if (root == null && id != owner && id != seriesVideoId &&
                        CinemanaEpisodeMapping.normalizeTitle(title(item)) !in rootlessAliases) continue
                    val year = info.optString("year")
                    if (root == null && year.isNotBlank() && item.optString("year") != year) continue
                    val season = item.optInt("season", 1).coerceAtLeast(1)
                    val number = item.optInt("episodeNummer", 1).coerceAtLeast(1)
                    if (id !in found) found[id] = Episode(id, season, number, title(item).ifBlank { "Episode $number" })
                }
                if (records.isEmpty()) break
            }
        }
        val seeds = base.takeIf { it.size > 1 }.orEmpty().groupBy { it.season }.values.flatMap { group ->
            val sorted = group.sortedBy { it.episode }
            listOf(sorted.first(), sorted[sorted.size / 2], sorted.last())
        }.map { it.videoId }.distinct().filter { it != seriesVideoId }.take(16)
        for (seed in seeds) {
            val rows = try {
                items(get("/api/android/videoSeason/id/$seed"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
            for (item in rows) {
                val id = numericId(item.optString("nb", item.optString("id"))) ?: continue
                if (item.optString("rootSeries") != owner) continue
                val season = item.optInt("season", 1).coerceAtLeast(1)
                val episode = item.optInt("episodeNummer", 1).coerceAtLeast(1)
                if (id !in found) found[id] = Episode(id, season, episode, title(item).ifBlank { "Episode $episode" })
            }
        }
        return found.values.sortedWith(compareBy(Episode::season, Episode::episode))
    }

    suspend fun info(videoId: String): JSONObject {
        requireId(videoId)
        val data = get("/api/android/allVideoInfo/id/$videoId")
        return items(data).firstOrNull() ?: data.optJSONObject("info") ?: data
    }

    fun entry(record: JSONObject, series: Boolean): Entry? = toEntry(record, series)

    suspend fun streams(videoId: String): List<Stream> {
        requireId(videoId)
        return items(get("/api/android/transcoddedFiles/id/$videoId")).mapNotNull {
            val url = it.optString("videoUrl")
            if (!isHttp(url)) null else Stream(
                url, it.optString("resolution", it.optString("transcoddedFileName", "Video")),
                it.optString("container", "MP4"))
        }.sortedByDescending { CinemanaQuality.height(it.quality) }
    }

    suspend fun subtitles(videoId: String, infoRecord: JSONObject? = null): List<Subtitle> {
        requireId(videoId)
        val record = infoRecord ?: info(videoId)
        val translations = record.optJSONArray("translations") ?: JSONArray()
        val languages = listOf(
            Triple("ar", "ara", "Arabic"), Triple("en", "eng", "English"),
            Triple("sp", "spa", "Spanish")
        )
        return languages.mapNotNull { (code, lang, label) ->
            val matches = (0 until translations.length()).mapNotNull { translations.optJSONObject(it) }
                .filter { it.optString("type").equals(code, true) || it.optString("name").equals(label, true) }
            val preferred = matches.firstOrNull {
                it.optString("extention", it.optString("extension")).equals("vtt", true) && isHttp(it.optString("file"))
            } ?: matches.firstOrNull { isHttp(it.optString("file")) }
            val fallback = when (code) {
                "ar" -> record.optString("arTranslationFilePath")
                "en" -> record.optString("enTranslationFilePath")
                else -> record.optString("spTranslationFilePath")
            }
            val url = preferred?.optString("file") ?: fallback
            if (isHttp(url)) Subtitle(url, lang, label) else null
        }
    }

    suspend fun homeGroups(): JSONArray =
        get("/api/android/videoGroups/lang/ar/level/0").optJSONArray("groups") ?: JSONArray()

    suspend fun homeGroupPage(groupId: String, page: Int): JSONArray {
        require(groupId.matches(Regex("[0-9]+"))) { "Invalid Cinemana Home group ID" }
        require(page in 0..500) { "Invalid Cinemana Home page" }
        val path = "/api/android/videoListPagination/groupID/$groupId/level/0/itemsPerPage/12/page/$page"
        return get(path).optJSONArray("info") ?: JSONArray()
    }

    private suspend fun get(path: String): JSONObject {
        val raw = transport(baseUrl.trimEnd('/') + path)
        return if (raw.trimStart().startsWith("[")) JSONObject().put("info", JSONArray(raw))
        else JSONObject(raw)
    }

    private fun items(data: JSONObject): List<JSONObject> {
        val array = listOf("info", "results", "videos", "data", "files")
            .firstNotNullOfOrNull { data.optJSONArray(it) } ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }

    private fun toEntry(item: JSONObject, series: Boolean): Entry? {
        val id = numericId(item.optString("nb", item.optString("id"))) ?: return null
        val root = numericId(item.optString("rootSeries"))
        val finalId = if (series && root != null && root != "0") root else id
        val image = listOf("imgObjUrl", "imgMediumThumbObjUrl", "imgThumbObjUrl")
            .firstNotNullOfOrNull { item.optString(it).takeIf(String::isNotBlank) }
        val poster = image?.let { if (isHttp(it)) it else baseUrl.trimEnd('/') + "/" + it.trimStart('/') }
        return Entry(finalId, title(item), poster, item.optString("year").ifBlank { null }, series,
            listOf("en_title", "ar_title", "other_title", "title").map { item.optString(it) }.filter { it.isNotBlank() }.distinct(),
            CinemanaIdentity.imdbId(item.optString("imdbUrlRef").ifBlank { item.optString("imdb_id") }))
    }

    private fun title(item: JSONObject): String = listOf("en_title", "ar_title", "other_title", "title")
        .firstNotNullOfOrNull { item.optString(it).takeIf(String::isNotBlank) } ?: ""

    private fun numericId(s: String): String? = s.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    private fun requireId(s: String) { require(numericId(s) != null) { "Invalid Cinemana video ID" } }
    private fun isHttp(s: String) = s.startsWith("https://", true) || s.startsWith("http://", true)
    private fun enc(s: String) = IosUrlCodec.encode(s)
}

private suspend fun httpGet(url: String): String {
    val response = com.nuvio.app.features.addons.httpRequestRaw(
        method = "GET",
        url = url,
        headers = mapOf(
            "Accept" to "application/json",
            "User-Agent" to "CinemanaNuvioAndroid/0.1",
        ),
        body = "",
        maxResponseBodyBytes = Int.MAX_VALUE,
    )
    if (response.status !in 200..299) error("Cinemana HTTP ${response.status}")
    return response.body
}
