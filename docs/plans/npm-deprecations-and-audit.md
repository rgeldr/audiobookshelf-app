# Plan: npm deprecations, `npm audit`, and Android build warnings (Nuxt 2 / Capacitor Android)

**Status:** Plan only — no `package.json`, lockfile, Gradle, or other build-tool version changes in the planning PR. Implementation waits for Jason’s go-ahead.

**Repo:** `rgeldr/audiobookshelf-app` (fork of `advplyr/audiobookshelf-app`). **Primary build path:** Windows → `npm ci` → `npm run generate` → `npx cap sync android` → Android Studio / `./android/gradlew assembleDebug`. **Ship target:** personal sideloaded Android APK (static Nuxt bundle in `dist/` copied into the Android asset pipeline via Capacitor). The fork periodically merges `advplyr/master`; prefer small, reversible diffs and avoid fork-only churn unless clearly labeled.

**Baseline snapshot (this plan, 2026-12-09; npm/npm audit on pre-merge `master`, Android section refreshed after merge through `e6cb22e`):**

| Signal | Count |
| --- | --- |
| `npm warn deprecated` lines on `npm ci` | 8 unique packages (see §1) |
| `npm audit` | **74** total (12 low, 25 moderate, 34 high, 3 critical) |
| `npm audit --omit=dev` | **72** total (dev-only tree accounts for **2** package entries: `@capacitor/cli`, `sucrase`) |
| Android Gradle Plugin vs `compileSdk 36` | **Warning** on `installDebug` / configuration (see §8) — AGP **8.8.2** tested through API **35** only |

Assumptions (state explicitly per Karpathy guidelines):

1. **Runtime model:** The shipped artifact is a **WebView + static JS/CSS** from `nuxt generate` (`ssr: false`, `target: 'static'`). There is **no Node.js** on the phone. Vulnerabilities in **devDependencies** and in **build-only** transitive deps (webpack, Nuxt CLI, Tailwind’s Sucrase, `@capacitor/cli`) affect the **developer machine / CI**, not APK bytes.
2. **HTTP on device:** Much server traffic uses **`$nativeHttp`** (`CapacitorHttp`), but **`$axios`** remains wired (`plugins/axios.js`, many pages/components, `AbsAudioPlayer.js`). Both can end up in the webpack bundle unless tree-shaking removes unused paths — treat **axios as shipped** until proven otherwise by a bundle audit during implementation.
3. **`npm audit` suggestions are not automatic truth:** Several `fixAvailable` entries point at **Nuxt 4** or **downgrading** `@nuxtjs/axios` to `5.6.0`. This plan **does not** use `npm audit fix --force`.

---

## Standing rules (implementation PR)

1. **Karpathy guidelines** (`.cursor/rules/karpathy-guidelines.mdc`): state assumptions; smallest change; surgical edits; verifiable success criteria before claiming done.
2. **TDD:** New/changed **application** code still gets unit tests first. **Dependency-only, npm config-only, and Android Gradle config-only changes are exempt** from “write a failing test first”; verification is **existing suites + full generate/Capacitor/Android build** (§5).
3. **`/review-bugbot`** on the implementation PR; fix findings (add tests when application code changes). If Bugbot is unavailable, manual diff review against this plan and say so in the PR.
4. **CI green** — at minimum the workflow in `.github/workflows/build-apk.yml` (`npm ci`, `npm run generate`, `npx cap sync`, `assembleDebug`) plus `npm test` and `./android/gradlew :app:testDebugUnitTest` when touching Android/Kotlin.
5. **Upstream-friendly:** Prefer `overrides` / direct dep patch bumps over editing `node_modules`. Document fork-only choices in the implementation PR. Consider upstreaming isolated fixes (e.g. Babel plugin rename in `nuxt.config.js`) separately from fork-only `overrides`.

---

## 1. Deprecation warnings (`npm ci`)

Each row: **package**, **dependency path** (`npm ls` / `npm explain`), **origin**, **minimal fix**, **tier**.

### 1.1 `@babel/plugin-proposal-*` (five plugins)

