# Plan: Android Auto listen-time shows track progress on a book-length timeline

**Status:** Plan merged as the design source; implementation is on stacked PR `cursor/android-auto-playback-time-impl-32b7` (stacked on this docs PR).

**Decisions (Jason, 2026-12-19):** Jason replied **Default** — all seven open recommendations below are **accepted** (book-relative session timeline, `ForwardingPlayer` on the connector only, multi-file podcasts included, book-relative buffered position, Exo first without blocking on Cast, book-absolute `onSeekTo` in the same PR as the position fix, no wrapper `seekTo` override).

**Repo:** `rgeldr/audiobookshelf-app` (fork of `advplyr/audiobookshelf-app`). **Scope:** Android native playback surfaces that read `MediaSessionCompat` / ExoPlayer 2.18.7 (`PlayerNotificationService`, `MediaSessionConnector`, `MediaSessionCallback`).

**Reporter symptom (Jason, Dec 19):** On Android Auto while playing *Dresden Files 10 – Small Favor* (Jason listens to a mix of multi-file MP3 and single-file M4B at **1.25×**), the UI shows **`10:42 / 13:43:09`** with the scrubber near the start, even though he is further into the book. Elapsed time looks like **current file or chapter**; total duration looks like **full book**.

This review checked every path, symbol, and line below against `master` at `6bec7235` and against ExoPlayer **2.18.7** `MediaSessionConnector` / `ForwardingPlayer` sources.

---

## Assumptions

1. The photo’s **13:43:09** is the whole-book length. **10:42** is consistent with elapsed time inside the current audio **file** (ExoPlayer window), not with whole-book position.
2. Jason’s “file or chapter” wording is resolved by the player layout: multi-file books are one ExoPlayer window per `AudioTrack`. Chapters inside a single M4B do **not** create extra windows, so a single-file M4B should already show book time.
3. The book in the photo is multi-file. That is inferred from the code path, not confirmed from the library item. If that copy is a single M4B, this root cause does not explain the photo and implementation should stop and re-check.
4. Whole-book elapsed/total is the intended Android Auto, lock-screen, and notification timeline, matching the in-app player (`getCurrentTime()` / `getDuration()`).
5. No chapter-vs-book progress setting exists for this display. `DeviceSettings` (`DeviceClasses.kt` lines 151–176) has no such flag.

---

## Root cause (confirmed in code)

Android Auto draws one progress bar from two session fields:

| Field | Who publishes it | What it contains today for a multi-file book |
| --- | --- | --- |
| Total duration | `METADATA_KEY_DURATION` on `MediaMetadataCompat` | **Whole book** (`PlaybackSession.totalDurationMs`) |
| Elapsed position | `PlaybackStateCompat` position | **Current window** (`Player.getCurrentPosition()`) |

`PlaybackStateCompat` does **not** carry duration. The connector’s default metadata provider would publish the current window’s `player.getDuration()`, but this app replaces that provider, so the total stays book-length while the position stays file-local. That is the `10:42 / 13:43:09` mismatch. The scrubber sitting near the start is the same mismatch: 10:42 is about 1% of 13:43:09.

### Book-total metadata

```73:75:android/app/src/main/java/com/audiobookshelf/app/data/PlaybackSession.kt
  @get:JsonIgnore
  val totalDurationMs
    get() = (getTotalDuration() * 1000L).toLong()
```

```152:156:android/app/src/main/java/com/audiobookshelf/app/data/PlaybackSession.kt
  fun getTotalDuration(): Double {
    var total = 0.0
    audioTracks.forEach { total += it.duration }
    return total
  }
```

```241:241:android/app/src/main/java/com/audiobookshelf/app/data/PlaybackSession.kt
                      .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, totalDurationMs)
```

The connector is told to use that builder, and to ignore the `Player` argument:

```357:363:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
    mediaSessionConnector = MediaSessionConnector(mediaSession)
    // Without this, the connector's default metadata provider rebuilds metadata from the
    // player's own state on media item transitions/timeline changes, dropping the cover art
    // bitmap that PlaybackSession.resolveCoverBitmapAsync resolves separately.
    mediaSessionConnector.setMediaMetadataProvider { _ ->
      currentPlaybackSession?.getMediaMetadataCompat(ctx) ?: MediaMetadataCompat.Builder().build()
    }
```

