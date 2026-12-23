package com.nuvio.app.features.livetv

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream
import platform.zlib.zlibVersion

/**
 * iOS actual for EPG decompression, mirroring the Android actual:
 * - [LiveTvEpgCompression.Plain] passes through untouched.
 * - [LiveTvEpgCompression.Gzip] is inflated with the system zlib
 *   (`windowBits = 31`, gzip wrapper; concatenated gzip members are read
 *   too, like Java's `GZIPInputStream`).
 * - [LiveTvEpgCompression.Zip] picks the first `.xml`/`.xmltv` entry (else
 *   the first file entry, same preference as Android) and inflates its raw
 *   DEFLATE stream (`windowBits = -15`) or copies it when stored.
 * - [LiveTvEpgCompression.Xz] has no decoder in the iOS system libraries
 *   (neither zlib nor the Compression framework speaks XZ/LZMA2), so it
 *   fails with a clear message instead of garbage output.
 *
 * The decompressed size is capped at `maxOutputBytes` exactly like Android:
 * producing even one byte more is an error, never a silent truncation.
 */
internal actual fun decompressLiveTvEpgPayload(
    compression: LiveTvEpgCompression,
    payload: ByteArray,
    maxOutputBytes: Int,
    onProgress: () -> Unit,
): LiveTvDecodedEpgPayload = when (compression) {
    LiveTvEpgCompression.Plain -> LiveTvDecodedEpgPayload(payload, payload.size)
    LiveTvEpgCompression.Gzip -> inflateWithZlib(
        payload = payload,
        inputOffset = 0,
        inputLength = payload.size,
        windowBits = GZIP_WINDOW_BITS,
        maxOutputBytes = maxOutputBytes,
        onProgress = onProgress,
        allowTrailingGzipMembers = true,
    )
    LiveTvEpgCompression.Zip -> readXmlTvZipEntry(payload, maxOutputBytes, onProgress)
    LiveTvEpgCompression.Xz -> error(
        "XZ-compressed XMLTV is not supported on iOS. " +
            "Use a gzip, zip or plain XMLTV EPG source instead.",
    )
}

private const val GZIP_WINDOW_BITS = 31 // 15 + 16: gzip wrapper only, like GZIPInputStream
private const val RAW_DEFLATE_WINDOW_BITS = -15 // zip entries carry raw DEFLATE
private const val ESTIMATED_COMPRESSION_RATIO = 24L
private const val DEFAULT_BUFFER_SIZE = 8192

/**
 * Inflates `payload[inputOffset, inputOffset + inputLength)` with zlib.
 *
 * The output buffer is allowed to grow one byte past [maxOutputBytes] purely
 * as a probe: if that byte is ever produced the payload is over the limit
 * and this fails, matching Android's read-past-the-limit check.
 */
