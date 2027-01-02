package app.clipforge.feature.editor.panels

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import app.clipforge.feature.editor.lazyKeys
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.clipforge.core.ui.components.CfInlineNotice
import app.clipforge.core.ui.components.CfNoticeKind
import app.clipforge.core.ui.theme.TimecodeMicro
import app.clipforge.feature.R
import app.clipforge.feature.editor.EditorViewModel
import app.clipforge.feature.editor.Hint
import app.clipforge.feature.editor.formatTimeUs
import app.clipforge.feature.editor.UiState

/** Media Bin: every source imported into this project, reusable. */
@Composable
internal fun MediaBinPanel(state: UiState, viewModel: EditorViewModel) {
    var link by rememberSaveable { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = link,
                onValueChange = { link = it },
                label = { Text(stringResource(R.string.media_link)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = { viewModel.downloadMedia(link) },
                enabled = link.isNotBlank() && !state.importing,
            ) {
                Text(stringResource(R.string.download))
            }
        }
        // Privacy disclosure: the user learns, before tapping Download, when a link leaves the
        // device. A direct media link is streamed from its own host; a page link goes to the
        // external resolver.
        CfInlineNotice(stringResource(R.string.media_link_notice), CfNoticeKind.INFO)
        if (state.importing) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        MediaBinList(state, viewModel)
    }
}

@Composable
private fun MediaBinList(state: UiState, viewModel: EditorViewModel) {
    // Low #9: remember the projection — mediaBin() rebuilds the list on every recomposition.
    val bin = androidx.compose.runtime.remember(viewModel, state.sessionRevision) { viewModel.mediaBin() }
    if (bin.isEmpty()) {
        Hint(stringResource(R.string.media_bin_empty))
        return
    }
    // LazyColumn (was Column + forEach): only VISIBLE rows run their produceState thumbnail
    // decode — a 40-source project used to fire 40 simultaneous MediaMetadataRetriever reads
    // the moment the panel opened. The sheet hosting this panel must NOT add its own
    // verticalScroll (nested scrolling = infinite-height crash).
    // Keys stay unique even if a crafted project repeats a source id.
    val binKeys = remember(bin) { bin.lazyKeys { it.sourceId } }
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        itemsIndexed(bin, key = { index, _ -> binKeys[index] }) { _, entry ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
            ) {
                // Thumbnail: decoded frame for video/image, icon for audio.
                val thumb by produceState<android.graphics.Bitmap?>(null, entry.uri, entry.kind) {
                    value = runCatching {
                        when (entry.kind) {
                            "video" -> viewModel.timelineVisuals.videoThumbnail(entry.uri, 0L)
                            "image" -> viewModel.timelineVisuals.imageThumbnail(entry.uri)
                            else -> null
                        }
                    }.getOrNull()
                }
                Box(
                    modifier = Modifier
                        .size(width = 58.dp, height = 34.dp)
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    val t = thumb
                    if (t != null) {
                        Image(
                            bitmap = t.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                        )
                    } else {
                        Icon(
                            // Low #9: kind-specific placeholder (MusicNote for every kind was misleading).
                            when (entry.kind) {
                                "video" -> Icons.Default.PlayArrow
                                "image" -> Icons.Default.Star
                                else -> Icons.Default.MusicNote
                            },
                            contentDescription = entry.kind,
                            tint = when (entry.kind) {
                                "video" -> MaterialTheme.colorScheme.primary
                                "image" -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.secondary
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        entry.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // Mono metadata sub-line: duration · dimensions · kind.
                    val kindLabel = when (entry.kind) {
                        "video" -> stringResource(R.string.track_video)
                        "image" -> stringResource(R.string.kind_photo)
                        else -> stringResource(R.string.track_music)
                    }
                    val meta = buildList {
                        if (entry.durationUs > 0) add(formatTimeUs(entry.durationUs))
                        if (entry.width > 0 && entry.height > 0) add("${entry.width}×${entry.height}")
                        add(kindLabel)
                    }.joinToString(" · ")
                    Text(
                        meta,
                        style = TimecodeMicro,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    TextButton(onClick = { viewModel.insertFromMediaBin(entry) }) {
                        Text(stringResource(R.string.insert))
                    }
                    if (entry.kind != "audio") {
                        TextButton(onClick = { viewModel.insertFromMediaBinAsPip(entry) }) {
                            Text(stringResource(R.string.add_as_pip), maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
