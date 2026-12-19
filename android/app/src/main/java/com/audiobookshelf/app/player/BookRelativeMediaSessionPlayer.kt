package com.audiobookshelf.app.player

import com.google.android.exoplayer2.ForwardingPlayer
import com.google.android.exoplayer2.Player

/**
 * Read-only timeline view for [com.google.android.exoplayer2.ext.mediasession.MediaSessionConnector].
 * The real [Player] (ExoPlayer / CastPlayer) must remain attached to [PlayerNotificationManager]
 * and [PlayerNotificationService.currentPlayer].
 */
class BookRelativeMediaSessionPlayer(
        player: Player,
        private val trackStartOffsetMs: () -> Long,
        private val bookDurationMs: () -> Long
) : ForwardingPlayer(player) {

  private val delegate: Player = player

  override fun getCurrentPosition(): Long {
    val mediaItemCount = delegate.mediaItemCount
    if (!useBookTimeline(mediaItemCount)) return delegate.currentPosition
    return bookRelativePositionMs(
            windowPositionMs = delegate.currentPosition,
            trackStartOffsetMs = trackStartOffsetMs(),
            mediaItemCount = mediaItemCount
    )
  }

  override fun getBufferedPosition(): Long {
    val mediaItemCount = delegate.mediaItemCount
    if (!useBookTimeline(mediaItemCount)) return delegate.bufferedPosition
    return bookRelativeBufferedMs(
            windowBufferedMs = delegate.bufferedPosition,
            trackStartOffsetMs = trackStartOffsetMs(),
            mediaItemCount = mediaItemCount
    )
  }

  override fun getContentPosition(): Long = getCurrentPosition()

  override fun getContentBufferedPosition(): Long = getBufferedPosition()

  override fun getDuration(): Long {
    val mediaItemCount = delegate.mediaItemCount
    if (!useBookTimeline(mediaItemCount)) return delegate.duration
    return mediaSessionDurationMs(
            windowDurationMs = delegate.duration,
            bookDurationMs = bookDurationMs(),
            mediaItemCount = mediaItemCount
    )
  }
}