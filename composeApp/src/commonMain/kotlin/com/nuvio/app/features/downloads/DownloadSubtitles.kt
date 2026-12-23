package com.nuvio.app.features.downloads

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.player.PlayerSubtitleCueParser
import com.nuvio.app.features.player.loadAddonSubtitlesCountingFailures
import com.nuvio.app.features.streams.StreamSubtitle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val DOWNLOAD_SUBTITLE_PARTIAL_ERROR =
    "الفيديو محفوظ؛ تعذر حفظ بعض الترجمات. أعد محاولة الترجمة"

internal object DownloadSubtitles {
    private val json = Json { ignoreUnknownKeys = true }

    private fun DownloadItem.knownSubtitleUrls(): List<String> =
        (sourceSubtitles + externalSubtitles)
            .map { it.url }
            .filter { it.startsWith("https://", true) || it.startsWith("http://", true) }
            .distinct()

    /** True when every subtitle source is saved (or there are none). */
    fun isComplete(item: DownloadItem, localVideoUri: String): Boolean {
        if (item.subtitleRequests.isEmpty() && item.knownSubtitleUrls().isEmpty()) return true
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        if (!manifest.complete) return false
        val saved = manifest.tracks.filter { storage.localFileUri(it.fileName) != null }
        if (saved.size != manifest.tracks.size) return false
        return item.knownSubtitleUrls().all { url -> saved.any { it.sourceUrl == url } }
    }

    /**
     * Saves every subtitle source next to the video. Returns true only when
     * all of them were saved; a partial failure leaves the manifest
     * incomplete so a later retry refetches just the missing subtitles.
     */
    suspend fun prepare(item: DownloadItem, localVideoUri: String): Boolean =
        prepareWithReason(item, localVideoUri).first

    /**
     * Like [prepare] but retries automatically (subtitle links from add-ons
     * are often short-lived/slow) and reports a clear Arabic reason when a
     * subtitle still cannot be saved. The saved video is never touched.
     */
    suspend fun prepareWithReason(
        item: DownloadItem,
        localVideoUri: String,
    ): Pair<Boolean, String?> {
        var result = prepareOnce(item, localVideoUri)
        var attempt = 1
        while (!result.first && attempt < 3) {
            delay(if (attempt == 1) 2_000L else 5_000L)
            attempt++
            result = prepareOnce(item, localVideoUri)
        }
        return result
    }

    private suspend fun prepareOnce(
        item: DownloadItem,
        localVideoUri: String,
    ): Pair<Boolean, String?> = withContext(Dispatchers.Default) {
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        val saved = manifest.tracks.filter { storage.localFileUri(it.fileName) != null }.toMutableList()
        if (manifest.complete && saved.size == manifest.tracks.size &&
            item.knownSubtitleUrls().all { url -> saved.any { it.sourceUrl == url } }
        ) {
            return@withContext true to null
        }
        var failures = 0
        val reasons = mutableListOf<String>()
        val usedFileNames = saved.map { it.fileName }.toMutableSet()
        val (loadedAddonSubtitles, failedRequests) =
            loadAddonSubtitlesCountingFailures(item.subtitleRequests)
        failures += failedRequests
        if (failedRequests > 0) reasons += "تعذر جلب الترجمة من إضافة الترجمة"
        val addonSubtitles = loadedAddonSubtitles.map {
            StreamSubtitle(url = it.url, language = it.language, name = it.display, headers = it.headers)
        }
        val pending = (item.sourceSubtitles + item.externalSubtitles + addonSubtitles)
            .groupBy { it.url }
            .values
            .map { group ->
                // Keep the first entry's identity, but never lose headers
                // carried by a duplicate of the same subtitle URL.
                group.first().copy(
                    headers = group.firstNotNullOfOrNull { it.headers?.takeIf { h -> h.isNotEmpty() } },
                )
            }
            .filter { subtitle ->
                (subtitle.url.startsWith("https://", true) || subtitle.url.startsWith("http://", true)) &&
                    saved.none { it.sourceUrl == subtitle.url }
            }
        for (batch in pending.chunked(4)) {
            val fetched = coroutineScope {
                batch.map { subtitle ->
                    async {
                        var reason: String? = null
                        val body = try {
                            val fetched = withTimeoutOrNull(30_000L) {
                                httpGetTextWithHeaders(subtitle.url, subtitle.headers.orEmpty())
                            }
                            when {
                                fetched == null -> {
                                    reason = "انتهت مهلة جلب الترجمة (رابط بطيء أو منتهي)"
                                    null
                                }
                                fetched.isBlank() -> {
                                    reason = "رابط الترجمة رجّع ملف فارغ"
                                    null
                                }
                                PlayerSubtitleCueParser.parse(fetched, subtitle.url).isEmpty() -> {
                                    reason = "الملف المرجوع مو ترجمة صالحة (صيغة غير مدعومة أو صفحة خطأ)"
                                    null
                                }
                                else -> fetched
                            }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            reason = "فشل جلب الترجمة: ${error.message?.take(120) ?: "خطأ شبكة"}"
                            null
                        }
                        Triple(subtitle, body, reason)
                    }
                }.awaitAll()
            }
            for ((subtitle, body, reason) in fetched) {
                currentCoroutineContext().ensureActive()
                if (body == null) {
                    failures++
                    reason?.let { reasons += it }
                    continue
                }
                val extension = PlayerSubtitleCueParser.fileExtension(body, subtitle.url)
                val fileName = subtitleFileName(
                    baseName = storage.videoBaseName(),
                    language = subtitle.language,
                    extension = extension,
                    first = saved.isEmpty(),
                    used = usedFileNames,
                )
                usedFileNames += fileName
                try {
                    storage.write(fileName, body)
                    saved += DownloadedSubtitle(subtitle.url, fileName, subtitle.language, subtitle.name)
                    storage.write(manifestFileName(storage), json.encodeToString(SubtitleManifest(tracks = saved.toList())))
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    failures++
                    reasons += "تعذر كتابة ملف الترجمة بجانب الحلقة: " +
                        (error.message?.take(120) ?: "صلاحية/مسار")
                }
            }
        }
        currentCoroutineContext().ensureActive()
        val complete = failures == 0
        val manifestWritten = runCatching {
            storage.write(
                manifestFileName(storage),
                json.encodeToString(SubtitleManifest(complete = complete, tracks = saved)),
            )
        }.isSuccess
        if (!manifestWritten) reasons += "تعذر كتابة ملف فهرس الترجمات بجانب الحلقة"
        val done = complete && manifestWritten
        done to if (done) {
            null
        } else {
            "$DOWNLOAD_SUBTITLE_PARTIAL_ERROR — السبب: " +
                reasons.distinct().joinToString("؛ ").ifBlank { "سبب غير معروف" }
        }
    }

