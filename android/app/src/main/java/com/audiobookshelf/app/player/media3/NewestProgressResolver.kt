package com.audiobookshelf.app.player.media3

import android.content.Context
import com.audiobookshelf.app.data.MediaProgress
import com.audiobookshelf.app.data.PlaybackSession
import com.audiobookshelf.app.data.isNewerThanLocalProgress
import com.audiobookshelf.app.device.DeviceManager
import com.audiobookshelf.app.media.MediaManager
import com.audiobookshelf.app.server.ApiHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

class NewestProgressResolver(
  private val context: Context,
  private val apiHandler: ApiHandler,
  private val mediaManager: MediaManager
) {
  suspend fun applyTo(session: PlaybackSession) = withContext(Dispatchers.IO) {
    val libraryItemId = session.libraryItemId ?: return@withContext
    val mediaItemId = session.mediaItemId

    var phoneTime: Double? = null
    var phoneUpdatedAt = 0L
    DeviceManager.dbManager.getAllLocalMediaProgress()
      .find { it.mediaItemId == mediaItemId }
      ?.let {
        phoneTime = if (it.isFinished) 0.0 else it.currentTime
        phoneUpdatedAt = it.lastUpdate
      }
    DeviceManager.dbManager.getPlaybackSessions()
      .filter { it.mediaItemId == mediaItemId }
      .maxByOrNull { it.updatedAt }
      ?.takeIf { it.updatedAt > phoneUpdatedAt }
      ?.let {
        phoneTime = it.currentTime
        phoneUpdatedAt = it.updatedAt
      }
    if (!session.isLocal && phoneTime == null) return@withContext

    val fetchedProgress = fetchServerProgress(session, libraryItemId)
    // Already at the server position; an older phone position must not replace it.
    if (fetchedProgress == null && !session.isLocal && session.currentTime > 0) return@withContext

    val serverProgress = fetchedProgress ?: mediaManager.serverUserMediaProgress
      .find { it.mediaItemId == mediaItemId }
    val serverIsNewer = serverProgress?.isNewerThanLocalProgress(phoneUpdatedAt) == true
    debugLog(TAG) {
      "phone=$phoneTime server=${serverProgress?.currentTime} serverIsNewer=$serverIsNewer"
    }
    if (serverProgress != null && serverIsNewer) {
      session.currentTime = if (serverProgress.isFinished) 0.0 else serverProgress.currentTime
    } else {
      phoneTime?.let { session.currentTime = it }
    }
  }

  private suspend fun fetchServerProgress(
    session: PlaybackSession,
    libraryItemId: String
  ): MediaProgress? {
    val serverConfig =
      DeviceManager.getServerConnectionConfig(session.serverConnectionConfigId) ?: return null
    if (!DeviceManager.checkConnectivity(context)) return null
    return withTimeoutOrNull(SERVER_PROGRESS_TIMEOUT_MS) {
      suspendCancellableCoroutine { continuation ->
        apiHandler.getMediaProgress(libraryItemId, session.episodeId, serverConfig) {
          if (continuation.isActive) continuation.resume(it)
        }
      }
    }
  }

  private companion object {
    const val TAG = "M3NewestProgress"
    const val SERVER_PROGRESS_TIMEOUT_MS = 5_000L
  }
}
