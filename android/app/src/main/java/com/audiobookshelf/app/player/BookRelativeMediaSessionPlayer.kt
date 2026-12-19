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
    return bookRelativePositionMs(
            windowPositionMs = delegate.currentPosition,
            trackStartOffsetMs = trackStartOffsetMs(),
            mediaItemCount = delegate.mediaItemCount
    )
  }

  override fun getBufferedPosition(): Long {
    return bookRelativeBufferedMs(
            windowBufferedMs = delegate.bufferedPosition,
            trackStartOffsetMs = trackStartOffsetMs(),
            mediaItemCount = delegate.mediaItemCount
    )
  }

  override fun getDuration(): Long {
    return mediaSessionDurationMs(
            windowDurationMs = delegate.duration,
            bookDurationMs = bookDurationMs(),
            mediaItemCount = delegate.mediaItemCount
    )
  }
}