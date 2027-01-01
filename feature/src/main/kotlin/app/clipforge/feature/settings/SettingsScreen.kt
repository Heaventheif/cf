package app.clipforge.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.ShowChart
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.clipforge.core.ui.components.CfSettingsRow
import app.clipforge.core.ui.components.CfSectionCard
import app.clipforge.core.ui.components.CfTonalButton
import app.clipforge.core.ui.theme.AccentPalettes
import app.clipforge.core.model.settings.AppSettings
import app.clipforge.feature.R

/**
 * Settings: theme, accent, preview quality, performance mode, language, storage and about, each
 * a titled card so the page scans as a list of decisions.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    deps: app.clipforge.feature.navigation.AppDependencies,
) {
    val context = LocalContext.current
    val viewModel: SettingsViewModel = viewModel(
        factory = SettingsViewModel.factory(
                context.applicationContext as android.app.Application,
                deps.settingsRepository,
                deps.mediaJanitor,
            )
    )
    val settings by viewModel.settings.collectAsState()
    val cacheFreed by viewModel.cacheFreedBytes.collectAsState()

    val versionName = remember {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: "—"
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings), style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Theme (FlowRow: never clips in RTL)
            CfSectionCard(title = stringResource(R.string.theme), icon = Icons.Outlined.Palette) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppSettings.ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { viewModel.setThemeMode(mode) },
                            label = { Text(themeModeLabel(mode)) },
                        )
                    }
                }
            }

            // Accent: circular swatch previews with a check mark on the chosen one (48dp targets,
            // TalkBack name + selected state).
            CfSectionCard(title = stringResource(R.string.accent_color)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AccentPalettes.forEach { accent ->
                        val isSelected = settings.accentId == accent.id
                        val accentName = accentLabel(accent.id)
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    )
                                    .clickable { viewModel.setAccent(accent.id) }
                                    .semantics {
                                        contentDescription = accentName
                                        this.selected = isSelected
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(32.dp)
                                        .clip(CircleShape)
                                        .background(accent.darkPrimary)
                                        .border(
                                            width = 2.dp,
                                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                                            shape = CircleShape,
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (isSelected) {
                                        Icon(
                                            Icons.Filled.Check,
                                            contentDescription = null,
                                            tint = accent.darkOnPrimary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                accentName,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) MaterialTheme.colorScheme.onSurface
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // Preview quality
            CfSectionCard(title = stringResource(R.string.preview_quality), icon = Icons.Outlined.ShowChart) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppSettings.PreviewQuality.entries.forEach { q ->
                        FilterChip(
                            selected = settings.previewQuality == q,
                            onClick = { viewModel.setPreviewQuality(q) },
                            label = { Text(qualityLabel(q)) },
                        )
                    }
                }
                // Helper subtitle reflecting the REAL PreviewTuning behavior.
                Text(
                    stringResource(qualityNote(settings.previewQuality)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Performance
            CfSectionCard(title = stringResource(R.string.performance_mode), icon = Icons.Outlined.Bolt) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppSettings.PerformanceMode.entries.forEach { m ->
                        FilterChip(
                            selected = settings.performanceMode == m,
                            onClick = { viewModel.setPerformanceMode(m) },
                            label = { Text(performanceLabel(m)) },
                        )
                    }
                }
                Text(
                    stringResource(performanceNote(settings.performanceMode)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                CfSettingsRow(
                    title = stringResource(R.string.show_preview_perf),
                    description = stringResource(R.string.show_preview_perf_note),
                    trailing = {
                        Switch(
                            checked = settings.showPreviewPerf,
                            onCheckedChange = { viewModel.setShowPreviewPerf(it) },
                        )
                    },
                )
            }

            // Language
            CfSectionCard(title = stringResource(R.string.language), icon = Icons.Outlined.Language) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        AppSettings.LANGUAGE_SYSTEM to R.string.language_system,
                        AppSettings.LANGUAGE_ENGLISH to R.string.language_english,
                        AppSettings.LANGUAGE_ARABIC to R.string.language_arabic,
                    ).forEach { (code, labelRes) ->
                        FilterChip(
                            selected = settings.appLanguage == code,
                            onClick = {
                                // MainActivity's STARTED-scoped settings collector owns the
                                // recreate(): it fires when the PERSISTED value changes (i.e.
                                // strictly after the DataStore write lands). The old onSaved
                                // recreate() here fired a SECOND recreate back-to-back with the
                                // collector's — one language switch rebuilt the activity twice.
                                viewModel.setAppLanguage(code)
                            },
                            label = { Text(stringResource(labelRes)) },
                        )
                    }
                }
                Text(
                    stringResource(R.string.language_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Storage
            CfSectionCard(title = stringResource(R.string.storage), icon = Icons.Outlined.DeleteSweep) {
                Text(
                    stringResource(R.string.clean_cache_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                cacheFreed?.let { freed ->
                    // Low #5: round a non-empty free up to at least 1 KB (small frees showed 0 KB).
                    val kb = if (freed > 0) maxOf(1L, freed / 1024) else 0L
                    Text(
                        stringResource(R.string.cache_freed, kb),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                CfTonalButton(
                    text = stringResource(R.string.clean_cache),
                    onClick = { viewModel.cleanCache() },
                    icon = Icons.Outlined.DeleteSweep,
                )
            }

            // About
            CfSectionCard(title = stringResource(R.string.about), icon = Icons.Outlined.Info) {
                Text(
                    stringResource(R.string.about_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // The REAL versionName.
                Text(
                    stringResource(R.string.about_version, versionName),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun themeModeLabel(mode: AppSettings.ThemeMode): String = stringResource(
    when (mode) {
        AppSettings.ThemeMode.AUTO -> R.string.theme_auto
        AppSettings.ThemeMode.DARK -> R.string.theme_dark
        AppSettings.ThemeMode.LIGHT -> R.string.theme_light
    },
)

@Composable
private fun accentLabel(id: String): String = stringResource(
    when (id) {
        "emerald" -> R.string.accent_emerald
        "ocean" -> R.string.accent_ocean
        "amethyst" -> R.string.accent_amethyst
        "amber" -> R.string.accent_amber
        else -> R.string.accent_emerald
    },
)

@Composable
private fun qualityLabel(q: AppSettings.PreviewQuality): String = stringResource(
    when (q) {
        AppSettings.PreviewQuality.LOW -> R.string.quality_low
        AppSettings.PreviewQuality.MEDIUM -> R.string.quality_medium
        AppSettings.PreviewQuality.HIGH -> R.string.quality_high
    },
)

private fun qualityNote(q: AppSettings.PreviewQuality): Int = when (q) {
    AppSettings.PreviewQuality.LOW -> R.string.preview_quality_low_note
    AppSettings.PreviewQuality.MEDIUM -> R.string.preview_quality_medium_note
    AppSettings.PreviewQuality.HIGH -> R.string.preview_quality_high_note
}

@Composable
private fun performanceLabel(m: AppSettings.PerformanceMode): String = stringResource(
    when (m) {
        AppSettings.PerformanceMode.BALANCED -> R.string.performance_balanced
        AppSettings.PerformanceMode.QUALITY -> R.string.performance_quality
        AppSettings.PerformanceMode.BATTERY -> R.string.performance_battery
    },
)

private fun performanceNote(m: AppSettings.PerformanceMode): Int = when (m) {
    AppSettings.PerformanceMode.BALANCED -> R.string.performance_balanced_note
    AppSettings.PerformanceMode.QUALITY -> R.string.performance_quality_note
    AppSettings.PerformanceMode.BATTERY -> R.string.performance_battery_note
}
