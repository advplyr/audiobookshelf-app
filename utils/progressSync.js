/**
 * Whether a media progress update from the server (socket event `user_item_progress_updated`)
 * should move the paused player to the updated position.
 *
 * The update must come from a different session than the one open in the player. That is not
 * always another device: when local sessions are synced, the server emits this event for every
 * session it accepts, including older sessions from this same device. The server sets the
 * progress `lastUpdate` to the session's `updatedAt`, so an update that is not newer than the
 * local media progress is stale and must not move the player.
 *
 * @param {Object} params
 * @param {boolean} params.isMediaOpenInPlayer - updated media item is open in the player
 * @param {boolean} params.isPlaying
 * @param {string|null} params.currentSessionId - playback session open in the player
 * @param {string|null} params.eventSessionId - playback session the update came from
 * @param {{ lastUpdate: number }} params.serverProgress - updated media progress from the server
 * @param {{ lastUpdate: number }|null} params.localProgress - local media progress, if the item is downloaded
 * @returns {boolean}
 */
export function shouldUpdatePausedPlayerTime({ isMediaOpenInPlayer, isPlaying, currentSessionId, eventSessionId, serverProgress, localProgress }) {
  if (!isMediaOpenInPlayer || isPlaying) return false
  if (currentSessionId === eventSessionId) return false
  if (localProgress && serverProgress.lastUpdate <= localProgress.lastUpdate) return false
  return true
}
