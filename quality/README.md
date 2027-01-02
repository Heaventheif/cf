# ClipForge quality tooling (Phase 3)

This directory holds the repo's quality configuration: Detekt rules +
per-module baselines, the ktfmt check wrapper, and the documentation of the
module dependency rules enforced by `./gradlew depCheck`.

## What runs where

| Tool | How it runs | Failure behavior |
| --- | --- | --- |
| Detekt | Gradle plugin on every module (`./gradlew detekt`), config `quality/detekt.yml`, per-module baseline `<module>/detekt-baseline.xml` | NEW findings fail the build (`maxIssues: 0`); the committed baselines grandfather the findings recorded at the last re-sync (see policy below) |
| ktfmt | `bash quality/ktfmt_check.sh <root> [files...]` (wired into `./gradlew qualityCheck`) | advisory by default (differences listed, exit 0); `CLIPFORGE_KTFMT_STRICT=1` fails on differences AND when the check could not run (no java, jar unfetchable); a jar checksum mismatch always fails |
| Module dependency rules | `./gradlew depCheck` (root task, scans each `build.gradle.kts` `project()` edges) | any edge outside the allowed graph fails |
| :media purity | `./gradlew archCheck` (root task) | UI-toolkit imports in :media fail (see rule below) |
| Layer boundaries | `./gradlew boundaryCheck` (root task) | forbidden imports in core-model/core-ui/data/media/feature fail (see rule below) |
| Gate self-check | `./gradlew gateSelfCheck` (root task, part of `qualityCheck`) | runs the gate predicates (media import ban, layer scanner, dependency-edge regex) against synthetic inputs; a regression in the gate LOGIC itself fails |
| Android Lint | `./gradlew :app:lintDebug` (and lint-vital for release unless `-PclipforgeSkipReleaseLint=true`) | errors fail; 41 pre-existing warnings tracked |

## Detekt baseline policy

- The baselines were generated 2026-12-15 (Phase 3) with `./gradlew :<module>:detektBaseline`.
- History of the re-syncs (the counts are the per-module baseline sizes AT THAT MOMENT):
  - 2026-12-16 re-sync — the shipped baselines had drifted out of sync with the shipped code.
    Re-baselined PRE-EXISTING findings in untouched files only (findings in code changed by
    that pass were fixed in code): core-model 15 · core-ui 2 · data 18 · feature 45 ·
    media 101 · app 0 = 181.
  - 2026-12-29 re-sync (Phase 5 L1) — detekt had not been re-run since 2026-12-16. The four
    core-model findings were fixed in code (ExportSettings, TrimClipCommand,
    ProjectSerialization, EffectMath); the rest were added as a targeted union (no existing
    entry removed): core-model 15 · core-ui 2 · data 22 · feature 76 · media 120 · app 0 = 235.
  - 2026-12-29 follow-up — the remaining pre-existing findings were fixed in code
    (data 6, media 2, feature 23) instead of being baselined, and the three stale media
    entries for the moved `CompositionExportService.muxAudioVideo` were removed.
- **Current state (2026-12-30):** the gate is green. Because the follow-up fixed findings the
  baselines still list, the committed baselines may contain entries that match no current
  finding. Detekt does not fail on such entries, so this is harmless — but the historical
  counts above are NOT a description of the live baselines. Run `./gradlew detekt` before
  quoting a number, and remove an unmatched entry only after confirming its finding is gone.
- New code must not add findings. Deleting a baseline entry requires fixing
  the finding first; regenerating a baseline wholesale is not allowed.
- `quality/detekt.yml` documents why each threshold sits where it does —
  thresholds reflect the existing code reality (e.g. `LargeClass` 1500 keeps
  the tracked EditorViewModel debt visible without failing every build),
  tighten them as the debt is paid down.
- 2026-12-30: `EmptyFunctionBlock` (with `ignoreOverridden: true`) and `WildcardImport` were
  re-enabled — detekt scans `src/main` only, so the "test fakes" rationale that disabled
  them never applied to production code. If the next `detekt` run reports findings from
  these two rules, they are genuine: fix them in code (the policy above), do not baseline them.

## :media purity (archCheck) — the exact rule

`:media` is the headless GL/MediaCodec engine. Every `import` in `media/src/**.kt`
AND every fully-qualified reference in its code (comments and string literals excluded, so
`android.widget.Toast.makeText(...)` cannot bypass an import check) must be UI-toolkit-free:

- **Banned**: `androidx.compose.*`, `android.widget.*`, `androidx.recyclerview.*`,
  and every `android.view.*` class **not** on the allow-list below
  (`View`, `ViewGroup`, `MotionEvent`, `KeyEvent`, `LayoutInflater`, …).
- **Allowed** (`android.view` graphics/vsync primitives the engine genuinely needs):
  `android.view.Surface`, `android.view.SurfaceHolder`, `android.view.SurfaceView`,
  `android.view.Choreographer`, `android.view.Display`. The engine renders into a
  `Surface` handed over by `:feature`/`:app`, and paces the preview loop on
  `Choreographer` — these are platform graphics APIs, not UI-toolkit classes.
