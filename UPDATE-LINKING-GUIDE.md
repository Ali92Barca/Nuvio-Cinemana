# Update & linking guide — Nuvio Cinemana on official NuvioMobile

How to take a new official Nuvio release, merge it under our Cinemana /
Enhanced-feature layer, prove nothing silently unwired, and hand Ali a test
build that installs as an update over his current app. Written so any agent
(or Ali) can follow it without prior context.

Companion documents (in `integration/docs/`):

- `SEAM_CATEGORIES.md` — every mechanism that links our code into upstream,
  how each fails, and the rules for fixing one. **Read before resolving
  conflicts.**
- `PARITY_CHECKLIST.md` — feature-by-feature proof that Test 8 behaviour is
  reachable in the UI, with the seam host files per feature.
- `KNOWN_TEST_FAILURES.md` + `integration/scripts/known-test-failures.txt` —
  host-test baseline.
- `MOBILE_RELEASE.md`, `ARCHITECTURE.md`, `CINEMANA_FEATURE_PARITY.md`,
  `BINGERS_EXPERIMENT.md` — older; where they disagree with this guide
  (package id, pinned upstream, overlay-first workflow), this guide wins.

---

## 0. The one decision everything else follows from

**The `upstream/` working tree is the source of truth. The overlay script is
not.**

History, briefly: our features were first built on the Enhanced fork
(`yesnt10/NuvioMobile-Enhanced` / `AKRusso/NuvioMobile-Enhanced`) as an
overlay (`integration/mobile-overlay/` + `integration/scripts/apply-mobile-overlay.py`)
that patches a pristine checkout through ~577 anchor-based "seams".
On 2026-12-17 Ali decided: Enhanced is dropped, future upstream is the
official `NuvioMedia/NuvioMobile` only, and everything of ours is merged
onto it. Test 9 (official 1.1.0-beta.9) proved why the old method cannot
simply be re-run: the patcher silently skipped seams whose anchors no
longer matched the official tree, so code compiled but was unreachable in
the UI (Enhanced settings/add-on grouping, Downloads and Live TV on Home,
external-subtitle download, Gemini long-press translation, launcher icon,
tracker additions).

The restoration was therefore done **directly in the `upstream/` tree**:
official code edited in place, our files copied in, wiring fixed by hand
until parity was restored. That tree — not a pristine checkout plus the
patcher — is what compiles and passes.

### Verified state at time of writing (2026-12-17)

| Fact | Value |
|---|---|
| Official base | `NuvioMedia/NuvioMobile` commit `d800aa160` ("chore(store): publish 1.1.0-beta.9"), detached HEAD in `upstream/` |
| Our changes on top | 449 paths: 166 modified tracked files (+7,349 / −401 lines) and 283 untracked files (180 `androidMain`, 96 `commonMain`, 26 `iosMain`, 15 `commonTest`, 14 iOS asset files, 10 `androidHostTest`, 5 `androidApp`) |
| Compile | Clean: `:composeApp:compileFullDebugKotlinAndroid` |
| Host tests | `:composeApp:testAndroidHostTest` — 3,366 tests, 12 failures, all 12 in the documented baseline, **0 new failures** |
| Reachability | Orphans = 0 (103 overlay files checked, 24 test/allowlist exempt), shadow files = 11 (all branding PNGs, conscious) |
| Seam gate | **213 skipped** when the old patcher is run in `--diagnose` against the restored tree (215 in the earlier `check-linking-run3.log`; the count moves a little as restoration fixes land). This is expected — see §5. It does **not** mean 213 features are missing. |
| Next test build | Test 10: `versionName "1.1.0 Test 10"`, `versionCode 169`, label `Nuvio Cinemana Test 10`, package `com.nuvio.enhanced.debug` |
| Push status | **Local only. Nothing pushed.** Upload waits for Ali's problem-free trial and explicit go-ahead. |

If any number above no longer matches the tree in front of you, trust the
tree, re-run the gates in §7, and update this table in the same change.

---

## 1. Layers and where things live

```
D:\App Development\Nuvio-Official-Test9\
├── upstream\            ← git repo, official base + ALL our changes (source of truth)
│   ├── androidApp\      Android entry, package/signing/version seams
│   ├── composeApp\      shared UI/logic (commonMain/androidMain/iosMain + tests)
│   ├── iosApp\          iOS app, Version.xcconfig, assets
│   └── .github\workflows\  incl. official ios-test-build.yml (unsigned IPA)
├── integration\         ← NOT a git repo here; our tooling/docs/version inputs
│   ├── docs\            SEAM_CATEGORIES, PARITY_CHECKLIST, baselines, this guide
│   ├── scripts\         apply-mobile-overlay.py, check-linking.py, verify-test-build.ps1, …
│   ├── mobile-overlay\  127 files (104 .kt, 23 .png) — historical overlay source
│   ├── mobile-test-number.txt      (currently: 10)
│   └── mobile-version.properties   (versionCode=100, versionName=1.0.0)
├── ios-workflow-proposal\  copy of the iOS workflow, renamed for our fork (not active)
├── backups\             local backups — never delete without Ali's say-so
└── *.log, fix_*.py      restoration scratch — evidence, not source
```

The three logical layers inside `upstream/`:

1. **Official layer** — everything at commit `d800aa160`. Never edit it
   "in passing"; every change on top must be attributable to layer 2 or 3.
2. **Our feature layer** — the 283 added files (Cinemana/CEE providers,
   identity/progress unification, Friends, downloads/subtitle/Gemini/Live TV
   helpers, tracker additions, branding, tests). These are ours; official
   updates should almost never conflict here.
3. **Seam layer** — the 166 modified official files where our features hook
   into official navigation, settings, player, streams, downloads, home,
   details, search, trackers, resources and build config. **This is where
   official updates conflict, and where silent feature loss happens.**
   §4 lists the seam hosts by category; `PARITY_CHECKLIST.md` maps each
   feature to its hosts.

⚠ **Self-containment gap (fix before any push):** `upstream/androidApp/build.gradle.kts`
and `upstream/composeApp/build.gradle.kts` read
`../integration/mobile-test-number.txt` (sibling folder). A pushed clone of
`upstream/` alone builds without the test label/About version (the hardcoded
`versionName`/`versionCode` in `androidApp` still apply). Before pushing,
either vendor `integration/` into the repo (recommended: `integration/` at
repo root, paths updated) or move the version inputs into `upstream/`.
Do not push a repo that only builds on this PC's folder layout.

---

## 2. One-time consolidation: commit the restored tree (local only)

Do this once, before the next official update, so future updates are merges
instead of archaeology. **Local commits only — no push without Ali's
explicit go-ahead.**

