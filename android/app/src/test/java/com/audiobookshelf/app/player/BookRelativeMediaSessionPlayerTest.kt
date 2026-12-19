package com.audiobookshelf.app.player

import com.google.android.exoplayer2.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun throwingOffset(): Long = throw IllegalStateException("trackStartOffsetMs should not run")

private fun throwingBookDuration(): Long = throw IllegalStateException("bookDurationMs should not run")

class BookRelativeMediaSessionPlayerTest {
  @Test
  fun multiTrack_reportsBookRelativePositionBufferAndDuration() {
    val fake =
            FakeTimelinePlayer(
                    positionMs = 642_000L,
                    bufferedMs = 800_000L,
                    durationMs = 3_600_000L,
                    mediaItemCount = 3
            )
    val wrapped =
            BookRelativeMediaSessionPlayer(
                    fake.player,
                    trackStartOffsetMs = { 14_400_000L },
                    bookDurationMs = { 49_410_000L }
            )

    assertEquals(15_042_000L, wrapped.currentPosition)
    assertEquals(15_200_000L, wrapped.bufferedPosition)
    assertEquals(49_410_000L, wrapped.duration)
    assertEquals(15_042_000L, wrapped.contentPosition)
    assertEquals(15_200_000L, wrapped.contentBufferedPosition)
    // Real player stays window-local so getCurrentTime() on the service does not double-add.
    assertEquals(642_000L, fake.player.currentPosition)
  }

  @Test
  fun multiTrack_invokesOffsetAndBookDurationProviders() {
    var offsetCalls = 0
    var durationCalls = 0
    val fake =
            FakeTimelinePlayer(
                    positionMs = 642_000L,
                    bufferedMs = 800_000L,
                    durationMs = 3_600_000L,
                    mediaItemCount = 3
            )
    val wrapped =
            BookRelativeMediaSessionPlayer(
                    fake.player,
                    trackStartOffsetMs = {
                      offsetCalls++
                      14_400_000L
                    },
                    bookDurationMs = {
                      durationCalls++
                      49_410_000L
                    }
            )

    assertEquals(15_042_000L, wrapped.currentPosition)
    assertEquals(15_200_000L, wrapped.bufferedPosition)
    assertEquals(49_410_000L, wrapped.duration)
    assertEquals(15_042_000L, wrapped.contentPosition)
    assertEquals(15_200_000L, wrapped.contentBufferedPosition)
    assertEquals(4, offsetCalls)
    assertEquals(1, durationCalls)
  }

  @Test
  fun singleTrack_timelineReadsDoNotInvokeOffsetOrBookDurationProviders() {
    val fake =
            FakeTimelinePlayer(
                    positionMs = 3_600_000L,
                    bufferedMs = 3_800_000L,
                    durationMs = 7_200_000L,
                    mediaItemCount = 1
            )
    val wrapped =
            BookRelativeMediaSessionPlayer(fake.player, ::throwingOffset, ::throwingBookDuration)

    assertEquals(3_600_000L, wrapped.currentPosition)
    assertEquals(3_800_000L, wrapped.bufferedPosition)
    assertEquals(7_200_000L, wrapped.duration)
    assertEquals(3_600_000L, wrapped.contentPosition)
    assertEquals(3_800_000L, wrapped.contentBufferedPosition)
  }

  @Test
  fun emptyPlaylist_timelineReadsDoNotInvokeOffsetOrBookDurationProviders() {
    val fake =
            FakeTimelinePlayer(
                    positionMs = 1_000L,
                    bufferedMs = 2_000L,
                    durationMs = 5_000L,
                    mediaItemCount = 0
            )
    val wrapped =
            BookRelativeMediaSessionPlayer(fake.player, ::throwingOffset, ::throwingBookDuration)

    assertEquals(1_000L, wrapped.currentPosition)
    assertEquals(2_000L, wrapped.bufferedPosition)
    assertEquals(5_000L, wrapped.duration)
    assertEquals(1_000L, wrapped.contentPosition)
    assertEquals(2_000L, wrapped.contentBufferedPosition)
  }

