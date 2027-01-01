# Plan: Smart auto-rewind on resume (pause-aware scaling + no stacking)

**Status:** Plan only — awaiting Jason approval before implementation.

**Problem (Jason):** On Android with wet fingers on earbuds, pause/unpause can fire 2–3 times within a second or two. Each resume can apply another auto-rewind, so rewinds stack and listening position jumps backward.

**Scope:** Resume auto-rewind when playback starts again after a pause (in-app, lock screen, notification, widget, Android Auto / media buttons, Chromecast via the same Android listener, and iOS in-app / remote / interruption resume). **Out of scope:** debouncing or dropping rapid earbud/media-button events (explicitly rejected). Sleep-timer auto-rewind keeps its own settings and code path.

**Success criteria (implementation PR):**

1. Settings UI exposes **minimum pause** (default **5 s**) and **full-rewind pause** (proposed default **60 s**). Saving is rejected or corrected so `full >= min`.
2. With auto-rewind enabled: pause **shorter than** the minimum → rewind `0`; pause **at or above** the full-rewind pause → the full rewind amount; between those values the amount scales linearly.
3. Rapid pause/resume cycles never rewind **before** the book position left by the previous auto-rewind while that rewind is still inside the stacking window. Multiple quick cycles cost at most one rewind depth.
4. `disableAutoRewind` stays the master switch. When it is true, resume does not rewind on either platform.
5. There is no existing user setting for **resume** rewind amount (see current behavior). Implementation keeps the current Android typical amount (**15 s**) as the full rewind amount unless Jason answers Q1 otherwise. Manual jump-back (`jumpBackwardsTime`) and sleep-timer rewind stay unchanged.
6. Failing unit tests for the pure rewind computation and the no-stacking rule land before production wiring. All new and changed logic has unit tests. Pure visual layout of the new settings rows is exempt from test-first; the min/full validation helper is not.

---

## Current behavior (verified in this repo)

Resume rewind is **native**. Vue/JS only stores the disable flag and unrelated jump/sleep settings. There is **no** settings control today for resume rewind seconds, minimum pause, or full-rewind pause.

### Android (primary target)

| Piece | What the code actually does |
| --- | --- |
| `ResumePauseClock` (`ResumePauseClock.kt`) | On pause, records `pausedAtElapsedRealtime`, wall clock, `mediaItemId`, and whether the pause was audio-focus loss. Persists that clock in Paper (`DbManager.saveResumePauseClock`) so a killed process can measure pause length. |
| `PlayerListener.onIsPlayingChanged` | Play: `applyResumeRewindIfNeeded()` unless `suppressNextResumeRewind`. Pause (`playWhenReady == false`): `recordPauseClockIfNeeded()`. Buffering is ignored so a stall is not treated as pause/resume. |
| `computeResumeRewindMs` (`ResumeRewind.kt`) | Hardcoded: pause **&lt; 10_000 ms → 0**; **10 s through 5 min → 15_000 ms**; **&gt; 5 min → 30_000 ms**. Does **not** read `jumpBackwardsTime` or any other amount setting. |
| `shouldApplyResumeRewind` | False when rewind is disabled, pause duration is unknown, replay-from-start, or `computeResumeRewindMs` is 0. Existing test: a **5 s** pause does not rewind. |
| `clampRewindMs` | After computing the requested amount, floors the seek at chapter start when the book has chapters; otherwise at the current **track** start for multi-file books; otherwise at `0`. Uses book-absolute `PlayerNotificationService.getCurrentTime()`. |
| `shouldSkipAudioFocusAutoResume` | If the pause was audio-focus loss and resume was not an explicit user play, skip rewind. |
| `userSeekClearsPauseClock` | A **user** seek while paused clears the pause clock. Prepare/session seeks must not. |
| `PlayerNotificationService.play()` | Marks `ResumePauseClock.markExplicitUserResume()`, then `currentPlayer.play()`. In-app play, media session, widget, and lock-screen resume all go through this or an equivalent `playWhenReady` path that still hits `PlayerListener`. |
| Listeners | `mPlayer.addListener(PlayerListener)` in `initializeMPlayer`. Cast also attaches `PlayerListener` in `CastManager` when the cast player is created. |
| `seekBackward` | Calls `seekPlayer`, which calls `ResumePauseClock.markUserSeek()`. Resume rewind uses `seekBackward`, so the rewind seek itself is flagged as a user seek. The pause clock is **not** cleared on that seek because `playWhenReady` is true (`userSeekClearsPauseClock` requires paused). |

