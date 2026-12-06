package com.audiobookshelf.app.player

import com.google.android.exoplayer2.Player

const val MIN_PAUSE_MS_FOR_REWIND = 10_000L
const val FIVE_MINUTES_MS = 5 * 60 * 1000L
const val REWIND_SHORT_MS = 15_000L
const val REWIND_LONG_MS = 30_000L

fun computeResumeRewindMs(pauseDurationMs: Long, disableAutoRewind: Boolean): Long {
  if (disableAutoRewind) return 0L
  if (pauseDurationMs < MIN_PAUSE_MS_FOR_REWIND) return 0L
  if (pauseDurationMs <= FIVE_MINUTES_MS) return REWIND_SHORT_MS
  return REWIND_LONG_MS
}

fun pauseDurationMs(pausedAtElapsedRealtime: Long, nowElapsedRealtime: Long): Long? {
  if (pausedAtElapsedRealtime <= 0L) return null
  return nowElapsedRealtime - pausedAtElapsedRealtime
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

/** Transient navigation/maps ducking must not arm the resume rewind clock. */
fun shouldRecordPauseClock(playWhenReadyChangeReason: Int): Boolean {
  return playWhenReadyChangeReason != Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
}