| Deprecated package | Path | Origin | Minimal fix | Tier |
| --- | --- | --- | --- | --- |
| `plugin-proposal-private-methods@7.18.6` | `nuxt` → `@nuxt/babel-preset-app` → plugin | Transitive **Nuxt 2.18** | `overrides` mapping each `@babel/plugin-proposal-*` to the matching `@babel/plugin-transform-*` at a current 7.x, **or** wait for Nuxt 2 EOL acceptance | Medium |
| `plugin-proposal-class-properties@7.18.6` | same | same | same | Medium |
| `plugin-proposal-nullish-coalescing-operator@7.18.6` | same | same | same | Medium |
| `plugin-proposal-optional-chaining@7.21.0` | same | same | same | Medium |
| `plugin-proposal-private-property-in-object@7.21.11` | `nuxt` → `@nuxt/babel-preset-app` (also `@babel/preset-env` pulls a placeholder package) | Transitive Nuxt **plus** **repo Babel config** | See §1.1a | Safe / Medium |

**`npm explain` root (all five proposal plugins):** `package.json` → `nuxt@^2.15.7` → `@nuxt/babel-preset-app@2.18.1` → each `@babel/plugin-proposal-*`.

#### 1.1a Repo Babel config (surgical)

`nuxt.config.js` currently adds:

```js
babel: {
  plugins: [['@babel/plugin-proposal-private-property-in-object', { loose: true }]]
}
```

`@babel/plugin-transform-private-property-in-object` **already exists** in the tree via `@babel/preset-env` (`npm ls @babel/plugin-transform-private-property-in-object`).

**Proposed minimal fix (implementation):**

1. Rename the plugin in `nuxt.config.js` to `@babel/plugin-transform-private-property-in-object` (same `{ loose: true }` options).
2. Run `npm run generate` and confirm no Babel errors.
3. **Optional follow-up:** Remove the extra plugin entirely if generate/tests pass without it (preset-env may already cover private fields); only do this if verified — avoids duplicate transform work.

This **alone does not** silence the five warnings from `@nuxt/babel-preset-app`; it only fixes the **explicit** proposal naming in our config.

**Cannot fully eliminate** Nuxt’s proposal plugins without **overrides** (medium risk) or **leaving Nuxt 2** (out of scope).

### 1.2 `lodash.template@4.18.1`

| Path | Origin | Fix | Tier |
| --- | --- | --- | --- |
| `nuxt` → `@nuxt/vue-renderer` → `vue-server-renderer@2.7.16` → `lodash.template` | Transitive **Vue 2 / Nuxt 2** server renderer | **No fix** on Nuxt 2 without replacing Nuxt/Vue major versions. Used at **build/generate** time, **not** bundled into the static client APK. | Accept / out of scope |

### 1.3 `source-map-resolve@0.5.0`

| Path | Origin | Fix | Tier |
| --- | --- | --- | --- |
| `@teckel/vue-pdf` → `raw-loader` → `webpack@4` → `micromatch` → `snapdragon` → `source-map-resolve` | Transitive **webpack 4** (PDF reader build chain) | **Build-time only.** Fixing requires webpack 5+ / different PDF pipeline (Nuxt 3 or custom webpack config). **No practical fix** on Nuxt 2 without scope creep. | Accept / out of scope |

### 1.4 `glob@10.5.0` (security deprecation banner)

Multiple `glob` majors coexist:

| Version | Path | In APK? | Fix |
| --- | --- | --- | --- |
| **10.5.0** | `tailwindcss` (dev) → `sucrase` → `glob@10.5.0` | **No** (devDependency) | **Safe:** `overrides` to `glob@10.4.5` or latest 10.x/11.x **after** `npm run generate` + Tailwind pass; or bump `tailwindcss` if it pulls a fixed Sucrase |
| 9.3.5 | `@capacitor/cli` → `rimraf` | Build machine only | Address with Capacitor CLI alignment (§4 tier medium) |
| 8.1.0 | `nuxt` builder/webpack | Build only | Nuxt 2 / webpack 4 |
| 7.2.3 | webpack 4 `cacache` / `rimraf` | Build only | Nuxt 2 |

The **`npm ci` warning** refers specifically to **`glob@10.5.0`** under **Sucrase** (dev).

---

## 2. `npm audit` — methodology and risk model

