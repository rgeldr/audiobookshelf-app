package com.audiobookshelf.app.player

import com.audiobookshelf.app.data.AudioTrack
import com.audiobookshelf.app.data.Book
import com.audiobookshelf.app.data.BookMetadata
import com.audiobookshelf.app.data.DeviceInfo
import com.audiobookshelf.app.data.PlaybackSession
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
  fun clampBookSeek_negativeBecomesZero() {
    assertEquals(0L, clampBookSeekMs(-1L, durationMs = 49_410_000L))
  }

  @Test
  fun clampBookSeek_pastDurationUsesDurationMinusTwoSeconds() {
    assertEquals(49_408_000L, clampBookSeekMs(49_410_001L, durationMs = 49_410_000L))
  }

  @Test
  fun clampBookSeek_inRangeUnchanged_singleAndMultiFile() {
    assertEquals(15_042_000L, clampBookSeekMs(15_042_000L, durationMs = 49_410_000L))
    assertEquals(0L, clampBookSeekMs(0L, durationMs = 7_200_000L))
    assertEquals(7_200_000L, clampBookSeekMs(7_200_000L, durationMs = 7_200_000L))
  }

  @Test
  fun bookAbsoluteSeek_doesNotAddTrackOffset() {
    val reportedBookPosition = 15_042_000L
    val trackStartOffset = 14_400_000L
    assertEquals(reportedBookPosition, clampBookSeekMs(reportedBookPosition, 49_410_000L))
    assertTrue(reportedBookPosition + trackStartOffset != reportedBookPosition)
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
  fun trackStartOffsetMsForPlayer_zeroWithoutConsultingSessionForSingleOrEmptyPlaylist() {
    val single = FakeTimelinePlayer(mediaItemCount = 1)
    assertEquals(0L, trackStartOffsetMsForPlayer(single.player, session = null))

    val empty = FakeTimelinePlayer(mediaItemCount = 0)
    assertEquals(0L, trackStartOffsetMsForPlayer(empty.player, session = null))
  }

  @Test
  fun trackStartOffsetMsForPlayer_readsPlayerIndexNotLateinitServicePlayer() {
    val metadata =
            BookMetadata(
                    "Book",
                    null,
                    null,
                    null,
                    mutableListOf(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    "Author",
                    null,
                    null,
                    null,
                    null
            )
    val tracks =
            mutableListOf(
                    AudioTrack(0, 0.0, 3600.0, "1", "file://1", "audio/mpeg", null, true, "f1", null),
                    AudioTrack(1, 3600.0, 7200.0, "2", "file://2", "audio/mpeg", null, true, "f2", null)
            )
    tracks.forEachIndexed { index, track -> track.index = index }
    val book = Book(metadata, null, emptyList(), null, emptyList(), tracks, null, null, null, null)
    val session =
            PlaybackSession(
                    "session-1",
                    "user",
                    "li-1",
                    null,
                    "book",
                    metadata,
                    DeviceInfo("dev", "Google", "Pixel", 34, "0.14.2-beta"),
                    emptyList(),
                    "Title",
                    "Author",
                    null,
                    book.duration ?: 0.0,
                    0,
                    1L,
                    2L,
                    0L,
                    tracks,
                    0.0,
                    null,
                    null,
                    null,
                    null,
                    "https://server",
                    "exo-player"
            )
    val fake = FakeTimelinePlayer(mediaItemCount = 2, currentMediaItemIndex = 1)
    assertEquals(3_600_000L, trackStartOffsetMsForPlayer(fake.player, session))
  }

  @Test
  fun bookDurationMsForMediaSession_usesWindowDurationWhenNotMultiTrack() {
    val fake = FakeTimelinePlayer(durationMs = 7_200_000L, mediaItemCount = 1)
    assertEquals(7_200_000L, bookDurationMsForMediaSession(fake.player, session = null))
  }

  @Test
  fun bookDurationMsForMediaSession_multiTrackWithoutSessionMatchesServiceGetDuration() {
    val fake = FakeTimelinePlayer(durationMs = 3_600_000L, mediaItemCount = 2)
    assertEquals(0L, bookDurationMsForMediaSession(fake.player, session = null))
  }

  @Test
  fun bookDurationMsForMediaSession_multiTrackUsesSessionTotal() {
    val session = twoTrackSession()
    val fake = FakeTimelinePlayer(durationMs = 3_600_000L, mediaItemCount = 2)
    assertEquals(10_800_000L, bookDurationMsForMediaSession(fake.player, session))
  }

  @Test
  fun trackStartOffsetMsForPlayer_multiTrackWithoutSessionIsZero() {
    val fake = FakeTimelinePlayer(mediaItemCount = 2, currentMediaItemIndex = 1)
    assertEquals(0L, trackStartOffsetMsForPlayer(fake.player, session = null))
  }

  private fun twoTrackSession(): PlaybackSession {
    val metadata =
            BookMetadata(
                    "Book",
                    null,
                    null,
                    null,
                    mutableListOf(),
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    "Author",
                    null,
                    null,
                    null,
                    null
            )
    val tracks =
            mutableListOf(
                    AudioTrack(0, 0.0, 3600.0, "1", "file://1", "audio/mpeg", null, true, "f1", null),
                    AudioTrack(1, 3600.0, 7200.0, "2", "file://2", "audio/mpeg", null, true, "f2", null)
            )
    tracks.forEachIndexed { index, track -> track.index = index }
    val book = Book(metadata, null, emptyList(), null, emptyList(), tracks, null, null, null, null)
    return PlaybackSession(
            "session-1",
            "user",
            "li-1",
            null,
            "book",
            metadata,
            DeviceInfo("dev", "Google", "Pixel", 34, "0.14.2-beta"),
            emptyList(),
            "Title",
            "Author",
            null,
            book.duration ?: 0.0,
            0,
            1L,
            2L,
            0L,
            tracks,
            0.0,
            null,
            null,
            null,
            null,
            "https://server",
            "exo-player"
    )
  }

}