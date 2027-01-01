package app.clipforge.feature.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import app.clipforge.feature.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import app.clipforge.core.model.export.ExportSettings

/** Foreground export service: survives Activity destruction. */
class ExportService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // EVERY path below can end in stopSelf().

        // P3.14 duplicate-start guard: a second (non-cancel) start intent while an export is
        // RUNNING must NOT overwrite the live progress notification with "Preparing export"
        // (startAsForeground's fresh notification) nor launch a duplicate terminal-notification
        // waiter. The service simply stays foreground for the FIRST export — the caller's
        // intent is already covered by the running job.
        val isDuplicateStart = intent?.action != ACTION_CANCEL &&
            exportRepository().state.value.state == ExportRepository.State.RUNNING
        if (isDuplicateStart) {
            // Re-assert foreground on the EXISTING notification id (no "Preparing" overwrite),
            // then do nothing further — the first start's waiter owns the terminal sequence.
            startAsForegroundPreservingProgress()
            return START_NOT_STICKY
        }

        startAsForeground()

        // Handle cancel BEFORE the projectId check — the notification's cancel action
        // carries no EXTRA_PROJECT_ID.
        if (intent?.action == ACTION_CANCEL) {
            val repository = exportRepository()
            // P4.19 (race-closed): whether an export is being cancelled must be decided
            // BEFORE repository.cancel() — the export coroutine can land its RUNNING→CANCELLED
            // transition on another thread at ANY moment after cancel(); a post-cancel read
            // would then see CANCELLED, mistake it for a STALE cancel and silently drop the
            // cancellation notification. The pre-cancel snapshot is deterministic: RUNNING
            // here means the export was still live when the user hit cancel.
            val wasRunning = repository.state.value.state == ExportRepository.State.RUNNING
            repository.cancel()
            // P4.19: the cancellation notification is posted SYNCHRONOUSLY, BEFORE any
            // stopForeground()/stopSelf() — the old code launched a waiter coroutine and then
            // stopped the service on the spot, so onDestroy() cancelled the scope BEFORE the
            // waiter could post: the cancellation notification was silently discarded on every
            // notification-cancel. Posting inline means service destruction can never race the
            // notification away; a stale cancel action (nothing running) posts nothing.
            postCancellationNotification(repository, wasRunning)
            // The service was promoted to foreground ABOVE (the 5s startForeground
            // obligation); stopping must REMOVE the foreground notification too —
            // stopSelf() alone leaves the "exporting" notification stuck on screen
            // for a cancelled export. This runs strictly AFTER the terminal post.
            stopForeground(STOP_FOREGROUND_REMOVE)
            // With the start id: a newer start intent in the queue keeps the service alive.
            stopSelf(startId)
            return START_NOT_STICKY
        }

        val projectId = intent?.getStringExtra(EXTRA_PROJECT_ID)
        val settings = app.clipforge.core.model.export.ExportSettings.parse(
            intent?.getStringExtra(EXTRA_RESOLUTION),
            intent?.getStringExtra(EXTRA_FPS),
            intent?.getStringExtra(EXTRA_QUALITY),
            intent?.getStringExtra(EXTRA_CODEC),
            intent?.getStringExtra(EXTRA_AUDIO_FORMAT),
            customWidth = intent?.getIntExtra(EXTRA_CUSTOM_WIDTH, -1)?.takeIf { it > 0 },
            customHeight = intent?.getIntExtra(EXTRA_CUSTOM_HEIGHT, -1)?.takeIf { it > 0 },
        )
        if (projectId == null) {
            // Already foreground (above) — stopping here is now legal, WITH
            // the notification removed (same rule as the cancel path).
            stopForeground(STOP_FOREGROUND_REMOVE)
            // With the start id: a newer start intent in the queue keeps the service alive.
            stopSelf(startId)
            return START_NOT_STICKY
        }

        // Per-run reset, at the START of each EXPORT LAUNCH (never on ACTION_CANCEL): a
        // REUSED service instance (Android keeps it alive after stopSelf() until onDestroy)
        // would otherwise never post again — the stale exactly-once gate from the previous
        // run swallowed the next run's terminal notification. Arming at launch (not at the
        // previous run's tail) also removes the race where a fast second export checks the
        // gate before the first waiter re-arms it. The OLD unconditional position (before
        // the ACTION_CANCEL branch) let a SECOND cancel tap — arriving while the export
        // coroutine was still unwinding — re-arm the gate mid-run, and the completion
        // waiter + this cancel path then BOTH passed it: duplicate terminal notifications.
        resetTerminalGate()

        scope.launch {
            val repository = exportRepository()
            // launchExport assigns exportJob so cancel() (notification or screen) actually cancels the
            // running export.
            repository.launchExport(projectId, settings) { finished, total, message ->
                updateNotification(finished, total, message)
            }.join()
            // A REFUSED double-launch (a second start intent while an export is already running) returns
            // an already-cancelled job whose join() completes immediately — stopping here would kill the
            // foreground notification while the FIRST export is still encoding (no foreground protection,
            // no way to cancel).
            if (repository.state.value.state == ExportRepository.State.RUNNING) {
                repository.state.first { it.state != ExportRepository.State.RUNNING }
            }
            // P4.19: the terminal notification goes through the EXACTLY-ONCE gate — the
            // notification-cancel path (onStartCommand) and this waiter can BOTH observe the
            // terminal state (the cancel intent arrives while the export coroutine is landing
            // its CANCELLED transition), and two posters meant duplicate terminal
            // notifications. Whichever wins, the service stops only AFTER the post.
            postExportTerminalOnce(repository.state.value)
            stopForeground(STOP_FOREGROUND_REMOVE)
            // With the start id: a newer start intent in the queue keeps the service alive.
            stopSelf(startId)
            onWaiterFinishedForTest?.invoke()
        }
        return START_NOT_STICKY
    }

    /** Arms the exactly-once terminal gate for THIS export run (see onStartCommand). */
    private fun resetTerminalGate() {
        terminalPosted.set(false)
        // A reused service instance must not let export #1's throttle timestamps suppress
        // export #2's first progress notification.
        lastNotifyMs = 0L
        lastNotifyPercent = -1
    }

    /**
     * P4.19: posts the CANCELLATION terminal notification, exactly once, SYNCHRONOUSLY —
     * called on the notification-cancel path where the service is about to be destroyed.
     * Posting inline (not in the service scope) is the whole point: the old waiter coroutine
     * was cancelled by onDestroy() before it could post, silently discarding the
     * notification. [wasRunning] is the PRE-CANCEL snapshot taken by onStartCommand (a
     * post-cancel read races the export coroutine's RUNNING→CANCELLED transition and would
     * mistake a live cancellation for a stale action). A terminal state that was not running
     * at cancel time IS a stale cancel action (the export already ended and its terminal
     * notification already went out from the instance that ran it) — re-posting would
     * duplicate it, so nothing is posted.
     */
    private fun postCancellationNotification(repository: ExportRepository, wasRunning: Boolean) {
        if (!wasRunning) return   // nothing being cancelled
        // compareAndSet: the notification-cancel path (Main) and the waiter (Default) can
        // BOTH reach here around the same terminal transition — only one poster wins.
        if (!terminalPosted.compareAndSet(false, true)) return
        postTerminalNotification(
            repository.state.value.copy(state = ExportRepository.State.CANCELLED, message = "Export cancelled"),
        )
    }

    /**
     * P4.19: posts the export's OWN terminal notification, exactly once — the waiter path
     * after the export job lands COMPLETED/FAILED/CANCELLED. The [terminalPosted] gate means
     * the cancel path and this waiter can never BOTH post for the same export (duplicate
     * terminal notifications); the stop calls run strictly AFTER the post.
     */
    private fun postExportTerminalOnce(state: ExportRepository.ExportState) {
        // Atomic check-and-set: the cancel path (Main thread) and this waiter (Default
        // dispatcher) race on the same terminal transition — compareAndSet makes the
        // exactly-once guarantee real (the old @Volatile check-then-set allowed duplicates).
        if (!terminalPosted.compareAndSet(false, true)) return
        postTerminalNotification(state)
    }

    /** Set by the terminal posters; a second terminal post is a no-op (P4.19). */
    private val terminalPosted = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Test seam: signalled after the start-waiter has posted/handled its terminal state. */
    @Volatile internal var onWaiterFinishedForTest: (() -> Unit)? = null

    private fun startAsForeground() {
        val notification = buildProgressNotification(0, 0, getString(R.string.preparing_export))
        // minSdk 36: the media-processing foreground service type (declared in the manifest as
        // mediaProcessing) is REQUIRED on every startForeground call.
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING,
        )
    }

    /**
     * P3.14 duplicate-start path: re-asserts foreground service state WITHOUT stomping the
     * live notification — the notification is rebuilt from the CURRENT export progress
     * (message + fractions), never reset to "Preparing export".
     */
    private fun startAsForegroundPreservingProgress() {
        val s = exportRepository().state.value
        val notification = buildProgressNotification(
            (s.progress * 1000).toInt().coerceAtLeast(0),
            1000,
            s.message.ifBlank { getString(R.string.preparing_export) },
        )
        startForeground(
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING,
        )
    }

    /**
     * The service is Android-constructed (no constructor injection), so it resolves the app's
     * dependency graph through the Application, which implements [AppDependenciesProvider]. The
     * ONE ExportRepository instance comes from the composition root (Phase 1.2) — no static
     * singleton lookup anymore.
     */
    private fun exportRepository(): ExportRepository {
        val deps = (application as? app.clipforge.feature.navigation.AppDependenciesProvider)
            ?.appDependencies()
            // Unit tests / previews without the app graph: a stub provider is impossible, so fail LOUDLY
            // here instead of silently using a second repository instance.
            ?: error("ExportService requires the Application to implement AppDependenciesProvider")
        return deps.exportRepository
    }

    // @Volatile: read/written from the export coroutine while the service's main-thread
    // callbacks observe. Reset per launch in resetTerminalGate() (see onStartCommand).
    @Volatile private var lastNotifyMs = 0L
    @Volatile private var lastNotifyPercent = -1

    /**
     * Progress callbacks stay throttled (1 s / 1 % steps); explicit forced updates (terminal
     * state, stage changes) always go through.
     */
    private fun updateNotification(
        finished: Int,
        total: Int,
        message: String,
        force: Boolean = false,
    ) {
        // Hard throttle (device log: a notify every ~35 ms -> "Package enqueue rate ... Shedding"):
        // at most one update per second, or when the stage changes (total/finished jump).
        val now = android.os.SystemClock.elapsedRealtime()
        val percent = if (total > 0) finished * 100 / total else -1
        if (!force && now - lastNotifyMs < 1000L) return
        if (!force && percent == lastNotifyPercent) return
        lastNotifyMs = now
        lastNotifyPercent = percent
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildProgressNotification(finished, total, message))
    }

    /**
     * The terminal status as a NORMAL (non-ongoing, dismissible) notification — survives the
     * foreground notification's removal and informs a user who left the app that the export
     * completed/failed/was cancelled.
     */
    private fun postTerminalNotification(state: ExportRepository.ExportState) {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val title = when (state.state) {
            ExportRepository.State.COMPLETED -> getString(R.string.export_complete)
            ExportRepository.State.FAILED -> getString(R.string.export_failed)
            ExportRepository.State.CANCELLED -> getString(R.string.export_cancelled)
            else -> getString(R.string.export_notification_title)
        }
        val text = listOfNotNull(
            state.message.takeIf { it.isNotBlank() },
            state.errorReason,
        ).joinToString(" ").ifBlank { title }
        ensureChannel()
        manager.notify(
            TERMINAL_NOTIFICATION_ID,
            NotificationCompat.Builder(this, CHANNEL_PROGRESS)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .build(),
        )
    }

    private fun buildProgressNotification(finished: Int, total: Int, message: String): Notification {
        ensureChannel()
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, ExportService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(getString(R.string.export_notification_title))
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(total.coerceAtLeast(1), finished, total == 0)
            .addAction(android.R.drawable.ic_delete, getString(R.string.export_cancel), cancelIntent)
            .build()
    }

    private fun ensureChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PROGRESS,
                getString(R.string.export_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            )
        )
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PROJECT_ID = "project_id"
        const val EXTRA_RESOLUTION = "resolution"
        const val EXTRA_FPS = "fps"
        const val EXTRA_QUALITY = "quality"
        const val EXTRA_CODEC = "codec"
        const val EXTRA_AUDIO_FORMAT = "audio_format"
        const val EXTRA_CUSTOM_WIDTH = "custom_width"
        const val EXTRA_CUSTOM_HEIGHT = "custom_height"
        const val ACTION_CANCEL = "app.clipforge.export.CANCEL"
        const val NOTIFICATION_ID = 1001
        /**
         * The separate TERMINAL notification id — never clashes with the ongoing progress notification
         * (1001).
         */
        const val TERMINAL_NOTIFICATION_ID = 1002
        const val CHANNEL_PROGRESS = "export_progress"

        fun start(
            context: Context,
            projectId: String,
            resolution: String = "${app.clipforge.core.model.export.ExportSettings.DEFAULT_SHORT_SIDE}p",
            fps: String = "Auto",
            quality: String = app.clipforge.core.model.export.ExportSettings.DEFAULT_QUALITY.label,
            codec: String = "H.264",
            audioFormat: String = "MP4",
            customWidth: Int? = null,
            customHeight: Int? = null,
        ) {
            context.startForegroundService(
                Intent(context, ExportService::class.java)
                    .putExtra(EXTRA_PROJECT_ID, projectId)
                    .putExtra(EXTRA_RESOLUTION, resolution)
                    .putExtra(EXTRA_FPS, fps)
                    .putExtra(EXTRA_QUALITY, quality)
                    .putExtra(EXTRA_CODEC, codec)
                    .putExtra(EXTRA_AUDIO_FORMAT, audioFormat)
                    .apply {
                        customWidth?.let { putExtra(EXTRA_CUSTOM_WIDTH, it) }
                        customHeight?.let { putExtra(EXTRA_CUSTOM_HEIGHT, it) }
                    }
            )
        }
    }
}
