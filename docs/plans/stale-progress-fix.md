# Plan: Stale book progress on Android (home + series shelves show ~1%)

**Status:** Plan only — no implementation in this PR. Implementation waits for Jason’s go-ahead.

**Repo:** `rgeldr/audiobookshelf-app` (fork of `advplyr/audiobookshelf-app`). **Scope:** Android-first (REDMAGIC 12 Pro; home widget, Android Auto, lock screen, mostly downloaded mp3/m4b at 1.25×, self-hosted server).

**Problem:** The phone app is not updating book progress. The last four books Jason listened to show about **~1%** on phone and server even though he finished or nearly finished them.

---

## Root cause (confirmed — owner phone logs, Dec 9)

**What happens on every series auto-advance:** `preparePlayer` switches `PlayerNotificationService.currentPlaybackSession` to the **next** book, but **`MediaProgressSyncer` keeps syncing the previous book’s `PlaybackSession`** until `mediaProgressSyncer.play()` runs on a later `isPlaying=true` (often **~15s** — one timer period). The timer calls `getCurrentTimeSeconds()` on the **new** ExoPlayer (~17 s into the new track) while logging/sending under the **old** session id, title, and `libraryItemId`.

**Smoking-gun log (07.1 → 07.2):**

| Time | Event |
| --- | --- |
| 11:43:26 | 07.1 *Something Borrowed* — last good sync `currentTime=3807.599`, session `0f4f2da9`; `isPlaying=false` `playbackState=4` (ENDED) |
| 11:43:27 | `preparePlayer` opens session `f7ce40b3` for item `9a001ec9` (**07.2**) — direct play |
| 11:43:42.624 | Sync still titled **07.1** / session **`0f4f2da9`** with **`currentTime=17.492`** (new book position) → `OpenSession` |
| 11:43:42.661 | **404** `SessionMissing` → channel `LocalSession` |
| 11:43:42.668 | Stream reopen for **new** session at ~17.5 s; 07.2 then syncs correctly on replacement session `13c70d13` |

Same pattern: **07.2 → 08** (`12:58:55`, stale `13c70d13` + ~17 s); **07 → Dead Beat** (`10:50:42`, ~18 s on prior session after good sync at 54033 s).

**Server damage:** `POST /api/session/local` (and related fallback) upserts progress for the **previous** `libraryItemId` with **~17–18 s** `currentTime` and **`isFinished=false`**, wiping completion. Hence **all four recent books ~1%**, **not finished**, **Started 2026-12-09** on 07.2 (last corrupt write on advance to 08).

**Code path (hypothesis → confirmed):**

```521:522:android/app/src/main/java/com/audiobookshelf/app/player/PlayerNotificationService.kt
    currentPlaybackSession = playbackSession
    ContinueSeriesActivity.recordFromPlaybackSession(ctx, playbackSession)
```

`preparePlayer` does **not** stop/rebind `MediaProgressSyncer` (contrast `AbsAudioPlayer.prepareLibraryItem`, which calls `stop`/`reset` for manual plays).

```89:105:android/app/src/main/java/com/audiobookshelf/app/media/MediaProgressSyncer.kt
    listeningTimerTask =
            Timer("ListeningTimer", false).schedule(15000L, 15000L) {
              ...
                  val currentTime = playerNotificationService.getCurrentTimeSeconds()
                  if (currentTime > 0) {
                    sync(shouldSyncServer, currentTime) { ... }
```

Timer uses **player** time + **syncer’s** `currentPlaybackSession` (stale after advance).

```311:317:android/app/src/main/java/com/audiobookshelf/app/media/MediaProgressSyncer.kt
        apiHandler.sendProgressSync(currentSessionId, syncData) { syncSuccess, errorMsg ->
          ...
            else noteSyncFailure(errorMsg, currentTime, SyncChannel.OpenSession)
```

404 → `noteSyncFailure` → `sendSavedProgress` on **stale** session (~403–404) → `sendLocalProgressSync` with old **`libraryItemId`** + wrong **`currentTime`**.

**Auto-advance does not finish the old book first:** `playNextQueuedItem` calls `finished { startNext() }` only if `listeningTimerRunning` (~963–967); **`startQueuedPlayback` → `preparePlayer` with no `stop(true)` / `finished`**. End of 07.1 at 3807 s never gets **`isFinished`** on server before corrupting sync.

**Confidence:** **Certain** (logs + code alignment). PR #8 **LocalSession fallback** amplifies damage after 404; PR #20 **Continue Series queue** increases auto-advance frequency — neither is the core rebind bug.

---

**Owner-confirmed (where it looks wrong):**

- **Home page** — progress bars on horizontal shelves (e.g. Continue Listening, Recently Added, Continue Series entities, etc.).
- **Series page** — per-book progress bars on series book cards (`/bookshelf/series/:id`).

Both use the **same card components and the same getter** (§1.0). The Continue Series **overlay does not fix** card progress display (§1.0.3).

**Owner-confirmed (server):**

The **server web UI** shows the same wrong progress. Example: *Dresden Files 07.2 - I Was a Teenage Bigfoot* (56 min, single mp3) — **Your Progress: 1%**, **56 min remaining**, **Started 2026-12-09**.

