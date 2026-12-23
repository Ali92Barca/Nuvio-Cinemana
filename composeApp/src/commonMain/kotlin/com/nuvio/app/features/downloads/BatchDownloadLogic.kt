package com.nuvio.app.features.downloads

import com.nuvio.app.features.player.AddonSubtitle
import com.nuvio.app.features.player.addonSubtitleMatchesLanguage
import com.nuvio.app.features.player.normalizeSubtitleProviderAddonId
import com.nuvio.app.features.streams.StreamItem

/**
 * Pure logic for the batch (season) download improvement: episode selection
 * presets, source-pattern ranking with per-episode fallback, queue ordering,
 * subtitle-choice matching and 0 B stall decisions. Kept free of platform and
 * repository state so it is unit-testable in commonTest.
 */

// ---------------------------------------------------------------- selection

internal data class BatchEpisodeCandidate(
    val seasonNumber: Int?,
    val episodeNumber: Int?,
    val watched: Boolean = false,
    val downloaded: Boolean = false,
)

internal enum class BatchSelectionPreset {
    All,
    Season,
    Range,
    UnwatchedOnly,
    NotDownloadedOnly,
}

/**
 * Indices selected by [preset]. Already-downloaded episodes are always
 * excluded, whatever the preset, so a batch never re-downloads them.
 * [range] applies to episode numbers inside [season] (or every season when
 * [season] is null).
 */
internal fun batchSelection(
    candidates: List<BatchEpisodeCandidate>,
    preset: BatchSelectionPreset,
    season: Int? = null,
    range: IntRange? = null,
): Set<Int> = candidates.indices.filterTo(mutableSetOf()) { index ->
    val candidate = candidates[index]
    if (candidate.downloaded) return@filterTo false
    when (preset) {
        BatchSelectionPreset.All -> true
        BatchSelectionPreset.Season -> candidate.seasonNumber == season
        BatchSelectionPreset.Range -> {
            val episode = candidate.episodeNumber ?: return@filterTo false
            (season == null || candidate.seasonNumber == season) &&
                (range == null || episode in range)
        }
        BatchSelectionPreset.UnwatchedOnly -> !candidate.watched
        BatchSelectionPreset.NotDownloadedOnly -> true
    }
}

/** Parses "3", "3-12" or "3..12" (either order) into an episode range. */
internal fun parseEpisodeRange(text: String): IntRange? {
    val cleaned = text.trim().replace("..", "-").replace('–', '-').replace('—', '-')
    if (cleaned.isEmpty()) return null
    val parts = cleaned.split('-').map { it.trim() }.filter { it.isNotEmpty() }
    val numbers = parts.map { it.toIntOrNull()?.takeIf { value -> value > 0 } ?: return null }
    return when (numbers.size) {
        1 -> numbers[0]..numbers[0]
        2 -> minOf(numbers[0], numbers[1])..maxOf(numbers[0], numbers[1])
        else -> null
    }
}

// ------------------------------------------------------------- source choice

/**
 * The source choice made once for the whole batch (e.g. Cinemana 1080p).
 * [providerAddonId] blank means automatic: rank by quality only.
 */
internal data class BatchSourcePattern(
    val providerAddonId: String = "",
    val providerName: String = "",
    val qualityKey: String = "",
    val qualityHeight: Int = 0,
    val preferredQualityHeight: Int? = null,
) {
    val isAutomatic: Boolean get() = providerAddonId.isBlank()
}

/** Identity used to exclude an already-tried/failed source from fallback. */
internal fun DownloadSourceOption.batchSourceKey(): String =
    listOf(
        providerAddonId,
        qualityKey,
        stream.streamLabel,
        stream.description.orEmpty(),
        stream.playableDirectUrl.orEmpty(),
        stream.p2pInfoHash.orEmpty(),
    ).joinToString("|")

/**
 * Orders [options] for one episode against the batch [pattern]:
 * exact provider+quality first, then the same provider at the closest
 * quality, then other providers at the chosen quality, then everything else
 * by quality closeness. This is the per-episode fallback order: when the
 * chosen source is unavailable or fails, the next entry is tried.
 */
