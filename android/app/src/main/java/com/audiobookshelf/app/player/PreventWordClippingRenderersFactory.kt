package com.audiobookshelf.app.player

import android.content.Context
import com.google.android.exoplayer2.DefaultRenderersFactory
import com.google.android.exoplayer2.audio.AudioCapabilities
import com.google.android.exoplayer2.audio.AudioProcessor
import com.google.android.exoplayer2.audio.AudioSink
import com.google.android.exoplayer2.audio.DefaultAudioSink

/**
 * Adds [processor] to ExoPlayer's audio output. ExoPlayer 2.18.7 has no public method to add an
 * audio processor, so we override buildAudioSink here.
 */
class PreventWordClippingRenderersFactory(
        context: Context,
        private val processor: PreventWordClippingAudioProcessor
) : DefaultRenderersFactory(context) {

  override fun buildAudioSink(
          context: Context,
          enableFloatOutput: Boolean,
          enableAudioTrackPlaybackParams: Boolean,
          enableOffload: Boolean
  ): AudioSink {
    return DefaultAudioSink.Builder()
            .setAudioCapabilities(AudioCapabilities.getCapabilities(context))
            // Float output and offload skip custom audio processors, so keep both turned off.
            .setEnableFloatOutput(false)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setOffloadMode(DefaultAudioSink.OFFLOAD_MODE_DISABLED)
            .setAudioProcessors(arrayOf<AudioProcessor>(processor))
            .build()
  }
}
