# Plan: Smart auto-rewind on resume (pause-aware scaling + no stacking)

**Status:** Plan only — awaiting Jason approval before implementation.

**Problem (Jason):** On Android with wet fingers on earbuds, pause/unpause can fire 2–3 times within a second or two. Each resume can apply another auto-rewind, so rewinds stack and listening position jumps backward.

**Scope:** Resume auto-rewind when playback starts again after a pause (in-app, lock screen, notification, widget, Android Auto / remote commands, and iOS remote commands). **Out of scope:** debouncing or dropping rapid earbud/media-button events (explicitly rejected). Sleep-timer auto-rewind keeps its own settings and code path unless noted below.

**Success criteria (implementation PR):**

1. Settings UI exposes **minimum pause** (default 5 s) and **full-rewind pause** (proposed default 60 s); UI prevents `full < min`.
2. With auto-rewind enabled, rewind ms is `0` below minimum pause; linearly scales between min and full; equals configured **full rewind amount** at/above full pause.
3. Rapid pause/resume within a defined stacking window cannot rewind **earlier** than the position left by the previous auto-rewind in that window (at most one effective rewind “depth”).
4. `disableAutoRewind` unchanged — when true, no resume rewind on either platform.
5. Unit tests cover the pure rewind computation and stacking rule before wiring; all new/changed logic has unit tests. Layout-only UI copy tests optional.

---

## Current behavior (as found in repo)

### Android (primary target)

Resume rewind is implemented in native Kotlin, not in Vue/JS.

| Piece | Role |
| --- | --- |
| `ResumePauseClock` (`ResumePauseClock.kt`) | Records `pausedAtElapsedRealtime`, wall clock, `mediaItemId`, audio-focus-loss flag; persisted via `DbManager.saveResumePauseClock` for process death. |
| `PlayerListener.onIsPlayingChanged` | On play: `applyResumeRewindIfNeeded()` unless `suppressNextResumeRewind`. On pause: `recordPauseClockIfNeeded()`. |
| `computeResumeRewindMs` (`ResumeRewind.kt`) | **Hardcoded** thresholds: pause &lt; 10 s → 0 ms; 10 s–5 min → 15 s; &gt; 5 min → 30 s. Ignores `DeviceSettings.jumpBackwardsTime`. |
| `clampRewindMs` | Floors seek at chapter start or track start so rewind does not cross boundaries. |
| `shouldSkipAudioFocusAutoResume` | Skips rewind when pause was audio-focus loss and resume was not an explicit user action. |
| `userSeekClearsPauseClock` | User seek while paused clears the pause clock (no rewind on next play). |
| `PlayerNotificationService` | `markExplicitUserResume()` on user play paths; `markUserSeek()` on seek APIs; rehydrates pause clock on `preparePlayer` for same `mediaItemId`. |

**Existing tests:** `ResumeRewindTest.kt` (computation, pause duration, chapter clamp, audio focus, discontinuity).

**Settings today:** `pages/settings.vue` → `$db.updateDeviceSettings` → `AbsDatabase.updateDeviceSettings` → `DeviceSettings` in `DeviceClasses.kt` (JSON in `DbManager`). Relevant fields:

- `disableAutoRewind` — master off switch (used by resume rewind).
- `jumpBackwardsTime` (seconds) — **manual** jump back and notification seek increment, **not** resume rewind amount on Android.

**Sleep timer:** `SleepTimerManager` uses `autoSleepTimerAutoRewind` + `autoSleepTimerAutoRewindTime` (ms) — separate from resume rewind.

### iOS

Resume rewind uses a different model:

| Piece | Role |
| --- | --- |
| `PlayerTimeUtils` | Step function on time since `session.updatedAt` (seconds): &lt; 10 → 0; 10–60 → 3 s; 1–5 min → 10 s; 5–30 min → 20 s; 30+ min → 30 s. |
| `AudioPlayer.play(allowSeekBack:)` | When `allowSeekBack == true`, seeks to `calcSeekBackTime(currentTime, lastPlayedMs: session.updatedAt)`. |
| Call sites | Remote / lock screen / `PlayerHandler` use `play(allowSeekBack: true)`; cold init uses `false`. |

