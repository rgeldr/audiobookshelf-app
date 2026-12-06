package com.audiobookshelf.app.player

import com.google.android.exoplayer2.Player
import kotlin.math.abs

const val MIN_PAUSE_MS_FOR_REWIND = 10_000L
const val FIVE_MINUTES_MS = 5 * 60 * 1000L
const val REWIND_SHORT_MS = 15_000L
const val REWIND_LONG_MS = 30_000L

/** Wall clock and elapsedRealtime should agree. A reboot makes them diverge. */
const val PAUSE_CLOCK_SKEW_TOLERANCE_MS = 120_000L

enum class PauseClockOnPrepare {
  Clear,
  Rehydrate,
  Keep
}

fun computeResumeRewindMs(pauseDurationMs: Long, disableAutoRewind: Boolean): Long {
  if (disableAutoRewind) return 0L
  if (pauseDurationMs < MIN_PAUSE_MS_FOR_REWIND) return 0L
  if (pauseDurationMs <= FIVE_MINUTES_MS) return REWIND_SHORT_MS
  return REWIND_LONG_MS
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

/**
 * A cold start has no previous session. Keep a stored clock only when it belongs to the
 * book about to play. Switching books drops it.
 */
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

/** A user seek while paused cancels the rewind. Preparing a session also seeks, and must not. */
fun userSeekClearsPauseClock(userInitiatedSeek: Boolean, playWhenReady: Boolean): Boolean {
  return userInitiatedSeek && !playWhenReady
}

/** Maps/navigation ducking resumes by itself. A later play press is explicit and may rewind. */
fun shouldSkipAudioFocusAutoResume(audioFocusLoss: Boolean, explicitUserResume: Boolean): Boolean {
  return audioFocusLoss && !explicitUserResume
}

/** Seek and track changes while playback is armed are not a pause/resume. */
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
        replayFromStart: Boolean
): Boolean {
  if (replayFromStart || disableAutoRewind) return false
  if (pauseDurationMs == null) return false
  return computeResumeRewindMs(pauseDurationMs, disableAutoRewind = false) > 0L
}

fun shouldRecordPauseClock(playWhenReadyChangeReason: Int): Boolean {
  return playWhenReadyChangeReason != Int.MIN_VALUE
}

fun pauseClockFromAudioFocus(playWhenReadyChangeReason: Int): Boolean {
  return playWhenReadyChangeReason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
}