ExoPlayer 2.18.7 `DefaultMediaMetadataProvider.getMetadata` writes `METADATA_KEY_DURATION` from `player.getDuration()` (current window). The override above is why Android Auto’s **total** is the book, not the current file.

### Track-local ExoPlayer timeline for multi-file books

`preparePlayer` builds one `MediaItem` per `AudioTrack` (`PlaybackSession.getMediaItems`, lines 318–337). For more than one item it adds the rest and seeks by **window index + offset inside that window**:

```617:630:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
      if (mediaItems.size > 1) {
        currentPlayer.addMediaItems(mediaItems.subList(1, mediaItems.size))
        Log.d(tag, "currentPlayer total media items ${currentPlayer.mediaItemCount}")

        val currentTrackIndex = playbackSession.getCurrentTrackIndex()
        val currentTrackTime = playbackSession.getCurrentTrackTimeMs()
        Log.d(
                tag,
                "currentPlayer current track index $currentTrackIndex & current track time $currentTrackTime"
        )
        currentPlayer.seekTo(currentTrackIndex, currentTrackTime)
      } else {
        currentPlayer.seekTo(playbackSession.currentTimeMs)
      }
```

This `mediaItems.size > 1` branch runs for local, direct-play, **and** HLS. HLS is a single window only when the session actually has one media item. The display bug follows `mediaItemCount > 1`, not the play method.

The connector is attached to the raw player:

```461:463:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
    playerNotificationManager.setPlayer(mPlayer)

    mediaSessionConnector.setPlayer(mPlayer)
```

ExoPlayer 2.18.7 `MediaSessionConnector.invalidateMediaSessionPlaybackState` publishes:

- position = `player.getCurrentPosition()` (current window only)
- buffered position = `player.getBufferedPosition()` (current window only)
- playback speed = `player.getPlaybackParameters().speed` while `player.isPlaying()`, else `0`

It never adds `AudioTrack.startOffset`.

### In-app UI already uses book-relative time

```1139:1155:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
  fun getCurrentTrackStartOffsetMs(): Long {
    return if (currentPlayer.mediaItemCount > 1) {
      val windowIndex = currentPlayer.currentMediaItemIndex
      val currentTrackStartOffset = currentPlaybackSession?.getTrackStartOffsetMs(windowIndex) ?: 0L
      currentTrackStartOffset
    } else {
      0
    }
  }

  fun getCurrentTime(): Long {
    return currentPlayer.currentPosition + getCurrentTrackStartOffsetMs()
  }

  fun getCurrentTimeSeconds(): Double {
    return getCurrentTime() / 1000.0
  }
```

```1171:1173:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
  fun getDuration(): Long {
    return currentPlaybackSession?.totalDurationMs ?: 0L
  }
```

```1749:1752:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
  fun sendClientMetadata(playerState: PlayerState) {
    val duration = currentPlaybackSession?.getTotalDuration() ?: 0.0
    clientEventEmitter?.onMetadata(PlaybackMetadata(duration, getCurrentTimeSeconds(), playerState))
  }
```

`getCurrentTime()` is the book position the phone UI already shows. The media session does not use it.

`getBufferedTime()` (lines 1157–1165) applies the same offset, and it is **`private`**. A session wrapper cannot call it until that visibility changes or the math moves to a shared helper.

### Who actually handles seeks, skip, and jumps

`MediaSessionConnector` sets its own session callback in its constructor. This app then replaces that callback:

```433:433:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
    mediaSession.setCallback(MediaSessionCallback(this))
```

`MediaSessionConnector.setPlayer` (2.18.7) adds a player listener and refreshes state. It does **not** set the session callback again. The live transport callback is therefore `MediaSessionCallback`, which matches the comments on the custom-action providers (`PlayerNotificationService.kt` lines 2840–2843: custom-action handling “does not appear to ever get called” on the provider; `MediaSessionCallback.onCustomAction` handles it).

So Android Auto / lock-screen commands land here:

