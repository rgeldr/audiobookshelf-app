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

/**
 * Clamp a book-absolute seek the same way [PlayerNotificationService.seekPlayer] does.
 * Negative times become 0. Times past duration become duration - 2000 ms.
 */
fun clampBookSeekMs(timeMs: Long, durationMs: Long): Long {
  return when {
    timeMs < 0L -> 0L
    timeMs > durationMs -> durationMs - 2000L
    else -> timeMs
  }
}

/** Wrap [realPlayer] for [MediaSessionConnector]; keeps [realPlayer] as the playback engine. */
fun wrapPlayerForMediaSession(
        realPlayer: com.google.android.exoplayer2.Player,
        trackStartOffsetMs: () -> Long,
        bookDurationMs: () -> Long
): com.google.android.exoplayer2.Player {
  return BookRelativeMediaSessionPlayer(realPlayer, trackStartOffsetMs, bookDurationMs)
}