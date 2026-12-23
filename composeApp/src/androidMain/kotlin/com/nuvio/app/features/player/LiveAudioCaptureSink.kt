@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.nuvio.app.features.player

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

internal data class LiveAudioCaptureSnapshot(
    val samples: List<AudioFingerprint>,
    /** Media position extrapolated to [clockAtMs], in the samples' time base. */
    val positionMs: Long,
    val clockAtMs: Long,
    val capturedMs: Long,
)

internal data class LiveAudioCaptureDiagnostic(
    val external: Boolean,
    val running: Boolean,
    val capturing: Boolean,
    val clockAgeMs: Long?,
    val capturedMs: Long,
    val samples: Int,
)

/**
 * Fingerprint capture sink for one side (main channel or external station),
 * adapted from the TV AudioSyncCaptureSink energy path. It only reads PCM
 * consumed by the wrapped sink; nothing is modified.
 *
 * The renderer thread downmixes/downsample to 16 kHz mono and enqueues a
 * bounded chunk; the 4-band energy fingerprint (100 ms bins) runs on a
 * dedicated worker, so capture can never choke listening. The queue is
 * bounded and drops instead of blocking playback; a dropped chunk is a time
 * gap the matcher already rejects. History ring is 180 s per side so a
 * +/-120 s difference keeps real overlap.
 *
 * [forcePcm] rejects encoded (passthrough/offload) formats so the decoder
 * produces PCM while external audio is active — live external-audio path
 * only; films never get this sink.
 */
