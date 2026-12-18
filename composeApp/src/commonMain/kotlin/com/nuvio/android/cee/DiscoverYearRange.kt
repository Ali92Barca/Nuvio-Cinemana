package com.nuvio.android.cee

internal fun discoverYearRange(value: String?, maximumYear: Int = 2100): IntRange? {
    val years = value?.split(',') ?: return null
    if (years.size !in 1..2) return null
    val start = years.first().toIntOrNull()?.takeIf { it in 1900..maximumYear } ?: return null
    val end = years.last().toIntOrNull()?.takeIf { it in start..maximumYear } ?: return null
    return start..end
}