### 2.1 Commands (repeat before/after any implementation)

```bash
npm ci 2>&1 | tee /tmp/npm-ci-warnings.txt
npm audit
npm audit --omit=dev
npm audit --json > /tmp/npm-audit-full.json
npm audit --omit=dev --json > /tmp/npm-audit-prod.json
```

### 2.2 Shipped vs build-time (APK relevance)

| Category | Package entries (of 74) | Reaches sideloaded APK? |
| --- | ---: | --- |
| Build-only transitive (webpack, Nuxt internals, `cacache`, `chokidar`, etc.) | 42 | **No** — CI / dev machine only |
| Build-only direct (`nuxt`, `@capacitor/cli`) | 3 | **No** |
| Transitive build tooling (legacy crypto/browserify, concurrent copy libs) | 18 | **No** |
| **Runtime or direct prod deps** (see §2.4) | 11 | **Yes** (when the feature/code path is included in the bundle) |

**Honest verdict for a personal sideloaded Android app:**

- **~63 of 74** flagged packages are **build/CI tooling** on a trusted dev PC. They matter for **supply-chain hygiene** and **Windows build safety**, not for “attacker on the phone exploits webpack.”
- **~11 entries** map to **JavaScript that can ship** in `dist/`. Of those, **realistic phone-side risk** concentrates on:
  - **`axios`** (if used against an untrusted or compromised server — many advisories are **Node-proxy-specific** and low relevance in WebView; still worth patching via override).
  - **`socket.io-client` / `ws` / `engine.io-client`** (WebSocket to **your** Audiobookshelf server — patch if fixes are semver-safe).
  - **`epubjs` → `xmldom`** when opening **untrusted EPUB** files (malicious publication XML).
  - **`pdfjs-dist`** when opening **untrusted PDF** (historical PDF.js CVEs; version is old via `@teckel/vue-pdf`).
- **3 critical** severities in audit output: **`cross-spawn`**, **`tar`**, **`xmldom`** — only **`xmldom`** is on a **shipped** path (via `epubjs`). **`cross-spawn`** and **`tar`** are **build/CLI** (see §2.3).

### 2.3 Critical severities (detail)

| Package | Why audit says critical | Path | APK / reachable? | Proposed direction |
| --- | --- | --- | --- | --- |
| **`cross-spawn@7.0.6`** | Windows command/argument injection when spawning processes (multiple GHSA) | `@nuxt/cli` → `execa`; `@capacitor/cli` → `@ionic/utils-subprocess`; `sucrase` → `glob` → `foreground-child` | **Build machine only.** Jason builds on Windows — **moderate practical risk** if a compromised npm script invoked malicious spawn args; **not** in APK. | **Safe:** `overrides` → `cross-spawn@^7.1.0` (or latest 7.x patch), rerun `npm ci` + generate |
| **`tar@6.2.1`** | Many archive extraction / DoS advisories | `@capacitor/cli` (dev); `cacache` ← webpack terser plugin (build) | **Build only** (unpacking npm/caches during build). | **Medium:** bump `@capacitor/cli` to align with Capacitor 7 (§4); optional `overrides` on `tar` for webpack chain if CLI bump insufficient |
| **`xmldom@0.3.0`** | XML/DOM mishandling, injection, DoS (critical GHSA on ≤0.6.0) | **`epubjs@0.3.88`** (direct dep) → `EpubReader.vue` | **Shipped** when EPUB reader runs. Reachable when user opens a **hostile EPUB** from the library. Personal server + trusted library → **lower** risk; still the **highest-fidelity runtime fix** in tier safe. | **Safe:** bump **`epubjs` to `0.3.93`** (audit-suggested; verify lock + reader smoke test). `xmldom` may still be flagged — confirm with `npm ls xmldom` after bump; consider **`overrides`** to `@xmldom/xmldom` only if epubjs compatible |

### 2.4 High severities that ship (callouts)

