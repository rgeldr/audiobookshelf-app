package com.audiobookshelf.app.player

import android.content.Context
import com.audiobookshelf.app.data.Book
import com.audiobookshelf.app.data.BookMetadata
import com.audiobookshelf.app.data.PlaybackSession
import com.audiobookshelf.app.data.SeriesType
import org.json.JSONArray
import org.json.JSONObject

data class ContinueSeriesEntry(
        val seriesId: String,
        val lastPlayedAt: Long,
        val lastLibraryItemId: String
)

data class SeriesPlayTarget(
        val libraryId: String,
        val seriesIds: List<String>,
        val libraryItemId: String
)

/** Persists home Continue Series play activity in Capacitor Preferences storage. */
object ContinueSeriesActivity {
  const val STORAGE_KEY = "continueSeriesActivity"
  private val writeLock = Any()

  fun seriesIdsFromBookSeries(series: List<SeriesType>?): List<String> {
    if (series.isNullOrEmpty()) return emptyList()
    return series.mapNotNull { it.id.takeIf { id -> id.isNotEmpty() } }.distinct()
  }

  fun applySeriesPlayToLibrary(
          entries: List<ContinueSeriesEntry>,
          libraryId: String,
          seriesIds: List<String>,
          libraryItemId: String,
          playedAt: Long
  ): List<ContinueSeriesEntry> {
    if (libraryId.isEmpty() || seriesIds.isEmpty()) return entries
    val mutable = entries.toMutableList()
    for (seriesId in seriesIds) {
      val next = ContinueSeriesEntry(seriesId, playedAt, libraryItemId)
      val idx = mutable.indexOfFirst { it.seriesId == seriesId }
      if (idx >= 0) {
        if (playedAt >= mutable[idx].lastPlayedAt) mutable[idx] = next
      } else mutable.add(next)
    }
    return mutable
  }

  fun applySeriesPlay(
          state: JSONObject,
          libraryId: String,
          seriesIds: List<String>,
          libraryItemId: String,
          playedAt: Long
  ): JSONObject {
    if (libraryId.isEmpty() || seriesIds.isEmpty()) return state
    val byLibrary =
            if (state.has("byLibrary")) state.getJSONObject("byLibrary")
            else JSONObject().also { state.put("byLibrary", it) }
    val existing = jsonArrayToEntries(byLibrary.optJSONArray(libraryId))
    val updated = applySeriesPlayToLibrary(existing, libraryId, seriesIds, libraryItemId, playedAt)
    byLibrary.put(libraryId, entriesToJsonArray(updated))
    return state
  }

  fun playTarget(
          mediaType: String,
          libraryId: String?,
          fallbackLibraryId: String?,
          series: List<SeriesType>?,
          libraryItemId: String?
  ): SeriesPlayTarget? {
    if (mediaType != "book") return null
    val resolvedLibrary = libraryId?.takeIf { it.isNotEmpty() } ?: fallbackLibraryId?.takeIf { it.isNotEmpty() } ?: return null
    val seriesIds = seriesIdsFromBookSeries(series)
    if (seriesIds.isEmpty()) return null
    val itemId = libraryItemId?.removePrefix("local_")?.takeIf { it.isNotEmpty() } ?: return null
    return SeriesPlayTarget(resolvedLibrary, seriesIds, itemId)
  }

  fun record(
          context: Context,
          libraryId: String,
          seriesIds: List<String>,
          libraryItemId: String,
          playedAt: Long = System.currentTimeMillis()
  ) {
    if (libraryId.isEmpty() || seriesIds.isEmpty() || libraryItemId.isEmpty()) return
    synchronized(writeLock) {
      val prefs = context.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE)
      val raw = prefs.getString(STORAGE_KEY, null)
      var state = if (raw.isNullOrEmpty()) JSONObject().put("byLibrary", JSONObject()) else JSONObject(raw)
      if (!state.has("byLibrary")) state.put("byLibrary", JSONObject())
      state = applySeriesPlay(state, libraryId, seriesIds, libraryItemId, playedAt)
      prefs.edit().putString(STORAGE_KEY, state.toString()).commit()
    }
  }

  fun recordFromPlaybackSession(context: Context, session: PlaybackSession) {
    val fallback = context.getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE).getString("lastLibraryId", null)
    val target =
            playTarget(
                    mediaType = session.mediaType,
                    libraryId = session.libraryId?.takeIf { it.isNotEmpty() } ?: session.libraryItem?.libraryId,
                    fallbackLibraryId = fallback,
                    series = seriesOnSession(session),
                    libraryItemId = session.libraryItemId
            ) ?: return
    record(context, target.libraryId, target.seriesIds, target.libraryItemId)
  }

  private fun seriesOnSession(session: PlaybackSession): List<SeriesType>? {
    val fromMetadata = (session.mediaMetadata as? BookMetadata)?.series
    if (!fromMetadata.isNullOrEmpty()) return fromMetadata
    val fromItem = ((session.libraryItem?.media as? Book)?.metadata as? BookMetadata)?.series
    if (!fromItem.isNullOrEmpty()) return fromItem
    return ((session.localLibraryItem?.media as? Book)?.metadata as? BookMetadata)?.series
  }

  private fun jsonArrayToEntries(array: JSONArray?): List<ContinueSeriesEntry> {
    if (array == null) return emptyList()
    val out = mutableListOf<ContinueSeriesEntry>()
    for (i in 0 until array.length()) {
      val row = array.getJSONObject(i)
      out.add(
              ContinueSeriesEntry(
                      row.optString("seriesId"),
                      row.optLong("lastPlayedAt"),
                      row.optString("lastLibraryItemId")
              )
      )
    }
    return out
  }

  private fun entriesToJsonArray(entries: List<ContinueSeriesEntry>): JSONArray {
    val array = JSONArray()
    entries.forEach { entry ->
      array.put(
              JSONObject()
                      .put("seriesId", entry.seriesId)
                      .put("lastPlayedAt", entry.lastPlayedAt)
                      .put("lastLibraryItemId", entry.lastLibraryItemId)
      )
    }
    return array
  }
}