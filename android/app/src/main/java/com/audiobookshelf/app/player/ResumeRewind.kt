package com.audiobookshelf.app.player

import com.google.android.exoplayer2.Player
import kotlin.math.abs
import kotlin.math.roundToLong

const val DEFAULT_AUTO_REWIND_MIN_PAUSE_MS = 5_000L
const val DEFAULT_AUTO_REWIND_FULL_PAUSE_MS = 60_000L
const val DEFAULT_AUTO_REWIND_FULL_REWIND_MS = 15_000L
const val DEFAULT_AUTO_REWIND_STACK_WINDOW_MS = 30_000L

/** Wall clock and elapsedRealtime should agree. A reboot makes them diverge. */
const val PAUSE_CLOCK_SKEW_TOLERANCE_MS = 120_000L

enum class PauseClockOnPrepare {
  Clear,
  Rehydrate,
  Keep
}

data class RewindStackState(
        val anchorPositionMs: Long? = null,
        val anchorSetAtElapsedMs: Long? = null
)

data class ResumeRewindApplyResult(
        val seekBackMs: Long,
        val stackState: RewindStackState
)

fun normalizeAutoRewindPauseSeconds(minSeconds: Int, fullSeconds: Int): Pair<Int, Int> {
  val min = if (minSeconds <= 0) 5 else minSeconds
  var full = if (fullSeconds <= 0) 60 else fullSeconds
  if (full < min) full = min
  return min to full
}

fun computeSmartResumeRewindMs(
        pauseDurationMs: Long,
        disableAutoRewind: Boolean,
        minPauseMs: Long = DEFAULT_AUTO_REWIND_MIN_PAUSE_MS,
        fullPauseMs: Long = DEFAULT_AUTO_REWIND_FULL_PAUSE_MS,
        fullRewindMs: Long = DEFAULT_AUTO_REWIND_FULL_REWIND_MS
): Long {
  if (disableAutoRewind) return 0L
  if (pauseDurationMs < minPauseMs) return 0L
  val effectiveFullPauseMs = maxOf(fullPauseMs, minPauseMs)
  if (pauseDurationMs >= effectiveFullPauseMs) return fullRewindMs
  if (effectiveFullPauseMs == minPauseMs) return fullRewindMs
  val fraction =
          (pauseDurationMs - minPauseMs).toDouble() / (effectiveFullPauseMs - minPauseMs).toDouble()
  return (fullRewindMs * fraction).roundToLong()
}

/** Legacy fixed-tier rewind (pre smart auto-rewind). Used only to document stacking behavior in tests. */
fun computeLegacyResumeRewindMs(pauseDurationMs: Long, disableAutoRewind: Boolean): Long {
  if (disableAutoRewind) return 0L
  if (pauseDurationMs < 10_000L) return 0L
  if (pauseDurationMs <= 5 * 60 * 1000L) return 15_000L
  return 30_000L
}

fun applyResumeRewindWithStacking(
        currentPositionMs: Long,
        requestedRewindMs: Long,
        stackState: RewindStackState,
        nowElapsedMs: Long,
        stackWindowMs: Long = DEFAULT_AUTO_REWIND_STACK_WINDOW_MS
): ResumeRewindApplyResult {
  if (requestedRewindMs <= 0L) {
    return ResumeRewindApplyResult(seekBackMs = 0L, stackState = stackState)
  }
  val rawTargetMs = currentPositionMs - requestedRewindMs
  val anchorPosition = stackState.anchorPositionMs
  val anchorAt = stackState.anchorSetAtElapsedMs
  val effectiveTargetMs =
          if (anchorPosition != null &&
                          anchorAt != null &&
                          nowElapsedMs - anchorAt <= stackWindowMs
          ) {
            maxOf(rawTargetMs, anchorPosition)
          } else {
            rawTargetMs
          }
  val seekBackMs = maxOf(0L, currentPositionMs - effectiveTargetMs)
  if (seekBackMs <= 0L) {
    return ResumeRewindApplyResult(seekBackMs = 0L, stackState = stackState)
  }
  return ResumeRewindApplyResult(
          seekBackMs = seekBackMs,
          stackState =
                  RewindStackState(
                          anchorPositionMs = effectiveTargetMs,
                          anchorSetAtElapsedMs = nowElapsedMs
                  )
  )
}

