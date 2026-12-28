package com.audiobookshelf.app.player.media3

import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.audiobookshelf.app.player.PlaybackConstants

@UnstableApi
class SessionController(
  private val host: PlaybackCommandTarget
) {
  fun onCustomCommand(command: SessionCommand, commandData: Bundle?): SessionResult {
    val action = command.customAction
    val success = SessionResult(SessionResult.RESULT_SUCCESS)

    return when (action) {
      PlaybackConstants.Commands.CYCLE_PLAYBACK_SPEED -> {
        host.cyclePlaybackSpeed()
        success
      }

      PlaybackConstants.Commands.SEEK_BACK_INCREMENT -> {
        host.jumpBackward()
        success
      }

      PlaybackConstants.Commands.SEEK_FORWARD_INCREMENT -> {
        host.jumpForward()
        success
      }

      PlaybackConstants.Commands.SEEK_TO_PREVIOUS_TRACK -> {
        host.playerOrNull()?.seekToPreviousMediaItem()
        success
      }

      PlaybackConstants.Commands.SEEK_TO_NEXT_TRACK -> {
        host.playerOrNull()?.seekToNextMediaItem()
        success
      }

      PlaybackConstants.SleepTimer.ACTION_SET -> {
        val timeMs = commandData?.getLong(PlaybackConstants.SleepTimer.EXTRA_TIME_MS, 0L)
          ?: 0L
        val isChapter = commandData?.getBoolean(PlaybackConstants.SleepTimer.EXTRA_IS_CHAPTER, false)
          ?: false
        val sessionId = commandData?.getString(PlaybackConstants.SleepTimer.EXTRA_SESSION_ID)
          ?: ""
        val set = host.setSleepTimer(sessionId, timeMs, isChapter)
        if (set) success else SessionResult(SessionError.ERROR_BAD_VALUE)
      }

      PlaybackConstants.SleepTimer.ACTION_CANCEL -> {
        host.cancelSleepTimer()
        success
      }

      PlaybackConstants.SleepTimer.ACTION_ADJUST -> {
        val deltaMs = commandData?.getLong(PlaybackConstants.SleepTimer.EXTRA_ADJUST_DELTA, 0L)
          ?: 0L
        val increase = commandData?.getBoolean(PlaybackConstants.SleepTimer.EXTRA_ADJUST_INCREASE, true)
          ?: true
        if (deltaMs <= 0L) return SessionResult(SessionError.ERROR_BAD_VALUE)
        host.adjustSleepTimer(deltaMs, increase)
        success
      }

      PlaybackConstants.SleepTimer.ACTION_GET_TIME -> {
        val remainingSleepTimeMs = host.getSleepTimerTimeMs()
        SessionResult(
          SessionResult.RESULT_SUCCESS,
          Bundle().apply { putLong(PlaybackConstants.SleepTimer.EXTRA_TIME_MS, remainingSleepTimeMs) }
        )
      }

      PlaybackConstants.Commands.RESYNC_SLEEP_TIMER -> {
        host.resyncSleepTimerState()
        success
      }

      PlaybackConstants.Commands.CLOSE_PLAYBACK -> {
        host.closePlayback()
        success
      }

      else -> success
    }
  }

  fun closePlayback(afterStop: (() -> Unit)?): Unit = host.closePlayback(onPlaybackStopped = afterStop)

  /**
   * [onComplete] fires after the forced sync, allowing callers to sequence
   * a new session behind it without blocking the session callback thread.
   */
  fun forceSyncProgress(onComplete: () -> Unit) {
    host.playerOrNull()?.takeIf { it.isPlaying }?.pause()
    host.maybeSyncProgress(SyncReason.SWITCH, true) { onComplete() }
  }

  companion object {
    /** Grants app-only actions without exposing them to external controllers. */
    fun buildSessionCommands(controllerInfo: MediaSession.ControllerInfo): SessionCommands {
      val base = if (PlaybackConstants.isAllowedMediaBrowser(controllerInfo)) {
        MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
      } else {
        MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
      }
      val actions = if (PlaybackConstants.isAppUiController(controllerInfo)) {
        PlaybackConstants.ALL_SESSION_ACTIONS
      } else {
        PlaybackConstants.MEDIA_CONTROL_SESSION_ACTIONS
      }
      val builder = base.buildUpon()
      actions.forEach { builder.add(PlaybackConstants.sessionCommand(it)) }
      return builder.build()
    }

    fun buildPlayerCommands(
      player: Player?,
      controllerInfo: MediaSession.ControllerInfo,
      allowSeekingOnMediaControls: Boolean
    ): Player.Commands {
      val allowSeeking =
        PlaybackConstants.isAppUiController(controllerInfo) || allowSeekingOnMediaControls
      val availablePlayerCommands = player?.availableCommands
      val builder = Player.Commands.Builder()
      if (availablePlayerCommands != null) builder.addAll(availablePlayerCommands)
      builder.add(Player.COMMAND_SEEK_BACK)
      builder.add(Player.COMMAND_SEEK_FORWARD)
      builder.add(Player.COMMAND_SEEK_TO_PREVIOUS)
      builder.add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
      builder.add(Player.COMMAND_SEEK_TO_NEXT)
      builder.add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
      builder.add(Player.COMMAND_PLAY_PAUSE)
      builder.add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
      builder.add(Player.COMMAND_GET_DEVICE_VOLUME)
      builder.add(Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS)
      builder.add(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)
      if (!allowSeeking) {
        builder.remove(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
      }
      return builder.build()
    }
  }
}