| Package | Direct? | Notes | Fix direction |
| --- | --- | --- | --- |
| **`@nuxtjs/axios` / `axios@0.21.4`** | yes / transitive | Ancient axios; large advisory bundle. WebView ≠ Node, but client-side issues remain. | **Medium:** `overrides.axios` to latest **0.30.x or 1.x** supported by `@nuxtjs/axios@5.13.6` (must test refresh/token flows); long-term: reduce `$axios` surface on Capacitor |
| **`socket.io-client@4.8.1`** | yes | Real-time to self-hosted server. | **Safe/medium:** run `npm audit fix` (non-force) for semver-safe bump; retest socket plugin |
| **`engine.io-client` / `ws`** | transitive | Same transport stack. | Usually fixed with socket.io-client bump |
| **`@teckel/vue-pdf` / `pdfjs-dist@2.7.570`** | yes | PDF reader; old pdf.js. Audit shows **no** automatic fix. | **Medium:** evaluate newer `@teckel/vue-pdf` / pin `pdfjs-dist` override; test `PdfReader.vue`; may require fork if package abandoned |
| **`pdfjs-dist`** | transitive | Same | Same |

Remaining **high** entries (`webpack`, `braces`, `postcss`, `defu`, `devalue`, `nuxt` internals, etc.) are **build-time** or **generate-time** only for this static target.

### 2.5 Full package-level classification (74 audit entries)

Severity is the **npm audit rollup** for each dependency name (one row per entry). **Phase:** `build` = not bundled in APK; `ship` = can be bundled. **Reachable (runtime):** rough judgment for **typical** audiobook listening + occasional ebook — not a formal penetration test.

