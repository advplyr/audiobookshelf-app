package com.audiobookshelf.app.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.support.v4.media.MediaMetadataCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.audiobookshelf.app.player.PLAYMETHOD_LOCAL
import com.audiobookshelf.app.player.TestCovers
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PlaybackSessionCoverTest {
  private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
  private lateinit var folder: File

  @Before
  fun setUp() {
    // Must be inside the FileProvider path "downloads/"
    folder = File(context.filesDir, "downloads/cover-test").apply { mkdirs() }
    File(folder, "cover.jpg").writeBytes(TestCovers.jpegWithTableIccProfile())
  }

  @After
  fun tearDown() {
    folder.deleteRecursively()
  }

  // The session is copied while playing (MediaProgressSyncer), and the copy has no resolved bitmap
  @Test
  fun mediaMetadata_ofCopiedLocalSession_containsCoverBitmap() {
    val session = localPlaybackSession().clone()

    val metadata = session.getMediaMetadataCompat(context)

    val art = metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ART)
    assertNotNull(art)
    assertNotNull(metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART))
    // Bitmaps have a color space from API 26 on
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) assertNotNull(art!!.colorSpace)
    assertNull(metadata.getString(MediaMetadataCompat.METADATA_KEY_ART_URI))
    assertNull(metadata.getString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI))
    assertNull(metadata.getString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI))
  }

  private fun localPlaybackSession(): PlaybackSession {
    val metadata =
      BookMetadata(
        "Title", null, null, null, mutableListOf(), null, null, null, null, null, null, null, false,
        "Author", null, null, null, null
      )
    val book = Book(metadata, null, listOf(), null, null, mutableListOf(), null, null, null, null)
    val localLibraryItem =
      LocalLibraryItem(
        "local-1", "folder-1", folder.path, folder.path, Uri.fromFile(folder).toString(), false, "book", book,
        mutableListOf(), Uri.fromFile(File(folder, "cover.jpg")).toString(), File(folder, "cover.jpg").path, true,
        null, null, null, null
      )
    return PlaybackSession(
      "session-1", null, null, null, "book", metadata, DeviceInfo("device-1", "test", "test", 0, "test"),
      listOf(), "Title", "Author", null, 1.0, PLAYMETHOD_LOCAL, 0L, 0L, 0L, mutableListOf(), 0.0, null,
      localLibraryItem, null, null, null, "exo-player"
    )
  }
}
