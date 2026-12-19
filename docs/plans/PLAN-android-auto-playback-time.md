# Plan: Android Auto listen-time shows track progress on a book-length timeline

**Status:** Plan only — no production code in this PR. Implementation waits for Jason’s go-ahead (reply **Defaults** to accept recommended options below).

**Repo:** `rgeldr/audiobookshelf-app` (fork of `advplyr/audiobookshelf-app`). **Scope:** Android native playback surfaces that read `MediaSessionCompat` / ExoPlayer 2.18.7 (`PlayerNotificationService`, `MediaSessionConnector`, `MediaSessionCallback`).

**Reporter symptom (Jason, Dec 19):** On Android Auto while playing *Dresden Files 10 – Small Favor* (multi-file MP3 + single-file M4B at **1.25×**), the UI shows something like **`10:42 / 13:43:09`** with the scrubber near the start, even though he is much further into the book. Elapsed time looks like **current file/chapter**; total duration looks like **full book**.

---

## Root cause (confirmed in code)

The app intentionally publishes **book-total** duration in `MediaMetadataCompat`, but ExoPlayer’s **`MediaSessionConnector`** publishes **current-window (track) position** (and typically **current-window duration** in `PlaybackStateCompat`). Android Auto combines those fields into one progress bar. Result: **numerator ≈ offset inside the current MP3**, **denominator ≈ sum of all tracks** — exactly the mismatch in the screenshot.

### Book-total metadata (correct for whole-book UX)

```241:241:android/app/src/main/java/com/audiobookshelf/app/data/PlaybackSession.kt
                      .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, totalDurationMs)
```

`totalDurationMs` is the sum of `audioTracks` durations (`getTotalDuration()` at lines 152–156). The connector’s metadata provider returns this builder (not the player’s window duration):

```357:363:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
    mediaSessionConnector.setMediaMetadataProvider { _ ->
      currentPlaybackSession?.getMediaMetadataCompat(ctx) ?: MediaMetadataCompat.Builder().build()
    }
```

### Track-local ExoPlayer timeline for multi-file books

For **more than one** `AudioTrack`, `preparePlayer` loads **one `MediaItem` per file** and seeks with **window index + offset inside that window**:

```616:629:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
      if (mediaItems.size > 1) {
        currentPlayer.addMediaItems(mediaItems.subList(1, mediaItems.size))
        ...
        currentPlayer.seekTo(currentTrackIndex, currentTrackTime)
      } else {
        currentPlayer.seekTo(playbackSession.currentTimeMs)
      }
```

`MediaSessionConnector` is wired to the **raw** `mPlayer`:

```463:463:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
    mediaSessionConnector.setPlayer(mPlayer)
```

ExoPlayer **2.18.7** `MediaSessionConnector` reads **`Player.getCurrentPosition()`** / **`getDuration()`** for the active media window when building `PlaybackStateCompat`. It does **not** know about `AudioTrack.startOffset`.

### In-app UI already uses book-relative time (contrast)

The Capacitor/WebView player metadata uses **`getCurrentTimeSeconds()`** (book position) and **`getTotalDuration()`**:

```1149:1155:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
  fun getCurrentTime(): Long {
    return currentPlayer.currentPosition + getCurrentTrackStartOffsetMs()
  }

  fun getCurrentTimeSeconds(): Double {
    return getCurrentTime() / 1000.0
  }
```

```1749:1751:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
  fun sendClientMetadata(playerState: PlayerState) {
    val duration = currentPlaybackSession?.getTotalDuration() ?: 0.0
    clientEventEmitter?.onMetadata(PlaybackMetadata(duration, getCurrentTimeSeconds(), playerState))
```

So the bug is **not** missing book progress in `PlaybackSession`; it is **inconsistent timelines** between metadata (book) and playback state (track) on the media session.

### Secondary: `onSeekTo` assumes track-local scrub position