**Pause length:** `pauseDurationMs` uses elapsed realtime, and rejects the sample if wall clock and elapsed realtime disagree by more than 120 s (reboot / clock jump). `null` duration means no rewind.

**After every resume attempt**, `applyResumeRewind()` clears the pause clock, including when rewind was skipped.

**Existing tests:** `android/app/src/test/java/com/audiobookshelf/app/player/ResumeRewindTest.kt`.

**What “wet finger” does on Android today:** each pause/resume under **10 s** already computes **0** rewind. Stacking of 15 s rewinds requires each pause in the cycle to be **at least 10 s**, or a stale/missing clock. Lowering the default minimum to **5 s** (Jason’s decision) will make 5–10 s pauses rewind when they currently do not, so the stacking rule is required even if 1–2 s taps stay at 0.

**Media buttons:** `MediaSessionCallback` already counts headset clicks in a 1 s window (double-click → jump back, triple → jump forward). Single play/pause is **not** dropped. This plan does **not** add debounce and does **not** change that click counter.

### Settings storage (JS/Vue ↔ native)

`pages/settings.vue` keeps a local `settings` object, then `saveSettings()` → `$db.updateDeviceSettings({ ...this.settings })` (`plugins/db.js`).

**Android**

- `AbsDatabase.updateDeviceSettings` Jackson-parses the Capacitor payload into `DeviceSettings` (`DeviceClasses.kt`) and writes `DeviceManager.deviceData` through `DbManager.saveDeviceData`.
- Persistence is **Paper**, not a JSON file. `DeviceSettings` fields used at runtime are read from `DeviceManager.deviceData.deviceSettings`.
- Resume rewind reads only `disableAutoRewind`.
- `jumpBackwardsTime` (default 10) is **manual** jump-back and ExoPlayer `setSeekBackIncrementMs`. It is not the resume rewind amount.
- `autoSleepTimerAutoRewind` / `autoSleepTimerAutoRewindTime` (default 300_000 ms) are sleep-timer only (`SleepTimerManager.tryRewindAutoSleepTimer`). The settings label `LabelAutoRewindTime` belongs to that sleep-timer row.
- `DeviceSettings` is a Kotlin data class. A new field **must** have a default (same pattern as `continueSeries`) or Jackson/Paper loads of old saved settings break. `DeviceManager` init already patches some missing sleep-timer fields; new rewind fields should default on the data class and in `DeviceSettings.default()`.

**Vue today:** `disableAutoRewind` toggle is on both platforms. There is no min-pause or full-pause row. `setDeviceSettings()` copies known keys from `deviceData.deviceSettings` and ignores unknown keys.

**iOS**

- `DeviceSettings` is a Realm object. `AbsDatabase.updateDeviceSettings` builds a **new** `DeviceSettings()` and copies a fixed set of keys. New keys are dropped until that method, `deviceSettingsToJSON`, and Realm schema are updated.
- Realm `schemaVersion` is **21** in `AppDelegate.swift`. Adding persisted properties needs a version bump; Realm fills new properties from their Swift defaults if no custom migration writes them.

### iOS resume rewind

Different clock and a different step table:

| Piece | What the code actually does |
| --- | --- |
| `PlayerTimeUtils.timeToSeekBackForSinceLastPlayed` | `nil` or **&lt; 10 s → 0**; **&lt; 60 s → 3 s**; **&lt; 5 min → 10 s**; **&lt; 30 min → 20 s**; else **30 s**. The code uses `<`, so exactly 10 s yields 3 s. |
| Clock | `AudioPlayer.play(allowSeekBack:)` uses `session.updatedAt`, **not** a dedicated pause timestamp. `pause()` syncs progress asynchronously (`PlayerProgress.syncFromPlayer`), which writes `updatedAt`. A fast resume can run before that write, so “time since last played” can be longer than the real pause. That is a plausible iOS stacking path for rapid cycles. |
| Call sites | In-app play (`AbsAudioPlayer.playPlayer` → `PlayerHandler.paused = false`), lock screen / remote play-pause, and interruption resume all call `play(allowSeekBack: true)`. Cold queue init uses `allowSeekBack: false`. |
| Floor | `calcSeekBackTime` only clamps at `0`, not at chapter/track start. |

`PlayerTimeUtilsTests.swift` assertions match the **current** Swift table (0 / 3 / 10 / 20 / 30). Some comments in that file still describe an older table; trust the assertions and `PlayerTimeUtils.swift`.

iOS `DeviceSettings` has `disableAutoRewind` and `jumpBackwardsTime`. Resume rewind does not use `jumpBackwardsTime`. Sleep-timer auto-rewind settings are Android-oriented in the Vue sleep section (`v-if="!isiOS"` on several sleep rows).

### Cross-platform gap

Android measures pause from a dedicated pause clock and rewinds a fixed 15 s or 30 s. iOS measures from `session.updatedAt` and rewinds 3 / 10 / 20 / 30 s. Neither platform has min/full pause settings or anti-stacking. Shared math (same inputs → same rewind ms) is the implementation goal; each platform keeps its own play/seek integration.

---

## Proposed design

### Assumptions (implementation)

1. Android is the main target. iOS is in the same implementation PR unless Jason answers Q8 otherwise.
2. “Keep existing auto-rewind amount” cannot mean a resume-amount setting, because none exists. Default is to keep Android’s current **15 s** typical resume rewind as the **full** amount after scaling. See Q1.
3. Linear scaling runs from **0 at the minimum pause** to **full amount at the full-rewind pause**. A pause equal to the minimum therefore rewinds 0. See Q9.
4. Stacking uses **book-absolute** position (`getCurrentTime()` on Android, session/player current time on iOS).
5. Settings stay device-local, same as today’s `DeviceSettings`.
6. No media-button debounce.

### 1. Pure function: scaled rewind amount

One function, same semantics in Kotlin and Swift:

```text
Inputs:
  pauseDurationMs
  disableAutoRewind
  minPauseMs          // setting, default 5_000
  fullPauseMs         // setting, default 60_000
  fullRewindMs        // default 15_000 unless Q1 changes this

Output:
  requestedRewindMs

Rules:
  if disableAutoRewind → 0
  if pauseDurationMs < minPauseMs → 0
  if fullPauseMs <= minPauseMs → fullRewindMs   // equal bounds: any pause >= min is a full rewind
  if pauseDurationMs >= fullPauseMs → fullRewindMs
  else:
    fraction = (pauseDurationMs - minPauseMs) / (fullPauseMs - minPauseMs)
    requestedRewindMs = round(fullRewindMs * fraction)   // nearest ms, half up
```

**Validation:** `fullPauseMs >= minPauseMs`. Enforce in the settings helper before save, and clamp on native read if stored values are inverted (`full = min`).

**Long pauses:** drop Android’s extra 30 s tier and iOS’s 20/30 s tiers. Pause longer than `fullPauseMs` still rewinds only `fullRewindMs`. See Q6.

### 2. No stacked rewinds (required)

**Rule:** remember the book position **after** the last applied auto-rewind and the elapsed time when that rewind landed. For a later resume, if that rewind is still inside the stacking window, the new seek target must not be **less than** that remembered position.

