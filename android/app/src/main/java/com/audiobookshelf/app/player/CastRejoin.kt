package com.audiobookshelf.app.player

/**
 * Remembers the receiver of a cast session that ended without a stop request, so the service can
 * rejoin it. The SDK reports error 0 for both a network loss and a stop, so the stop intent decides.
 */
class CastRejoin(private val now: () -> Long) {
  companion object {
    /** Covers a walk out of Wi-Fi range and back. After that the user's intent is unclear. */
    const val REJOIN_WINDOW_MS = 5 * 60 * 1000L

    /** A route can be listed while the receiver cannot be reached; stop selecting it after this. */
    const val MAX_SELECT_ATTEMPTS = 3

    /** The status text cuts long titles (seen after 45 chars); the first 20 chars survive the cut. */
    private const val TITLE_MATCH_CHARS = 20

    /** True when the route's status text shows our title, so a select joins our receiver and not another app. */
    fun routeShowsTitle(description: String?, title: String?): Boolean {
      if (description == null || title.isNullOrBlank()) return false
      return description.contains(title.take(TITLE_MATCH_CHARS))
    }
  }

  private var deviceId: String? = null
  private var endedAtMs = 0L
  private var stopRequested = false
  private var selectAttempts = 0

  /** True from the route select until the next attach decision. */
  var isRejoining = false

  /** A suspend or a lost network since the session started; an end without it came from the receiver side. */
  var connectionLost = false
    private set

  fun onSessionStarted() {
    stopRequested = false
    connectionLost = false
  }

  fun onConnectionLost() {
    connectionLost = true
  }

  /** [deviceId] null (a failed start) keeps the device that is pending. */
  fun onSessionEnded(deviceId: String?) {
    isRejoining = false
    if (stopRequested || deviceId == null) return
    this.deviceId = deviceId
    endedAtMs = now()
    selectAttempts = 0
  }

  /** True when the last select of the pending device failed and no attempt is left. */
  fun attemptsUsedUp(): Boolean =
    deviceId != null && !isRejoining && selectAttempts >= MAX_SELECT_ATTEMPTS

  fun onStopRequested() {
    stopRequested = true
    cancel()
  }

  fun cancel() {
    deviceId = null
    selectAttempts = 0
  }

  fun pendingDeviceId(): String? = deviceId?.takeIf { now() - endedAtMs < REJOIN_WINDOW_MS }

  /** True when [routeDeviceId] is the pending receiver and selecting it would rejoin our session. */
  fun shouldSelect(routeDeviceId: String?, enabled: Boolean, description: String?, title: String?): Boolean =
    routeDeviceId != null && routeDeviceId == pendingDeviceId() && enabled && connectionLost &&
      routeShowsTitle(description, title)

  fun onRejoinStarted() {
    isRejoining = true
    selectAttempts++
  }
}
