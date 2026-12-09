# Plan: Continue Series shows wrong book (Dresden #8 vs #18)

**Status:** Plan / failing tests only — **no fix implemented** in this PR.  
**Reported:** 2025-12-09 (Jason, device home shelf)  
**Related:** PRs #20 / #21 (`continue-series-any-play` overlay on `master`)

---

## 1. Observed behavior (updated)

| Shelf | Shown |
| --- | --- |
| Continue Listening | *Dresden Files 08 – Proven Guilty* (in progress, progress bar) |
| Continue Series | *Twelve Months* (Dresden Files **book 18**) |

**Expected (#21):** Continue Series shows the **current unfinished book by series sequence** — **book 8**.

**Jason-confirmed library facts (Dec 9):**

- **44** items in *The Dresden Files* on the server series page; sequences include fractional entries (`0.2` … `18.5`) and one non-numeric label (`Goodbye` ≈ 12.2).
- **Green finished** progress roughly through **`7.2`** (some side stories had stale ~1% from auto-advance; may now be marked finished).
- **Nothing after book 8** is marked finished (including **17** *Battle Ground* / *Peace Talks* and **18**).
- **Book 8** is in progress (Continue Listening).
- **`onlyShowLaterBooksInContinueSeries` (Skip earlier books in Continue Series): OFF** — rules out the `maxFinishedSequence` cutoff as the cause on Jason’s library.
- **Mark finished when:** time remaining **&lt; 10 seconds** (server library setting).

---

## 2. Root cause analysis (revised)

### 2.1 What we can prove from code + Jason’s data

**`findTargetBookInSeries()` is not wrong for this library when it runs.**

With the full Jason sequence list, finished through `7.2`, book **8** in progress, `onlyShowLater: false`, and normal `getProgress` / `numTracks > 0`, unit test **`findTargetBookInSeries picks book 8 for Jason Dresden when onlyShowLater is off`** **passes**. So book **18** is **not** chosen by the target algorithm itself given correct inputs.

The bug is **which code path runs** and **whether merge recomputes** the shelf card.

### 2.2 Primary bug (proven): server row pass-through without activity recomputation

**Where:** `utils/continueSeriesShelf.js` → `mergeContinueSeriesIntoShelves()`.

**Mechanism:**

1. Merge **copies** existing `continue-series` entities from personalized API into `merged` (lines 108–112).
2. It **only** replaces a series row when there is a **`continueSeriesActivity` record** for `activity.byLibrary[libraryId]` + `seriesId` (lines 115–140).
3. For series **without** a matching activity record, the **server entity is left unchanged** (lines 142–149 only adjust sort time; they do **not** call `findTargetBookInSeries`).

**Evidence:** Failing test **`merge keeps server Twelve Months row when no activity record recomputes the series`** — server entity `df-18`, empty activity, full 44-book fetch available but **unused** for target selection → shelf still **`df-18`**. Expected after fix: **`df-08`**.

**Why this matches “18” while `onlyShowLater` is off:** The UI shows whatever **library item id** the server attached to Continue Series (here *Twelve Months*), not the client-computed “first unfinished” book.

**When would Jason hit this path?**

- No `continueSeriesActivity` entry for this **`libraryId` + Dresden `seriesId`** (playback never recorded, cleared prefs, or **`libraryId` mismatch** on record vs home shelf — see §2.4).
- Personalized response still includes a Continue Series row for Dresden pointing at **18** (see §2.5 — server vs in-progress tension).

### 2.3 Secondary bug (proven): empty series fetch → `lastLibraryItemId` fallback bypasses target logic

**Where:** same file, activity branch (lines 117–128).

**Mechanism:**

- If `fetchSeriesBooks` returns **`[]`** (failed request coerced to `[]` in `index.vue`: `books || []`), merge does **not** call `findTargetBookInSeries`.
- It uses **`fetchFallbackBook(lastLibraryItemId)`** from the activity record.

**Evidence:** Failing test **`merge uses stale lastLibraryItemId fallback when series fetch is empty`** — activity `lastLibraryItemId: df-18`, book **8** in progress in `getProgress`, empty fetch → shelf **`df-18`**. Expected after fix: still **`df-08`** (recompute from progress, or refetch, or don’t trust stale id).

**Phone relevance:** `noteSeriesPlay` / native `recordContinueSeries` may not run on every book **8** session (resume widget, metadata resolve failure — `AudioPlayerContainer.vue` logs `[continue-series] Failed to record series play`). Progress still updates via **`MediaProgressSyncer`** (Continue Listening) while **`lastLibraryItemId`** remains an older play (**18**). Any series-list fetch failure then surfaces **18**.

**Counter-evidence (happy path on phone):** Test **`merge recomputes to book 8 when activity matches and series fetch succeeds`** **passes** when activity points at `df-08` and fetch returns the full list.

### 2.4 Candidates to validate on device (cannot prove from repo alone)

| Candidate | Notes |
| --- | --- |
| **(b) Activity `libraryId` / `seriesId` mismatch** | Records keyed under `activity.byLibrary[libraryId]`. Wrong `libraryId` on `recordFromPlaybackSession` / Vue `resolveSeriesPlayMetadata` → no record for current library → **primary pass-through**. |
| **(c) `getProgress` vs series page** | Merge uses **`mergedMediaProgress()`** (`index.vue`); series cards use **`getUserMediaProgress` only** (`LazyBookCard`). If local book **8** progress is newer locally but merge ever read server-only, finished flags could differ. Unlikely to skip **8–17** and land on **18** if Jason sees none after **8** finished on series page (server getter). |
| **(d) `numTracks > 0` filter** | If series fetch omitted `numTracks` for many items, `findTargetBookInSeries` could return **`null`** (not **18**). With books present, **`null` deletes** the activity row — would not leave **18** unless server seed remained (primary path). Minified API is documented to include **`numTracks`**. |
| **(e) Sort / `Goodbye` sequence** | `parseFloat('Goodbye')` → `null` (sorts last). Does not put **18** before **8**. |
| **(f) Paging** | 44 items, `limit=100` — not truncated. |

### 2.5 Server personalized vs Continue Listening (tension)

Upstream `getContinueSeriesLibraryItems` **excludes** a series when **any** book has `isFinished = 0` and **`currentTime > 0`**. If book **8** is in **Continue Listening** from the **same** personalized fetch with **server** progress, Dresden **should not** appear on server Continue Series at all.

If Jason still receives a server **continue-series** entity for Dresden at **18**, one of:

1. **Server** does not treat book **8** as in-progress (`currentTime = 0` on server despite UI bar — stale sync / local-only bar; see `docs/plans/stale-progress-fix.md`).
2. **Server** lists the series with **books 8–17 finished in DB** while series UI disagrees (Jason reports no — verify DB / `mediaProgress`).
3. **Client** shows a **stale** shelf (home `fetchCategories` 5s throttle) — operational, not covered by unit tests.

**If (1) + no activity:** **primary pass-through** explains **18** without contradicting finished-through-7.2.

### 2.6 Ruled out

| Former hypothesis | Verdict |
| --- | --- |
| **`onlyShowLaterBooksInContinueSeries`** | **OFF** on Jason’s server — not the cause for this report. Keep **in-progress-first** behavior in fix when setting is **on** (see §3). |

---

## 3. Proposed fix (implementation PR — after go-ahead)

### 3.1 Recompute **every** Continue Series row after `fetchSeriesBooks`

For each `seriesId` present in the merged shelf (server seed **or** activity):

1. `fetchSeriesBooks(libraryId, seriesId)`
2. `target = findTargetBookInSeries(..., { onlyShowLaterBooksInContinueSeries })`
3. If `target` → `bookToContinueSeriesEntity(target)`; else **remove** series from shelf

Stops server **18** from surviving when client logic would pick **8**.

### 3.2 In-progress-first inside `findTargetBookInSeries` (still valuable when `onlyShowLater` is on)

Before the `onlyShowLater` cutoff, return the **earliest unfinished** book with **`progress > 0`**. Aligns with #21 when the setting is enabled elsewhere.

### 3.3 Empty fetch / fallback

Prefer **not** showing a wrong volume:

- Retry fetch; or
- If fetch empty, derive target from **in-progress** entries in `getProgress` for known ids (last played item metadata), not blind `lastLibraryItemId`; or
- Drop row until online (existing offline fallback only when intentional).

### 3.4 Activity recording hardening (optional same PR)

- Log / ensure `recordContinueSeries` on **resume** of book **8**, not only cold start.
- Align `libraryId` with `currentLibraryId` when recording.

---

## 4. Test plan (TDD)

File: `utils/continueSeriesShelf.test.mjs` — fixture **`jasonDresdenFixture()`** (44 sequences per server list).

| Test | Status today | Role |
| --- | --- | --- |
| `findTargetBookInSeries picks book 8 for Jason Dresden when onlyShowLater is off` | **Pass** | Proves algorithm OK with Jason data |
| `merge recomputes to book 8 when activity matches and series fetch succeeds` | **Pass** | Happy path when overlay runs |
| `merge keeps server Twelve Months row when no activity record recomputes the series` | **Fail** (`df-18` vs `df-08`) | **Primary bug** |
| `merge uses stale lastLibraryItemId fallback when series fetch is empty` | **Fail** | **Secondary bug** |

```bash
npm test
```

---

## 5. Success criteria

- [ ] Both failing merge tests **pass**; existing continue-series tests stay green.
- [ ] Manual: Dresden with **onlyShowLater off**, book **8** in progress → Continue Series **8**.
- [ ] Surgical changes in `mergeContinueSeriesIntoShelves` (+ optional `findTargetBookInSeries` in-progress-first).

---

## 6. Jason — server / data checks

1. **Preferences `continueSeriesActivity`** on phone — does Dresden `seriesId` appear under the **current library** with `lastLibraryItemId` = book **8** or **18**? (Capacitor / Android `CapacitorStorage`.)
2. **Server `mediaProgress` for book 8** — `currentTime > 0`? If **0**, server may still emit Continue Series at **18** while local playback shows Continue Listening.
3. **`mediaProgress.isFinished` for books 9–17** on server (API or web) — should be **false**; if **true**, server first-unfinished logic would approach **18** (contradicts series UI — worth resolving).
4. **Stale ~1% rows** on side stories — with **&lt; 10s** finish rule, near-end listens may flip `isFinished`; mark-finished cleanup (PR #27 area).
5. **`onlyShowLaterBooksInContinueSeries`** — confirmed **off**; no action needed for this bug.

---

## 7. Debug output to settle phone path (if still ambiguous)

Add temporary logging in `mergeContinueSeriesIntoShelves` (implementation PR) or inspect via WebView/chromium log:

```text
[continue-series merge] libraryId=<id> seriesId=<id> hasActivity=<bool>
  serverEntityId=<id> lastLibraryItemId=<id>
  fetchCount=<n> withAudio=<n> findTargetId=<id|null>
  onlyShowLater=<bool>
```

**Interpretation:**

- `hasActivity=false` + `serverEntityId=df-18` → **primary pass-through**.
- `hasActivity=true` + `fetchCount=0` + shelf `df-18` → **fallback / stale lastLibraryItemId**.
- `hasActivity=true` + `fetchCount=44` + `findTargetId=df-08` but UI `18` → stale home shelf / wrong library — not merge logic on that fetch.

---

## 8. Review

- `/review-bugbot`: not available in this Cloud Agent session; **manual review** on PR #28 (failing tests match code paths above).