```87:90:android/app/src/main/java/com/audiobookshelf/app/player/MediaSessionCallback.kt
  override fun onSeekTo(pos: Long) {
    val currentTrackStartOffset = playerNotificationService.getCurrentTrackStartOffsetMs()
    playerNotificationService.seekPlayer(currentTrackStartOffset + pos)
  }
```

`seekPlayer` already expects **book-absolute** milliseconds and splits into window + offset:

```1648:1656:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
    if (currentPlayer.mediaItemCount > 1) {
      currentPlaybackSession?.currentTime = timeToSeek / 1000.0
      val newWindowIndex = currentPlaybackSession?.getCurrentTrackIndex() ?: 0
      val newTimeOffset = currentPlaybackSession?.getCurrentTrackTimeMs() ?: 0
      ...
      currentPlayer.seekTo(newWindowIndex, newTimeOffset)
```

Once Android Auto’s timeline is book-relative, scrubbing will send **book-absolute** `pos`. Adding `getCurrentTrackStartOffsetMs()` would **double-count** the offset (wrong seek). Today, scrub may appear “accidentally OK” only when clients send track-local seeks matching the broken display.

### When the bug appears / does not

| Layout | `mediaItemCount` | Session position in MediaSession | Typical Jason content |
| --- | --- | --- | --- |
| Multi-file MP3 (direct or local) | **> 1** | **Track-local** ↔ metadata **book-total** | **Broken** (Dresden multi-MP3) |
| Single M4B / one stream | **1** | Same as book (offset 0) | **OK** |
| HLS transcode (single manifest) | **1** | Book seek at `preparePlayer` | **OK** |
| Podcast episode (single file) | **1** | Episode-local = whole episode | **OK** |

There is **no** user setting toggling “chapter vs book” for Android Auto; `DeviceSettings` does not gate this. Chapters in a **single** M4B live in `PlaybackSession.chapters` for skip/rewind logic but do not create extra ExoPlayer windows unless there are multiple `audioTracks`.

**Confidence:** **High** — code paths explain the reported `~10 min / ~13 h` pattern for multi-file audiobooks. **Medium** for Cast + multi-track (same connector; `CastPlayer` queue uses per-track `startTime` — verify in manual QA).

**Playback speed (1.25×):** `MediaSessionConnector` exposes `PlaybackParameters.speed` in `PlaybackStateCompat`; clients interpolate elapsed time while playing. Fixing the **base position** to book-relative is sufficient; speed should not recreate the track-vs-book mismatch.

---

## Success criteria (implementation PR)

1. **Android Auto** playing a **multi-file** audiobook mid-book shows elapsed/total consistent with in-app time (e.g. ~4:00:00 / 13:43:09), and scrubber position matches.
2. **Seek from Android Auto** (scrub + resume) lands at the correct book timestamp, including across track boundaries.
3. **Lock-screen / headset** transport using the same session shows the same elapsed/total as Android Auto (book-relative).
4. **Single-file M4B** and **HLS** behavior unchanged (regression tests green).
5. **Progress sync** still uses `getCurrentTimeSeconds()` (no change to `MediaProgressSyncer` contract).
6. `./gradlew :app:testDebugUnitTest` green; new/changed Kotlin covered by unit tests.

---

## Standing rules (implementation PR)

1. **Karpathy guidelines** (`.cursor/rules/karpathy-guidelines.mdc`): explicit assumptions; minimal diff; no drive-by refactors.
2. **TDD:** failing unit test **before** each production change.
3. Unit tests for all new/changed Kotlin.
4. **`/review-bugbot`** on the implementation PR; fix findings with tests. **`/review-bugbot` is not available in this cloud session** — manual review checklist at the bottom of this doc; note that in the implementation PR.
5. CI green before merge.

---

## Recommended fix (surgical)

**Do not** change `METADATA_KEY_DURATION` to track length (that would fix the fraction but destroy whole-book UX).

**Do** make the player instance attached to **`MediaSessionConnector`** report **book-relative** `currentPosition` and `duration` when `mediaItemCount > 1`, while leaving **`PlayerNotificationManager`** on the real `mPlayer` (notification UI already uses `setUseChronometer(false)` and defers to the session).

