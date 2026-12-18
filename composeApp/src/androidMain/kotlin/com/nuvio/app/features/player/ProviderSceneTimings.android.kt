package com.nuvio.app.features.player

import android.os.SystemClock
import com.nuvio.android.cinemana.ProviderSceneSkip
import com.nuvio.android.cinemana.ProviderSceneSkipSession
import com.nuvio.app.features.player.skip.SkipInterval

internal object ProviderSceneTimingCache {
    private val entries = android.util.LruCache<Pair<String, String>, ProviderSceneSkip>(256)

    fun record(url: String, data: ProviderSceneSkip) {
        entries.put(url to data.provider, data)
    }

    fun find(url: String, provider: String): ProviderSceneSkip? = entries.get(url to provider)
}

internal actual fun providerSceneTimings(url: String, provider: String?, payload: String?): ProviderSceneTimings? {
    val source = ProviderSceneSkip.sourceFor(provider) ?: return null
    val data = ProviderSceneSkip.fromPayload(payload, provider) ?: ProviderSceneTimingCache.find(url, source) ?: return null
    val session = ProviderSceneSkipSession(data)
    return object : ProviderSceneTimings {
        override val hasCuts = data.ranges.isNotEmpty()
        override val nativeIntervals = data.nativeSegments.map {
            SkipInterval(it.startMs / 1000.0, it.endMs / 1000.0, it.kind, source)
        }
        override fun matchesDuration(durationMs: Long) = data.matchesDuration(durationMs)
        override fun nextSeek(positionMs: Long, durationMs: Long, enabled: Boolean) =
            session.nextSeek(positionMs, durationMs, enabled, SystemClock.elapsedRealtime())
    }
}
