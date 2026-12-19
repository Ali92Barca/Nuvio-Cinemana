package com.nuvio.app.features.player

import com.nuvio.android.IosTime
import com.nuvio.android.cinemana.ProviderSceneSkip
import com.nuvio.android.cinemana.ProviderSceneSkipSession
import com.nuvio.app.features.player.skip.SkipInterval

/** iOS counterpart of the Android LruCache-backed scene-timing cache. */
internal object ProviderSceneTimingCache {
    private const val MAX_ENTRIES = 256
    private val entries = linkedMapOf<Pair<String, String>, ProviderSceneSkip>()

    fun record(url: String, data: ProviderSceneSkip) {
        entries[url to data.provider] = data
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
    }

    fun find(url: String, provider: String): ProviderSceneSkip? = entries[url to provider]
}

internal actual fun providerSceneTimings(url: String, provider: String?, payload: String?): ProviderSceneTimings? {
    val source = ProviderSceneSkip.sourceFor(provider) ?: return null
    val data = ProviderSceneSkip.fromPayload(payload, provider)
        ?: ProviderSceneTimingCache.find(url, source) ?: return null
    val session = ProviderSceneSkipSession(data)
    return object : ProviderSceneTimings {
        override val hasCuts = data.ranges.isNotEmpty()
        override val nativeIntervals = data.nativeSegments.map {
            SkipInterval(it.startMs / 1000.0, it.endMs / 1000.0, it.kind, source)
        }
        override fun matchesDuration(durationMs: Long) = data.matchesDuration(durationMs)
        override fun nextSeek(positionMs: Long, durationMs: Long, enabled: Boolean) =
            session.nextSeek(positionMs, durationMs, enabled, IosTime.nowNanos() / 1_000_000L)
    }
}
