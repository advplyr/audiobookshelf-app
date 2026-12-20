package com.audiobookshelf.app.player

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Builds test covers with an ICC profile built like "eciRGB v2": the same primaries and a 700 entry L* tone curve
 * table. Android 17 decodes such images to a bitmap without a color space.
 */
object TestCovers {
  const val SIZE = 200
  const val GRAY = 128

  /** A gray JPEG with the profile embedded in an APP2 segment, like covers exported by many image editors */
  fun jpegWithTableIccProfile(): ByteArray {
    val bitmap = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
    bitmap.eraseColor(Color.rgb(GRAY, GRAY, GRAY))
    val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it) }.toByteArray()

    val icc = iccProfile()
    val header = "ICC_PROFILE".toByteArray() + byteArrayOf(0, 1, 1)
    val length = 2 + header.size + icc.size
    val segment = byteArrayOf(0xFF.toByte(), 0xE2.toByte(), (length shr 8).toByte(), length.toByte()) + header + icc

    // Insert right after the SOI marker
    return jpeg.copyOfRange(0, 2) + segment + jpeg.copyOfRange(2, jpeg.size)
  }

  fun iccProfile(): ByteArray {
    val entries = 700
    val curve = ByteBuffer.allocate(12 + entries * 2)
    curve.put("curv".toByteArray()).putInt(0).putInt(entries)
    for (i in 0 until entries) {
      curve.putShort((lStarToLinear(i / (entries - 1.0)) * 65535).roundToInt().toShort())
    }

    val d50 = intArrayOf(0xF6D6, 0x10000, 0xD32D)
    val tags = listOf(
      "wtpt" to xyz(*d50),
      "rXYZ" to xyz(42616, 20990, 0),
      "gXYZ" to xyz(11668, 39456, 4445),
      "bXYZ" to xyz(8905, 5090, 49616),
      "rTRC" to curve.array(),
      "gTRC" to curve.array(),
      "bTRC" to curve.array(),
      "cprt" to "text".toByteArray() + ByteArray(4) + "Public domain".toByteArray() + ByteArray(3),
    )

    val tableSize = 4 + tags.size * 12
    val size = 128 + tableSize + tags.sumOf { it.second.size }
    val profile = ByteBuffer.allocate(size)
    profile.putInt(size).putInt(0).putInt(0x02400000)
    profile.put("mntrRGB XYZ ".toByteArray())
    profile.position(36)
    profile.put("acsp".toByteArray())
    profile.position(64)
    profile.putInt(1)
    d50.forEach { profile.putInt(it) }

    profile.position(128)
    profile.putInt(tags.size)
    var offset = 128 + tableSize
    for ((signature, data) in tags) {
      profile.put(signature.toByteArray()).putInt(offset).putInt(data.size)
      offset += data.size
    }
    tags.forEach { profile.put(it.second) }
    return profile.array()
  }

  private fun lStarToLinear(value: Double): Double {
    val l = value * 100
    return if (l > 8) ((l + 16) / 116).pow(3) else l / 903.2963
  }

  private fun xyz(vararg values: Int): ByteArray {
    val buffer = ByteBuffer.allocate(20).put("XYZ ".toByteArray()).putInt(0)
    values.forEach { buffer.putInt(it) }
    return buffer.array()
  }
}
