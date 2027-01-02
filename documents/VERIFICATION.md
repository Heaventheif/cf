# ClipForge — verification

## Environment log (2026-01-02, sandbox)

| Item | Value |
|---|---|
| OS / CPU / RAM | Linux x86_64 · 2 cores · 8 GB |
| JDK | Temurin 21 downloaded to `/tmp/jdk21` (the system JRE has no `javac`) |
| Android SDK | cmdline-tools + `platforms;android-36` + `build-tools;36.0.0` under `/tmp/android-sdk` |
| Gradle | wrapper 8.14.3; one process at a time, `--no-daemon` |
| Repositories | Maven Central → HTTP 429; builds ran with a scratch init script placing the Tencent mirror first (delivered `settings.gradle.kts` unchanged) |
| Robolectric | `android-all-instrumented:16-robolectric-13921718-i7` fetched via `JAVA_TOOL_OPTIONS=-Drobolectric.dependency.repo.url=<mirror>` (first attempt: connection reset; retry succeeded) |
| Build location | `/tmp/clipforge-build` (rsync of the delivered tree; the delivered tree itself was never built in) |

## Verification matrix — current phase

| # | Level | Command (scratch copy) | Result | Date |
|---|---|---|---|---|
| V-01 | L2 | baseline `:feature:compileDebugKotlin` on the ORIGINAL source | BUILD SUCCESSFUL (12m53s cold) | 2027-01-02 |
| V-02 | L2 | `:feature:compileDebugKotlin` on the changed source | BUILD SUCCESSFUL | 2027-01-02 |
| V-03 | L2 | `:app:compileDebugKotlin` (composition root against the changed feature API) | BUILD SUCCESSFUL | 2027-01-02 |
| V-04 | L1 | `:feature:detekt` | first run: 4 NEW findings in changed files (LongParameterList ×2, ComplexCondition, MatchingDeclarationName) → fixed; rerun BUILD SUCCESSFUL, no new finding | 2027-01-02 |
| V-05 | L1 | `depCheck`, `boundaryCheck` | both conform | 2027-01-02 |
| V-06 | L1 | `quality/ktfmt_check.sh` STRICT on the 11 NEW files | all 11 conform | 2027-01-02 |
| V-07 | L1 | `quality/ktfmt_check.sh` STRICT on the 7 PRE-EXISTING files touched | 7 of 7 do not conform — identical result on the untouched originals (pre-existing, advisory policy; DEBT-02) | 2027-01-02 |
| V-08 | L2 | `python3 -I Tests/run-tests.py --modules feature --tests` ×9 editor classes (below) | PASS — classes=9 tests=82 failures=0 errors=0 skipped=0 | 2027-01-02 |
| V-09 | L3 | instrumentation tests | NOT RUN (no device/emulator) | — |
| V-10 | L4 | device verification | NOT RUN (DEV-01…DEV-04 open) | — |
| V-11 | L5 | release build / packaging / signing | NOT RUN (not authorized, not requested) | — |
| V-12 | L2 | pass 2: `:core-ui:compileDebugKotlin` (via `:feature`), `:feature:compileDebugKotlin`, `:app:compileDebugKotlin` | BUILD SUCCESSFUL | 2027-01-02 |
| V-13 | L1 | pass 2: `:core-ui:detekt`, `:feature:detekt` | first run: 1 new finding (`UnusedParameter` in `SubtitlesPanel`) → fixed; rerun BUILD SUCCESSFUL, no new finding | 2027-01-02 |
| V-14 | L2 | pass 2: runner with 12 editor classes | PASS — classes=12 tests=104 failures=0 errors=0 skipped=0 (the 9 classes of V-08 + PanelSectionsTest 6 · OverlayKeyframeInspectorTest 4 · EffectStackControllerTest 12) | 2027-01-02 |
| V-15 | L1 | pass 2: ktfmt STRICT on `PanelSectionsTest.kt` | conforms (after one non-idempotent pass on an annotated function type — PITFALLS) | 2027-01-02 |
| V-16 | L1 | pass 2: ktfmt on the 8 PRE-EXISTING files touched | 8 of 8 did not conform before the change either (grandfathered, advisory) | 2027-01-02 |

Test classes of V-08 (counts from the run's XML): EditorToolCatalogTest 15 · EditorLayoutTest 9 ·
EditorPreviewTapTest 3 (Robolectric) · PanelRoundFixesTest 7 · TimelineFitZoomTest 7 ·
UiUxPlanPureLogicTest 11 · TransientDragSessionTest 18 · TransitionsPanelEdgeMappingTest 3 ·
EditorViewModelSelectionRaceTest 9.

Note: the 12 classes are the editor classes touching the changed code, not the whole `feature`
suite; the other modules' suites were not re-run this phase. The pass-2 result (V-14) supersedes V-08 as the current rerun.

## Device-verification list (open)

- DEV-01 zone heights and preview stability on 360×640 and 411×891 (dp values to record here).
- DEV-02 Arabic strip captions (no ellipsis in the strip).
- DEV-03 preview tap rule and Transform handles on a touchscreen.
- DEV-04 add / "More" sheets vs. the navigation bar (edge-to-edge).
- DEV-05 folded panel headers and the text panel's segments on a 360×640 phone.

## Release blockers / unverified

- Everything in L3–L5 above; no release claim is made.
