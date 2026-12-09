# Plan: Stale book progress on Android (home + series shelves show ~1%)

**Status:** Plan only — no implementation in this PR. Implementation waits for Jason’s go-ahead.

**Repo:** `rgeldr/audiobookshelf-app` (fork of `advplyr/audiobookshelf-app`). **Scope:** Android-first (REDMAGIC 12 Pro; home widget, Android Auto, lock screen, mostly downloaded mp3/m4b at 1.25×, self-hosted server).

**Problem:** The phone app is not updating book progress. The last four books Jason listened to (~one week) still show about **1%** even though he has listened much further.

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

**Interpretation:** At most one early server write (~34 s ≈ 1% of 56 min) may have landed; the **sync pipeline did not run or did not reach the server** for the rest of the book **including at end**. “Started 2026-12-09” matches **first touch today**, not “reset on every play” as the sole explanation.

**Still unconfirmed:**

| Question | Why it matters |
| --- | --- |
| When reopening a title, does **playback resume** near the real position or snap back to ~1%? | Local Realm/bookmark ahead vs server/server-pull on resume. |
| Play starts with **`local_` id** or **server library item id** for downloaded books? | Chooses `/api/session/local` vs `/api/session/:id/sync` path (§1.2). |
| Main **library** grid — same ~1%? | Expected yes (same cards). |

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

**Dresden case:** Finished today + likely **Continue Series** queue → strong fit for **§3.0 timer never running** and/or **§3.8 auto-advance skipping `finished()`**, explaining **not finished** on server after full listen.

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
| **Keep playing when sync fails** | PR #8, `985da879`, `ProgressSync.kt`, `MediaProgressSyncer.kt` | Retries; local session fallback; `shouldSendProgress` gate | **High (primary suspect):** can **block further server updates** after first ~1% sync while playback continues |
| **Non-blocking token refresh** | PR #11, `ApiHandler.kt`, `TokenRefresh.kt` | 401 → refresh → retry; play/stream not blocked | **Medium:** failed refresh on sync requests → prolonged `pendingServerSync`; fewer socket updates |
| Lock-screen pause / 5‑min buffer / stream recovery | `PauseResume.kt`, `StreamRecovery.kt` | Playback survival | Low for **stuck %** unless sessions never enter `mediaProgressSyncer.play` |
| Widget cold start / resume bookmark | PR #15–16, `PauseResume.kt`, `PlayerNotificationService.kt` | Play without WebView | **Medium:** if `libraryItemId` / `serverConnectionConfigId` missing on session → **no** `sendLocalProgressSync` (`MediaProgressSyncer.kt` ~286–300, `sendSavedProgress` ~347–350) |
| **Auto-advance / series queue** | `playNextQueuedItem`, `PlaybackQueue.kt` | Skips `finished()` when `!listeningTimerRunning`; no `stop(sync)` before next `preparePlayer` | **High** for finished book + advance to 7.3 |
| **Rewind on resume** | PR #17–18, `7fdbaa0`, `PlayerListener.kt` | Early `return` while `applyingRewind`; removed old `checkCurrentSessionProgress` on long pause | **Medium–high** for **timer never started** |
| **Continue Series overlay** | PR #20–21, `e6cb22e` | `recordFromPlaybackSession` on `preparePlayer` only; **no** progress API | **Low** for stuck %; **enables queue** → auto-advance path |
| Progress bar drag | PR #2 | UI only | None |

**Upstream behavior retained:** ebook-only push when local is newer in `syncLocalMediaProgressForUser`; Vue **does not merge** local+server for main library (not introduced by fork).

---

## 3. Most likely root causes (ranked) — server wrong = sync path

**Dresden 07.2 constraint:** A **complete** listen ending **today ~1 PM MST** with server still at **1% + not finished** rules out “display-only” as the main failure. Either the **15s timer never drove server sync** for ~56 min, and/or **end-of-book `finished` / `pause` sync never ran** — especially on the **auto-advance** path to the next series book (§1.2.2).