| Command | Handler | Timeline today |
| --- | --- | --- |
| Scrub / `onSeekTo(pos)` | `MediaSessionCallback` lines 87–90 | `seekPlayer(getCurrentTrackStartOffsetMs() + pos)` — treats `pos` as **offset inside the current file** |
| Fast forward / rewind | `onFastForward` / `onRewind` → `jumpForward` / `jumpBackward` → `seekForward` / `seekBackward` (lines 1667–1681) | Already book-relative via `getCurrentTime()` |
| Skip next / previous (including custom skip actions, lines 276–277) | `skipToNext` / `skipToPrevious` (lines 1659–1664) | `currentPlayer.seekToNext()` / `seekToPrevious()` — next/previous **file** |
| Speed | `setPlaybackSpeed` (lines 1683–1688) | Sets `currentPlayer` speed; connector republishes it |

```87:90:android/app/src/main/java/com/audiobookshelf/app/player/MediaSessionCallback.kt
  override fun onSeekTo(pos: Long) {
    val currentTrackStartOffset = playerNotificationService.getCurrentTrackStartOffsetMs()
    playerNotificationService.seekPlayer(currentTrackStartOffset + pos)
  }
```

`seekPlayer` already expects **book-absolute** milliseconds:

```1636:1657:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
  fun seekPlayer(time: Long) {
    ResumePauseClock.markUserSeek()
    var timeToSeek = time
    Log.d(tag, "seekPlayer mediaCount = ${currentPlayer.mediaItemCount} | $timeToSeek")
    if (timeToSeek < 0) {
      Log.w(tag, "seekPlayer invalid time $timeToSeek - setting to 0")
      timeToSeek = 0L
    } else if (timeToSeek > getDuration()) {
      Log.w(tag, "seekPlayer invalid time $timeToSeek - setting to MAX - 2000")
      timeToSeek = getDuration() - 2000L
    }

    if (currentPlayer.mediaItemCount > 1) {
      currentPlaybackSession?.currentTime = timeToSeek / 1000.0
      val newWindowIndex = currentPlaybackSession?.getCurrentTrackIndex() ?: 0
      val newTimeOffset = currentPlaybackSession?.getCurrentTrackTimeMs() ?: 0
      Log.d(tag, "seekPlayer seekTo $newWindowIndex | $newTimeOffset")
      currentPlayer.seekTo(newWindowIndex, newTimeOffset)
    } else {
      currentPlayer.seekTo(timeToSeek)
    }
  }
```

**Seek pairing:** today the published position is file-local, and `onSeekTo` adds the current file’s start offset. A client that scrubs to the displayed position stays inside the current file. That is consistent with the broken display, and it cannot scrub into another file by book time. After the published position becomes book-relative, the same `onSeekTo` would add the offset a second time. The display fix and the `onSeekTo` change have to ship together.

`allowSeekingOnMediaControls` (`PlayerNotificationService.setMediaSessionConnectorPlaybackActions`, lines 678–690; default `false` in `DeviceSettings.default()`) only controls whether `ACTION_SEEK_TO` is advertised. It does not change the published position. The elapsed/total mismatch is visible either way.

### When the bug appears

| Layout | `mediaItemCount` | Session position | Session duration (metadata) | Result |
| --- | --- | --- | --- | --- |
| Multi-file MP3, local or direct play | **> 1** | File-local | Book total | **Broken** |
| Multi-file session that also takes the HLS branch | **> 1** | File-local | Book total | **Broken** (same `mediaItemCount` rule) |
| Single-file M4B, including internal chapters | **1** | Book position (`getCurrentTrackStartOffsetMs()` is 0) | Book total | **OK** |
| HLS / transcode with one media item | **1** | Book position | Book total | **OK** |
| Podcast episode with one file | **1** | Episode position | Episode total | **OK** |
| Podcast episode with multiple files | **> 1** | File-local | Episode total | **Broken**, same rule |

Chapters on a single M4B are used by skip/rewind helpers (`getCurrentBookChapter`, `getEndTimeOfChapterOrTrack`). They are not ExoPlayer windows, so they do not reset Android Auto’s elapsed time.