@OptIn(ExperimentalForeignApi::class)
private fun inflateWithZlib(
    payload: ByteArray,
    inputOffset: Int,
    inputLength: Int,
    windowBits: Int,
    maxOutputBytes: Int,
    onProgress: () -> Unit,
    allowTrailingGzipMembers: Boolean,
): LiveTvDecodedEpgPayload {
    require(maxOutputBytes > 0) { "Decompressed XMLTV payload exceeds the safe size limit." }
    require(inputLength > 0) { "Compressed XMLTV payload is empty." }
    require(inputOffset >= 0 && inputOffset + inputLength <= payload.size) {
        "Compressed XMLTV payload is corrupt."
    }

    val capacityLimit = maxOutputBytes + 1
    val estimatedSize = (inputLength.toLong() * ESTIMATED_COMPRESSION_RATIO)
        .coerceIn(
            minOf(DEFAULT_BUFFER_SIZE, capacityLimit).toLong(),
            capacityLimit.toLong(),
        )
        .toInt()
    var output = ByteArray(estimatedSize)
    var totalBytes = 0

    payload.usePinned { inputPinned ->
        memScoped {
            val stream = alloc<z_stream>()
            stream.zalloc = null
            stream.zfree = null
            stream.opaque = null
            stream.next_in = inputPinned.addressOf(inputOffset).reinterpret()
            stream.avail_in = inputLength.toUInt()

            // inflateInit2 is a C macro, so call the real inflateInit2_ with
            // the runtime zlib version string and the struct size.
            val initResult = inflateInit2_(
                stream.ptr,
                windowBits,
                zlibVersion(),
                sizeOf<z_stream>().toInt(),
            )
            if (initResult != Z_OK) {
                error("Could not initialise zlib inflate (error $initResult).")
            }
            try {
                while (true) {
                    onProgress()
                    if (totalBytes == output.size) {
                        if (output.size >= capacityLimit) {
                            error("Decompressed XMLTV payload exceeds the safe size limit.")
                        }
                        output = output.copyOf(minOf(capacityLimit, output.size * 2))
                    }

                    val availInBefore = stream.avail_in.toInt()
                    val availOutBefore = output.size - totalBytes
                    var result = Z_OK
                    output.usePinned { outputPinned ->
                        stream.next_out = outputPinned.addressOf(totalBytes).reinterpret()
                        stream.avail_out = availOutBefore.toUInt()
                        result = inflate(stream.ptr, Z_NO_FLUSH)
                    }
                    totalBytes += availOutBefore - stream.avail_out.toInt()

                    when (result) {
                        Z_STREAM_END -> {
                            val remaining = stream.avail_in.toInt()
                            val nextMemberOffset = inputOffset + inputLength - remaining
                            if (
                                allowTrailingGzipMembers &&
                                remaining > 0 &&
                                isGzipMagicAt(payload, nextMemberOffset)
                            ) {
                                // Concatenated gzip member: restart inflate on it.
                                inflateEnd(stream.ptr)
                                stream.zalloc = null
                                stream.zfree = null
                                stream.opaque = null
                                stream.next_in =
                                    inputPinned.addressOf(nextMemberOffset).reinterpret()
                                stream.avail_in = remaining.toUInt()
                                val reinitResult = inflateInit2_(
                                    stream.ptr,
                                    windowBits,
                                    zlibVersion(),
                                    sizeOf<z_stream>().toInt(),
                                )
                                if (reinitResult != Z_OK) {
                                    error(
                                        "Could not initialise zlib inflate " +
                                            "(error $reinitResult).",
                                    )
                                }
                                continue
                            }
                            break
                        }
                        Z_OK -> {
                            val madeProgress =
                                stream.avail_in.toInt() != availInBefore ||
                                    stream.avail_out.toInt() != availOutBefore
                            if (!madeProgress) {
                                error("Compressed XMLTV payload is corrupt or truncated.")
                            }
                        }
                        else -> error(
                            "Compressed XMLTV payload is corrupt (zlib error $result).",
                        )
                    }
                }
            } finally {
                inflateEnd(stream.ptr)
            }
        }
    }

    require(totalBytes <= maxOutputBytes) {
        "Decompressed XMLTV payload exceeds the safe size limit."
    }
    return LiveTvDecodedEpgPayload(output, totalBytes)
}

private fun isGzipMagicAt(payload: ByteArray, offset: Int): Boolean =
    offset >= 0 &&
        offset + 1 < payload.size &&
        (payload[offset].toInt() and 0xFF) == 0x1F &&
        (payload[offset + 1].toInt() and 0xFF) == 0x8B

// ---------------------------------------------------------------------------
// ZIP container parsing (pure Kotlin; zlib only inflates the chosen entry).
// ---------------------------------------------------------------------------

private class IosZipEntry(
    val name: String,
    val method: Int,
    /** Compressed size in bytes, or -1 when the local header does not carry it. */
    val compressedSize: Long,
    val dataOffset: Int,
)