internal fun rankBatchSourceOptions(
    options: List<DownloadSourceOption>,
    pattern: BatchSourcePattern,
    excludedKeys: Set<String> = emptySet(),
): List<DownloadSourceOption> {
    val targetHeight = pattern.preferredQualityHeight
        ?: pattern.qualityHeight.takeIf { it > 0 }
    fun qualityDistance(option: DownloadSourceOption): Int {
        val height = option.downloadOptionQualityHeight()
        return when {
            targetHeight == null -> -height // best quality first
            height <= 0 -> Int.MAX_VALUE / 2
            else -> kotlin.math.abs(height - targetHeight)
        }
    }
    fun tier(option: DownloadSourceOption): Int {
        if (pattern.isAutomatic) return 0
        val sameProvider = normalizeSubtitleProviderAddonId(option.providerAddonId) ==
                normalizeSubtitleProviderAddonId(pattern.providerAddonId)
        val sameQuality = option.qualityKey == pattern.qualityKey ||
            (pattern.qualityHeight > 0 && option.downloadOptionQualityHeight() == pattern.qualityHeight)
        return when {
            sameProvider && sameQuality -> 0
            sameProvider -> 1
            sameQuality -> 2
            else -> 3
        }
    }
    return options
        .filter { it.batchSourceKey() !in excludedKeys }
        .sortedWith(
            compareBy<DownloadSourceOption> { tier(it) }
                .thenBy { qualityDistance(it) }
                .thenByDescending { it.downloadOptionQualityHeight() }
                .thenBy { it.providerName.lowercase() }
                .thenBy { it.stream.streamLabel.lowercase() },
        )
}

// ------------------------------------------------------------------- queue

internal data class BatchQueueEntry(
    val id: String,
    val status: DownloadStatus,
    val queueSequence: Long,
)

/**
 * The next entry allowed to run: exactly one concurrent download, in queue
 * (episode) order. Returns null while something is already downloading.
 */
internal fun nextBatchQueueEntry(entries: List<BatchQueueEntry>): BatchQueueEntry? {
    if (entries.any { it.status == DownloadStatus.Downloading }) return null
    return entries
        .filter { it.status == DownloadStatus.Waiting }
        .minWithOrNull(compareBy<BatchQueueEntry> { it.queueSequence }.thenBy { it.id })
}

/** 1-based position of [id] among waiting entries, or null when not waiting. */
internal fun batchQueuePosition(entries: List<BatchQueueEntry>, id: String): Int? {
    val waiting = entries
        .filter { it.status == DownloadStatus.Waiting }
        .sortedWith(compareBy<BatchQueueEntry> { it.queueSequence }.thenBy { it.id })
    val index = waiting.indexOfFirst { it.id == id }
    return if (index < 0) null else index + 1
}

// ------------------------------------------------------------------- stall

internal enum class StallAction {
    None,

    /** Restart the same source (partial file is resumed where supported). */
    RetrySameSource,

    /** Give up on this source and try the next ranked matching source. */
    FallbackSource,

    /** No retries/fallbacks left: fail this episode, queue moves on. */
    FailEpisode,
}

internal const val DOWNLOAD_CONNECT_TIMEOUT_MS = 45_000L
internal const val DOWNLOAD_STALL_TIMEOUT_MS = 60_000L
internal const val DOWNLOAD_MAX_STALL_RETRIES = 2
internal const val DOWNLOAD_MAX_FALLBACK_ATTEMPTS = 3

/**
 * Decides what to do with a downloading item whose bytes stopped growing.
 * A 0 B item gets the shorter connect timeout; an item with bytes gets the
 * stall timeout. Same source is retried first, then fallback sources.
 */
internal fun stallAction(
    nowEpochMs: Long,
    lastProgressAtEpochMs: Long,
    downloadedBytes: Long,
    stallRetryCount: Int,
    fallbackAttemptCount: Int,
    connectTimeoutMs: Long = DOWNLOAD_CONNECT_TIMEOUT_MS,
    stallTimeoutMs: Long = DOWNLOAD_STALL_TIMEOUT_MS,
): StallAction {
    if (lastProgressAtEpochMs <= 0L) return StallAction.None
    val timeout = if (downloadedBytes <= 0L) connectTimeoutMs else stallTimeoutMs
    if (nowEpochMs - lastProgressAtEpochMs < timeout) return StallAction.None
    return when {
        stallRetryCount < DOWNLOAD_MAX_STALL_RETRIES -> StallAction.RetrySameSource
        fallbackAttemptCount < DOWNLOAD_MAX_FALLBACK_ATTEMPTS -> StallAction.FallbackSource
        else -> StallAction.FailEpisode
    }
}

