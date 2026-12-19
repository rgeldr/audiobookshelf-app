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
  fun sessionSeekTarget_isBookAbsolute() {
    assertEquals(15_042_000L, sessionSeekTargetMs(15_042_000L))
    assertEquals(0L, sessionSeekTargetMs(0L))
  }

  @Test
  fun legacySeekTarget_addedTrackOffset_matchesOldOnSeekToBehavior() {
    assertEquals(
            15_042_000L,
            legacySessionSeekTargetMs(reportedPositionMs = 642_000L, trackStartOffsetMs = 14_400_000L)
    )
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

  @Test
  fun sessionSeekTarget_doesNotAddOffsetAfterPositionFix() {
    val reported = 642_000L
    val offset = 14_400_000L
    assertEquals(reported, sessionSeekTargetMs(reported))
    assertEquals(reported + offset, legacySessionSeekTargetMs(reported, offset))
  }
}