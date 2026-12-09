# Plan: Stale book progress on Android (home + series shelves show ~1%)

**Status:** Plan only — no implementation in this PR. Implementation waits for Jason’s go-ahead.

**Repo:** `rgeldr/audiobookshelf-app` (fork of `advplyr/audiobookshelf-app`). **Scope:** Android-first (REDMAGIC 12 Pro; home widget, Android Auto, lock screen, mostly downloaded mp3/m4b at 1.25×, self-hosted server).

**Problem:** The phone app is not updating book progress. The last four books Jason listened to (~one week) still show about **1%** even though he has listened much further.

**Owner-confirmed (where it looks wrong):**

- **Home page** — progress bars on horizontal shelves (e.g. Continue Listening, Recently Added, Continue Series entities, etc.).
- **Series page** — per-book progress bars on series book cards (`/bookshelf/series/:id`).

Both use the **same card components and the same getter** (§1.0). The Continue Series **overlay does not fix** card progress display (§1.0.3).

**Still unconfirmed:**

| Question | Why it matters |
| --- | --- |
| Does the **server web UI** show correct progress for the same titles? | Separates **(a) sync not reaching server** vs **(b) server correct but app UI stale**. |
| When reopening a title, does **playback resume** near the real position or snap back to ~1%? | Separates **display-only** from **position not being saved** locally. |
| Is the main **library** grid/list also ~1%? (Not confirmed yet.) | Same cards as series if so; if library looks correct, narrowing would be surprising and worth re-checking. |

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

**Implication:** Scenario **(b)** — server and/or local Realm correct, UI stuck on stale server snapshot — is **architecturally likely** for downloaded listening without requiring a sync bug.

### 1.2 Native Android: save and sync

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

### 1.3 Startup reconciliation (`syncLocalSessions`)

`layouts/default.vue` → `$db.syncLocalSessionsWithServer` → native `AbsDatabase.syncLocalSessionsWithServer`:

1. `ApiHandler.syncLocalMediaProgressForUser`
2. `sendSyncLocalSessions` for unsynced `PlaybackSession` rows

`syncLocalMediaProgressForUser` (`ApiHandler.kt` ~853–922) compares server `user.mediaProgress` to Realm local progress:

- Server **newer** → overwrite local (can pull server ~1% **onto** device if server is stale-but-recent — see §2.3).
- Local **newer** → **only ebooks** get `PATCH /api/me/progress/{id}`; **audiobook local-ahead has no push branch** (same as upstream `advplyr`). Counted as “up-to-date” with **no server update**.

So **audio progress ahead of server is not flushed on app open**; recovery depends on in-play `sendLocalProgressSync` or saved playback sessions.

### 1.4 Socket updates

`plugins/server.js` listens for `user_item_progress_updated` → `user/updateUserMediaProgress`. If the socket is disconnected or `auth_failed` while HTTP sync succeeds, **`user.mediaProgress` in Vue can lag** until next full user fetch — library cards stay stale even when the server is correct.

### 1.5 What the UI reads (summary)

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
| **Keep playing when sync fails** | PR #8, `985da879`, `ProgressSync.kt`, `MediaProgressSyncer.kt` | Retries; local session fallback; `shouldSendProgress` gate | **Medium–high:** can **block** server updates while local saves continue; UI stays on server % |
| **Non-blocking token refresh** | PR #11, `ApiHandler.kt`, `TokenRefresh.kt` | 401 → refresh → retry; play/stream not blocked | **Medium:** failed refresh on sync requests → prolonged `pendingServerSync`; fewer socket updates |
| Lock-screen pause / 5‑min buffer / stream recovery | `PauseResume.kt`, `StreamRecovery.kt` | Playback survival | Low for **stuck %** unless sessions never enter `mediaProgressSyncer.play` |
| Widget cold start / resume bookmark | PR #15–16, `PauseResume.kt`, `PlayerNotificationService.kt` | Play without WebView | **Medium:** if `libraryItemId` / `serverConnectionConfigId` missing on session → **no** `sendLocalProgressSync` (`MediaProgressSyncer.kt` ~286–300, `sendSavedProgress` ~347–350) |
| Auto-advance series/playlists | `PlayerNotificationService.kt` | New sessions on track end | Low unless advance opens sessions that never sync |
| **Rewind on resume** | PR #17–18, `ResumeRewind.kt`, `PlayerListener.kt` | Seeks back on manual resume | Low for flat ~1%; affects position not bar |
| **Continue Series overlay** | PR #20–21, `e6cb22e`, `continueSeriesShelf.js` | Shelf ordering; **does not write progress** | **Low** for stuck % |
| Progress bar drag | PR #2 | UI only | None |

