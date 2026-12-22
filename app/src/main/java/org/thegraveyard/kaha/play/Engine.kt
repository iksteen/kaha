package org.thegraveyard.kaha.play

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink

/** The player as Kaha uses it. [after] sees the sound as it goes out, for tests to listen in. */
fun engine(context: Context, sources: AudioSources, gain: (MediaItem) -> Float, vararg after: AudioProcessor): ExoPlayer {
    val renderers = object : DefaultRenderersFactory(context) {
        override fun buildAudioSink(context: Context, floatOutput: Boolean, offload: Boolean): AudioSink =
            DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(GainProcessor(gain), *after)).build()
    }
    return ExoPlayer.Builder(context, renderers)
        .setMediaSourceFactory(sources.mediaSources)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        // A tunnel's worth of FLAC. Refilled in bursts so the radio can rest.
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(60_000, 180_000, 500, 1_000).setTargetBufferBytes(48 shl 20).build())
        .build().apply { preloadConfiguration = ExoPlayer.PreloadConfiguration(10 * C.MICROS_PER_SECOND) }
}