**Playback speed (1.25×):** the connector publishes speed on `PlaybackStateCompat`. Clients interpolate from the published position using that speed. A wrong base position stays wrong at 1.25×; the speed value itself does not create the file-vs-book mismatch. Content time should still advance at 1.25× once the base position is book-relative. Pause publishes speed `0`, so the displayed time should freeze.

**Lock screen / notification:** `PlayerNotificationManager` is built with `setUseChronometer(false)` (line 344) and `setMediaSessionToken` (line 340). The notification description reads the media controller (`AbMediaDescriptionAdapter`). Lock-screen and Auto both read the same `MediaSessionCompat` metadata + playback state, so both show this bug, and both pick up a session-position fix. The notification manager can stay on the real `mPlayer`.

**Cast:** `preparePlayer` loads Cast with track index and **track-local** `startTime` (lines 641–655). `CastPlayer.getCurrentPosition()` returns `remoteMediaClient.approximateStreamPosition` (line 783), which is the current queue item’s stream position. The same connector is attached on Cast switch (`preparePlayer` line 516, `switchToPlayer` lines 1087 and 1093). Cast + multi-file is the same class of mismatch; it is not required to block the ExoPlayer fix (decision 5).

**Confidence:** **High** for multi-file ExoPlayer playback, which matches `10:42 / 13:43:09`. **Not applicable** to a single-file M4B of the same title. **Medium** for Cast until a device check.

---

## Success criteria (implementation PR)

1. Android Auto, mid-book on a **multi-file** audiobook, shows elapsed/total matching the in-app book time, and the scrubber matches that fraction.
2. A session seek (`onSeekTo`) to a book timestamp lands there, including across a file boundary. A seek to the currently displayed position does not jump by the current file’s start offset.
3. Lock screen shows the same elapsed/total as Android Auto.
4. Single-file M4B (with chapters) and single-item HLS stay unchanged.
5. Fast-forward, rewind, skip next/previous, pause/resume, and 1.25× playback keep their current book-relative or per-file behavior; only the published session timeline and the paired seek mapping change.
6. Progress sync still uses `getCurrentTimeSeconds()`. No `MediaProgressSyncer` contract change.
7. `./gradlew :app:testDebugUnitTest` is green. Every new or changed Kotlin behavior has a unit test that failed before the production change.
8. `currentPlayer` remains the real ExoPlayer or Cast player. Book-relative values are applied only on the player instance given to `MediaSessionConnector`.

---

## Standing rules (implementation PR)

1. **Karpathy guidelines** (`.cursor/rules/karpathy-guidelines.mdc`): explicit assumptions; smallest diff; no drive-by refactors.
2. **TDD:** a failing unit test before each production change.
3. Unit tests for all new and changed Kotlin. This repo’s unit tests are plain JUnit (`android/app/src/test`). There is no Robolectric dependency. Do not add Robolectric for this fix. Do not call `getMediaMetadataCompat` from a JVM unit test; it needs a `Context`.
4. **`/review-bugbot`** on the implementation PR. It is not available in this cloud session; the implementation PR should say the review was manual if that is still true.
5. GitHub **Build APK** (`.github/workflows/build-apk.yml`) runs `assembleDebug`. It does not run `testDebugUnitTest`. Unit tests still have to be run and reported on the implementation PR. Docs-only PRs may show no check runs on this fork.

**Out of scope:** iOS, Vue player UI, server APIs, Media3 migration, version bump, changing skip-next/previous from per-file to per-chapter, Cast unless decision 5 is overridden.

---

## Recommended fix (surgical)

Keep `METADATA_KEY_DURATION` as the book total.

Make only the player instance attached to `MediaSessionConnector` report book-relative position (and duration/buffer, decisions 1 and 4) when `mediaItemCount > 1`. Leave `PlayerNotificationManager` and `currentPlayer` on the real player.

### `ForwardingPlayer` wrapper (ExoPlayer 2.18.7 has this class)

Add `BookRelativeMediaSessionPlayer` extending `ForwardingPlayer`:

- `getCurrentPosition()` → book position, same rule as `getCurrentTime()`: window position + current track start offset when `mediaItemCount > 1`, otherwise the window position.
- `getDuration()` → book total when using the book timeline (decision 1). The custom metadata provider ignores the player, so Auto’s total does not depend on this, but the connector player should not report a shorter window duration than the published position.
- `getBufferedPosition()` → book-relative buffer when using the book timeline (decision 4). Requires exposing the existing `getBufferedTime()` math.
- Do **not** override `seekTo` on the wrapper (decision 7). Seeks arrive at `MediaSessionCallback.onSeekTo`, which calls `seekPlayer` on the service. The wrapper is the connector’s read model.
- Delegate speed, play state, and everything else to the real player so interpolation stays correct.

Wire the wrapper at every `mediaSessionConnector.setPlayer(...)` call:

- `initializeMPlayer` line 463 (`mPlayer`)
- `preparePlayer` line 516 (`castPlayer`)
- `switchToPlayer` lines 1087 and 1093

`playerNotificationManager.setPlayer` stays on the real player (lines 461, 517, 1088, 1094).

**`currentPlayer` must stay the real player.** `getCurrentTime()` reads `currentPlayer.currentPosition` and adds the track offset. If `currentPlayer` became the wrapper, the offset would be added twice and in-app time, sync, and jumps would all break.

**Rejected for this bug:** `ConcatenatingMediaSource` / one window for the whole book. That changes streaming, buffering, and error handling far beyond the session timeline.

### `onSeekTo`

In the same implementation change as the position fix:

```kotlin
override fun onSeekTo(pos: Long) {
  playerNotificationService.seekPlayer(pos)
}
```

`seekPlayer` already clamps and, for `mediaItemCount > 1`, converts book time into window index + in-file offset.

Today, before that change, `onSeekTo` adding the track offset is the matching behavior for a file-local published position. Do not change `onSeekTo` in isolation.

### Cast

Ship the ExoPlayer session fix first. On Cast switch, attach the same wrapper only if the wrapper’s book-timeline rule can read Cast’s current item index and item-local position. `CastPlayer.getCurrentMediaItemIndex()` exists (line 774). If QA shows Cast still file-local, fix that in a follow-up rather than blocking this bug (decision 5).

---

## TDD implementation plan (ordered)

Each step: **write a failing test → implement → green → commit.**

Use plain JUnit and small fakes, same style as `ResumeRewindTest.kt`. No Robolectric.

### Step 0 — Pure timeline helpers

**New file:** `android/app/src/main/java/com/audiobookshelf/app/player/BookMediaSessionTimeline.kt`

- `useBookTimeline(mediaItemCount: Int): Boolean` → `mediaItemCount > 1`
- `bookRelativePositionMs(windowPositionMs: Long, trackStartOffsetMs: Long, mediaItemCount: Int): Long`
- `bookRelativeBufferedMs(...)` with the same rule
- `sessionSeekTargetMs(reportedPositionMs: Long): Long` → the book-absolute seek target once the session publishes book time (identity). Keep this function so the seek contract is tested without constructing `MediaSessionCallback`.

**Tests:** `android/app/src/test/java/com/audiobookshelf/app/player/BookMediaSessionTimelineTest.kt` — write these first and watch them fail.

| Case | Input | Expected |
| --- | --- | --- |
| Multi-file mid-book | window `642_000`, offset `14_400_000`, count `3` | position `15_042_000` |
| Multi-file start of later file | window `0`, offset `14_400_000`, count `3` | position `14_400_000` (must not stay `0`) |
| Single-file M4B | window `3_600_000`, offset ignored, count `1` | `3_600_000` |
| Single-file chapter boundary | same as single-file; chapters are not an input | unchanged |
| Count `1` ignores a stale offset | window `5_000`, offset `99_000`, count `1` | `5_000` |
| Seek target | reported `15_042_000` | `15_042_000` (no added offset) |
| Seek to `0` | reported `0` | `0` |

### Step 1 — Wrapper read model

**Test first:** `BookRelativeMediaSessionPlayerTest.kt` with a fake delegate `Player` (or a tiny stub). Assert:

- count `> 1`: `getCurrentPosition()` is book-relative; `getDuration()` is book total; buffered position is book-relative if decision 4 is accepted
- count `== 1`: position, duration, and buffer pass through
- `getPlaybackParameters().speed` is the delegate speed (`1.25f` case)
- wrapper `seekTo` is **not** given book-timeline behavior (delegate seek remains window-local) so a mistaken connector seek cannot silently change meaning — session seeks stay on `MediaSessionCallback`

**Implement:** `BookRelativeMediaSessionPlayer.kt`. Pass position/offset/count/duration in through a narrow provider so the test does not construct `PlayerNotificationService`.

### Step 2 — Attach the wrapper only to the connector

**Test first:** a package-level function, e.g. `mediaSessionPlayer(realPlayer, timeline): Player`, returns the wrapper. A second assertion documents that book-time helpers must keep reading the real player: `realWindowPosition + offset`, not `wrapperPosition + offset`.

**Implement:** the four `mediaSessionConnector.setPlayer` sites use the wrapper. `currentPlayer` and `playerNotificationManager.setPlayer` stay on the real player. Widen or relocate `getBufferedTime()` only if the wrapper needs it.

**Manual check:** `adb shell dumpsys media_session` (or Android Auto) shows playback-state position ≈ `getCurrentTime()` during multi-file play, and metadata duration still equals the book total.

### Step 3 — Pair `onSeekTo` with the new timeline

**Test first:** extend `BookMediaSessionTimelineTest` (or `MediaSessionSeekTest.kt`) so the seek mapping used by `onSeekTo` is book-absolute. Include:

| Edge | Expect |
| --- | --- |
| Seek to `0` | `seekPlayer(0)` → first file, offset 0 |
| Seek across a file boundary | `seekPlayer` sets session `currentTime` and seeks that window |
| Seek past the end | existing clamp to `getDuration() - 2000` |
| Seek while published position is book-relative | target equals the scrub position, not scrub position + current file start |

**Implement:** `MediaSessionCallback.onSeekTo` calls `seekPlayer(pos)` only.

Do this in the same implementation PR as Step 2. Shipping Step 2 without Step 3 makes scrubbing jump forward by the current file start.

### Step 4 — Metadata duration stays the book total

**Test first:** construct a `PlaybackSession` with two tracks (see the constructor pattern in `DeviceDataStoreTest.kt`) and assert `totalDurationMs` is the sum of track durations in milliseconds. Do not call `getMediaMetadataCompat` in the JVM test.

**Implement:** no metadata production change. This test locks the duration half of the Auto display.

### Step 5 — Speed, pause, file change, jumps, skip

**Unit tests:**

- Wrapper speed `1.25f` is visible to the connector (`getPlaybackParameters`).
- After a fake window change (index 0 → 1), book position equals the new file’s start offset, not `0`.
- `useBookTimeline(1)` stays false so M4B position is the window position across a chapter boundary.

**Do not change** `jumpForward`, `jumpBackward`, `skipToNext`, or `skipToPrevious`. Add regression tests only if those functions are edited. They are not part of this fix:

- jumps already call `seekPlayer(getCurrentTime() ± jump)`
- skip already moves by ExoPlayer media item (`seekToNext` / `seekToPrevious`)

**Manual QA:**

| Scenario | Assert |
| --- | --- |
| Multi-file MP3, mid-book, local and direct play | Auto elapsed ≈ in-app book time; total is book length |
| Multi-file scrub to a later file | Playback lands at that book time |
| Multi-file scrub to the time currently displayed | No jump by the current file start |
| Single-file M4B with chapters | Unchanged; crossing a chapter does not reset elapsed time |
| HLS with one media item | Unchanged |
| 1.25× | Displayed content time advances at 1.25× while playing |
| Pause 30s, resume | Displayed time freezes, then continues from the same book position |
| Fast-forward / rewind | Still jumps by the configured interval from book time |
| Skip next / previous on multi-file | Still moves by file, same as today |
| Lock screen | Same elapsed/total as Android Auto |

### Step 6 — Lock screen / notification parity

No second code path if both read the media session. Confirm on the lock screen after Step 2. Chronometer is already off; session state is the source of the times Auto and the lock screen show.

