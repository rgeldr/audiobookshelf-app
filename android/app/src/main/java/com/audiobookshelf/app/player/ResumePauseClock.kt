package com.audiobookshelf.app.player

import android.os.SystemClock
import com.audiobookshelf.app.managers.DbManager

data class ResumePauseClockState(
        val mediaItemId: String,
        val pausedAtElapsedRealtime: Long,
        val pausedAtWallClockMs: Long = 0L,
        val audioFocusLoss: Boolean = false
)

object ResumePauseClock {
  @Volatile var pausedAtElapsedRealtime: Long = 0L
    private set

  @Volatile var pausedAtWallClockMs: Long = 0L
    private set

  @Volatile var mediaItemId: String? = null
    private set

  @Volatile var audioFocusLoss: Boolean = false
    private set

  @Volatile var explicitUserResume: Boolean = false
    private set

  @Volatile var userSeekCancelsRewind: Boolean = false
    private set

  @Volatile var suppressNextResumeRewind: Boolean = false

  @Volatile var applyingRewind: Boolean = false

  @Volatile var rewindStackState: RewindStackState = RewindStackState()
    private set

  fun markExplicitUserResume() {
    explicitUserResume = true
  }

  fun consumeExplicitUserResume(): Boolean {
    val marked = explicitUserResume
    explicitUserResume = false
    return marked
  }

  fun markUserSeek() {
    userSeekCancelsRewind = true
  }

  fun consumeUserSeek(): Boolean {
    val marked = userSeekCancelsRewind
    userSeekCancelsRewind = false
    return marked
  }

  fun consumeSuppressNextResumeRewind(): Boolean {
    val suppress = suppressNextResumeRewind
    suppressNextResumeRewind = false
    return suppress
  }

  fun record(dbManager: DbManager, mediaItemId: String, audioFocusLoss: Boolean) {
    val elapsed = SystemClock.elapsedRealtime()
    val wall = System.currentTimeMillis()
    pausedAtElapsedRealtime = elapsed
    pausedAtWallClockMs = wall
    this.mediaItemId = mediaItemId
    this.audioFocusLoss = audioFocusLoss
    dbManager.saveResumePauseClock(
            ResumePauseClockState(
                    mediaItemId = mediaItemId,
                    pausedAtElapsedRealtime = elapsed,
                    pausedAtWallClockMs = wall,
                    audioFocusLoss = audioFocusLoss
            )
    )
  }

  fun clear(dbManager: DbManager) {
    pausedAtElapsedRealtime = 0L
    pausedAtWallClockMs = 0L
    mediaItemId = null
    audioFocusLoss = false
    dbManager.clearResumePauseClock()
  }

  fun clearRewindStack() {
    rewindStackState = RewindStackState()
  }

  fun recordRewindStack(state: RewindStackState) {
    rewindStackState = state
  }

  fun rehydrateIfMatching(dbManager: DbManager, expectedMediaItemId: String) {
    if (pausedAtElapsedRealtime > 0L && mediaItemId == expectedMediaItemId) return
    val stored = dbManager.getResumePauseClock() ?: return
    if (stored.mediaItemId != expectedMediaItemId) return
    val duration =
            pauseDurationMs(
                    pausedAtElapsedRealtime = stored.pausedAtElapsedRealtime,
                    nowElapsedRealtime = SystemClock.elapsedRealtime(),
                    pausedAtWallClockMs = stored.pausedAtWallClockMs,
                    nowWallClockMs = System.currentTimeMillis()
            )
    if (duration == null) {
      clear(dbManager)
      return
    }
    pausedAtElapsedRealtime = stored.pausedAtElapsedRealtime
    pausedAtWallClockMs = stored.pausedAtWallClockMs
    mediaItemId = stored.mediaItemId
    audioFocusLoss = stored.audioFocusLoss
  }

  fun currentPauseDurationMs(
          nowElapsedRealtime: Long = SystemClock.elapsedRealtime(),
          nowWallClockMs: Long = System.currentTimeMillis()
  ): Long? {
    return pauseDurationMs(
            pausedAtElapsedRealtime,
            nowElapsedRealtime,
            pausedAtWallClockMs,
            nowWallClockMs
    )
  }
}