**Upstream behavior retained:** ebook-only push when local is newer in `syncLocalMediaProgressForUser`; Vue **does not merge** local+server for main library (not introduced by fork).

---

## 3. Most likely root causes (ranked)

### 3.1 Display: server getter only for downloaded listening — **confidence: very high**

**Evidence:** Jason sees stale bars on **home shelves and series page**; both route through `LazyBookCard` / `LazyListBookCard` → **`user/getUserMediaProgress`** (§1.0). `isLocal` is false for server library entities even with downloads attached. Native playback updates **`globals.localMediaProgress` only** (`AudioPlayerContainer.vue` ~388–390). **`mergedMediaProgress` does not feed card UI** — only Continue Series shelf assembly.

**Symptoms:** ~1% on home + series bars; player may still resume correctly if Realm/local session is ahead. Server **may** be correct if HTTP/socket updated `user.mediaProgress` but cards never read local; **may** be wrong if sync failed.

**Covers:** Scenario **(b)** definitely; **(a)** if sync also failed. **Not** explained by Continue Series overlay alone.

### 3.2 Sync: audio local-ahead never pushed on connect + aggressive `shouldSendProgress` — **confidence: medium–high**

**Evidence:** `syncLocalMediaProgressForUser` “local newer” branch only patches ebooks (~902–912); audiobooks fall through to `numLocalMediaProgressUptToDate` with **no** `PATCH`/`/api/session/local`. Fork `sendSavedProgress` can refuse upload when `server.lastUpdate > lastSuccessfulSyncAt` regardless of `currentTime` gap.

**Symptoms:** Week of listening with failed or intermittent `sendLocalProgressSync` / open-session sync → server stuck ~1%; app shows ~1% everywhere; **local Realm may still be ahead** until server-overwrite if server `lastUpdate` wins on connect.

**Covers:** Scenario **(a)** primary; worsens **(b)**.

### 3.3 Server overwrites local on connect with stale-but-newer `lastUpdate` — **confidence: medium**

**Evidence:** `syncLocalMediaProgressForUser` when `mediaProgress.lastUpdate > localMediaProgress.lastUpdate` calls `localMediaProgress.updateFromServerMediaProgress` (~876–900). If server record was touched at ~1% with a recent timestamp, **local advances get wiped** on app open.

**Symptoms:** Resume jumps backward after restart; matches **if** Jason sees wrong play position after cold start (ask in confirmation).

### 3.4 Session linkage gaps (widget / native-only start) — **confidence: medium** for widget-heavy use

**Evidence:** `sendLocalProgressSync` requires non-empty `libraryItemId` and matching `serverConnectionConfigId`. Widget resume paths (`PauseResume.kt`, `PlayerNotificationService.kt`) can play from bookmark when `libraryItem` is null for downloads.

**Symptoms:** Local save works; server never receives updates; UI shows server ~1%.

### 3.5 Socket / Vue store not refreshed after successful HTTP sync — **confidence: medium** if web UI is correct

**Evidence:** Successful sync updates server; Vue needs `user_item_progress_updated` or manual merge. Socket auth failures do not block native sync.

**Symptoms:** Server web UI correct; app cards wrong until re-login or pull-to-refresh user.

### 3.6 Continue Series / rewind — **confidence: low**

No code path writes progress; rewind only adjusts seek on resume.

---

## 4. Minimal fix plan (implementation PR)

**Assumption unless Jason says otherwise:** Downloaded playback from the **server library** (not the separate local-only bookshelf) is the main path.

### 4.1 Centralize merged progress for UI (addresses 3.1, 3.5 display leg)

1. Add getter `user/getMergedMediaProgress(libraryItemId, episodeId?)` in `store/user.js` (or `store/globals.js`) — same logic as `mergedMediaProgress` in `pages/bookshelf/index.vue` (~127–146): compare `lastUpdate`, prefer higher `currentTime` when timestamps tie-break.
2. Use it in `LazyBookCard.vue`, `LazyListBookCard.vue`, `pages/item/_id/index.vue`, `pages/item/_id/_episode/index.vue`, and other `getUserMediaProgress` call sites that represent **server** items with possible downloads.
3. On `onLocalMediaProgressUpdate`, if `local.libraryItemId` is set, **also** update `user.mediaProgress` when local is newer (mirror socket handler in `layouts/default.vue` ~292–309) so cards react without waiting for socket.

**Success criteria:** With only local Realm advanced (mock store), library card % matches local; with server ahead on socket event, server wins.

### 4.2 Push audio when local is ahead on connect (addresses 3.2)

In `ApiHandler.syncLocalMediaProgressForUser`, add branch parallel to ebook patch when:

`localMediaProgress.lastUpdate > mediaProgress.lastUpdate` **and** `localMediaProgress.currentTime > mediaProgress.currentTime` (or `progress` greater),

→ `PATCH /api/me/progress/{libraryItemId}` with `currentTime`, `progress`, `isFinished`, `lastUpdate` **or** `sendLocalProgressSync` from a minimal `PlaybackSession` built from `LocalMediaProgress`.

Emit / notify WebView to refresh that progress entry.

**Success criteria:** Unit test with fake user + local list: server at 1%, local at 40% → PATCH invoked once.

### 4.3 Tighten `shouldSendProgress` for local-session fallback (addresses 3.2)

Extend `shouldSendProgress` (or wrap in `MediaProgressSyncer.sendSavedProgress`) to compare **positions**, not only timestamps:

- If `pendingMark.currentTime` (or session `currentTime`) **>** server `currentTime` by more than a small epsilon (e.g. 30s), **allow** send even when `server.lastUpdate > lastSuccessfulSyncAt`.
- Keep timestamp guard when server is ahead in **both** time and position (true other-device update).

**Success criteria:** Kotlin test: server `lastUpdate=200`, `currentTime=60` (1% of 6000s book), device `currentTime=1800`, `lastSuccessfulSyncAt=100` → **should send** = true.

### 4.4 After successful native sync, update Vue user store (addresses 3.5)

On `noteSyncSuccess` path, optionally emit Capacitor event with library item id + currentTime so JS runs `user/updateUserMediaProgress` (or refetch `GET /api/me/progress/{id}`). Avoid waiting for socket.

**Success criteria:** Integration test or plugin test: mock successful `sendLocalProgressSync` → JS store progress increases.

### 4.5 Optional hardening (only if logs implicate widget path)

When creating/resuming sessions from widget bookmark, ensure `libraryItemId` and `serverConnectionConfigId` are set on `PlaybackSession` for downloaded items (`LocalLibraryItem.libraryItemId`).

---

## 5. Tests (TDD order)

| Order | Test file | Reproduces |
| --- | --- | --- |
| 1 | `store/user.mergedProgress.test.mjs` (new) | Server 0.01 vs local 0.45 → merged 0.45 |
| 2 | `android/.../ProgressSyncTest.kt` | `shouldSendProgress` position-aware case (§4.3) |
| 3 | `android/.../SyncLocalMediaProgressTest.kt` (new) | Audio local-ahead triggers PATCH (§4.2) |
| 4 | `utils/continueSeriesShelf.test.mjs` | Already uses `getProgress`; ensure merged getter compatible |

Existing `ProgressSyncTest.kt` must keep passing; extend, do not break “newer device” protection when server is ahead in **both** dimensions.

---

## 6. Recovery (existing installs)

| Situation | After fix ships |
| --- | --- |
| **Local Realm ahead, server behind** | Open app online → `syncLocalMediaProgressForUser` (§4.2) pushes; or play-pause 15s to trigger `sendLocalProgressSync`; merged UI (§4.1) shows correctly immediately from local. |
| **Server correct, Vue stale only** | §4.1 + §4.4 fix display without re-listening. Pull user or restart app may suffice today. |
| **Server and local both wrong** | Manual seek / server web UI / discard progress. Fix does not reconstruct lost listening history. |
| **Stuck pending sessions in Realm** | `syncLocalSessions` on connect already sends saved `PlaybackSession` rows; verify logs for `sendSyncLocalSessions` `progressSynced=true`. |

**Will ~1% fix itself without a code change?** Unlikely if sync has been failing or UI never reads local; a one-time **online app open** after §4.2 may push local ahead; **without** §4.1, cards can still lie even after server is fixed until socket or re-login.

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

1. On the **server web UI**, are the four titles still ~1% or at the real position?
2. When you **reopen** a book (from home or series), does audio resume where you expect, or near the start?
3. Does the main **library** tab show the same ~1% on those books, or only home + series?
4. Do you usually start from the **home widget** / lock screen, or from inside the app?
5. Any **progress sync** toast or error icon on the player cover in the last week?

---

## 10. Implementation PR scope estimate

| Area | Files (expected) |
| --- | --- |
| Vue store + cards | `store/user.js`, `LazyBookCard.vue`, `LazyListBookCard.vue`, `pages/item/*`, `AudioPlayerContainer.vue` |
| Android sync | `ApiHandler.kt`, `ProgressSync.kt`, `MediaProgressSyncer.kt` (small) |
| Tests | `store/user.mergedProgress.test.mjs`, `ProgressSyncTest.kt`, new Kotlin sync test |

Single implementation PR is reasonable; split only if Jason wants UI-only ship first.