// ---------------------------------------------------------------- subtitles

/**
 * Picks this episode's subtitle for a batch [choice] from freshly fetched
 * add-on subtitles: exact add-on + language first, then the same language
 * from another add-on (the language matters more than the add-on).
 */
internal fun pickBatchAddonSubtitle(
    subtitles: List<AddonSubtitle>,
    choice: BatchSubtitleChoice,
): AddonSubtitle? {
    if (choice.mode != BatchSubtitleMode.ExternalAddon) return null
    val language = choice.language?.takeIf { it.isNotBlank() } ?: return subtitles.firstOrNull()
    val wantedAddon = normalizeSubtitleProviderAddonId(choice.addonId)
    return subtitles.firstOrNull { subtitle ->
        normalizeSubtitleProviderAddonId(subtitle.addonId) == wantedAddon &&
            addonSubtitleMatchesLanguage(subtitle, language)
    } ?: subtitles.firstOrNull { addonSubtitleMatchesLanguage(it, language) }
}

/** True when the stream itself carries/announces an Arabic subtitle. */
internal fun streamHasArabicSubtitle(stream: StreamItem): Boolean {
    if (stream.externalSubtitles.any { subtitle ->
            subtitle.language.trim().lowercase() in setOf("ar", "ara", "arabic", "ar-eg", "ar-sa") ||
                subtitle.name.orEmpty().contains("arab", ignoreCase = true) ||
                subtitle.name.orEmpty().contains("عرب")
        }
    ) {
        return true
    }
    val parsedLanguages = stream.clientResolve?.stream?.raw?.parsed?.languages.orEmpty()
    if (parsedLanguages.any { it.trim().lowercase() in setOf("ar", "ara", "arabic") }) return true
    val text = listOfNotNull(stream.name, stream.title, stream.description).joinToString("\n")
    return text.contains("arabic", ignoreCase = true) ||
        text.contains("عربية") ||
        text.contains("عربي") ||
        Regex("(?i)(?<![a-z])ar(?![a-z])").containsMatchIn(
            text.lines().firstOrNull { line ->
                line.contains("sub", ignoreCase = true) || line.contains("ترجمة")
            }.orEmpty(),
        )
}

/**
 * Supplemental full-description lines for a source option (quality, codec,
 * size, audio, subtitle languages incl. Arabic presence, tags) that are not
 * already inside the stream's own name/description, which the source card
 * renders in full. Nothing is truncated: the UI wraps every line.
 */
internal fun downloadSourceDetailLines(option: DownloadSourceOption): List<String> {
    val stream = option.stream
    val parsed = stream.clientResolve?.stream?.raw?.parsed
    val existing = listOfNotNull(stream.name, stream.title, stream.description)
        .joinToString("\n")
        .lowercase()
    val lines = mutableListOf<String>()

    fun add(label: String, values: List<String>) {
        val cleaned = values.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        if (cleaned.isEmpty()) return
        if (cleaned.all { it.lowercase() in existing }) return
        lines += "$label: ${cleaned.joinToString(" • ")}"
    }

    add("الجودة", listOfNotNull(option.qualityLabel.takeIf { it.isNotBlank() }, parsed?.quality))
    add("الكودك", listOfNotNull(parsed?.codec, parsed?.bitDepth?.let { "$it-bit" }))
    add("HDR", parsed?.hdr.orEmpty())
    add("الصوت", parsed?.audio.orEmpty() + parsed?.channels.orEmpty())
    add("اللغات", parsed?.languages.orEmpty())
    val subtitleLanguages = stream.externalSubtitles
        .map { it.language.trim() }
        .filter { it.isNotBlank() && !it.equals("und", ignoreCase = true) }
        .distinct()
    if (subtitleLanguages.isNotEmpty() || streamHasArabicSubtitle(stream)) {
        val label = buildList {
            addAll(subtitleLanguages)
            if (streamHasArabicSubtitle(stream)) add("توجد ترجمة عربية")
        }.distinct()
        lines += "الترجمة: ${label.joinToString(" • ")}"
    }
    val sizeBytes = stream.behaviorHints.videoSize?.takeIf { it > 0L }
        ?: stream.clientResolve?.stream?.raw?.size?.takeIf { it > 0L }
    if (sizeBytes != null) {
        lines += "الحجم: ${formatBytes(sizeBytes)}"
    }
    add("الإصدار", listOfNotNull(parsed?.edition, parsed?.group, parsed?.network))
    val badgeNames = stream.badges.map { it.name.trim() }.filter { it.isNotBlank() }
    add("العلامات", badgeNames)
    return lines.distinct()
}

