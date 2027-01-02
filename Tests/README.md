# ClipForge tests

All project tests live under this folder. Module build files point their `test` (and
`:media` `androidTest`) Kotlin source sets here; nothing is kept in `src/test` or
`src/androidTest`.

## Layout

| Path | Covers |
|---|---|
| `Tests/core-model/test/kotlin` | Pure Kotlin model, commands, serialization, subtitles |
| `Tests/core-ui/test/kotlin` | Shared Compose components and theme |
| `Tests/media/test/kotlin` | Preview/export GL engine, audio, muxers, codecs |
| `Tests/media/androidTest/kotlin` | On-device GL/export instrumentation tests |
| `Tests/data/test/kotlin` | Room repository, storage, archiver, permissions |
| `Tests/feature/test/kotlin` | Editor, panels, playback, export UI flow |
| `Tests/app/test/kotlin` | Application smoke and language persistence |

## Running

Use the runner from the project root:

```bash
python3 Tests/run-tests.py                       # all JVM suites, one module at a time
python3 Tests/run-tests.py --modules data        # one module
python3 Tests/run-tests.py --tests 'app.clipforge.data.archive.ProjectArchiverTest'
python3 Tests/run-tests.py --modules feature --iterations 5 --tests '...'
python3 Tests/run-tests.py --compile-androidtest  # compile instrumentation tests only
```

The runner invokes the Gradle wrapper with `--no-daemon`, deletes the module's previous
`test-results` XML before each run so counts always come from the run just executed,
and prints `tests / failures / errors / skipped` parsed from that XML.

Environment variables `JAVA_HOME` and `ANDROID_HOME` must point at a JDK 21 and an
Android SDK with platform 36. Optional arguments `--init-script <file>` and
`--aapt2 <path>` are passed to Gradle for hosts whose native tooling differs from
x86_64 Linux (for example an aarch64 host with an ARM aapt2 binary and a Gradle init
script that selects Robolectric LEGACY graphics and disables conscrypt). Those host
workarounds are NOT required on a normal x86_64 CI host and are not checked in.

## Environment limits

- Robolectric native runtime supports Linux x86_64, macOS x86_64/aarch64 and Windows
  x86_64. On Linux aarch64 the default graphics mode fails to load; a host init script
  can set `robolectric.graphicsMode=LEGACY`, `robolectric.sqliteMode=LEGACY` and
  `robolectric.conscryptMode=OFF`. Room/SQLite tests still need the sqlite4java native
  library, which is not published for Linux aarch64, so those tests remain blocked on
  such a host and must be recorded as `BLOCKED` (environment), never as a pass.
- `Tests/media/androidTest` needs a connected device or emulator. Without one, compile
  them with `--compile-androidtest` and record them as `NOT RUN`.
