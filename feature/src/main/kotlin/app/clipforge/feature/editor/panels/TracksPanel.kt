package app.clipforge.feature.editor.panels

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.UiState

// Tracks panel (spec §8 / Priority E): per-lane lock, hide and (audio) mute toggles, safe
// removal of empty lanes, and adding new tracks.

@Composable
internal fun TracksPanel(state: UiState, viewModel: EditorViewModel) {
    Hint(stringResource(R.string.tracks_hint))

    state.tracks.forEach { lane ->
        val empty = state.clips.none { it.trackId == lane.trackId }
        val kindLabel = when (lane.kind) {
            "video" -> stringResource(R.string.track_video)
            "overlay" -> stringResource(R.string.track_logo)
            "audio" -> stringResource(R.string.track_music)
            "text" -> stringResource(R.string.text)
            else -> stringResource(R.string.track_subs)
        }
        // Number lanes of the same kind so their lock/hide/delete buttons can be told apart.
        val sameKind = state.tracks.filter { it.kind == lane.kind }
        val label = if (sameKind.size > 1) "$kindLabel ${sameKind.indexOf(lane) + 1}" else kindLabel
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (lane.hidden) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            // Lock: locked lanes refuse every clip edit.
            IconButton(
                onClick = { viewModel.toggleTrackLocked(lane.trackId) },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    if (lane.locked) Icons.Default.Lock else Icons.Default.LockOpen,
                    contentDescription = stringResource(
                        if (lane.locked) R.string.unlock_track else R.string.lock_track,
                    ),
                    tint = if (lane.locked) MaterialTheme.colorScheme.error
                           else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Hide: hidden lanes skip preview AND export.
            IconButton(
                onClick = { viewModel.toggleTrackHidden(lane.trackId) },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    if (lane.hidden) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = stringResource(
                        if (lane.hidden) R.string.show_track else R.string.hide_track,
                    ),
                    tint = if (lane.hidden) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                           else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Mute (audio lanes only) — reuses the existing MuteTrackCommand.
            if (lane.kind == "audio") {
                IconButton(
                    onClick = { viewModel.toggleMuteTrack(lane.trackId) },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        if (lane.muted) Icons.AutoMirrored.Filled.VolumeOff
                        else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = stringResource(
                            if (lane.muted) R.string.unmute_track else R.string.mute_track,
                        ),
                        tint = if (lane.muted) MaterialTheme.colorScheme.error
                               else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Remove: only empty lanes — non-empty lanes refuse in the command.
            IconButton(
                onClick = { viewModel.removeTrack(lane.trackId) },
                enabled = empty,
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = stringResource(R.string.remove_track),
                    tint = if (empty) MaterialTheme.colorScheme.onSurfaceVariant
                           else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                )
            }
        }
    }

    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
    // Add track: localized lane names are persisted with the project.
    val overlayName = stringResource(R.string.track_logo)
    val audioName = stringResource(R.string.track_music)
    val textName = stringResource(R.string.text)
    val subsName = stringResource(R.string.track_subs)
    Text(stringResource(R.string.add_track), style = MaterialTheme.typography.labelLarge)
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState()),
    ) {
        AssistChip(onClick = { viewModel.addTrack("overlay", overlayName) }, label = { Text(stringResource(R.string.add_overlay_track)) })
        AssistChip(onClick = { viewModel.addTrack("audio", audioName) }, label = { Text(stringResource(R.string.add_audio_track)) })
        AssistChip(onClick = { viewModel.addTrack("text", textName) }, label = { Text(stringResource(R.string.add_text_track)) })
        AssistChip(onClick = { viewModel.addTrack("subtitle", subsName) }, label = { Text(stringResource(R.string.add_subtitle_track)) })
    }
    Hint(stringResource(R.string.remove_track_hint))
}
