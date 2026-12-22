package org.thegraveyard.kaha.play

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.min
import kotlin.math.pow
import org.thegraveyard.kaha.data.Gain

/**
 * ReplayGain as a factor. A record without an album gain falls back to the
 * track's and the other way round; one without either plays as it is. Never
 * louder than the peak allows, since clipping is not what was asked for.
 */
fun gainFactor(mode: Gain, trackGain: Float?, trackPeak: Float?, albumGain: Float?, albumPeak: Float?): Float {
    val track = trackGain?.let { it to trackPeak }
    val album = albumGain?.let { it to albumPeak }
    val (db, peak) = when (mode) {
        Gain.OFF -> null
        Gain.ALBUM -> album ?: track
        Gain.TRACK -> track ?: album
    } ?: return 1f
    val factor = 10f.pow(db / 20)
    return if (peak != null && peak > 0) min(factor, 1 / peak) else min(factor, 1f)
}

/**
 * Applies each track's own gain from its first sample. The audio sink flushes
 * its processors at every join and says which stream comes next, which is the
 * only place the change can happen without a burst at the wrong level.
 */
class GainProcessor(private val factor: (MediaItem) -> Float) : BaseAudioProcessor() {
    @Volatile private var current: MediaItem? = null

    override fun onConfigure(format: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (format.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(format)
        return format
    }

    override fun onFlush(stream: AudioProcessor.StreamMetadata) {
        val period = stream.periodUid ?: return
        val timeline = stream.timeline
        if (timeline.getIndexOfPeriod(period) == C.INDEX_UNSET) return
        val window = timeline.getPeriodByUid(period, Timeline.Period()).windowIndex
        current = timeline.getWindow(window, Timeline.Window()).mediaItem
    }

    override fun queueInput(input: ByteBuffer) {
        // The sink may pass its shared empty buffer, which is the output too.
        if (!input.hasRemaining()) return
        val out = replaceOutputBuffer(input.remaining())
        // Asked per buffer, so a changed setting is heard at once.
        val factor = current?.let(factor) ?: 1f
        if (factor == 1f) out.put(input)
        else while (input.hasRemaining()) {
            out.putShort((input.short * factor).toInt().coerceIn(-32768, 32767).toShort())
        }
        out.flip()
    }

    override fun onReset() {
        current = null
    }
}
