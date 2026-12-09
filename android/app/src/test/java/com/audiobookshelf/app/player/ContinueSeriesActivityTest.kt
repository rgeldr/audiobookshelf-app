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
  fun seriesIdsFromBookSeriesReturnsDistinctIds() {
    assertTrue(ContinueSeriesActivity.seriesIdsFromBookSeries(null).isEmpty())
    val ids =
            ContinueSeriesActivity.seriesIdsFromBookSeries(
                    listOf(SeriesType("a", "A", "1"), SeriesType("b", "B", "2"))
            )
    assertEquals(listOf("a", "b"), ids)
  }
}