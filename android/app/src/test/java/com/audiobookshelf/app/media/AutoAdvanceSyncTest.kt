package com.audiobookshelf.app.media

import com.audiobookshelf.app.data.BookMetadata
import com.audiobookshelf.app.data.DeviceInfo
import com.audiobookshelf.app.data.PlaybackSession
import com.audiobookshelf.app.player.scheduleAutoAdvanceAfterCompletion
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoAdvanceSyncTest {
  private fun openBookSession(sessionId: String, libraryItemId: String, title: String): PlaybackSession {
    val metadata =
            BookMetadata(
                    title,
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
    return PlaybackSession(
            sessionId,
            "user",
            libraryItemId,
            null,
            "book",
            metadata,
            DeviceInfo("dev", "Google", "Pixel", 34, "0.14.2-beta"),
            emptyList(),
            title,
            "Author",
            null,
            3808.0,
            0,
            1L,
            2L,
            0L,
            mutableListOf(),
            0.0,
            null,
            null,
            null,
            "cfg-1",
            "https://server",
            "exo-player"
    )
  }

  @Test
  fun staleSessionWithNewPlayerPositionIsDropped() {
    val bookA = openBookSession("0f4f2da9", "item-07-1", "07.1 Something Borrowed")
    val bookB = openBookSession("f7ce40b3", "item-07-2", "07.2 Teenage Bigfoot")
    assertTrue(shouldSkipProgressSyncDueToItemMismatch(bookA, bookB))
  }

  @Test
  fun savedProgressFallbackBlockedForStaleSessionAfterAdvance() {
    val bookA = openBookSession("0f4f2da9", "item-07-1", "07.1 Something Borrowed")
    val bookB = openBookSession("f7ce40b3", "item-07-2", "07.2 Teenage Bigfoot")
    assertFalse(shouldSendSavedProgressForCurrentPlayer(bookA, bookB))
  }

  @Test
  fun sameItemReopenedSessionAllowsSync() {
    val oldSession = openBookSession("f7ce40b3", "item-07-2", "07.2 Teenage Bigfoot")
    val newSession = openBookSession("13c70d13", "item-07-2", "07.2 Teenage Bigfoot")
    assertFalse(shouldSkipProgressSyncDueToItemMismatch(oldSession, newSession))
    assertTrue(shouldSendSavedProgressForCurrentPlayer(oldSession, newSession))
  }

  @Test
  fun autoAdvanceRunsCompletionSyncEvenWhenTimerStopped() {
    var finishedCalled = false
    var advanced = false
    scheduleAutoAdvanceAfterCompletion(
            onFinishedSync = { done ->
              finishedCalled = true
              done()
            },
            onAdvance = { advanced = true }
    )
    assertTrue(finishedCalled)
    assertTrue(advanced)
  }
}