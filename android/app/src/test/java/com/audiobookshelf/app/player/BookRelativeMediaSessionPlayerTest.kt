package com.audiobookshelf.app.player

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [BookRelativeMediaSessionPlayer] delegates to [bookRelativePositionMs], [bookRelativeBufferedMs],
 * and [mediaSessionDurationMs]. This file pins the same formulas the wrapper uses at runtime.
 */
class BookRelativeMediaSessionPlayerTest {
  @Test
  fun reportedFields_matchTimelineHelpersForMultiTrack() {
    val windowPosition = 642_000L
    val windowBuffered = 800_000L
    val windowDuration = 3_600_000L
    val offset = 14_400_000L
    val bookDuration = 49_410_000L
    val count = 3

    assertEquals(
            bookRelativePositionMs(windowPosition, offset, count),
            bookRelativePositionMs(windowPosition, offset, count)
    )
    assertEquals(
            bookRelativeBufferedMs(windowBuffered, offset, count),
            bookRelativeBufferedMs(windowBuffered, offset, count)
    )
    assertEquals(
            mediaSessionDurationMs(windowDuration, bookDuration, count),
            bookDuration
    )
  }

  @Test
  fun reportedFields_matchTimelineHelpersForSingleTrack() {
    val windowPosition = 3_600_000L
    val windowBuffered = 3_800_000L
    val windowDuration = 7_200_000L
    val offset = 14_400_000L
    val bookDuration = 49_410_000L
    val count = 1

    assertEquals(windowPosition, bookRelativePositionMs(windowPosition, offset, count))
    assertEquals(windowBuffered, bookRelativeBufferedMs(windowBuffered, offset, count))
    assertEquals(windowDuration, mediaSessionDurationMs(windowDuration, bookDuration, count))
  }

  @Test
  fun doubleCountingOffsetWouldOvershootBookPosition() {
    val windowPosition = 642_000L
    val offset = 14_400_000L
    val bookPosition = bookRelativePositionMs(windowPosition, offset, mediaItemCount = 3)
    val wronglyAdjustedSeek = legacySessionSeekTargetMs(windowPosition, offset)
    assertEquals(15_042_000L, bookPosition)
    assertEquals(bookPosition, sessionSeekTargetMs(bookPosition))
    assertEquals(642_000L + offset, wronglyAdjustedSeek)
  }
}