| Dresden example | Rough math |
| --- | --- |
| 56 min duration | 3360 s total |
| 1% progress | ~34 s `currentTime` |
| 15 s sync interval | **~224** possible ticks in one sitting — **0–1** reaching server implies systemic skip/fail, not drift |

### 3.0 `listeningTimerRunning` never true (or server leg never sent) — **confidence: very high** for full listen stuck at 1%

**Symptoms:** Matches Dresden (finished, server not finished); also matches “week of listening” if most sessions never establish the timer.

**How it happens:**

1. **`mediaProgressSyncer.play()` never runs** — `PlayerListener.onIsPlayingChanged` returns early (`applyingRewind`, buffering edge, `lazyIsPlaying` dedup) before ~129; or `currentPlaybackSession` null on syncer.
2. **Timer runs but only `saveLocalProgress`** — server branch skipped (`!hasNetworkConnection`, `!isConnectedToSameServer`, empty `libraryItemId`, `shouldSyncServer` false on metered &lt;60s — still should sync every 60s on cellular for 56 min).
3. **Timer started then `pause()` stopped it** and **`play()` did not restart** on resume (less likely for continuous 56 min without pause).

**Effect:** `pause()` / `finished()` at end are **immediate returns** — **no** final position, **no** `isFinished` on server. Auto-advance goes straight to 7.3 (§3.8).

**Verify:** AbsLogger for entire 07.2 session — absence of `MediaProgressSyncer` “Successfully synced” / presence of only one early success; check `isPlaying=true` without matching `play Dresden…` log line.

### 3.8 Auto-advance skips completion sync — **confidence: high** when Continue Series queue active

**Evidence:** `playNextQueuedItem` ~963–967; `finished()` requires `listeningTimerRunning`. Podcast path differs (~919). `PlaybackEndAction.Stop` never calls `finished()` (~893–894).

**Dresden 7.2 → 7.3:** With `continueSeries` + series queue (`AudioPlayerContainer.buildSeriesQueue`), end action is **`StartNext`**. If §3.0 applies or pause cleared the timer first, **7.2 is never marked finished on server** even after full play.

**Note:** e6cb22e did **not** change this logic — only added queue population on JS side and `recordFromPlaybackSession` on prepare. Bug is **pre-existing**; Continue Series **exposes** it more often.

### 3.1 Subsequent server syncs blocked after first ~1% — **confidence: high** (if timer *did* run)

**Mechanisms to verify in logs:**

1. **`shouldSendProgress` + open-session 404 fallback** (`MediaProgressSyncer.sendSavedProgress`): After first open-session sync, server `lastUpdate` is **today**. If open session later 404s, fallback compares timestamps only. If server `lastUpdate > lastSuccessfulSyncAt` but **`currentTime` is still ~34 s** while device is at 45 min, upload is **skipped** and `pendingServerSync` cleared (~358–362). Intended for multi-device; **false positive** when server progress is stale but freshly timestamped.

2. **`lastSuccessfulSyncAt` bootstrapped to `playbackSession.updatedAt`**: New local sessions start with **`updatedAt = 0`** (`LocalLibraryItem.getPlaybackSession`). On `start()`, `lastSuccessfulSyncAt = playbackSession.updatedAt` (~72–83). Until first `noteSyncSuccess`, interaction with `shouldSendProgress(0, serverLastUpdate)` → **false** (server time always > 0) → **blocks fallback** while on `SyncChannel.LocalSession`.

3. **In-play sync failures (401/5xx/network)** after first success: PR #8 keeps playing; errors logged under `MediaProgressSyncer` / `ApiHandler`; user may not notice (toast rate-limited 5 min).

4. **`isConnectedToSameServer` / missing `libraryItemId`**: Local path skips `sendLocalProgressSync` entirely (~286–300). Would imply **zero** server updates — less consistent with “Started today at 1%” unless stream path fired once.

### 3.2 Audio progress not flushed on app open — **confidence: high** (recovery gap)

