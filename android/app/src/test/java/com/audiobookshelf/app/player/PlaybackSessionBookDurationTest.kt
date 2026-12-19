package com.audiobookshelf.app.player

import com.audiobookshelf.app.data.AudioTrack
import com.audiobookshelf.app.data.Book
import com.audiobookshelf.app.data.BookMetadata
import com.audiobookshelf.app.data.DeviceInfo
import com.audiobookshelf.app.data.PlaybackSession
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackSessionBookDurationTest {
  @Test
  fun totalDurationMs_isSumOfTrackDurationsInMilliseconds() {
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
    assertEquals((10_800.0 * 1000).toLong(), session.totalDurationMs)
  }
}