```text
RewindStackState {                 // per mediaItemId
  anchorPositionMs: Long?          // book position after last applied auto-rewind
  anchorSetAtElapsedMs: Long?      // elapsedRealtime / equivalent when it landed
}

Inputs:
  currentPositionMs
  requestedRewindMs                // scaler output, already chapter/track clamped
  stackState, nowElapsedMs
  stackWindowMs                    // default 30_000, Q2

if requestedRewindMs <= 0:
  do not seek; leave stack state unchanged
else:
  rawTargetMs = currentPositionMs - requestedRewindMs
  if anchor is set AND (nowElapsedMs - anchorSetAtElapsedMs) <= stackWindowMs:
    effectiveTargetMs = max(rawTargetMs, anchorPositionMs)
  else:
    effectiveTargetMs = rawTargetMs
  actualRewindMs = currentPositionMs - effectiveTargetMs
  if actualRewindMs > 0:
    seek to effectiveTargetMs
    anchorPositionMs = effectiveTargetMs
    anchorSetAtElapsedMs = nowElapsedMs
  else:
    do not seek; keep the existing anchor and its original timestamp
```

**Worked example (defaults: min 5 s, full 60 s, full rewind 15 s, window 30 s):**

- Position 100_000 ms. Pause 60 s. Resume. Rewind 15 s → land at 85_000. Anchor = 85_000.
- Play 1 s (position 86_000). Pause 10 s (still inside 30 s). Resume. Scaled rewind is between 0 and 15 s. Unclamped target would be before 85_000, so clamp to 85_000. At most the original rewind depth.
- Three pause/resume cycles that never play past 85_000: later cycles rewind 0.

**Clear the anchor when:**

- The user seeks while paused (same condition that already clears the pause clock).
- `mediaItemId` changes.
- The stacking window has expired (lazy check on the next rewind attempt).
- Auto-rewind is disabled.

**Do not clear the anchor when:**

- `ResumePauseClock.clear()` runs after a normal resume (that clear is required for pause timing and must leave stack state intact).
- The auto-rewind seek itself calls `seekPlayer` / `markUserSeek()`. Only a real user seek clears the anchor.

Store stack state next to the pause clock on Android, **in memory only** (Q3). iOS: same state on `AudioPlayer`.

This does not drop or delay button events. It only limits how far repeated **resume rewinds** can move the playhead.

### 3. Apply order

1. Skip paths that already skip rewind (disabled, unknown pause, replay-from-start, audio-focus auto-resume).
2. Scale requested ms from pause duration and settings.
3. Chapter/track floor (`clampRewindMs` on Android; add the same floor on iOS if Q8 includes iOS).
4. Stacking clamp against the anchor.
5. Seek only if the remaining rewind is &gt; 0.
6. If a seek happened, set the anchor to the **actual** landing position.

Chapter clamp must run **before** stacking so the anchor is the position the listener actually reached.

### 4. Settings UI and storage

New device settings (names can match this plan):

| Field | Default | UI |
| --- | --- | --- |
| `autoRewindMinPauseSeconds` | `5` | Playback settings, same dropdown pattern as jump times |
| `autoRewindFullPauseSeconds` | `60` | Same |

Proposed option list: `[5, 10, 15, 30, 60, 120, 300]` (Q7). Show the rows on iOS and Android. Leave them visible when auto-rewind is disabled; they have no effect until it is enabled.

On save, if full &lt; min, set full = min (or refuse the change). Put that rule in a small JS helper so it can be unit-tested with `node --test`, matching `utils/*.test.mjs`.

**Android write path:** add fields to `DeviceSettings` with defaults, `DeviceSettings.default()`, Vue `data.settings` + `setDeviceSettings()`, and `DeviceSettingsTest` JSON that omits the new keys.

**iOS write path:** Realm properties with defaults, schema version 22, `AbsDatabase.updateDeviceSettings` reads the new keys, `deviceSettingsToJSON` returns them.

Native resume code reads the stored ints and converts to ms. Vue does not compute rewind.

### 5. Migration / defaults for existing users

Missing keys → min **5**, full **60**, full rewind amount **15 s** (Q1). Existing `disableAutoRewind`, `jumpBackwardsTime`, and sleep-timer rewind values stay as stored.

Behavior change for current users who leave defaults:

- Android pauses of 5–10 s start rewinding a **small** scaled amount (today: 0).
- Android pauses of 10 s–5 min no longer always rewind a flat 15 s; they scale until 60 s, then 15 s.
- Android pauses over 5 min rewind 15 s instead of 30 s (Q6).
- iOS step table is replaced by the same scaler (Q6, Q8).

### 6. Edge cases

| Case | Handling |
| --- | --- |
| Seek while paused | Clear pause clock (existing) and stack anchor. |
| Session prepare seek | Not a user seek (`userSeekClearsPauseClock`). Do not set or clear the stack anchor. |
| Auto-rewind seek | Uses `seekBackward` → `markUserSeek`. Must not clear the anchor. |
| Chapter / track boundary | Keep `clampRewindMs` **before** stacking. iOS currently only clamps at 0; match Android floors if iOS is in scope. |
| Start of book / chapter | Floor can shrink rewind to 0. Do not set a new anchor if nothing was applied. |
| App killed while paused | Pause clock rehydrates from Paper when the same `mediaItemId` is prepared. Stack anchor resets (in-memory). A kill between stacked resumes can allow one new rewind. Q3. |
| Reboot while paused | Existing clock skew check drops the pause duration → no rewind. |
| Audio-focus ducking | Keep skip-unless-explicit-play. Do not set an anchor when rewind is skipped. |
| Chromecast | Cast player already has `PlayerListener`. Same rewind path. Q5. |
| Lock screen / notification / widget / Android Auto | Resume goes through the service play path and `PlayerListener`. Same rules. |
| Sleep timer | Unchanged. Android sleep-timer rewind still `seekBackward(autoSleepTimerAutoRewindTime)`. That seek is not a resume rewind and does not use the scaler. The next user resume may still apply resume rewind from the pause clock, which is today’s behavior. |
| `disableAutoRewind` | Scaler returns 0. No anchor updates. |
| End of item / replay from start | Existing `shouldSkipResumeRewindOnPlay`. |
| Buffering | Existing ignore of `isPlaying=false` while buffering. |
| iOS rapid resume | Dedicated pause timestamp (Q4) so pause length is not `session.updatedAt`. |
| Headset double/triple click | Leave `MediaSessionCallback` click counting unchanged. |

---

## Out of scope (explicit)

- Debouncing, coalescing, delaying, or dropping rapid **media button** / earbud play-pause events.
- Changing the existing headset double-click / triple-click jump behavior.
- Changing sleep-timer rewind settings or behavior.
- Reusing `jumpBackwardsTime` as the resume rewind amount, unless Jason chooses that in Q1.
- Adding a separate “auto rewind amount” settings row, unless Jason chooses that in Q1.

---

## Test plan (TDD)

**Order:** write failing tests first, then implement until they pass.

JS tests use the repo’s existing `node --test` runner (`package.json` `npm test`). Android uses JUnit under `android/app/src/test`. iOS uses XCTest. CI APK/iOS workflows currently assemble the apps; implementation still runs the unit tests locally and should add them to CI only if a unit-test job already exists or is trivial to hook up — do not invent a large CI project in this feature.

### Pure functions (required first)

1. **Scaled rewind** (`ResumeRewindTest.kt`, Swift mirror):
   - disabled → 0
   - pause &lt; min → 0
   - pause == min → 0 (linear start)
   - pause == full → `fullRewindMs`
   - midpoint → rounded linear value (example: min 5 s, full 60 s, full rewind 15_000 ms, pause 32_500 ms → 7_500 ms)
   - `fullPause == minPause` and pause ≥ min → `fullRewindMs`
   - inverted stored bounds are treated as `full = min` at the settings boundary, not inside the scaler
2. **Stacking:**
   - no anchor → full requested rewind
   - second rewind inside the window cannot land before the anchor
   - second rewind after the window is independent
   - clamped zero rewind keeps the original anchor timestamp
   - user seek clears the anchor; auto-rewind seek does not
   - requested 0 does not create an anchor
   - chapter-clamped landing is what gets stored as the anchor

### Settings / storage (required)

- Android `DeviceSettingsTest`: old JSON without the new keys deserializes to min 5 and full 60.
- JS helper: `full < min` is corrected; defaults applied when values are missing.
- iOS: new Realm properties default to 5 and 60; `deviceSettingsToJSON` includes them.