  @Test
  fun singleTrack_passesThroughWindowTimeline() {
    val fake =
            FakeTimelinePlayer(
                    positionMs = 3_600_000L,
                    bufferedMs = 3_800_000L,
                    durationMs = 7_200_000L,
                    mediaItemCount = 1
            )
    val wrapped =
            BookRelativeMediaSessionPlayer(
                    fake.player,
                    trackStartOffsetMs = { 99_000L },
                    bookDurationMs = { 49_410_000L }
            )

    assertEquals(3_600_000L, wrapped.currentPosition)
    assertEquals(3_800_000L, wrapped.bufferedPosition)
    assertEquals(7_200_000L, wrapped.duration)
  }

  @Test
  fun emptyPlaylist_doesNotApplyBookTimeline() {
    val fake = FakeTimelinePlayer(positionMs = 1_000L, bufferedMs = 2_000L, durationMs = 5_000L, mediaItemCount = 0)
    val wrapped = BookRelativeMediaSessionPlayer(fake.player, { 9_000L }, { 99_000L })
    assertEquals(1_000L, wrapped.currentPosition)
    assertEquals(2_000L, wrapped.bufferedPosition)
    assertEquals(5_000L, wrapped.duration)
  }

  @Test
  fun playbackSpeed_delegatesToRealPlayer() {
    val fake = FakeTimelinePlayer(speed = 1.25f)
    val wrapped = BookRelativeMediaSessionPlayer(fake.player, { 0L }, { 0L })
    assertEquals(1.25f, wrapped.playbackParameters.speed, 0.001f)
  }

  @Test
  fun seekTo_isNotRemapped_wrapperDoesNotOverrideSeek() {
    val fake = FakeTimelinePlayer(mediaItemCount = 3, positionMs = 642_000L)
    val wrapped = BookRelativeMediaSessionPlayer(fake.player, { 14_400_000L }, { 49_410_000L })
    wrapped.seekTo(100_000L)
    assertEquals(100_000L, fake.lastSeekPositionMs)
    assertNull(fake.lastSeekMediaItemIndex)
  }

  @Test
  fun wrapPlayerForMediaSession_returnsWrapperAroundRealPlayer() {
    val fake = FakeTimelinePlayer(mediaItemCount = 2)
    val wrapped = wrapPlayerForMediaSession(fake.player, { 0L }, { C.TIME_UNSET })
    assertTrue(wrapped is BookRelativeMediaSessionPlayer)
  }

  @Test
  fun wrapPlayerForMediaSession_emptyPlaylist_connectorReadsDoNotInvokeProviders() {
    val fake =
            FakeTimelinePlayer(
                    positionMs = 0L,
                    bufferedMs = 0L,
                    durationMs = C.TIME_UNSET,
                    mediaItemCount = 0
            )
    val wrapped =
            wrapPlayerForMediaSession(fake.player, ::throwingOffset, ::throwingBookDuration)

    // MediaSessionConnector.setPlayer -> invalidateMediaSessionPlaybackState reads these.
    assertEquals(0L, wrapped.bufferedPosition)
    assertEquals(0L, wrapped.currentPosition)
    assertEquals(C.TIME_UNSET, wrapped.duration)
    assertEquals(0L, wrapped.contentPosition)
    assertEquals(0L, wrapped.contentBufferedPosition)
  }

  @Test
  fun wrapWithPlayerScopedHelpers_emptyPlaylistDoesNotNeedLateinitCurrentPlayer() {
    val fake =
            FakeTimelinePlayer(
                    positionMs = 0L,
                    bufferedMs = 0L,
                    durationMs = C.TIME_UNSET,
                    mediaItemCount = 0
            )
    val wrapped =
            wrapPlayerForMediaSession(
                    fake.player,
                    trackStartOffsetMs = { trackStartOffsetMsForPlayer(fake.player, session = null) },
                    bookDurationMs = { bookDurationMsForMediaSession(fake.player, session = null) }
            )

    assertEquals(0L, wrapped.bufferedPosition)
    assertEquals(0L, wrapped.currentPosition)
    assertEquals(C.TIME_UNSET, wrapped.duration)
  }
}