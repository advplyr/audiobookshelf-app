package com.audiobookshelf.app.player.wrapper

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi

/**
 * Next/previous from watches, headsets and car controls jump by the user's jump settings.
 * Only the media item variants, used by the track buttons, change tracks.
 *
 * Device volume is handled natively by ExoPlayer (deviceVolumeControlEnabled) and CastPlayer,
 * so this wrapper deliberately does not touch it.
 */
@UnstableApi
class AbsPlayerWrapper(
  player: Player,
  private val jumpBackward: () -> Unit,
  private val jumpForward: () -> Unit
) : ForwardingPlayer(player) {

  override fun seekBack() = jumpBackward()

  override fun seekForward() = jumpForward()

  override fun seekToPrevious() = jumpBackward()

  override fun seekToNext() = jumpForward()

  override fun getAvailableCommands(): Player.Commands {
    return super.getAvailableCommands().buildUpon()
      .add(COMMAND_SEEK_BACK)
      .add(COMMAND_SEEK_FORWARD)
      .add(COMMAND_SEEK_TO_PREVIOUS)
      .add(COMMAND_SEEK_TO_NEXT)
      .add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
      .add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
      .build()
  }

  // Report next/previous as always available so controllers keep the buttons enabled;
  // the seek fallback below gives them meaning when no adjacent item exists.
  override fun hasNextMediaItem(): Boolean = true

  override fun hasPreviousMediaItem(): Boolean = true

  override fun seekToNextMediaItem() {
    if (super.hasNextMediaItem()) super.seekToNextMediaItem() else jumpForward()
  }

  override fun seekToPreviousMediaItem() {
    if (super.hasPreviousMediaItem()) super.seekToPreviousMediaItem() else jumpBackward()
  }
}