- `android.graphics.*`, `android.text.*` (StaticLayout-based GL text rasterization),
  `android.media.*` and `android.opengl.*` remain unrestricted (engine domain).

The allow-list lives in `allowedAndroidViewImports` in the root `build.gradle.kts`;
extending it requires updating this section in the same change.

## Layer boundaries (boundaryCheck) — the exact rule

`./gradlew boundaryCheck` scans `src/main/**/*.kt` (imports and fully-qualified
references) for cross-layer rules. The scanner (`LayerReferenceScanner` in the root
`build.gradle.kts`) tracks block comments and raw strings across lines, flags a banned
prefix only at an identifier boundary (`android.util.Log` yes, `com.example.android.util`
no), and treats a string literal as a reference only when it BEGINS with a banned prefix
(so `Class.forName("app.clipforge.data.X")` is still caught, while URLs are not). The rules:

- `:core-model` must not import `android.*` or `androidx.*` (pure Kotlin).
- `:core-ui` must not import `app.clipforge.data.*`, `feature.*` or `media.*`.
- `:data` must not import `app.clipforge.feature.*` or `app.clipforge.media.*`.
- `:media` must not import `app.clipforge.feature.*` or `app.clipforge.data.*`.
- `:feature` must not import `app.clipforge.data.*` or `app.clipforge.media.*`
  except the stable `app.clipforge.media.api.*` contracts. Backend selection,
  pre-flight, validation, audio mixdown, preview and resource monitoring stay
  behind `media.api` ports. The exception list is `allowedLayerImportExceptions`
  in the root `build.gradle.kts`.

`depCheck` still owns the module `project()` edges.

## ktfmt policy

- The Gradle plugin is NOT used: its marker lives only on the Gradle Plugin
  Portal, which rate-limits this environment (HTTP 429); the CLI jars are on
  the Tencent mirror (override with `CLIPFORGE_KTFMT_MIRROR`). The wrapper
  `ktfmt_check.sh` downloads the jars once into `quality/.ktfmt-cache/`
  (gitignored) and verifies every jar against the SHA-256 pinned in its `DEPS`
  table — a checksum mismatch is fatal in every mode and the jar is deleted.
  When a dependency version changes, update its pin from a trusted download.
- Measured state: **302 of 304 files** differ from ktfmt's kotlinlang style —
  the code base is hand-consistent, not machine-formatted. Per the Phase 3
  brief ("no mass reformatting") the default is advisory.
- Failure policy — one rule per failure class:

  | Failure | Advisory (default) | `CLIPFORGE_KTFMT_STRICT=1` |
  | --- | --- | --- |
  | Formatting differences | files listed, exit 0 | exit 1 |
  | Environment: java missing, jar unfetchable | loud `SKIPPING` warning, exit 0 | exit 1 — a strict run never passes silently |
  | Jar checksum mismatch | exit 1 | exit 1 |
  | ktfmt parse/runtime failure (no file list) | exit 1 | exit 1 |

- File discovery: with no file arguments the wrapper checks every `.kt` under
  the root except `build/`, `.git/`, `.gradle/`, `.ktfmt-cache/` and
  `node_modules/` — new modules are covered automatically.
- Adoption path: run STRICT on CHANGED files (`CLIPFORGE_KTFMT_STRICT=1
  bash quality/ktfmt_check.sh <root> $(git diff --name-only -- '*.kt')`),
  or format a module with `java -cp <cache> com.facebook.ktfmt.cli.Main
  --kotlinlang-style <files>` in a dedicated commit.

## Module dependency rules (depCheck)

```
core-model -> (none)                       pure Kotlin, no Android
core-ui    -> core-model
media      -> core-model                   no Compose/View (archCheck)
data       -> core-model
feature    -> core-model, core-ui, media   NOT :data (Phase 2 WP1)
app        -> everything (composition root)
```

Changing the graph requires updating this file, `documents/ARCHITECTURE.md` and
the `allowedDeps` table in the root `build.gradle.kts` together.

## Known environment quirks (documented for the next engineer)

- Maven Central and the Gradle Plugin Portal rate-limit this environment
  (HTTP 429); the Tencent mirror serves the same artifacts and is the default
  for `ktfmt_check.sh`. The mirror itself intermittently 429s/404s on first
  hit; the wrapper retries with backoff and then follows the failure policy
  above (advisory: skip loudly; strict: fail).
- Correction (2026-12-30): an earlier note here claimed that bash 5.2
  mis-handles multi-positional-parameter function calls inside command
  substitution under `set -u`. Checked on bash 5.2.37 — it does not; both
  `$(f a b)` and the wrapper's `while read` loop behave correctly. The
  single-string `path|version|name|sha256` spec stays because it is simple,
  not as a workaround.
