# Plan: Continue Series on any play (home shelf)

**Status:** Plan only — no implementation in this PR. Implementation waits for Jason’s go-ahead.

**Repo:** `rgeldr/audiobookshelf-app` (fork of `advplyr/audiobookshelf-app`). **Scope:** Android-first (Jason’s daily driver: in-app home, widget, lock screen/notification, Android Auto, offline downloads). Shared Vue/JS shelf merge benefits any Capacitor target; native play hooks are required so widget/Auto/notification starts count when the WebView is not in the loop.

**Problem:** The home page **Continue Series** shelf does not show a series Jason is actively listening to.

**Requested behavior:**

1. Add a series to **Continue Series** whenever **any** book in that series is played, from any entry point (home shelves, item page, library list/grid, series page, playlists, collections, auto-advance queue, home widget, lock screen/notification resume, Android Auto, downloaded/offline playback).
2. The **Up Next** book for that series must follow **series sequence** (numeric sort, decimals like `1.5`, missing sequence, books in multiple series) — not add order or title.

---

## Standing rules (implementation PR)

These apply to the follow-up implementation work (same as other fork plans):

1. **Karpathy guidelines** (`.cursor/rules/karpathy-guidelines.mdc`): state assumptions before coding; smallest change that satisfies the request; surgical edits only; define verifiable success criteria and verify before claiming done.
2. **TDD:** write a **failing** unit test that reproduces the bug or pins the new behavior **before** production code. Pure visual layout tweaks are exempt only if called out in the plan (none here).
3. **Unit tests** for all new and changed production code (JS `node:test`; Kotlin `testDebugUnitTest` where native code changes).
4. **`/review-bugbot`** on the implementation PR; fix every finding with tests. If Bugbot is unavailable in the session, manual diff review against this plan and say so in the PR.
5. **CI green** before merge (`npm test` for touched JS; `./gradlew :app:testDebugUnitTest` for touched Kotlin).

**Out of scope unless Jason asks:** upstream server PR (optional alternative noted below), iOS-only shelf polish, changing server `onlyShowLaterBooksInContinueSeries` library setting semantics, redesigning the entire home shelf pipeline.

---

## 1. Root cause — how the home shelf is built today

### 1.1 App (this repo)

| Step | Location | Behavior |
| --- | --- | --- |
| Home route | `pages/bookshelf/index.vue` | Renders `shelves` via `<bookshelf-shelf>` (`components/bookshelf/Shelf.vue`). |
| Fetch | `fetchCategories()` | If online + logged in: `GET /api/libraries/:libraryId/personalized?minified=1&include=rssfeed,numEpisodesIncomplete`. |
| Assignment | `this.shelves = categories.map(...)` | **No client-side logic** for `continue-series`; shelves are whatever the server returns (plus local-only shelves for matching media type). |
| Offline fallback | Same file | Local-only shelves from downloaded items (`getLocalMediaItemCategories`); **no Continue Series** locally today. |
| Throttle | 5s debounce per library | Re-fetch on library change, network reconnect, user login, `audiobookAdded`. |

Android Auto / native browse caches personalized data in `MediaManager.populatePersonalizedDataForLibrary` but **explicitly skips** `continue-series` (and continue-listening) when building Auto caches — that is unrelated to the in-app home shelf, which uses the Vue path above.

### 1.2 Server (`advplyr/audiobookshelf` — not in this repo)

Endpoint: `LibraryController` → `LibraryItem.getPersonalizedShelves()` → `libraryFilters.getLibraryItemsContinueSeries()` → `libraryItemsBookFilters.getContinueSeriesLibraryItems()`.

**Continue Series shelf is computed entirely on the server.** Relevant logic (current upstream `server/utils/queries/libraryItemsBookFilters.js`, `getContinueSeriesLibraryItems`):

A series is included only if **all** of the following hold:

| Rule | SQL / logic (paraphrased) |
| --- | --- |
| Not hidden | Series id not in `user.extraData.seriesHideFromContinueListening`. |
| At least one finished book | ∃ book in series with `mediaProgress.isFinished = 1` for this user. |
| At least one unfinished book | ∃ book in series with unfinished progress (optionally: sequence **greater than** max finished sequence when library setting `onlyShowLaterBooksInContinueSeries` is on). |
| **No book in progress** | **No** book in series with `isFinished = 0` **and** `currentTime > 0`. |
| Shelf entity | First unfinished book in **sequence order** (`CAST(sequence AS FLOAT) ASC NULLS LAST`) for that series; shelf ordered by `max(mediaProgress.updatedAt)` per series (`recent_progress DESC`). |

**Separate shelf:** **Continue Listening** uses `progress = in-progress` and **includes** the book Jason is actively playing.

### 1.3 Why Jason’s current series is missing (confirmed)

**Assumption (to validate with Jason):** He is listening to a book in a series that is **in progress** (`currentTime > 0`, not finished). That is the common case for “I’m on book N of a series.”

**Mechanism:** The server **deliberately excludes** any series that has an in-progress book from `continue-series` (see “No book in progress” row above). The app displays the server list unchanged, so the series **cannot** appear on Continue Series while that play state holds. The same title may appear under **Continue Listening** instead.

Other exclusions (less common): series with **no** finished book yet; series fully finished; series hidden via continue-listening hide; empty after permission filtering; `onlyShowLaterBooksInContinueSeries` filtering out the computed next book.

**Conclusion:** The reported bug is **expected per upstream server rules**, not an app rendering defect. Jason’s desired behavior (**show the series as soon as any book is played**) requires **client-side supplementation** and/or a **server** change.

---

## 2. Proposed approach (app-side, recommended for this fork)

### 2.1 Summary

Introduce a **client-computed Continue Series overlay** that:

1. **Records series play activity** whenever an audiobook with a series membership starts playback (see §3).
2. On home shelf load, **merges** client entries into the server `continue-series` shelf (keyed by **`series.id`**, not book id).
3. For each active series, computes the **display book** and shelf order using **sequence-sorted** series books + merged **server + local** media progress — same ordering rules as playback queue construction in `utils/playbackQueue.js` / `AudioPlayerContainer.buildSeriesQueue` (`sort=sequence` API).

**Server remains source of truth** for series that fit upstream rules (finished + next not started + nothing in progress). Client **adds** series the server omits (primarily: **in-progress** series) and **re-orders** by **most recently played series** on this device.

### 2.2 What cannot be done without a server change

| Capability | App-only? |
| --- | --- |
| Other clients (web, iOS, upstream app) see the same Continue Series behavior | No — needs server or each client implements overlay |
| Correct shelf when user never opens app after playing elsewhere | Partial — only after sync of `user.mediaProgress`; cannot record “played” without local detection |
| Single API payload for all personalized shelves without merge logic | No |
| Honoring server hide list `seriesHideFromContinueListening` | Yes — read from `user.extraData` if present on client user object |
| Matching server `onlyShowLaterBooksInContinueSeries` per library | Partial — client can read library settings if exposed on `libraries` store; confirm in implementation |

### 2.3 Optional cleaner alternative (server change — not required)

Upstream could relax `getContinueSeriesLibraryItems` (e.g. allow in-progress series and surface the **current** or **next** book by sequence). That would fix all clients at once but is **out of scope** for this fork unless Jason wants to maintain a server patch. This plan does **not** depend on it.

---

## 3. Hook: “a book in this series was played”

**Design principle:** One **recorder** function, called from every **start playback** funnel, idempotent per play start.

### 3.1 Proposed recorder

New module (names tentative): `utils/continueSeriesActivity.js`

```text
recordSeriesPlay({
  libraryId,
  libraryItemId,      // server or local id
  series,             // [{ id, name, sequence? }, ...] from book metadata
  seriesId?,          // when play context is explicit (series page, list card)
  playedAt?           // ms epoch, default Date.now()
})
```

Behavior:

- Ignore podcasts / books with no series.
- For **multi-series** books: if `seriesId` is set (series page / list card), record that series; else record **first** series entry (matches `seriesContinueTarget` in `utils/playbackQueue.js` today — **open question** whether to record all series).
- Persist: Capacitor `Preferences` key e.g. `continueSeriesActivity` → JSON map or list capped per library (e.g. last 50 series), structure:

```json
{
  "byLibrary": {
    "<libraryId>": [
      { "seriesId": "...", "lastPlayedAt": 1730000000000, "lastLibraryItemId": "..." }
    ]
  }
}
```

- Deduplicate by `seriesId`; update `lastPlayedAt` on each play.

### 3.2 Vue / Capacitor entry points (in-app)

All in-app plays converge on `AudioPlayerContainer.playLibraryItem` (`components/app/AudioPlayerContainer.vue`), registered on `$eventBus` `play-item`. **Primary hook:** call `recordSeriesPlay` at the start of `playLibraryItem` after resolving `libraryItemId`, using payload `series`, `seriesId`, `libraryId`, `mediaType` (same fields `LazyListBookCard` already passes).

Covers when payload includes metadata:

- Home shelves (`LazyBookCard` / `LazyListBookCard`)
- Item page (`pages/item/_id/index.vue`)
- Collection / playlist “play from here” (`pages/collection/_id.vue`, `pages/playlist/_id.vue`) — may need series on playable item; **fetch or pass metadata** if missing
- Library list/grid (`LazyListBookCard`)
- Series bookshelf (`pages/bookshelf/series/_id.vue` → play with `seriesId`)
- History replay (`pages/media/_id/history.vue`)
- Local item page (`pages/localMedia/item/_id.vue`)

**Gap to close in implementation:** when `play-item` lacks `series` / `libraryId`, resolve via `$store` user progress + cached library item or lightweight GET — only for recording, not blocking play.

### 3.3 Native Android entry points (widget, Auto, notification)

Paths that call `PlayerNotificationService.preparePlayer` **without** going through Vue:

| Surface | Path |
| --- | --- |
| Capacitor play | `AbsAudioPlayer.prepareLibraryItem` → `preparePlayer` |
| Android Auto | `MediaSessionPlaybackPreparer` / `PlayerNotificationService` browse `onPlayFromMediaId` |
| Widget resume/play | `RESUME_FROM_WIDGET_ACTION` → `handleTransport` / `preparePlayer` |
| Notification / MediaSession | `MediaSessionCallback` |
| Auto-advance | `PlayerNotificationService` end-of-book → next queue item → `preparePlayer` |

**Hook:** in `preparePlayer` (or immediately after session is opened with a **book** `LibraryItem`), resolve series from loaded metadata (`BookMetadata.series`), call Kotlin twin `ContinueSeriesActivity.record(...)` writing the **same** `CapacitorStorage` key `@capacitor/preferences` uses (`MediaManager` already reads `CapacitorStorage` for `userSettings`).

**JS read path:** `continueSeriesActivity.js` loads Preferences on shelf merge; native writes ensure widget-only plays are visible after next home visit.

### 3.4 Offline / downloaded playback

- **Play:** local id `local_<serverId>` — recorder should store server id for progress/API consistency and keep `local_` when building queue entries (same as `buildSeriesQueue`).
- **Progress:** `globals/localMediaProgress` + `user.mediaProgress` merge (reuse pattern from `buildSeriesQueue` / `getUserMediaProgress`).
- **Series list offline:** if series books cannot be fetched, keep last cached series book list per `seriesId` at play time **or** skip shelf entry until online — **open question**.

---

## 4. Shelf merge, ordering, and display rules

### 4.1 Merge algorithm

New module: `utils/continueSeriesShelf.js` (pure functions + thin async fetcher)

Inputs:

- `serverShelves` from personalized API
- `activity` from Preferences
- `libraryId` current
- `getProgress(libraryItemId)` — server + local
- `fetchSeriesBooks(libraryId, seriesId)` — paginated `filter=series.&sort=sequence` (extract from `AudioPlayerContainer.buildSeriesQueue`)

Steps:

1. Find or create shelf `{ id: 'continue-series', type: 'book', labelStringKey: 'LabelContinueSeries' }`.
2. Build `Map<seriesId, entity>` from server entities (derive `seriesId` from `entity.media.metadata.series` or `entity.series` if present).
3. For each activity record for this library (not expired — see §4.4):
   - Load sequence-sorted books with audio tracks.
   - Compute **target book** (§4.2).
   - If null, drop series.
   - Build minified entity matching server shelf shape (library item minified + series annotation on metadata).
   - **Dedupe:** if `seriesId` already in map, prefer entry with **newer** `lastPlayedAt` for ordering metadata but **same** target book logic (should agree when progress consistent).
4. Sort merged entities by **`lastPlayedAt` DESC** (client-owned order for the whole shelf). Server-only entries use `recent_progress` proxy: max `mediaProgress.lastUpdate` on books in that series from user store, or fall back to server order preserved among ties.
5. Cap shelf size (match server default limit, typically 10 — confirm from API usage).

Expose `mergeContinueSeriesShelf(serverCategories, context)` for unit tests.

Call site: `pages/bookshelf/index.vue` after server categories mapped, before pushing local shelves.

### 4.2 Target book (“Up Next”) by sequence

Shared sorting: new `utils/seriesSequence.js`

- `parseSequence(value)` → `{ major, minor }` or sort key
- `compareSeriesSequence(a, b)` — align with Android `MediaManager.sortSeriesBooks` (length-then-string compare on parts) **and** server `CAST(sequence AS FLOAT)` behavior for decimals
- `sortBooksBySeriesSequence(books, seriesId)` — use `metadata.series` entry matching `seriesId`

**Target book** (proposed default):

1. Sort all books in series that have audio (`numTracks > 0`).
2. Walk in order; return the **first** book where progress is **not finished** (includes **in progress** and **not started**).
3. If walk completes with all finished → series **drops off** shelf.

This matches Jason’s intent: while on book 2, shelf shows **book 2**; when book 2 is finished and book 3 not started, show **book 3**.

**Difference from server:** server shows first unfinished **only when no** `currentTime > 0` anywhere in series.

### 4.3 Interaction with settings / queue (PR #12, PR #1)