| Package | Sev | Direct | Phase | Reachable | Tier / action |
| --- | --- | --- | --- | --- | --- |
| `@capacitor/cli` | high | yes | build | no | Medium — align CLI v7 with `@capacitor/android@7` |
| `@npmcli/move-file` | mod | no | build | no | Safe — `npm audit fix` |
| `@nuxt/builder` | mod | no | build | no | Accept until Nuxt 3 |
| `@nuxt/cli` | mod | no | build | no | Accept; cross-spawn override helps spawn chain |
| `@nuxt/components` | mod | no | build | no | Accept |
| `@nuxt/config` | mod | no | build | no | Safe — `npm audit fix` if lock changes minimal |
| `@nuxt/core` | high | no | build | no | Accept |
| `@nuxt/generator` | high | no | build | no | Accept |
| `@nuxt/loading-screen` | high | no | build | no | Safe — `npm audit fix` |
| `@nuxt/server` | high | no | build | no | Accept |
| `@nuxt/telemetry` | high | no | build | no | Safe — `npm audit fix` |
| `@nuxt/utils` | mod | no | build | no | Accept |
| `@nuxt/vue-app` | mod | no | build | no | Accept |
| `@nuxt/vue-renderer` | mod | no | build | no | Accept |
| `@nuxt/webpack` | high | no | build | no | Accept |
| `@nuxtjs/axios` | high | yes | ship | partial | Medium — axios override + test |
| `@nuxtjs/proxy` | high | no | build | no | Dev proxy only; tied to axios module |
| `@nuxtjs/youch` | low | no | build | no | Safe — `npm audit fix` |
| `@teckel/vue-pdf` | high | yes | ship | when PDF open | Medium — pdfjs upgrade path |
| `@vue/component-compiler-utils` | mod | no | build | no | Safe — `npm audit fix` |
| `anymatch` | mod | no | build | no | Safe — `npm audit fix` |
| `axios` | high | no | ship | partial | Medium — overrides |
| `braces` | high | no | build | no | Safe — `npm audit fix` |
| `browserify-sign` | low | no | build | no | Safe — `npm audit fix` |
| `cacache` | high | no | build | no | Safe — `npm audit fix` / tar override |
| `cache-loader` | mod | no | build | no | Safe — `npm audit fix` |
| `chokidar` | high | no | build | no | Safe — `npm audit fix` |
| `cookie` | low | no | ship | low | Safe — `npm audit fix`; verify socket client |
| `copy-concurrently` | mod | no | build | no | Safe — `npm audit fix` |
| `create-ecdh` | low | no | build | no | Safe — `npm audit fix` |
| `cross-spawn` | critical | no | build | no | **Safe — override ≥7.1.0** |
| `crypto-browserify` | low | no | build | no | webpack polyfill; build only |
| `defu` | high | no | build | no | Nuxt merge util at build; audit ties to axios downgrade suggestion — ignore force |
| `devalue` | high | no | build | no | Accept (generate serialization) |
| `elliptic` | low | no | build | no | Safe — `npm audit fix` |
| `engine.io-client` | high | no | ship | yes | Safe — with socket.io bump |
| `epubjs` | mod | yes | ship | when EPUB open | **Safe — bump 0.3.93** |
| `external-editor` | low | no | build | no | Safe — `npm audit fix` |
| `glob` | mod | no | build | no | Overrides / CLI bump (§1.4) |
| `hard-source-webpack-plugin` | mod | no | build | no | Accept |
| `http-proxy-middleware` | high | no | build | no | Dev/proxy; not in static APK |
| `inquirer` | low | no | build | no | Safe — `npm audit fix` |
| `ip` | high | no | build | no | Accept |
| `micromatch` | high | no | build | no | Safe — `npm audit fix` |
| `minimatch` | high | no | build | no | Often fixed via glob/tar/CLI bumps |
| `move-concurrently` | mod | no | build | no | Safe — `npm audit fix` |
| `node-libs-browser` | low | no | build | no | webpack polyfills |
| `nuxt` | high | yes | build | no | Accept on Nuxt 2 |
| `optimize-css-assets-webpack-plugin` | mod | no | build | no | Safe — `npm audit fix` |
| `parse-git-config` | high | no | build | no | Safe — `npm audit fix` (telemetry) |
| `pdfjs-dist` | high | no | ship | when PDF open | Medium |
| `postcss` | high | no | build | no | Build CSS pipeline; Safe patch override if needed |
| `readdirp` | mod | no | build | no | Safe — `npm audit fix` |
| `rimraf` | mod | no | build | no | CLI / webpack |
| `serialize-javascript` | high | no | build | no | Safe — `npm audit fix` |
| `socket.io-client` | high | yes | ship | yes | Safe — `npm audit fix` + socket smoke test |
| `style-resources-loader` | mod | no | build | no | Accept |
| `sucrase` | mod | no | build | no | dev; tied to glob@10 |
| `tar` | critical | no | build | no | Medium — CLI + overrides |
| `terser` | mod | no | build | no | Safe — `npm audit fix` |
| `terser-webpack-plugin` | high | no | build | no | Safe — `npm audit fix` |
| `tmp` | high | no | build | no | Safe — `npm audit fix` |
| `vue` | low | no | ship | low | ReDoS in `parseHTML` — low practical risk in app |
| `vue-loader` | mod | no | build | no | Safe — `npm audit fix` |
| `vue-server-renderer` | mod | no | build | no | Accept |
| `vue-template-compiler` | mod | no | build | no | Accept |
| `vue-toastification` | low | yes | ship | low | Optional major bump — **low priority** |
| `vuex` | low | no | ship | low | Accept |
| `watchpack` | high | no | build | no | Safe — `npm audit fix` |
| `watchpack-chokidar2` | high | no | build | no | Safe — `npm audit fix` |
| `webpack` | high | no | build | no | Accept on Nuxt 2 |
| `webpack-dev-middleware` | high | no | build | no | Dev server only |
| `ws` | high | no | ship | yes | Patch via socket stack |
| `xmldom` | critical | no | ship | EPUB only | **Safe — via epubjs bump** |

---

## 3. Proposed fix tiers (no `npm audit fix --force`)

### Tier 1 — Safe now (behavior-preserving if green CI)

Implement as **one or two small PRs** after approval:

1. **`nuxt.config.js`:** `@babel/plugin-transform-private-property-in-object` (§1.1a).
2. **`package.json` `overrides`** (illustrative — exact versions pinned in implementation):
   - `cross-spawn`: `^7.1.0`
   - `glob@10`: latest non-vulnerable 10.x/11.x for Sucrase subtree only (validate Tailwind)
   - Optional: `tar`, `postcss` patch minors if lockfile review shows only build impact
