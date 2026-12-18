package com.nuvio.app.features.player

import com.nuvio.app.features.addons.AddonStorage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_no_subtitles_found
import org.jetbrains.compose.resources.getString

object SubtitleRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _addonSubtitles = MutableStateFlow<List<AddonSubtitle>>(emptyList())
    val addonSubtitles: StateFlow<List<AddonSubtitle>> = _addonSubtitles.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _loadingProgress = MutableStateFlow<SubtitleLoadingProgress?>(null)
    internal val loadingProgress: StateFlow<SubtitleLoadingProgress?> = _loadingProgress.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var activeFetchJob: Job? = null

    fun fetchAddonSubtitles(
        type: String,
        videoId: String,
        extras: SubtitleRequestExtras? = null,
    ) {
        activeFetchJob?.cancel()
        _loadingProgress.value = null
        activeFetchJob = scope.launch {
            executeSubtitleFetch(type, videoId, extras)
        }
    }

    /**
     * Like [fetchAddonSubtitles], but first computes the OpenSubtitles video hash
     * when the stream extras do not already contain one.
     */
    fun fetchAddonSubtitlesWithHashComputation(
        type: String,
        videoId: String,
        extras: SubtitleRequestExtras?,
        sourceUrl: String,
        sourceHeaders: Map<String, String>,
        onExtrasUpdated: (SubtitleRequestExtras) -> Unit,
    ) {
        activeFetchJob?.cancel()
        _loadingProgress.value = null
        activeFetchJob = scope.launch {
            _isLoading.value = true
            _error.value = null
            _addonSubtitles.value = emptyList()

            val enrichedExtras = try {
                val hashResult = computeVideoHash(sourceUrl, sourceHeaders)
                if (hashResult != null) {
                    val (hash, fileSize) = hashResult
                    val updated = (extras ?: SubtitleRequestExtras()).copy(
                        videoHash = hash,
                        videoSize = extras?.videoSize ?: fileSize,
                    )
                    onExtrasUpdated(updated)
                    updated
                } else extras
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                extras
            }

            executeSubtitleLoad(type, videoId, enrichedExtras)
        }
    }

    /** External add-on subtitles progressively, excluding bundled Cinemana/CEE. */
    fun externalAddonSubtitles(type: String, videoId: String): Flow<ExternalSubtitleBatch> =
        channelFlow {
            val bundledUrls = AddonStorage.bundledAddonUrls()
            val requests = addonSubtitleRequests(type, videoId)
                .filter { request ->
                    request.addonId != CINEMANA_SUBTITLE_ADDON_ID &&
                        request.addonId != CEE_SUBTITLE_ADDON_ID &&
                        bundledUrls.none { bundled -> request.url.isBundledAddonUrl(bundled) }
                }
            if (requests.isEmpty()) {
                send(ExternalSubtitleBatch(emptyList(), pendingAddons = 0, totalAddons = 0))
                return@channelFlow
            }
            var pending = requests.size
            val pendingLock = Mutex()
            supervisorScope {
                requests.forEach { request ->
                    launch {
                        val subtitles = loadAddonSubtitles(listOf(request))
                        val remaining = pendingLock.withLock { --pending }
                        send(ExternalSubtitleBatch(subtitles, remaining, requests.size))
                    }
                }
            }
        }

    fun clear() {
        activeFetchJob?.cancel()
        _loadingProgress.value = null
        _addonSubtitles.value = emptyList()
        _isLoading.value = false
        _error.value = null
    }

    private suspend fun executeSubtitleFetch(
        type: String,
        videoId: String,
        extras: SubtitleRequestExtras?,
    ) {
        _isLoading.value = true
        _error.value = null
        _addonSubtitles.value = emptyList()
        executeSubtitleLoad(type, videoId, extras)
    }

    private suspend fun executeSubtitleLoad(
        type: String,
        videoId: String,
        extras: SubtitleRequestExtras?,
    ) {
        val requests = addonSubtitleRequests(type, videoId, extras)
        if (requests.isEmpty()) {
            _isLoading.value = false
            return
        }

        _loadingProgress.value = SubtitleLoadingProgress(total = requests.size)
        val addonOrder = requests.map { it.addonName }.distinct().withIndex().associate { (index, name) -> name to index }
        val ordered = loadAddonSubtitles(requests) { request, subtitles ->
            _addonSubtitles.update { current ->
                (current + subtitles).sortedBy { addonOrder[it.addonName] ?: Int.MAX_VALUE }
            }
            _loadingProgress.update { progress ->
                progress?.copy(completed = progress.completed + 1, addonName = request.addonName)
            }
        }

        _addonSubtitles.value = ordered
        if (_addonSubtitles.value.isEmpty()) {
            _error.value = getString(Res.string.compose_player_no_subtitles_found)
        }
        _isLoading.value = false
    }
}

internal data class SubtitleLoadingProgress(
    val total: Int,
    val completed: Int = 0,
    val addonName: String? = null,
)

/**
 * True when this subtitle request URL belongs to a bundled add-on manifest
 * URL (the manifest itself or any resource under its base), regardless of
 * the manifest id the bundled add-on reports.
 */
private fun String.isBundledAddonUrl(bundledManifestUrl: String): Boolean {
    val bundled = bundledManifestUrl.trim().trimEnd('/')
    if (bundled.isBlank()) return false
    if (this == bundled) return true
    val base = bundled.removeSuffix("/manifest.json")
    return this == base || startsWith("$base/")
}