1. Safety first: copy the whole `Nuvio-Official-Test9` folder (or at least
   `upstream/` + `integration/`) to `backups\` with a date suffix, and verify
   the copy. The tree currently exists only as uncommitted changes.
2. Create the branch off the official base — never commit onto detached HEAD
   or onto `main`/`cmp-rewrite`:
   ```powershell
   cd "D:\App Development\Nuvio-Official-Test9\upstream"
   git switch -c cinemana/official-1.1.0-beta.9   # name: cinemana/official-<base-version>
   ```
3. Check nothing secret or generated is staged: `local.properties`, keystores,
   `*.jks`, tokens, `build/`, `.gradle/` must stay out (`.gitignore` should
   already cover them — verify with `git status`, don't assume). PNGs **are**
   part of the change set (branding) and must be committed; a text-only
   snapshot route that drops binaries is not acceptable for this repo.
4. Commit in logical layers, not one 449-file blob, so a future conflict can
   be bisected to a feature. Suggested split (adjust to actual paths):
   1. `feat(cinemana): bundled Cinemana/CEE providers + identity/progress`
   2. `feat(home): Friends, MDBList, library pins, Downloads/LiveTV nav`
   3. `feat(downloads): external-subtitle download, badges, validation`
   4. `feat(player): Gemini translation, subtitle ordering, scene-skip, seek preview`
   5. `feat(livetv): external audio + Xtream arrangement`
   6. `feat(settings): Enhanced/Special grouping, tracker additions (Trakt device flow, Simkl PIN, AniList/MAL client id, Bingers)`
   7. `feat(i18n): Arabic strings, locale persistence, RTL fixes`
   8. `feat(branding): launcher icon, splash, wordmark, About`
   9. `build: test package/label/version wiring (com.nuvio.enhanced.debug)`
   10. `test: overlay/host tests + known-failure baseline`
   11. `docs: UPDATE-LINKING-GUIDE and parity/seam references`
   Each commit should compile if reasonably possible; if a split can't
   compile standalone, say so in the commit body rather than faking it.
5. Record the base in the branch: the first commit message or a
   `UPSTREAM_BASE` note must state `NuvioMedia/NuvioMobile d800aa160 (1.1.0-beta.9)`.
   Future updates diff against exactly this commit.
6. Remotes: `origin` currently points at official `NuvioMedia/NuvioMobile`
   (fetch + push). Before any push, point push at Ali's fork and keep
   official as fetch-only, e.g.:
   ```powershell
   git remote rename origin upstream-official
   git remote set-url --push upstream-official DISABLED
   git remote add origin https://github.com/Ali92Barca/<fork>.git   # only when Ali approves the upload route
   ```
   Until then, do not run `git push` at all.

---

## 3. Taking a new official update (the recurring procedure)

Goal: official `vNext` underneath, our layers intact, parity proven, test
build installable as an update. Budget most of the time for step 5–7
(conflicts + proof), not the merge itself.

### 3.1 Prepare

1. Confirm with Ali which official release/commit to take and that now is
   the time. Do not chase every upstream commit; take published releases
   (or a commit Ali names).
2. Make sure the current branch is fully committed and green (§7 gates).
   Never start an update on a dirty tree.
3. Back up the folder again (dated copy in `backups\`).
4. Fetch official and identify the exact target:
   ```powershell
   git fetch upstream-official --tags
   git log --oneline <current-base>..<target> | Measure-Object   # how big is this jump?
   git diff --stat <current-base>..<target> -- composeApp/src androidApp iosApp
   ```
   Read the official changelog/release notes and the diff of seam-host
   files (§4) **before** merging. Note renames/splits of host files —
   those are where features die quietly.

### 3.2 Merge (default) vs rebase

- **Merge is the default**: `git merge <target>` on the `cinemana/…` branch.
  History stays truthful, conflicts are resolved once, and the branch can be
  shared/tested mid-update. Rename the branch only at the next consolidation,
  not per merge.
- **Rebase only** when all of: branch never pushed/shared, official jump is
  small, and Ali agrees. Rebasing 11 layer commits onto a heavily refactored
  official tree replays the same conflicts repeatedly and can silently drop
  a seam fix. If in doubt, merge.
- Never `git merge -X theirs/ours` wholesale, and never accept "theirs" for
  a whole seam-host file to make conflicts go away — that deletes wiring
  while keeping our feature files, recreating the Test 9 failure exactly.

### 3.3 Resolve conflicts by seam category

Work host file by host file using `SEAM_CATEGORIES.md`. For each conflict ask:
*what did official change, what did we hook in, where does the hook live now?*

- Official refactored/renamed the host → move our hook to the successor
  code; update `PARITY_CHECKLIST.md` seam-host column in the same change.
- Official implemented the same feature natively (as happened with subtitle
  auto-sync — already in official, do not port TV's) → prefer official,
  remove our duplicate, and note the decision in §9 of this guide.
- Both changed the same lines → keep official's new behaviour **and** our
  insertion; if they truly conflict, stop and ask Ali with the two options.
- Resource files (`strings.xml` en/ar): keep both sides' entries, en/ar as a
  pair, no duplicate `name=`.
- Build config: our package/label/version/signing seams (§6) must survive
  verbatim unless Ali approves a change.
- Binary/branding PNGs: ours win (the 11 shadow files are a conscious
  choice); if official changed icon structure, re-apply artwork to the new
  structure rather than dropping it.

After resolving: `git diff <target>...HEAD --stat` should still show our
layer (~166 modified + our added files, evolving). A sudden shrink means
wiring was lost in the merge — investigate before building.

### 3.4 Re-prove, then build

Run §7 gates in order. Then walk `PARITY_CHECKLIST.md` rows touched by the
official diff (all rows if the jump was large) and tick with UI evidence
from the built app, not from code reading. Only then bump the test number
(§6) and build the APK for Ali.

### 3.5 Report

Tell Ali (WhatsApp, Iraqi Arabic, per his standing preference): official
version taken, conflicts found and how resolved, gate results (compile,
test count vs baseline, orphans), parity rows re-verified vs deferred, and
the exact APK (name, size, SHA-256) or the blocker. If work stops for any
reason, report immediately what stopped, why, what's done, what remains,
and what's needed to resume — and update the «شغل Nuvio موبايل» Space.

---

## 4. Seam files by category (where to look during an update)

Full mechanism detail: `integration/docs/SEAM_CATEGORIES.md` (14 categories:
exact-once anchor replace, guarded replace, already-applied special cases,
count-guarded multi-site surgery, regex repair/dedupe, index/slice surgery,
whole-file writes, overlay copy/shadow files, second-stage seams,
healing/migration seams, Trakt sub-script, resource seams, build-config
seams, test seams). In the restored tree these mechanisms are **history** —
the seams are now ordinary edited code — but the categories still describe
how each hook is shaped and how it breaks.

Seam hosts grouped by feature area (from `PARITY_CHECKLIST.md`; keep in sync):

| Area | Host files to inspect on every official update |
|---|---|
| Providers / add-ons | `AddonPlatform.android.kt`, `AddonPlatform.kt`, `AddonRepository.kt`, `SearchRepository.kt`, `SearchDiscoverContent.kt`, `CatalogData.kt`, `WatchProgressIdentity.kt`, `App.kt` |
| Home / nav / library | `App.kt` (nav items/count), `HomeScreen.kt`, `NavigationBar.kt`, `LibraryScreen.kt`, `LibraryDisplaySettings.kt`, `HomeCatalogSection.kt`, `SearchScreen.kt` |
| Details / episodes | `MetaDetailsScreen.kt`, `DetailSeriesContent.kt`, episode card components, `MetaScreenSettingsRepository.kt`, `PersonDetailScreen.kt` |
| Downloads | `DownloadsRepository.kt`, `DownloadsPlatformDownloader(.android).kt`, `DownloadsScreen.kt`, `DownloadsModels/Storage/Rows.kt`, `DownloadActionSheet.kt`, `App.kt` |
| Player / subtitles | `PlayerScreenRuntimeState/Effects/Ui/TrackActions.kt`, `PlayerControls.kt`, `PlayerControlActions.kt`, `SubtitleModal.kt`, `AudioTrackModal.kt`, `SubtitleRepository.kt`, `PlayerSettingsRepository/Storage(.android/.ios).kt`, gesture files |
| Live TV | `LiveTvScreen.kt`, `LiveTvRepository.kt`, `LiveTvModels.kt` (moved upstream once already — expect moves) |
| Streams | `StreamsScreen.kt`, `StreamsRepository.kt`, `StreamsTabletLayout.kt`, `ProviderFilterRow.kt`, `StreamParser.kt` |
| Settings / trackers | settings root/page files, `SettingsScreen.kt`, `SettingsModels.kt`, `SettingsDestinations.kt`, `IntegrationsSettingsPage.kt`, `SimklAuthRepository.kt`, `SimklSync*.kt`, `AnimeTrackingRepository.kt`, `TrackingProviderCards.kt`, `TrackingProviderBootstrap.kt`, Trakt device-flow seams |
| Identity / progress | `WatchProgressModels.kt`, `WatchProgressRules.kt`, `WatchingStateTest.kt` |
| Locale / RTL | `MainActivity.kt`, `ThemeSettingsStorage.android.kt`, `locale_config.xml`, `AndroidManifest.xml`, `PosterZoomActionOverlay.kt`, `values/strings.xml`, `values-ar/strings.xml` |
| Branding | `AndroidManifest.xml`, `values-v31/themes.xml`, splash/mipmap drawables, 11 shadow PNGs (`app_icon_*`, `app_logo_wordmark_*`), `SettingsRootPage.kt`, `AppIconRepository/Resources/Platform(.android/.ios).kt`, `iosApp` assets + `Info.plist` + `project.pbxproj` |
| Build config | `androidApp/build.gradle.kts`, `composeApp/build.gradle.kts`, `iosApp/Configuration/Version.xcconfig`, `integration/mobile-version.properties`, `integration/mobile-test-number.txt` |

Rule: **a skipped/lost seam in any host un-ticks its parity row.** Compiling
is not linking.

---

## 5. The apply script and strict mode — honest status

`integration/scripts/apply-mobile-overlay.py` (~360 KB, ~577 `replace()` call
sites over ~109 host paths, plus `apply-trakt-device-flow.py` as a sub-script)
was built to patch a pristine **Enhanced** checkout. Its contract is still
correct and worth keeping:

```powershell
python scripts/apply-mobile-overlay.py <upstream-root>             # strict (default)
python scripts/apply-mobile-overlay.py <upstream-root> --diagnose  # survey only
```

- **Strict**: every unapplied seam is printed (`SKIP …`), written to
  `skipped-seams.txt` (or `$NUVIO_SKIPPED_SEAMS_PATH`), summarised as
  `SKIPPED_TOTAL n`, exit 1. A tree with `SKIPPED_TOTAL > 0` must not be built.
- **`--diagnose`**: applies what it can, lists skips, exit 0. For surveying
  drift only.
- Exit 2 = bad arguments / missing root / missing overlay.
- Skip kinds: `SEAM count=0` (anchor gone), `SEAM count>1` (anchor not
  unique), `MISSING-FILE`, `READ-MISSING`, `WRITE-MISSING-DIR`,
  `RAISE line=<n>` (count guard), `SUBSCRIPT …` (Trakt). See
  `SEAM_CATEGORIES.md` for what each means and the fix.

**Why it reports 213 skipped on the restored tree:** its anchors describe
Enhanced-era code shapes and file locations. The restoration rewired those
features directly into official code, often in different files/shapes, so
the old anchors legitimately don't match. The features are present (parity
+ orphans=0 + tests prove it); the script's map is stale.

Therefore:

- ❌ Do **not** run the patcher against the restored `upstream/` tree to
  "fix" it, and do not gate a build on `SKIPPED_TOTAL 0` from this script.
  Running it strict will fail; running it diagnose on the real tree would
  also copy the overlay over restored files. Diagnose only on a scratch copy
  (`check-linking.py` already does this safely).
- ❌ Do **not** delete features/seams to make the count drop.
- ✅ Do use `--diagnose` on a scratch copy as a drift survey, and use the
  skip list grouped by host file as a checklist of "places where our wiring
  differs from the old map" during an official update.
- 🔀 Decision gate for the future (Ali's call, not an agent's): either
  (a) stay with the merge-based method in §3 and retire the patcher to
  historical reference, or (b) invest in rewriting its anchors against
  official code to return to a pristine+overlay model. Until Ali chooses
  (b) explicitly, (a) is the method. If (b) is chosen, the bar is:
  pristine official + patcher (strict, `SKIPPED_TOTAL 0`) reproduces the
  restored tree, idempotently, with orphans=0 — proven by `check-linking.py`
  fully green before it gates anything.

Also stale, do not use as-is: `integration/scripts/local-mobile.py` still
pins the Enhanced repo/revision and the old package
`com.ali92barca.nuvio.cinemana.debug`. Update it (official repo, current
package, §7 commands) before anyone runs it.

---

## 6. Package, signing, version, data & trackers — non-negotiables

Ali's installed app must update in place. Breaking any of these loses his
data/logins or forces a reinstall — treat as release-blocking:

- **Package (test builds):** `com.nuvio.enhanced.debug`
  (`androidApp/build.gradle.kts` debug variant). Release identity
  `com.nuvio.app` is official's. The planned rename to
  `com.ali92barca.nuvio` / `.debug` is **postponed** until a data-migration
  plan exists — do not rename in an update merge.
- **Signing:** test APKs must be signed with the **same certificate** as the
  build Ali already has (verified identical Test 8 → Test 9). If you cannot
  verify the certificate matches the previous APK, **stop before sending**.
  Never generate a fresh keystore to "fix" a signing problem. Release
  signing secrets (`MOBILE_KEYSTORE_BASE64` etc., see `MOBILE_RELEASE.md`)
  live only in GitHub Actions secrets / offline backup — never in the repo,
  chat, or logs.
- **Version (all four places must agree):**
  1. `integration/mobile-test-number.txt` — N (currently 10)
  2. `integration/mobile-version.properties` — base `versionName=1.0.0`, `versionCode=100`
  3. `upstream/iosApp/Configuration/Version.xcconfig` — `MARKETING_VERSION=1.0.0`, `CURRENT_PROJECT_VERSION=100`
  4. `upstream/androidApp/build.gradle.kts` — hardcoded debug
     `versionName "1.1.0 Test 10"`, `versionCode 169` (= 159 + 10).
     ⚠ This one is manual; forgetting it ships a stale version. Prefer
     deriving it from the test-number file like the label does, in a
     deliberate change with Ali's OK.
  Derived values: label `Nuvio Cinemana Test N`, `versionName "<base> Test N"`,
  `versionCode <base> + N`, Settings About footer from `AppVersionConfig`.
  `versionCode` must always increase vs the build Ali has installed.
- **Data/trackers:** same package + same certificate = Android keeps app
  data, settings, add-ons, progress, subtitle settings and tracker logins
  (Trakt, Simkl, MyAnimeList/AniList, Bingers). Never tell Ali to uninstall
  to fix an update problem without an export/backup first. Database/schema
  or storage-key changes in an official update must be checked for migration
  safety before shipping.
- **Updater:** the in-app updater must not point Ali at official/Enhanced
  releases that would overwrite this build with a different package/signing.
  Check the updater-repo seam in `composeApp/build.gradle.kts` on every merge.

Verify every APK before sending (§7 step 5), including certificate
fingerprint comparison against the previous APK:
```powershell
& "$env:LOCALAPPDATA\Android\Sdk\build-tools\36.0.0\apksigner.bat" verify --print-certs <apk>
```

---

## 7. Build & verify commands (Windows, local)

Run from `D:\App Development\Nuvio-Official-Test9\upstream` unless noted.
JDK 17 + Android SDK required. iOS targets warn/disable on Windows — expected.

```powershell
# 1. Linking gates (scratch copy; real tree untouched)
cd "D:\App Development\Nuvio-Official-Test9\integration"
python scripts/check-linking.py
#    Expected today: IDEMPOTENCE pass, REACHABILITY orphans=0 pass,
#    SHADOW listed (11), SEAM GATE fail with ~213 skipped (see §5).
#    Any NEW orphan or shadow = stop and fix. Add --test-log <log> after step 3.

