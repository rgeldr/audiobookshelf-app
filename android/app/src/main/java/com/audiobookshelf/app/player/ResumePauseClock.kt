package com.audiobookshelf.app.player

import android.os.SystemClock
import com.audiobookshelf.app.managers.DbManager

data class ResumePauseClockState(
        val mediaItemId: String,
        val pausedAtElapsedRealtime: Long
)

object ResumePauseClock {
  @Volatile var pausedAtElapsedRealtime: Long = 0L
    private set

  @Volatile var mediaItemId: String? = null
    private set

  fun record(dbManager: DbManager, mediaItemId: String) {
    val anchor = SystemClock.elapsedRealtime()
    pausedAtElapsedRealtime = anchor
    this.mediaItemId = mediaItemId
    dbManager.saveResumePauseClock(ResumePauseClockState(mediaItemId, anchor))
  }

  fun clear(dbManager: DbManager) {
    pausedAtElapsedRealtime = 0L
    mediaItemId = null
    dbManager.clearResumePauseClock()
  }

  fun rehydrateIfMatching(dbManager: DbManager, expectedMediaItemId: String) {
    if (pausedAtElapsedRealtime > 0L && mediaItemId == expectedMediaItemId) return
    val stored = dbManager.getResumePauseClock() ?: return
    if (stored.mediaItemId != expectedMediaItemId) return
    if (stored.pausedAtElapsedRealtime <= 0L) return
    pausedAtElapsedRealtime = stored.pausedAtElapsedRealtime
    mediaItemId = stored.mediaItemId
  }

  fun currentPauseDurationMs(nowElapsedRealtime: Long = SystemClock.elapsedRealtime()): Long? {
    return pauseDurationMs(pausedAtElapsedRealtime, nowElapsedRealtime)
  }
}