**Owner-confirmed (Dresden 07.2 session, Dec 9 ~MST):**

- He **listened to completion today** (full ~56 min) and **finished about an hour before report** (~**1 PM MST**).
- Server still shows **~1%** and **not finished** — so for that entire session, **neither** periodic position syncs **nor** end-of-book / `isFinished` updates reached the server.
- Likely build: **today’s `master`** (`e6cb22e`, Continue Series) **or** prior **`7fdbaa0`** (rewind-on-resume merge). Diff between those commits touches **only** `ContinueSeriesActivity.recordFromPlaybackSession` in native code (§3.7) — rewind **`PlayerListener`** changes are in **`7fdbaa0`** either way.

**Revised interpretation (post-logs):** 07.2 **did** sync correctly mid-book (`13c70d13`, ~1663 s+). Server **1%** is the **corrupt advance write** (~17 s via stale session + LocalSession), not “no sync for 56 minutes.” The **previous** book in each advance pair lost **finished** state and **true** progress the same way.

**Still useful to confirm:**

| Question | Why it matters |
| --- | --- |
| Resume **07.2** locally — finished or ~17 s? | Realm may still hold real progress; server does not. |
| **Continue Series** + series queue on for these listens? | Explains `StartNext` auto-advance path. |

---

## 1.0 Confirmed UI paths — home shelves and series page (same progress read)

### 1.0.1 Home (`pages/bookshelf/index.vue`)

| Step | Code | Progress on card |
| --- | --- | --- |
| Fetch | `GET /api/libraries/:id/personalized` | Server computes shelf **membership** only; entities are minified library items **without** embedded user progress bars. |
| Render | `<bookshelf-shelf :entities="...">` → `components/bookshelf/Shelf.vue` | Each entity → `<cards-lazy-book-card :book-mount="entity">`. |
| Continue Series fork | `applyContinueSeriesShelfMerge()` → `mergeContinueSeriesIntoShelves()` | Uses `mergedMediaProgress()` only as **`getProgress` callback** to pick/sort shelf **rows** — not passed into cards. |
| Download hint | `entity.localLibraryItem` attached when a download exists | Used for play/download UI (`LazyBookCard.setLocalLibraryItem`) — **not** for `userProgress` computed. |

### 1.0.2 Series books (`pages/bookshelf/series/_id.vue`)

| Step | Code | Progress on card |
| --- | --- | --- |
| Shell | `<bookshelf-lazy-bookshelf page="series-books" :series-id="...">` | `components/bookshelf/LazyBookshelf.vue` + `mixins/bookshelfCardsHelpers.js`. |
| Card | `mountEntityCard` → `LazyBookCard` (grid) or `LazyListBookCard` (list view) | Same as home shelves. |

### 1.0.3 Single getter on cards (why home and series match)

`LazyBookCard` (`components/cards/LazyBookCard.vue`):

- `isLocal` is **`!!libraryItem.isLocal`** only (offline **local bookshelf** items). Server API entities on home/series are **not** `isLocal`, even when `bookMount.localLibraryItem` is set.
- `userProgress` → `user/getUserMediaProgress(libraryItemId)` for all server-backed cards.

`LazyListBookCard` (`components/cards/LazyListBookCard.vue`):

```224:226:components/cards/LazyListBookCard.vue
    userProgress() {
      return this.store.getters['user/getUserMediaProgress'](this.libraryItemId)
    },
```

**Continue Series overlay:** `mergedMediaProgress` in `pages/bookshelf/index.vue` (~127–146) is **only** invoked as `getProgress` inside `mergeContinueSeriesIntoShelves`. **`LazyBookCard` never calls it**, so Continue Series shelf books still show stale **`user.mediaProgress`** bars like every other home shelf.

**Conclusion:** Jason seeing ~1% on **both** home shelves and series page is **expected** under root cause §3.1 (Vue reads `user.mediaProgress` only; native updates `globals.localMediaProgress`). It does **not** implicate a Continue Series–specific display bug.

---

## Standing rules (implementation PR)

1. **Karpathy guidelines** (`.cursor/rules/karpathy-guidelines.mdc`): state assumptions; minimal fix; surgical edits; verifiable success criteria before claiming done.
2. **TDD:** write a **failing** unit test reproducing the bug or pinning new behavior **before** production code.
3. **Unit tests** for all new/changed code (`npm test` / `node:test` for JS; `./gradlew :app:testDebugUnitTest` for Kotlin).
4. **`/review-bugbot`** on the implementation PR; fix findings. If Bugbot is unavailable, manual review against this plan and note that in the PR.
5. **CI green** before merge.

---

## 1. How progress flows today (upstream + fork)

### 1.1 Two stores on the Vue side

| Store | Population | Used for |
| --- | --- | --- |
| `user.user.mediaProgress` | Login/`/api/me`, socket `user_item_progress_updated`, some API responses | **Server library UI** (default) |
| `globals.localMediaProgress` | Realm via `loadLocalMediaProgress`, native `onLocalMediaProgressUpdate` | **Local bookshelf** (`isLocal`), merge helpers |