# 2. Compile (must be clean)
cd ..\upstream
.\gradlew.bat :composeApp:compileFullDebugKotlinAndroid -Pnuvio.android.distribution=full --console=plain

# 3. Host tests (compare against baseline: 3,366 tests / 12 known failures)
.\gradlew.bat :composeApp:testAndroidHostTest -Pnuvio.android.distribution=full --console=plain *> ..\hosttest.log
cd ..\integration
python scripts/check-linking.py --test-log ..\hosttest.log   # new failures must be 0

# 4. Build the test APK
cd ..\upstream
.\gradlew.bat :androidApp:assembleFullDebug -Pnuvio.android.distribution=full --console=plain
#    APK under androidApp\build\outputs\apk\… — record exact path, size, SHA-256:
Get-FileHash <apk> -Algorithm SHA256

# 5. Verify identity before sending (package/label/versionName/versionCode)
cd ..\integration
powershell -ExecutionPolicy Bypass -File scripts\verify-test-build.ps1 -ApkPath <apk>
#    Must print RESULT: PASS. Then apksigner cert check (§6).
```

Gate summary — all must hold before an APK goes to Ali:

1. Compile clean.
2. Host tests: no failures beyond `known-test-failures.txt` baseline; a
   baseline test that starts passing is removed from the baseline in the
   same change (both `.md` and `.txt`, citing the run).
3. `check-linking.py`: orphans = 0, idempotent, shadows conscious; seam
   gate understood per §5 (not silently ignored — state the number).
4. `PARITY_CHECKLIST.md` rows ticked with UI evidence or explicitly
   deferred by Ali. ⚠ rows (Test 9 trial misses) get checked first.
5. `verify-test-build.ps1` PASS + signing certificate matches previous APK.
6. Delivery route verified for file size (Drive link for ~200–280 MB APKs;
   WhatsApp attachment failed at this size before). Confirm Ali can
   download/install; don't announce "sent" until the route works.

---

## 8. iOS route (GitHub, unsigned IPA)

iOS cannot be built on Ali's Windows PC; it builds on GitHub Actions and
Ali signs the IPA himself on install. Deferred until the Android side is
approved — do not start iOS work or push for iOS without Ali's go-ahead.

- Official already ships `.github/workflows/ios-test-build.yml`
  ("Build Test IPA", manual `workflow_dispatch`, Debug/Release choice,
  `xcode-27` runner, unsigned full IPA artifact, 7-day retention).
  `ios-workflow-proposal/` holds our renamed copy
  (`ios-cinemana-test-build.yml`) — same steps, Cinemana naming/summary.
  When the fork is pushed, use **one** of them, not both.
- Flow once pushed: Actions → run workflow on the `cinemana/…` branch →
  download `nuvio-cinemana-test-ipa-<configuration>-<sha>` artifact →
  send Ali the IPA + SHA-256 → Ali signs/installs.
- `RELEASE_PROPERTIES_BASE64` secret (`NUVIO_LOCAL_PROPERTIES_BASE64`)
  optionally supplies runtime properties; the workflow strips `sdk.dir`
  and release-keystore lines. No signing secrets are needed for the
  unsigned IPA, and none must be added for it.
- Before first iOS build: confirm bundle id, `Version.xcconfig` values
  (§6), app icon assets (14 untracked asset files are part of our layer),
  and that `iosMain` actuals for our features (Gemini, downloads, Live TV
  audio, scene-skip, poster settings) compile — they are in the tree but
  only a macOS build proves them.
- One release should eventually offer both APK and unsigned IPA; Android
  test builds stay local until Ali approves uploading.

---

## 9. Exclusions & standing decisions (do not silently reverse)

| Item | Decision |
|---|---|
| Enhanced fork (`yesnt10/…`, `AKRusso/…`) | Dropped as upstream (2026-12-17). Official `NuvioMedia/NuvioMobile` only. Old pins in `integration/README.md` / `local-mobile.py` are stale. |
| CloudStream | **Separate decision, not included.** No CloudStream provider/extension layer in this tree; adding it needs Ali's explicit decision and its own parity rows. Do not pull it in during an official update. |
| Android TV | Separate project (`NuvioTV`), deferred for mobile. Mobile changes don't extend TV navigation; TV subtitle-sync etc. are not ported here. |
| Subtitle auto-sync | Already native in official — use official's, don't port TV's implementation. |
| Package rename (`com.ali92barca.nuvio[.debug]`) | Postponed until data-migration plan; test package stays `com.nuvio.enhanced.debug`. |
| Bingers | Optional, off by default, completion-only sync; live free-account access unverified. Must not block core Cinemana parity. Never handle Ali's magic link/cookies/passwords. |
| Overlay patcher as build method | Retired pending Ali's decision (§5). Merge-based updates are the method. |
| Upload/push | Local only until Ali trials a problem-free build and approves the upload route (binaries included). |
| Paid routes | No paid API/Codex resubscription steering; builds stay local/free. |
| Dropping features | Nothing dropped silently: present transfers-directly / needs-adaptation / doesn't-transfer with effort and risk, Ali decides. |

---

## 10. Troubleshooting

| Symptom | Likely cause | Do this |
|---|---|---|
| Feature compiled but missing in UI | Seam lost in merge / host moved | Check parity row's seam hosts; diff vs previous base; re-wire, don't just re-add files |
| `check-linking.py` orphans > 0 | New/renamed overlay file nothing references | Add the seam/reference or remove the file; allowlist only with a written reason |
| Seam gate ~213 skipped | Expected on restored tree (§5) | State it, rely on orphans/parity/tests; don't run patcher on real tree |
| Seam gate count jumps after update | Official moved hosts | Group skips by host file = worklist; fix earliest in each chain first |
| Host tests: new failure | Regression or official behaviour change | Fix it, or baseline it only with reason+date+log and Ali informed |
| Baseline failure now passes | Restoration/update fixed it | Remove from `KNOWN_TEST_FAILURES.md` + `known-test-failures.txt` same change |
| APK won't install over Ali's app | Package or certificate mismatch | Stop. Compare `verify-test-build.ps1` + `apksigner` vs previous APK; never suggest uninstall first |
| Label/version stale ("Test 9" on Test 10) | One of the four version places (§6) not bumped | Fix all four, rebuild, re-verify; check hardcoded `androidApp` values |
| Arabic reverts to English after player | Locale seam regression | Check `MainActivity.kt`, locale storage, `locale_config.xml`, manifest service; parity row must re-pass on device |
| Merge conflicts in `strings.xml` | Both sides appended | Keep all entries, en/ar paired, no duplicate names |
| Gradle reads missing `../integration/…` | Repo cloned without sibling folder | §1 self-containment gap — vendor `integration/` or restore layout |
| iOS workflow fails on secrets/properties | `NUVIO_LOCAL_PROPERTIES_BASE64` unset/malformed | It's optional; unset it or fix format; never paste secret values in chat/logs |
| Build succeeds, Ali can't download | Attachment size limit | Use Drive link; confirm receipt before calling it delivered |

---

## 11. Definition of done for an update

- [ ] Official target commit recorded; branch merged (not rebased without agreement)
- [ ] Conflicts resolved per §3.3; no wholesale theirs/ours on seam hosts
- [ ] Compile clean; host tests at/better than baseline, 0 new failures
- [ ] `check-linking.py`: orphans 0, idempotent, shadows conscious, seam count stated
- [ ] Parity checklist ticked with UI evidence (⚠ rows first) or deferred by Ali
- [ ] Test number/version bumped in all four places; `verify-test-build.ps1` PASS
- [ ] Signing certificate matches Ali's installed build; package unchanged
- [ ] APK path/size/SHA-256 recorded; delivery route confirmed working
- [ ] Ali informed on WhatsApp (Iraqi Arabic) + «شغل Nuvio موبايل» Space updated
- [ ] This guide's §0 table updated if base/counts changed; nothing pushed without go-ahead

*Last updated: 2026-12-17 — restoration on official 1.1.0-beta.9 verified
(compile clean, 3,366 tests / 12 baseline failures, orphans 0, seam gate
213 skipped by design of the retired overlay map).*

---

## 12. Test 11 fixes (2026-12-17, on official 1.1.0-beta.9 tree)

Seams touched (all upstream-only hosts; reapply after any official update):

1. **Cinemana/CEE scene skip (المقص)** — `PlayerScreenRuntimeEffects.kt`:
   two `LaunchedEffect`s (resolve `providerSceneTimings(...)` mapping addon
   IDs `org.nuvio.cinemana.builtin -> Cinemana`, `org.nuvio.cee -> Cee`;
   auto-seek via `nextSeek` while playing, not LiveTV/scrubbing) +
   `PlayerControls.kt`: render the `ContentCut` header button when
   `onProviderCutsClick != null` (params/imports existed, button was missing).
2. **Friends activity duplicated on Home** — `HomeScreen.kt`: removed the
   unconditional `home_trakt_friends` item; only the single guarded item remains.
3. **Profile-switch hang** — `MainAppContent.kt`: defer
   `preload + selectProfile + pullAllForProfile` into `coroutineScope.launch`
   after a 50 ms delay so the loading state renders before the heavy
   synchronous repository reload (was inline on the main thread).
4. **Startup opened Downloads** — `MainAppContent.kt`: root `selectedTab`
   uses `remember`, not `rememberSaveable`, so cold start opens Home.
5. **Profile pictures disappeared** — `ProfileModels.kt`:
   `mergeProfilePictures(remote, local)` + legacy `background_url` field with
   `withLegacyBackground()`; `ProfileRepository.pullProfiles()` merges local
   avatar/background over remote nulls, stored payload migrates legacy field.
   Regression: `ProfilePictureMergeTest` (commonTest).
6. **Settings duplicated** — `SettingsRootPage.kt`: `MobileSpecialSettings`
   removed from the main settings root; it lives only in Nuvio Enhanced.
7. **Arabic reverts after player exit** — pristine official has NO
   `attachBaseContext`/`onConfigurationChanged` forcing; it relies only on
   `AppCompatDelegate.setApplicationLocales` + `locale_config.xml` (ar/he
   included) with orientation in `configChanges`. That alone leaves Compose
   string resources resolving in the device locale after the handled
   orientation change. `MainActivity` therefore also: wraps base context,
   forces the stored language into handled configurations, bumps
   `languageVersion` in `onConfigurationChanged`, and re-provides a fresh
   forced-language `LocalConfiguration` + `LocalLayoutDirection` (RTL for
   Arabic) so Compose re-resolves strings without resetting app state.
   Player controls keep their own physical-LTR provider. Device re-test
   required; do not claim fixed from host tests alone.

Version: `integration/mobile-test-number.txt` = 11; `androidApp/build.gradle.kts`
debug output now derives `versionName = "$releaseAppVersionName Test $debugTestNumber"`
and `versionCode = releaseAppVersionCode + debugTestNumber` (159+11=170,
`1.1.0 Test 11`) instead of hardcoded Test 10/169. Package
`com.nuvio.enhanced.debug` and signing unchanged.

*Test 11: focused host tests (Profile/SceneSkip/Language/Locale) 63 tests,
0 failures. Full-suite baseline remains 3,366 tests / 12 documented failures
unless rerun.*
## Test 12 (2026-12-17) — why Test 11 fixes failed on device, root causes

1. **Scene cuts button (المقص) invisible**: Test 11 wired it only into the
   legacy player header (`PlayerHeader`, `useLegacyLayout`). The default
   official layout uses `PlayerToolbar` (and `FoldControls` when folded),
   which never received the button. Test 12 adds it to both, and visibility
   is `providerCutsVisible(...)` in `ProviderSceneTimings.kt`: bundled
   manifest id OR provider name Cinemana/Cee (resume/download paths lose the
   addon id) OR timings/payload present; never Live TV. Regression:
   `Test12RegressionTest`.
2. **Startup opened Downloads**: two paths. (a) `rememberNavBackStack`
   restores the saved back stack after process death, so a Downloads page
   left open returned first despite `selectedTab=Home`; cold start now
   resets a restored Downloads/DownloadShow route to `TabsRoute`.
   (b) The offline-launch effect auto-navigated to Downloads on
   `ServersUnreachable`; now only true `NoInternet` does that.
3. **Arabic reverted to English after player**: Test 11 provided only
   `LocalConfiguration`. Official CMP locale pattern also needs a
   `LocalContext` wrapper whose resources carry the forced language, plus
   `Locale.setDefault`. Test 12 does all three, re-forces in `onResume`
   (covers no-config-change paths), falls back to the framework/AppCompat
   per-app locale when nothing is stored in-app, and no longer applies
   "device" (wiping system per-app language) when no stored choice exists.
4. **Profile photos missing + servers unreachable**: the official-base tree
   had EMPTY Supabase runtime config (`SupabaseConfig.URL`/`ANON_KEY` len 0)
   because `NUVIO_SUPABASE_URL`/`NUVIO_SUPABASE_ANON_KEY` were missing from
   `upstream/local.properties` (Enhanced tree had hardcoded public fallbacks
   in build.gradle). Empty backend broke avatar catalog/profile sync and
   made servers look unreachable (feeding bug 2b). Fix: values copied from
   the old tree's public fallbacks into `upstream/local.properties`
   (local only, never commit/push local.properties). **Build gotcha:**
   Gradle configuration cache reuses old runtime-config values; after
   changing local.properties build with `--no-configuration-cache` and
   verify generated `SupabaseConfig.kt` lengths are non-zero. Also quote
   the distribution property in PowerShell: `"-Pnuvio.android.distribution=full"`.

Test 12: versionCode 171, `1.1.0 Test 12`, same package/signing as Test 11.
Focused tests passed (Test12Regression, ProviderSceneSkip,
ProfilePictureMerge, SelectedAppLanguage). Device trial pending.

## Test 13 (2026-12-18) - scissors press feedback, friends-list return, Arabic verdict

1. **Arabic reverts to English after player - exists in clean official,
   left as-is per Ali.** Evidence vs pristine official HEAD (d800aa16):
   official MainActivity has no attachBaseContext/onConfigurationChanged/
   onResume locale forcing; it relies only on
   AppCompatDelegate.setApplicationLocales + locale_config.xml (ar present)
   while MainActivity configChanges includes orientation, so the handled
   orientation change returning from the landscape player carries the
   device locale into Compose resources. Our overlay only adds forcing on
   top (Test 11/12); it did not introduce the bug. Ali: if the problem
   exists in official Nuvio, leave it.
2. **Scissors button appeared but seemed unpressable**: the toggle was
   silent - only a subtle icon tint change, and the surface tap could
   hide controls, so a press visibly did nothing. Test 13: selected state
   is a filled accent circle in toolbar/fold/legacy header, press keeps
   controls visible, toasts Scene skipping on/off, and enabling while
   inside a cut range seeks past it immediately (even paused).
3. **Friends lists returned to Home**: (a) long-press - the Test 7
   hide-dialog/restore-on-dismiss wiring existed in HomeTraktFriends but
   onFriendListPosterLongClick was never passed from MainAppContent, and
   PosterActionTarget had no onDismissed; both wired now (Home + Friends
   page via AppTabActions). (b) tap -> details -> back - selected friend
   and dialog state were plain remember and cleared on select. Now slug/
   name/avatar, open flag, showPeople/page, and dialog section/list/media/
   page are rememberSaveable (Nav3 saveable-state holder), select keeps
   the slug, and re-entry reopens the same list with scroll state.
   Explicit dialog dismiss clears the slug so it does not reopen.

Test 13: versionCode 172, `1.1.0 Test 13`, same package/signing as
Test 12, 283,042,035 bytes, SHA-256
bcda8b3c66e9ee698fb7a16a211212a058b3c549d1e36085d3752e19639375a1.
Focused tests passed (Test12Regression, ProviderSceneSkip,
ProfilePictureMerge, SelectedAppLanguage). Device trial pending:
scissors press/toast/skip, friends list tap-back and long-press-cancel
returning to same list/scroll. Profile photos and Home startup were
confirmed fixed by Ali in Test 12.

## Test 14 (2026-12-18) - Arabic decisive fix + profile self-switch

1. **Arabic still reverted to English after player (Test 13)** despite
   Test 11/12 forcing. Root gaps found: (a) if Arabic came from system
   per-app language / AppCompat / legacy profile-scoped key with nothing
   stored under the plain key, `ThemeSettingsRepository.loadFromDisk`
   applied "device", actively clearing the per-app locale; (b) an adopted
   framework locale was never persisted, so the handled orientation
   change leaving the landscape player wiped it and the next read found
   nothing. Fix: `adoptedLanguageTag(stored, framework, legacy)` decision
   (explicit in-app "device" still forces nothing), framework tag read
   from AppCompat + API 33 LocaleManager, adopted tag persisted with
   commit() immediately, language save uses commit(), loadFromDisk never
   applies "device" when nothing is stored, MainActivity uses the
   effective tag and keys App() by selected language only (not by
   config-change version, which would remount the player on rotation).
   Decisive guard: returning to portrait with an incoming configuration
   in a different language than the selected app language recreates the
   activity once so attachBaseContext wraps it in the selected language;
   nav back stack and gate screen are saveable and restore (tab resets
   to Home underneath). configChanges kept, so entering landscape /
   playback rotation does not recreate.
2. **Profile sometimes switched by itself**: sync/startup refresh fell
   back to the first profile whenever the selected profile was absent
   from a refresh (partial/transient server list), startup restore
   could overwrite an in-process selection, and the stored payload was
   saved with apply() (lost on process death). Fix:
   `resolveActiveProfile` keeps the selected index and its stale copy
   across pull/apply/startup refreshes, falling back only when the
   selected profile is genuinely gone with no stale copy (deleted) or
   there was no prior selection; applyStoredPayload preserves an
   in-memory selection; ProfileStorage saves with commit().

Test 14: versionCode 173, `1.1.0 Test 14`, same package/signing as
Test 13, 283,043,307 bytes, SHA-256
0e85d6c96b617c0abea808ea5eefb3f5d42e1d5cab3219bab27023411bfde21f.
Focused tests passed (SelectedAppLanguage incl. adoption,
ProfileSelectionRouting incl. sync-never-switches, ProfilePictureMerge,
ProviderSceneSkip, Test12Regression). Device trial pending: Arabic
after exiting video (expect a brief recreate on return to portrait),
profile stays on Ali's selected profile across sync/restart.

## Release candidate 1.1.0 (2026-12-18)
- Package `com.ali92barca.nuvio` (TV-style without tv/debug/Test), label `Nuvio Cinemana`, versionName `1.0.0`, versionCode 100 (xcconfig CURRENT_PROJECT_VERSION; bump both xcconfig values per release).
- Signed with the SAME certificate as all test builds (debug keystore, SHA-256 6ba68794...e19eda). Do NOT switch to a new release keystore or auto-update breaks. Back up `C:\Users\Ali\.android\debug.keystore` securely; losing it ends the update path.
- Release installs as a SEPARATE app from `com.nuvio.enhanced.debug`; test data/trackers do not carry automatically. Tracker/Supabase/TMDB config values are the same as test builds; redirect scheme `nuvioenhanced://auth/...` unchanged in manifest.
- Build: `:androidApp:assembleFullRelease -Pnuvio.android.distribution=full` (minify+shrink on, per-ABI APKs, no universal). Sentry mapping upload task fails on the space in `D:\App Development` path after APKs are packaged; disable/fix before CI.
- Updater: existing in-app updater repointed to public releases-only repo `Ali92Barca/Nuvio-Cinemana-Releases` (single constant `AppUpdaterRepository.RELEASES_REPO`). Auto-check on launch throttled 6h, manual Check for updates + GitHub Releases link in About, changelog dialog, download progress, package+signing verification before install prompt. Publish tags like `v1.0.0` with per-ABI APK assets named with ABI (arm64-v8a etc.) so asset selection works.
- Do not publish until iPhone IPA is ready; Android + iOS release together.

