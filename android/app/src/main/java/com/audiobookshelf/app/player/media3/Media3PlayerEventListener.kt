package com.audiobookshelf.app.player.media3

import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.DeviceInfo
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.audiobookshelf.app.media.MediaEventManager

class Media3PlayerEventListener(
  private val host: PlaybackEventSink,
  private val playerEventPipeline: Media3EventPipeline
) : Player.Listener {

  companion object {
    private const val TAG = "Media3PlayerListener"
  }

  private var lastPauseTimestampMs: Long = 0L
  private var lastIsPlayingState: Boolean = false
  private var lastIsCastState: Boolean? = null

  override fun onEvents(player: Player, events: Player.Events) {
    if (events.contains(Player.EVENT_IS_PLAYING_CHANGED) ||
      events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)
    ) {
      val stateLabel = when (player.playbackState) {
        Player.STATE_IDLE -> "IDLE"
        Player.STATE_BUFFERING -> "BUFFERING"
        Player.STATE_READY -> "READY"
        Player.STATE_ENDED -> "ENDED"
        else -> player.playbackState.toString()
      }
      host.debug {
        "state=$stateLabel playWhenReady=${player.playWhenReady} isPlaying=${player.isPlaying} buffered=${player.bufferedPercentage}%"
      }
    }

    // A rejoined receiver's queue arrives here; onDeviceInfoChanged retries for the other order.
    if (events.contains(Player.EVENT_TIMELINE_CHANGED)) {
      host.tryAdoptReceiverSession()
    }
  }

  override fun onIsPlayingChanged(callbackIsPlaying: Boolean) {
    val isEffectivelyPlaying = host.isEffectivelyPlaying()

    // Query the player rather than trusting the callback parameter
    // because Media3 may fire this callback during transitions where playWhenReady=true
    // but playbackState=BUFFERING, which we consider "effectively playing".
    if (isEffectivelyPlaying == lastIsPlayingState) return

    val currentSession = host.currentSession()
    if (currentSession != null) {
      if (isEffectivelyPlaying) {
        host.onPlayStarted(currentSession.id)
        playerEventPipeline.emitPlayEvent(currentSession)
        host.progressSyncPlay(currentSession)
        if (host.isPlayerInitialized) {
          host.playerOrNull()?.volume = 1f
        }
        val pauseDurationMs =
          if (lastPauseTimestampMs > 0) System.currentTimeMillis() - lastPauseTimestampMs else 0L
        lastPauseTimestampMs = 0L
        host.handlePlaybackResumed(pauseDurationMs)
      } else {
        host.debug { "Playback stopped. Syncing progress." }
        host.progressSyncPause()
        lastPauseTimestampMs = System.currentTimeMillis()
      }
    }

    host.notifyWidgetState()

    host.debug { "PlayerListener: Notifying web app - isPlaying=$isEffectivelyPlaying" }
    MediaEventManager.clientEventEmitter?.onPlayingUpdate(isEffectivelyPlaying)

    lastIsPlayingState = isEffectivelyPlaying
  }

  override fun onPlaybackStateChanged(state: Int) {
    when (state) {
      Player.STATE_READY -> host.playbackMetrics.recordFirstReadyIfUnset()
      Player.STATE_BUFFERING -> host.playbackMetrics.recordBuffer()
      Player.STATE_ENDED -> {
        host.playbackMetrics.logSummary()
        host.currentSession()?.let { currentSession ->
          if (!host.claimTerminalSync()) return
          host.maybeSyncProgress(SyncReason.FINISHED, true, currentSession) {
            host.handlePlaybackEnded(currentSession)
          }
        }
        host.notifyWidgetState()
      }
      Player.STATE_IDLE -> Unit
    }
  }

  override fun onPlayerError(playbackError: PlaybackException) {
    Log.e(TAG, "Player error: ${playbackError.message}", playbackError)
    host.playbackMetrics.recordError()

    val isTransientDecoderError =
      playbackError.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED

    val shouldAttemptTranscodeFallback = !isTransientDecoderError &&
      host.currentSession()?.let { it.isDirectPlay && !it.isLocal } == true

    if (shouldAttemptTranscodeFallback) {
      host.handlePlaybackError(playbackError)
      return
    }

    val isNetworkError = when (playbackError.errorCode) {
      PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
      PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
      PlaybackException.ERROR_CODE_TIMEOUT,
      PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> true
      PlaybackException.ERROR_CODE_UNSPECIFIED -> {
        playbackError.cause?.javaClass?.simpleName == "StuckPlayerException"
      }
      else -> false
    }

    if (isNetworkError) {
      host.playbackMetrics.recordRecoverableRetry()
      host.debug {
        "Network error - Media3 LoadErrorHandlingPolicy will retry automatically"
      }
    } else if (isTransientDecoderError) {
      host.debug {
        "Transient decoder error - Android reclaimed resources, will recover on resume"
      }
    } else {
      host.debug { "Fatal error: ${playbackError.errorCodeName}" }
      host.handleFatalPlaybackError(playbackError.message ?: "Playback error")
    }
  }

  override fun onPlaybackParametersChanged(parameters: PlaybackParameters) {
    host.updatePlaybackSpeedButton(parameters.speed)
  }

  override fun onPositionDiscontinuity(
    oldPosition: Player.PositionInfo,
    newPosition: Player.PositionInfo,
    changeReason: Int
  ) {
    host.debug {
      "onPositionDiscontinuity: changeReason=$changeReason, oldPos=${oldPosition.positionMs}, newPos=${newPosition.positionMs}"
    }
    if (changeReason == Player.DISCONTINUITY_REASON_INTERNAL && lastIsCastState != true) {
      saveOutgoingPosition(oldPosition)
    }
    if (changeReason == Player.DISCONTINUITY_REASON_SEEK ||
      changeReason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
    ) {
      lastPauseTimestampMs = 0L
      host.currentSession()?.let { currentSession ->
        val newAbsolutePositionMs = PlaybackPositionModel.bookAbsoluteMsFor(
          currentSession,
          newPosition.mediaItemIndex,
          newPosition.positionMs
        )

        currentSession.currentTime = newAbsolutePositionMs / 1000.0
        // Refresh the chapter metadata now so it isn't stale until the next position tick.
        host.updateCurrentPosition(currentSession)
        playerEventPipeline.emitSeekEvent(currentSession, null)
      }
    }
  }

  @OptIn(UnstableApi::class)
  private fun saveOutgoingPosition(position: Player.PositionInfo) {
    val session = host.currentSession() ?: return
    if (position.mediaItem?.mediaId?.startsWith("${session.id}_") != true) return
    session.currentTime = PlaybackPositionModel.bookAbsoluteMsFor(
      session,
      position.mediaItemIndex,
      position.positionMs
    ) / 1000.0
  }

  override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
    val isCast = deviceInfo.playbackType == DeviceInfo.PLAYBACK_TYPE_REMOTE
    host.debug { "Device changed: playbackType=${deviceInfo.playbackType}, isCast=$isCast" }
    // DeviceInfo is also republished when the routing controller resolves, so the same cast
    // state arrives several times per handoff; each pass would re-emit the playback session.
    if (isCast == lastIsCastState) return
    lastIsCastState = isCast
    host.handleCastDeviceChanged(isCast)

    // Adoption needs the remote device info and the receiver's queue, which land independently.
    // Whichever arrives second completes it; the guards make the earlier attempt a no-op.
    if (isCast) {
      host.tryAdoptReceiverSession()
    }
  }
}
