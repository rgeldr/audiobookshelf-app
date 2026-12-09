# Plan: Continue Series shows wrong book (Dresden #8 vs #18)

**Status:** Plan / failing tests only — **no fix implemented** in this PR.  
**Reported:** 2025-12-09 (Jason, device home shelf)  
**Related:** PRs #20 / #21 (`continue-series-any-play` overlay on `master`)

---

## 1. Observed behavior

| Shelf | Shown |
| --- | --- |
| Continue Listening | *Dresden Files 08 – Proven Guilty* (in progress, progress bar) |
| Continue Series | *Twelve Months* (Dresden Files **book 18**) |

**Expected (product decision from #21):** Continue Series should show the **current unfinished book by series sequence** — here **book 8**, not the next volume after a later finished book.

**Library context:** Mixed library; long series with fractional sequences (e.g. `7.1`, `7.2`); possible stale ~1% server progress on some volumes (separate auto-advance issue, PR #27). **`onlyShowLaterBooksInContinueSeries` may be enabled** on the library.

---

## 2. Root cause (confirmed)

### Primary: `onlyShowLaterBooksInContinueSeries` skips the in-progress volume

**Where:** `utils/continueSeriesShelf.js` → `findTargetBookInSeries()` + `maxFinishedSequence()`.

**Mechanism:**

1. When `onlyShowLaterBooksInContinueSeries` is true, `maxFinishedSequence()` finds the **maximum sequence among books with `isFinished: true`** (e.g. book **17** after an earlier read-through).
2. The scan returns the **first unfinished** book whose sequence is **strictly greater than** that max: `seq > maxFinished` (see lines 30–33).
3. Book **8** is unfinished and in progress, but `8 <= 17`, so it is **skipped**.
4. Side stories at `7.1` / `7.2` are also skipped for the same reason if unfinished.
5. The first eligible unfinished book is **18** (*Twelve Months*) — matches the UI.

**Evidence:**

- Existing unit test documents the same rule for a small series: unfinished book at sequence `1` is skipped when sequence `1` is finished and `onlyShowLater` is on (`utils/continueSeriesShelf.test.mjs`).
- Upstream server uses the same **max finished sequence** idea for `onlyShowLaterBooksInContinueSeries`, but the **server also excludes entire series while any book has `currentTime > 0`** (`getContinueSeriesLibraryItems`). The client overlay **adds** those series back, then applies `onlyShowLater` **without** an exception for in-progress books — creating this mismatch.
- New failing tests in this PR (`dresdenFixture`) assert book `df-08` but **`findTargetBookInSeries` currently returns `df-18`**.

**Owner intent conflict:** Implementation Q&A for #21 chose **show the current unfinished book by sequence**; honoring `onlyShowLater` as written **overrides** that when the user has finished a later volume.

### Candidates ruled out (for this symptom)

| Candidate | Why not book-18 in Jason’s case |
| --- | --- |
| **String vs numeric sequence** | `parseSequenceValue` / `parseFloat` sorts `8` and `18` correctly; `seriesSequence.test.mjs` covers `10` vs `2`. Wrong book is **18**, not lexicographic mis-order of `8`. |
| **Server row wins over overlay** | When activity exists, merge **replaces** the server entity (`merge dedupes` test). Jason is actively on book 8 → activity likely present; wrong target still comes from `findTargetBookInSeries`, not stale server card alone. |
| **In-progress excluded entirely** | That is **server-only** exclusion. Client overlay **intentionally** includes in-progress series; bug is **which** book is chosen afterward. |
| **Paging / fetch limit** | `fetchSeriesBooks` pages at 100 until `total`; Dresden-sized series fits one page. |
| **Fractional sequences only** | Would push toward `7.1` first when `onlyShowLater` is **off**; Jason sees **18**, which implicates **onlyShowLater + finished 17** (or higher max finished), not fraction parsing. |

### Secondary gap (not required to explain book 18, worth fixing with the same change)

**Server-only rows** without a continue-series activity record are **not** re-run through `findTargetBookInSeries` (merge keeps the personalized entity). If local in-progress on book 8 is not on the server yet, the server can still emit book 18 while Continue Listening uses merged local progress. Recomputing **all** `continue-series` entities after fetch would align server and client.

---

## 3. Proposed fix (implementation PR — after go-ahead)

### 3.1 `findTargetBookInSeries` — in-progress wins over onlyShowLater

**Rule:** Among unfinished books with **`progress > 0`** (in progress), return the **earliest by series sequence**, regardless of `onlyShowLaterBooksInContinueSeries`.

If none in progress, keep current behavior: first unfinished by sequence, then apply `onlyShowLater` cutoff against `maxFinishedSequence`.

**Rationale:** Matches #21 product answer; mirrors the spirit of server “no in progress” (server hides the shelf; client shows it with the **active** volume). `onlyShowLater` still applies to “what’s next” when the user is not mid-volume.

**Pseudocode:**

```
inProgress = sorted.filter(b => !finished(b) && progress(b) > 0)
if (inProgress.length) return inProgress[0]

// existing loop with onlyShowLater
```

**Edge cases to cover in tests:**

- Stale ~1% on `7.1` / `7.2` **without** real listen: if those count as `progress > 0`, they could rank before book 8 — align `getProgress` with Continue Listening (merged local/server) and consider a small threshold only if product asks; **initial fix uses same `progress > 0` as Continue Listening shelf**.
- Book 8 in progress + `onlyShowLater` on → **8**.
- No in progress; finished 17; unfinished 18 only → **18** (unchanged).
- `onlyShowLater` off → still **earliest unfinished** (`7.1` before `8` if both unfinished with progress) — document for Jason; optional follow-up to skip “stale-only” side stories.

### 3.2 Optional same PR: recompute server `continue-series` rows

After `fetchSeriesBooks`, run `findTargetBookInSeries` for **every** series on the shelf (not only activity records), drop row if null. Reduces server/local drift.

### 3.3 No change

- `seriesSequence.js` — numeric parse is fine; add tests only if new edge cases appear.
- `fetchSeriesBooks.js` — no change for Dresden scale.

---

## 4. Test plan (TDD)

### Added in this PR (currently **failing**)

File: `utils/continueSeriesShelf.test.mjs`

1. **`onlyShowLaterBooksInContinueSeries still shows earliest in-progress book (Dresden book 8, not 18)`**  
   Fixture: books `1`–`7` finished, `7.1`/`7.2` untouched, `8` in progress, `17` finished, `18` unread; `onlyShowLater: true`.  
   **Expect:** `df-08`. **Actual today:** `df-18`.

2. **`merge replaces server Twelve Months row with in-progress Proven Guilty when onlyShowLater is on`**  
   Server entity `df-18` + activity on `df-08` + full series fetch.  
   **Expect:** shelf entity `df-08`.

### Implementation PR must run

```bash
npm test
```

Update or add cases if we add server-row recomputation.

---

## 5. Success criteria

- [ ] Both new tests **pass** without breaking existing `continueSeriesShelf` / `seriesSequence` tests.
- [ ] Manual: mixed library, `onlyShowLater` on, in progress on book N, finished book N+k → Continue Series shows **N**.
- [ ] Karpathy: single behavioral change in `findTargetBookInSeries` (+ optional merge loop); no speculative refactors.

---

## 6. Jason — server / library checks

1. **`onlyShowLaterBooksInContinueSeries`** — Settings → Library; if on, today’s bug is expected with current code when a **later book is marked finished** while you are listening to an **earlier** volume.
2. **Finished flags on later Dresden books** — especially **17** (*Peace Talks*) or anything with `isFinished` true ahead of book 8 in sequence.
3. **Stale progress on `7.1`, `7.2`, *Dead Beat* (11)** — if still ~1% and not finished, after fix you may see the **earliest** in-progress by sequence (side story before 8) unless those are marked finished or progress cleared (PR #27 area).
4. **Series sequence metadata** on the server for Dresden items (`8` vs `08`, `7.1`) — unlikely cause of “18” but good to confirm for fractional ordering.

---

## 7. Review

- `/review-bugbot`: not available in this Cloud Agent session; **manual review** performed when opening this PR (tests fail as intended; plan matches code paths above).