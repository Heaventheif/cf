package app.clipforge

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.clipforge.core.ui.theme.ClipForgeTheme
import app.clipforge.core.ui.theme.ThemeMode
import app.clipforge.core.model.settings.AppSettings
import app.clipforge.core.model.settings.AppSettingsDefaults
import app.clipforge.feature.navigation.ClipForgeNavHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    /**
     * Applies the persisted UI language before the view hierarchy exists. The language the
     * attach ACTUALLY applied is remembered (see [appliedLanguage]) so the onCreate collector
     * below only recreates when the PERSISTED language differs from it (cold start with a
     * non-system language) — never on warm starts (equal values) and never in a loop.
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase.wrapWithAppLanguage())
        appliedLanguage = AppLanguageStore.cachedLanguage()
    }

    /**
     * COLD-START LANGUAGE (task 1): the language THIS activity instance attached with. The
     * async store often still holds "system" at the first attach (the DataStore read has not
     * landed); when it later resolves to "ar", the onCreate collector compares against THIS
     * value, updates the store's cache FIRST (so the recreation attaches with the right
     * locale) and recreates exactly ONCE.
     */
    private var appliedLanguage: String = AppSettingsDefaults.APP_LANGUAGE

    /**
     * POST_NOTIFICATIONS is declared in the manifest but must be REQUESTED at runtime (it is a
     * runtime permission on every API level we support — minSdk 36) — without it the export
     * foreground notification (progress + cancel) is invisible, leaving the user no way to see
     * progress or cancel outside the app.
     */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Granted or not: the export screen shows its own banner when missing.
        }

    private var requestedNotificationPermissionThisSession = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // Fast, simple splash via SplashScreen API (must be called before super.onCreate).
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        // Survives recreation (language change, rotation) so a denial is not re-prompted.
        requestedNotificationPermissionThisSession =
            savedInstanceState?.getBoolean(STATE_NOTIFICATION_ASKED) == true
        // COLD-START LANGUAGE FLASH: the language store loads ASYNCHRONOUSLY (attachBaseContext
        // kicked it off), so frame 1 used to draw in the SYSTEM locale and visibly recreate()
        // once the persisted value landed. Hold the system splash until the load completes —
        // bounded, so a stalled DataStore read can never stick the splash forever.
        val splashEnteredAtMs = android.os.SystemClock.uptimeMillis()
        // The same hold covers the THEME: the first frame used to be composed with the default
        // theme and accent before DataStore answered, so a dark-mode user saw a light flash.
        // Bounded like the language hold, so a stalled read can never stick the splash forever.
        val settingsLoaded = androidx.compose.runtime.mutableStateOf(false)
        splash.setKeepOnScreenCondition {
            (!AppLanguageStore.isLoaded() || !settingsLoaded.value) &&
                android.os.SystemClock.uptimeMillis() - splashEnteredAtMs <= LANGUAGE_SPLASH_MAX_MS
        }
        maybeRequestNotificationPermission()
        // P3.14 DI consistency: the SINGLE settings repository instance from the app's
        // composition root — ServiceLocator.settings(...) built a SECOND one here (two
        // DataStore instances raced their writes; Settings toggles could be overwritten).
        val settingsRepo = (application as app.clipforge.feature.navigation.AppDependenciesProvider)
            .appDependencies().settingsRepository
        // COLD-START LANGUAGE (task 1): while the activity is started, watch the PERSISTED
        // language. When it differs from the language THIS instance attached with (the async
        // store had not loaded yet at attach time), update the store's cache FIRST — the
        // recreated activity's attachBaseContext then wraps the right locale — and recreate
        // exactly once. Equal values (warm starts, "system") never recreate, so there is no
        // loop; the collector is lifecycle-scoped, so it stops before STOPPED and cannot
        // fire after the recreation replaces this instance.
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingsRepo.settings
                    .map { it.appLanguage }
                    .distinctUntilChanged()
                    .collect { persisted ->
                        if (persisted != appliedLanguage && AppSettings.languageIsValid(persisted)) {
                            AppLanguageStore.updateCached(persisted)
                            appliedLanguage = persisted
                            recreate()
                        }
                    }
            }
        }
        setContent {
            // Theme mode + accent chosen in Settings were never applied — the theme
            // was created with defaults (AUTO / emerald) so toggling dark mode or the accent did nothing
            // outside the Settings screen itself. null until the persisted settings arrive: nothing
            // is composed with a guessed theme (the splash still covers the window).
            val settings by androidx.compose.runtime.produceState<AppSettings?>(initialValue = null) {
                settingsRepo.settings.collect { value = it }
            }
            val current = settings
            androidx.compose.runtime.SideEffect { settingsLoaded.value = current != null }
            if (current == null) {
                androidx.compose.foundation.layout.Box(
                    modifier = androidx.compose.ui.Modifier.fillMaxSize()
                        .background(androidx.compose.ui.graphics.Color.Black),
                )
                return@setContent
            }
            ClipForgeTheme(
                themeMode = ThemeMode.entries.firstOrNull { it.name == current.themeMode.name }
                    ?: ThemeMode.AUTO,
                accentId = current.accentId,
            ) {
                // The composition root (Application) supplies the dependency graph to the navigation tree.
                ClipForgeNavHost(
                    deps = (application as app.clipforge.feature.navigation.AppDependenciesProvider)
                        .appDependencies(),
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_NOTIFICATION_ASKED, requestedNotificationPermissionThisSession)
    }

    override fun onResume() {
        super.onResume()
        // Re-check on resume (not only onCreate): returning from Settings after the user flipped the
        // toggle there should not re-prompt, but a fresh install restored mid-flow still gets its one
        // request.
        maybeRequestNotificationPermission()
    }

    private fun maybeRequestNotificationPermission() {
        // minSdk 36: POST_NOTIFICATIONS is a runtime permission on every supported device —
        // no API-level gate remains.
        if (!requestedNotificationPermissionThisSession) {
            val permission = android.Manifest.permission.POST_NOTIFICATIONS
            val granted = checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED
            // shouldShowRequestPermissionRationale() = false BEFORE the first denial too; the
            // once-per-session flag handles the first ask and stops the loop after any denial.
            if (!granted) {
                requestedNotificationPermissionThisSession = true
                notificationPermissionLauncher.launch(permission)
            }
        }
    }
}