`syncLocalMediaProgressForUser` does **not** `PATCH` audiobook progress when local Realm is ahead of server (only ebooks, ~902–912). `local-all` only sends **saved `PlaybackSession` rows** — removed after successful in-play sync (`noteSyncSuccess` ~384). If in-play sync stalled, **opening the app does not push** local listening from `LocalMediaProgress`.

### 3.3 New session metadata every play (“Started today”) — **confidence: medium–high** (explains date, not stuck % alone)

Each local prepare generates new `startedAt` (§1.2.1). Server may display **Started 2026-12-09** from the **first successful** `/api/session/local` today even if the user listened earlier in the week **without successful server sync**. Each **widget / cold `openServerSession`** also calls `playLibraryItem` again (new server session).

**Not the same as “reset progress to 0 on every play”** for local **playback position** (Realm `currentTime` is loaded unless finished) — but **can reset server-facing `startedAt`** and contribute to confusing metadata.

### 3.4 Widget / stream session churn + `stop(false)` — **confidence: medium**

- `openServerSession`: new `playLibraryItem` per cold resume; `positionToResume` may prefer **server** position if `progress.lastUpdate > bookmark.savedAt` (`PauseResume.kt` ~352–359) — can **start** at server 1% even when bookmark is ahead.
- `reopenPlayback` / transcode: `stop(false)` → no final sync on transition.
- User may play **server id** (stream) while download exists (`AudioPlayerContainer` only uses `local_` when payload says so) → open-session sync path, session expiry → 404 → fallback chain in §3.1.

### 3.5 Display reads server progress only — **confidence: certain** (symptom, not cause)

Home + series cards use `user/getUserMediaProgress` (§1.0). With server wrong, bars **must** show ~1%. Fixing sync + store refresh fixes UI without a separate card bug.

### 3.6 Continue Series shelf / JS merge — **confidence: low** for sync

Does not call progress APIs. **Does** install **playback queue** → triggers §3.8 more often when setting enabled.

### 3.7 Build scope (`7fdbaa0` vs `e6cb22e`) — **confidence: n/a** (narrowing)

| Commit | Native progress-related diff |
| --- | --- |
| `7fdbaa03` (rewind-on-resume) | `PlayerListener.kt` refactor: `ResumePauseClock`, `applyingRewind` early return, pause clock, removed commented `checkCurrentSessionProgress` |
| `e6cb22e9` (Continue Series) | Single line: `ContinueSeriesActivity.recordFromPlaybackSession` in `preparePlayer` |

**Conclusion:** Investigate **§3.0 / §3.8** and PR #8 `shouldSendProgress` on either build; e6cb22e alone is unlikely to **introduce** “no sync for 56 min” except via **queue → auto-advance**.

---

## 4. Minimal fix plan (implementation PR)

**Primary goal:** Reliable **phone → server** position updates during and after playback. **Secondary:** UI reads merged progress so brief server lag does not show ~1% while local is ahead.

### 4.0 End-of-book and auto-advance sync (addresses §3.0, §3.8) — **P0**

- Add **`syncProgressForce`** (or similar) used when `!listeningTimerRunning` but `currentPlaybackSession` has `currentTime > 0` / `STATE_ENDED`: run `sync(true, …)` and/or **`finished`** semantics (`currentTime = duration`, server `isFinished`).
- **`playNextQueuedItem`**: always run completion sync for the **ending** session **before** `startNext()` / `preparePlayer` next — **do not** gate on `listeningTimerRunning`. Invoke `cb` even when no-op.
- **`handlePlaybackEnded` + `Stop`**: call same completion sync for non-queue book finish (not only `holdPausedNearEnd`).
- Fix **`pause`/`finished` early return** to call `cb()` and/or delegate to force sync so `PlayerListener` never stalls waiting.

**Tests:** Kotlin — timer never started + `handlePlaybackEnded` with queue → assert `sendLocalProgressSync` or `sendProgressSync` with `currentTime ≈ duration`; auto-advance does not call `preparePlayer` until completion callback fires.

### 4.1 Fix `shouldSendProgress` / fallback gating (addresses §3.1) — **P0**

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

### 4.6 Ensure timer starts after prepare (addresses §3.0) — **P1**

