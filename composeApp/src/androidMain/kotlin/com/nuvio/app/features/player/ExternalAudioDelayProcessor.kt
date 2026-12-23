package com.nuvio.app.features.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer

/** PCM history makes positive offsets an actual audio delay, independent of the video's clock. */
internal class ExternalAudioDelayProcessor(private val offsetMs:()->Int):BaseAudioProcessor() {
    private var ring=ByteArray(0)
    private var position=0
    private var bytesPerMs=0.0
    private var frameSize=1
    @Volatile private var filledBytes=0L
    /** PCM history already in the ring, for the delayed-audio countdown. */
    fun filledMs():Long=if(bytesPerMs>0)(filledBytes/bytesPerMs).toLong() else 0L
    override fun onConfigure(inputAudioFormat:AudioProcessor.AudioFormat):AudioProcessor.AudioFormat =
        if(inputAudioFormat.encoding==C.ENCODING_PCM_16BIT)inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    override fun onFlush(){
        if(inputAudioFormat.sampleRate<=0||inputAudioFormat.channelCount<=0)return
        frameSize=inputAudioFormat.channelCount*2
        bytesPerMs=inputAudioFormat.sampleRate*frameSize/1000.0
        val size=(bytesPerMs*120_000).toLong().coerceAtMost(64L*1024*1024).toInt()
        ring=ByteArray(size/frameSize*frameSize+frameSize);position=0;filledBytes=0L
    }
    override fun queueInput(inputBuffer:ByteBuffer){
        if(!inputBuffer.hasRemaining())return
        val output=replaceOutputBuffer(inputBuffer.remaining())
        val delay=((offsetMs().coerceAtLeast(0)*bytesPerMs).toInt()/frameSize*frameSize).coerceAtMost((ring.size-frameSize).coerceAtLeast(0))
        if(ring.isEmpty()){output.put(inputBuffer);output.flip();return}
        while(inputBuffer.hasRemaining()){
            val read=(position-delay+ring.size)%ring.size
            val count=minOf(inputBuffer.remaining(),ring.size-position,ring.size-read)
            if(delay==0){
                val copy=inputBuffer.duplicate();copy.limit(copy.position()+count);output.put(copy)
                inputBuffer.get(ring,position,count)
            }else {
                // Read history before overwriting it; limit the span to the chosen delay.
                val span=minOf(count,delay)
                output.put(ring,read,span)
                inputBuffer.get(ring,position,span)
                position=(position+span)%ring.size
                continue
            }
            position=(position+count)%ring.size
        }
        filledBytes=minOf(ring.size.toLong(),filledBytes+output.remaining())
        output.flip()
    }
    override fun onReset(){ring=ByteArray(0);position=0;filledBytes=0L}
}