3. **`epubjs`:** `0.3.88` → `0.3.93` (direct dep pin).
4. **`npm audit fix`** (default, **without** `--force`); re-run audit and **revert** any unexpected major downgrades (watch `@nuxtjs/axios`).
5. Record **before/after** warning and audit counts in the PR description.
6. **Android Gradle Plugin (§8):** bump `com.android.tools.build:gradle` from **8.8.2** → **8.9.2** (minimum **8.9.1**) in `android/build.gradle` only — **no** `compileSdk` / `targetSdk` change (stay at **36**, matching upstream).

**Expected outcome:** Deprecation count drops by **1** (repo Babel name) to **0** for glob@10 if overridden; Babel proposal warnings likely remain until tier 2 overrides. Audit total may drop modestly (exact number is empirical — dry-run on baseline still reported 74). Android configuration should no longer print the **“recommend using a newer Android Gradle plugin to use compileSdk = 36”** warning on `assembleDebug` / `installDebug`.

**Recommended AGP / Gradle (Android tier 1):** **AGP 8.9.2** (floor **8.9.1** per [minimum tools for API level](https://developer.android.com/build/releases/about-agp#api-level-support)), **Gradle wrapper 8.11.1** (unchanged — already meets AGP 8.9’s minimum), **JDK 17+** for Gradle (Jason’s **Temurin 21** in Android Studio and CI Java 21 are fine).

### Tier 2 — Medium (needs manual testing)

1. **Babel proposal → transform `overrides`** for all five plugins under `@nuxt/babel-preset-app` (full `npm run generate` + Android smoke).
2. **`axios` override** to a patched 0.30.x/1.x + regression on login, refresh token (`plugins/axios.js`), `AbsAudioPlayer` session calls, and representative `$nativeHttp` paths.
3. **`@capacitor/cli` v7** to match Capacitor 7 Android runtime (today: CLI **6.2.3** vs `@capacitor/android@7`) — fixes devDependency advisories, improves `tar`/`glob`/`minimatch` on build machine.
4. **`@teckel/vue-pdf` / `pdfjs-dist`:** research upgrade or replacement; test `PdfReader.vue` on device.
5. **`socket.io-client`:** if tier 1 bump insufficient, explicit minor/patch bump within v4.

### Tier 3 — Out of scope (architecture change)

| Change | Why | Rough effort |
| --- | --- | --- |
| **Nuxt 3 + Vite** | Clears most webpack/babel audit noise; breaking for entire Vue 2 app | Large — full app migration, Capacitor config revisit |
| **webpack 5 without Nuxt 3** | Unsupported officially for Nuxt 2 | High risk / not recommended |
| **Remove `@teckel/vue-pdf` / EPUB stack** | Would drop features | Product decision |
| **Replace `@nuxtjs/axios` with native-only HTTP** | Large refactor | Medium–large |

---

## 4. Implementation sequence (after go-ahead)

1. Branch `cursor/npm-audit-tier1-fa26` (or similar) from `master`.
2. Apply tier 1 only; commit lockfile with message referencing this plan.
3. **Verification (§5)** — all green before PR.
4. Jason reviews APK size diff (optional) and EPUB/PDF smoke tests on device.
5. Tier 2 only after tier 1 merged or in a stacked PR if preferred.

---

## 5. Verification checklist (success criteria)

Capture **before** and **after** metrics in the implementation PR.

| Step | Command | Pass criterion |
| --- | --- | --- |
| Clean install | `npm ci` | Exit 0; compare deprecation warning count |
| Unit tests | `npm test` | All Node tests pass (`utils/*.test.mjs`) |
| Static bundle | `npm run generate` | Exit 0; `dist/` produced |
| Capacitor | `npx cap sync android` | Exit 0 |
| Android debug APK | `./android/gradlew assembleDebug -p android --no-daemon` | Exit 0; **no** AGP/`compileSdk 36` mismatch warning |
| Install debug (device/emulator) | `./android/gradlew :app:installDebug -p android --no-daemon` | Exit 0; same warning check (Jason’s local repro) |
| Kotlin unit tests | `./android/gradlew :app:testDebugUnitTest -p android --no-daemon` | Exit 0 |
| Audit | `npm audit` and `npm audit --omit=dev` | Counts documented; critical runtime (`xmldom` path) addressed or explicitly accepted |

**Manual smoke (Jason):** connect to server, play audiobook, open EPUB (`EpubReader.vue`), open PDF (`PdfReader.vue`), confirm socket-driven UI updates.

---

## 6. Android Gradle Plugin vs `compileSdk 36`

### 6.1 Symptom (Jason, `gradlew installDebug`)

```text
WARNING: We recommend using a newer Android Gradle plugin to use compileSdk = 36.
This Android Gradle plugin (8.8.2) was tested up to compileSdk = 35.
```

This is a **compatibility advisory**, not a failed build. It means the project’s **`compileSdk`** is above the API level Google **tested** against the pinned **Android Gradle Plugin (AGP)**. Builds can still succeed; Google recommends aligning versions.

### 6.2 Where versions are set today

| Setting | Value | File |
| --- | --- | --- |
| **AGP classpath** | `com.android.tools.build:gradle:8.8.2` | `android/build.gradle` (`buildscript.dependencies`) |
| **`compileSdk` / `targetSdk`** | **36** | `android/variables.gradle` → `compileSdkVersion`, `targetSdkVersion` |
| **`minSdk`** | 24 | `android/variables.gradle` |
| **Module `compileSdk`** | `rootProject.ext.compileSdkVersion` | `android/app/build.gradle` (`android.compileSdk`) |
| **Gradle wrapper** | **8.11.1** | `android/gradle/wrapper/gradle-wrapper.properties` |
| **Kotlin Gradle plugin (classpath)** | **2.0.0** | `android/build.gradle` `ext.kotlin_version` (used for `kotlin-gradle-plugin`) |
| **Kotlin libs version (ext)** | **2.1.0** | `android/variables.gradle` `kotlin_version` (used by `app/build.gradle` dependencies) |
| **App JVM toolchain** | **17** | `android/app/build.gradle` `kotlin { jvmToolchain(17) }` |
| **CI JDK** | **21** (Temurin) | `.github/workflows/build-apk.yml` |
| **Google Services plugin** | 4.4.2 | `android/build.gradle` |

Capacitor wires in via `android/app/capacitor.build.gradle` (generated by `cap sync`); SDK levels flow from `variables.gradle`, not from Capacitor’s npm package.

**Upstream (`advplyr/audiobookshelf-app` `master`):** Same **`compileSdk`/`targetSdk` 36** in `variables.gradle` and same **AGP 8.8.2** in `android/build.gradle` — upstream has the **same warning**. A one-line AGP bump is a good **upstream PR** candidate (no fork-only fork divergence).

### 6.3 Official compatibility (Google)

Sources: [About Android Gradle plugin — minimum tools for API level](https://developer.android.com/build/releases/about-agp#api-level-support), [AGP 8.9.0 release notes](https://developer.android.com/build/releases/agp-8-9-0-release-notes), [AGP 8.10.0 release notes](https://developer.android.com/build/releases/agp-8-10-0-release-notes).

| API / `compileSdk` | Minimum AGP | AGP release notes “max API tested” |
| --- | --- | --- |
| **36** | **8.9.1** | **8.9.0** documents max API **35**; **8.10.0+** documents max API **36** |
| 35 | 8.6.0 | 8.8.x tested through 35 (current warning) |

**Smallest safe fix (recommended):** bump AGP to **8.9.2** (latest **8.9.x** patch with R8/shrinker fixes) — meets the **8.9.1** floor for API 36.

**Gradle wrapper:** AGP **8.9** requires Gradle **≥ 8.11.1** ([compatibility table](https://developer.android.com/build/releases/about-agp#updating-gradle)). The repo already uses **`gradle-8.11.1-all`** — **no wrapper bump** required for AGP 8.9.2.

**JDK:** AGP 8.9 minimum **JDK 17** for running Gradle/AGP. Jason’s **JDK 21** (Android Studio / Temurin) is supported. CI already uses Java **21**. The app module’s **`jvmToolchain(17)`** bytecode target stays as-is unless a separate Kotlin/JVM bump is desired.

**Do not** use `android.suppressUnsupportedCompileSdk` in `gradle.properties` for this — that only hides the warning; the plan is to **match** supported versions.

**Alternative (not smallest):** AGP **8.10.x** if we want release notes that explicitly list “max API level **36**” (8.10.0+). Prefer **8.9.2** first; escalate to 8.10.x only if a warning persists after 8.9.2.

**Out of scope / wrong fix:** Lowering `compileSdk`/`targetSdk` to **35** would silence the warning but **diverges** from upstream’s Android 16 targeting and is not merge-friendly.

### 6.4 Capacitor 6 / 7 and Kotlin constraints

| Concern | Assessment |
| --- | --- |
| **`@capacitor/android@7`** (runtime, `package.json`) | Uses the **app’s** AGP from `android/build.gradle`, not its internal `node_modules/@capacitor/android/capacitor/build.gradle` (that file’s **8.7.2** is for publishing the Capacitor AAR only). Capacitor 7 is routinely built with AGP **8.2+**; **8.9.2** is within normal support. |
| **`@capacitor/cli@6`** (dev) | Does not pin app AGP; **`cap sync`** regenerates Capacitor Gradle snippets but leaves root `build.gradle` alone. CLI 6→7 is a **separate** npm tier-2 item (§3). |
| **Kotlin** | App already uses **Kotlin 2.0+** plugin and **2.1.0** stdlib via `variables.gradle`. AGP **8.9.2** supports Kotlin **2.0 / 2.1** in current Android Studio tracks. Optional hygiene: align `build.gradle` `ext.kotlin_version` **2.0.0** with **2.1.0** in `variables.gradle` in the same PR if the Kotlin plugin is bumped to **2.1.0** — **not required** for the AGP warning fix; treat as follow-up if sync warnings appear. |
| **Cordova plugins** | `cordovaAndroidVersion` in `variables.gradle`; no known AGP 8.9 blocker for this project. |

### 6.5 Tier placement

| Item | Tier |
| --- | --- |
| AGP **8.8.2 → 8.9.2** (single classpath line) | **Tier 1 — safe now** (§3) |
| Gradle wrapper stay **8.11.1** | Tier 1 (no change) |
| AGP **8.10+** / Gradle **8.13+** ladder | Tier 2 — only if needed for a future **`compileSdk` 36.1** (min AGP **8.13.0**) or Studio-driven upgrades |
| AGP 9.x + Gradle 9.x | Tier 3 — major toolchain; Capacitor/Nuxt unaffected but high validation cost |

### 6.6 Verification (Android-specific)

Same standing rules as §5: **no new Kotlin unit tests required** for AGP-only bump (build-config exempt from TDD); run existing **`ContinueSeriesActivityTest`** and full `:app:testDebugUnitTest` suite.

1. `./android/gradlew :app:testDebugUnitTest -p android --no-daemon`
2. `./android/gradlew assembleDebug -p android --no-daemon`
3. `./android/gradlew :app:installDebug -p android --no-daemon` (with device/emulator — Jason’s repro)
4. Confirm log output has **no** `compileSdk = 36` / “tested up to compileSdk = 35” **WARNING** from AGP (other warnings such as `flatDir` may remain — separate issue).

---

## 7. Open questions (for Jason before implementation)

1. **Upstream:** Should tier 1 items that touch `nuxt.config.js` be PR’d to `advplyr/audiobookshelf-app` separately, with fork carrying only `overrides`/epubjs?
2. **`overrides` policy:** Comfort level with fork-only `package.json` overrides vs minimizing diff for merges?
3. **EPUB/PDF threat model:** Are ebooks always from a **trusted** home server library? (Affects priority of `pdfjs-dist` work vs accepting risk.)
4. **Capacitor CLI 6 → 7:** Any Windows/Android Studio constraint against bumping dev CLI now?
5. **Axios strategy:** Prefer **override** only, or start shifting Capacitor builds to **`$nativeHttp` only** (larger diff, smaller runtime attack surface)?
6. **AGP upstream:** PR **8.9.2** bump to `advplyr/audiobookshelf-app` first, or fork-only until validated on Windows `installDebug`?

---

## 8. Planning PR checklist

- [x] Baseline `npm ci` / `npm audit` captured in this document
- [x] Dependency paths documented per deprecated package
- [x] AGP / `compileSdk 36` warning documented (§6)
- [ ] Implementation PR (separate) after owner approval
- [ ] `/review-bugbot` on implementation PR (or manual review noted)