fun pauseDurationMs(
        pausedAtElapsedRealtime: Long,
        nowElapsedRealtime: Long,
        pausedAtWallClockMs: Long = 0L,
        nowWallClockMs: Long = 0L
): Long? {
  if (pausedAtElapsedRealtime <= 0L) return null
  val elapsedDelta = nowElapsedRealtime - pausedAtElapsedRealtime
  if (elapsedDelta < 0L) return null
  if (pausedAtWallClockMs > 0L && nowWallClockMs > 0L) {
    val wallDelta = nowWallClockMs - pausedAtWallClockMs
    if (wallDelta < 0L) return null
    if (abs(elapsedDelta - wallDelta) > PAUSE_CLOCK_SKEW_TOLERANCE_MS) return null
  }
  return elapsedDelta
}

fun pauseClockOnPrepare(
        previousMediaItemId: String?,
        nextMediaItemId: String,
        storedMediaItemId: String?
): PauseClockOnPrepare {
  if (previousMediaItemId != null && previousMediaItemId != nextMediaItemId) {
    return PauseClockOnPrepare.Clear
  }
  if (storedMediaItemId == null) return PauseClockOnPrepare.Keep
  if (storedMediaItemId == nextMediaItemId) return PauseClockOnPrepare.Rehydrate
  return PauseClockOnPrepare.Clear
}

fun userSeekClearsPauseClock(userInitiatedSeek: Boolean, playWhenReady: Boolean): Boolean {
  return userInitiatedSeek && !playWhenReady
}

fun shouldSkipAudioFocusAutoResume(audioFocusLoss: Boolean, explicitUserResume: Boolean): Boolean {
  return audioFocusLoss && !explicitUserResume
}

fun discontinuitySuppressesResumeRewind(reason: Int, playWhenReady: Boolean): Boolean {
  if (!playWhenReady) return false
  return reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION ||
          reason == Player.DISCONTINUITY_REASON_SEEK ||
          reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
          reason == Player.DISCONTINUITY_REASON_SKIP
}

fun clampRewindMs(
        requestedRewindMs: Long,
        currentTimeMs: Long,
        chapterStartMs: Long?,
        trackStartMs: Long?
): Long {
  if (requestedRewindMs <= 0L) return 0L
  val floorMs =
          when {
            chapterStartMs != null -> maxOf(0L, chapterStartMs)
            trackStartMs != null -> maxOf(0L, trackStartMs)
            else -> 0L
          }
  val targetMs = currentTimeMs - requestedRewindMs
  if (targetMs >= floorMs) return requestedRewindMs
  return maxOf(0L, currentTimeMs - floorMs)
}

fun shouldApplyResumeRewind(
        pauseDurationMs: Long?,
        disableAutoRewind: Boolean,
        replayFromStart: Boolean,
        minPauseMs: Long = DEFAULT_AUTO_REWIND_MIN_PAUSE_MS,
        fullPauseMs: Long = DEFAULT_AUTO_REWIND_FULL_PAUSE_MS,
        fullRewindMs: Long = DEFAULT_AUTO_REWIND_FULL_REWIND_MS
): Boolean {
  if (replayFromStart || disableAutoRewind) return false
  if (pauseDurationMs == null) return false
  return computeSmartResumeRewindMs(
                  pauseDurationMs,
                  disableAutoRewind = false,
                  minPauseMs = minPauseMs,
                  fullPauseMs = fullPauseMs,
                  fullRewindMs = fullRewindMs
          ) > 0L
}

fun shouldRecordPauseClock(playWhenReadyChangeReason: Int): Boolean {
  return playWhenReadyChangeReason != Int.MIN_VALUE
}

fun pauseClockFromAudioFocus(playWhenReadyChangeReason: Int): Boolean {
  return playWhenReadyChangeReason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
}

/**
 * Simulates repeated pause/resume cycles for tests. [gapBetweenCyclesMs] is wall time after each
 * resume before the next pause starts.
 */
fun simulateResumeRewindCycles(
        startPositionMs: Long,
        pauseDurationsMs: List<Long>,
        gapBetweenCyclesMs: Long,
        rewindForPauseMs: (Long) -> Long,
        stackWindowMs: Long = DEFAULT_AUTO_REWIND_STACK_WINDOW_MS
): Long {
  var position = startPositionMs
  var stack = RewindStackState()
  var elapsed = 0L
  for (pauseMs in pauseDurationsMs) {
    elapsed += pauseMs
    val requested = rewindForPauseMs(pauseMs)
    val bounded = clampRewindMs(requested, position, null, null)
    val applied = applyResumeRewindWithStacking(position, bounded, stack, elapsed, stackWindowMs)
    position -= applied.seekBackMs
    stack = applied.stackState
    elapsed += gapBetweenCyclesMs
  }
  return startPositionMs - position
}