- After `preparePlayer`, if `playWhenReady` and player playing, assert `listeningTimerRunning` or call `mediaProgressSyncer.play(currentPlaybackSession)` from `STATE_READY` if missing.
- Audit `ResumePauseClock.applyingRewind` early return: do not skip the **only** `isPlaying=true` that starts sync; narrow guard to rewind seek window only.

**Tests:** Regression for rewind build — play → must log timer start within one `STATE_READY`.

---

## 5. Tests (TDD order)

| Order | Test file | Reproduces |
| --- | --- | --- |
| 1 | `android/.../AutoAdvanceSyncTest.kt` (new) | Queue advance with `!listeningTimerRunning` still completion-syncs finished book (Dresden §3.8) |
| 2 | `android/.../ProgressSyncTest.kt` | `shouldSendProgress` position-aware case (§4.1) |
| 3 | `android/.../SyncLocalMediaProgressTest.kt` (new) | Audio local-ahead triggers PATCH (§4.2) |
| 4 | `store/user.mergedProgress.test.mjs` (new) | Server 0.01 vs local 0.45 → merged 0.45 |
| 5 | `utils/continueSeriesShelf.test.mjs` | Already uses `getProgress`; ensure merged getter compatible |

Existing `ProgressSyncTest.kt` must keep passing; extend, do not break “newer device” protection when server is ahead in **both** dimensions.

---

## 6. Recovery (existing installs)

| Situation | After fix ships |
| --- | --- |
| **Local Realm ahead of server (likely for week of listening)** | §4.2 push on app open; or play 30s online after fix. Jason should **not** need to re-listen entire books if Realm retained position. |
| **Server and local both at ~1%** | No automatic recovery of lost time; manual seek or discard progress on server. |
| **Wrong “Started” date only** | §4.3 metadata fix going forward; optional one-time server/admin correction for display. |

**Without a code change:** Server will **not** catch up from device — connect-time flush does not PATCH audio today (§3.2).

---

## 7. Logs on the phone (if root cause still unclear)

**In-app:** Settings → developer / logs if exposed; or call native `AbsLogger.getAllLogs` (logs stored in Realm via `DeviceManager.dbManager.saveLog`).

**Filter tags (logcat or exported AbsLogger):**

| Tag / prefix | Look for |
| --- | --- |
| `MediaProgressSync` / `MediaProgressSyncer` | `Saved local progress`, `Successfully synced`, `Not sending local progress to server`, `Progress sync failed`, `leaving it in place` |
| `ApiHandler` | `syncLocalMediaProgressForUser`, `sendSyncLocalSessions`, `progressSynced` |
| `socket` | `auth failed`, `connected` / `disconnected` |
| `ApiHandler` / `Token refresh` | 401 loops, refresh rejected |
| `default` | `syncLocalSessions: Failed` |

**Interpretation cheat sheet:**

- Repeated **`Not sending local progress`** → check `libraryItemId`, `isConnectedToSameServer`, network.
- **`Successfully synced local progress`** but UI unchanged → supports **3.1 / 3.5** (display/store).
- **`leaving it in place`** → **3.2** `shouldSendProgress` block.
- **`syncLocalMediaProgressForUser` … updated from X to Y** with small X → **3.3** server pull overwrote local.

---

## 8. Verification checklist (implementation PR)

1. Unit tests in §5 pass (`npm test`, `./gradlew :app:testDebugUnitTest`).
2. Manual: play downloaded book 2+ minutes on server library → library card % increases without app restart.
3. Manual: airplane mode play → online → server web UI progress advances within one sync interval.
4. Regression: second device ahead still wins when server `currentTime` truly newer.
5. `/review-bugbot` + CI green.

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
| Android sync | `ApiHandler.kt`, `ProgressSync.kt`, `MediaProgressSyncer.kt` (small) |
| Tests | `store/user.mergedProgress.test.mjs`, `ProgressSyncTest.kt`, new Kotlin sync test |

Single implementation PR is reasonable; split only if Jason wants UI-only ship first.