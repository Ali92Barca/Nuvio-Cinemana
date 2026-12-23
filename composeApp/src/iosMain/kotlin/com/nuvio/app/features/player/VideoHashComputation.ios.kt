package com.nuvio.app.features.player

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSData
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.setHTTPMethod
import platform.Foundation.setValue
import platform.posix.memcpy
import kotlin.coroutines.resume

/**
 * iOS port of the Android `OpenSubtitlesHasher` (androidMain), same algorithm
 * and same failure rules:
 *
 * `hash = fileSize + sum(first 64 KB as little-endian longs) +
 *         sum(last 64 KB as little-endian longs)`, formatted as `%016x`.
 *
 * Flow, mirroring Android exactly:
 * 1. `HEAD` — require a 2xx status, reject `Accept-Ranges: none`, and take
 *    the size from `Content-Length` (falling back to the response's expected
 *    content length, like Android's `contentLengthLong` fallback).
 * 2. Reject files smaller than 128 KB.
 * 3. Two `GET` range requests (first and last 64 KB) — each must answer
 *    `206 Partial Content` with at least the requested number of bytes;
 *    anything else (range ignored, short read, I/O error) yields `null`.
 *
 * Differences from Android that are deliberate:
 * - The caller's headers are sent as given; if they carry no `User-Agent`,
 *   the same default browser UA Android's `PlayerPlaybackNetworking` adds is
 *   sent, because some stream hosts reject the default CFNetwork UA.
 * - `Accept-Encoding: identity` is sent when the caller did not set one, so
 *   NSURLSession cannot transparently gunzip a range response and corrupt
 *   the byte sums.
 * - No trust-all TLS: NSURLSession uses system trust/ATS, unlike Android's
 *   playback networking. A stream host with a broken/self-signed cert that
 *   hashes fine on Android will return `null` here.
 */
internal actual suspend fun computeVideoHash(
    url: String,
    headers: Map<String, String>,
): Pair<String, Long>? {
    return try {
        val fileSize = fetchContentLength(url, headers) ?: return null
        if (fileSize < CHUNK_SIZE * 2) return null

        val headSum = readChunkSum(url, headers, offset = 0L, length = CHUNK_SIZE)
            ?: return null
        val tailSum = readChunkSum(
            url,
            headers,
            offset = fileSize - CHUNK_SIZE,
            length = CHUNK_SIZE,
        ) ?: return null

        formatHash(fileSize + headSum + tailSum) to fileSize
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

private const val CHUNK_SIZE = 65536L // 64 KB
private const val LONG_SIZE = 8
private const val TIMEOUT_SECONDS = 5.0

// Same default as Android PlayerPlaybackNetworking.DEFAULT_USER_AGENT.
private const val DEFAULT_USER_AGENT =
    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

private class HashHttpResult(
    val statusCode: Int,
    val acceptRanges: String?,
    val contentLength: Long?,
    val body: ByteArray?,
)

private suspend fun fetchContentLength(
    url: String,
    headers: Map<String, String>,
): Long? {
    val result = performHashRequest(url, headers, method = "HEAD", range = null)
        ?: return null
    if (result.statusCode !in 200..299) return null
    if (result.acceptRanges.equals("none", ignoreCase = true)) return null
    val length = result.contentLength
    return if (length != null && length > 0L) length else null
}

private suspend fun readChunkSum(
    url: String,
    headers: Map<String, String>,
    offset: Long,
    length: Long,
): Long? {
    val result = performHashRequest(
        url = url,
        headers = headers,
        method = "GET",
        range = "bytes=$offset-${offset + length - 1}",
    ) ?: return null
    if (result.statusCode != 206) return null
    val body = result.body ?: return null
    if (body.size.toLong() < length) return null // short read

    var sum = 0L
    var consumed = 0L
    while (consumed < length) {
        sum += body.toLongLE(consumed.toInt())
        consumed += LONG_SIZE
    }
    return sum
}

/** Little-endian long at [offset]; identical to Android's `ByteArray.toLongLE`. */
private fun ByteArray.toLongLE(offset: Int): Long {
    var value = 0L
    for (i in 0 until LONG_SIZE) {
        value = value or ((this[offset + i].toLong() and 0xFF) shl (i * 8))
    }
    return value
}

/** `"%016x"` of the (possibly overflowing) signed sum, as on Android. */
private fun formatHash(value: Long): String =
    value.toULong().toString(16).padStart(16, '0')

@OptIn(ExperimentalForeignApi::class)
private suspend fun performHashRequest(
    url: String,
    headers: Map<String, String>,
    method: String,
    range: String?,
): HashHttpResult? {
    val nsUrl = NSURL(string = url)
    val scheme = nsUrl.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return null

    val request = NSMutableURLRequest(
        uRL = nsUrl,
        cachePolicy = NSURLRequestReloadIgnoringLocalCacheData,
        timeoutInterval = TIMEOUT_SECONDS,
    )
    request.setHTTPMethod(method)
    var hasUserAgent = false
    var hasAcceptEncoding = false
    headers.forEach { (key, value) ->
        if (key.isBlank()) return@forEach
        if (key.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
        if (key.equals("Accept-Encoding", ignoreCase = true)) hasAcceptEncoding = true
        request.setValue(value, forHTTPHeaderField = key)
    }
    if (!hasUserAgent) {
        request.setValue(DEFAULT_USER_AGENT, forHTTPHeaderField = "User-Agent")
    }
    if (!hasAcceptEncoding) {
        request.setValue("identity", forHTTPHeaderField = "Accept-Encoding")
    }
    if (range != null) {
        request.setValue(range, forHTTPHeaderField = "Range")
    }

    val configuration = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
        timeoutIntervalForRequest = TIMEOUT_SECONDS
        timeoutIntervalForResource = TIMEOUT_SECONDS * 3
    }
    val session = NSURLSession.sessionWithConfiguration(configuration)

    return suspendCancellableCoroutine { continuation ->
        val task = session.dataTaskWithRequest(request) { data, response, error ->
            session.finishTasksAndInvalidate()
            if (error != null || response == null) {
                if (continuation.isActive) continuation.resume(null)
                return@dataTaskWithRequest
            }
            val httpResponse = response as? NSHTTPURLResponse
            if (httpResponse == null) {
                if (continuation.isActive) continuation.resume(null)
                return@dataTaskWithRequest
            }
            val contentLength = httpResponse.valueForHTTPHeaderField("Content-Length")
                ?.toLongOrNull()
                ?: httpResponse.expectedContentLength.takeIf { it >= 0L }
            val result = HashHttpResult(
                statusCode = httpResponse.statusCode.toInt(),
                acceptRanges = httpResponse.valueForHTTPHeaderField("Accept-Ranges"),
                contentLength = contentLength,
                body = data?.toByteArray(),
            )
            if (continuation.isActive) continuation.resume(result)
        }
        continuation.invokeOnCancellation { task.cancel() }
        task.resume()
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val size = length.toInt()
    if (size <= 0) return ByteArray(0)
    val bytes = ByteArray(size)
    bytes.usePinned { pinned ->
        memcpy(pinned.addressOf(0), this.bytes, size.convert())
    }
    return bytes
}