private const val STATE_NOTIFICATION_ASKED = "notification_permission_asked"

/** Upper bound on holding the cold-start splash for the async language load (ms). */
private const val LANGUAGE_SPLASH_MAX_MS = 200L

/**
 * Reads the persisted language ONCE per process and wraps the context.
 *
 * STARTUP BLOCKING REMOVED: the old implementation `runBlocking`'d the DataStore read inside
 * attachBaseContext — a disk read on the MAIN thread before the first frame (an ANR risk, and
 * the single largest start-up stall on slow storage). The language now loads ASYNCHRONOUSLY
 * into [AppLanguageStore]:
 *
 *  - the FIRST activity attach of the process wraps with the last known language (the in-memory
 *    cache — same process restarts start warm; cold start falls back to the system locale for
 *    the first frame);
 *  - when the async read lands, every activity attach from then on wraps with the PERSISTED
 *    language (the Settings screen already recreates the activity after a language change, so
 *    the switch applies without a restart loop);
 *  - load failures fall back to [AppSettings.LANGUAGE_SYSTEM] (the system default) — never a
 *    crash, never a stuck locale.
 *
 * P3.14 (kept): resolves the SAME repository instance from the composition root — no second
 * DataStore racing settings writes.
 */
internal fun Context.wrapWithAppLanguage(): Context {
    AppLanguageStore.ensureLoaded(applicationContext)
    val language = AppLanguageStore.cachedLanguage()
    if (language == AppSettings.LANGUAGE_SYSTEM) return this

    val locale = android.os.LocaleList.forLanguageTags(language).get(0)
        ?: return this
    val config = Configuration(resources.configuration).apply {
        setLocale(locale)
    }
    return createConfigurationContext(config)
}