## AniList/MyAnimeList OAuth root cause + fix (2026-12-18, after 1.1.1)

Ali's 1.1.1 screenshot: AniList not connected, MyAnimeList "auth session
expired", linking still impossible. Deep diagnosis found THREE stacked bugs;
the earlier state/TTL fix could not work because of bug 1:

1. **ROOT CAUSE: `AnimeTrackingAuthStorage.initialize()` was never called.**
   The official-base port dropped the call the old Enhanced tree had in
   `MainActivity` (old tree line 154); every other tracker storage is
   initialized, this one was not. `preferences` stayed null, so saving the
   OAuth `state`/PKCE verifier/token/metadata silently no-oped and loading
   returned null. The MAL callback therefore always hit "expected state
   blank" -> session-expired message, exactly as screenshotted; AniList
   failed the same way. Client IDs ARE present in `upstream/local.properties`
   (AniList len 5, MAL len 32; values never recorded) and no redirect
   overrides are set, so the generated defaults were in use.
   Fix: initialize in `NuvioApplication.onCreate()` (runs before
   MainActivity's connect tap and before LinkActivity's callback, including
   process-death restarts). Never remove; `check-linking.py` now has an
   ANIME OAUTH WIRING gate that fails if this or the items below regress.
2. **Callback scheme collision between installs.** Release
   (`com.ali92barca.nuvio`) and test (`com.nuvio.enhanced.debug`) both
   claimed `nuvioenhanced://auth/anilist|mal`, so Android's chooser/default
   could deliver the browser callback to the install that did NOT start the
   flow (its state does not match -> expired/invalid there, pending forever
   in the other). Fix: per-install scheme via `animeAuthScheme` manifest
   placeholder (`androidApp/build.gradle.kts`: default/release
   `nuviocinemana`, debug `nuvioenhanced`) + `AnimeTrackingAuthStorage.authScheme()`
   (Android: by package name; iOS: `nuviocinemana`, also added to
   `iosApp` Info.plist) and `AnimeTrackingRepository.redirectUri()` swaps
   only our known schemes, leaving a custom configured redirect untouched.
   Trakt/Simkl `nuvioenhanced` manifest entries are unchanged legacy.
3. **MAL token exchange omitted `redirect_uri`.** MAL docs: if
   `redirect_uri` was sent in the authorize request, the token request must
   repeat it identically. `exchangeMalCode(code, verifier, redirectUri)`
   now sends it. MAL PKCE is plain-only (challenge == verifier, 43-128
   chars; ours is 96) and state is echoed - both were already correct.
   AniList implicit grant (`response_type=token`, token+state in fragment)
   parsing was already correct. iOS pending state/verifier are now also
   un-profile-scoped like Android.

