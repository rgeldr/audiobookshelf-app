# Plan: rewind on resume after pause (Android)

**Status:** Plan only — no implementation in the planning PR.

**Repo:** `rgeldr/audiobookshelf-app` (fork of `advplyr/audiobookshelf-app`). **Scope:** Android native player only (Jason’s sideloaded build: in-app UI, media notification, lock screen, Bluetooth/Pixel Buds, Android Auto, home-screen widget).

**User request (verbatim):** Rewind the audiobook by 15 seconds after a pause; rewind by 30 seconds if the pause lasts longer than 5 minutes.

---

## Standing rules (implementation PR)

These apply to the follow-up implementation work:

1. **Karpathy guidelines** (`.cursor/rules/karpathy-guidelines.mdc`): state assumptions up front; smallest change that satisfies the request; surgical edits only; verifiable success criteria before claiming done.
2. **Test-first:** write a failing unit test that specifies the behavior before production code.
3. **Unit tests** for all new and changed production code (Kotlin; JS only if Vue/settings change).
4. **`/review-bugbot`** on the implementation PR; fix findings with tests. If Bugbot is unavailable in the session, manual diff review against this plan and say so in the PR.
5. **CI green** before merge (`./gradlew :app:testDebugUnitTest` at minimum for touched test classes).

**Out of scope unless Jason asks:** iOS parity, server/API changes, Media3 migration, changing ExoPlayer buffer/retry policy (see `.cursor/plans/streaming-buffer.md`), replacing the lock-screen/resume bookmark architecture (see `.cursor/plans/lockscreen-pause-resume.md`).

---

## 1. Where pause/resume happens today

### Architecture (single funnel)

All Android playback goes through **`PlayerNotificationService`** (extends `MediaBrowserServiceCompat` for Android Auto) and **ExoPlayer** (`mPlayer`) or Cast. Pause and resume ultimately call:

| Entry surface | Path into native code |
| --- | --- |
| In-app play/pause (`AudioPlayer.vue` → Capacitor) | `AbsAudioPlayer.playPause` / `playPlayer` / `pausePlayer` → `play()` / `pause(PAUSE_IN_APP)` / `playPause(PAUSE_IN_APP)` |
| Media notification & lock screen | `MediaSessionCallback` / `MediaButtonReceiver` → `handleTransport` → `play()` / `pause(PAUSE_MEDIA_SESSION)` |
| Bluetooth / headset | `MediaSessionCallback.handleCallMediaButton` → `handleTransport` (origins: `PAUSE_HEADSET`, `PAUSE_MEDIA_BUTTON`) |
| Android Auto | Same `MediaSessionCallback` (`onPlay` / `onPause` / browse `onPlayFromMediaId` → `resumeFromRecentItem` or `preparePlayer`) |
| Home-screen widget | `onStartCommand` / `RESUME_FROM_WIDGET_ACTION` → `deliverMediaButton` → `handleTransport`; seek buttons call `jumpBackward` / `jumpForward` directly |
| Sleep timer | Ends with `closePlayback()` (not a pause) — see §2 |

`handleTransport` (`PauseResume.kt` + `PlayerNotificationService.kt`) decides **`ResumeAction`**: warm resume uses **`resumeLoaded` → `play()`**; cold/empty player uses **`resumeFromBookmark` → `preparePlayer(..., playWhenReady=true)`**.

**ExoPlayer listener:** `PlayerListener.onIsPlayingChanged` runs for every transition to **actually playing** (with guards that ignore buffering flicker via `lazyIsPlaying`).

### Existing auto-rewind (upstream + fork)

**Already implemented** in `PlayerListener.onIsPlayingChanged` when `isPlaying` becomes true:

- Reads companion `PlayerListener.lastPauseTime` (wall clock `System.currentTimeMillis()` set on pause).
- Honors settings toggle **`disableAutoRewind`** (`pages/settings.vue`, `DeviceClasses.disableAutoRewind`).
- Calls private **`calcPauseSeekBackTime()`** — tiered schedule (0 s if ≤10 s, 3 s, 10 s, 20 s, 29.5 s by pause length).
- Clamps rewind to **current book chapter start** (`getCurrentBookChapter()?.startMs`), not track/file boundary.
- **Seek while paused** resets `lastPauseTime = 0` on `DISCONTINUITY_REASON_SEEK` (cancels rewind).
- **`closePlayback`** sets `lastPauseTime = 0`.