**Settings:** `DeviceSettings.swift` (Realm) mirrors `disableAutoRewind` and `jumpBackwardsTime`; resume rewind does **not** use `jumpBackwardsTime`.

**Existing tests:** `PlayerTimeUtilsTests.swift`.

### Cross-platform gap

Android uses pause clock anchored at **last pause** with fixed 15/30 s rewind. iOS uses **session `updatedAt`** with a multi-step seek table. Neither platform exposes min/full pause or anti-stacking. Implementation should **unify the math** (same inputs → same ms) while keeping each platform’s transport integration.

---

## Proposed design

### 1. Pure function: scaled rewind amount

Replace platform-specific step tables with one function (Kotlin + Swift port, identical semantics):

```text
Inputs:
  pauseDurationMs: Long
  disableAutoRewind: Boolean
  minPauseMs: Long          // setting: minimum pause for any rewind
  fullPauseMs: Long          // setting: pause at/above this → full rewind
  fullRewindMs: Long         // from existing jumpBackwardsTime (seconds) × 1000

Output:
  requestedRewindMs: Long

Rules:
  if disableAutoRewind → 0
  if pauseDurationMs < minPauseMs → 0
  if pauseDurationMs >= fullPauseMs → fullRewindMs
  else linear:
    fraction = (pauseDurationMs - minPauseMs) / (fullPauseMs - minPauseMs)
    requestedRewindMs = round(fullRewindMs * fraction)
```

**Validation:** `fullPauseMs >= minPauseMs` (enforce in settings UI and native defaults). If `fullPauseMs == minPauseMs`, treat any pause ≥ min as full rewind (avoid divide-by-zero).

**Full rewind amount:** Use existing **`jumpBackwardsTime`** (Settings → “Jump backwards time”) as `fullRewindMs` per Jason’s “keep existing auto-rewind amount setting.” Document in UI helper text that this value is also the maximum resume rewind (behavior change on Android, where resume is currently 15/30 s fixed).

**Long pauses:** Remove hardcoded 5-minute tier (30 s). Pauses longer than `fullPauseMs` cap at `fullRewindMs` only (no extra 30 s tier). If a longer rewind for very long breaks is desired, Jason can raise `jumpBackwardsTime` or `fullPauseMs` — see Q6.

### 2. Pure function: anti-stacking (required)

**Intent:** Multiple qualifying pause/resume cycles in a short window must not rewind **before** the position already established by the most recent auto-rewind in that window.

**Stateful input (per playback session / `mediaItemId`):**

```text
RewindStackState {
  anchorPositionMs: Long?     // book-absolute position after last applied auto-rewind
  anchorSetAtElapsedMs: Long? // SystemClock.elapsedRealtime() when anchor was set
}
```

**Combined apply (conceptual):**

```text
Inputs:
  currentPositionMs, requestedRewindMs from scaler,
  stackState, nowElapsedMs,
  stackWindowMs: Long         // see Q2

rawTargetMs = currentPositionMs - requestedRewindMs

if anchorPositionMs != null
   && (nowElapsedMs - anchorSetAtElapsedMs) <= stackWindowMs:
  effectiveTargetMs = max(rawTargetMs, anchorPositionMs)
else:
  effectiveTargetMs = rawTargetMs

actualRewindMs = currentPositionMs - effectiveTargetMs
(if actualRewindMs <= 0 → no seek)

After applying seek:
  if actualRewindMs > 0:
    anchorPositionMs = effectiveTargetMs
    anchorSetAtElapsedMs = nowElapsedMs
```

**Clear anchor when:**

- User seeks while paused (existing pause-clock clear behavior — extend to stack state).
- `mediaItemId` changes (new book/episode).
- `stackWindowMs` elapsed since `anchorSetAtElapsedMs` (lazy expiry on next rewind attempt).
- `disableAutoRewind` or requested rewind is 0.

Store stack state in `ResumePauseClock` (Android, in-memory only; optional Q3). iOS equivalent on `AudioPlayer` / session scope.

**Note:** This does not debounce button presses; it only limits how far back repeated **resume rewinds** can move the playhead.

