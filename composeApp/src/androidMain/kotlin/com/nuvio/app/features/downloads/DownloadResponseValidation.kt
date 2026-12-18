package com.nuvio.app.features.downloads

import kotlin.math.abs
import kotlin.math.max

private val contentRange = Regex("^bytes ([0-9]+)-([0-9]+)/(?:([0-9]+)|[*])$", RegexOption.IGNORE_CASE)

internal data class DownloadContentRange(
    val start: Long,
    val end: Long,
    val total: Long?,
)

internal fun parseDownloadRange(header: String?): DownloadContentRange? {
    val match = header?.let(contentRange::matchEntire) ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].toLongOrNull()
    if (end < start || (total != null && (total <= 0L || end >= total))) return null
    return DownloadContentRange(start, end, total)
}

internal fun matchesDownloadRange(header: String?, expectedStart: Long): Boolean {
    val range = parseDownloadRange(header) ?: return false
    return range.start == expectedStart
}

/**
 * A 206 response is only usable when its range starts exactly at the resume
 * offset, its Content-Length (when sent) equals the range length, and its
 * total (when sent) is consistent with the advertised file size.
 */
internal fun isConsistentDownloadRange(
    header: String?,
    expectedStart: Long,
    contentLength: Long?,
    expectedBytes: Long?,
): Boolean {
    val range = parseDownloadRange(header) ?: return false
    if (range.start != expectedStart) return false
    val rangeLength = range.end - range.start + 1L
    if (contentLength != null && contentLength > 0L && contentLength != rangeLength) return false
    if (range.total != null && range.total <= expectedStart) return false
    if (range.total != null && expectedBytes != null && expectedBytes > 0L &&
        !downloadSizeMatchesExpected(range.total, expectedBytes)
    ) {
        return false
    }
    return true
}

internal fun isNonVideoDownloadResponse(contentType: String?): Boolean {
    val type = contentType.orEmpty().substringBefore(';').trim().lowercase()
    return type.startsWith("text/") || type.endsWith("+json") || type in setOf(
        "application/json", "application/xml", "application/vnd.apple.mpegurl",
        "application/x-mpegurl", "application/dash+xml",
    )
}

private val nonVideoExtensions = setOf(
    "m3u8", "m3u", "mpd", "torrent", "html", "htm", "json", "xml", "txt",
)

/** Final (post-redirect) URL or Content-Disposition naming a non-video file. */
internal fun isNonVideoDownloadName(finalUrl: String?, contentDisposition: String?): Boolean {
    val dispositionName = contentDisposition
        ?.substringAfter("filename=", missingDelimiterValue = "")
        ?.trim()
        ?.trim('"', '\'')
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
    val urlName = finalUrl
        ?.substringBefore('?')
        ?.substringBefore('#')
        ?.trimEnd('/')
        ?.substringAfterLast('/')
    return listOfNotNull(dispositionName, urlName).any { name ->
        name.substringAfterLast('.', missingDelimiterValue = "").lowercase() in nonVideoExtensions
    }
}

/**
 * First-bytes sniffing: playlists and error documents are rejected whatever
 * Content-Type the proxy claimed. Only a prefix is inspected, so a partial
 * (range) body starting mid-file simply does not match any signature.
 */
internal fun isNonVideoDownloadPrefix(prefix: ByteArray): Boolean {
    if (prefix.isEmpty()) return true
    val text = prefix.decodeToString().trimStart('﻿', ' ', '\t', '\r', '\n')
    val lower = text.lowercase()
    return lower.startsWith("#extm3u") ||
        lower.startsWith("<!doctype html") ||
        lower.startsWith("<html") ||
        lower.startsWith("<mpd") ||
        (lower.startsWith("<?xml") && ("<mpd" in lower || "<html" in lower)) ||
        lower.startsWith("{") ||
        lower.startsWith("[")
}

/** Advertised-size comparison with a small tolerance for container metadata. */
internal fun downloadSizeMatchesExpected(actualBytes: Long, expectedBytes: Long): Boolean {
    if (actualBytes <= 0L || expectedBytes <= 0L) return false
    val tolerance = max(1024L * 1024L, expectedBytes / 100L)
    return abs(actualBytes - expectedBytes) <= tolerance
}

/**
 * Completion gate. Known totals must match exactly; an advertised size must
 * match within tolerance; with neither, an implausibly tiny body is not a
 * movie/episode download and must not be marked completed.
 */
internal fun isCompleteDownloadSize(
    downloadedBytes: Long,
    totalBytes: Long?,
    expectedBytes: Long?,
): Boolean {
    if (downloadedBytes <= 0L) return false
    if (totalBytes != null && totalBytes > 0L && downloadedBytes != totalBytes) return false
    if (expectedBytes != null && expectedBytes > 0L) {
        return downloadSizeMatchesExpected(downloadedBytes, expectedBytes)
    }
    if (totalBytes != null && totalBytes > 0L) return true
    return downloadedBytes >= minimumPlausibleDownloadBytes
}

internal const val minimumPlausibleDownloadBytes: Long = 1024L * 1024L

/** Subtitle bodies: reject HTML/JSON/playlist/ZIP error payloads. */
internal fun isPlausibleSubtitleBytes(bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return false
    if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) return false
    val text = bytes.decodeToString().trimStart('﻿', ' ', '\t', '\r', '\n')
    val lower = text.lowercase()
    if (lower.startsWith("[script info]")) return true
    if (lower.startsWith("<!doctype html") || lower.startsWith("<html") ||
        lower.startsWith("#extm3u") || lower.startsWith("{") || lower.startsWith("[")
    ) {
        return false
    }
    return lower.startsWith("webvtt") ||
        lower.startsWith("[script info]") ||
        lower.startsWith("<?xml") ||
        "-->" in text ||
        Regex("""(?m)^\d+\s*$""").containsMatchIn(text)
}
