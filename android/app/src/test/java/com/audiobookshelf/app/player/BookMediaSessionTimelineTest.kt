package com.audiobookshelf.app.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookMediaSessionTimelineTest {
  @Test
  fun useBookTimeline_isTrueOnlyForMultipleMediaItems() {
    assertFalse(useBookTimeline(0))
    assertFalse(useBookTimeline(1))
    assertTrue(useBookTimeline(2))
    assertTrue(useBookTimeline(10))
  }

  @Test
  fun bookRelativePosition_midBookMultiFile() {
    assertEquals(
            15_042_000L,
            bookRelativePositionMs(
                    windowPositionMs = 642_000L,
                    trackStartOffsetMs = 14_400_000L,
                    mediaItemCount = 3
            )
    )
  }

  @Test
  fun bookRelativePosition_startOfLaterFile() {
    assertEquals(
            14_400_000L,
            bookRelativePositionMs(windowPositionMs = 0L, trackStartOffsetMs = 14_400_000L, mediaItemCount = 3)
    )
  }

  @Test
  fun bookRelativePosition_singleFileM4b() {
    assertEquals(
            3_600_000L,
            bookRelativePositionMs(windowPositionMs = 3_600_000L, trackStartOffsetMs = 99_000L, mediaItemCount = 1)
    )
  }

  @Test
  fun bookRelativeBuffered_multiFile() {
    assertEquals(
            15_200_000L,
            bookRelativeBufferedMs(
                    windowBufferedMs = 800_000L,
                    trackStartOffsetMs = 14_400_000L,
                    mediaItemCount = 3
            )
    )
  }

  @Test
  fun bookRelativeBuffered_singleFile() {
    assertEquals(
            500_000L,
            bookRelativeBufferedMs(windowBufferedMs = 500_000L, trackStartOffsetMs = 14_400_000L, mediaItemCount = 1)
    )
  }

  @Test
  fun clampBookSeek_negativeBecomesZero() {
    assertEquals(0L, clampBookSeekMs(-1L, durationMs = 49_410_000L))
  }

  @Test
  fun clampBookSeek_pastDurationUsesDurationMinusTwoSeconds() {
    assertEquals(49_408_000L, clampBookSeekMs(49_410_001L, durationMs = 49_410_000L))
  }

  @Test
  fun clampBookSeek_inRangeUnchanged_singleAndMultiFile() {
    assertEquals(15_042_000L, clampBookSeekMs(15_042_000L, durationMs = 49_410_000L))
    assertEquals(0L, clampBookSeekMs(0L, durationMs = 7_200_000L))
    assertEquals(7_200_000L, clampBookSeekMs(7_200_000L, durationMs = 7_200_000L))
  }

  @Test
  fun bookAbsoluteSeek_doesNotAddTrackOffset() {
    val reportedBookPosition = 15_042_000L
    val trackStartOffset = 14_400_000L
    assertEquals(reportedBookPosition, clampBookSeekMs(reportedBookPosition, 49_410_000L))
    assertTrue(reportedBookPosition + trackStartOffset != reportedBookPosition)
  }

  @Test
  fun mediaSessionDuration_usesBookTotalForMultiTrack() {
    assertEquals(
            49_410_000L,
            mediaSessionDurationMs(windowDurationMs = 3_600_000L, bookDurationMs = 49_410_000L, mediaItemCount = 3)
    )
  }

  @Test
  fun mediaSessionDuration_usesWindowForSingleTrack() {
    assertEquals(
            7_200_000L,
            mediaSessionDurationMs(windowDurationMs = 7_200_000L, bookDurationMs = 49_410_000L, mediaItemCount = 1)
    )
  }

}