---

## Open design decisions (locked — Jason accepted **Default**, 2026-12-19)

1. **Timeline for media-session clients.** Publish book-relative elapsed time and keep book-total duration for multi-file playback?  
   **Recommendation:** **Yes.** Matches the in-app player and the duration already published in metadata.

2. **How to publish book-relative position.** `ForwardingPlayer` on the connector, or manually overwrite `PlaybackStateCompat` from a listener?  
   **Recommendation:** **`ForwardingPlayer` on the connector only.** The connector already rebuilds playback state from its player. A second writer would fight those updates.

3. **Multi-file podcast episodes.** Use the same `mediaItemCount > 1` rule?  
   **Recommendation:** **Yes.**

4. **Buffered position.** Publish a book-relative buffered position when the book timeline is active?  
   **Recommendation:** **Yes.** The connector publishes `getBufferedPosition()` today as a file-local value. Leaving it file-local while position is book-relative would make the buffer edge sit behind the playhead.

5. **Cast.** Block the ExoPlayer fix on Cast parity?  
   **Recommendation:** **No.** Fix ExoPlayer session time first. Follow up only if Cast multi-file QA still shows file-local time.

6. **`onSeekTo`.** Treat session seeks as book-absolute and stop adding `getCurrentTrackStartOffsetMs()`?  
   **Recommendation:** **Yes, in the same PR as the position fix.** Today’s offset add matches the file-local position clients currently see. It becomes a double-count as soon as the published position is book-relative.

7. **Wrapper `seekTo`.** Also override seek on the connector player?  
   **Recommendation:** **No.** `MediaSessionCallback` is the session callback (`PlayerNotificationService.kt` line 433) and already routes seeks to `seekPlayer`. The wrapper should change the values the connector reads.

---

## Manual review (substitute for `/review-bugbot` on this docs PR)

`/review-bugbot` is not available in this session. This review re-read the plan against the repo and the ExoPlayer 2.18.7 connector sources.

- [x] Root cause cites book-total `METADATA_KEY_DURATION` and file-local `PlaybackStateCompat` position, with paths and lines checked on this branch’s base.
- [x] Duration is **not** described as a `PlaybackStateCompat` field. The default connector metadata duration is window-local; this app overrides that provider.
- [x] Live seek/skip/jump path is `MediaSessionCallback`, because `setCallback` at line 433 replaces the connector callback and `setPlayer` does not restore it.
- [x] `onSeekTo` today matches the file-local position; it must change in the same PR as the position fix.
- [x] Single-file M4B chapters do not create ExoPlayer windows. The photo matches multi-file playback.
- [x] HLS is not assumed to be one window; the rule is `mediaItemCount > 1`.
- [x] `currentPlayer` must not become the wrapper, or `getCurrentTime()` double-counts the offset.
- [x] Fast-forward, rewind, and skip are documented as already separate from the display bug.
- [x] Speed `1.25×` is interpolation from the published position; pause publishes speed 0.
- [x] Lock screen and notification share the media session; chronometer is off.
- [x] TDD steps start with failing JUnit tests and do not depend on Robolectric or `Context`.
- [x] Fix scope stays on session timeline wiring plus the paired seek mapping. No server, Vue, or `MediaProgressSyncer` change.
- [x] No version bump and no ExoPlayer upgrade.

---

## References

- App ExoPlayer version: `exoplayer_version = '2.18.7'` in `android/variables.gradle`; `extension-mediasession` in `android/app/build.gradle`.
- ExoPlayer 2.18.7 `MediaSessionConnector.invalidateMediaSessionPlaybackState`: position from `player.getCurrentPosition()`, speed from `player.getPlaybackParameters().speed`.
- ExoPlayer 2.18.7 `DefaultMediaMetadataProvider`: `METADATA_KEY_DURATION` from `player.getDuration()`.
- ExoPlayer 2.18.7 `ForwardingPlayer`: default `getCurrentPosition` / `getDuration` / `seekTo` delegate to the wrapped player.
- In-repo: `docs/PLAN.md`, `.cursor/plans/lockscreen-pause-resume.md`.