internal class LiveAudioCaptureSink(
    sink: AudioSink,
    val external: Boolean,
    private val selected: () -> Boolean = { true },
    private val forcePcm: () -> Boolean = { false },
    private val captureEnabled: () -> Boolean,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) : ForwardingAudioSink(sink) {

    private sealed interface CaptureWork
    private class Chunk(val mono: FloatArray, val startTimeUs: Long, val rate: Int) : CaptureWork
    private object ResetWork : CaptureWork
    private class BarrierWork(val latch: CountDownLatch) : CaptureWork

    private val queue = ArrayBlockingQueue<CaptureWork>(512)
    private val stateLock = Object()
    @Volatile private var worker: Thread? = null
    @Volatile private var released = false
    @Volatile private var droppedChunks = 0L

    private var listener: AudioSink.Listener? = null
    @Volatile private var rate = 0
    @Volatile private var channels = 0
    @Volatile private var encoding = 0
    @Volatile private var running = false
    @Volatile private var clockMs = Long.MIN_VALUE
    @Volatile private var clockAt = 0L
    @Volatile private var active = false

    // Worker-thread fingerprint state.
    private var currentBin = Long.MIN_VALUE
    private var count = 0
    private var low = 0.0
    private var middle = 0.0
    private var high = 0.0
    private val energy = DoubleArray(4)
    private var alphaLow = 0.0
    private var alphaMiddle = 0.0
    private var alphaHigh = 0.0
    private var analysisRate = 0
    private val history = java.util.ArrayDeque<AudioFingerprint>()

    // Renderer-thread downsample-to-16k state, carried across partial writes.
    private var dsSumMono = 0.0
    private var dsCount = 0
    private var dsPhase = 0
    private var dsRate = 0

    private fun resetDownsample() {
        dsSumMono = 0.0; dsCount = 0; dsPhase = 0; dsRate = 0
    }

    init {
        LiveExternalAudioSession.registerSink(this)
    }

    /** External-audio activation toggles PCM forcing; tell the renderer. */
    fun refreshForcePcm() {
        if (!released) listener?.onAudioCapabilitiesChanged()
    }

    fun clearHistory() {
        enqueue(ResetWork, blocking = false)
    }

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
        super.setListener(listener)
    }

    override fun supportsFormat(format: Format): Boolean =
        !forceDecode(format) && super.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int =
        if (forceDecode(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        if (forceDecode(format)) AudioOffloadSupport.DEFAULT_UNSUPPORTED
        else super.getFormatOffloadSupport(format)

    private fun forceDecode(format: Format): Boolean =
        forcePcm() && format.sampleMimeType != MimeTypes.AUDIO_RAW

    override fun configure(inputFormat: Format, specifiedBufferSize: Int, outputChannels: IntArray?) {
        resetDownsample()
        enqueue(ResetWork, blocking = false)
        rate = inputFormat.sampleRate
        channels = inputFormat.channelCount
        encoding = inputFormat.pcmEncoding
        super.configure(inputFormat, specifiedBufferSize, outputChannels)
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val start = buffer.position()
        val accepted = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val enabledNow = captureEnabled() && selected()
        if (active != enabledNow) {
            resetDownsample()
            enqueue(ResetWork, blocking = false)
            active = enabledNow
        }
        val currentRate = rate
        val currentChannels = channels
        val currentEncoding = encoding
        if (!enabledNow || currentRate <= 0 || currentChannels <= 0 ||
            currentEncoding !in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)
        ) {
            return accepted
        }
        val bytes = if (currentEncoding == C.ENCODING_PCM_FLOAT) 4 else 2
        val frameBytes = bytes * currentChannels
        val data = buffer.duplicate().order(ByteOrder.nativeOrder()).apply {
            position(start)
            limit(buffer.position())
        }
        val frames = data.remaining() / frameBytes
        if (frames <= 0) return accepted
        // Downmix + downsample to 16 kHz on the listening thread (cheap
        // averaging); the worker receives ~3x less data at 48 kHz.
        val targetRate = if (currentRate >= 16_000) 16_000 else currentRate
        if (dsRate != currentRate) {
            resetDownsample()
            dsRate = currentRate
        }
        val mono = FloatArray(frames)
        var frameIndex = 0
        var emitted = 0
        var firstEmittedFrame = -1
        while (data.remaining() >= frameBytes) {
            var value = 0.0
            repeat(currentChannels) {
                val raw = if (bytes == 4) data.float.toDouble() else data.short / 32768.0
                value += if (raw.isFinite()) raw.coerceIn(-1.0, 1.0) else 0.0
            }
            val monoValue = (value / currentChannels).let {
                if (it.isFinite()) it.coerceIn(-1.0, 1.0) else 0.0
            }
            dsSumMono += monoValue
            dsCount++
            dsPhase += targetRate
            if (dsPhase >= currentRate) {
                dsPhase -= currentRate
                mono[emitted] = (dsSumMono / dsCount).toFloat()
                if (firstEmittedFrame < 0) firstEmittedFrame = frameIndex
                emitted++
                dsSumMono = 0.0
                dsCount = 0
            }
            frameIndex++
        }
        if (emitted > 0) {
            val startFrame = start / frameBytes
            val chunkStartUs = presentationTimeUs +
                (startFrame + firstEmittedFrame) * 1_000_000L / currentRate
            enqueue(Chunk(mono.copyOf(emitted), chunkStartUs, targetRate), blocking = false)
        }
        val position = super.getCurrentPositionUs(false)
        if (position != Long.MIN_VALUE && position != C.TIME_UNSET) {
            clockMs = position / 1000
            clockAt = nowMs()
        }
        return accepted
    }

    private fun enqueue(work: CaptureWork, blocking: Boolean) {
        if (released) return
        ensureWorker()
        val offered = if (blocking) {
            runCatching { queue.put(work); true }.getOrDefault(false)
        } else {
            queue.offer(work)
        }
        if (offered) ensureWorker()
        if (!offered && work is Chunk) {
            val dropped = ++droppedChunks
            if (dropped == 1L || dropped % 100L == 0L) {
                android.util.Log.w(
                    "NuvioAudioSync",
                    "capture queue full: droppedChunks=$dropped external=$external (listening never blocks)",
                )
            }
        }
    }

    private fun ensureWorker() {
        if (worker?.isAlive == true) return
        synchronized(stateLock) {
            if (worker?.isAlive == true || released) return
            worker = Thread({ workerLoop() }, "NuvioAudioCapture-" + if (external) "ext" else "ref")
                .apply { isDaemon = true; start() }
        }
    }

    private fun workerLoop() {
        while (!released) {
            val work = try {
                queue.poll(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                break
            }
            if (work == null) {
                synchronized(stateLock) {
                    if (queue.isEmpty()) {
                        if (worker === Thread.currentThread()) worker = null
                        return
                    }
                }
                continue
            }
            when (work) {
                is Chunk -> processChunk(work)
                ResetWork -> resetCapture()
                is BarrierWork -> work.latch.countDown()
            }
        }
    }

    private fun drainQueue() {
        if (released || worker?.isAlive != true) return
        val latch = CountDownLatch(1)
        enqueue(BarrierWork(latch), blocking = true)
        runCatching { latch.await(10, TimeUnit.SECONDS) }
    }

    private fun processChunk(chunk: Chunk) {
        val chunkRate = chunk.rate
        if (chunkRate != analysisRate) {
            analysisRate = chunkRate
            if (chunkRate > 0) {
                alphaLow = 1 - exp(-2 * PI * 200 / chunkRate)
                alphaMiddle = 1 - exp(-2 * PI * 800 / chunkRate)
                alphaHigh = 1 - exp(-2 * PI * 2500 / chunkRate)
            }
        }
        for (i in chunk.mono.indices) {
            val value = chunk.mono[i].toDouble()
            val timeUs = chunk.startTimeUs + i * 1_000_000L / chunkRate
            val timeMs = timeUs / 1000
            val bin = timeMs / AudioFingerprintMatcher.STEP_MS
            if (currentBin != bin) {
                if (count >= chunkRate / 20) {
                    val features = DoubleArray(4) { ln(1e-9 + energy[it] / count) }
                    synchronized(stateLock) {
                        history.addLast(AudioFingerprint(currentBin * AudioFingerprintMatcher.STEP_MS, features))
                        val cutoff = currentBin * AudioFingerprintMatcher.STEP_MS - ExternalAudioSyncPolicy.HISTORY_MS
                        while (history.isNotEmpty() &&
                            (history.size > 1800 || history.first.timeMs < cutoff)
                        ) {
                            history.removeFirst()
                        }
                    }
                }
                currentBin = bin
                count = 0
                energy.fill(0.0)
            }
            low += alphaLow * (value - low)
            middle += alphaMiddle * (value - middle)
            high += alphaHigh * (value - high)
            energy[0] += low * low
            energy[1] += (middle - low) * (middle - low)
            energy[2] += (high - middle) * (high - middle)
            energy[3] += (value - high) * (value - high)
            count++
        }
    }

    private fun capturedMsLocked(): Long {
        val first = history.firstOrNull()?.timeMs ?: return 0L
        val last = history.lastOrNull()?.timeMs ?: return 0L
        return (last - first + AudioFingerprintMatcher.STEP_MS).coerceAtLeast(0L)
    }

    fun diagnostic(now: Long): LiveAudioCaptureDiagnostic {
        drainQueue()
        return synchronized(stateLock) {
            LiveAudioCaptureDiagnostic(
                external = external,
                running = running,
                capturing = active,
                clockAgeMs = if (clockMs == Long.MIN_VALUE) null else (now - clockAt).coerceAtLeast(0L),
                capturedMs = capturedMsLocked(),
                samples = history.size,
            )
        }
    }

    fun snapshot(now: Long): LiveAudioCaptureSnapshot? {
        drainQueue()
        return synchronized(stateLock) {
            if (!running || !selected() || clockMs == Long.MIN_VALUE || now - clockAt !in 0..1500) {
                return null
            }
            val position = clockMs + now - clockAt
            val samples = history.filter { it.timeMs <= position }
            val captured = if (samples.size >= 2) {
                samples.last().timeMs - samples.first().timeMs + AudioFingerprintMatcher.STEP_MS
            } else {
                0L
            }
            LiveAudioCaptureSnapshot(samples, position, now, capturedMs = captured)
        }
    }

    override fun play() {
        running = true
        super.play()
    }

    override fun pause() {
        running = false
        super.pause()
    }

    override fun flush() {
        resetDownsample()
        enqueue(ResetWork, blocking = false)
        super.flush()
    }

    override fun reset() {
        resetDownsample()
        enqueue(ResetWork, blocking = false)
        running = false
        super.reset()
    }

    override fun release() {
        released = true
        LiveExternalAudioSession.unregisterSink(this)
        worker?.interrupt()
        worker = null
        super.release()
    }

    private fun resetCapture() {
        synchronized(stateLock) { history.clear() }
        clockMs = Long.MIN_VALUE
        currentBin = Long.MIN_VALUE
        count = 0
        energy.fill(0.0)
        low = 0.0; middle = 0.0; high = 0.0
    }

    /** True when this sink's clock is fresh enough for a sync reading. */
    fun clockFresh(now: Long): Boolean =
        clockMs != Long.MIN_VALUE && abs(now - clockAt) <= 1500
}
