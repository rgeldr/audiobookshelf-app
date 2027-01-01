package com.audiobookshelf.app.player

import android.util.Log
import com.audiobookshelf.app.data.PlaybackSession
import com.audiobookshelf.app.data.PlayerState
import com.audiobookshelf.app.device.DeviceManager
import com.audiobookshelf.app.plugins.AbsLogger
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player

class PlayerListener(var playerNotificationService:PlayerNotificationService) : Player.Listener {
  var tag = "PlayerListener"

  companion object {
    var lazyIsPlaying: Boolean = false
  }

  private var lastPausingPlayWhenReadyReason: Int = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST

  override fun onPlayerError(error: PlaybackException) {
    val causes = mutableListOf<String>()
    var cause = error.cause
    var depth = 0
    while (cause != null && depth < 6) {
      causes += "${cause.javaClass.simpleName}: ${cause.message}"
      cause = cause.cause
      depth++
    }
    val detail = describePlayerError(error.message, error.errorCode, causes)
    AbsLogger.error(tag, "onPlayerError $detail")
    playerNotificationService.handlePlayerPlaybackError(detail, error.errorCode)
  }

  override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
    val label = pauseReasonLabel(reason, consumePauseOrigin(pausing = !playWhenReady))
    AbsLogger.info(tag, "playWhenReady=$playWhenReady reason=$label")
    Log.i(tag, "playWhenReady=$playWhenReady reason=$label")
    if (!playWhenReady) {
      lastPausingPlayWhenReadyReason = reason
    }
    if (shouldRepaintWidgetForPause(playWhenReady)) {
      DeviceManager.widgetUpdater?.onPlaybackPaused(playerNotificationService)
    }
  }

  override fun onPositionDiscontinuity(
    oldPosition: Player.PositionInfo,
    newPosition: Player.PositionInfo,
    reason: Int
  ) {
    val playing = playerNotificationService.currentPlayer
    Log.d(tag, "onPositionDiscontinuity: oldPosition=${oldPosition.positionMs}/${oldPosition.mediaItemIndex}, newPosition=${newPosition.positionMs}/${newPosition.mediaItemIndex}, isPlaying=${playing.isPlaying}, reason=$reason")
    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
      playerNotificationService.mediaProgressSyncer.seek()
    }
    val seekDiscontinuity =
            reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
    if (
            seekDiscontinuity &&
                    userSeekClearsPauseClock(ResumePauseClock.consumeUserSeek(), playing.playWhenReady)
    ) {
      ResumePauseClock.clear(DeviceManager.dbManager)
      ResumePauseClock.clearRewindStack()
    }
    if (discontinuitySuppressesResumeRewind(reason, playing.playWhenReady)) {
      ResumePauseClock.suppressNextResumeRewind = true
    }
  }

  override fun onIsPlayingChanged(isPlaying: Boolean) {
    Log.d(tag, "onIsPlayingChanged to $isPlaying | ${playerNotificationService.getMediaPlayer()} | playbackState=${playerNotificationService.currentPlayer.playbackState}")

    val player = playerNotificationService.currentPlayer

    if (ResumePauseClock.applyingRewind) return
    if (!isPlaying && player.playbackState == Player.STATE_BUFFERING) {
      AbsLogger.info(tag, "isPlaying=false ignored because the player is buffering")
      Log.d(tag, "onIsPlayingChanged: Pause event when buffering is ignored")
      return
    }
    if (lazyIsPlaying == isPlaying) {
      Log.d(tag, "onIsPlayingChanged: Lazy is playing $lazyIsPlaying is already set to this so ignoring")
      return
    }

    lazyIsPlaying = isPlaying
    AbsLogger.info(tag, "isPlaying=$isPlaying playbackState=${player.playbackState}")

    DeviceManager.widgetUpdater?.onPlayerChanged(playerNotificationService)

    if (isPlaying) {
      if (ResumePauseClock.consumeSuppressNextResumeRewind()) {
        ResumePauseClock.consumeExplicitUserResume()
      } else {
        applyResumeRewindIfNeeded()
      }
    } else {
      if (!player.playWhenReady) {
        ResumePauseClock.suppressNextResumeRewind = false
        recordPauseClockIfNeeded()
      }
      val snapshot =
              when (player.playbackState) {
                Player.STATE_ENDED -> PlaybackSnapshot.Ended
                Player.STATE_READY -> PlaybackSnapshot.ReadyPaused
                else -> PlaybackSnapshot.Other
              }
      if (shouldWriteResumeBookmark(snapshot)) {
        Log.i(tag, "Writing resume bookmark snapshot=$snapshot")
        playerNotificationService.rememberResumeBookmark()
      }
      if (
              snapshot == PlaybackSnapshot.ReadyPaused &&
                      foregroundChangeFor(PauseStopReason.UserPause) == ForegroundChange.DemoteKeepNotification
      ) {
        playerNotificationService.demotePausedForeground()
      } else if (snapshot == PlaybackSnapshot.ReadyPaused || snapshot == PlaybackSnapshot.Ended) {
        Log.i(tag, "Keeping media foreground service snapshot=$snapshot so transport controls stay")
      }
    }

    if (isPlaying) {
      val playbackSession: PlaybackSession? = playerNotificationService.mediaProgressSyncer.currentPlaybackSession ?: playerNotificationService.currentPlaybackSession
      playbackSession?.let {
        playerNotificationService.sleepTimerManager.handleMediaPlayEvent(it.id)

        player.volume = 1F

        playerNotificationService.mediaProgressSyncer.play(it)
        val position = playerNotificationService.getCurrentTimeSeconds()
        val hasBookmark = try {
          DeviceManager.dbManager.getResumeBookmark() != null
        } catch (_: Throwable) {
          false
        }
        if (shouldReplaceResumeBookmark(PlaybackSnapshot.Playing, position, hasBookmark)) {
          playerNotificationService.rememberResumeBookmark()
        }
      }
    } else {
      playerNotificationService.mediaProgressSyncer.pause {
        Log.d(tag, "Media Progress Syncer paused and synced")
      }
    }

    playerNotificationService.clientEventEmitter?.onPlayingUpdate(isPlaying)
  }

  private fun applyResumeRewindIfNeeded() {
    if (ResumePauseClock.applyingRewind) return
    ResumePauseClock.applyingRewind = true
    try {
      applyResumeRewind()
    } finally {
      ResumePauseClock.applyingRewind = false
    }
  }

  private fun applyResumeRewind() {
    val explicit = ResumePauseClock.consumeExplicitUserResume()
    if (shouldSkipAudioFocusAutoResume(ResumePauseClock.audioFocusLoss, explicit)) {
      Log.d(tag, "Skipping resume rewind for audio-focus auto-resume")
      ResumePauseClock.clear(DeviceManager.dbManager)
      ResumePauseClock.clearRewindStack()
      return
    }
    val pauseMs = ResumePauseClock.currentPauseDurationMs()
    if (pauseMs == null) {
      if (ResumePauseClock.pausedAtElapsedRealtime > 0L) {
        ResumePauseClock.clear(DeviceManager.dbManager)
      }
      return
    }
    val settings = DeviceManager.deviceData.deviceSettings
    val disabled = settings?.disableAutoRewind == true
    val replayFromStart = playerNotificationService.shouldSkipResumeRewindOnPlay()
    if (replayFromStart) {
      ResumePauseClock.clear(DeviceManager.dbManager)
      ResumePauseClock.clearRewindStack()
      return
    }
    settings?.applyNormalizedAutoRewindPauseSeconds()
    val minPauseMs = settings?.autoRewindMinPauseMs ?: DEFAULT_AUTO_REWIND_MIN_PAUSE_MS
    val fullPauseMs = settings?.autoRewindFullPauseMs ?: DEFAULT_AUTO_REWIND_FULL_PAUSE_MS
    val fullRewindMs = DEFAULT_AUTO_REWIND_FULL_REWIND_MS
    if (shouldApplyResumeRewind(
                    pauseMs,
                    disabled,
                    replayFromStart = false,
                    minPauseMs = minPauseMs,
                    fullPauseMs = fullPauseMs,
                    fullRewindMs = fullRewindMs
            )
    ) {
      val requested =
              computeSmartResumeRewindMs(
                      pauseDurationMs = pauseMs,
                      disableAutoRewind = disabled,
                      minPauseMs = minPauseMs,
                      fullPauseMs = fullPauseMs,
                      fullRewindMs = fullRewindMs
              )
      val currentTime = playerNotificationService.getCurrentTime()
      val chapterBounded =
              clampRewindMs(
                      requestedRewindMs = requested,
                      currentTimeMs = currentTime,
                      chapterStartMs = playerNotificationService.chapterStartMsForResumeRewind(),
                      trackStartMs = playerNotificationService.trackStartMsForResumeRewind()
              )
      val nowElapsed = android.os.SystemClock.elapsedRealtime()
      val applied =
              applyResumeRewindWithStacking(
                      currentPositionMs = currentTime,
                      requestedRewindMs = chapterBounded,
                      stackState = ResumePauseClock.rewindStackState,
                      nowElapsedMs = nowElapsed
              )
      ResumePauseClock.recordRewindStack(applied.stackState)
      Log.d(
              tag,
              "Resume rewind pauseMs=$pauseMs chapterBounded=$chapterBounded seekBackTime=${applied.seekBackMs}"
      )
      if (applied.seekBackMs > 0L) {
        playerNotificationService.seekBackward(applied.seekBackMs)
      }
    }
    ResumePauseClock.suppressNextResumeRewind = false
    ResumePauseClock.clear(DeviceManager.dbManager)
  }

  private fun recordPauseClockIfNeeded() {
    if (!shouldRecordPauseClock(lastPausingPlayWhenReadyReason)) return
    val mediaItemId = playerNotificationService.currentPlaybackSession?.mediaItemId ?: return
    val audioFocus = pauseClockFromAudioFocus(lastPausingPlayWhenReadyReason)
    Log.d(tag, "Recording resume pause clock for $mediaItemId audioFocus=$audioFocus")
    ResumePauseClock.record(DeviceManager.dbManager, mediaItemId, audioFocusLoss = audioFocus)
  }

  override fun onEvents(player: Player, events: Player.Events) {
    Log.d(tag, "onEvents ${playerNotificationService.getMediaPlayer()} | ${events.size()}")

    if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) {
      Log.d(tag, "EVENT_POSITION_DISCONTINUITY")
    }

    if (events.contains(Player.EVENT_IS_LOADING_CHANGED)) {
      Log.d(tag, "EVENT_IS_LOADING_CHANGED : " + playerNotificationService.currentPlayer.isLoading)
    }

    if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) {
      Log.d(tag, "EVENT_PLAYBACK_STATE_CHANGED MediaPlayer = ${playerNotificationService.getMediaPlayer()}")

      if (playerNotificationService.currentPlayer.playbackState == Player.STATE_READY) {
        Log.d(tag, "STATE_READY : " + playerNotificationService.currentPlayer.duration)
        playerNotificationService.sendClientMetadata(PlayerState.READY)
      }
      if (playerNotificationService.currentPlayer.playbackState == Player.STATE_BUFFERING) {
        Log.d(tag, "STATE_BUFFERING : " + playerNotificationService.currentPlayer.currentPosition)
        playerNotificationService.sendClientMetadata(PlayerState.BUFFERING)
      }
      if (playerNotificationService.currentPlayer.playbackState == Player.STATE_ENDED) {
        Log.d(tag, "STATE_ENDED")
        playerNotificationService.sendClientMetadata(PlayerState.ENDED)

        playerNotificationService.handlePlaybackEnded()
      }
      if (playerNotificationService.currentPlayer.playbackState == Player.STATE_IDLE) {
        Log.d(tag, "STATE_IDLE")
        playerNotificationService.sendClientMetadata(PlayerState.IDLE)
      }
    }

    if (events.contains(Player.EVENT_MEDIA_METADATA_CHANGED)) {
      Log.d(tag, "EVENT_MEDIA_METADATA_CHANGED ${playerNotificationService.getMediaPlayer()}")
    }
    if (events.contains(Player.EVENT_PLAYLIST_METADATA_CHANGED)) {
      Log.d(tag, "EVENT_PLAYLIST_METADATA_CHANGED ${playerNotificationService.getMediaPlayer()}")
    }
  }
}