Upstream/iOS mirror the same tiers in `PlayerTimeUtils.swift` (with tests). Settings label: **“Disable auto rewind”** (`LabelDisableAutoRewind`).

The lock-screen/resume bookmark work (`.cursor/plans/lockscreen-pause-resume.md`) explicitly left **`calcPauseSeekBackTime` unchanged**; it added `ResumeBookmark`, `handleTransport`, widget/Android Auto resume, and `rememberResumeBookmark()` on pause. **`StreamRecovery.kt`** documents pause origins and that **`reopenStreamOnResume` is always false** (no session reopen on play after pause).

**Gap vs Jason’s request:**

1. **Thresholds** — replace tiered 3/10/20/29.5 s with **15 s (pause ≤ 5 min)** and **30 s (pause > 5 min)**.
2. **Process death** — after OEM kill, warm `lastPauseTime` is **0**; `STATE_READY` sets `lastPauseTime = -1` when it was 0, so **cold resume from bookmark does not rewind today**. Need **persisted pause clock** (§2).
3. **Book switch** — `prepareLibraryItem` does **not** clear `lastPauseTime`; starting another title after pausing could incorrectly rewind (pre-existing edge case; fix in implementation).
4. **Short / audio-focus pauses** — today ≤10 s pause yields **no** rewind; Jason’s rule would rewind **15 s for any pause > 0** unless we add a debounce (§2).

### Chosen central place (one rewind per resume)

**Keep the single application point:** apply rewind inside **`PlayerListener.onIsPlayingChanged`** when transitioning to playing, **immediately before** `mediaProgressSyncer.play`, using a **new pure Kotlin helper** (see §4). Do **not** duplicate logic in `play()`, `MediaSessionCallback`, widget, or Vue.

**Rationale:** Every resume path ends in ExoPlayer `play()` / `playWhenReady=true`, which fires `onIsPlayingChanged` once per real resume (buffering excluded). `play()` also runs `shouldReplayFromStart` for ended items — rewind logic must **skip** when restarting from end/beginning (§2).

**Refactor:** Move pause-duration math and clamp math into testable top-level functions in a new file (e.g. `ResumeRewind.kt`) or extend `PauseResume.kt`; thin `PlayerListener` to orchestrate.

---

## 2. Rules and edge cases

### Pause timestamp

| Requirement | Decision |
| --- | --- |
| Monotonic clock | Record pause start as **`SystemClock.elapsedRealtime()`** (immune to user TZ / NTP jumps). |
| Persist across process death | Store on pause: **`pausedAtElapsedRealtime`** in **`DeviceManager` / DB** next to the existing **`ResumeBookmark`** (or a dedicated small preference row). Clear on: successful rewind apply, `closePlayback`, new `preparePlayer` for a **different** `mediaItemId` / session identity, and when `disableAutoRewind` is on. |
| In-memory | Keep an in-process copy (replace or supplement `lastPauseTime`) to avoid disk read on every resume. Rehydrate from persistence when service starts and loaded item matches bookmark. |

**Pause duration:** `elapsedRealtime() - pausedAtElapsedRealtime` at resume time.

### Rewind amounts (locked — Jason, 2026-12-06)

| Pause duration | Rewind |
| --- | ---: |
| **< 10 s** | **0** (no rewind) |
| **≥ 10 s and ≤ 5:00** | **15 000** ms |
| **> 5:00** | **30 000** ms |

Boundaries (unit-tested): `9_999` ms → 0; `10_000` ms → 15 s; `300_000` ms (5:00) → 15 s; `300_001` ms → 30 s.

If **`disableAutoRewind`** is true → **0** ms (unchanged semantics).

### Position clamp

Apply rewind to the **playback position after resume, before sync interval restarts**:

1. **Floor 0** (absolute book time).
2. **Chapter floor:** if `getChapterForTime` is non-null, do not seek before **`chapter.startMs`** (preserve today’s behavior).
3. **Track floor (locked):** when **no chapters**, clamp at **`currentTrack.startOffsetMs`** for multi-file books; when chapters exist, **chapter start** clamp only (today’s behavior).

Use existing **`seekPlayer` / `seekBackward`** so multi-track seek math stays centralized.

### Edge behaviors