| Feature | Relation |
| --- | --- |
| **Continue to next book in series** (`deviceSettings.continueSeries`, PR #12) | **Playback queue only** (`seriesContinueTarget` + `startQueue` in `utils/playbackQueue.js`). **Independent** of shelf visibility. Implementation must **not** gate shelf recording on this setting. |
| **Auto-advance** (PR #1, native `PlaybackQueue`) | Starting next book calls same `preparePlayer` hook → recorder runs for same series. Queue ordering already uses sequence via `buildSeriesQueue` / server sort — shelf should use **same** sorted list + `queueAfter` semantics for consistency. |
| **Explicit `seriesId` play** (series page) | Already sets `seriesId` on payload; recorder uses explicit id. |

Reuse: extract `seriesItems` + progress flags into helpers used by `startQueue` tests and new shelf tests where possible; avoid duplicating sequence sort.

### 4.4 When a series drops off

Remove from client activity when:

- All books in series finished (no target book), or
- User hides series (if client learns hide list), or
- Optional TTL on stale activity **(open question)**

Server will omit finished series automatically.

---

## 5. Open questions for Jason

1. **Multi-series books:** When playing without explicit `seriesId`, record **first** series only (current `seriesContinueTarget` behavior) or **every** series the book belongs to?
2. **In-progress display:** Confirm shelf should show the **current unfinished book** (proposed), not skip to the next volume while current is half-heard.
3. **Shelf order:** Confirm **most recently played series first** for the whole Continue Series row (vs server’s `recent_progress` only).
4. **Server entries vs client:** When server **includes** a series and client also has activity, OK to **re-order** by device `lastPlayedAt`?
5. **Offline:** If series books cannot be loaded, should we show **last played book cover only**, hide until online, or use downloaded subset only?
6. **Library setting `onlyShowLaterBooksInContinueSeries`:** Should the app honor it for client-computed entries (skip showing “earlier” unfinished books in a series)?
7. **Cap / eviction:** Max series to track per library (50?) and whether to expire entries after N days with no play.
8. **First book in series, zero prior progress:** Include series on **first ever** play even when no books finished (server never would) — assumed **yes** per request; confirm.

---

## 6. Test plan (TDD)

### 6.1 Failing tests to write first (JS, `node:test`)

Add `utils/seriesSequence.test.mjs`:

- Sort `1`, `1.5`, `2`, `10` numeric order (not lexicographic `10` before `2`).
- Missing sequence sorts **after** numbered (match server `NULLS LAST` / Android behavior).
- Tie-break stability for equal/missing sequences.

Add `utils/continueSeriesShelf.test.mjs`:

- **Reproduces bug:** given server `continue-series` without series S, activity for S with in-progress book → merged shelf **includes** S with target = in-progress book.
- Dedupe: server + client same `seriesId` → one card.
- Ordering: series A played after B → A before B in entities.
- All finished → series removed.
- Multi-series book with explicit `seriesId` → correct series recorded (recorder test in `continueSeriesActivity.test.mjs`).
- `onlyShowLaterBooksInContinueSeries` — if honored, corresponding case.

Extend `utils/playbackQueue.test.mjs` only if shared helpers change exports (keep existing tests green).

Add `utils/continueSeriesActivity.test.mjs`:

- `recordSeriesPlay` updates `lastPlayedAt`, dedupes by `seriesId`, ignores podcasts.

**Integration-style unit test:** `mergeContinueSeriesShelf` with mock `fetchSeriesBooks` + mock progress map (no Vue).

### 6.2 Kotlin tests (if native recorder added)

`ContinueSeriesActivityTest.kt`:

- `preparePlayer` book with series writes Preferences JSON key (Robolectric or extracted pure function).
- Widget/Auto path: call extracted `recordFromLibraryItem(item)` with fixture metadata.

### 6.3 Manual verification (Jason, Android)

1. Play book 2 of an in-progress series from home → Continue Series shows that series (current book).
2. Same from widget resume and Android Auto.
3. Finish book 2, start book 3 → shelf updates to book 3.
4. Play from playlist/collection where book is in a series → series appears.
5. Offline play of downloaded series title → appears when offline rules agreed.

### 6.4 CI

- `npm test` (update `package.json` `test` script to include new `*.test.mjs` files).
- `./gradlew :app:testDebugUnitTest` for changed Kotlin.

---

## 7. Implementation checklist (for follow-up PR)

1. `utils/seriesSequence.js` + tests  
2. `utils/continueSeriesActivity.js` + tests + Preferences persistence  
3. `utils/continueSeriesShelf.js` + tests  
4. Refactor `AudioPlayerContainer.buildSeriesQueue` to use shared `fetchSeriesBooksSorted` / sequence helpers (minimal diff)  
5. `pages/bookshelf/index.vue` — call merge after fetch  
6. `AudioPlayerContainer.playLibraryItem` — `recordSeriesPlay`  
7. Android `ContinueSeriesActivity.kt` + call from `preparePlayer` for books  
8. Run `/review-bugbot`; fix findings  
9. CI green  

---

## 8. Success criteria

- [ ] Failing test demonstrates missing in-progress series on merged shelf, then passes after implementation.  
- [ ] Any play entry point listed in §3 updates activity (verified by tests + one manual widget/Auto check).  
- [ ] Up Next book follows sequence rules in tests (decimals, missing, multi-series).  
- [ ] `continueSeries` playback setting unchanged; auto-advance still advances by sequence.  
- [ ] CI green; Bugbot clean or findings addressed with tests.  

---

## 9. References (code)

| Area | Path |
| --- | --- |
| Home shelf fetch | `pages/bookshelf/index.vue` |
| Play funnel | `components/app/AudioPlayerContainer.vue` |
| Queue / continue setting | `utils/playbackQueue.js`, `utils/playbackQueue.test.mjs` |
| Native play | `android/.../AbsAudioPlayer.kt`, `PlayerNotificationService.preparePlayer` |
| Android series sort | `MediaManager.sortSeriesBooks` |
| Server personalized | `advplyr/audiobookshelf` `LibraryItem.getPersonalizedShelves`, `getContinueSeriesLibraryItems` |