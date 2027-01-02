package app.clipforge.feature.settings

import android.app.Application
import app.clipforge.core.model.SettingsRepository
import app.clipforge.core.model.settings.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.concurrent.atomic.AtomicInteger

/**
 * P3.14: setAppLanguage(code, onSaved) — the recreate() callback must run STRICTLY AFTER the
 * repository write completes (the old fire-and-forget variant let the activity recreate before
 * the DataStore write landed — attachBaseContext re-read the OLD locale).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SettingsViewModelLanguageRaceTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** Recording fake: setAppLanguage suspends until released (simulating the disk write). */
    private class GatedRepo : SettingsRepository {
        override val settings: Flow<AppSettings> = MutableStateFlow(AppSettings())
        override suspend fun current(): AppSettings = AppSettings()
        override suspend fun setThemeMode(mode: AppSettings.ThemeMode) {}
        override suspend fun setAccent(id: String) {}
        override suspend fun setPreviewQuality(quality: AppSettings.PreviewQuality) {}
        override suspend fun setPerformanceMode(mode: AppSettings.PerformanceMode) {}
        override suspend fun setAppLanguage(language: String) {
            writes.incrementAndGet()
            release.await()   // the (arbitrarily slow) DataStore write
        }

        val writes = AtomicInteger(0)
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
    }

    @Test
    fun `onSaved runs only after the repository write completed`() = runTest(dispatcher) {
        val repo = GatedRepo()
        val app = RuntimeEnvironment.getApplication() as Application
        val viewModel = SettingsViewModel(app, repo)

        val events = mutableListOf<String>()
        val job = viewModel.setAppLanguage("ar") { events.add("recreate") }
        dispatcher.scheduler.advanceUntilIdle()   // run up to (and into) the gated write

        // The write is in flight and NOT yet completed: the recreate callback has NOT run.
        assertEquals(1, repo.writes.get())
        assertTrue("recreate must not run before the write finishes", events.isEmpty())

        repo.release.complete(Unit)   // the DataStore write finishes
        job.join()

        assertEquals(listOf("recreate"), events)   // exactly one recreate, AFTER the write
    }

    @Test
    fun `the write runs before the callback in a fast repo too`() = runTest(dispatcher) {
        // ONE shared event list — the fake writes "write", the VM callback writes "recreate".
        val events = mutableListOf<String>()
        val repo = object : SettingsRepository {
            override val settings: Flow<AppSettings> = MutableStateFlow(AppSettings())
            override suspend fun current(): AppSettings = AppSettings()
            override suspend fun setThemeMode(mode: AppSettings.ThemeMode) {}
            override suspend fun setAccent(id: String) {}
            override suspend fun setPreviewQuality(quality: AppSettings.PreviewQuality) {}
            override suspend fun setPerformanceMode(mode: AppSettings.PerformanceMode) {}
            override suspend fun setAppLanguage(language: String) {
                events.add("write")
            }
        }
        val app = RuntimeEnvironment.getApplication() as Application
        val viewModel = SettingsViewModel(app, repo)

        val job = viewModel.setAppLanguage("en") { events.add("recreate") }
        job.join()

        assertEquals(listOf("write", "recreate"), events)
        assertTrue(events.indexOf("write") < events.indexOf("recreate"))
    }
}