### Wiring

Update existing `ResumeRewindTest` cases that encode the old 10 s / 15 s / 30 s table. Keep tests for pause-clock, chapter clamp, audio focus, and discontinuity.

### Settings UI

Dropdown layout and labels: visual only, exempt from test-first. Validation helper: tested.

### After the implementation PR

Run `/review-bugbot` on that PR and fix findings with tests. If bugbot is unavailable, do a manual review against the edge-case table and the wet-finger scenario. Do not merge.

### Manual QA

- Android: pause ≥ min, resume (one rewind), then two more pause/resume cycles inside the window — playhead must not move earlier than the first rewind landing.
- Pause &lt; 5 s — no rewind.
- Pause ≥ 60 s — one full rewind.
- Lock screen / notification resume matches in-app.
- Disable auto rewind — no resume rewind.
- Sleep-timer rewind still uses its own setting.

---

## Open questions

Answer with “defaults” to accept all proposed defaults.

| ID | Question | Proposed default |
| --- | --- | --- |
| **Q1** | There is **no** resume auto-rewind amount setting today. Android uses hardcoded 15 s / 30 s; iOS uses 3 / 10 / 20 / 30 s. What should the **full** rewind amount be after scaling? | **15 seconds**, hardcoded. Do not reuse `jumpBackwardsTime` (manual skip, default 10 s) or sleep-timer `autoSleepTimerAutoRewindTime`. Do not add a new amount row unless you want one. |
| **Q2** | How long after an applied auto-rewind should later resumes be clamped to that landing position? | **30 seconds**. |
| **Q3** | Persist the stack anchor across process death? | **In-memory only**. Pause length still survives via the existing pause clock. |
| **Q4** | iOS pause length: keep using `session.updatedAt`, or record a pause timestamp like Android? | **Record a pause timestamp** on pause. `updatedAt` is a progress-sync field and can lag a rapid resume. |
| **Q5** | Apply the same resume-rewind rules while Chromecast is the active player? | **Yes**. Cast already uses `PlayerListener`. |
| **Q6** | Replace the current step tables (Android 30 s after 5 min; iOS up to 30 s) with the single scaled cap from Q1? | **Yes**. Long pauses rewind the full amount only (15 s with the Q1 default). |
| **Q7** | Dropdown values for min and full pause? | **`[5, 10, 15, 30, 60, 120, 300]`**. Defaults min **5**, full **60**. |
| **Q8** | Include iOS in the same implementation PR as Android? | **Yes**. |
| **Q9** | At a pause **equal** to the minimum, linear scaling from 0 yields **0 ms**. Start rewinding only **above** the minimum? | **Yes**. “Shorter than the minimum → no rewind”; equal to the minimum is the start of the ramp at 0. |
| **Q10** | If a later resume is fully clamped (rewind 0), should the stacking window restart? | **No**. Keep the original anchor time so a burst of taps cannot extend the window forever. |

---

## Implementation checklist (post-approval)

1. [ ] TDD: failing scaler + stacking tests (Kotlin; Swift if Q8 is yes).
2. [ ] Settings model, Paper/Realm defaults, Vue rows, `en-us` strings, JS validation helper + `node --test`.
3. [ ] Android wire-up in `ResumeRewind.kt`, `PlayerListener`, `ResumePauseClock` (stack state survives pause-clock clear).
4. [ ] iOS wire-up and pause timestamp if Q4/Q8 defaults stand.
5. [ ] Run `ResumeRewindTest`, `DeviceSettingsTest`, JS helper tests, and iOS unit tests.
6. [ ] Manual wet-finger / notification / sleep-timer regression.
7. [ ] Implementation PR, `/review-bugbot`, no merge until approved.

---

## Standing rules for the implementation PR

- Karpathy: state assumptions; minimum code; surgical diffs; success criteria above.
- Test-first for logic. Unit tests for all new and changed code.
- Do not implement media-button debounce.
- Do not merge.
