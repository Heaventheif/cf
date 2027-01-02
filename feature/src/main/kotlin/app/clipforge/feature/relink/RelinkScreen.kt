package app.clipforge.feature.relink

import android.app.Application
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.clipforge.core.model.command.RelinkSourceCommand
import app.clipforge.core.model.relink.MediaKind
import app.clipforge.core.model.relink.MissingMediaDetector
import app.clipforge.core.model.relink.MissingSource
import app.clipforge.core.model.relink.RelinkCandidate
import app.clipforge.core.ui.components.CfIconBadge
import app.clipforge.core.ui.components.CfInlineNotice
import app.clipforge.core.ui.components.CfNoticeKind
import app.clipforge.core.ui.components.CfPrimaryButton
import app.clipforge.core.ui.components.CfTonalButton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import app.clipforge.feature.R
import app.clipforge.feature.editor.lazyKeys

/**
 * Media Relinking: shown when a project opens with missing sources. Each row offers a
 * replacement pick; the project stays intact either way.
 */
class RelinkViewModel(
    application: Application,
    private val projectId: String,
    private val repository: app.clipforge.core.model.ProjectRepository,
) : AndroidViewModel(application) {

    data class UiState(
        val missing: List<MissingSource> = emptyList(),
        /** sourceRef → suggested replacement among the project's still-available sources. */
        val suggestions: Map<String, RelinkCandidate> = emptyMap(),
        val done: Boolean = false,
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val result = repository.open(projectId)
            val project = (result as? app.clipforge.core.model.OpenProjectResult.Success)?.project
            if (project == null) {
                _uiState.value = UiState(done = true)
                return@launch
            }
            // Per-source file availability checks are blocking content-resolver I/O (may hit cloud
            // providers) — run them off the main thread (EditorViewModel's identical detector call already
            // does).
            val missing = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                MissingMediaDetector.detect(project) { uri ->
                    runCatching {
                        getApplication<Application>().contentResolver
                            .openAssetFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false
                    }.getOrDefault(false)
                }
            }
            _uiState.value = UiState(missing = missing, suggestions = suggestions(project, missing), done = missing.isEmpty())
        }
    }

    /**
     * Surfaces the tested pure matcher (MissingMediaDetector.suggest) over the project's
     * STILL-AVAILABLE sources — a same-name / same-duration source is very likely the
     * same content under a surviving reference. The size fallback tier stays unused
     (no stored sizes here), so only name/duration-tier matches are surfaced.
     */
    private fun suggestions(
        project: app.clipforge.core.model.project.EditorProject,
        missing: List<MissingSource>,
    ): Map<String, RelinkCandidate> {
        val missingRefs = missing.map { it.sourceRef }.toSet()
        return buildMap {
            missing.forEach { m ->
                val candidates: List<RelinkCandidate> = when (m.kind) {
                    MediaKind.VIDEO -> project.mediaSources.videos
                        .filter { it.id !in missingRefs }
                        .map { RelinkCandidate(it.displayName, it.uri, it.durationUs, 0L) }
                    MediaKind.AUDIO -> project.mediaSources.audio
                        .filter { it.id !in missingRefs }
                        .map { RelinkCandidate(it.displayName, it.uri, it.durationUs, 0L) }
                    MediaKind.IMAGE -> project.mediaSources.images
                        .filter { it.id !in missingRefs }
                        .map { RelinkCandidate(it.displayName, it.uri, null, 0L) }
                }
                MissingMediaDetector.suggest(m, candidates)?.takeIf { s ->
                    // Local copies first: durationUs is a cross-module property — no smart cast.
                    val mDur = m.durationUs
                    val sDur = s.durationUs
                    val sameName = s.displayName.lowercase().replace(" ", "") ==
                        m.displayName.lowercase().replace(" ", "")
                    val sameDuration = mDur != null && sDur != null &&
                        kotlin.math.abs(sDur - mDur) < 1_000_000
                    sameName || sameDuration
                }?.let { put(m.sourceRef, it) }
            }
        }
    }

    /** Re-link [source] to a newly picked [uri]. */
    fun relink(source: MissingSource, uri: Uri) {
        viewModelScope.launch {
            runCatching {
                getApplication<Application>().contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            // Relink is a SYSTEM REPAIR, not a user timeline edit — it must never land on the user's
            // editing Undo stack (undoing a relink would "un-miss" the media again).
            val command = RelinkSourceCommand(source.sourceRef, uri.toString())
            val session = repository.activeSession()
            if (session != null && repository.activeSessionProjectId() == projectId) {
                session.replaceProjectPreservingHistory(command.execute(session.project))
                repository.saveNow()
            } else {
                val project = (repository.open(projectId)
                    as? app.clipforge.core.model.OpenProjectResult.Success)?.project
                if (project != null) {
                    repository.save(command.execute(project))
                }
            }
            refresh()
        }
    }

    fun skip() {
        _uiState.value = _uiState.value.copy(done = true)
    }

    companion object {
        fun factory(
            app: Application,
            projectId: String,
            repository: app.clipforge.core.model.ProjectRepository,
        ): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T =
                    RelinkViewModel(app, projectId, repository) as T
            }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RelinkScreen(
    projectId: String,
    onDone: () -> Unit,
    deps: app.clipforge.feature.navigation.AppDependencies,
) {
    val context = LocalContext.current
    val viewModel: RelinkViewModel = viewModel(
        factory = RelinkViewModel.factory(
            context.applicationContext as android.app.Application,
            projectId,
            deps.projectRepository,
        )
    )
    val uiState by viewModel.uiState.collectAsState()

    // Pickers hoisted outside the list; remembers which source is being re-linked.
    // rememberSaveable with an explicit Saver: Android can kill/recreate the activity while
    // the system picker is open — a plain remember lost the target and the picked URI had
    // nothing to attach to.
    var relinkTarget by androidx.compose.runtime.saveable.rememberSaveable(
        stateSaver = androidx.compose.runtime.saveable.listSaver<app.clipforge.core.model.relink.MissingSource?, Any>(
            save = { src ->
                if (src == null) {
                    emptyList()
                } else {
                    // FIXED 5 slots (−1 = null duration): listOfNotNull would shift the
                    // kind into the duration position when durationUs is null.
                    listOf(
                        src.sourceRef, src.displayName, src.uri, src.durationUs ?: -1L,
                        src.kind.name,
                    )
                }
            },
            restore = { values ->
                if (values.isEmpty()) null
                else app.clipforge.core.model.relink.MissingSource(
                    sourceRef = values[0] as String,
                    displayName = values[1] as String,
                    uri = values[2] as String,
                    durationUs = (values[3] as Long).takeIf { it >= 0L },
                    kind = app.clipforge.core.model.relink.MediaKind.valueOf(values[4] as String),
                )
            },
        ),
    ) {
        androidx.compose.runtime.mutableStateOf<app.clipforge.core.model.relink.MissingSource?>(null)
    }
    val pickVisual = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val target = relinkTarget
        if (uri != null && target != null) viewModel.relink(target, uri)
        relinkTarget = null
    }
    val pickAudio = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val target = relinkTarget
        if (uri != null && target != null) viewModel.relink(target, uri)
        relinkTarget = null
    }

    fun launchRelinkPicker(source: app.clipforge.core.model.relink.MissingSource) {
        relinkTarget = source
        when (source.kind) {
            app.clipforge.core.model.relink.MediaKind.IMAGE -> pickVisual.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
            app.clipforge.core.model.relink.MediaKind.AUDIO -> pickAudio.launch(arrayOf("audio/*"))
            app.clipforge.core.model.relink.MediaKind.VIDEO -> pickVisual.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
            )
        }
    }

    // Navigation must NEVER run during composition (NavController back-stack mutation
    // mid-composition throws / double-fires on restoration). LaunchedEffect runs it once, on the
    // done state change.
    androidx.compose.runtime.LaunchedEffect(uiState.done) {
        if (uiState.done) onDone()
    }
    if (uiState.done) {
        return
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.missing_media), style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onDone) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    navigationIconContentColor = MaterialTheme.colorScheme.onSurface,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // The explanation is a notice, not a caption: the user needs to know the project
            // itself is intact before reading the list.
            CfInlineNotice(stringResource(R.string.relink_intro), CfNoticeKind.WARNING)
            // Keys stay unique even if a crafted project repeats a source reference.
            val missingKeys = remember(uiState.missing) { uiState.missing.lazyKeys { it.sourceRef } }
            LazyColumn(
                // weight pins "Skip for now" below the list; a long missing list used to
                // push the Skip button off-screen (unreachable escape hatch).
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(uiState.missing, key = { index, _ -> missingKeys[index] }) { _, source ->
                    MissingSourceCard(
                        source = source,
                        suggestedName = uiState.suggestions[source.sourceRef]?.displayName,
                        onSuggest = {
                            uiState.suggestions[source.sourceRef]?.let { viewModel.relink(source, Uri.parse(it.uri)) }
                        },
                        onPick = { launchRelinkPicker(source) },
                    )
                }
            }
            TextButton(
                onClick = { viewModel.skip() },
                modifier = Modifier.align(Alignment.End).padding(bottom = 12.dp),
            ) { Text(stringResource(R.string.skip_for_now), style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** One missing source: the kind badge names the media type, the suggested match is one tap away. */
@Composable
private fun MissingSourceCard(
    source: app.clipforge.core.model.relink.MissingSource,
    suggestedName: String?,
    onSuggest: () -> Unit,
    onPick: () -> Unit,
) {
    val kindLabel = stringResource(
        when (source.kind) {
            app.clipforge.core.model.relink.MediaKind.VIDEO -> R.string.media_kind_video
            app.clipforge.core.model.relink.MediaKind.IMAGE -> R.string.media_kind_image
            app.clipforge.core.model.relink.MediaKind.AUDIO -> R.string.media_kind_audio
        },
    )
    val missingLabel = stringResource(
        when (source.kind) {
            app.clipforge.core.model.relink.MediaKind.VIDEO -> R.string.missing_video_file
            app.clipforge.core.model.relink.MediaKind.IMAGE -> R.string.missing_image_file
            app.clipforge.core.model.relink.MediaKind.AUDIO -> R.string.missing_audio_file
        },
    )
    val icon = when (source.kind) {
        app.clipforge.core.model.relink.MediaKind.VIDEO -> Icons.Outlined.VideoFile
        app.clipforge.core.model.relink.MediaKind.IMAGE -> Icons.Outlined.Image
        app.clipforge.core.model.relink.MediaKind.AUDIO -> Icons.Outlined.MusicNote
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CfIconBadge(
                    icon,
                    tint = MaterialTheme.colorScheme.error,
                    container = MaterialTheme.colorScheme.errorContainer,
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        source.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(kindLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        source.durationUs?.let { dur ->
                            Text(
                                app.clipforge.feature.editor.formatTimeUs(dur),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(missingLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // One-tap fix: the tested matcher found a still-available project source with
                // the same name/duration — offer it inline instead of forcing a picker round-trip.
                if (suggestedName != null) {
                    CfTonalButton(
                        text = stringResource(R.string.relink_suggested, suggestedName),
                        onClick = onSuggest,
                        icon = Icons.Outlined.Link,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
                }
                CfPrimaryButton(text = stringResource(R.string.relink), onClick = onPick)
            }
        }
    }
}