    fun localSubtitles(localVideoUri: String): List<StreamSubtitle> {
        if (!localVideoUri.startsWith("file:") && !localVideoUri.startsWith("content:")) {
            return emptyList()
        }
        val storage = DownloadSubtitleStorage(localVideoUri)
        val fromManifest = readManifest(storage).tracks.mapNotNull { track ->
            val uri = storage.localFileUri(track.fileName) ?: return@mapNotNull null
            StreamSubtitle(url = uri, language = track.language, name = track.name)
        }
        // Offline discovery beside the video even without a manifest:
        // <basename>.<ext> and <basename>.<lang>.<ext> in the same folder.
        val baseName = storage.videoBaseName()
        val known = fromManifest.map { it.url }.toSet()
        val scanned = storage.listSiblingFileNames()
            .filter { name ->
                // Legacy "<episode>.srt.txt" / "<episode>.srt (1).txt" from
                // before the MIME fix still counts as the episode subtitle.
                val effective = name
                    .replace(Regex(" \\(\\d+\\)\\.txt$"), "")
                    .removeSuffix(".txt")
                val ext = effective.substringAfterLast('.', "").lowercase()
                ext in SubtitleExtensions &&
                    (effective.substringBeforeLast('.') == baseName ||
                        effective.startsWith("$baseName."))
            }
            .mapNotNull { name ->
                val uri = storage.localFileUri(name) ?: return@mapNotNull null
                if (uri in known) return@mapNotNull null
                val middle = name.removePrefix("$baseName.")
                    .substringBeforeLast('.')
                val language = middle.takeIf { it.length in 2..3 && it.all(Char::isLetter) }
                    ?: "und"
                StreamSubtitle(url = uri, language = language, name = name)
            }
        return fromManifest + scanned
    }

    private val SubtitleExtensions = setOf("srt", "vtt", "ass", "ssa", "sub")

    private fun manifestFileName(storage: DownloadSubtitleStorage): String =
        "${storage.videoBaseName()}.subtitles.json"

    /** First subtitle is exactly `<basename>.<ext>`; extras add language. */
    internal fun subtitleFileName(
        baseName: String,
        language: String,
        extension: String,
        first: Boolean,
        used: Set<String>,
    ): String {
        val lang = language.lowercase().filter { it.isLetterOrDigit() || it == '-' }
            .ifBlank { "und" }
        val candidates = sequence {
            if (first) yield("$baseName.$extension")
            yield("$baseName.$lang.$extension")
            var index = 2
            while (true) {
                yield("$baseName.$lang.$index.$extension")
                index++
            }
        }
        return candidates.first { it !in used }
    }

    private fun readManifest(storage: DownloadSubtitleStorage): SubtitleManifest =
        runCatching {
            (storage.read(manifestFileName(storage)) ?: storage.readLegacyManifest())
                ?.let { json.decodeFromString<SubtitleManifest>(it) }
        }.getOrNull() ?: SubtitleManifest()
}

@Serializable
private data class SubtitleManifest(
    val complete: Boolean = false,
    val tracks: List<DownloadedSubtitle> = emptyList(),
)

@Serializable
private data class DownloadedSubtitle(
    val sourceUrl: String,
    val fileName: String,
    val language: String,
    val name: String? = null,
)

internal expect class DownloadSubtitleStorage(localVideoUri: String) {
    /** Video file name without extension; subtitles share this basename. */
    fun videoBaseName(): String
    fun read(fileName: String): String?
    fun readLegacyManifest(): String?
    fun write(fileName: String, text: String)
    fun localFileUri(fileName: String): String?
    fun listSiblingFileNames(): List<String>
    fun remove()
}
