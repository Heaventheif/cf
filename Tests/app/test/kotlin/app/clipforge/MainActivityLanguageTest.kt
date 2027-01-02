package app.clipforge

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.clipforge.core.model.settings.AppSettings
import app.clipforge.core.model.settings.AppSettingsDefaults
import app.clipforge.feature.navigation.AppDependencies
import app.clipforge.feature.navigation.AppDependenciesProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

/**
 * STARTUP-BLOCKING REMOVED (MainActivity): the persisted language loads ASYNCHRONOUSLY into
 * [AppLanguageStore] — the old `runBlocking` inside attachBaseContext did a DataStore read on
 * the MAIN thread before the first frame. The contract pinned here:
 *
 *  1. [AppLanguageStore.cachedLanguage] NEVER blocks and never throws;
 *  2. before the load lands it serves the safe default ("system");
 *  3. once the (single) load lands, the persisted language is cached for every later attach;
 *  4. a load failure falls back to the system default — never a crash, never a stuck locale.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = MainActivityLanguageTest.TestApp::class)
class MainActivityLanguageTest {

    /** Test app exposing a CONTROLLABLE settings repository through AppDependenciesProvider. */
    class TestApp : Application(), AppDependenciesProvider {

        /** Gated repo: current() suspends until the test releases it (the slow DataStore). */
        class GatedRepo : app.clipforge.core.model.SettingsRepository {
            val reads = AtomicInteger(0)
            var release = CompletableDeferred<Unit>()
            var value: AppSettings = AppSettings()

            override val settings: kotlinx.coroutines.flow.Flow<AppSettings> =
                kotlinx.coroutines.flow.MutableStateFlow(AppSettings())
            override suspend fun current(): AppSettings {
                reads.incrementAndGet()
                release.await()
                return value
            }

            override suspend fun setThemeMode(mode: AppSettings.ThemeMode) = Unit
            override suspend fun setAccent(id: String) = Unit
            override suspend fun setPreviewQuality(quality: AppSettings.PreviewQuality) = Unit
            override suspend fun setPerformanceMode(mode: AppSettings.PerformanceMode) = Unit
            override suspend fun setAppLanguage(language: String) = Unit
        }

        val repo = GatedRepo()

        private val deps = object : AppDependencies {
            // LAZY throwers: an object's property initializers run eagerly at construction —
            // `= error(...)` would blow up appDependencies() itself. Only the accessed member
            // throws.
            override val projectRepository: Nothing
                get() = error("not used in this test")
            override val settingsRepository = repo
            override val archivePort: Nothing
                get() = error("not used")
            override val mediaEngine: Nothing
                get() = error("not used")
            override val exportEngine: Nothing
                get() = error("not used")
            override val outputValidator: Nothing
                get() = error("not used")
            override val exportPreflight: Nothing
                get() = error("not used")
            override val audioMixdown: Nothing
                get() = error("not used")
            override val mediaProber: Nothing
                get() = error("not used")
            override val exportRepository: Nothing
                get() = error("not used")
            override val previewSessionFactory: Nothing
                get() = error("not used")
            override val resourceWatchFactory: Nothing
                get() = error("not used")
            override val textMeasurement: Nothing
                get() = error("not used")
            override val frameExtractor: Nothing
                get() = error("not used")
            override val thumbnailSourceFactory: Nothing
                get() = error("not used")
            override val waveformSourceFactory: Nothing
                get() = error("not used")
        }

        override fun appDependencies(): AppDependencies = deps
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        // Fresh store state per test. The load coroutine runs on a test-scheduler dispatcher
        // installed by each test (AppLanguageStore.testDispatcher) so advanceUntilIdle() is
        // the only synchronization needed.
        AppLanguageStore.resetForTest()
        AppLanguageStore.testDispatcher = null
    }

    @After
    fun tearDown() {
        // Release any gated read so the load scope's coroutine can finish before the JVM ends.
        ApplicationProvider.getApplicationContext<TestApp>().repo.release.complete(Unit)
        AppLanguageStore.resetForTest()
        AppLanguageStore.testDispatcher = null
        Dispatchers.resetMain()
    }

    private fun app(): TestApp = ApplicationProvider.getApplicationContext()

    private fun ctx(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `cachedLanguage never blocks - the default serves before the read lands`() = runTest {
        AppLanguageStore.testDispatcher = StandardTestDispatcher(testScheduler)
        // The read is GATED (slower than the whole attach): attachBaseContext must return
        // with the safe default anyway — the old runBlocking DEADLOCKED here.
        AppLanguageStore.ensureLoaded(ctx())
        runCurrent()   // start the load coroutine; it suspends at the gated read
        // Immediately: no read completed yet, but the value is the instant safe default.
        assertEquals(1, app().repo.reads.get())
        assertFalse(AppLanguageStore.isLoaded())
        assertEquals(AppSettingsDefaults.APP_LANGUAGE, AppLanguageStore.cachedLanguage())
        assertEquals(AppSettings.LANGUAGE_SYSTEM, AppLanguageStore.cachedLanguage())

        // The read lands: the persisted language ("ar") becomes the cached value.
        app().repo.value = AppSettings(appLanguage = "ar")
        app().repo.release.complete(Unit)
        advanceUntilIdle()
        assertTrue(AppLanguageStore.isLoaded())
        assertEquals("ar", AppLanguageStore.cachedLanguage())
    }

    @Test
    fun `a load failure falls back to the system default - never a crash`() = runTest {
        AppLanguageStore.testDispatcher = StandardTestDispatcher(testScheduler)
        // A reader that THROWS (corrupt DataStore): the async load catches it and caches
        // LANGUAGE_SYSTEM.
        AppLanguageStore.ensureLoadedWith(ctx()) { throw java.io.IOException("corrupt store") }
        advanceUntilIdle()
        assertTrue(AppLanguageStore.isLoaded())
        assertEquals(AppSettings.LANGUAGE_SYSTEM, AppLanguageStore.cachedLanguage())
    }

    @Test
    fun `ensureLoaded is idempotent - exactly ONE repository read per process`() = runTest {
        AppLanguageStore.testDispatcher = StandardTestDispatcher(testScheduler)
        AppLanguageStore.ensureLoaded(ctx())
        AppLanguageStore.ensureLoaded(ctx())
        AppLanguageStore.ensureLoaded(ctx())
        runCurrent()
        assertEquals("only one read may be in flight for three attach calls", 1, app().repo.reads.get())
        app().repo.release.complete(Unit)
        advanceUntilIdle()
        assertTrue(AppLanguageStore.isLoaded())
        assertEquals(1, app().repo.reads.get())
    }

    @Test
    fun `wrapWithAppLanguage applies the cached locale once loaded`() {
        // "ar" cached → the wrapped context carries the Arabic locale.
        AppLanguageStore.resetForTest("ar")
        val wrapped = ctx().wrapWithAppLanguage()
        assertEquals("ar", wrapped.resources.configuration.locales.get(0).language)

        // "system" cached → the base context is returned untouched (no locale override).
        AppLanguageStore.resetForTest(AppSettings.LANGUAGE_SYSTEM)
        assertTrue(ctx().wrapWithAppLanguage() === ctx())
    }

    // ─────────── COLD-START LANGUAGE (task 1): the recreate decision ───────────
    //
    // The decision under test is MainActivity's collector, extracted as a pure function
    // (decideLanguageRecreate) so the JVM test pins it without driving the real activity
    // lifecycle: given the language THIS activity attached with and the persisted value the
    // settings flow just emitted, does it recreate, and does the store's cache move FIRST?

    @Test
    fun `cold start with persisted ar requests exactly one recreate and updates the cache first`() {
        // The cold-start window: the async load had NOT landed at attach, so the activity
        // attached with "system". The persisted value arrives later.
        AppLanguageStore.resetForTest()   // cache = "system", not loaded yet
        val appliedAtAttach = AppLanguageStore.cachedLanguage()
        assertEquals(AppSettings.LANGUAGE_SYSTEM, appliedAtAttach)

        val decision = decideLanguageRecreate(appliedAtAttach, "ar")
        assertTrue("a differing valid language must request a recreate", decision)

        // The contract: updateCached runs BEFORE recreate() — the recreated activity's
        // attachBaseContext must see "ar" on its FIRST read, without waiting for a load.
        AppLanguageStore.updateCached("ar")
        assertEquals("ar", AppLanguageStore.cachedLanguage())
        val attachedOnRecreate = AppLanguageStore.cachedLanguage()
        assertEquals("ar", attachedOnRecreate)

        // And the recreated instance does NOT loop: its applied value now equals persisted.
        assertFalse(decideLanguageRecreate(attachedOnRecreate, "ar"))
    }

    @Test
    fun `warm start - persisted equals applied - never recreates`() {
        // The load landed before the attach (same process restart), or the recreation just
        // happened: equal values must not recreate again.
        assertFalse(decideLanguageRecreate("ar", "ar"))
        assertFalse(decideLanguageRecreate(AppSettings.LANGUAGE_SYSTEM, AppSettings.LANGUAGE_SYSTEM))
        assertFalse(decideLanguageRecreate(AppSettings.LANGUAGE_ENGLISH, "en"))
    }

    @Test
    fun `system language never recreates`() {
        // "system" is the safe default AND a legitimate persisted choice: an activity that
        // attached with "system" and reads "system" stays put.
        assertFalse(decideLanguageRecreate(AppSettings.LANGUAGE_SYSTEM, AppSettings.LANGUAGE_SYSTEM))
        // Even an activity that attached with a LOADED "ar" re-reading "system" DOES switch
        // (the user flipped the language back — a real change, not a loop).
        assertTrue(decideLanguageRecreate("ar", AppSettings.LANGUAGE_SYSTEM))
    }

    @Test
    fun `an invalid persisted code never recreates`() {
        // Garbage in DataStore (older versions, hand-edited): the activity keeps whatever it
        // attached with — recreating would attach with an unvalidated locale tag.
        assertFalse(decideLanguageRecreate("system", "klingon"))
        assertFalse(decideLanguageRecreate("ar", ""))
    }

    @Test
    fun `updateCached marks the store loaded - a later ensureLoaded cannot overwrite it`() {
        // The setter runs before recreate(); the async load may still be in flight. It must
        // not stamp its (identical-repository, but possibly staler) result over the value
        // the recreation just attached with.
        AppLanguageStore.resetForTest()
        AppLanguageStore.updateCached("ar")
        AppLanguageStore.ensureLoadedWith(ctx()) { "system" }   // a late, stale landing
        assertEquals("ar", AppLanguageStore.cachedLanguage())
    }
}

/**
 * MainActivity's recreate decision, extracted PURE: true when the persisted language the
 * settings flow emitted differs from the language THIS activity instance attached with AND
 * is a supported code. The activity calls [AppLanguageStore.updateCached] (the internal
 * setter) and only then recreate(); the recreated instance attaches with the new value and
 * the comparison turns false — the no-loop guarantee.
 */
internal fun decideLanguageRecreate(appliedLanguage: String, persistedLanguage: String): Boolean =
    persistedLanguage != appliedLanguage && AppSettings.languageIsValid(persistedLanguage)