### Approach: `ForwardingPlayer` wrapper (ExoPlayer 2.18.7)

Add a small class, e.g. `BookRelativeMediaSessionPlayer`, extending `ForwardingPlayer`:

- Delegate all behavior to `mPlayer` **except** when `PlayerNotificationService` indicates multi-track book playback:
  - `getCurrentPosition()` → `getCurrentTime()`
  - `getDuration()` → `getDuration()` (book total ms)
  - `seekTo(positionMs)` → `seekPlayer(positionMs)` (book-absolute)
  - `getBufferedPosition()` → optional: mirror `getBufferedTime()` for a coherent buffer bar (if client reads it)
- Wire: `mediaSessionConnector.setPlayer(bookRelativeWrapper)` while `playerNotificationManager.setPlayer(mPlayer)` unchanged.
- Re-create or re-attach wrapper when switching Exo ↔ Cast (`setPlayer` call sites at lines 516, 1087, 1093).

**Alternative rejected for scope:** `ConcatenatingMediaSource` / single-window timeline — larger behavior change to streaming, buffering, and errors.

### `onSeekTo` (one line semantics)

After the wrapper exposes book-relative positions, change `MediaSessionCallback.onSeekTo` to:

`seekPlayer(pos)` **without** adding `getCurrentTrackStartOffsetMs()`.

Cover with a unit test for seek interpretation (table-driven).

### Cast

After Exo fix lands, smoke-test Cast multi-file. If the remote queue still reports track-local stream position to the connector, apply the same wrapper pattern when `mediaSessionConnector.setPlayer(castPlayer)` (may require `CastPlayer.getCurrentPosition()` to add track offset — investigate in implementation; out of scope for this plan’s first PR if Jason only uses local Exo on Auto).

---

## TDD implementation plan (ordered)

Each step: **write failing test → implement → green → commit.**

### Step 0 — Pure timeline helpers (extract for testability)

**New file (suggested):** `android/app/src/main/java/com/audiobookshelf/app/player/BookMediaSessionTimeline.kt`

Pure functions (names illustrative):

- `bookRelativePositionMs(windowPositionMs, trackStartOffsetMs, useBookTimeline: Boolean)`
- `shouldUseBookTimeline(mediaItemCount: Int, mediaType: String)` — default: `mediaItemCount > 1` and not live/HLS edge cases (HLS uses count == 1).

**Tests:** `android/app/src/test/java/com/audiobookshelf/app/player/BookMediaSessionTimelineTest.kt`

| Case | Input | Expected |
| --- | --- | --- |
| Multi-track mid-book | window=642_000, offset=14_400_000 | 15_042_000 |
| Single file | window=3_600_000, offset=0 | 3_600_000 |
| Single file flag false | count=1 | delegate window position |

### Step 1 — `ForwardingPlayer` wrapper

**Test:** `BookRelativeMediaSessionPlayerTest.kt` with Robolectric or manual fake `Player` (follow patterns in `ResumeRewindTest.kt` / `StreamRecoveryTest.kt` — prefer **fake forwarder** over androidTest).

Assert wrapper `getCurrentPosition()` / `getDuration()` call into service math when `mediaItemCount > 1`.

**Implement:** `BookRelativeMediaSessionPlayer.kt`; inject lambdas or narrow `PlayerNotificationService` interface for test doubles.

### Step 2 — Wire connector only

**Test:** Lightweight test that `PlayerNotificationService` (or extracted factory) registers wrapper with connector — if full service test is heavy, test a package-level `attachMediaSessionPlayer(player, connector, service)` function.

**Implement:** `initializeMPlayer` / player switch paths use wrapper for `mediaSessionConnector` only.

**Verify manually:** Android Auto or `adb shell dumpsys media_session` shows `PlaybackState.position` ≈ `getCurrentTime()` during multi-file play.

### Step 3 — Fix `onSeekTo`

**Test:** `MediaSessionSeekTest.kt` — given book-absolute seek `pos`, expect `seekPlayer(pos)` (mock service).