**Ali action required in developer settings (once, before testing the next
build):** the registered redirect URIs must match the release scheme
exactly, or the providers reject the authorize request:
- AniList (anilist.co/settings/developer -> his client -> Redirect URL):
  set it to exactly `nuviocinemana://auth/anilist`. AniList allows ONE
  redirect URL per client, so after this change AniList linking from the
  old test app (nuvioenhanced scheme) will no longer work - that is
  expected; the release app is the product. (A second AniList client would
  be needed to keep both, not worth it.)
- MyAnimeList (myanimelist.net/apiconfig -> his app -> App Redirect URL):
  ADD `nuviocinemana://auth/mal` and KEEP `nuvioenhanced://auth/mal`
  (MAL allows several registered redirect URIs; `redirect_uri` is already
  sent explicitly in authorize + token exchange, as required then).

No build was run for this fix (per instruction); next build must verify:
release AniList+MAL link with the test app still installed (callback must
open the release app directly, no chooser), tokens survive app restart,
and `check-linking.py` ANIME OAUTH WIRING gate passes. Backups of every
edited file: `backups/before-anime-oauth-fix-20261218/`.


## Nav-state reset on return (2026-12-18, release 1.1.1 trial)

Ali: leaving the app (gesture / another app, not closing) and returning
reset everything to Home. Root causes, all in our layer:

1. **Test 12 conflated process-death restore with cold start.**
   `selectedTab` was plain `remember` (upstream had `rememberSaveable`)
   and a `remember {}` block cleared a restored Downloads/DownloadShow
   route on *every* activity recreation. Fix: `selectedTab` is
   `rememberSaveable` again and the route-clearing block is gone.
   `rememberSaveable`/`rememberNavBackStack` are exactly the
   distinction Ali wants: true cold start (task removed, no saved
   state) opens Home/TabsRoute; recreation and process-death restore
   land on the tab/route he left, Downloads included. Do not
   reintroduce a startup route/tab reset.
2. **LiveTvRoute/TraktFriendsRoute were not registered** in
   `navigationSavedStateConfiguration`, so saving a back stack
   containing them could fail and lose the restore. Registered now;
   `NavStateRestoreTest` guards the restorable routes.
3. **RootTabHost visited tabs were plain `remember`** - after restore
   only the selected pane re-composed. Visited tab names are
   saveable now, so every visited pane's saved scroll/search state
   (query and lazy-list states are already saveable) comes back.
4. **Test 14 locale recreate fired on any portrait handled config
   change** with a device-locale configuration, not only leaving the
   landscape player. Narrowed via `shouldRecreateForLocaleMismatch`:
   landscape -> portrait only. Arabic-after-player behavior is
   unchanged; portrait-to-portrait returns never recreate.
5. **`applySelectedLanguageToConfiguration` always returned true**,
   so `onResume` bumped `languageVersion` (new LocalContext/
   LocalConfiguration identity) on every return. It now returns
   false when the forced language+direction are already applied
   (`isLanguageAlreadyApplied`); an actual wipe still re-applies.
6. **AppGate auth transients re-entered the profile gate from Main**
   on resume/process-death restore (Loading, or Unauthenticated with
   cached profiles), and `selectProfile` resets Home/Search
   repositories. Those branches now no-op while gate is Main; a real
   sign-out (no cached access) still goes to Auth.
7. **Manifest `configChanges`** gained
   `uiMode|fontScale|density|keyboardHidden|navigation` on
   MainActivity + all launcher aliases, so those changes while
   backgrounded no longer recreate the activity. Locale/layout
   direction deliberately NOT added: AppCompat per-app language
   changes keep their recreate path.

Player note: `PlayerRoute`/`StreamRoute` carry only a launchId into
in-memory stores, so after process death inside the player the
destination pops to the detail page underneath (resume position is
in watch progress) instead of Home. Background return without
process death keeps the player as-is. Persisting the launch payload
(source URL/headers) to disk was deliberately not done.

Regression tests: `NavStateRestoreTest` (commonTest),
`NavStateRestoreAndroidTest` (androidHostTest). No build for this
fix yet - more trial notes may follow; version files untouched.

## Friends activity exact episode + section flicker (2026-12-18, release trial)

Ali's notes: (1) tapping a Friends-activity episode opened the general show
page instead of that exact episode; (2) the Friends section disappeared
after tap + back, then reappeared.

Root causes: (1) both card layouts (Home shelf, Friends page grid) called
`onPosterClick(friend.preview)` - the card's season/episode never left
`HomeTraktFriends.kt`, so `openPreview` built a plain `DetailRoute`.
(2) Activity lived in `produceState(emptyList(), profileId, connected)`
with `value = emptyList()` first; Nav3 disposes the Home/Friends entry
while details is on top, so on back the section rendered as nothing,
re-ran the whole multi-friend Trakt load, then popped back in.

Fix (no version/nav-state/tracker-OAuth files touched):

- `friendActivityEpisodeFocus(friend)` builds a `DetailEpisodeFocus`
  (`parentId:season:episode`, season 0 specials included) for series cards
  with a usable season/episode; movies and incomplete cards return null
  and open exactly as before. Card taps pass
  `preview.copy(episodeFocus = ...)`; long-press and the lists dialog keep
  the plain preview.
- `MetaPreview.episodeFocus` (default null everywhere else) is turned into
  `DetailRoute.episodeFocus` by `openPreview` in `CatalogDestination.kt`;
  identity resolution (`openMeta` copy) preserves it, and the
  already-showing guard only suppresses a duplicate when the focus also
  matches. Details then selects that season and scrolls to the episode
  (existing Next Up focus machinery, matches by videoId or S/E numbers).
- `MetaDetailsScreen`: when an episode is focused, the primary Play button
  (label, click, long-press manual play, preferred episode) and background
  source prefetch target that episode - with its own resume position -
  not the viewer's next-up episode. Tapping the focused episode card
  already opened its sources via `onEpisodePlayClick`.
- `FriendActivityCache` (process-lifetime, per profile, 5-minute
  freshness): Home/Friends render cached rows instantly on return; a stale
  entry refreshes in the background without clearing the section, and an
  empty/failed refresh never wipes rows already showing (the loader cannot
  tell "no activity" from a network failure). First load on the Friends
  page shows a spinner instead of a false "no activity". The Friends-page
  people list uses the same cache. Disconnect still hides the section;
  reconnect shows cached rows immediately.
- Gates/tests: `check-linking.py` FRIENDS ACTIVITY WIRING gate;
  `FriendActivityCardTest` (focus building, movie/incomplete null, cache
  freshness/profile isolation) and `OpenPreviewNavigationTest` (focus route
  pushed, different episode is not a duplicate). Backups:
  `backups/before-friends-episode-fix-20261218/`. No build for this fix;
  device check still needed: episode tap lands on S/E with Play/sources for
  it, movie tap unchanged, section present immediately on back.

## Live TV playback + tabs + Continue Watching exclusion (2026-12-18, release-trial notes)

Root cause of "channels show but tapping plays nothing": the restoration
dropped the old `openLiveTvChannel` wiring — both hosts (`MainAppContent`
`LiveTvRoute` entry and `AppShellComponents` LiveTv tab) instantiate
`LiveTvScreen` without `onChannelClick`, whose default was `{}`. Fix is
self-contained in `LiveTvScreen` (nav-host files untouched): the callback is
now nullable and, when absent, the screen plays the channel itself in a
full-screen `PlayerScreen` overlay (`contentType`/`parentMetaType`/
`providerAddonId = "live-tv"`, `videoId`/`parentMetaId` = channel id).
`playChannel` catches preparation failures and toasts instead of swallowing
them. `LiveTvRepository.prepareForPlayback` rebuilds Xtream stream URLs
from the *current* account (favorites/recent rows may carry an old
server/password), restores the VLC User-Agent header, and sets `streamType`
(`.ts` → `mpegts`, `.m3u8` → `hls`); Xtream channels now carry `streamType`
from creation.

Continue Watching: Live TV is excluded at every layer — player
flush/persist/seek-sync return early for `isLiveTv` (no progress row, no
scrobble, no add-on events); `WatchProgressRepository.upsert` and
`applyExternalProgress` reject live sessions/entries;
`isLiveTvProgressEntry` also matches `providerAddonId`, `xtream-`/
`live-tv:`/`stalker-` ids and Xtream `/live/...` stream URLs;
`WatchProgressCodec` decode/encode drops stored live rows (existing entries
clean themselves on load); `ContinueWatchingEnrichmentCache` filters live
cached rows on save and load. Regression:
`LiveTvContinueWatchingExclusionTest` (commonTest).

Tabs/reorder (Xtream): the vertical catalog selector is gone. Sticky
horizontal tabs in order **الكل (All) / المفضل (Favorites) / آخر استخداماً
(Recently used) / catalogs**, swipe sideways, pinned while scrolling.
Lazy: entry tab All loads only the first catalog and fetches further
catalogs as scrolling nears the end; a catalog fetches only when its tab is
tapped; Favorites/Recent are local. Every tab reveals channels
progressively ~20 at a time (`LiveTvPageSize`) as the end approaches.
Long-press a channel: drag up/down to reorder (saved on release, auto-scroll
at edges), or release without dragging for the options bottom sheet —
neat option cards (play / favorite / hide-show / reorder) in app style, no
arrows anywhere (catalog arrangement rows redesigned the same way in
`LiveTvXtreamArrangement.kt`, mirrored to the overlay). Order/hidden,
favorites and recent (newest first, cap 60) persist per account via
`LiveTvRepository.xtreamAccountKey()` suffixes (legacy favorites key still
read as fallback); storage remains profile-scoped. New strings
`live_tv_tab_*`/`live_tv_*` in values + values-ar (الكل/المفضل/آخر
استخداماً). Device trial still required: channel actually playing with
Ali's account, tab stickiness/swipe, drag feel, and CW staying clean.


## Replacement 1.0.0 trial fixes (2026-12-18)
- Friends root tab (AppScreenTab.Friends) shown only when Trakt CONNECTED and ThemeSettingsRepository.friendsNavEnabled (Settings root toggle above Friends row, persisted via ThemeSettingsStorage load/saveFriendsNavEnabled android+ios).
- Live TV playback: LockPlayerToLandscape + FullscreenPlayerDialog in LiveTvScreen (dialog covers bottom nav).
- Channel drag only in reorder/hide edit mode (normal long-press opens sheet only); ordered/visible channel lists are NOT remember()ed (arrangement draft snapshot state must recompose); hide via setVisibleAndSave; back from edit-account/advanced settings returns to channels (PlatformBackHandler).
- OAuth: AniList authorize response_type=code, token POST form grant_type=authorization_code to https://anilist.co/api/v2/oauth/token (optional ANILIST_CLIENT_SECRET from local.properties, generated into AnimeTrackingConfig); MAL authorize adds code_challenge_method=plain, token form to https://myanimelist.net/v1/oauth2/token (optional MAL_CLIENT_SECRET).
- CEE Discover: CeeDiscoverFilters.categoryNames(series) hides genres with zero inventory for that type; CeeResources manifest passes kind.
- Search «مناعة»: SearchSeriesAvailability cee.buzz fallback host, year/title-suffix tolerant sameSeries (ه/ة normalized), two-pass availability check, final sections filtered.

