package app.clipforge.feature.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.MovieCreation
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.clipforge.core.model.ProjectSummary
import app.clipforge.core.ui.R as CoreUiR
import app.clipforge.core.ui.components.CfEmptyState
import app.clipforge.core.ui.components.CfOutlinedButton
import app.clipforge.core.ui.components.CfPrimaryButton
import app.clipforge.core.ui.components.CfSectionCard
import app.clipforge.core.ui.components.CfAlertDialog
import app.clipforge.feature.R

/** Home: the project hub. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    onOpenProject: (String) -> Unit,
    onOpenSettings: () -> Unit,
    deps: app.clipforge.feature.navigation.AppDependencies,
) {
    val context = LocalContext.current
    val viewModel: HomeViewModel = viewModel(
        factory = HomeViewModel.factory(
            context.applicationContext as android.app.Application,
            deps.projectRepository,
            deps.archivePort,
            deps.mediaProber,   // P3.14: the app-wide injected prober
        )
    )
    val projects by viewModel.projects.collectAsState()
    val uiState by viewModel.uiState.collectAsState()

    val pickVideo = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: SecurityException) {
                // Low #10: a failed grant must leave a log line (parity with EditorScreen).
                android.util.Log.w("ClipForge", "Persistable permission not granted for a media URI", e)
            }
            viewModel.createProjectFromVideo(uri)
        }
    }
    val pickImage = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (e: SecurityException) {
                android.util.Log.w("ClipForge", "Persistable permission not granted for a media URI", e)
            }
            viewModel.createProjectFromImage(uri)
        }
    }
    // Archive: write project + media to a user-chosen .clipforge file.
    // rememberSaveable (the ID only): Android can kill/recreate the activity WHILE the
    // system file picker is open — a plain remember lost the target and the picked URI
    // had nothing to attach to.
    var archiveTargetId by androidx.compose.runtime.saveable.rememberSaveable {
        androidx.compose.runtime.mutableStateOf<String?>(null)
    }
    val createArchiveFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) archiveTargetId?.let { viewModel.archiveProject(it, uri) }
        archiveTargetId = null
    }
    // Import: open a .clipforge archive as a NEW project.
    val openArchiveFile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importArchive(uri)
    }

    var showNewProjectSheet by remember { mutableStateOf(false) }
    // First-run tutorial: shown once, reopenable from the Help button in the top bar.
    val onboardingPrefs = remember { context.getSharedPreferences("clipforge_onboarding", android.content.Context.MODE_PRIVATE) }
    var showTutorial by remember { mutableStateOf(!onboardingPrefs.getBoolean("tutorial_seen", false)) }
    val closeTutorial = {
        onboardingPrefs.edit().putBoolean("tutorial_seen", true).apply()
        showTutorial = false
    }
    var renameTarget by remember { mutableStateOf<ProjectSummary?>(null) }
    var deleteTarget by remember { mutableStateOf<ProjectSummary?>(null) }
    // ARCHIVE COMPLETION FEEDBACK (Phase 4): a snackbar reports the media count and any
    // skipped files — archiveProject used to end in total silence.
    val snackbarHostState = remember { SnackbarHostState() }
    val archiveDoneText = stringResource(R.string.archive_done)
    val archiveSkippedText = stringResource(R.string.archive_done_skipped)
    LaunchedEffect(uiState.archiveResult) {
        val result = uiState.archiveResult ?: return@LaunchedEffect
        val skipped = result.skipped.size
        snackbarHostState.showSnackbar(
            if (skipped > 0) {
                "$archiveDoneText ${result.mediaCount} · $archiveSkippedText $skipped"
            } else {
                "$archiveDoneText ${result.mediaCount}"
            },
        )
        viewModel.consumeArchiveResult()
    }

    LaunchedEffect(uiState.newlyCreatedId) {
        uiState.newlyCreatedId?.let { id ->
            viewModel.consumeNewlyCreated()
            onOpenProject(id)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            // The brand header sits on the canvas itself: no bar surface, just a hairline.
            TopAppBar(
                title = {
                    Text(
                        stringResource(CoreUiR.string.app_name),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                },
                actions = {
                    IconButton(onClick = { showTutorial = true }) {
                        Icon(Icons.Outlined.HelpOutline, contentDescription = stringResource(R.string.tutorial_help))
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.settings))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        },
        floatingActionButton = {
            // Extended: the label says what the button does; the accent is the ONE filled
            // element on the screen, so the eye lands on it first.
            ExtendedFloatingActionButton(
                onClick = { showNewProjectSheet = true },
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text(stringResource(R.string.new_project)) },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                shape = MaterialTheme.shapes.large,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // Non-modal progress strip: the list stays usable.
            if (uiState.busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                ) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .weight(1f)
                            .height(3.dp),
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                    Text(
                        stringResource(R.string.working_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            when {
                uiState.loading -> Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) { CircularProgressIndicator() }

                projects.isEmpty() -> Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = 96.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    CfEmptyState(
                        icon = Icons.Outlined.MovieCreation,
                        title = stringResource(R.string.no_projects_yet),
                        body = stringResource(R.string.tap_plus_to_create),
                    ) {
                        CfPrimaryButton(
                            text = stringResource(R.string.create_first_project),
                            onClick = { showNewProjectSheet = true },
                            modifier = Modifier.fillMaxWidth(),
                            icon = Icons.Default.Add,
                        )
                        CfOutlinedButton(
                            text = stringResource(R.string.home_import_archive),
                            onClick = {
                                openArchiveFile.launch(arrayOf("application/zip", "application/octet-stream"))
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                ) {
                    items(projects, key = { it.id }) { project ->
                        // Rows glide into place after a rename, delete or reorder.
                        ProjectRow(
                            modifier = Modifier.animateItem(),
                            project = project,
                            onClick = { onOpenProject(project.id) },
                            onRename = { renameTarget = project },
                            onDelete = { deleteTarget = project },
                            onArchive = {
                                archiveTargetId = project.id
                                // Low #10: sanitize illegal filename characters (/ \ : * ? " < > |).
                                val safeName = project.name
                                    .replace(Regex("[/\\\\:*?\"<>|]"), "_")
                                    .ifBlank { "Project" }
                                createArchiveFile.launch("ClipForge_$safeName.clipforge")
                            },
                        )
                    }
                }
            }
        }
    }

    // New Project bottom sheet
    if (showNewProjectSheet) {
        NewProjectSheet(
            onDismiss = { showNewProjectSheet = false },
            onPickVideo = {
                showNewProjectSheet = false
                pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            },
            onPickImage = {
                showNewProjectSheet = false
                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onImportArchive = {
                showNewProjectSheet = false
                openArchiveFile.launch(arrayOf("application/zip", "application/octet-stream"))
            },
        )
    }

    // First-run tutorial bottom sheet
    if (showTutorial) {
        // Open fully expanded so the last step and the Got it button are visible without a drag.
        ModalBottomSheet(
            onDismissRequest = closeTutorial,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                SheetTitle(stringResource(R.string.tutorial_title), stringResource(R.string.tutorial_intro))
                val tutorialSteps = listOf(
                    R.string.tutorial_step_1, R.string.tutorial_step_2, R.string.tutorial_step_3,
                    R.string.tutorial_step_4, R.string.tutorial_step_5, R.string.tutorial_step_6,
                )
                CfSectionCard {
                    tutorialSteps.forEachIndexed { index, stepRes ->
                        StepRow(index + 1, stringResource(stepRes))
                    }
                }
                CfPrimaryButton(
                    text = stringResource(R.string.tutorial_done),
                    onClick = closeTutorial,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    uiState.message?.let { message ->
        CfAlertDialog(
            onDismissRequest = { viewModel.consumeMessage() },
            title = stringResource(R.string.cannot_use_this_file),
            text = message,
            confirmLabel = stringResource(R.string.ok),
            onConfirm = { viewModel.consumeMessage() },
        )
    }

    renameTarget?.let { target ->
        var name by remember(target.id) { mutableStateOf(target.name) }
        var nameError by remember(target.id) { mutableStateOf(false) }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { renameTarget = null },
            shape = MaterialTheme.shapes.extraLarge,
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            icon = {
                Icon(Icons.Outlined.MovieCreation, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            },
            title = { Text(stringResource(R.string.rename_project), style = MaterialTheme.typography.titleLarge) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        nameError = false
                    },
                    singleLine = true,
                    shape = MaterialTheme.shapes.small,
                    isError = nameError,
                    label = { Text(stringResource(R.string.project_name)) },
                )
            },
            confirmButton = {
                val rename = stringResource(R.string.rename)
                CfPrimaryButton(
                    text = rename,
                    onClick = {
                        val trimmed = name.trim()
                        if (trimmed.isBlank()) {
                            nameError = true
                        } else {
                            viewModel.renameProject(target.id, trimmed)
                            renameTarget = null
                        }
                    },
                    enabled = name.isNotBlank(),
                )
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { renameTarget = null }) {
                    Text(
                        stringResource(R.string.cancel),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
        )
    }

    deleteTarget?.let { target ->
        CfAlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = stringResource(R.string.delete_project),
            text = stringResource(R.string.delete_project_body, target.name),
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                viewModel.deleteProject(target.id)
                deleteTarget = null
            },
            dismissLabel = stringResource(R.string.cancel),
            destructive = true,
        )
    }
}

/** Sheet heading: a title with a one-line subtitle beneath it. */
@Composable
internal fun SheetTitle(title: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface)
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One numbered tutorial step: the number sits in a tonal badge so the list scans top-down. */
@Composable
internal fun StepRow(number: Int, text: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "$number",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}