### 3. Wire-up (implementation outline)

**Android**

1. Extend `DeviceSettings` + defaults + `DeviceSettingsTest` JSON fixture.
2. Replace `computeResumeRewindMs` signature/constants with scaler + settings.
3. Add `applyRewindWithStacking` (or extend `applyResumeRewind` in `PlayerListener`) using book-absolute `getCurrentTime()` already used for `clampRewindMs`.
4. Order: scaler → stacking clamp → existing `clampRewindMs` (chapter/track floor).
5. Pass settings from `DeviceManager.deviceData.deviceSettings`.

**iOS**

1. Add Realm fields on `DeviceSettings` (+ migration bump in `Database.swift`).
2. Replace `PlayerTimeUtils.timeToSeekBackForSinceLastPlayed` with same scaler; map “pause duration” to elapsed since pause (may need pause timestamp analogous to Android — see Q4).
3. Apply stacking before seek in `play(allowSeekBack:)`.
4. Update `PlayerTimeUtilsTests` and add stacking tests.

**Vue / Capacitor**

1. `pages/settings.vue`: two new rows under playback (dropdowns or shared pattern with jump times), e.g. seconds options `[3, 5, 10, 15, 30, 60, 120, 300]`.
2. `strings/en-us.json` labels + help (min pause, full pause, clarify jump-back = max resume rewind).
3. `setDeviceSettings` / default object / `plugins/db.js` payload — Jackson/Realm ignore unknown keys today; new fields need explicit addition on both natives.

### 4. Migration / defaults for existing users

| Field | Proposed default | Notes |
| --- | --- | --- |
| `autoRewindMinPauseSeconds` | `5` | Jason decision; replaces Android’s implicit 10 s. |
| `autoRewindFullPauseSeconds` | `60` | Linear ramp completes at 60 s pause. |

Missing keys in stored JSON/Realm → use defaults in `DeviceSettings.default()` / Swift `DeviceSettings` init / `setDeviceSettings()` in Vue.

### 5. Edge cases

| Case | Handling |
| --- | --- |
| Seek while paused | Clear pause clock (existing) + clear stack anchor. |
| Prepare/seek on session start | Do not treat as user seek (existing `userSeekClearsPauseClock`); do not set stack anchor on programmatic seeks. |
| Chapter / track boundaries | Keep `clampRewindMs` after stacking. |
| Start of book / chapter | Rewind may shrink to 0 near floor. |
| App killed while paused | Pause clock rehydrates from DB (existing). Stack anchor resets (in-memory) — acceptable; Q3. |
| Audio-focus ducking | Keep `shouldSkipAudioFocusAutoResume`; do not set stack anchor when rewind skipped. |
| Cast (`PLAYER_CAST`) | Apply same rewind path when local listener runs for cast player transitions; verify in manual test — Q5. |
| Sleep timer end | **No change** — still `seekBackward(autoSleepTimerAutoRewindTime)`; does not use scaler/stacker. |
| `disableAutoRewind` | Scaler returns 0; stacking unused. |
| Replay from start / end of item | `shouldSkipResumeRewindOnPlay` / `replayFromStart` — no rewind (existing). |
| Buffering pause events | Existing ignore when `!isPlaying && BUFFERING` — unchanged. |

---

## Out of scope (explicit)

- Debouncing, coalescing, or ignoring rapid **media button** / earbud play-pause events.
- Changing sleep-timer rewind settings or behavior.
- New “auto rewind amount” separate from `jumpBackwardsTime` unless Jason answers Q1 differently.

---

## Test plan (TDD)

**Order:** Write failing tests first, then implement.

### Pure functions (required first)

1. **`computeSmartResumeRewindMs`** (name TBD) — table tests:
   - disabled → 0
   - below min → 0
   - at min → 0 (boundary: &lt; min vs ≥ min)
   - at full → `fullRewindMs`
   - midpoint → rounded linear value
   - `fullPause == minPause` → full rewind at min boundary
2. **`applyRewindStacking`** — tests:
   - no prior anchor → full requested rewind
   - second rewind inside window → clamped to anchor
   - second rewind after window → independent full rewind
   - anchor cleared on user seek flag
   - requested 0 → no anchor update

