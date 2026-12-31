package com.audiobookshelf.app.player

import com.audiobookshelf.app.data.PREVENT_WORD_CLIPPING_LEVEL_MIN
import com.audiobookshelf.app.data.clampPreventWordClippingLevel
import com.audiobookshelf.app.data.preventWordClippingAmplitude
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.audio.AudioProcessor
import com.google.android.exoplayer2.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Adds a quiet layer of white noise to the narration so Bluetooth devices stay active between
 * words. It runs inside ExoPlayer's audio path only while audio is playing, so pause, seek, audio
 * focus loss and player release already stop it without a separate audio player.
 *
 * The audio format and frame count stay the same, so timing, seeking and playback speed are not
 * affected. The noise level can change while playing: the volume fades over 20 ms to avoid
 * clicks, and at level 0 the input audio is copied through without making any noise.
 */
class PreventWordClippingAudioProcessor : BaseAudioProcessor() {

  companion object {
    private const val RAMP_DURATION_MS = 20.0
  }

  @Volatile
  private var level: Int = PREVENT_WORD_CLIPPING_LEVEL_MIN

  @Volatile
  private var resetGainRequested = false

  private val noiseGenerator = WhiteNoiseGenerator()
  private var channelCount = 0
  private var gainRamp = NoiseGainRamp(1)

  /**
   * Sets the noise level from 0 to 100 (values outside that range are clamped). Pass [resetGain]
   * when the setting changes while nothing is playing, so the next playback starts from silence
   * instead of using the old volume.
   */
  fun setSetting(level: Int?, resetGain: Boolean = false) {
    this.level = clampPreventWordClippingLevel(level ?: PREVENT_WORD_CLIPPING_LEVEL_MIN)
    if (resetGain) resetGainRequested = true
  }

  override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
    if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
      throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
    }
    channelCount = inputAudioFormat.channelCount
    // Work out how many frames make 20 ms at this sample rate.
    val rampFrameCount =
            ((inputAudioFormat.sampleRate * RAMP_DURATION_MS) / 1000.0).toInt().coerceAtLeast(1)
    gainRamp = NoiseGainRamp(rampFrameCount)
    return inputAudioFormat
  }

  override fun queueInput(inputBuffer: ByteBuffer) {
    val bytesRemaining = inputBuffer.remaining()
    val targetAmplitude = preventWordClippingAmplitude(level)

    if (resetGainRequested) {
      // The setting changed while paused, so start from silence on the next audio buffer.
      resetGainRequested = false
      gainRamp.reset()
    }

    if ((targetAmplitude == 0.0 && gainRamp.currentGain == 0.0) || channelCount <= 0) {
      // Level 0 (once any fade-out has finished) or no channel info: pass the audio through as-is.
      val output = replaceOutputBuffer(bytesRemaining)
      output.put(inputBuffer)
      output.flip()
      return
    }

    val frameSize = channelCount * 2
    val frameCount = bytesRemaining / frameSize
    val bytesToMix = frameCount * frameSize
    if (frameCount == 0) {
      // Empty buffer or less than one full audio frame: copy it unchanged.
      val output = replaceOutputBuffer(bytesRemaining)
      output.put(inputBuffer)
      output.flip()
      return
    }

    val output = replaceOutputBuffer(bytesRemaining)
    val inputShorts =
            inputBuffer.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
    val outputShorts = output.asShortBuffer()

    for (frame in 0 until frameCount) {
      val gain = gainRamp.next(targetAmplitude)
      val noise = (noiseGenerator.nextSample() * gain * Short.MAX_VALUE).roundToInt()
      // Use the same noise sample for every channel so it stays centered. Clamp the sum to the
      // 16-bit sample range so loud audio cannot wrap around and click.
      for (channel in 0 until channelCount) {
        val mixed = inputShorts.get().toInt() + noise
        outputShorts.put(mixed.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort())
      }
    }

    if (bytesToMix < bytesRemaining) {
      // Keep any trailing bytes that do not make up a full frame.
      val remainder = inputBuffer.duplicate()
      remainder.position(inputBuffer.position() + bytesToMix)
      output.position(bytesToMix)
      output.put(remainder)
    }

    inputBuffer.position(inputBuffer.limit())
    output.position(bytesRemaining)
    output.flip()
  }

  override fun onFlush() {
    // Seek or track change: restart the fade and noise sequence.
    gainRamp.reset()
    noiseGenerator.reset()
  }

  override fun onReset() {
    // Player reset or release: clear the saved format and restart the helpers.
    channelCount = 0
    gainRamp.reset()
    noiseGenerator.reset()
  }
}

/**
 * Fades a volume change smoothly over a fixed number of audio frames. The fade time is the same
 * no matter what the final volume is.
 */
private class NoiseGainRamp(private val rampFrames: Int) {

  var currentGain: Double = 0.0
    private set

  private var targetGain: Double = 0.0
  private var step: Double = 0.0
  private var framesRemaining: Int = 0

  /** Moves one audio frame toward [target] and returns the volume to use for that frame. */
  fun next(target: Double): Double {
    if (target != targetGain || (framesRemaining == 0 && currentGain != target)) {
      targetGain = target
      if (currentGain == target) {
        framesRemaining = 0
        step = 0.0
      } else {
        framesRemaining = rampFrames.coerceAtLeast(1)
        step = (target - currentGain) / framesRemaining
      }
    }
    if (framesRemaining > 0) {
      currentGain += step
      framesRemaining--
      if (framesRemaining == 0) currentGain = targetGain
    }
    return currentGain
  }

  /** Drops the volume to zero immediately. */
  fun reset() {
    currentGain = 0.0
    targetGain = 0.0
    step = 0.0
    framesRemaining = 0
  }
}

/**
 * A tiny random number generator that makes white noise samples from -1.0 up to (not including)
 * 1.0.
 */
private class WhiteNoiseGenerator {
  companion object {
    private const val SEED = 0x5EED1234
    private const val NORMALIZED_DENOMINATOR = 2147483648.0
  }

  private var state = SEED

  /** Returns the next white noise sample in [-1.0, 1.0). */
  fun nextSample(): Double {
    // xorshift32: a fast, tiny pseudo-random generator.
    var x = state
    x = x xor (x shl 13)
    x = x xor (x ushr 17)
    x = x xor (x shl 5)
    state = x
    return x / NORMALIZED_DENOMINATOR
  }

  /** Restarts the noise sequence from the same seed. */
  fun reset() {
    state = SEED
  }
}
