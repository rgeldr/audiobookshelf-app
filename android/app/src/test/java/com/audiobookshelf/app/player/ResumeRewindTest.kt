package com.audiobookshelf.app.player

import com.google.android.exoplayer2.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ResumeRewindTest {
  @Test
  fun computeSmartResumeRewindMs_respectsDisableAutoRewind() {
    assertEquals(
            0L,
            computeSmartResumeRewindMs(
                    pauseDurationMs = 60_000L,
                    disableAutoRewind = true
            )
    )
  }

  @Test
  fun computeSmartResumeRewindMs_shortPauseNoRewind() {
    assertEquals(0L, computeSmartResumeRewindMs(4_999L, disableAutoRewind = false))
    assertEquals(0L, computeSmartResumeRewindMs(5_000L, disableAutoRewind = false))
    assertEquals(0L, computeSmartResumeRewindMs(0L, disableAutoRewind = false))
  }

  @Test
  fun computeSmartResumeRewindMs_fullPauseUsesFifteenSeconds() {
    assertEquals(
            DEFAULT_AUTO_REWIND_FULL_REWIND_MS,
            computeSmartResumeRewindMs(60_000L, disableAutoRewind = false)
    )
    assertEquals(
            DEFAULT_AUTO_REWIND_FULL_REWIND_MS,
            computeSmartResumeRewindMs(120_000L, disableAutoRewind = false)
    )
  }

  @Test
  fun computeSmartResumeRewindMs_midpointLinear() {
    // min 5 s, full 60 s, full rewind 15 s; pause 32.5 s → half of 15 s
    assertEquals(7_500L, computeSmartResumeRewindMs(32_500L, disableAutoRewind = false))
  }

  @Test
  fun computeSmartResumeRewindMs_equalMinAndFullIsFullRewindAtMinBoundary() {
    assertEquals(
            DEFAULT_AUTO_REWIND_FULL_REWIND_MS,
            computeSmartResumeRewindMs(
                    pauseDurationMs = 5_000L,
                    disableAutoRewind = false,
                    minPauseMs = 5_000L,
                    fullPauseMs = 5_000L
            )
    )
  }

  @Test
  fun legacyAndroid_subTenSecondPausesDoNotRewindPerCycle() {
    val loss =
            simulateResumeRewindCycles(
                    startPositionMs = 100_000L,
                    pauseDurationsMs = listOf(2_000L, 2_000L, 2_000L),
                    gapBetweenCyclesMs = 500L,
                    rewindForPauseMs = { pause -> computeLegacyResumeRewindMs(pause, false) },
                    stackWindowMs = 0L
            )
    assertEquals(0L, loss)
  }

  @Test
  fun legacyAndroid_qualifyingPausesStackIndependentRewinds() {
    val loss =
            simulateResumeRewindCycles(
                    startPositionMs = 100_000L,
                    pauseDurationsMs = listOf(11_000L, 11_000L, 11_000L),
                    gapBetweenCyclesMs = 1_000L,
                    rewindForPauseMs = { pause -> computeLegacyResumeRewindMs(pause, false) },
                    stackWindowMs = 0L
            )
    assertEquals(45_000L, loss)
  }

  @Test
  fun smartRewind_stacksAtMostOneDepthWithinWindow() {
    val loss =
            simulateResumeRewindCycles(
                    startPositionMs = 100_000L,
                    pauseDurationsMs = listOf(60_000L, 11_000L, 11_000L),
                    gapBetweenCyclesMs = 1_000L,
                    rewindForPauseMs = { pause ->
                      computeSmartResumeRewindMs(pause, disableAutoRewind = false)
                    }
            )
    assertEquals(DEFAULT_AUTO_REWIND_FULL_REWIND_MS, loss)
  }

  @Test
  fun stacking_clampsSecondRewindInsideWindow() {
    val first =
            applyResumeRewindWithStacking(
                    currentPositionMs = 100_000L,
                    requestedRewindMs = 15_000L,
                    stackState = RewindStackState(),
                    nowElapsedMs = 10_000L
            )
    assertEquals(15_000L, first.seekBackMs)
    val second =
            applyResumeRewindWithStacking(
                    currentPositionMs = 86_000L,
                    requestedRewindMs = 15_000L,
                    stackState = first.stackState,
                    nowElapsedMs = 12_000L
            )
    assertEquals(0L, second.seekBackMs)
    assertEquals(85_000L, second.stackState.anchorPositionMs)
    assertEquals(10_000L, second.stackState.anchorSetAtElapsedMs)
  }

  @Test
  fun stacking_clampedResumeDoesNotRestartWindow() {
    val first =
            applyResumeRewindWithStacking(
                    currentPositionMs = 100_000L,
                    requestedRewindMs = 15_000L,
                    stackState = RewindStackState(),
                    nowElapsedMs = 1_000L
            )
    val clipped =
            applyResumeRewindWithStacking(
                    currentPositionMs = 86_000L,
                    requestedRewindMs = 15_000L,
                    stackState = first.stackState,
                    nowElapsedMs = 2_000L
            )
    assertEquals(1_000L, clipped.stackState.anchorSetAtElapsedMs)
  }

  @Test
  fun stacking_afterWindowExpiresRewindAgain() {
    val first =
            applyResumeRewindWithStacking(
                    currentPositionMs = 100_000L,
                    requestedRewindMs = 15_000L,
                    stackState = RewindStackState(),
                    nowElapsedMs = 0L
            )
    val second =
            applyResumeRewindWithStacking(
                    currentPositionMs = 85_000L,
                    requestedRewindMs = 10_000L,
                    stackState = first.stackState,
                    nowElapsedMs = DEFAULT_AUTO_REWIND_STACK_WINDOW_MS + 1
            )
    assertEquals(10_000L, second.seekBackMs)
  }

  @Test
  fun pauseDurationMsFromElapsed_requiresPositiveAnchor() {
    assertNull(pauseDurationMs(pausedAtElapsedRealtime = 0L, nowElapsedRealtime = 100_000L))
    assertEquals(50_000L, pauseDurationMs(10_000L, 60_000L))
  }

  @Test
  fun pauseDurationMs_rebootResetsElapsedRealtime() {
    assertNull(pauseDurationMs(pausedAtElapsedRealtime = 50_000_000L, nowElapsedRealtime = 1_000L))
  }

  @Test
  fun pauseClockOnPrepare_coldStartKeepsSameBookAndDropsADifferentBook() {
    assertEquals(
            PauseClockOnPrepare.Rehydrate,
            pauseClockOnPrepare(previousMediaItemId = null, nextMediaItemId = "book-a", storedMediaItemId = "book-a")
    )
    assertEquals(
            PauseClockOnPrepare.Clear,
            pauseClockOnPrepare(previousMediaItemId = null, nextMediaItemId = "book-b", storedMediaItemId = "book-a")
    )
  }

  @Test
  fun userSeekWhilePausedClearsClockButPrepareSeekDoesNot() {
    assertTrue(userSeekClearsPauseClock(userInitiatedSeek = true, playWhenReady = false))
    assertFalse(userSeekClearsPauseClock(userInitiatedSeek = true, playWhenReady = true))
  }

  @Test
  fun clampRewindMs_limitsByChapterOrTrack() {
    assertEquals(15_000L, clampRewindMs(15_000L, currentTimeMs = 20_000L, chapterStartMs = null, trackStartMs = null))
    assertEquals(10_000L, clampRewindMs(15_000L, currentTimeMs = 100_000L, chapterStartMs = 90_000L, trackStartMs = 0L))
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
                    pauseDurationMs = 5_000L,
                    disableAutoRewind = false,
                    replayFromStart = false
            )
    )
    assertTrue(
            shouldApplyResumeRewind(
                    pauseDurationMs = 6_000L,
                    disableAutoRewind = false,
                    replayFromStart = false
            )
    )
  }
}