Files: extend `ResumeRewindTest.kt`; add Swift tests mirroring cases in `PlayerTimeUtilsTests.swift` or new `SmartRewindTests.swift`.

### Integration / wiring tests

- Android: adjust existing `ResumeRewindTest` / listener tests if any; add tests for new `DeviceSettings` deserialization defaults (`DeviceSettingsTest.kt`).
- iOS: Realm default values for new fields.

### Settings UI

- Unit test optional: validate min/full constraint in Vue method (if logic extracted); otherwise manual QA only (visual layout exempt from test-first).

### After implementation PR

- Run **`/review-bugbot`** on the implementation PR and fix findings with tests. If bugbot unavailable, perform manual review checklist (edge table above + wet-finger manual scenario).

### Manual QA

- Android: earbud double/triple tap within 2 s with pause &gt; min setting — position should not walk back more than one rewind depth.
- Long pause (&gt; full) — full `jumpBackwardsTime` rewind once.
- Lock screen / notification resume matches in-app.

---

## Open questions

Answer with “defaults” to accept all proposed defaults.

| ID | Question | Proposed default |
| --- | --- | --- |
| **Q1** | Should **full rewind amount** on resume use existing **`jumpBackwardsTime`** (changing Android from fixed 15/30 s), or add a separate “Auto rewind amount” setting? | Use **`jumpBackwardsTime`**; add short help string in settings. |
| **Q2** | **Stacking window** duration: how long after an auto-rewind should repeated resumes be clamped to the same anchor? | **30 seconds** (`stackWindowMs = 30_000`). |
| **Q3** | Persist stack anchor across process death (while pause clock is persisted), or reset anchor on kill? | **In-memory only** (reset on kill); simpler, rare edge case. |
| **Q4** | iOS pause duration: record explicit pause timestamp (align with Android pause clock) vs continue using `session.updatedAt` (also updated on progress sync)? | **Add pause timestamp** on iOS player when paused for parity and accurate short pauses. |
| **Q5** | Should resume rewind run on **Chromecast** remote play the same as local ExoPlayer? | **Yes**, same rules when the app resumes cast playback from a paused state. |
| **Q6** | Android today rewinds **30 s** after 5 min pause; new design caps at `jumpBackwardsTime` (default 10 s). Accept reduction for long breaks? | **Yes** — single cap via `jumpBackwardsTime`; user can increase jump-back to 30 s if desired. |
| **Q7** | **UI option sets** for min/full pause seconds: use same list as `jumpBackwardsSecondsOptions` `[5,10,15,30,60,120,300]` or allow finer steps (e.g. 3 s min)? | **Same list** for consistency; default min **5**, full **60**. |
| **Q8** | Include **iOS** in the same implementation PR as Android? | **Yes**, one PR for feature parity unless release pressure dictates Android-first. |

---

## Implementation checklist (post-approval)

1. [ ] TDD: pure scaler + stacking tests (Kotlin + Swift).
2. [ ] Settings model + migration + Vue UI + strings (`en-us` minimum).
3. [ ] Android wire-up in `PlayerListener` / `ResumeRewind.kt` / `ResumePauseClock`.
4. [ ] iOS wire-up + pause timestamp if Q4 default accepted.
5. [ ] Run unit tests (`ResumeRewindTest`, `DeviceSettingsTest`, iOS unit tests).
6. [ ] Manual wet-finger / notification / sleep-timer regression.
7. [ ] Open implementation PR; `/review-bugbot`; no merge until approved.

---

## Assumptions

1. Jason’s stacking issue is from **multiple independent resume rewinds**, not from a single pause duration miscalculation (current Android min 10 s already suppresses very short pauses; lowering min to 5 s **increases** rewind eligibility unless stacking and scaling are shipped together).
2. “Auto rewind” in settings means **`disableAutoRewind`**, not sleep-timer rewind.
3. Book-absolute position APIs used for rewind (`getCurrentTime()` / session current time) remain the source of truth for stacking anchor.
4. No server-side setting sync — device-local only, consistent with current `DeviceSettings`.