- Subtitles: basic (Nuvio) subtitle/audio selector is default; existing installs migrate once (basicSelectorDefaultMigrated), Enhanced remains an option. Source-matched bundled subtitle auto-selects in basic and Enhanced (CEE->CEE, Cinemana->Cinemana, language tiers preserved, even when preferred subtitle is None); stream sidecars keep source provider identity (PlayerStartupSubtitles).
- Downloads: clear layout in chosen location. Default public Download/Nuvio (MediaStore, auto-created) or user-picked external folder (existing setting, persisted); series own folder `<Series>/<Series> S01E01.ext`, movie own folder `<Title> (<Year>)/<Title> (<Year>).ext` (no SxxExx/download-id suffix, Arabic kept in sanitize). Subtitles beside video same folder/basename (`<basename>.srt`, extras `<basename>.<lang>.srt`, manifest `<basename>.subtitles.json`); offline discovery scans siblings for file/content (MediaStore + SAF) with legacy `.subtitles` fallback.

## Replacement 1.0.0 second trial fixes (2026-12-18, applied locally, NOT built yet)
- Live Favorites: starred channels must appear in Favorites tab immediately.
  `xtreamFavorites()` merges stored per-account + legacy rows (matched by
  streamUrl OR xtream stream id, so a rebuilt URL cannot hide a star) with
  already-loaded catalog channels whose URL is starred, then persists the
  healed set per account. Screen recomputes favorites when catalog channels
  load too. Toggle removes by URL or id.
- AniList/MyAnimeList: the code-flow change above was WRONG and is reverted.
  Exact Enhanced/Test 8 flow restored: AniList authorize
  `response_type=token` (implicit, token+state in fragment, NO redirect_uri
  param, NO token exchange — no client secret exists in config, so code
  flow fails with unsupported_grant_type); MAL authorize
  `response_type=code&client_id&code_challenge=<verifier>&state` (NO
  redirect_uri, NO code_challenge_method), token POST form
  `client_id&code&code_verifier&grant_type=authorization_code` (NO secret,
  NO redirect_uri). Providers use the redirect registered in their
  developer apps, so Ali's one-time settings still matter: AniList Redirect
  URL exactly `nuviocinemana://auth/anilist`, MAL App Redirect URL includes
  `nuviocinemana://auth/mal`. Kept improvements: localized messages, 30-min
  TTL, metadata reload on callback, scheme-swap redirectUri() for callback
  matching (release nuviocinemana vs test nuvioenhanced).
- Live header: gear opens a sheet with Edit (enters hide/reorder mode for
  the current tab) + Provider settings. TV/guide icon removed; refresh and
  add-source icons kept.
- Live sticky catalog tabs: `statusBarsPadding()` inside the sticky header
  box (background full-bleed, tabs below clock/notifications).

## 2026-12-18 — Replacement 1.0.0 round 2 (built, Drive-delivered)

Build: `com.ali92barca.nuvio`, 1.0.0 / versionCode 100, arm64-v8a 95,856,572 bytes,
SHA-256 f8246b4d1ce5ce640d0b30da8705b3c29d1bad853e344481a2fb3ae519fbbc6f, same signing
certificate (6ba68794...eda). Sentry mapping upload excluded from the build command
(`-x uploadSentryProguardMappingsFullRelease`) because it fails on the space in
`D:\App Development`; APK packaging itself succeeds. Nothing published.

Root causes found this round — do not reintroduce:
1. AniList/MAL: the earlier code-flow change was WRONG. AniList must stay implicit
   (`response_type=token`, token in fragment, no token POST — no client secret exists
   in config). MAL: authorize without `redirect_uri`/`code_challenge_method`, token
   POST with only client_id/code/code_verifier/grant_type. This is the exact
   Enhanced/Test 8 flow. Providers use the redirect registered in their developer
   apps (`nuviocinemana://auth/anilist`, `nuviocinemana://auth/mal`).
2. Live TV persistence: `LiveTvStorage.initialize(context)` was never called, so every
   Live save silently no-opped (subscription, favorites, order/hidden, recents lost on
   close). It is now initialized in `NuvioApplication.onCreate` and `MainActivity`;
   Android saves use `commit()`. Never remove those init calls.

Also applied: favorites merge per-account + legacy rows matched by URL or stream id
with self-heal; Live header gear opens Edit (hide/reorder) + Provider settings, TV
icon removed; sticky catalog tabs respect status-bar inset; long-press catalog tab
opens an immediate hide/show + drag-reorder edit sheet (All/Favorites/Recent fixed
first, per account); long-press channel sheet (Play, favorite, hide/show, PIN lock,
reorder/hide) with per-account PIN lock (hashed PIN, session unlock); Enhanced
settings Navigation Bar category after System (show/hide Friends/Live/Library/
Downloads, size S/M/L, labels autoscale at one shared size, no truncation; Friends
still requires Trakt linked + toggle); Settings-root Live TV / Show Friends / Friends
rows removed (access via nav bar and Enhanced > Navigation Bar).


---

## Beta.10 merge record (2026-12-22, local only)

- Clear folder: `D:\App Development\Nuvio-Cinemana-Mobile\` with `Source\upstream` (merged tree), `Source\integration` (version inputs/docs; sibling path `../integration` preserved), `Test\`, `Release\`, and this guide at root + `Source\`. Old folders (`Nuvio-Official-Test9`, `Nuvio-Cinemana-Mobile-Dev`) kept untouched until Ali confirms deletion with a sized inventory.
- Base beta.9 `d800aa160` + Cinemana layer snapshot `79acea2e5` merged with official tag `1.1.0-beta.10` (`94be015`) = merge `ef5ab5653`, branch `cinemana-beta10-merge`, local only, no push/publish.
- 7 conflicts resolved keeping both sides: HomeHeroSection (hero آ«ط¹ط±ط¶ ط§ظ„طھظپط§طµظٹظ„آ» restored), ClickableIncludingFlingStop (long-click + fling-stop), FoldControls (scene-skip + subtitle long-click), PlayerControlActions (selected + onLongClick, live external audio params), PlayerScreenRuntimeUi (source/Gemini subtitle selection + beta.10 SubtitleSyncPanel), SubtitleModal (sync panel on selected add-on row, Gemini long-press elsewhere), Version.xcconfig (ours).
- Test update identity: package `com.ali92barca.nuvio`, same debug.keystore signing, versionName 1.0.1 / versionCode 101 (installs over published 1.0.0/100, data preserved). Future release assets keep stable version-free names incl. `Nuvio-Cinemana-arm64-v8a.apk` for Downloader code 2769148.
- PiP: already in official Android (PlayerPictureInPictureManager); verify button exits to floating window after merge. iPhone PiP remains second wave.
- Additions round after Ali trials merge build: full ball button like TV (station choice, original audio, single signed offset slider, auto sync with visible 60/60 capture/result, saved per channel+station pair, silent 509/407 recovery, buffer kept muted inside Live TV), external-audio section removed from main audio-tracks button (ball button only), Live buffer improvement, negative = picture delay.
- Gemini key save bug root cause: `AiAssistantSettingsStorage.initialize(context)` is never called, so `persistGeminiTranslationKey` returns false (آ«طھط¹ط°ظ‘ط± ط­ظپط¸ ط§ظ„ظ…ظپطھط§ط­آ»). Fix in additions round: initialize at app start + lazy initialize in persist + visible failure reason. Never print/ask key value.
- Every version (mobile/TV/iPhone/future) keeps its own updated linking guide with hook points; merges adapt only new changes.
- Parity/additions checklist (Ali, 2026-12-22): subtitle rules exactly as TV last update â€” IPTV add-on video starts with no external subtitle (burned-in), embedded may auto-select, manual choice stays; Cinemana source â†’ Cinemana subtitle, CEE â†’ CEE subtitle (both ways, list order Cinemana/CEE first, Gemini translation long-press); external add-on â†’ external subtitles with embedded/language tiers. IPTV add-on/Live behavior same as TV defaults. Test all before additions build.
- Batch season download improvements (Ali screenshots, 170 selected): Arabic UI; range/unwatched/not-downloaded selection; skip downloaded; one provider+quality choice for batch with per-episode fallback; subtitle rules per source; total size/storage estimate; queue pause/resume/retry-failed; concurrency limit; per-episode progress/status. Provider/quality sheet: full wrapping description (provider, quality, size, cached, source/tags, seeds), no truncation/clipping of title or filter icon, Arabic labels, clear selection.
- Gate: after merge checks, STOP before building modifications; report to Ali for go-ahead/notes first.
- Batch subtitle step: first option آ«ط¨ط¯ظˆظ† طھط±ط¬ظ…ط© ط®ط§ط±ط¬ظٹط©آ», then external subtitle source/add-on+language applied per episode (progressive results, favorite languages/Arabic), subtitle beside video, subtitle failure never loses video; full source description incl. Arabic presence. Queue: automatic scheduled, exactly one concurrent download, next starts automatically, pause/resume/retry-failed, survives app restart.

---

## Modifications round record (2026-12-22, local only, 1.0.2/102)

Ali approved starting modifications after the beta.10 merge test. Hooks added/changed — keep these wired on future merges (code compiling but unreachable in UI = missing):

- **Ball button (Live external audio)**: `LiveExternalAudio.kt` (Arabic dialog: station/original, single signed slider ±120s, auto-sync visible 60/60 capture+result, first clear reading applies then narrow correction, 2-min drift), `LiveExternalAudioSync.kt` (pure matcher/policy ported from TV, no absolute-confidence floor), android `LiveExternalAudio.android.kt` session (warm muted buffer inside Live TV, zero on leave, no auto-start, silent 509/407 recovery never restoring original/zeroing/showing code, saved offset per channel+station hashed pair), `LiveAudioCaptureSink.kt`, `PlayerEngine` `isLiveTv` (live tunneling off, PCM while station active, direct buffer no long startup), ball icon in `PlayerControls`/`FoldControls`, `LiveExternalAudioSectionEffect()` in `LiveTvScreen`. External audio lives ONLY in ball dialog; main audio-tracks modal has no external section. Negative offset = picture delay (seek-back in DVR window else calculated pause-hold; approximate on non-seekable streams). Auto-sync capture needs ExoPlayer main engine; MPV shows explicit Arabic reason.
- **PiP button**: `rememberEnterPictureInPicture()` expect (Android actual, iOS null = second wave) + button in player controls; manifest PiP + auto-enter already official.
- **Subtitle rules (TV parity)**: `SubtitleSourceOrdering.kt` `SubtitleSourceKind` classifier (Cinemana/CEE/IPTV/EXTERNAL): IPTV add-on video starts with no external subtitle (burned-in), embedded may auto-select, manual stays; Cinemana→Cinemana, CEE→CEE source-matched; external add-on→external with embedded/language tiers; Cinemana/CEE pinned first, default only on source match. Wired in `PlayerScreenRuntimeTrackActions` + `PlayerRuntimeAutoSync`; tests in `SubtitleSourceOrderingTest`/`PlayerSubtitleRestoreTest`.
- **Gemini key save**: `AiAssistantSettingsStorage.initialize` now called in `MainActivity` + lazy `ensureInitialized` + commit/read-back verify with visible Arabic failure reason (`GeminiPhoneSetup`, `AiAssistantSettingsPage`). Never print/ask key value.
- **Batch season download**: `BatchDownloadLogic.kt` + Arabic `EpisodeDownloadFlowSheet` (select/range/unwatched/not-downloaded, skip downloaded), source+quality once applied per episode with ranked fallback, full source description via `StreamCard` + detail lines incl. Arabic subtitle presence (no truncation), subtitle step before enqueue («بدون ترجمة خارجية» first, then source-matched/external add-on+language per episode, beside video, failure keeps video), persisted one-at-a-time automatic queue in episode order (pause/resume/retry-failed, survives restart), 0 B stall watchdog (phase/speed/%/ETA, connect/stall timeout → retry → fallback source → Arabic reason, queue continues). Queue runner is in-app; next-episode resolving resumes on app open, persisted state is not lost.
- **Merge test fixes**: `AddonManifestParser` ignores malformed entries instead of crashing; `HomeHeroSection` default `showDetailsButton=false` (HomeScreen passes Ali's setting, «عرض التفاصيل» stays); `ContinueWatchingEnrichmentCache` cleans live rows once at decode.
- Identity: package `com.ali92barca.nuvio`, same debug.keystore signing, 1.0.2/102 installs over 1.0.1/101 and 1.0.0/100 preserving data. No push/publish; test APK via Drive only.

---

## Fixes round record (2026-12-22, local only, 1.0.3 Test 2 / versionCode 103)

Ali's 1.0.2 trial notes. Hooks — keep wired on future merges:

- **Icon**: the red default icon image misspelled "NOVEU" replaced with the
  corrected red "NUVIO" image in all 17 identical copies: launcher
  `ic_cinemana_tv.png` (5 densities), splash `ic_cinemana_tv_splash*.png`
  (6), in-app previews `app_icon_enhanced_preview.png` + `app_icon_*.png`
  variants (6). Verify by hash: no copy of the old image may remain.
- **Test label on release-type builds**: pass `-Pnuvio.test.number=N` —
  `androidApp/build.gradle.kts` (app_name resValue + versionName) and
  `composeApp/build.gradle.kts` (About `displayAppVersionName`) show
  "Nuvio Cinemana Test N" / "x.y.z Test N". Public releases pass nothing.
  This round: 1.0.3 Test 2 / 103 (Version.xcconfig), same package/signing.
- **AniList/MAL OAuth** (`AnimeTrackingRepository`, `AnimeTrackingApi`):
  research (official docs + Mihon/TMSync/Dantotsu) — AniList implicit
  `response_type=token` is reported removed (2026, unsupported_grant_type);
  correct flow is authorization code + client secret (no PKCE at AniList),
  token in fragment only for implicit. MAL: code + PKCE **plain only**
  (S256 fails), form-urlencoded exchange, `redirect_uri` must match
  authorize exactly, public (Android/Other) apps have no secret.
  Our bugs were: neither authorize sent `redirect_uri` (provider fell back
  to the registered redirect, possibly another install's
  `nuvioenhanced://` scheme, so the callback never reached this app);
  AniList `state` was required strictly although AniList does not echo it;
  token-exchange errors were swallowed (silent "disconnected").
  Fix: explicit `redirect_uri` both, MAL `code_challenge_method=plain` +
  `redirect_uri` in exchange (+ secret only if configured), AniList code
  flow when `ANILIST_CLIENT_SECRET` is configured else implicit fallback,
  AniList missing-state accepted while a login is pending (mismatch still
  rejected, MAL stays strict), provider error code/HTTP status surfaced in
  UI. Registered redirects must be exactly
  `nuviocinemana://auth/anilist` and `nuviocinemana://auth/mal` in the
  providers' developer settings (Ali's step if not already); AniList code
  flow additionally needs `ANILIST_CLIENT_SECRET` in local.properties
  (entered by Ali locally, never in chat).
