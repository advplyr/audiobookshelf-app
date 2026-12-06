package com.audiobookshelf.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastAttachTest {
  private val a = CastMediaRef("s1", "li1", null)

  @Test fun `same session attaches to current`() =
    assertEquals(CastAttach.ATTACH_CURRENT, decideCastAttach(a, a, null))

  @Test fun `after kill attaches to saved`() =
    assertEquals(CastAttach.ATTACH_SAVED, decideCastAttach(a, null, a))

  @Test fun `same item without session id loads at receiver position`() =
    assertEquals(
      CastAttach.LOAD_AT_RECEIVER_POSITION,
      decideCastAttach(CastMediaRef(null, "li1", null), a, null)
    )

  @Test fun `same item as saved without current loads`() =
    assertEquals(CastAttach.LOAD, decideCastAttach(CastMediaRef(null, "li1", null), null, a))

  @Test fun `receiver plays saved while current differs loads`() =
    assertEquals(CastAttach.LOAD, decideCastAttach(a, CastMediaRef("s2", "li2", null), a))

  @Test fun `foreign session on receiver loads`() =
    assertEquals(CastAttach.LOAD, decideCastAttach(CastMediaRef("x", "other", null), a, null))

  @Test fun `idle receiver loads`() = assertEquals(CastAttach.LOAD, decideCastAttach(null, a, null))

  @Test fun `nothing saved and nothing current loads nothing`() =
    assertEquals(CastAttach.NONE, decideCastAttach(a, null, null))

  @Test fun `null ids never match`() =
    assertEquals(
      CastAttach.LOAD,
      decideCastAttach(CastMediaRef(null, null, null), CastMediaRef(null, null, null), null)
    )

  @Test fun `session id from direct play url`() =
    assertEquals("abc", sessionIdFromContentId("https://h/public/session/abc/track/3"))

  @Test fun `no session id in transcode url`() =
    assertNull(sessionIdFromContentId("https://h/hls/abc/output.m3u8"))
}
