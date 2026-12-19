package com.nuvio.android

import platform.Foundation.NSCalendar
import platform.Foundation.NSCalendarUnitYear
import platform.Foundation.NSDate
import platform.Foundation.NSString
import platform.Foundation.decomposedStringWithCompatibilityMapping
import platform.Foundation.timeIntervalSince1970

/**
 * Small iOS stand-ins for the java.* helpers the Cinemana/CEE providers
 * use on Android, so the provider sources stay near-verbatim copies.
 */
internal object IosUrlCodec {
    private const val HEX = "0123456789ABCDEF"

    /** java.net.URLEncoder.encode(value, "UTF-8") semantics. */
    fun encode(value: String): String {
        val out = StringBuilder()
        for (byte in value.encodeToByteArray()) {
            val code = byte.toInt() and 0xFF
            val ch = code.toChar()
            when {
                ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' ||
                    ch == '.' || ch == '-' || ch == '*' || ch == '_' -> out.append(ch)
                ch == ' ' -> out.append('+')
                else -> {
                    out.append('%')
                    out.append(HEX[code shr 4])
                    out.append(HEX[code and 0x0F])
                }
            }
        }
        return out.toString()
    }

    /** java.net.URLDecoder.decode(value, "UTF-8") semantics. */
    fun decode(value: String): String {
        val bytes = mutableListOf<Byte>()
        var index = 0
        while (index < value.length) {
            when (val ch = value[index]) {
                '+' -> {
                    bytes.add(' '.code.toByte())
                    index++
                }
                '%' -> {
                    val hex = value.substring(index + 1, minOf(index + 3, value.length))
                    val decoded = hex.toIntOrNull(16)
                    if (decoded != null && hex.length == 2) {
                        bytes.add(decoded.toByte())
                        index += 3
                    } else {
                        bytes.addAll(ch.toString().encodeToByteArray().toList())
                        index++
                    }
                }
                else -> {
                    // Copy the whole UTF-8 sequence for this code point.
                    val end = if (ch.isHighSurrogate() && index + 1 < value.length) {
                        index + 2
                    } else {
                        index + 1
                    }
                    bytes.addAll(value.substring(index, end).encodeToByteArray().toList())
                    index = end
                }
            }
        }
        return bytes.toByteArray().decodeToString()
    }
}

internal object IosYear {
    /** java.time.Year.now().value */
    fun now(): Int =
        NSCalendar.currentCalendar.component(NSCalendarUnitYear, NSDate()).toInt()
}

internal object IosTime {
    /** System.currentTimeMillis() */
    fun nowMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()

    /** System.nanoTime() — monotonic, for TTL arithmetic only. */
    fun nowNanos(): Long =
        (platform.Foundation.NSProcessInfo.processInfo.systemUptime * 1_000_000_000.0).toLong()
}

internal object IosText {
    /**
     * java.text.Normalizer.normalize(value, Form.NFKD) followed by the
     * callers' combining-mark stripping; decomposition only here.
     */
    fun normalizeNfkd(value: String): String =
        (value as NSString).decomposedStringWithCompatibilityMapping

    /** String.format(Locale.ROOT, "%.1f", value) */
    fun formatOneDecimal(value: Double): String {
        val scaled = kotlin.math.round(value * 10.0).toLong()
        val sign = if (scaled < 0) "-" else ""
        val magnitude = kotlin.math.abs(scaled)
        return "$sign${magnitude / 10}.${magnitude % 10}"
    }
}

/** The java.net.URI fields the providers read from their own URLs. */
internal class IosUri private constructor(
    val scheme: String?,
    val host: String?,
    val port: Int,
    val userInfo: String?,
    val rawPath: String,
) {
    companion object {
        fun parse(url: String): IosUri {
            val schemeEnd = url.indexOf("://")
            val scheme = if (schemeEnd > 0) url.substring(0, schemeEnd) else null
            val rest = if (schemeEnd > 0) url.substring(schemeEnd + 3) else url
            val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
                .let { if (it < 0) rest.length else it }
            val authority = rest.substring(0, authorityEnd)
            val userInfo = authority.substringBefore('@', "").ifEmpty { null }
            val hostPort = authority.substringAfter('@')
            val host = hostPort.substringBefore(':').ifEmpty { null }
            val port = hostPort.substringAfter(':', "").toIntOrNull() ?: -1
            val afterAuthority = rest.substring(authorityEnd)
            val rawPath = afterAuthority.substringBefore('?').substringBefore('#')
            return IosUri(scheme, host, port, userInfo, rawPath)
        }
    }
}