| Scenario | Behavior |
| --- | --- |
| **Very short pause** | Pauses **under 10 seconds** → **no** rewind (see table above). |
| **Audio focus (navigation/maps)** | Do **not** record a pause clock for **`PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS`**; auto-resume after transient focus loss → **no** rewind. User/explicit pauses still record the clock and rewind on resume. |
| **Seek while paused** | **Keep:** user seek cancels rewind (`lastPauseTime`/pause clock cleared) — same as today. |
| **Stop vs pause** | `TransportButton.Stop` → **`PauseAndKeep`** (bookmark kept). Treat as pause for rewind. **`closePlayback`** (in-app Close, sleep timer, notification dismiss per fork rules) → **no** resume rewind; clear pause clock. |
| **Switching books** | **`preparePlayer`** with a new session → **clear** pause clock; no rewind on first play of the new item. |
| **End of book / `STATE_ENDED`** | `play()` may **`seekTo(0)`** via `shouldReplayFromStart`. **Skip** resume rewind when `playRestartsFromBeginning(loadedPlayer)` or `shouldReplayFromStart` applies. |
| **Sleep timer** | **`SleepTimerManager`** calls **`closePlayback()`** — playback torn down; **no** rewind on a later manual start (fresh session). |
| **Cold resume from bookmark** | After process death, use **persisted** `pausedAtElapsedRealtime` (and/or bookmark `savedAt` only as fallback if clock missing) so a 6-minute lock-screen pause still yields **30 s** rewind. |
| **Cast** | Same listener path on phone ExoPlayer; Cast playback when session is on Chromecast — **follow today’s pattern** (no Cast-specific change unless testing shows dual-player gap). |
| **Server sync** | Rewind runs in `onIsPlayingChanged` **before** `mediaProgressSyncer.play`. The **rewound position** is what subsequent sync ticks send (same as manual seek-then-play). **`positionToResume`** (bookmark vs server progress on cold start) is unchanged; rewind applies **after** the player is at the chosen resume position. |

### Locked product decisions (Jason, 2026-12-06)

1. **< 10 s** no rewind; **10 s–5:00** → 15 s; **> 5:00** → 30 s (boundary tests required).
2. **Transient audio-focus** auto-resume → skip rewind; explicit/user pauses count.
3. **Multi-file without chapters** → clamp at current **track/file** start.
4. **Android only** — do not change iOS `PlayerTimeUtils`.

---

## 3. Settings

**Recommendation (Karpathy: simplest):**

- **Keep the existing** `disableAutoRewind` toggle (default **off** = rewind enabled). Update user-facing copy if needed to describe 15 s / 30 s / 5 min instead of old tiers.
- **Hardcode** 15 s, 30 s, and 5 min in Kotlin constants — **no** new sliders unless Jason wants configurability.

Do **not** add a second toggle if `disableAutoRewind` already covers opt-out.

---

## 4. Tests (TDD plan)

### New file: `ResumeRewind.kt` (or equivalent)

Pure functions (names illustrative):

```kotlin
fun computeResumeRewindMs(pauseDurationMs: Long, disabled: Boolean): Long
fun clampRewindMs(rewindMs: Long, currentTimeMs: Long, chapterStartMs: Long?, trackStartMs: Long?): Long
fun shouldApplyResumeRewind(
  pauseDurationMs: Long?,
  disabled: Boolean,
  replayFromStart: Boolean,
  userSeekWhilePaused: Boolean,
  // optional: pauseOrigin / audioFocusOnly
): Boolean
```

### Failing tests to write first (`ResumeRewindTest.kt`)

**`computeResumeRewindMs`**

- `disabled=true` → `0`
- `pauseDurationMs=9_999` → `0`
- `pauseDurationMs=10_000` → `15_000`
- `pauseDurationMs=4 * 60 * 1000` → `15_000`
- `pauseDurationMs=5 * 60 * 1000` → `15_000` (**exactly 5:00**)
- `pauseDurationMs=5 * 60 * 1000 + 1` → `30_000`
- `pauseDurationMs=2 * 60 * 60 * 1000` → `30_000`

**`clampRewindMs`**

- current 20 s, rewind 15 s → effective 15 s
- current 5 s, rewind 15 s → effective 5 s (clamp to 0)
- current 100 s, chapter starts 90 s, rewind 15 s → effective 10 s
- multi-track: no chapter, track starts 60 s, current 65 s, rewind 15 s → effective 5 s

**`shouldApplyResumeRewind`**

- `replayFromStart=true` → false
- `userSeekWhilePaused=true` → false
- `pauseDurationMs=null` (no clock) → false
- audio-focus-only rule if implemented

### Service / listener integration (where feasible)

