package com.audiobookshelf.app.data

enum class PlayerState {
  IDLE, BUFFERING, READY, ENDED
}

data class PlaybackMetadata(
  val duration:Double,
  val currentTime:Double,
  val playerState:PlayerState,
  val cacheStatus: StreamingCacheStatus? = null
)

data class StreamingCacheStatus(
  val cachedAheadSeconds: Long?,
  val networkAvailable: Boolean
)