- **External-audio M3U import**: picker result was dropped —
  `MainActivity.onActivityResult` never routed to
  `NuvioEnhancedBackupFileBridge.handleActivityResult`. Routed now (+
  unbind on destroy); Arabic success with station count / clear failure
  reason in `LiveExternalAudioSettings`. Same route also fixes backup
  import/export pickers.
- **Batch download crash on "التالي"**: LazyColumn key
  `provider:quality:label` repeats across source variants that differ only
  in description/url/hash (dedupe identity is `batchSourceKey()`), crashing
  the sheet when options arrived. Keys now index+`batchSourceKey()` in
  `EpisodeDownloadFlowSheet` + `PendingSourceChoiceSheet`; provider/episode/
  auto-status lists keyed with index too. Source choice still once for the
  whole batch, per-episode same provider/group with ranked fallback.
- **Replace already-downloaded**: single download (`StreamsScreen`) now
  asks «أكو حلقة محملة… تريد تستبدلها؟» before starting when
  `DownloadsRepository.hasCompletedDownload` is true; replacement only on
  confirm. Batch flow keeps skipping downloaded episodes.
- **Gemini subtitle translation** (`GeminiSubtitleAction.android`):
  translation was saved but never auto-selected (attached only if already
  selected) and requests were dropped when the requested subtitle was not
  yet the selected one. Now: request resolves the subtitle directly,
  first batch auto-selects the Gemini subtitle and attaches it, grows
  progressively in background while the video plays, success toast at
  100%, failure toast with reason, leaving the video cancels translation
  (checkpoint kept), selecting the Gemini subtitle again (any video)
  resumes from the checkpoint. Settings (`GeminiPhoneSetup.android`)
  lists saved translations as «مكتملة 100%» or «قيد الترجمة N%» with
  per-item delete + confirm (plus existing delete-all).

- **Test 2 hardening (same round)**: sidecar/libass subtitle loader reads
  `file://` locally (`loadSubtitleBody`) so Gemini translations display on
  ExoPlayer; AutoSync attaches local subtitle files directly instead of
  HTTP-downloading them; Gemini long-press reachable in Enhanced style and
  on the selected row (dialog offers translate + «مزامنة» sync panel);
  source fetch passes subtitle headers; external-audio settings wrapped in
  Column (no overlap) with loading status; batch identity keeps season 0
  (specials) so completed S0 is never silently replaced; batch provider
  matching normalizes addon id forms.

- **Test 3 (1.0.4/104) queue start delay + episode notifications**: batch
  jobs created via `DownloadsRepository.queuePendingSourceSearch` are due
  immediately (`nextAttemptAtEpochMs = now` when `batchId != null`); the
  5-minute `SOURCE_SEARCH_RETRY_DELAYS_MS` applies only to standalone
  pending source searches. `loadFromDisk` normalizes saved never-attempted
  batch jobs to due-now so an existing queue runs after updating without
  recreating it (attempted jobs keep retry backoff). The batch runner
  (`EpisodeDownloadCoordinator.ensureBatchRunner`) is event-driven via a
  conflated wake channel signalled on enqueue/completion/failure/pause/
  resume/load — no polling gap between episodes; it parks while paused or
  empty and only the user pause (`batchQueuePaused`) holds it. Queue card
  (`DownloadsScreen.PendingShowRow`) shows the automatic state and offers
  resume only when paused. Per-episode finish alerts:
  `DownloadsRepository.notifyEpisodeFinished` → system notification via
  `DownloadsLiveStatusPlatform.onEpisodeFinished` (Android channel
  `downloads_finished`, IMPORTANCE_DEFAULT, series + S/E, failure reason)
  plus an in-app toast always, so denial/off still surfaces; notification
  permission is requested at batch enqueue via
  `EpisodeReleaseNotificationPlatform.requestAuthorization()`. Progress
  line LTR segments (sizes/percent/speed/ETA) are wrapped with
  `ltrIsolate()` (U+2066/U+2069) in `DownloadRows.activeStatusText` so
  they do not interleave with Arabic text.
