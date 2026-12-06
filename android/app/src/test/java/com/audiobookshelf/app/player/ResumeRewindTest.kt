package com.audiobookshelf.app.player

import com.google.android.exoplayer2.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumeRewindTest {
  @Test
  fun computeResumeRewindMs_respectsDisableAutoRewind() {
    assertEquals(0L, computeResumeRewindMs(pauseDurationMs = 60_000L, disableAutoRewind = true))
  }

  @Test
  fun computeResumeRewindMs_shortPauseNoRewind() {
    assertEquals(0L, computeResumeRewindMs(9_999L, disableAutoRewind = false))
    assertEquals(0L, computeResumeRewindMs(0L, disableAutoRewind = false))
  }

  @Test
  fun computeResumeRewindMs_boundaryAtTenSeconds() {
    assertEquals(REWIND_SHORT_MS, computeResumeRewindMs(10_000L, disableAutoRewind = false))
  }

  @Test
  fun computeResumeRewindMs_upToFiveMinutesUsesFifteenSeconds() {
    assertEquals(REWIND_SHORT_MS, computeResumeRewindMs(4 * 60_000L, disableAutoRewind = false))
    assertEquals(REWIND_SHORT_MS, computeResumeRewindMs(FIVE_MINUTES_MS, disableAutoRewind = false))
  }

  @Test
  fun computeResumeRewindMs_overFiveMinutesUsesThirtySeconds() {
    assertEquals(REWIND_LONG_MS, computeResumeRewindMs(FIVE_MINUTES_MS + 1, disableAutoRewind = false))
    assertEquals(REWIND_LONG_MS, computeResumeRewindMs(2 * 60 * 60_000L, disableAutoRewind = false))
  }

  @Test
  fun pauseDurationMsFromElapsed_requiresPositiveAnchor() {
    assertNull(pauseDurationMs(pausedAtElapsedRealtime = 0L, nowElapsedRealtime = 100_000L))
    assertEquals(50_000L, pauseDurationMs(10_000L, 60_000L))
  }

  @Test
  fun clampRewindMs_limitsByChapterOrTrack() {
    assertEquals(15_000L, clampRewindMs(15_000L, currentTimeMs = 20_000L, chapterStartMs = null, trackStartMs = null))
    assertEquals(5_000L, clampRewindMs(15_000L, currentTimeMs = 5_000L, chapterStartMs = null, trackStartMs = null))
    assertEquals(10_000L, clampRewindMs(15_000L, currentTimeMs = 100_000L, chapterStartMs = 90_000L, trackStartMs = 0L))
    assertEquals(5_000L, clampRewindMs(15_000L, currentTimeMs = 65_000L, chapterStartMs = null, trackStartMs = 60_000L))
    assertEquals(10_000L, clampRewindMs(15_000L, currentTimeMs = 100_000L, chapterStartMs = 90_000L, trackStartMs = 80_000L))
  }

  @Test
  fun shouldApplyResumeRewind_skipsReplayAndEmptyPause() {
    assertFalse(
            shouldApplyResumeRewind(
                    pauseDurationMs = 60_000L,
                    disableAutoRewind = false,
                    replayFromStart = true
            )
    )
    assertFalse(
            shouldApplyResumeRewind(
                    pauseDurationMs = null,
                    disableAutoRewind = false,
                    replayFromStart = false
            )
    )
    assertFalse(
            shouldApplyResumeRewind(
                    pauseDurationMs = 5_000L,
                    disableAutoRewind = false,
                    replayFromStart = false
            )
    )
    assertTrue(
            shouldApplyResumeRewind(
                    pauseDurationMs = 60_000L,
                    disableAutoRewind = false,
                    replayFromStart = false
            )
    )
  }

  @Test
  fun shouldRecordPauseClock_skipsAudioFocusLossOnly() {
    assertFalse(shouldRecordPauseClock(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS))
    assertTrue(shouldRecordPauseClock(Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST))
    assertTrue(shouldRecordPauseClock(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY))
  }
}