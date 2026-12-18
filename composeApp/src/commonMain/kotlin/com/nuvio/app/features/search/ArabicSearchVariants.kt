package com.nuvio.app.features.search

/**
 * Arabic search spelling variants, adapted from the TV CEE search which
 * retries with ta-marbuta folded to ha (CeeResourceAdapter) and matches on a
 * normalized form. Mobile additionally expands a word-final ha to ta-marbuta
 * so «مناعه» finds «مناعة» and vice versa. The original query always comes
 * first; variants are only extra lookups whose results are merged/deduped.
 */
fun arabicSearchVariants(query: String): List<String> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return emptyList()
    val variants = linkedSetOf(trimmed)
    if ('ة' in trimmed) variants += trimmed.replace('ة', 'ه')
    // Word-final ه is how ta-marbuta is commonly typed (مناعه -> مناعة).
    val expanded = trimmed.split(Regex("\\s+")).joinToString(" ") { word ->
        if (word.length > 1 && word.endsWith('ه')) word.dropLast(1) + 'ة' else word
    }
    variants += expanded
    return variants.toList()
}

/** Folded comparison form: ة/ه, ى/ي and alef variants compare equal. */
fun normalizeArabicSearchText(value: String): String = value.trim().lowercase()
    .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ٱ', 'ا')
    .replace('ى', 'ي').replace('ة', 'ه')
    .replace(Regex("[\\u064B-\\u0652\\u0670\\u0640]"), "")
    .replace(Regex("[\\s\\p{Punct}]+"), "")
