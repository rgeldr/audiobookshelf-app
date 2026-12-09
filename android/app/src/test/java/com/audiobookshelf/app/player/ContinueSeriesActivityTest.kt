package com.audiobookshelf.app.player

import com.audiobookshelf.app.data.SeriesType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueSeriesActivityTest {
  @Test
  fun applySeriesPlayToLibraryRecordsEverySeriesAndDedupes() {
    var entries = emptyList<ContinueSeriesEntry>()
    entries =
            ContinueSeriesActivity.applySeriesPlayToLibrary(
                    entries,
                    "lib-1",
                    listOf("s1", "s2"),
                    "book-1",
                    100L
            )
    entries =
            ContinueSeriesActivity.applySeriesPlayToLibrary(
                    entries,
                    "lib-1",
                    listOf("s1"),
                    "book-2",
                    200L
            )
    assertEquals(2, entries.size)
    val byId = entries.associateBy { it.seriesId }
    assertEquals(200L, byId["s1"]!!.lastPlayedAt)
    assertEquals("book-2", byId["s1"]!!.lastLibraryItemId)
    assertEquals(100L, byId["s2"]!!.lastPlayedAt)
  }

  @Test
  fun applySeriesPlayToLibraryKeepsTheNewerPlay() {
    var entries =
            ContinueSeriesActivity.applySeriesPlayToLibrary(
                    emptyList(),
                    "lib-1",
                    listOf("s1"),
                    "newer",
                    500L
            )
    entries =
            ContinueSeriesActivity.applySeriesPlayToLibrary(
                    entries,
                    "lib-1",
                    listOf("s1", "s2"),
                    "older",
                    100L
            )
    val byId = entries.associateBy { it.seriesId }
    assertEquals(500L, byId["s1"]!!.lastPlayedAt)
    assertEquals("newer", byId["s1"]!!.lastLibraryItemId)
    assertEquals("older", byId["s2"]!!.lastLibraryItemId)
  }

  @Test
  fun playTargetUsesFallbackLibraryWhenTheSessionHasNoLibraryItem() {
    val target =
            ContinueSeriesActivity.playTarget(
                    mediaType = "book",
                    libraryId = null,
                    fallbackLibraryId = "lib-offline",
                    series = listOf(SeriesType("s1", "Series", "2"), SeriesType("s2", "Other", "1")),
                    libraryItemId = "local_book-9"
            )
    assertEquals("lib-offline", target!!.libraryId)
    assertEquals(listOf("s1", "s2"), target.seriesIds)
    assertEquals("book-9", target.libraryItemId)
  }

  @Test
  fun playTargetIgnoresPodcastsAndBooksWithoutSeries() {
    assertEquals(
            null,
            ContinueSeriesActivity.playTarget("podcast", "lib", "lib", listOf(SeriesType("s", "S", "1")), "book")
    )
    assertEquals(null, ContinueSeriesActivity.playTarget("book", null, null, listOf(SeriesType("s", "S", "1")), "book"))
    assertEquals(null, ContinueSeriesActivity.playTarget("book", "lib", null, emptyList(), "book"))
  }

  @Test
  fun seriesIdsFromBookSeriesReturnsDistinctIds() {
    assertTrue(ContinueSeriesActivity.seriesIdsFromBookSeries(null).isEmpty())
    val ids =
            ContinueSeriesActivity.seriesIdsFromBookSeries(
                    listOf(SeriesType("a", "A", "1"), SeriesType("b", "B", "2"))
            )
    assertEquals(listOf("a", "b"), ids)
  }
}