/**
 * The process-wide, ASYNC language cache. [ensureLoaded] launches ONE load per process
 * (idempotent, thread-safe); until the first load lands, [cachedLanguage] serves the
 * in-memory default ([AppSettingsDefaults.APP_LANGUAGE] — "system"), which applies the
 * system locale.
 */
internal object AppLanguageStore {

    @Volatile
    private var loaded = false

    @Volatile
    private var language: String = AppSettingsDefaults.APP_LANGUAGE

    private val loadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The read the load performs — production reads the settings repository; tests inject. */
    @Volatile
    internal var read: (suspend () -> String)? = null

    /** Dispatcher for the one-shot load; production uses the IO scope, tests inject a TestDispatcher. */
    @Volatile
    internal var testDispatcher: kotlinx.coroutines.CoroutineDispatcher? = null

    /**
     * The IN-FLIGHT (or completed) load. Idempotency must cover the WINDOW while the read is
     * still running: the old guard only checked `loaded` (set AFTER the read lands), so every
     * activity attach during a slow first read launched ANOTHER repository read — the
     * "exactly ONE repository read per process" contract was broken on quick re-attaches
     * (rotation, recreation) until the first read completed.
     */
    private var loadJob: kotlinx.coroutines.Job? = null

    /** Starts the one-shot async load if it has not run yet. Safe to call from any thread. */
    fun ensureLoaded(appContext: Context) {
        ensureLoadedWith(appContext) {
            (appContext as app.clipforge.feature.navigation.AppDependenciesProvider)
                .appDependencies().settingsRepository.current().appLanguage
        }
    }

    /** [ensureLoaded] with an injectable read (the test seam). */
    internal fun ensureLoadedWith(@Suppress("UNUSED_PARAMETER") appContext: Context, reader: suspend () -> String) {
        synchronized(this) {
            if (loaded || loadJob?.isActive == true) return
            read = reader
            val scope = testDispatcher?.let { CoroutineScope(SupervisorJob() + it) } ?: loadScope
            loadJob = scope.launch {
                language = runCatching { reader() }
                    .getOrDefault(AppSettings.LANGUAGE_SYSTEM)
                loaded = true
            }
        }
    }

    /**
     * The best-known language RIGHT NOW: the persisted value once loaded, else the safe
     * default ("system"). Never blocks.
     */
    fun cachedLanguage(): String = language

    /**
     * COLD-START LANGUAGE (task 1): updates the cached language BEFORE the activity
     * recreates, so the recreated instance's attachBaseContext wraps the RIGHT locale on its
     * first frame (no dependence on the async load racing the recreation). MainActivity is
     * the only caller: it writes the value it just read from the settings repository, and
     * only when it differs from what THIS activity attached with — so the next attach sees a
     * matching value and no recreate loop can occur.
     *
     * Internal: production has exactly one call site; tests call it directly to pin the
     * no-loop contract.
     */
    internal fun updateCached(value: String) {
        synchronized(this) {
            language = value
            // The cache now agrees with the persisted store: a later ensureLoadedWith (only
            // possible before the process's first load) must not overwrite it with a STALE
            // read. Marking loaded also makes any subsequent ensureLoaded a no-op, which is
            // correct — the value came from the same repository the load would read.
            loaded = true
        }
    }

    /** Test seam: resets the store so a new load can be observed. */
    fun resetForTest(value: String = AppSettingsDefaults.APP_LANGUAGE) {
        synchronized(this) {
            // Cancel any in-flight load: its reader belongs to the PREVIOUS test and must
            // never stamp its result into the freshly reset state.
            loadJob?.cancel()
            loadJob = null
            loaded = false
            language = value
            read = null
        }
    }

    /** Test seam: what the load coroutine recorded (visible after the load lands). */
    fun isLoaded(): Boolean = loaded
}