- Extend or add **`PlayerListener`-focused tests** only if extracted logic is insufficient; prefer keeping heavy ExoPlayer in instrumented tests **out of scope** unless already present.
- Re-run existing suites: **`PauseResumeTest`**, **`StreamRecoveryTest`**, **`DeviceSettingsTest`** — must stay green.

### JS

**None** unless settings copy changes — then optional snapshot/string test only.

### Implementation order

1. Add `ResumeRewindTest.kt` → run `./gradlew :app:testDebugUnitTest --tests com.audiobookshelf.app.player.ResumeRewindTest` → **red**.
2. Implement helpers → **green**.
3. Wire `PlayerListener` + persistence → extend tests for persistence helpers if extracted.
4. Remove or deprecate **`calcPauseSeekBackTime`** private tiers; keep one code path.

---

## 5. Verification on device (Jason)

**Environment:** Android Studio, **Temurin JDK 21**, debug APK on Pixel phone (Pixel Buds Pro 2, Android Auto, widget as installed today).

Build/install:

```bash
cd android && ./gradlew :app:assembleDebug
```

Install the debug APK from `android/app/build/outputs/apk/debug/`.

For each path: play an in-progress book, pause **>10 s but <5 min**, resume → **~15 s** back; pause **>5 min**, resume → **~30 s** back. Confirm with notification elapsed time or known chapter position.

| # | Path | Steps |
| --- | --- | --- |
| 1 | In-app | `AudioPlayer` play/pause |
| 2 | Lock screen | Pause from notification; resume from lock-screen transport |
| 3 | Media notification | Play/pause while unlocked |
| 4 | Pixel Buds | Play/pause on buds; optional double-tap seek unchanged |
| 5 | Android Auto | Pause/resume from car head unit |
| 6 | Widget | Pause from widget; play from widget (foreground service resume) |
| 7 | Process death | Pause >1 min; force-stop app or kill process; resume from widget/lock screen → rewind still applies |
| 8 | Seek while paused | Pause; seek; resume → **no** extra rewind |
| 9 | Toggle off | Enable **Disable auto rewind** → resume with no jump |
|10 | Close vs pause | Pause → resume rewinds; **Close** → later play starts fresh without rewind-from-old-pause |

Logcat tags: `PlayerListener`, `PlayerNotificationService` — look for rewind ms applied.

---

## 6. Files to change, risks, out of scope

### Files (implementation)

| File | Change |
| --- | --- |
| **New** `android/.../player/ResumeRewind.kt` | Pure rewind/clamp/decision helpers |
| **New** `android/.../test/.../ResumeRewindTest.kt` | Unit tests |
| `PlayerListener.kt` | Use helpers; monotonic + persisted pause clock; remove old tier function |
| `PlayerNotificationService.kt` | Clear pause clock on `preparePlayer` identity change / `closePlayback` (if not only in listener) |
| `DeviceManager` / DB layer (bookmark or settings store) | Persist `pausedAtElapsedRealtime` + media id key |
| `PauseResume.kt` | Optional: `ResumeBookmark` field `pausedAtElapsedRealtime` |
| `pages/settings.vue` + `strings/en-us.json` | Optional copy tweak for auto-rewind description |

**Touch only if needed:** `MediaProgressSyncer` (should not need logic change if rewind precedes `play()`).

### Risks

| Risk | Mitigation |
| --- | --- |
| Double rewind | Only apply in **one** listener path; clear clock after apply |
| Rewind on new book after pause | Clear clock in **`preparePlayer`** when session identity changes |
| Cold resume without persistence | Tests + manual process-death case |
| Audio focus “duck” pause | Origin/debounce rules + tests |
| Interaction with server progress merge | Rewind after position settled; manual multi-device test |
| Cast / dual player | Manual smoke; defer Cast-only fix if broken |

### Out of scope

- Changing iOS `PlayerTimeUtils` tiers
- New configurable rewind intervals in settings UI
- Uncommenting `checkCurrentSessionProgress` / 30 s session recheck block
- Lock-screen **resumption card** / Media3 migration
- Upstream PR to `advplyr/audiobookshelf-app` (fork-only unless Jason requests)

---

---

## Success criteria (implementation PR)

- [ ] All new/changed Kotlin covered by unit tests; `./gradlew :app:testDebugUnitTest` passes.
- [ ] Manual checklist §5 passes on Jason’s phone for listed surfaces.
- [ ] `disableAutoRewind` still disables behavior.
- [ ] `/review-bugbot` clean or findings fixed with tests.
- [ ] CI green on the implementation PR.