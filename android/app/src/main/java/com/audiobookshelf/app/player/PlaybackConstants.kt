package com.audiobookshelf.app.player

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import com.audiobookshelf.app.BuildConfig
import com.audiobookshelf.app.data.DeviceInfo

/**
 * Player id reported to the server for Media3 playback. Deliberately distinct from
 * PLAYER_EXO ("exo-player") so server-side sessions/stats can tell the two stacks apart.
 */
const val PLAYER_MEDIA3 = "media3-exoplayer"

object PlaybackConstants {
  const val MEDIA_PLAYER = "media_player"
  const val MEDIA3_NOTIFICATION_CHANNEL_ID = "media3_playback_channel"

  /** Connection hint marking the app's own UI MediaController (vs notification/Auto/Wear controllers) */
  const val KEY_IS_APP_UI_CONTROLLER = "isAppUiController"

  @OptIn(UnstableApi::class)
  fun isAppUiController(controllerInfo: MediaSession.ControllerInfo): Boolean =
    controllerInfo.uid == Process.myUid() &&
      controllerInfo.connectionHints.getBoolean(KEY_IS_APP_UI_CONTROLLER, false)

  @OptIn(UnstableApi::class)
  fun isAllowedMediaBrowser(controllerInfo: MediaSession.ControllerInfo): Boolean {
    if (controllerInfo.uid == Process.myUid()) return true
    val pkg = controllerInfo.packageName
    return pkg == ANDROID_AUTO_PKG_NAME ||
      pkg == ANDROID_AUTO_SIMULATOR_PKG_NAME ||
      pkg == ANDROID_WEARABLE_PKG_NAME ||
      pkg == ANDROID_GSEARCH_PKG_NAME ||
      pkg == ANDROID_AUTOMOTIVE_PKG_NAME
  }

  @SuppressLint("HardwareIds")
  fun buildDeviceInfo(context: Context): DeviceInfo {
    val deviceId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
    return DeviceInfo(
      deviceId,
      Build.MANUFACTURER,
      Build.MODEL,
      Build.VERSION.SDK_INT,
      BuildConfig.VERSION_NAME
    )
  }

  object Commands {
    const val CYCLE_PLAYBACK_SPEED = "com.audiobookshelf.app.player.CYCLE_PLAYBACK_SPEED"
    const val SEEK_BACK_INCREMENT = "com.audiobookshelf.app.player.SEEK_BACK_INCREMENT"
    const val SEEK_FORWARD_INCREMENT = "com.audiobookshelf.app.player.SEEK_FORWARD_INCREMENT"
    const val SEEK_TO_PREVIOUS_TRACK = "com.audiobookshelf.app.player.SEEK_TO_PREVIOUS_TRACK"
    const val SEEK_TO_NEXT_TRACK = "com.audiobookshelf.app.player.SEEK_TO_NEXT_TRACK"
    const val CLOSE_PLAYBACK = "com.audiobookshelf.app.player.CLOSE_PLAYBACK"
    const val SYNC_PROGRESS_FORCE = "com.audiobookshelf.app.player.SYNC_PROGRESS_FORCE"
    const val RESYNC_SLEEP_TIMER = "com.audiobookshelf.app.player.RESYNC_SLEEP_TIMER"
  }

  object WidgetActions {
    const val PLAY_PAUSE = "com.audiobookshelf.app.widget.PLAY_PAUSE"
    const val FAST_FORWARD = "com.audiobookshelf.app.widget.FAST_FORWARD"
    const val REWIND = "com.audiobookshelf.app.widget.REWIND"

    val ALL = setOf(PLAY_PAUSE, FAST_FORWARD, REWIND)
  }

  object SleepTimer {
    const val ACTION_SET = "com.audiobookshelf.app.player.SET_SLEEP_TIMER"
    const val ACTION_CANCEL = "com.audiobookshelf.app.player.CANCEL_SLEEP_TIMER"
    const val ACTION_ADJUST = "com.audiobookshelf.app.player.ADJUST_SLEEP_TIMER"
    const val ACTION_GET_TIME = "com.audiobookshelf.app.player.GET_SLEEP_TIMER_TIME"

    const val EXTRA_TIME_MS = "sleep_timer_time_ms"
    const val EXTRA_IS_CHAPTER = "sleep_timer_is_chapter"
    const val EXTRA_SESSION_ID = "sleep_timer_session_id"
    const val EXTRA_ADJUST_DELTA = "sleep_timer_adjust_delta"
    const val EXTRA_ADJUST_INCREASE = "sleep_timer_adjust_increase"
  }

  val MEDIA_CONTROL_SESSION_ACTIONS: List<String> = listOf(
    Commands.CYCLE_PLAYBACK_SPEED,
    Commands.SEEK_BACK_INCREMENT,
    Commands.SEEK_FORWARD_INCREMENT,
    Commands.SEEK_TO_PREVIOUS_TRACK,
    Commands.SEEK_TO_NEXT_TRACK,
    Commands.CLOSE_PLAYBACK
  )

  private val APP_UI_SESSION_ACTIONS: List<String> = listOf(
    Commands.SYNC_PROGRESS_FORCE,
    Commands.RESYNC_SLEEP_TIMER,
    SleepTimer.ACTION_SET,
    SleepTimer.ACTION_CANCEL,
    SleepTimer.ACTION_ADJUST,
    SleepTimer.ACTION_GET_TIME
  )

  val ALL_SESSION_ACTIONS: List<String> =
    MEDIA_CONTROL_SESSION_ACTIONS + APP_UI_SESSION_ACTIONS

  fun sessionCommand(action: String): SessionCommand = SessionCommand(action, Bundle.EMPTY)
}
