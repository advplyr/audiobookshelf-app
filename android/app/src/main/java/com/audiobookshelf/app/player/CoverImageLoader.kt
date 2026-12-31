package com.audiobookshelf.app.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.audiobookshelf.app.BuildConfig
import com.audiobookshelf.app.R
import com.bumptech.glide.Glide
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "CoverImageLoader"

/**
 * Returns a bitmap that is safe to hand to MediaSession and SystemUI.
 *
 * Covers with an ICC profile Android cannot map (e.g. table based curves such as eciRGB v2) decode to
 * a bitmap whose color space is null. Scaling one throws "can't create bitmap without a color space",
 * which crashes SystemUI when its media controls extract colors from the artwork.
 */
fun ensureColorSpace(bitmap: Bitmap): Bitmap {
  if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || bitmap.colorSpace != null) return bitmap

  // Hardware bitmaps cannot be drawn on a software canvas
  val source =
    if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return bitmap
    else bitmap
  val result =
    Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888, source.hasAlpha(), ColorSpace.get(ColorSpace.Named.SRGB))
  // Canvas scales when the densities differ
  result.density = source.density
  Canvas(result).drawBitmap(source, 0f, 0f, null)
  return result
}

/**
 * Synchronously decodes a local cover image, always with a usable color space.
 *
 * Returns null if the image cannot be decoded below API 28. From API 28 on, ImageDecoder throws instead.
 */
fun decodeLocalCoverBitmap(context: Context, uri: Uri): Bitmap? {
  val bitmap: Bitmap? =
    if (Build.VERSION.SDK_INT < 28) {
      @Suppress("DEPRECATION")
      MediaStore.Images.Media.getBitmap(context.contentResolver, uri)
    } else {
      ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        // Covers without an embedded profile are sRGB already and decode as before
        if (info.colorSpace?.isSrgb != true) decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
      }
    }
  return bitmap?.let { ensureColorSpace(it) }
}

/** Loads [uri] as a bitmap via Glide, falling back to the app icon if the load fails. */
suspend fun resolveUriAsBitmap(context: Context, uri: Uri): Bitmap? {
  return withContext(Dispatchers.IO) {
    try {
      Glide.with(context)
        .asBitmap()
        .load(uri)
        .placeholder(R.drawable.icon)
        .error(R.drawable.icon)
        .submit()
        .get()
        ?.let { ensureColorSpace(it) }
    } catch (e: Exception) {
      Log.e(TAG, "Failed to load cover bitmap for uri: $uri", e)

      Glide.with(context)
        .asBitmap()
        .load(Uri.parse("android.resource://${BuildConfig.APPLICATION_ID}/" + R.drawable.icon))
        .submit()
        .get()
    }
  }
}
