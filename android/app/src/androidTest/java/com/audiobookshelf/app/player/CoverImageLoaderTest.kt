package com.audiobookshelf.app.player

import android.app.WallpaperColors
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** See [TestCovers] for the test cover. */
@RunWith(AndroidJUnit4::class)
class CoverImageLoaderTest {
  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
  private lateinit var coverFile: File

  @Before
  fun setUp() {
    coverFile = File.createTempFile("cover", ".jpg", context.cacheDir)
    coverFile.writeBytes(TestCovers.jpegWithTableIccProfile())
  }

  @After
  fun tearDown() {
    coverFile.delete()
  }

  @Test
  fun decodeLocalCoverBitmap_decodesCover() {
    val bitmap = decodeLocalCoverBitmap(context, Uri.fromFile(coverFile))!!

    assertEquals(TestCovers.SIZE, bitmap.width)
    assertEquals(TestCovers.SIZE, bitmap.height)
  }

  @Test
  @SdkSuppress(minSdkVersion = 27)
  fun decodeLocalCoverBitmap_allowsColorExtraction() {
    val bitmap = decodeLocalCoverBitmap(context, Uri.fromFile(coverFile))!!

    assertNotNull(bitmap.colorSpace)
    assertNotNull(extractColors(bitmap))
  }

  @Test
  @SdkSuppress(minSdkVersion = 28)
  fun decodeLocalCoverBitmap_decodesToSrgb() {
    val bitmap = decodeLocalCoverBitmap(context, Uri.fromFile(coverFile))!!

    assertEquals(ColorSpace.get(ColorSpace.Named.SRGB), bitmap.colorSpace)
  }

  // The artwork reaches SystemUI through a Parcel
  @Test
  @SdkSuppress(minSdkVersion = 28)
  fun decodeLocalCoverBitmap_keepsColorSpaceInParcel() {
    val bitmap = decodeLocalCoverBitmap(context, Uri.fromFile(coverFile))!!

    val received = sendThroughParcel(bitmap)

    assertEquals(ColorSpace.get(ColorSpace.Named.SRGB), received.colorSpace)
    assertNotNull(extractColors(received))
  }

  @Test
  @SdkSuppress(maxSdkVersion = 27)
  fun decodeLocalCoverBitmap_returnsNullForInvalidImage() {
    coverFile.writeText("not an image")

    assertNull(decodeLocalCoverBitmap(context, Uri.fromFile(coverFile)))
  }

  @Test
  @SdkSuppress(minSdkVersion = 28)
  fun ensureColorSpace_convertsBitmapWithoutColorSpace() {
    // How the cover was decoded before this fix
    val source = ImageDecoder.decodeBitmap(ImageDecoder.createSource(coverFile))
    // Seen on Android 17. Android 9 to 16 map this profile to a color space, so there is nothing to convert.
    assumeTrue("This Android version maps the profile to a color space", source.colorSpace == null)
    // This is the exception that crashed SystemUI
    assertThrows(IllegalArgumentException::class.java) { WallpaperColors.fromBitmap(source) }
    source.density = source.density / 2

    val result = ensureColorSpace(source)

    assertEquals(ColorSpace.get(ColorSpace.Named.SRGB), result.colorSpace)
    assertEquals(TestCovers.SIZE, result.width)
    assertEquals(source.density, result.density)
    assertNotNull(WallpaperColors.fromBitmap(result))
  }

  @Test
  fun ensureColorSpace_keepsBitmapWithColorSpace() {
    val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)

    assertSame(bitmap, ensureColorSpace(bitmap))
  }

  private fun sendThroughParcel(bitmap: Bitmap): Bitmap {
    val parcel = Parcel.obtain()
    try {
      bitmap.writeToParcel(parcel, 0)
      parcel.setDataPosition(0)
      return Bitmap.CREATOR.createFromParcel(parcel)
    } finally {
      parcel.recycle()
    }
  }

  // SystemUI extracts colors from the artwork like this. Pixels of hardware bitmaps cannot be read, so those are
  // copied first. Returns Any so that the test class still loads on Android versions without WallpaperColors.
  private fun extractColors(bitmap: Bitmap): Any {
    val software = if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
    return WallpaperColors.fromBitmap(software)
  }
}