**Merge rule today (partial):** `pages/bookshelf/index.vue` defines `mergedMediaProgress()` — picks the newer of server vs local by `lastUpdate` — but **only for Continue Series shelf merge** (`utils/continueSeriesShelf.js`). It is **not** used for library cards or item pages.

**Library / home cards** (`components/cards/LazyBookCard.vue`, `LazyListBookCard.vue`):

```299:302:components/cards/LazyBookCard.vue
    userProgress() {
      if (this.recentEpisode) return this.episodeProgress || null
      if (this.isLocal) return this.store.getters['globals/getLocalMediaProgressById'](this.libraryItemId)
      return this.store.getters['user/getUserMediaProgress'](this.libraryItemId)
```

For Jason’s typical path (**server library item + downloaded file + `PLAYMETHOD_LOCAL`**), `isLocal` is **false** on the main library, so the progress bar reads **`getUserMediaProgress` only**, even while native code updates **`globals.localMediaProgress`** every ~15s during playback (`AudioPlayerContainer.vue` → `onLocalMediaProgressUpdate` only commits to `globals`, not `user`).

**Item detail** (`pages/item/_id/index.vue`) uses the same split: server route → `serverItemProgress` only.

**Implication:** With **server also wrong**, the primary failure is **sync to the server** (§3). Stale card UI (§3.5) is a consequence of the same server snapshot, not a separate root cause.

### 1.2 Phone → server sync paths (focus)

```mermaid
flowchart TD
  play[User plays] --> route{libraryItemId}
  route -->|local_*| localSess[LocalLibraryItem.getPlaybackSession\nnew UUID, startedAt=now]
  route -->|server id| openSess[POST /api/items/:id/play\nopen PlaybackSession]
  localSess --> prepare[preparePlayer + seek]
  openSess --> prepare
  prepare --> timer[MediaProgressSyncer 15s timer\nwhile ExoPlayer.isPlaying]
  timer --> localSync{session.isLocal?}
  localSync -->|yes| L["POST /api/session/local\ncreatePartialPlaybackSession"]
  localSync -->|no| O["POST /api/session/:id/sync"]
  O -->|404 PR8| fallback[sendSavedProgress\nGET /api/me/progress then maybe POST /api/session/local]
  fallback --> gate{shouldSendProgress}
  timer --> realm[Realm LocalMediaProgress +\nonLocalMediaProgressUpdate]
  appOpen[App open / reconnect] --> flush["syncLocalSessionsWithServer\nsyncLocalMediaProgressForUser + POST /api/session/local-all"]
```

| Endpoint | When | Payload highlights |
| --- | --- | --- |
| `POST /api/session/{id}/sync` | Streaming / server-open session | `MediaProgressSyncData`: `currentTime`, `duration`, `timeListened` |
| `POST /api/session/local` | `playMethod == LOCAL` with linked `libraryItemId` + matching `serverConnectionConfigId` | Partial session incl. **`startedAt`**, `updatedAt`, `currentTime` |
| `POST /api/session/local-all` | App connect; unsynced `PlaybackSession` rows in Realm | Batch from `AbsDatabase.syncLocalSessionsWithServer` |
| `PATCH /api/me/progress/{id}` | Ebook only today in `syncLocalMediaProgressForUser` when local newer | Not used for audiobook catch-up |

**Offline queue:** Failed server sync sets `pendingServerSync`; `onNetworkRestored()` retries (`MediaProgressSyncer.kt`). Persisted `PlaybackSession` rows flush via `local-all` on connect (`layouts/default.vue`).

