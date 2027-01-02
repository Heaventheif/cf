package app.clipforge.feature.editor

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/**
 * Phase 1.3: the editor's coroutine dispatchers, INJECTED (tests substitute
 * [kotlinx.coroutines.test.StandardTestDispatcher] for deterministic execution — no
 * Thread.sleep polling); production defaults mirror the hard-coded Dispatchers the
 * ViewModel used before.
 */
data class EditorDispatchers(
    val io: CoroutineDispatcher = Dispatchers.IO,
    val default: CoroutineDispatcher = Dispatchers.Default,
)