**Implement:** `MediaSessionCallback.onSeekTo` one-line fix.

| Edge | Expect |
| --- | --- |
| Seek to 0 | First track, offset 0 |
| Seek across track boundary | `seekPlayer` updates `currentTime` and window index |
| Seek past end | existing clamp in `seekPlayer` (`getDuration() - 2000`) |

### Step 4 — Regression: metadata still book-total

**Test:** `PlaybackSession` + `getMediaMetadataCompat` (existing session helpers in `DeviceDataStoreTest.kt`) — `METADATA_KEY_DURATION` equals sum of tracks; unchanged by this PR.

### Step 5 — Speed, pause/resume, track change

**Tests (unit-level where possible):**

- `playbackSpeed` on wrapper delegates to inner player (connector reads speed for interpolation).
- On `Player.EVENT_POSITION_DISCONTINUITY` / track transition, book position increases monotonically (integration or listener test with fake timeline).

**Manual QA matrix (Jason or agent with Auto):**

| Scenario | Play method | Assert |
| --- | --- | --- |
| Multi MP3, mid-book | Local + direct | Auto elapsed ≈ app |
| Multi MP3, scrub | Local | Lands correct chapter/file |
| M4B single file | Local | Unchanged |
| Stream HLS | Transcode | Unchanged |
| 1.25× speed | Any | Elapsed advances 1.25× real time while playing |
| Pause 30s, resume | Multi MP3 | Position continuous |
| Skip FF/REW | Multi MP3 | Still uses `getCurrentTime()` ± jump (existing) |

### Step 6 — Lock screen / notification parity

No separate code path if both read `MediaSession`; confirm with lock-screen controls after Step 2. `PlayerNotificationManager` does not show chronometer; session state is the source of truth.

---

## Open design decisions (reply **Defaults** to accept all recommendations)

1. **Timeline semantics for all media session clients** — Book-relative elapsed **and** total for multi-track audiobooks?  
   **Recommendation:** **Yes** (matches in-app UI and existing `METADATA_KEY_DURATION`).

2. **Implementation mechanism** — `ForwardingPlayer` wrapper for connector only vs. manually pushing `PlaybackStateCompat` in a listener?  
   **Recommendation:** **`ForwardingPlayer` wrapper** (works with ExoPlayer’s connector; fewer fighting updates).

3. **Podcast episodes with multiple audio files** (rare) — Same book-relative mapping?  
   **Recommendation:** **Yes** (`mediaItemCount > 1` rule, no media-type exception).

4. **Buffered position in session** — Expose book-relative buffered edge?  
   **Recommendation:** **Yes, mirror `getBufferedTime()`** when using book timeline (small UX win if Auto shows buffer).

5. **Cast + Android Auto** — Block implementation PR on Cast parity?  
   **Recommendation:** **No** — ship Exo fix first; Cast follow-up only if QA fails (Jason primarily sideloads Exo).

6. **`onSeekTo` semantics** — Treat all session seeks as book-absolute?  
   **Recommendation:** **Yes**, after Step 2; remove track-offset addition.

---

## Manual review (substitute for `/review-bugbot` on this docs PR)

- [x] Root cause cites **metadata book duration** + **connector track position** with file/line references.
- [x] Fix touches **only** media-session timeline wiring + seek callback; **not** server, Vue, or `MediaProgressSyncer`.
- [x] Seek/scrub edge cases and speed called out.
- [x] TDD steps each start with a failing test.
- [x] Success criteria are verifiable on Android Auto and lock screen.
- [x] No version bump / no ExoPlayer major upgrade in scope.

---

## References

- ExoPlayer 2.18.7 `MediaSessionConnector` — uses `Player` position/duration for `PlaybackStateCompat` (see dependency `extension-mediasession` in `android/app/build.gradle`).
- In-repo related plans: `docs/PLAN.md` (media session / Android Auto entry surfaces), `.cursor/plans/lockscreen-pause-resume.md` (session architecture).