package com.audiobookshelf.app.player.media3

import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaNotification
import androidx.media3.session.MediaSession
import com.audiobookshelf.app.R
import com.audiobookshelf.app.data.DeviceSettings
import com.audiobookshelf.app.device.DeviceManager
import com.audiobookshelf.app.player.PlaybackConstants
import com.google.common.collect.ImmutableList
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

@UnstableApi
class CustomMediaNotificationProvider(
  context: Context,
  channelId: String,
  channelNameResourceId: Int,
  notificationId: Int
) : DefaultMediaNotificationProvider(
    context,
    { _: MediaSession -> notificationId },
    channelId,
    channelNameResourceId
  ) {

  private val appContext = context.applicationContext

  private val deviceSettings
    get() = DeviceManager.deviceData.deviceSettings ?: DeviceSettings.default()

  private val defaultIcon = R.drawable.icon_monochrome

  init {
    setSmallIcon(defaultIcon)
  }

  override fun addNotificationActions(
    mediaSession: MediaSession,
    mediaButtons: ImmutableList<CommandButton>,
    builder: NotificationCompat.Builder,
    actionFactory: MediaNotification.ActionFactory
  ): IntArray {

    val playPauseButton = mediaButtons.firstOrNull { it.playerCommand == Player.COMMAND_PLAY_PAUSE }
    val seekBackAction = actionFactory.createMediaAction(
      mediaSession,
      IconCompat.createWithResource(appContext, R.drawable.exo_icon_rewind),
      "Back ${deviceSettings.jumpBackwardsTimeMs / 1000}s",
      Player.COMMAND_SEEK_BACK
    )
    val seekForwardAction = actionFactory.createMediaAction(
      mediaSession,
      IconCompat.createWithResource(appContext, R.drawable.exo_icon_fastforward),
      "Forward ${deviceSettings.jumpForwardTimeMs / 1000}s",
      Player.COMMAND_SEEK_FORWARD
    )

    var actionIndex = 0
    val compactViewActionIndices = intArrayOf(-1, -1, -1)

    builder.addAction(seekBackAction)
    compactViewActionIndices[0] = 0
    actionIndex += 1

    if (playPauseButton != null) {
      val iconRes = if (playPauseButton.iconResId != 0) playPauseButton.iconResId else defaultIcon
      val playPauseAction = actionFactory.createMediaAction(
        mediaSession,
        IconCompat.createWithResource(appContext, iconRes),
        playPauseButton.displayName,
        playPauseButton.playerCommand
      )
      builder.addAction(playPauseAction)
      compactViewActionIndices[1] = actionIndex
      actionIndex += 1
    }

    builder.addAction(seekForwardAction)
    compactViewActionIndices[2] = actionIndex
    actionIndex += 1

    val jumpActions = setOf(
      PlaybackConstants.Commands.SEEK_BACK_INCREMENT,
      PlaybackConstants.Commands.SEEK_FORWARD_INCREMENT
    )
    mediaButtons
      .filter { button -> button.sessionCommand?.let { it.customAction !in jumpActions } == true }
      .forEach { button ->
        builder.addAction(
          actionFactory.createCustomActionFromCustomCommandButton(mediaSession, button)
        )
      }

    for (i in compactViewActionIndices.indices) {
      if (compactViewActionIndices[i] == -1 && actionIndex > 0) {
        compactViewActionIndices[i] = minOf(i, actionIndex - 1)
      }
    }

    return compactViewActionIndices
  }

  override fun getMediaButtons(
    mediaSession: MediaSession,
    playerCommands: Player.Commands,
    mediaButtonPreferences: ImmutableList<CommandButton>,
    showPauseButton: Boolean
  ): ImmutableList<CommandButton> {
    val playPauseButton = super.getMediaButtons(
      mediaSession,
      playerCommands,
      mediaButtonPreferences,
      showPauseButton
    ).firstOrNull { it.playerCommand == Player.COMMAND_PLAY_PAUSE }

    return ImmutableList.copyOf(listOfNotNull(playPauseButton) + mediaButtonPreferences)
  }

  companion object {
    // DecimalFormat is safe here because player callbacks run on the main thread.
    private val speedFormat by lazy { DecimalFormat("0.##", DecimalFormatSymbols(Locale.US)) }

    fun formatSpeedLabel(speed: Float): String = "${speedFormat.format(speed.toDouble())}x"
  }
}