/**
 * Subtitle languages the chosen source itself carries/announces (its own
 * subtitle list, plus Arabic announced in its description). This is the
 * "embedded" info shown above the external-subtitle checkbox; it is read
 * from the selected stream, never guessed.
 */
internal fun streamEmbeddedSubtitleLanguages(stream: StreamItem): List<String> {
    val languages = stream.externalSubtitles
        .map { it.language.trim().lowercase() }
        .filter { it.isNotBlank() && it != "und" && it != "unknown" }
        .toMutableList()
    if (streamHasArabicSubtitle(stream) && languages.none { it in setOf("ar", "ara", "arabic") }) {
        languages += "ar"
    }
    return languages.distinct()
}

/** Arabic display name for a subtitle language code/name. */
internal fun subtitleLanguageArabicName(code: String): String =
    when (code.trim().lowercase()) {
        "ar", "ara", "arabic", "ar-eg", "ar-sa" -> "عربية"
        "en", "eng", "english" -> "إنجليزية"
        "fr", "fra", "fre", "french" -> "فرنسية"
        "es", "spa", "spanish" -> "إسبانية"
        "de", "deu", "ger", "german" -> "ألمانية"
        "it", "ita", "italian" -> "إيطالية"
        "pt", "por", "portuguese" -> "برتغالية"
        "ru", "rus", "russian" -> "روسية"
        "tr", "tur", "turkish" -> "تركية"
        "fa", "fas", "per", "persian" -> "فارسية"
        "ur", "urd", "urdu" -> "أردية"
        "hi", "hin", "hindi" -> "هندية"
        "ja", "jpn", "japanese" -> "يابانية"
        "ko", "kor", "korean" -> "كورية"
        "zh", "zho", "chi", "chinese" -> "صينية"
        "nl", "nld", "dut", "dutch" -> "هولندية"
        "pl", "pol", "polish" -> "بولندية"
        "sv", "swe", "swedish" -> "سويدية"
        "da", "dan", "danish" -> "دنماركية"
        "no", "nor", "norwegian" -> "نرويجية"
        "fi", "fin", "finnish" -> "فنلندية"
        "id", "ind", "indonesian" -> "إندونيسية"
        "ms", "msa", "may", "malay" -> "ماليزية"
        "th", "tha", "thai" -> "تايلندية"
        "vi", "vie", "vietnamese" -> "فيتنامية"
        "uk", "ukr", "ukrainian" -> "أوكرانية"
        "he", "heb", "hebrew" -> "عبرية"
        "ku", "kur", "kurdish" -> "كردية"
        else -> code.trim()
    }

private fun subtitleLanguageMatchesCode(language: String, code: String): Boolean {
    val normalized = language.trim().lowercase()
    val target = code.trim().lowercase()
    if (normalized == target) return true
    val aliases = mapOf(
        "ar" to setOf("ara", "arabic", "ar-eg", "ar-sa"),
        "en" to setOf("eng", "english"),
        "fr" to setOf("fra", "fre", "french"),
        "es" to setOf("spa", "spanish"),
        "de" to setOf("deu", "ger", "german"),
        "it" to setOf("ita", "italian"),
        "pt" to setOf("por", "portuguese"),
        "ru" to setOf("rus", "russian"),
        "tr" to setOf("tur", "turkish"),
        "ja" to setOf("jpn", "japanese"),
        "ko" to setOf("kor", "korean"),
        "zh" to setOf("zho", "chi", "chinese"),
    )
    return normalized in aliases[target].orEmpty() ||
        aliases.entries.any { (key, values) -> target in values && normalized == key }
}

