# Plan: Continue Series shows wrong book (Dresden #8 vs #18)

**Status:** Plan / failing tests only — **no fix implemented** in this PR.  
**Reported:** 2025-12-09 (Jason, Android home shelf)  
**Related:** PRs #20 / #21 (Continue Series overlay on `master`)

---

## 1. Observed behavior

| Shelf | Shown |
| --- | --- |
| Continue Listening | *Dresden Files 08 – Proven Guilty* (in progress) |
| Continue Series (phone) | *Twelve Months* (**book 18**) |
| Continue Series (server web home) | **No** Dresden row (same `/api/libraries/:id/personalized`) |

**Expected (#21):** Show **book 8** (earliest unfinished by series sequence with Jason’s progress).

**Jason-confirmed:**

- 44 Dresden items on server series page; finished roughly through **7.2**; **nothing after 8** finished.
- **`onlyShowLaterBooksInContinueSeries`:** OFF.
- **Mark finished when:** &lt; 10 seconds remaining.
- **Plausible:** brief play/open of **book 18** on phone recently (e.g. while updating covers).

**Conclusion:** The phone card is almost certainly from the **client overlay** (`continueSeriesActivity`), **not** a personalized server row. Upstream excludes this series while book 8 is in progress on the server, matching the web UI.

---

## 2. Why book 18 appears even though `findTargetBookInSeries` would pick 8

### 2.1 The algorithm is correct when it runs

With Jason’s sequence list, finished through **7.2**, book **8** in progress, `onlyShowLater: false`, unit test **`findTargetBookInSeries picks book 8 for Jason Dresden when onlyShowLater is off`** **passes**.

So **18** is not “sequence math picked the wrong volume” under normal inputs.

### 2.2 The merge branch that chooses the card (critical)

In `mergeContinueSeriesIntoShelves`, each **activity record** does:

```text
books = await fetchSeriesBooks(...)
if (books === null) books = []

if (books.length > 0) {
  target = findTargetBookInSeries(books, seriesId, getProgress, …)  // → 8 for Jason
  if (!target) { remove series; continue }
} else if (lastLibraryItemId && fetchFallbackBook) {
  target = await fetchFallbackBook(lastLibraryItemId)   // → whatever was last *recorded*, e.g. 18
}
```

| `books.length` after fetch | What sets the shown book | `lastLibraryItemId` used for display? |
| --- | --- | --- |
| **&gt; 0** | **`findTargetBookInSeries`** (sequence + `getProgress`) | **No** — only `findTarget` matters |
| **0** | **`fetchFallbackBook(lastLibraryItemId)`** | **Yes** — stale **18** shows as *Twelve Months* |
| **&gt; 0** but `findTarget` returns `null` | Series **removed** | No fallback (different from empty fetch) |

**Jason scenario (most likely):** `continueSeriesActivity` has Dresden with **`lastLibraryItemId` = book 18** (brief play). At merge time **`fetchSeriesBooks` returns no books** (`null` → `[]` in `index.vue`, or `{ results: [] }`), so the code **never calls `findTargetBookInSeries`** and **`fetchFallbackBook(18)`** builds the shelf card.

**Proof in tests:**

- **Pass:** `stale lastLibraryItemId is ignored when series fetch returns the full list` — activity still says **18**, fetch returns 44 books → shelf **8**.
- **Fail:** `overlay inserts Dresden from activity alone when server personalized has no row` — activity **18**, fetch `[]` → shelf wrongly **18** (expected **8**).

Empty fetch on the phone can come from: offline / local-only shelf path, HTTP error (`fetchSeriesBooks` returns `null`), bad filter encoding for `seriesId`, wrong `libraryId`, timeout, or empty API page. Personalized can still succeed while per-series `GET …/items?filter=series.…` fails or returns zero rows.

### 2.3 Alternate path (if fetch usually succeeds on device)

If **`fetchSeriesBooks` reliably returns 44 books** on Jason’s phone, stale `lastLibraryItemId` **alone** does **not** explain **18**; look at **`getProgress`** marking books **8–17** as `isFinished` (server `user.mediaProgress` vs what series UI shows) or **`numTracks > 0`** dropping all but **18**. Less likely given Jason’s finished flags; use debug line below to see `fetchN` and `targetId`.

### 2.4 No “cached home” overlay without play

The overlay **only** adds series from **`continueSeriesActivity` records** (`for (const record of records)`). There is **no** path that promotes Continue Listening or cached personalized entities into Continue Series without a stored play record.

---

## 3. Stale `lastLibraryItemId = 18` — recording paths

Activity stores **`lastLibraryItemId`** (last **recorded** play), not “currently in progress”.

### 3.1 Writes `continueSeriesActivity`

| Path | When | Notes |
| --- | --- | --- |
| **`AudioPlayerContainer.playLibraryItem`** | Start of each in-app **`play-item`** emit | **`noteSeriesPlayFromPayload`** — Android: **`AbsAudioPlayer.recordContinueSeries`**; else **`recordSeriesPlay(Preferences)`**. Needs series metadata (payload or `GET /api/items/:id`). **Not called on pause/resume.** |
| **`PlayerNotificationService.preparePlayer`** | Every native session open | **`ContinueSeriesActivity.recordFromPlaybackSession`** — includes **auto-advance** (`startQueuedPlayback` → `preparePlayer` for book **9**, not **18**, when queue follows series order). |
| **Android `recordContinueSeries` plugin** | Called from Vue on Android only | Same Preferences key as Kotlin. |

### 3.2 Often does **not** update activity when listening to **08**

| Action | Updates `lastLibraryItemId` to **08**? |
| --- | --- |
| New play **08** via home/series card → `playLibraryItem` | **Yes** |
| New play **08** via native `preparePlayer` (stream/local open) | **Yes** |
| **Resume** / unpause same session (widget, notification, Android Auto) | **Usually no** (no `playLibraryItem`, no new `preparePlayer`) |
| Progress sync while on **08** | **No** (sync does not touch `continueSeriesActivity`) |

So: brief **`play-item` on 18** (cover work) sets **`lastLibraryItemId = 18`**. Later **listening on 08** via Continue Listening **resume** can leave activity at **18** indefinitely. That is **harmless for the shelf only if** merge uses **`findTargetBookInSeries`** (successful series fetch). It becomes **visible** when merge hits the **empty-fetch** branch.

---

## 4. Root cause (revised, for Jason’s case)

| Priority | Cause | Evidence |
| --- | --- | --- |
| **Most likely** | **Empty series fetch** + **`fetchFallbackBook(lastLibraryItemId)`** with stale **18** | Code branch §2.2; failing overlay test; server has **no** Dresden row (overlay-only); plausible brief play **18** |
| **Contributing** | **Activity not refreshed** on resume/widget/auto paths while **08** plays | §3.2; stale-progress plan (progress without activity update) |
| **Unlikely now** | Server row pass-through | Web + phone personalized omit Dresden |
| **Ruled out** | `onlyShowLaterBooksInContinueSeries` | OFF on server |

---

## 5. Proposed fix (after go-ahead — not in this PR)

**Principle:** The Continue Series card must **always** come from **`findTargetBookInSeries`** (series order + merged progress) whenever a series list can be loaded. **`lastLibraryItemId`** is **only** for **offline cover fallback** when the list truly cannot be loaded.

1. **Stop using `lastLibraryItemId` as the online target** when `books.length === 0` if the app is online — retry fetch, or derive from `getProgress` over known ids, or omit the row until fetch works.
2. **When `books.length > 0`:** keep using `findTargetBookInSeries` (already correct for Jason data).
3. **Optional defense:** If a server `continue-series` entity ever appears, still recompute via `findTarget` (low priority for this bug).
4. **Optional:** In-progress-first inside `findTarget` when `onlyShowLater` is on (other libraries).
5. **Recording (nice-to-have):** Refresh activity on native resume of an in-progress book, or stop treating fallback as equivalent to target selection.

---

## 6. Tests (TDD on PR #28)

Fixture: **`jasonDresdenFixture()`** (44 sequences).

| Test | Today | Meaning |
| --- | --- | --- |
| `findTargetBookInSeries picks book 8…` | Pass | Sequence + progress logic OK |
| `stale lastLibraryItemId is ignored when series fetch returns the full list` | Pass | Stale **18** alone is **not** enough |
| `merge recomputes to book 8 when activity matches and series fetch succeeds` | Pass | Happy path |
| `overlay inserts Dresden from activity alone…` | **Fail** | Empty fetch + stale **18** → wrong card (Jason-shaped) |
| `merge keeps server Twelve Months row when no activity…` | **Fail** | Defense-in-depth if server ever sends a row |

```bash
npm test
```

---

## 7. Debug log — one line per series (implementation PR; Jason can use now if patched)

Log from `mergeContinueSeriesIntoShelves` (visible in **adb logcat** with WebView/chromium or a native forward):

```text
[continue-series] merge lib=<libraryId> series=<seriesId> activityItem=<lastLibraryItemId> fetchN=<books.length> target=<target.id|null> usedFallback=<true|false>
```

**How to capture:**

```bash
adb logcat | grep -E 'continue-series|Continue Series merge'
```

(`index.vue` already logs `[categories]` on fetch failures — correlate timestamps.)

**Interpretation for Jason:**

- `fetchN=0` `usedFallback=true` `activityItem=<18>` → **empty fetch + stale record** (primary hypothesis).
- `fetchN=44` `target=df-08` but UI shows **18** → stale **home shelves** (5s throttle), wrong library, or UI bug — not merge output for that fetch.
- `fetchN=44` `target=df-18` → inspect **`getProgress`** / `isFinished` on server for books **8–17**.

---

## 8. Jason — what to check

1. **`continueSeriesActivity` in CapacitorStorage** — Dresden entry: `lastLibraryItemId` **18** vs **8**? Under correct **`libraryId`**?
2. **After opening home online** — does log show `fetchN=0` or `fetchN≈44` for Dresden? (needs debug line or temporary logging PR.)
3. **How you usually continue book 8** — tap Continue Listening (**resume**) vs full **play** from series page (resume may leave activity at **18**).
4. Brief **18** play is enough to set activity; **resume on 08** does not clear it unless a **new play** path runs.

---

## 9. Review

`/review-bugbot`: not available; manual review on PR #28.