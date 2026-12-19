package com.audiobookshelf.app.player

/** Whether Android Auto / media session should publish book-relative position and buffer. */
fun useBookTimeline(mediaItemCount: Int): Boolean = mediaItemCount > 1

fun bookRelativePositionMs(
        windowPositionMs: Long,
        trackStartOffsetMs: Long,
        mediaItemCount: Int
): Long {
  return if (useBookTimeline(mediaItemCount)) {
    windowPositionMs + trackStartOffsetMs
  } else {
    windowPositionMs
  }
}

fun bookRelativeBufferedMs(
        windowBufferedMs: Long,
        trackStartOffsetMs: Long,
        mediaItemCount: Int
): Long {
  return if (useBookTimeline(mediaItemCount)) {
    windowBufferedMs + trackStartOffsetMs
  } else {
    windowBufferedMs
  }
}

fun mediaSessionDurationMs(windowDurationMs: Long, bookDurationMs: Long, mediaItemCount: Int): Long {
  return if (useBookTimeline(mediaItemCount)) {
    bookDurationMs
  } else {
    windowDurationMs
  }
}

/** Seek target for [MediaSessionCallback.onSeekTo] when session position is book-absolute. */
fun sessionSeekTargetMs(reportedPositionMs: Long): Long = reportedPositionMs

/** Previous onSeekTo behavior: offset + reported position (track-local reported position). */
fun legacySessionSeekTargetMs(reportedPositionMs: Long, trackStartOffsetMs: Long): Long =
        reportedPositionMs + trackStartOffsetMs

/** Wrap [realPlayer] for [MediaSessionConnector]; keeps [realPlayer] as the playback engine. */
fun wrapPlayerForMediaSession(
        realPlayer: com.google.android.exoplayer2.Player,
        trackStartOffsetMs: () -> Long,
        bookDurationMs: () -> Long
): com.google.android.exoplayer2.Player {
  return BookRelativeMediaSessionPlayer(realPlayer, trackStartOffsetMs, bookDurationMs)
}