package com.nuvio.app.features.player

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.LruCache
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** One decoder in the process. No extraction runs until the viewer seeks. */
internal class SeekPreviewFrames(private val context: Context) {
    private val images = LruCache<String, Bitmap>(8)
    private var mediaKey: String? = null

    suspend fun frame(url: String, headers: Map<String, String>, positionMs: Long): Bitmap? {
        val sourceKey = url + "|" + headers.hashCode()
        if (mediaKey != sourceKey) { images.evictAll(); mediaKey = sourceKey }
        val slot = positionMs.coerceAtLeast(0) / 5000 * 5000
        val key = sourceKey + "|" + slot
        images.get(key)?.let { return it }
        val bitmap = decoder.withPermit {
            withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                val job = currentCoroutineContext()[kotlinx.coroutines.Job]
                val retriever = MediaMetadataRetriever()
                var source: PreviewRangeSource? = null
                try {
                    val uri = Uri.parse(url)
                    if (uri.scheme in listOf("http", "https")) {
                        source = PreviewRangeSource(url, headers) { job?.isActive != false }
                        retriever.setDataSource(source)
                    } else if (uri.scheme in listOf("file", "content")) {
                        retriever.setDataSource(context, uri)
                    } else return@withContext null
                    currentCoroutineContext().ensureActive()
                    val image = if (Build.VERSION.SDK_INT >= 27) {
                        retriever.getScaledFrameAtTime(slot * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)
                    } else {
                        retriever.getFrameAtTime(slot * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { full ->
                            Bitmap.createScaledBitmap(full, 320, 180, true).also { if (it !== full) full.recycle() }
                        }
                    }
                    currentCoroutineContext().ensureActive()
                    image
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) { null }
                catch (_: OutOfMemoryError) { null }
                finally { source?.close(); runCatching { retriever.release() } }
            }
        }
        if (mediaKey == sourceKey && bitmap != null) images.put(key, bitmap)
        return bitmap
    }
    companion object { private val decoder = Semaphore(1) }
}

/** Strict HTTP ranges, bounded bytes, timeouts, and a small compressed-data cache. */
internal class PreviewRangeSource(
    private val url: String,
    private val headers: Map<String, String>,
    private val active: () -> Boolean
) : MediaDataSource() {
    private val closed = AtomicBoolean(false)
    private val started = SystemClock.elapsedRealtime()
    private val chunks = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > 24
    }
    private var length = -1L
    private var downloaded = 0L
    @Volatile private var call: Call? = null

    @Synchronized override fun getSize(): Long { if (length < 0) chunk(0); return length }

    @Synchronized override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || closed.get() || !active() || (length >= 0 && position >= length)) return -1
        var read = 0
        while (read < size) {
            val cursor = position + read
            if (length >= 0 && cursor >= length) break
            val start = cursor / CHUNK_SIZE * CHUNK_SIZE
            val data = chunk(start)
            val local = (cursor - start).toInt()
            val count = minOf(size - read, data.size - local)
            if (count <= 0) break
            data.copyInto(buffer, offset + read, local, local + count)
            read += count
        }
        return if (read == 0) -1 else read
    }

    private fun chunk(start: Long): ByteArray {
        if (closed.get() || !active() || SystemClock.elapsedRealtime() - started > 12_000 ||
            downloaded >= 16L * 1024 * 1024) throw IOException("Preview budget exhausted")
        chunks[start]?.let { return it }
        val end = if (length >= 0) minOf(start + CHUNK_SIZE - 1, length - 1) else start + CHUNK_SIZE - 1
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        val request = builder.header("Range", "bytes=" + start + "-" + end).header("Accept-Encoding", "identity").build()
        val nextCall = client.newCall(request)
        call = nextCall
        if (closed.get() || !active()) { nextCall.cancel(); throw IOException("Preview cancelled") }
        return nextCall.execute().use { response ->
            if (response.code != 206) throw IOException("Video does not support byte ranges")
            val range = response.header("Content-Range")?.let(CONTENT_RANGE::matchEntire) ?: throw IOException("Invalid range")
            val actualStart = range.groupValues[1].toLongOrNull()
            val actualEnd = range.groupValues[2].toLongOrNull()
            val total = range.groupValues[3].toLongOrNull()
            if (actualStart != start || actualEnd == null || actualEnd < start || actualEnd > end ||
                total == null || total <= actualEnd || (length >= 0 && length != total)) throw IOException("Unexpected range")
            length = total
            val expected = (actualEnd - start + 1).toInt()
            val data = ByteArray(expected)
            checkNotNull(response.body).byteStream().use { input ->
                var count = 0
                while (count < expected) {
                    if (closed.get() || !active()) throw IOException("Preview cancelled")
                    val next = input.read(data, count, expected - count)
                    if (next < 0) throw IOException("Incomplete range")
                    count += next
                }
            }
            downloaded += data.size
            chunks[start] = data
            data
        }
    }
    override fun close() { closed.set(true); call?.cancel() }

    companion object {
        private const val CHUNK_SIZE = 64L * 1024
        private val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
        private val client = OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    }
}