- **Test 3 subtitle-choice design (Ali 2026-12-23)**: both the batch step
  (`BatchSubtitleChoiceContent`) and the single-episode sheet
  (`DownloadSubtitlePickerSheet`, from `StreamsScreen`) show, top to
  bottom: embedded-subtitle info line for the chosen source
  (`embeddedSubtitleInfoText` + `streamEmbeddedSubtitleLanguages` in
  `BatchDownloadLogic.kt` — explicit favorite language only, all embedded
  languages when no favorite, «لا توجد ترجمة مضمنة» when none, auto mode
  says it depends on each episode's source), then «إضافة ترجمة خارجية»
  checkbox — checked reveals external options (source-matched first, then
  add-on+language groups; auto-selects source-matched or first external),
  unchecked hides them and downloads video only; external subtitles are
  fetched only while checked. «بدء التحميل» stays fixed at the bottom in
  both states (batch bottom row; single sheet button). Choice once applies
  to every episode; subtitle saved beside the video with the same basename
  in internal/MediaStore/SAF paths (`DownloadSubtitleStorage.android`);
  subtitle failure never loses the video.
- **Test 3 subtitle-save retry + reason**: `DownloadSubtitles.prepare`
  now retries automatically 3 attempts (2s/5s backoff, 30s fetch timeout)
  via `prepareWithReason`, classifying fetch timeout/empty/unparseable/
  write failure into a clear Arabic reason shown on the completed item;
  after video completion the repository auto-retries before surfacing any
  failure, and the subtitle-retry button re-fetches only missing subtitles
  (manifest-based) without re-downloading the video.
- **Test 3 offline playback hang**: downloaded `file://`/`content://`
  sources bypass the VOD cache (`useVodCacheForSource(localFile=…)`,
  `isLocalPlaybackSourceUrl`) — wrapping a local file in the HTTP-oriented
  cache stalled playback. Sidecar loader (`loadSubtitleBody`) reads
  `content://` subtitles beside the episode through the ContentResolver
  instead of HTTP. Code-only diagnosis (no device logcat); Ali's device
  trial is decisive.
- **Test 3 AniList/MAL OAuth**: client IDs present locally (presence/
  fingerprint checked, values never printed); no client secrets in local
  configuration. AniList implicit grant is dead (`unsupported_grant_type`),
  so authorize always uses `response_type=code`; without
  `ANILIST_CLIENT_SECRET` in `local.properties` the app shows a clear
  Arabic message instead of opening a failing page — Ali adds the secret
  himself locally (never in chat). MAL/AniList authorize redirect uses the
  registered `nuvioenhanced://auth/{mal,anilist}` scheme (same as
  Trakt/Simkl; sending unregistered `nuviocinemana://` made MAL reject
  with a Basic Auth popup); manifest listens on both schemes so callbacks
  reach this install. MAL PKCE plain + redirect in both requests unchanged.
- **Test 3 Gemini long-press silence**: request now toasts immediately at
  the press («جارٍ بدء ترجمة Gemini…» / clear reason if the current video
  is unknown), the long-press dialog fires translate before row selection
  (selection churn could swallow the request), and every early exit in
  `GeminiSubtitleAction` (already running, resume with no source, complete)
  shows a visible reason instead of returning silently.
- **Test 3 ball dialog = TV pattern**: `LiveExternalAudioBallDialog`
  rebuilt like the screens build's `ExternalAudioDialog` — translucent
  dark card anchored bottom-end, LTR, station-card column (original audio
  first, accent fill + ✓ when selected, buffer/countdown/saved-offset
  status below) + adjustment column (sync value + helper, one signed
  ±120 s slider, fine ±0.1 s step cards, ±5 s step cards, auto-sync
  button + reset card, 60/60 capture progress + result, volume −/+ and
  slider), adapted to touch. Same callbacks/state; no behaviour change.

## Test 5 (1.0.6 Test 5 / versionCode 106) — 2026-12-23

- Ball/external-audio dialog rebuilt from scratch exactly like Ali's approved mockup: dark translucent bottom-right card, «التعليق الخارجي» title with wave icon + red underline + X top-left, right «مصدر الصوت» column (original audio card with speaker + radio, selected station red frame + red check + «متصل» dot, other stations empty radio), adjustment column (sync value red-framed, red -120/+120 slider with value bubble, one row of 5 buttons right-to-left +5 / +0.1 / round red pause / -0.1 / -5 with small s, red «مزامنة تلقائية» + «تصفير», volume slider with percent, footer «يتم تطبيق التعديل فوراً على الصوت الخارجي»). Pause now stops audio and counts the paused duration as offset (counter shown while paused; on resume the duration is added to the offset and saved per channel+station pair). Sync behaviour unchanged (60/60 fingerprint, per-pair save, silent recovery). Files: LiveExternalAudio.kt, LiveExternalAudio.android.kt.
- Batch queue episodes move down into «التحميلات الجارية والقائمة» automatically from queue creation without pressing resume (DownloadsScreen.kt).
- AniList client ID + secret re-entered together via desktop Add-AniList-Secret.bat (hidden entry; old ID mismatched new secret = invalid_client). Verified by fingerprint only.
- Tests: 3452, 11 known baseline failures, zero new. Build: assembleFullRelease -Pnuvio.test.number=5 (Sentry mapping upload excluded), 4 architectures, package com.ali92barca.nuvio, signing 6ba68794...19eda verified from APK. Local only, no push/publish.
## Test 6 (1.0.7 Test 6 / versionCode 107) - 2026-12-23

- AniList settings card hidden (UI only, Ali: leave it for now, restore
  later when linking is fixed). Code, keys and card composable stay intact;
  restoring is uncommenting the AniList AnimeTrackingProviderCard block in
  TrackingProviderCards.kt. MAL/Trakt/Simkl unchanged. AniList still returned
  invalid_client in Test 5 despite ID+secret re-entry.
- Batch queue prepares every episode together, stopped, while the first
  downloads (runner no longer parks behind a running download in
  DownloadSourceResolver.runBatchQueue; enqueue admits later episodes as
  Waiting, exactly one transfer at a time in queue order). All episodes show
  artwork and info from creation; the waiting-episode card below is removed
  - QueueEpisodeRow is now a plain row with DownloadThumbnail + show title +
  episode/status + pause/resume/cancel under the queue card
  (PendingEpisodeDownload.landscapeArtwork in DownloadDisplay.kt).
- External subtitle no longer downloads twice: subtitleMimeType now returns
  application/x-subrip for .srt (text/plain made MediaStore append .txt,
  giving <episode>.srt.txt, the exact-name lookup missed it and retries
  wrote <episode>.srt (1).txt). Legacy .srt.txt/(n).txt siblings are
  recognised as the same file (DownloadSubtitleStorage.android.kt) and by
  offline subtitle discovery (DownloadSubtitles.localSubtitles). One
  <episode>.srt beside the video.
- Ball dialog smaller (max 540dp / 72% width, station list 168dp,
  adjustment scroll 320dp) and more transparent (alpha 0.88 -> 0.78), same
  approved mockup design; pause-counts-as-offset confirmed working by Ali.
  Also confirmed in Test 5: per-episode completion notification, downloaded
  playback, Gemini translation. Auto-sync real-stream trial still pending.
- Tests: 3452, 11 known baseline failures, zero new. Build:
  assembleFullRelease -Pnuvio.test.number=6, package com.ali92barca.nuvio,
  signing 6ba68794...19eda verified from APK. Local only, no push/publish.

## Test 7 (1.0.8 Test 7 / versionCode 108) - 2026-12-23

- Ball dialog placement/scale fix (Ali trial of Test 6: window must be on
  the left, shorter, and everything inside must shrink by the same factor
  as the window so the mockup scale stays exact - Test 6 only shrank the
  window and left buttons/stations/text big and squeezed). Dialog now sits
  physical bottom-left (Ltr wrapper + BottomStart regardless of app RTL)
  and scales uniformly via LocalDensity: design size 640x460dp, card takes
  at most 58% of width and 82% of height, scale capped at 0.80; every dp
  and sp inside (station cards, step buttons, sliders, text) shrinks by
  the same factor. Original design heights restored (station list 252dp,
  adjustment scroll 460dp) because they now scale with the card. Same
  approved mockup design, alpha 0.78 transparency, pause-counts-as-offset
  unchanged (LiveExternalAudio.kt LiveExternalAudioBallDialog).
- Ali confirmed everything else in Test 6 تمام, including queue preparing
  all episodes together with artwork rows.
- Tests: 3452, 11 known baseline failures, zero new. Build:
  assembleFullRelease -Pnuvio.test.number=7 (Sentry mapping upload
  excluded), 4 architectures, package com.ali92barca.nuvio, signing
  6ba68794...19eda verified from APK, arm64 90672208 bytes,
  SHA-256 8b1497f79aa8240e20a680ee27a93f55d1fdb8d053a7ae89dcf3696a2bf5f69b.
  Local only, no push/publish.
## Release candidate 1.1.0 / 109 (2026-12-23, local trial, not published)

- Version source is `iosApp/Configuration/Version.xcconfig` (`MARKETING_VERSION=1.1.0`, `CURRENT_PROJECT_VERSION=109`); build `assembleFullRelease` with NO `-Pnuvio.test.number` so label/versionName/About stay clean (no Test). Package `com.ali92barca.nuvio`, signing cert `6ba68794...19eda` (debug.keystore), installs over Test 7 (108) and published 1.0.0 (100) preserving data. Sentry mapping upload excluded (`-x uploadSentryProguardMappingFullRelease`).
- Guest entry already existed and was left unchanged: AuthScreen secondary button (Arabic: continue without account, `compose_auth_continue_without_account`) calls `AuthRepository.signInAnonymously()` (local UUID, no network); AppGate shows AuthScreen when Unauthenticated, so it is visible on first run.
- Ball dialog step buttons (`MockupStepButton` in `LiveExternalAudio.kt`): number and `s` on ONE line at 13sp, `maxLines=1`, so the unit no longer drops under the number.
- Stable version-free asset names staged in `Release\1.1.0\`: `Nuvio-Cinemana-arm64-v8a.apk` (Downloader code 2769148), `-armeabi-v7a`, `-x86`, `-x86_64`. Publish only after Ali trials and approves, together with the iPhone build from this same tree.
- Tests: 3452, 11 known baseline failures, zero new. arm64 90672116 bytes, SHA-256 7719326d3e533c131326a3daf8dd88dd892d169f093d4fa64b78ccce7362c261.

## iPhone from 1.1.0 / 109 (2026-12-23, Ali approved, publish together later)

- Base: approved mobile release candidate 1.1.0/109 (local commit 8633fe10e
  on Ali's PC, `D:\App Development\Nuvio-Cinemana-Mobile\Source\upstream`),
  which already contains the beta.10 merge and every mobile modification.
  Most of them are commonMain, so they transfer directly: ball dialog
  (exact approved mockup, bottom-left, uniform scale, transparency,
  pause-counts-as-offset, one-line step buttons), hidden AniList card,
  download queue preparing all episodes together with artwork rows and no
  waiting card, single `.srt` external subtitle, IPTV/Cinemana/CEE
  subtitle rules, Arabic batch season download with full descriptions and
  subtitle choice, per-episode completion notification, MAL linking,
  guest entry. Unified identity/progress is commonMain; iOS persistence of
  learned routes/aliases is in `WatchProgressStorage.ios.kt`
  (NSUserDefaults, same keys as Android) — never regress it to a stub.
- iOS-only hooks to re-apply on every merge (fail loudly if missing):
  1. Cinemana/CEE port: `composeApp/src/iosMain/kotlin/com/nuvio/android/`
     (near-verbatim androidMain providers) + `org/json` shim over
     kotlinx.serialization. The shim companion is `JSONObject.Null`, NEVER
     `NULL` (C macro in generated ComposeApp.h breaks the Swift stage).
     `AddonPlatform.ios.kt` wires bundled add-ons + httpGetText intercept.
  2. `ProviderSceneTimings.ios.kt` real scene-skip,
     `BuiltinPosterSettings.ios.kt` Arabic posters/Wikidata,
     `HomeTraktFriendsPlatform.ios.kt` Trakt friends.
  3. Identity: bundle `com.ali92barca.nuvio` (+ `.DownloadsWidgetExtension`)
     in `iosApp/Configuration/Config.xcconfig` and `project.pbxproj`,
     display name Nuvio Cinemana, version from `Version.xcconfig`
     (1.1.0/109), URL scheme `nuviocinemana`. AppIcon is Ali's red NUVIO
     image (1024 PNG), not the blue/purple one.
  4. `composeApp/build.gradle.kts`: `local.properties` is an optional file
     collection (CI without the secret generates empty defaults);
     tracker client-ID validation applies to Android release/test only,
     never to iOS CI tasks; `iospower` cinterop + `IOPowerBridge.h/.m`.
  5. External audio iOS actual: `LiveExternalAudio.ios.kt` AVPlayer
     station session (saved per-pair offset, silent same-URL recovery,
     parked muted inside Live TV, zeroed on leaving, pause counts as
     offset). Fingerprint auto-sync needs channel capture the iOS bridge
     does not expose — it shows an Arabic reason, manual works. Ball host
     and button are NOT gated by `isIos` in `PlayerScreenRuntimeUi.kt`.
  6. Per-episode download notification: `DownloadsLiveStatusPlatform.ios.kt`
     `onEpisodeFinished` via UNUserNotificationCenter.
- Build: GitHub Actions `ios-test-build.yml` on branch `ios-cinemana-cee`,
  Debug first (90-min cap), unsigned IPA artifact for Ali to sign himself.
  Workflow timeout on the branch is Release 180 / Debug 90 — the connector
  cannot push workflow files, so never overwrite it from a tree copy.
  `NUVIO_LOCAL_PROPERTIES_BASE64` stays unset until Ali adds it himself;
  Supabase/TMDB defaults stay empty until then. Publish nothing until Ali
  trials the IPA; Android + iPhone publish together.
- Downloads stay in the app-default folder (Ali's decision); no external
  download folder on iOS.
- Release 1.1.0/111 (Ali, 2026-12-24): removed the duplicated, non-working
  first "Live TV tab" toggle (Enhanced liveTvEnabled switch) from
  LiveTvSettingsPage.kt and from NuvioEnhancedSettingsPage.kt; only the
  working "Show Live TV" navigation-bar toggle
  (ThemeSettingsRepository.liveNavEnabled) remains, with the server cards.
  Adding a server still calls ThemeSettingsRepository.setLiveNavEnabled(true)
  so the Live TV button appears in the navigation bar. The stored
  liveTvEnabled field stays in NuvioEnhancedSettingsRepository for data
  compatibility only; no settings UI references it. Version.xcconfig
  CURRENT_PROJECT_VERSION 110 -> 111 (MARKETING 1.1.0), release build with
  no Test label, same package/signing, stable asset names. Local only,
  no publish until Ali trials. Same removal pushed to iOS branch
  ios-cinemana-cee for the next iPhone build.
