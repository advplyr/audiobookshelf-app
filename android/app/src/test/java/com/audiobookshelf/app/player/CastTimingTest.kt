package com.audiobookshelf.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class CastTimingTest {
  private var now = 0L

  @Before fun setUp() {
    CastTiming.clock = { now }
    CastTiming.reset()
  }

  @Test fun `stage reports ms since start`() {
    now = 1_000; CastTiming.start(); now = 1_250
    assertEquals("cast-timing SESSION_STARTED t=250ms", CastTiming.stage("SESSION_STARTED"))
  }

  @Test fun `restart resets the origin`() {
    now = 0; CastTiming.start(); now = 5_000; CastTiming.start(); now = 5_100
    assertEquals("cast-timing LOAD_SENT t=100ms", CastTiming.stage("LOAD_SENT"))
  }

  @Test fun `stage without start logs unknown`() {
    assertEquals("cast-timing SESSION_RESUMED t=?", CastTiming.stage("SESSION_RESUMED"))
  }

  @Test fun `first playing only`() {
    CastTiming.start(); now = 10
    assertEquals("cast-timing PLAYING t=10ms", CastTiming.stage("PLAYING"))
    assertNull(CastTiming.stage("PLAYING"))
  }
}