private fun readXmlTvZipEntry(
    payload: ByteArray,
    maxOutputBytes: Int,
    onProgress: () -> Unit,
): LiveTvDecodedEpgPayload {
    onProgress()
    val entries = parseZipCentralDirectory(payload) ?: parseZipLocalHeaders(payload)
    val files = entries.filter { !it.name.endsWith("/") }
    val entry = files.firstOrNull { candidate ->
        val normalized = candidate.name.lowercase()
        normalized.endsWith(".xml") || normalized.endsWith(".xmltv")
    } ?: files.firstOrNull()
    requireNotNull(entry) { "ZIP archive does not contain an XMLTV file." }

    if (entry.dataOffset < 0 || entry.dataOffset > payload.size) {
        error("ZIP XMLTV entry could not be read.")
    }
    val available = payload.size - entry.dataOffset
    return when (entry.method) {
        ZIP_METHOD_STORED -> {
            val size = entry.compressedSize
            if (size < 0L) {
                error("ZIP XMLTV entry could not be read.")
            }
            require(size <= maxOutputBytes.toLong()) {
                "Decompressed XMLTV payload exceeds the safe size limit."
            }
            if (size > available.toLong()) {
                error("ZIP XMLTV entry could not be read.")
            }
            val bytes = payload.copyOfRange(entry.dataOffset, entry.dataOffset + size.toInt())
            LiveTvDecodedEpgPayload(bytes, bytes.size)
        }
        ZIP_METHOD_DEFLATE -> {
            val compressedLength = when {
                entry.compressedSize < 0L -> available // data-descriptor zip: zlib stops at stream end
                entry.compressedSize > available.toLong() ->
                    error("ZIP XMLTV entry could not be read.")
                else -> entry.compressedSize.toInt()
            }
            inflateWithZlib(
                payload = payload,
                inputOffset = entry.dataOffset,
                inputLength = compressedLength,
                windowBits = RAW_DEFLATE_WINDOW_BITS,
                maxOutputBytes = maxOutputBytes,
                onProgress = onProgress,
                allowTrailingGzipMembers = false,
            )
        }
        else -> error(
            "ZIP XMLTV entry uses unsupported compression method ${entry.method}.",
        )
    }
}

private const val ZIP_METHOD_STORED = 0
private const val ZIP_METHOD_DEFLATE = 8

private const val ZIP_LOCAL_HEADER_SIGNATURE = 0x04034b50L
private const val ZIP_CENTRAL_HEADER_SIGNATURE = 0x02014b50L
private const val ZIP_END_OF_CENTRAL_DIR_SIGNATURE = 0x06054b50L
private const val ZIP64_SENTINEL = 0xFFFFFFFFL

/**
 * Reads the central directory, which carries authoritative entry sizes even
 * for archives written with data descriptors. Returns `null` when there is
 * no usable central directory (caller falls back to local headers).
 */
private fun parseZipCentralDirectory(payload: ByteArray): List<IosZipEntry>? {
    val eocdOffset = findEndOfCentralDirectory(payload) ?: return null
    val entryCount = payload.u16LE(eocdOffset + 10)
    val centralDirOffset = payload.u32LE(eocdOffset + 16)
    if (centralDirOffset == ZIP64_SENTINEL || centralDirOffset > payload.size.toLong()) {
        return null
    }

    val entries = mutableListOf<IosZipEntry>()
    var offset = centralDirOffset.toInt()
    repeat(entryCount) {
        if (offset + 46 > payload.size) return null
        if (payload.u32LE(offset) != ZIP_CENTRAL_HEADER_SIGNATURE) return null
        val method = payload.u16LE(offset + 10)
        val compressedSize = payload.u32LE(offset + 20)
        val nameLength = payload.u16LE(offset + 28)
        val extraLength = payload.u16LE(offset + 30)
        val commentLength = payload.u16LE(offset + 32)
        val localHeaderOffset = payload.u32LE(offset + 42)
        val nameStart = offset + 46
        val nameEnd = nameStart + nameLength
        if (nameEnd > payload.size) return null
        val name = payload.decodeToString(nameStart, nameEnd)

        if (compressedSize != ZIP64_SENTINEL && localHeaderOffset != ZIP64_SENTINEL) {
            val dataOffset = zipEntryDataOffset(payload, localHeaderOffset)
            if (dataOffset != null) {
                entries += IosZipEntry(name, method, compressedSize, dataOffset)
            }
        }
        offset = nameEnd + extraLength + commentLength
    }
    return entries.takeIf { it.isNotEmpty() }
}

