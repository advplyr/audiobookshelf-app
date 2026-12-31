package com.audiobookshelf.app.player

import android.util.Log

/** Logs the time of each cast setup stage since the device was picked. All calls run on the main thread. */
object CastTiming {
  private const val tag = "CastTiming"
  private const val NO_START = -1L

  var clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }

  private var startMs = NO_START
  private var playingSeen = false

  fun start() {
    startMs = clock()
    playingSeen = false
  }

  /** Returns the logged line. Only the first PLAYING after [start] is a setup stage; later ones return null. */
  fun stage(name: String): String? {
    if (name == "PLAYING") {
      if (playingSeen) return null
      playingSeen = true
    }
    val t = if (startMs == NO_START) "?" else "${clock() - startMs}ms"
    val line = "cast-timing $name t=$t"
    Log.d(tag, line)
    return line
  }

  internal fun reset() {
    startMs = NO_START
    playingSeen = false
  }
}