**Token refresh (PR #11):** `ApiHandler.makeRequest` refreshes on **401** and retries; sync failures do not stop playback. Transient refresh failure → repeated sync errors in AbsLogger.

**`stop(false)` (no sync):** Stream reopen, transcode fallback, and some session swaps call `mediaProgressSyncer.stop(false)` (`PlayerNotificationService.kt` ~703, ~788, ~1032) — **no final server push** on that transition; relies on prior 15s ticks.

### 1.2.1 “Started today” vs listened earlier — new session each play?

**Local playback** — every `LocalLibraryItem.getPlaybackSession()` (`LocalLibraryItem.kt` ~107–131):

- New random `sessionId` each prepare.
- **`startedAt = System.currentTimeMillis()`** every time (not copied from existing `LocalMediaProgress.startedAt`).
- **`updatedAt = 0`** until first `syncData()` in `MediaProgressSyncer`.
- `currentTime` seeded from Realm local progress (or 0).

That payload is what `sendLocalProgressSync` sends (`ApiHandler.createPartialPlaybackSession`). If the server **updates `mediaProgress.startedAt`** when it accepts a local session with a fresh `startedAt`, the web UI can show **Started today** even for a book first listened to days ago — especially if **only one early sync** (~30–40 s ≈ **1% of 56 min**) ever succeeds.

**Server / stream playback** — each `prepareLibraryItem` with a server id calls `POST /api/items/.../play` (`AbsAudioPlayer.kt` ~289+) → **new open session**. Widget cold resume does this again in `openServerSession()` (`PlayerNotificationService.kt` ~1557–1594).

**Continue Series on `preparePlayer`** (`PlayerNotificationService.kt` ~522): `ContinueSeriesActivity.recordFromPlaybackSession` only writes **Preferences** (`continueSeriesActivity`); it does **not** sync progress. It needs `libraryItemId` (+ series metadata on `localLibraryItem` or `libraryItem` when present). **Not a direct cause** of stuck %.

**Rewind-on-resume** (`PlayerListener.kt`, merge **`7fdbaa0`**): `onIsPlayingChanged` **returns immediately** while `ResumePauseClock.applyingRewind` (~75) — **skips** `mediaProgressSyncer.play()` / `pause()` for that event. Rewind runs **before** `play()` on the same `isPlaying=true` edge (~91–129). Risk: missed or reordered ExoPlayer events leave **`listeningTimerRunning == false`** for the whole session (§3.0).

**Native session with `libraryItem == null`:** Normal for **local** play (`getPlaybackSession` passes `libraryItem = null`, `localLibraryItem = this`). Sync still uses `libraryItemId` on the local item **if set**. If `libraryItemId` or `serverConnectionConfigId` is null → log *"Not sending local progress to server"* and **no** `/api/session/local`.

### 1.2.2 End-of-book sync, `isFinished`, and auto-advance (Dresden 7.2 → 7.3)

**Event order** (`PlayerListener.kt`): `STATE_ENDED` → `handlePlaybackEnded()` in `onEvents` (~228–232). Separately, `onIsPlayingChanged(false)` → `mediaProgressSyncer.pause()` (~140–143).

**`MediaProgressSyncer` guards** — if `listeningTimerRunning` is **false**, these are **no-ops** (no sync, **`pause`/`finished` do not invoke their callbacks**):

```157:158:android/app/src/main/java/com/audiobookshelf/app/media/MediaProgressSyncer.kt
  fun pause(cb: () -> Unit) {
    if (!listeningTimerRunning) return
```

```192:193:android/app/src/main/java/com/audiobookshelf/app/media/MediaProgressSyncer.kt
  fun finished(cb: () -> Unit) {
    if (!listeningTimerRunning) return
```

**Periodic sync** only runs inside the 15s timer when `currentPlayer.isPlaying` (~92). If **`mediaProgressSyncer.play()` never started the timer**, a **56-minute** listen can produce **zero** server updates except any one-off before the timer died.

**`handlePlaybackEnded` routing** (`PlaybackQueue.kt`):

| Condition | Action | Final server sync / finished |
| --- | --- | --- |
| Playback queue non-empty (Continue Series / series queue) | `StartNext` → `playNextQueuedItem()` | Calls `finished { startNext() }` **only if** `listeningTimerRunning` (~963–967); else **`startNext()` with no `finished` sync** |
| No queue, book ended | `Stop` → `holdPausedNearEnd()` | **No** `mediaProgressSyncer.finished()` — relies on `pause()` from `isPlaying=false` if timer was running |
| Podcast + Android Auto | `PodcastAutoAdvance` | Always `mediaProgressSyncer.finished { … }` (~919) — **no** `listeningTimerRunning` check (inconsistent with books) |

**Auto-advance to next book (e.g. 7.3)** (`playNextQueuedItem` ~939–968):

1. `playbackQueue.poll()` removes current item.
2. If timer running → `finished()` syncs `currentTime = duration` then `startNext()`.
3. If timer **not** running → comment acknowledges gap → **immediate `preparePlayer` for next item** with **no** completion sync for 7.2.

**Race:** If `onIsPlayingChanged(false)` runs **before** `handlePlaybackEnded`, `pause()` clears `listeningTimerRunning` first; then `playNextQueuedItem` **skips** `finished()`. `pause()` may still sync **if** timer was running when pause began — **unless** timer was never started (§3.0).

**`startQueuedPlayback`**: does **not** call `mediaProgressSyncer.stop(true)` before `preparePlayer` for the next book (~995–1013) — session handoff depends on end sync above.

**Dresden case (logs):** 07.2 **synced mid-book**; server **1%** = **stale-session tick + LocalSession** on advance to 08, not absent timer for 56 min. 07.1 **ENDED** without finished sync before 07.2 `preparePlayer`.

### 1.3 Native Android: save and sync (detail)

`MediaProgressSyncer` (`android/.../media/MediaProgressSyncer.kt`):

- Timer every **15s** while `currentPlayer.isPlaying`, plus pause/stop/finish.
- **Local playback** (`playbackSession.isLocal`): always `saveLocalProgress` → Realm + `onLocalMediaProgressUpdate`; optionally `ApiHandler.sendLocalProgressSync` → `POST /api/session/local` when online, `libraryItemId` set, and `serverConnectionConfigId` matches active server.
- **Stream playback**: `POST /api/session/{id}/sync`; on **404** (session gone), fork falls back to local session endpoint (`ProgressSync.kt`, PR #8).

Fork-specific offline behavior (PR #8, `985da879`):

- Failed sync does **not** stop playback; `pendingServerSync` + `onNetworkRestored()` retry.
- `shouldSendProgress(lastSuccessfulSyncAt, serverUpdatedAt)` gates **local session fallback** after open-session loss — sends only if `serverUpdatedAt <= lastSuccessfulSyncAt` (intended to protect other devices).

```48:52:android/app/src/main/java/com/audiobookshelf/app/media/ProgressSync.kt
/** A server progress newer than our last successful sync belongs to another device. */
fun shouldSendProgress(lastSuccessfulSyncAt: Long, serverUpdatedAt: Long?): Boolean {
  if (serverUpdatedAt == null) return true
  return serverUpdatedAt <= lastSuccessfulSyncAt
}
```

**Risk:** If server `lastUpdate` is newer than `lastSuccessfulSyncAt` but **`currentTime` is still behind** device position (clock skew, partial writes, or another client bumping metadata), `sendSavedProgress` **skips** upload and clears `pendingServerSync` (`MediaProgressSyncer.kt` ~358–362). Playback continues; **server and Vue store can remain at ~1%**.

### 1.4 Startup reconciliation (`syncLocalSessions`)

`layouts/default.vue` → `$db.syncLocalSessionsWithServer` → native `AbsDatabase.syncLocalSessionsWithServer`:

1. `ApiHandler.syncLocalMediaProgressForUser`
2. `sendSyncLocalSessions` for unsynced `PlaybackSession` rows

`syncLocalMediaProgressForUser` (`ApiHandler.kt` ~853–922) compares server `user.mediaProgress` to Realm local progress:

- Server **newer** → overwrite local (can pull server ~1% **onto** device if server is stale-but-recent — see §2.3).
- Local **newer** → **only ebooks** get `PATCH /api/me/progress/{id}`; **audiobook local-ahead has no push branch** (same as upstream `advplyr`). Counted as “up-to-date” with **no server update**.

So **audio progress ahead of server is not flushed on app open**; recovery depends on in-play `sendLocalProgressSync` or saved playback sessions.

### 1.5 Socket updates

`plugins/server.js` listens for `user_item_progress_updated` → `user/updateUserMediaProgress`. If the socket is disconnected or `auth_failed` while HTTP sync succeeds, **`user.mediaProgress` in Vue can lag** until next full user fetch — library cards stay stale even when the server is correct.

### 1.6 What the UI reads (summary)

| Surface | Progress source |
| --- | --- |
| **Home shelves** (confirmed stale) | `LazyBookCard` / `LazyListBookCard` → **`user/getUserMediaProgress`** |
| **Series page cards** (confirmed stale) | Same components & getter as home |
| Main library grid/list (if used) | Same — not a separate code path |
| Continue Series **shelf merge** (fork) | `mergedMediaProgress` for **which book** appears — **not** card bars |
| Item detail % | Server **or** local by route, **not merged** |
| Player position | Native session + local/server fetch on play |

---

## 2. Fork audit — custom changes touching progress

| Change | Commits / PR | Progress impact | Risk for this bug |
| --- | --- | --- | --- |
| **Keep playing when sync fails** | PR #8, `985da879`, `ProgressSync.kt`, `MediaProgressSyncer.kt` | Retries; local session fallback; `shouldSendProgress` gate | **High (amplifier):** **LocalSession** persists corrupt progress after stale-session 404 |
| **Non-blocking token refresh** | PR #11, `ApiHandler.kt`, `TokenRefresh.kt` | 401 → refresh → retry; play/stream not blocked | **Medium:** failed refresh on sync requests → prolonged `pendingServerSync`; fewer socket updates |
| Lock-screen pause / 5‑min buffer / stream recovery | `PauseResume.kt`, `StreamRecovery.kt` | Playback survival | Low for **stuck %** unless sessions never enter `mediaProgressSyncer.play` |
| Widget cold start / resume bookmark | PR #15–16, `PauseResume.kt`, `PlayerNotificationService.kt` | Play without WebView | **Medium:** if `libraryItemId` / `serverConnectionConfigId` missing on session → **no** `sendLocalProgressSync` (`MediaProgressSyncer.kt` ~286–300, `sendSavedProgress` ~347–350) |
| **Auto-advance / series queue** | `playNextQueuedItem`, `PlaybackQueue.kt` | Skips `finished()` when `!listeningTimerRunning`; no `stop(sync)` before next `preparePlayer` | **High** for finished book + advance to 7.3 |
| **Rewind on resume** | PR #17–18, `7fdbaa0`, `PlayerListener.kt` | Early `return` while `applyingRewind`; removed old `checkCurrentSessionProgress` on long pause | **Medium–high** for **timer never started** |
| **Continue Series overlay** | PR #20–21, `e6cb22e` | `recordFromPlaybackSession` on `preparePlayer` only; **no** progress API | **Low** for stuck %; **enables queue** → auto-advance path |
| Progress bar drag | PR #2 | UI only | None |

**Upstream behavior retained:** ebook-only push when local is newer in `syncLocalMediaProgressForUser`; Vue **does not merge** local+server for main library (not introduced by fork).

---

## 3. Root causes (ranked)

### 3.0 Stale syncer session on auto-advance (CONFIRMED) — **§ Root cause**

See **Root cause (confirmed)** at top. Summary: **stale `MediaProgressSyncer.currentPlaybackSession` + player `currentTime`** → 404 → **LocalSession** writes **~1%** on **wrong** `libraryItemId`; **no `finished`** sync for completed book.

| ~17 s on server | ~1% of typical Dresden novel (~30 h) or ~1% of 56 min short = ~34 s — log shows **17–18 s** (start of next track) |
| --- | --- |

**Contributing code gaps:**

1. `preparePlayer` updates PNS session, not syncer (`PlayerNotificationService.kt` ~521).
2. `playNextQueuedItem` / `startQueuedPlayback` — no `mediaProgressSyncer.stop(true)` / `finished` before next `preparePlayer` (~939–1013).
3. `sync()` — no guard that `playerNotificationService.currentPlaybackSession?.mediaItemId == currentPlaybackSession?.mediaItemId` (~237).
4. `noteSyncFailure` → `sendSavedProgress(staleSession, …)` + `reopenStreamAfterSyncFailure` on corrupt 404 (~403–407).

### 3.0b Timer never rebound (subset of 3.0) — **confidence: certain** on advance window

For **~15s after each advance**, the **old** timer is still armed unless `pause`/`finished`/`stop` cleared it at ENDED. Logs show corrupt sync **exactly one interval** after `preparePlayer`.

### 3.8 Auto-advance skips completion sync — **confidence: certain** (same incident)

Logs: 07.1 ENDED at **3807 s** without a final finished sync before 07.2 `preparePlayer`. `finished()` gated on `listeningTimerRunning` (~963–967). **Compound failure:** no mark-finished **then** stale tick corrupts 07.1.

### 3.1 PR #8 LocalSession fallback after corrupt 404 — **confidence: high** (amplifier)

Without stale session, 404 would still be wrong; **LocalSession** persists garbage to server. `shouldSendProgress` / reopen stream are secondary once item mismatch is fixed.

### 3.2 Subsequent server syncs blocked (`shouldSendProgress`) — **confidence: medium** (other scenarios)

**Mechanisms to verify in logs:**

1. **`shouldSendProgress` + open-session 404 fallback** (`MediaProgressSyncer.sendSavedProgress`): After first open-session sync, server `lastUpdate` is **today**. If open session later 404s, fallback compares timestamps only. If server `lastUpdate > lastSuccessfulSyncAt` but **`currentTime` is still ~34 s** while device is at 45 min, upload is **skipped** and `pendingServerSync` cleared (~358–362). Intended for multi-device; **false positive** when server progress is stale but freshly timestamped.

2. **`lastSuccessfulSyncAt` bootstrapped to `playbackSession.updatedAt`**: New local sessions start with **`updatedAt = 0`** (`LocalLibraryItem.getPlaybackSession`). On `start()`, `lastSuccessfulSyncAt = playbackSession.updatedAt` (~72–83). Until first `noteSyncSuccess`, interaction with `shouldSendProgress(0, serverLastUpdate)` → **false** (server time always > 0) → **blocks fallback** while on `SyncChannel.LocalSession`.

3. **In-play sync failures (401/5xx/network)** after first success: PR #8 keeps playing; errors logged under `MediaProgressSyncer` / `ApiHandler`; user may not notice (toast rate-limited 5 min).

4. **`isConnectedToSameServer` / missing `libraryItemId`**: Local path skips `sendLocalProgressSync` entirely (~286–300). Would imply **zero** server updates — less consistent with “Started today at 1%” unless stream path fired once.

### 3.3 Audio progress not flushed on app open — **confidence: high** (recovery gap)

`syncLocalMediaProgressForUser` does **not** `PATCH` audiobook progress when local Realm is ahead of server (only ebooks, ~902–912). `local-all` only sends **saved `PlaybackSession` rows** — removed after successful in-play sync (`noteSyncSuccess` ~384). If in-play sync stalled, **opening the app does not push** local listening from `LocalMediaProgress`.

### 3.4 “Started today” on corrupt row — **confidence: high** (symptom)

Corrupt **local session** write on advance updates server `lastUpdate` / started metadata for the **wrong** book today — not a separate clock bug.

### 3.5 New session metadata every local prepare — **confidence: low** (orthogonal)

Each local prepare generates new `startedAt` (§1.2.1). Server may display **Started 2026-12-09** from the **first successful** `/api/session/local` today even if the user listened earlier in the week **without successful server sync**. Each **widget / cold `openServerSession`** also calls `playLibraryItem` again (new server session).

**Not the same as “reset progress to 0 on every play”** for local **playback position** (Realm `currentTime` is loaded unless finished) — but **can reset server-facing `startedAt`** and contribute to confusing metadata.

### 3.6 Widget / stream session churn + `stop(false)` — **confidence: low** (not in log path)

- `openServerSession`: new `playLibraryItem` per cold resume; `positionToResume` may prefer **server** position if `progress.lastUpdate > bookmark.savedAt` (`PauseResume.kt` ~352–359) — can **start** at server 1% even when bookmark is ahead.
- `reopenPlayback` / transcode: `stop(false)` → no final sync on transition.
- User may play **server id** (stream) while download exists (`AudioPlayerContainer` only uses `local_` when payload says so) → open-session sync path, session expiry → 404 → fallback chain in §3.1.

### 3.7 Display reads server progress only — **confidence: certain** (symptom)

Home + series cards use `user/getUserMediaProgress` (§1.0). With server wrong, bars **must** show ~1%. Fixing sync + store refresh fixes UI without a separate card bug.

### 3.9 Continue Series queue — **confidence: high** (frequency)

`AudioPlayerContainer.buildSeriesQueue` + `PlaybackEndAction.StartNext` — more advances ⇒ more corrupt writes. `e6cb22e` adds shelf/record only; **advance/sync bug is pre-existing**.

---

## 4. Minimal fix plan (implementation PR)

**Primary goal:** Stop **wrong-item** sync on auto-advance; **mark finished** on the book that ended; never POST local/open progress where **player item ≠ session item**. **Secondary:** merged UI + connect-time push (§4.2–4.5).

### 4.0 Rebind syncer + session handoff on advance (addresses confirmed §3.0) — **P0**

1. **`preparePlayer` / session change:** After `currentPlaybackSession = playbackSession`, call **`mediaProgressSyncer.stop(true)`** or **`reset` + `currentPlaybackSession = playbackSession`** on the syncer **before** ExoPlayer loads the new item; **do not** let the 15s timer fire with the previous session. Mirror `AbsAudioPlayer.prepareLibraryItem` handoff.
2. **`playNextQueuedItem` / `startQueuedPlayback`:** **Before** next `preparePlayer`, sync **ending** session with **`currentTime = duration`**, **`isFinished=true`** — **not** gated on `listeningTimerRunning`. Async: await completion callback, **then** `preparePlayer` next (same pattern as podcast `finished` ~919).
3. **`sync()` guard:** If `playerNotificationService.currentPlaybackSession?.mediaItemId` (or `libraryItemId`) **≠** `currentPlaybackSession?.mediaItemId`, **log + skip** (no open-session or local POST). Never combine **new** `getCurrentTimeSeconds()` with **old** session id/title.
4. **`noteSyncFailure` / SessionMissing → LocalSession:** Run **`sendSavedProgress` / `sendLocalProgressSync` only** when stale session’s item **matches** PNS **current** item; on item mismatch after 404, **reopen stream for current session only** — do **not** upsert progress for the prior book.
5. **`pause`/`finished`:** Force-sync when ending book even if timer already stopped; always invoke callbacks so advance does not deadlock.

**Tests (TDD, write first):** `AutoAdvanceSyncTest.kt` — (a) simulate `preparePlayer` B while syncer still bound to A + timer tick → **no** `sendProgressSync(A)` / **no** `sendLocalProgressSync` for A with B’s time; (b) advance queue → A gets finished sync **before** B prepares; (c) repro **“old item progress overwritten with ~17s”** asserted absent.

### 4.1 Fix `shouldSendProgress` / fallback gating (addresses §3.2) — **P1** (after mismatch guard)

- Compare **`currentTime`** (and `pendingMark`) against server `getMediaProgress` result, not timestamps alone.
- Initialize `lastSuccessfulSyncAt` from **local progress `lastUpdate`** or last known good sync, not `playbackSession.updatedAt == 0`.
- When skipping upload, do **not** clear `pendingServerSync` if device position is ahead of server.

**Tests:** Extend `ProgressSyncTest.kt` with Dresden-like case (server 34 s, device 1800 s, server `lastUpdate` newer).

### 4.2 Push audiobook local progress on connect (addresses §3.2) — **P0**

Mirror ebook branch in `syncLocalMediaProgressForUser`: when local `currentTime` / `lastUpdate` ahead → `PATCH /api/me/progress/{id}` or synthetic `sendLocalProgressSync`.

Optionally: after patch, emit progress to WebView / socket-shaped commit.

**Tests:** New Kotlin unit/integration test for audio local-ahead.

### 4.3 Preserve `startedAt` on local session sync (addresses §3.3) — **P1**

When building local `PlaybackSession` for sync, set `startedAt` from existing `LocalMediaProgress.startedAt` (or server progress) instead of **always** `dateNow`, unless discarding progress.

Reduces “Started today” on every play when server already has history.

### 4.4 Instrumentation + hardening (addresses §3.1, §3.4) — **P1**

- Log sync channel, `currentTime`, server `lastUpdate` on each skip (`sendSavedProgress`, local “not sending”).
- On `noteSyncSuccess`, optionally `GET /api/me/progress` verify server `currentTime` moved (debug build).
- Prefer **`local_{id}`** prepare when download exists and user plays from server library (product decision) **or** ensure stream path sync cannot stall after 404.
- Avoid `stop(false)` before a final sync when `currentTime` > server (narrow change).

### 4.5 UI: merged progress getter (addresses §3.5) — **P2**

`getMergedMediaProgress` on cards + update `user.mediaProgress` on `onLocalMediaProgressUpdate` when local is newer — **after** sync fixes, prevents transient UI lag.

### 4.6 Ensure timer bound after prepare — **P1**

- Optionally call `mediaProgressSyncer.play(currentPlaybackSession)` from `preparePlayer` when direct-playing (not only `onIsPlayingChanged`) so rebound is not delayed 15s.
- Audit `ResumePauseClock.applyingRewind` — unrelated to advance bug but still worth regression test.

---

## 5. Tests (TDD order)

| Order | Test file | Reproduces |
| --- | --- | --- |
| 1 | `android/.../AutoAdvanceSyncTest.kt` (new) | **Log repro:** first periodic sync after auto-advance must **not** use **old** session id/title with **new** `currentTime`; ended book gets **finished** sync before next prepare |
| 2 | `android/.../AutoAdvanceSyncTest.kt` | **Server damage repro:** assert **no** `POST /api/session/local` (or open sync) for **prior** `libraryItemId` with ~17s after advance |
| 3 | `android/.../ProgressSyncTest.kt` | `shouldSendProgress` position-aware case (§4.1) |
| 4 | `android/.../SyncLocalMediaProgressTest.kt` (new) | Audio local-ahead triggers PATCH (§4.2) |
| 5 | `store/user.mergedProgress.test.mjs` (new) | Server 0.01 vs local 0.45 → merged 0.45 |
| 6 | `utils/continueSeriesShelf.test.mjs` | Already uses `getProgress`; ensure merged getter compatible |

Existing `ProgressSyncTest.kt` must keep passing; extend, do not break “newer device” protection when server is ahead in **both** dimensions.

---

## 6. Recovery (existing installs)

**Jason’s four books (~1%, not finished, Started 2026-12-09):** Each was the **previous** book in an auto-advance pair; server row matches **~17–18 s** corrupt write, not true listen position.

| Action | Recommendation |
| --- | --- |
| **Server / web UI** | **Manual:** Mark **finished** (or set `currentTime` / progress) for **07.1, 07.2, 08, Dead Beat** (exact titles from library) — user knows he completed them. |
| **Automatic server repair from app** | **Should not** by default — no reliable signal which ~1% rows are corrupt vs intentional; bulk “fix” risks data loss. After §4.2, **optional** future “push local ahead” could help **if** Realm still has true position — **not** a substitute for marking finished when local also shows corrupt. |
| **After fix ships** | New listens + advance will stop corrupting; §4.2 may push **local-ahead** on connect for books still at real position in Realm. |
| **Re-listen** | Only if neither server nor local has truth. |

**Without fix + without manual server edit:** Progress stays wrong; opening app may **pull** server ~1% onto device (`syncLocalMediaProgressForUser` server-newer branch).

---

## 7. Logs on the phone (confirmed Dec 9 — patterns below)

**In-app:** Settings → developer / logs if exposed; or call native `AbsLogger.getAllLogs` (logs stored in Realm via `DeviceManager.dbManager.saveLog`).

**Filter tags (logcat or exported AbsLogger):**

| Tag / prefix | Look for |
| --- | --- |
| `MediaProgressSync` / `MediaProgressSyncer` | `Saved local progress`, `Successfully synced`, `Not sending local progress to server`, `Progress sync failed`, `leaving it in place` |
| `ApiHandler` | `syncLocalMediaProgressForUser`, `sendSyncLocalSessions`, `progressSynced` |
| `socket` | `auth failed`, `connected` / `disconnected` |
| `ApiHandler` / `Token refresh` | 401 loops, refresh rejected |
| `default` | `syncLocalSessions: Failed` |

**Confirmed smoking-gun pattern (auto-advance):**

- `preparePlayer` opens **new** session → ~15s later sync line shows **previous title** + **previous session id** + **currentTime ~17s**.
- `ERROR sync failed kind=SessionMissing channel=LocalSession` → `ReopenSession` → subsequent syncs use **new** book title/session correctly.

**Other patterns:**

- Repeated **`Not sending local progress`** → missing `libraryItemId` / server mismatch.
- **`leaving it in place`** → `shouldSendProgress` (secondary).

---

## 8. Verification checklist (implementation PR)

1. Unit tests in §5 pass (`npm test`, `./gradlew :app:testDebugUnitTest`).
2. Manual: play downloaded book 2+ minutes on server library → library card % increases without app restart.
3. Manual: series auto-advance — **prior** book **finished** on server; **no** ~1% on prior after **~20s** on next book.
4. Manual: airplane mode play → online → server advances.
5. Regression: second device ahead still wins when server `currentTime` truly newer.
6. `/review-bugbot` + CI green.

---

## 9. Questions for Jason

1. After finishing **07.2**, did playback **auto-start 7.3** (Continue Series / series queue)?
2. Was **Continue Series** enabled in device settings for that listen?
3. When you **reopen** 07.2 now, does resume feel **finished** locally or mid-book (~34 s)?
4. Play **07.2** (or any short book) for **2 minutes** with AbsLogger export — any `MediaProgressSyncer` “Successfully synced” lines? Any `listeningTimerRunning` / `play …` on start?
5. Exact **APK / build** if known (`7fdbaa0` vs `e6cb22e` or Play internal build)?

---

## 10. Implementation PR scope estimate

| Area | Files (expected) |
| --- | --- |
| Vue store + cards | `store/user.js`, `LazyBookCard.vue`, `LazyListBookCard.vue`, `pages/item/*`, `AudioPlayerContainer.vue` |
| Android sync + player | `MediaProgressSyncer.kt`, `PlayerNotificationService.kt`, `PlaybackQueue.kt`, `ProgressSync.kt`, `ApiHandler.kt` |
| Tests | `store/user.mergedProgress.test.mjs`, `ProgressSyncTest.kt`, new Kotlin sync test |

Single implementation PR is reasonable; split only if Jason wants UI-only ship first.