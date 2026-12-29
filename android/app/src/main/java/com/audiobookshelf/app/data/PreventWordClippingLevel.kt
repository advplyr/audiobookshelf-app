package com.audiobookshelf.app.data

import kotlin.math.pow

const val PREVENT_WORD_CLIPPING_LEVEL_MIN = 0
const val PREVENT_WORD_CLIPPING_LEVEL_MAX = 100
const val PREVENT_WORD_CLIPPING_MIN_PEAK = 0.0001 // about -80 dBFS peak at level 1
const val PREVENT_WORD_CLIPPING_MAX_PEAK = 0.08 // about -21.9 dBFS peak at level 100

/** Keeps the noise level within the allowed 0..100 range. */
fun clampPreventWordClippingLevel(level: Int): Int {
  return level.coerceIn(PREVENT_WORD_CLIPPING_LEVEL_MIN, PREVENT_WORD_CLIPPING_LEVEL_MAX)
}

/**
 * Converts a 0..100 level into the noise's peak volume as a fraction of full scale.
 * 0 means silence. Levels 1..100 follow a smooth curve measured in decibels (dB), from 0.0001 at
 * level 1 (about -80 dBFS peak) to 0.08 at level 100 (about -21.9 dBFS peak). This makes the
 * volume rise slowly and evenly (~0.59 dB per step). Values outside 0..100 are clamped.
 */
fun preventWordClippingAmplitude(level: Int): Double {
  val clampedLevel = clampPreventWordClippingLevel(level)
  if (clampedLevel <= PREVENT_WORD_CLIPPING_LEVEL_MIN) return 0.0
  val exponent =
          (clampedLevel - 1) / (PREVENT_WORD_CLIPPING_LEVEL_MAX - 1).toDouble()
  return PREVENT_WORD_CLIPPING_MIN_PEAK *
          (PREVENT_WORD_CLIPPING_MAX_PEAK / PREVENT_WORD_CLIPPING_MIN_PEAK).pow(exponent)
}
