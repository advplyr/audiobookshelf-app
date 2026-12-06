package com.audiobookshelf.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastRejoinTest {
  private var nowMs = 1_000L
  private val rejoin = CastRejoin { nowMs }

  @Test fun `stop request remembers nothing`() {
    rejoin.onStopRequested()
    rejoin.onSessionEnded("tv")
    assertNull(rejoin.pendingDeviceId())
  }

  @Test fun `stop after the end forgets the device`() {
    rejoin.onSessionEnded("tv")
    rejoin.onStopRequested()
    assertNull(rejoin.pendingDeviceId())
  }

  @Test fun `new session clears the stop request`() {
    rejoin.onStopRequested()
    rejoin.onSessionStarted()
    rejoin.onSessionEnded("tv")
    assertEquals("tv", rejoin.pendingDeviceId())
  }

  @Test fun `end without stop request remembers the device`() {
    rejoin.onSessionEnded("tv")
    assertEquals("tv", rejoin.pendingDeviceId())
  }

  @Test fun `cancel forgets the device`() {
    rejoin.onSessionEnded("tv")
    rejoin.cancel()
    assertNull(rejoin.pendingDeviceId())
  }

  @Test fun `device is forgotten after the window`() {
    rejoin.onSessionEnded("tv")
    nowMs += CastRejoin.REJOIN_WINDOW_MS - 1
    assertEquals("tv", rejoin.pendingDeviceId())
    nowMs += 1
    assertNull(rejoin.pendingDeviceId())
  }

  @Test fun `null device id remembers nothing`() {
    rejoin.onSessionEnded(null)
    assertNull(rejoin.pendingDeviceId())
  }

  @Test fun `select keeps the device until the decision`() {
    rejoin.onSessionEnded("tv")
    rejoin.onRejoinStarted()
    assertTrue(rejoin.isRejoining)
    assertEquals("tv", rejoin.pendingDeviceId())
  }

  @Test fun `attempts are used up after the last failed start`() {
    rejoin.onSessionEnded("tv")
    repeat(CastRejoin.MAX_SELECT_ATTEMPTS - 1) {
      rejoin.onRejoinStarted()
      rejoin.onSessionEnded(null)
      assertFalse(rejoin.attemptsUsedUp())
    }
    rejoin.onRejoinStarted()
    assertFalse(rejoin.attemptsUsedUp())
    rejoin.onSessionEnded(null)
    assertTrue(rejoin.attemptsUsedUp())
    rejoin.cancel()
    assertFalse(rejoin.attemptsUsedUp())
  }

  @Test fun `new end resets the attempts`() {
    rejoin.onSessionEnded("tv")
    repeat(CastRejoin.MAX_SELECT_ATTEMPTS) {
      rejoin.onRejoinStarted()
      rejoin.onSessionEnded(null)
    }
    rejoin.onSessionEnded("tv")
    assertFalse(rejoin.attemptsUsedUp())
  }

  @Test fun `failed start clears rejoining and keeps the device and its window`() {
    rejoin.onSessionEnded("tv")
    nowMs += 1_000
    rejoin.onRejoinStarted()
    rejoin.onSessionEnded(null)
    assertFalse(rejoin.isRejoining)
    nowMs += CastRejoin.REJOIN_WINDOW_MS - 1_000
    assertNull(rejoin.pendingDeviceId())
  }

  @Test fun `route showing our title in another language matches`() {
    assertTrue(CastRejoin.routeShowsTitle("Enviando contenido: Harry Potter and the Goblet of Fire, Boo…", "Harry Potter and the Goblet of Fire, Book 4"))
  }

  @Test fun `route showing another app does not match`() {
    assertFalse(CastRejoin.routeShowsTitle("YouTube", "Harry Potter and the Goblet of Fire, Book 4"))
  }

  @Test fun `route with no description or no title does not match`() {
    assertFalse(CastRejoin.routeShowsTitle(null, "Harry Potter"))
    assertFalse(CastRejoin.routeShowsTitle("Casting: Harry Potter", null))
  }

  @Test fun `short title matches whole`() {
    assertTrue(CastRejoin.routeShowsTitle("Casting: Dune", "Dune"))
  }

  @Test fun `end without a connection loss does not allow a rejoin`() {
    rejoin.onSessionStarted()
    rejoin.onSessionEnded("tv")
    assertFalse(rejoin.connectionLost)
  }

  @Test fun `connection loss allows a rejoin`() {
    rejoin.onSessionStarted()
    rejoin.onSessionEnded("tv")
    rejoin.onConnectionLost()
    assertTrue(rejoin.connectionLost)
  }

  @Test fun `new session clears the connection loss`() {
    rejoin.onConnectionLost()
    rejoin.onSessionStarted()
    assertFalse(rejoin.connectionLost)
  }

  private val title = "Harry Potter and the Goblet of Fire, Book 4"
  private val ourStatus = "Casting: Harry Potter and the Goblet of Fire, Boo…"

  private fun lostConnectionTo(device: String) {
    rejoin.onSessionStarted()
    rejoin.onConnectionLost()
    rejoin.onSessionEnded(device)
  }

  @Test fun `pending device showing our title after a connection loss is selected`() {
    lostConnectionTo("tv")
    assertTrue(rejoin.shouldSelect("tv", true, ourStatus, title))
  }

  @Test fun `end from the receiver side is not selected even with our title`() {
    rejoin.onSessionStarted()
    rejoin.onSessionEnded("tv")
    assertFalse(rejoin.shouldSelect("tv", true, ourStatus, title))
  }

  @Test fun `other device, disabled route or other app is not selected`() {
    lostConnectionTo("tv")
    assertFalse(rejoin.shouldSelect("speaker", true, ourStatus, title))
    assertFalse(rejoin.shouldSelect(null, true, ourStatus, title))
    assertFalse(rejoin.shouldSelect("tv", false, ourStatus, title))
    assertFalse(rejoin.shouldSelect("tv", true, "Google Home Mini", title))
  }

  @Test fun `nothing is selected after a stop request or the window`() {
    lostConnectionTo("tv")
    rejoin.onStopRequested()
    assertFalse(rejoin.shouldSelect("tv", true, ourStatus, title))
    lostConnectionTo("tv")
    nowMs += CastRejoin.REJOIN_WINDOW_MS
    assertFalse(rejoin.shouldSelect("tv", true, ourStatus, title))
  }
}
