package com.audiobookshelf.app.player

data class CastMediaRef(
  val playbackSessionId: String?,
  val libraryItemId: String?,
  val episodeId: String?
)

enum class CastAttach {
  ATTACH_CURRENT,
  ATTACH_SAVED,
  LOAD_AT_RECEIVER_POSITION,
  LOAD,
  NONE
}

private val sessionIdRegex = Regex("/public/session/([^/]+)/track/")

/** Returns the session id of a direct play track url, or null. */
fun sessionIdFromContentId(contentId: String?): String? =
  contentId?.let { sessionIdRegex.find(it)?.groupValues?.get(1) }

/** Decides how to join the media on the receiver: attach to a session, load it, or do nothing. */
fun decideCastAttach(
  receiver: CastMediaRef?,
  current: CastMediaRef?,
  saved: CastMediaRef?
): CastAttach {
  val receiverSessionId = receiver?.playbackSessionId
  if (receiverSessionId != null && receiverSessionId == current?.playbackSessionId) {
    return CastAttach.ATTACH_CURRENT
  }
  if (current == null && receiverSessionId != null && receiverSessionId == saved?.playbackSessionId) {
    return CastAttach.ATTACH_SAVED
  }
  if (receiver?.libraryItemId != null &&
      receiver.libraryItemId == current?.libraryItemId &&
      receiver.episodeId == current.episodeId
  ) {
    return CastAttach.LOAD_AT_RECEIVER_POSITION
  }
  val known = current ?: saved
  return if (known != null) CastAttach.LOAD else CastAttach.NONE
}

/**
 * The receiver reports position 0 once its media is gone (a stop or a session end). Then keep the
 * last position of the same item, so the book time does not fall back to the start of the track.
 */
fun castPositionMs(hasMedia: Boolean, positionMs: Long, itemIndex: Int, lastItemIndex: Int, lastPositionMs: Long): Long =
  if (hasMedia || itemIndex != lastItemIndex) positionMs else lastPositionMs