private fun findEndOfCentralDirectory(payload: ByteArray): Int? {
    if (payload.size < 22) return null
    val searchStart = maxOf(0, payload.size - 22 - 0xFFFF)
    var offset = payload.size - 22
    while (offset >= searchStart) {
        if (payload.u32LE(offset) == ZIP_END_OF_CENTRAL_DIR_SIGNATURE) {
            val commentLength = payload.u16LE(offset + 20)
            if (offset + 22 + commentLength == payload.size) return offset
        }
        offset--
    }
    return null
}

/** Data offset of the entry whose local header sits at [localHeaderOffset]. */
private fun zipEntryDataOffset(payload: ByteArray, localHeaderOffset: Long): Int? {
    if (localHeaderOffset < 0L || localHeaderOffset + 30 > payload.size.toLong()) return null
    val offset = localHeaderOffset.toInt()
    if (payload.u32LE(offset) != ZIP_LOCAL_HEADER_SIGNATURE) return null
    val nameLength = payload.u16LE(offset + 26)
    val extraLength = payload.u16LE(offset + 28)
    val dataOffset = offset + 30 + nameLength + extraLength
    return dataOffset.takeIf { it <= payload.size }
}

/**
 * Fallback sequential scan of local file headers, like Android's
 * `ZipInputStream`. Scanning stops at the first entry whose compressed size
 * is not in its local header (data-descriptor archives without a central
 * directory); that entry itself is still returned with unknown size.
 */
private fun parseZipLocalHeaders(payload: ByteArray): List<IosZipEntry> {
    val entries = mutableListOf<IosZipEntry>()
    var offset = 0
    while (offset + 30 <= payload.size) {
        if (payload.u32LE(offset) != ZIP_LOCAL_HEADER_SIGNATURE) break
        val flags = payload.u16LE(offset + 6)
        val method = payload.u16LE(offset + 8)
        val compressedSize = payload.u32LE(offset + 18)
        val nameLength = payload.u16LE(offset + 26)
        val extraLength = payload.u16LE(offset + 28)
        val nameStart = offset + 30
        val nameEnd = nameStart + nameLength
        val dataOffset = nameEnd + extraLength
        if (dataOffset > payload.size) break
        val name = payload.decodeToString(nameStart, nameEnd)

        val hasDataDescriptor = flags and 0x08 != 0
        val knownSize = if (hasDataDescriptor && compressedSize == 0L) {
            -1L
        } else {
            compressedSize
        }
        entries += IosZipEntry(name, method, knownSize, dataOffset)
        if (knownSize < 0L || knownSize == ZIP64_SENTINEL) break

        var nextOffset = dataOffset.toLong() + knownSize
        if (hasDataDescriptor) {
            // Optional descriptor signature, then crc + compressed + uncompressed.
            if (
                nextOffset + 4 <= payload.size.toLong() &&
                payload.u32LE(nextOffset.toInt()) == 0x08074b50L
            ) {
                nextOffset += 16
            } else {
                nextOffset += 12
            }
        }
        if (nextOffset > payload.size.toLong()) break
        offset = nextOffset.toInt()
    }
    return entries
}

private fun ByteArray.u16LE(offset: Int): Int =
    (this[offset].toInt() and 0xFF) or ((this[offset + 1].toInt() and 0xFF) shl 8)

private fun ByteArray.u32LE(offset: Int): Long =
    (this[offset].toLong() and 0xFF) or
        ((this[offset + 1].toLong() and 0xFF) shl 8) or
        ((this[offset + 2].toLong() and 0xFF) shl 16) or
        ((this[offset + 3].toLong() and 0xFF) shl 24)
