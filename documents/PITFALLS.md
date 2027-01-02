# ClipForge — pitfalls

Recurring mistakes and the invariants earlier fixes established. Each entry: the mistake, the
guard to apply.

## Compose / Kotlin compile

- **Icon properties cannot be written fully qualified.** `androidx.compose.material.icons.outlined.Movie`
  does not resolve: the icons are extension properties on `Icons.Outlined`. Import the icon and
  write `Icons.Outlined.Movie`.
- **A file with one class-like declaration must carry its name.** Detekt's `MatchingDeclarationName`
  fires when a file holding many functions also holds a single `enum`/`class` (e.g. `AddTarget`
  inside `EditorToolStrip.kt`). Give the type its own file.
- **`Modifier.weight` needs the scope.** A helper that applies `weight(1f)` must be a
  `RowScope`/`ColumnScope` extension or take the modifier from a caller inside the scope; a plain
  `@Composable () -> Unit` grid-row lambda cannot offer `weight` to its children.

## Layout invariants

- **Never give a bottom row a content-driven height.** The preview is stable only because every
  row below it is fixed (`EditorLayout`). A `heightIn(min = …)` on a sheet inside the zone pushes
  the strip off-screen on short phones — size the zone, let the sheet take what is left.
- **One table for tool ownership.** Adding a tool to a clip kind goes through
  `EditorToolCatalog`; the strip, the "More" grid and the clip-only rule all read it. A second
  `when (kind)` elsewhere silently diverges.
- **Build transform edits on the sampled transform.** `TransformPanel.live()` must stay a
  `current.copy(...)`; a fresh `Transform(...)` resets crop and flip (BUG-01).

## Build and test environment (this sandbox)

- Maven Central answers HTTP 429; build only in a `/tmp` copy with the Tencent mirror init
  script. Keep the delivered `settings.gradle.kts` untouched.
- Robolectric downloads `android-all` from Central too: export
  `JAVA_TOOL_OPTIONS=-Drobolectric.dependency.repo.url=<mirror>`; a "Connection reset" on the
  ~100 MB jar is transient — retry once before calling it blocked.
- `rsync --delete` of the scratch copy deletes `quality/.ktfmt-cache`; exclude it or the ktfmt
  check re-downloads its jars every run.
- ktfmt is not idempotent on an annotated function type written with fully-qualified
  names (`content: @androidx.compose.runtime.Composable (pkg.Type) -> Unit` flips between two
  layouts). Import the annotation and the type so the signature is short.
- Run Python that touches extracted archives with `python3 -I` (a planted module in the cwd
  would otherwise be imported).