/**
 * Top info line for the subtitle step: what embedded subtitle the chosen
 * source carries. With an explicit favorite/default language only that
 * language is reported; without one, every embedded language is listed.
 */
internal fun embeddedSubtitleInfoText(
    embeddedLanguages: List<String>,
    primaryLanguage: String?,
    secondaryLanguage: String?,
    sourceMatchedAvailable: Boolean = false,
    sourceKnown: Boolean = true,
): String {
    val explicit = listOf(primaryLanguage, secondaryLanguage)
        .mapNotNull { it?.trim()?.lowercase()?.takeIf { value -> value.isNotBlank() } }
        .filterNot { it in setOf("none", "forced", "device", "default", "und", "unknown") }
        .distinct()
    if (!sourceKnown) {
        return "الترجمة المضمنة تعتمد على مصدر كل حلقة اللي ينختار تلقائياً."
    }
    if (embeddedLanguages.isEmpty()) {
        return if (sourceMatchedAvailable) {
            "ترجمة عربية متوفرة من نفس المصدر."
        } else {
            "لا توجد ترجمة مضمنة بالمصدر المختار."
        }
    }
    if (explicit.isNotEmpty()) {
        val present = explicit.filter { code ->
            embeddedLanguages.any { subtitleLanguageMatchesCode(it, code) }
        }
        if (present.isNotEmpty()) {
            val names = present.joinToString(" و") { subtitleLanguageArabicName(it) }
            return "تحتوي على ترجمة $names مضمنة."
        }
        val available = embeddedLanguages
            .joinToString("، ") { subtitleLanguageArabicName(it) }
        return "لا توجد ترجمة مضمنة بلغتك المفضلة. المتوفر بالمصدر: $available."
    }
    val names = embeddedLanguages.joinToString("، ") { subtitleLanguageArabicName(it) }
    return "تحتوي على ترجمة مضمنة: $names."
}

// ------------------------------------------------------- queue manipulation

/** Sequence that puts an entry ahead of every existing queue entry. */
internal fun frontQueueSequence(sequences: Collection<Long>): Long =
    (sequences.minOrNull() ?: 1L) - 1L

/**
 * Visible queue state for the card/details page. Never claims the queue is
 * starting while it is actually paused, in retry backoff, or blocked: the
 * label always matches what the runner is really doing.
 */
internal fun batchQueueStateLabel(
    queuePaused: Boolean,
    hasDownloading: Boolean,
    runnableJobs: Int,
    pausedJobs: Int,
    nextAttemptAtEpochMs: Long?,
    nowEpochMs: Long,
    activityLabel: String?,
    lastError: String?,
): String = when {
    queuePaused -> "القائمة متوقفة مؤقتاً — استأنفها حتى تكمل تلقائياً"
    hasDownloading -> "الحلقة الحالية جارية، والباقي يبدأ تلقائياً بالترتيب"
    activityLabel != null -> activityLabel
    runnableJobs == 0 && pausedJobs > 0 ->
        "كل الحلقات المنتظرة متوقفة مؤقتاً — استأنف حلقة حتى تبدي"
    nextAttemptAtEpochMs != null && nextAttemptAtEpochMs > nowEpochMs -> {
        val seconds = ((nextAttemptAtEpochMs - nowEpochMs) / 1_000L).coerceAtLeast(1L)
        val wait = if (seconds >= 60L) "${seconds / 60L} دقيقة" else "$seconds ثانية"
        val reason = lastError?.let { " — $it" } ?: ""
        "إعادة محاولة المصدر بعد $wait$reason"
    }
    runnableJobs > 0 -> "جارٍ تجهيز الحلقة التالية من المصدر…"
    else -> "تبدأ تلقائياً الآن، واحدة في كل مرة بالترتيب"
}
