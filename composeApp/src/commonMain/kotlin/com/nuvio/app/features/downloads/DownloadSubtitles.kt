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
    suspend fun prepare(item: DownloadItem, localVideoUri: String): Boolean = withContext(Dispatchers.Default) {
        val storage = DownloadSubtitleStorage(localVideoUri)
        val manifest = readManifest(storage)
        val saved = manifest.tracks.filter { storage.localFileUri(it.fileName) != null }.toMutableList()
        if (manifest.complete && saved.size == manifest.tracks.size &&
            item.knownSubtitleUrls().all { url -> saved.any { it.sourceUrl == url } }
        ) {
            return@withContext true
        }
        var failures = 0
        val usedFileNames = saved.map { it.fileName }.toMutableSet()
        val (loadedAddonSubtitles, failedRequests) =
            loadAddonSubtitlesCountingFailures(item.subtitleRequests)
        failures += failedRequests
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
                        val body = try {
                            withTimeoutOrNull(15_000L) {
                                httpGetTextWithHeaders(subtitle.url, subtitle.headers.orEmpty())
                            }?.takeIf { it.isNotBlank() && PlayerSubtitleCueParser.parse(it, subtitle.url).isNotEmpty() }
                        } catch (error: Exception) {
                            if (error is CancellationException) throw error
                            null
                        }
                        subtitle to body
                    }
                }.awaitAll()
            }
            for ((subtitle, body) in fetched) {
                currentCoroutineContext().ensureActive()
                if (body == null) {
                    failures++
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
        complete && manifestWritten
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
                val ext = name.substringAfterLast('.', "").lowercase()
                ext in SubtitleExtensions &&
                    (name.substringBeforeLast('.') == baseName ||
                        name.startsWith("$baseName."))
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
