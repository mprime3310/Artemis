package com.artemis.vcam.ui.screen

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.Launch
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.RotateRight
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Flip
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.artemis.vcam.R
import com.artemis.vcam.engine.UsbLiveSource
import com.artemis.vcam.model.AspectRatioPreset
import com.artemis.vcam.model.CameraLensFilter
import com.artemis.vcam.model.FramingParameter
import com.artemis.vcam.model.FramingPreset
import com.artemis.vcam.model.FramingState
import com.artemis.vcam.model.MediaItem
import com.artemis.vcam.model.MediaType
import com.artemis.vcam.model.PlaylistItem
import com.artemis.vcam.store.FramingRepository
import com.artemis.vcam.ui.AppLanguage
import com.artemis.vcam.ui.components.FramingPreviewCanvas
import com.artemis.vcam.ui.components.FramingSliders
import com.artemis.vcam.ui.components.PreviewGesture
import com.artemis.vcam.ui.components.select
import com.artemis.vcam.ui.components.UpdateSettings
import com.artemis.vcam.update.ReleaseUpdates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
private fun aspectPresetLabel(preset: AspectRatioPreset): String = when (preset) {
    AspectRatioPreset.ORIGINAL -> stringResource(R.string.aspect_original)
    AspectRatioPreset.CAMERA_FRAME -> stringResource(R.string.aspect_camera_frame)
    else -> preset.label
}

@Composable
internal fun StudioTab(
    state: State<FramingState>,
    activeBitmap: Bitmap?,
    videoPath: String?,
    mediaVersion: Long,
    isVideo: Boolean,
    usbLive: Boolean,
    onToggleUsb: () -> Unit,
    videoAudible: Boolean,
    onToggleVideoAudio: () -> Unit,
    framingLocks: Set<FramingParameter>,
    onToggleFramingLock: (FramingParameter) -> Unit,
    onPickMedia: () -> Unit,
    onSelectAspect: (AspectRatioPreset) -> Unit,
    onTransform: (PreviewGesture) -> Unit,
    onRotate: () -> Unit,
    onToggleMirror: () -> Unit,
    onReset: () -> Unit,
    onZoomChange: (Float) -> Unit,
    onRotationChange: (Float) -> Unit,
    onHorizontalChange: (Float) -> Unit,
    onVerticalChange: (Float) -> Unit,
    onTogglePlay: () -> Unit,
    onRestartVideo: () -> Unit,
    onToggleLoop: () -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleFreeze: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit
) {
    val aspect = state.select { it.aspectRatio }
    val mirror = state.select { it.mirror }
    val liveFrames = if (usbLive) UsbLiveSource.preview.collectAsState() else null
    val liveSize = if (liveFrames != null) {
        liveFrames.select { if (it == null) IntSize.Zero else IntSize(it.width, it.height) }
    } else null
    val hasSource = usbLive || activeBitmap != null || videoPath != null

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Aspect ratio selector
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AspectRatioPreset.entries.forEach { preset ->
                FilterChip(
                    selected = preset == aspect.value,
                    onClick = { onSelectAspect(preset) },
                    label = { Text(aspectPresetLabel(preset)) }
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = usbLive, onClick = onToggleUsb,
                label = { Text(stringResource(R.string.usb_live_title)) })
            PcLiveHelp()
            if (liveSize != null) UsbStatus(liveSize)
        }
        FramingPreviewCanvas(
            bitmap = if (usbLive) null else activeBitmap,
            liveFrames = liveFrames,
            liveSourceSize = liveSize,
            videoPath = videoPath,
            mediaVersion = mediaVersion,
            videoAudible = videoAudible,
            locks = framingLocks,
            state = state,
            onTransform = onTransform,
            onPickImage = onPickMedia
        )

        // Primary quick actions row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilledTonalButton(
                onClick = onPickMedia,
                shape = RoundedCornerShape(16.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Rounded.PhotoLibrary,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        if (activeBitmap == null && videoPath == null) R.string.action_select_media else R.string.action_change_media
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            FilledTonalIconButton(
                onClick = onRotate,
                enabled = hasSource && FramingParameter.ROTATION !in framingLocks,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.RotateRight,
                    contentDescription = stringResource(R.string.cd_rotate_90)
                )
            }

            FilledTonalIconToggleButton(
                checked = mirror.value,
                onCheckedChange = { onToggleMirror() },
                enabled = hasSource,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Flip,
                    contentDescription = stringResource(R.string.cd_mirror)
                )
            }

            FilledTonalIconButton(
                onClick = onReset,
                enabled = hasSource,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.RestartAlt,
                    contentDescription = stringResource(R.string.cd_reset_framing)
                )
            }
        }

        if (!usbLive && isVideo) {
            StudioPlaybackControls(
                state, mediaVersion, videoAudible, onToggleVideoAudio, onTogglePlay, onRestartVideo,
                onToggleLoop, onCycleSpeed, onToggleFreeze, onSeekTo, onSeekBy
            )
        }

        // Precision framing sliders surface
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth()
        ) {
            FramingSliders(
                state = state,
                enabled = hasSource,
                locks = framingLocks,
                onToggleLock = onToggleFramingLock,
                onZoomChange = onZoomChange,
                onRotationChange = onRotationChange,
                onHorizontalChange = onHorizontalChange,
                onVerticalChange = onVerticalChange,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
            )
        }

        Spacer(Modifier.height(8.dp))
    }
}

private data class PlaybackControlsState(
    val playing: Boolean,
    val loop: Boolean,
    val playbackSpeed: Float,
    val freezeFrame: Boolean,
    val videoDurationMs: Long,
    val seekToken: Long,
    val restartToken: Long
)

@Composable
private fun StudioPlaybackControls(
    state: State<FramingState>,
    mediaVersion: Long,
    videoAudible: Boolean,
    onToggleVideoAudio: () -> Unit,
    onTogglePlay: () -> Unit,
    onRestartVideo: () -> Unit,
    onToggleLoop: () -> Unit,
    onCycleSpeed: () -> Unit,
    onToggleFreeze: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onSeekBy: (Long) -> Unit
) {
    val playback by state.select {
        PlaybackControlsState(it.playing, it.loop, it.playbackSpeed, it.freezeFrame,
            it.videoDurationMs, it.seekToken, it.restartToken)
    }
    var estimatedPosMs by remember(mediaVersion, playback.seekToken, playback.restartToken) {
        mutableLongStateOf(FramingRepository.estimatedVideoPositionMs())
    }
    var scrubPosition by remember(mediaVersion) { mutableStateOf<Long?>(null) }
    LaunchedEffect(mediaVersion, playback.playing, playback.freezeFrame, playback.playbackSpeed,
        playback.seekToken, playback.restartToken) {
        while (true) {
            estimatedPosMs = FramingRepository.estimatedVideoPositionMs()
            if (!playback.playing || playback.freezeFrame) break
            delay(250L)
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = playback.playing,
                    onClick = onTogglePlay,
                    label = {
                        Text(
                            stringResource(
                                if (playback.playing) R.string.video_pause else R.string.video_play
                            )
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = if (playback.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
                FilterChip(
                    selected = false,
                    onClick = onRestartVideo,
                    label = { Text(stringResource(R.string.video_restart)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Replay,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
                FilterChip(
                    selected = playback.loop,
                    onClick = onToggleLoop,
                    label = { Text(stringResource(R.string.video_loop)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Repeat,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
                FilterChip(
                    selected = abs(playback.playbackSpeed - 1.0f) > 0.05f,
                    onClick = onCycleSpeed,
                    label = { Text("${playback.playbackSpeed}×") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Speed,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
                FilterChip(
                    selected = playback.freezeFrame,
                    onClick = onToggleFreeze,
                    label = { Text(stringResource(R.string.video_freeze)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.AcUnit,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                )
            }

            FilterChip(
                selected = videoAudible,
                onClick = onToggleVideoAudio,
                label = { Text(stringResource(R.string.video_preview_audio)) }
            )
            // Commit one seek per drag, not one codec flush per pointer event.
            val durMs = playback.videoDurationMs.coerceAtLeast(1L)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = { onSeekBy(-5_000L) },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Replay5,
                        contentDescription = stringResource(R.string.cd_seek_back_5s),
                        modifier = Modifier.size(20.dp)
                    )
                }
                Text(
                    text = formatDurationMs(scrubPosition ?: estimatedPosMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = (scrubPosition ?: estimatedPosMs).toFloat().coerceIn(0f, durMs.toFloat()),
                    onValueChange = { scrubPosition = it.roundToLong() },
                    onValueChangeFinished = {
                        scrubPosition?.let { estimatedPosMs = it; onSeekTo(it) }
                        scrubPosition = null
                    },
                    enabled = playback.videoDurationMs > 0L,
                    valueRange = 0f..durMs.toFloat(),
                    modifier = Modifier
                        .weight(1f)
                        .height(32.dp)
                )
                Text(
                    text = formatDurationMs(playback.videoDurationMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                IconButton(
                    onClick = { onSeekBy(5_000L) },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Forward5,
                        contentDescription = stringResource(R.string.cd_seek_forward_5s),
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun PcLiveHelp() {
    var open by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val guideFile = stringResource(R.string.usb_help_guide_file)
    val browserError = stringResource(R.string.usb_help_browser_error)

    IconButton(onClick = { open = true }) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
            contentDescription = stringResource(R.string.usb_help_label),
            modifier = Modifier.size(20.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.usb_live_title)) },
            text = { Text(stringResource(R.string.usb_help_body)) },
            confirmButton = {
                TextButton(onClick = {
                    val uri = Uri.parse("https://github.com/Berkwe/Open-Vcam/blob/main/docs/$guideFile")
                    try {
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                        open = false
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, browserError, Toast.LENGTH_SHORT).show()
                    }
                }) { Text(stringResource(R.string.usb_help_guide)) }
            },
            dismissButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(R.string.usb_lens_done)) }
            }
        )
    }
}

@Composable
private fun UsbStatus(sourceSize: State<IntSize>) {
    val connected by sourceSize.select { it != IntSize.Zero }
    Text(stringResource(if (connected) R.string.usb_live_connected else R.string.usb_live_waiting),
        style = MaterialTheme.typography.labelMedium)
}

@Composable
fun LibraryTab(
    library: List<MediaItem>,
    activePath: String?,
    presets: Map<Int, FramingPreset>,
    activePresetSlot: Int?,
    hasActiveMedia: Boolean,
    playlist: List<PlaylistItem>,
    playlistActive: Boolean,
    playlistLoop: Boolean,
    playlistIndex: Int,
    onApplyPreset: (Int) -> Unit,
    onSavePreset: (Int) -> Unit,
    onClearPreset: (Int) -> Unit,
    onSelectMedia: (String) -> Unit,
    onDeleteMedia: (String) -> Unit,
    onAddMedia: () -> Unit,
    onAddToPlaylist: (String) -> Unit,
    onRemoveFromPlaylist: (String) -> Unit,
    onMovePlaylistItem: (Int, Int) -> Unit,
    onClearPlaylist: () -> Unit,
    onTogglePlaylistActive: () -> Unit,
    onTogglePlaylistLoop: () -> Unit,
    onPlaylistPrev: () -> Unit,
    onPlaylistNext: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Quick Presets 2x2 Grid
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.section_quick_presets),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.subtitle_synced_floating),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(listOf(1, 2), listOf(3, 4)).forEach { rowSlots ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowSlots.forEach { slot ->
                            val preset = presets[slot]
                            val isActive = activePresetSlot == slot
                            PresetTile(
                                slot = slot,
                                preset = preset,
                                isActive = isActive,
                                canSave = hasActiveMedia,
                                onApply = { onApplyPreset(slot) },
                                onSave = { onSavePreset(slot) },
                                onClear = { onClearPreset(slot) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Media Library 3-column Grid
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.section_media_library, library.size),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.subtitle_tap_switch_live),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Build rows of 3 tiles: first tile is "Add media"
            val totalCells = library.size + 1
            val rows = (totalCells + 2) / 3
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (r in 0 until rows) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        for (c in 0 until 3) {
                            val cellIdx = r * 3 + c
                            when {
                                cellIdx == 0 -> {
                                    Surface(
                                        shape = RoundedCornerShape(16.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier
                                            .weight(1f)
                                            .aspectRatio(1f)
                                            .clip(RoundedCornerShape(16.dp))
                                            .clickable { onAddMedia() }
                                    ) {
                                        Column(
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.AddPhotoAlternate,
                                                contentDescription = stringResource(R.string.cd_add_media),
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(28.dp)
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                text = stringResource(R.string.action_add_media),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }
                                cellIdx - 1 < library.size -> {
                                    val item = library[cellIdx - 1]
                                    MediaGridTile(
                                        item = item,
                                        isSelected = item.filePath == activePath || item.thumbnailPath == activePath,
                                        onSelect = { onSelectMedia(item.id) },
                                        onDelete = { onDeleteMedia(item.id) },
                                        onAddToPlaylist = { onAddToPlaylist(item.id) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                else -> {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Playlist Section
        PlaylistSection(
            library = library,
            playlist = playlist,
            playlistActive = playlistActive,
            playlistLoop = playlistLoop,
            playlistIndex = playlistIndex,
            onToggleActive = onTogglePlaylistActive,
            onToggleLoop = onTogglePlaylistLoop,
            onPrev = onPlaylistPrev,
            onNext = onPlaylistNext,
            onMove = onMovePlaylistItem,
            onRemove = onRemoveFromPlaylist,
            onClear = onClearPlaylist
        )

        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun PlaylistSection(
    library: List<MediaItem>,
    playlist: List<PlaylistItem>,
    playlistActive: Boolean,
    playlistLoop: Boolean,
    playlistIndex: Int,
    onToggleActive: () -> Unit,
    onToggleLoop: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit
) {
    val mediaById = remember(library) { library.associateBy { it.id } }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.section_playlist, playlist.size),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (playlist.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onPrev, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = stringResource(R.string.cd_playlist_prev),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    FilledTonalButton(
                        onClick = onToggleActive,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(
                            imageVector = if (playlistActive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = stringResource(
                                if (playlistActive) R.string.playlist_stop else R.string.playlist_play
                            ),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    IconButton(onClick = onNext, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = stringResource(R.string.cd_playlist_next),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        if (playlist.isEmpty()) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.playlist_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp)
                )
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = playlistLoop,
                    onClick = onToggleLoop,
                    label = { Text(stringResource(R.string.video_loop)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.Repeat,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
                FilterChip(
                    selected = false,
                    onClick = onClear,
                    label = { Text(stringResource(R.string.playlist_clear)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    playlist.forEachIndexed { idx, entry ->
                        val media = mediaById[entry.mediaItemId]
                        val isCurrent = playlistActive && idx == playlistIndex
                        if (idx > 0) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.padding(horizontal = 14.dp)
                            )
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (isCurrent) {
                                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    } else {
                                        Color.Transparent
                                    }
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "${idx + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isCurrent) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = media?.name ?: "—",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (media?.type == MediaType.VIDEO) {
                                        "${stringResource(R.string.badge_mp4)} · ${formatDurationMs(media.durationMs)}"
                                    } else {
                                        stringResource(R.string.playlist_image_duration, entry.imageDurationSec)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { onMove(idx, -1) },
                                enabled = idx > 0,
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowUpward,
                                    contentDescription = stringResource(R.string.cd_move_up),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            IconButton(
                                onClick = { onMove(idx, 1) },
                                enabled = idx < playlist.lastIndex,
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDownward,
                                    contentDescription = stringResource(R.string.cd_move_down),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            IconButton(
                                onClick = { onRemove(entry.id) },
                                modifier = Modifier.size(30.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_remove_playlist),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatDurationMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%d:%02d".format(min, sec)
}

@Composable
private fun PresetTile(
    slot: Int,
    preset: FramingPreset?,
    isActive: Boolean,
    canSave: Boolean,
    onApply: () -> Unit,
    onSave: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    val containerColor = when {
        isActive -> MaterialTheme.colorScheme.primaryContainer
        preset != null -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    val titleColor = if (isActive) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val subColor = if (isActive) {
        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val mirrorBadge = stringResource(R.string.badge_mirror_short)

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = containerColor,
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .clickable(enabled = preset != null || canSave) {
                if (preset != null) onApply() else onSave()
            }
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.preset_title, slot),
                    style = MaterialTheme.typography.titleSmall,
                    color = titleColor
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onSave,
                        enabled = canSave,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BookmarkAdd,
                            contentDescription = stringResource(R.string.cd_save_preset, slot),
                            tint = titleColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    if (preset != null) {
                        IconButton(
                            onClick = onClear,
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.cd_clear_preset, slot),
                                tint = subColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (preset != null) {
                    val rot = preset.rotationDegrees.roundToInt() % 360
                    "${(preset.zoom * 100f).roundToInt()}% · $rot°" +
                        if (preset.mirror) " · $mirrorBadge" else ""
                } else {
                    stringResource(R.string.preset_empty)
                },
                style = MaterialTheme.typography.bodySmall,
                color = subColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private val thumbnailDecodeSlots = Semaphore(2)

@Composable
private fun MediaGridTile(
    item: MediaItem,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
    onAddToPlaylist: () -> Unit,
    modifier: Modifier = Modifier
) {
    val thumbPath = item.thumbnailPath ?: item.filePath
    val thumb = key(thumbPath) {
        produceState<ImageBitmap?>(null) {
            value = thumbnailDecodeSlots.withPermit {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                        BitmapFactory.decodeFile(thumbPath, opts)?.asImageBitmap()
                    }.getOrNull()
                }
            }
        }
    }.value
    val shape = RoundedCornerShape(16.dp)

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .border(
                width = if (isSelected) 2.5.dp else 1.dp,
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outlineVariant
                },
                shape = shape
            )
            .clickable { onSelect() }
    ) {
        if (thumb != null) {
            Image(
                bitmap = thumb,
                contentDescription = item.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (item.type == MediaType.VIDEO) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = stringResource(R.string.badge_mp4),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(6.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.90f))
                .clickable { onAddToPlaylist() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.PlaylistAdd,
                contentDescription = stringResource(R.string.cd_add_to_playlist),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(15.dp)
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(24.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.58f))
                .clickable { onDelete() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = stringResource(R.string.cd_delete_media),
                tint = Color.White,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsTab(
    updates: ReleaseUpdates,
    lensFilter: CameraLensFilter,
    targetFps: Int,
    usbTargetLens: CameraLensFilter,
    onUsbTargetLens: (CameraLensFilter) -> Unit,
    canDrawOverlays: Boolean,
    overlayRunning: Boolean,
    xposedConnected: Boolean,
    scopedPackages: List<String>,
    currentLanguage: AppLanguage,
    keepAliveEnabled: Boolean,
    autoStartOnBoot: Boolean,
    batteryOptimizationIgnored: Boolean,
    onToggleOverlay: (Boolean) -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onSelectLens: (CameraLensFilter) -> Unit,
    onSelectFps: (Int) -> Unit,
    onLaunchPackage: (String) -> Unit,
    onToggleKeepAlive: (Boolean) -> Unit,
    onToggleAutoStartBoot: (Boolean) -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onExportDiagnostics: () -> Unit,
    onSelectLanguage: (AppLanguage) -> Unit,
    onReplayOnboarding: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        UpdateSettings(updates)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Floating Overlay Section
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.section_floating_overlay),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.Rounded.PictureInPictureAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.setting_floating_controller)) },
                    supportingContent = {
                        Text(
                            stringResource(
                                if (canDrawOverlays) {
                                    R.string.setting_floating_desc_ready
                                } else {
                                    R.string.setting_floating_desc_perm
                                }
                            )
                        )
                    },
                    trailingContent = {
                        if (canDrawOverlays) {
                            Switch(
                                checked = overlayRunning,
                                onCheckedChange = onToggleOverlay
                            )
                        } else {
                            OutlinedButton(onClick = onRequestOverlayPermission) {
                                Text(stringResource(R.string.action_grant))
                            }
                        }
                    }
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // Camera Output Section
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.section_camera_output),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.label_target_lens),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val lenses = CameraLensFilter.entries
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    lenses.forEachIndexed { index, lens ->
                        SegmentedButton(
                            selected = lens == lensFilter,
                            onClick = { onSelectLens(lens) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = lenses.size),
                            label = {
                                Text(
                                    text = stringResource(
                                        when (lens) {
                                            CameraLensFilter.ALL -> R.string.lens_all
                                            CameraLensFilter.BACK -> R.string.lens_back
                                            CameraLensFilter.FRONT -> R.string.lens_front
                                        }
                                    )
                                )
                            }
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.label_frame_rate),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val fpsList = listOf(15, 24, 30, 60)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    fpsList.forEachIndexed { index, fps ->
                        SegmentedButton(
                            selected = fps == targetFps,
                            onClick = { onSelectFps(fps) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = fpsList.size),
                            label = { Text(stringResource(R.string.fps_option, fps)) }
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // LSPosed Scope Section
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.section_lsposed_scope),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(
                        if (xposedConnected) R.string.lsposed_active else R.string.lsposed_not_active
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (xposedConnected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    }
                )
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (scopedPackages.isEmpty()) {
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = { Text(stringResource(R.string.lsposed_no_apps_title)) },
                        supportingContent = {
                            Text(stringResource(R.string.lsposed_no_apps_desc))
                        }
                    )
                } else {
                    Column {
                        scopedPackages.forEachIndexed { idx, pkg ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                            val label = pkg.substringAfterLast('.')
                                .replaceFirstChar { it.uppercase() }
                            ListItem(
                                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                headlineContent = { Text(label) },
                                supportingContent = {
                                    Text(
                                        text = pkg,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                trailingContent = {
                                    FilledTonalIconButton(onClick = { onLaunchPackage(pkg) }) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.Launch,
                                            contentDescription = stringResource(R.string.cd_launch_app, label)
                                        )
                                    }
                                },
                                modifier = Modifier.clickable { onLaunchPackage(pkg) }
                            )
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // System & Background Section (Keep-Alive, Boot, Battery, Diagnostics)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = stringResource(R.string.section_system_background),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.setting_keepalive_title)) },
                        supportingContent = { Text(stringResource(R.string.setting_keepalive_desc)) },
                        trailingContent = {
                            Switch(
                                checked = keepAliveEnabled,
                                onCheckedChange = onToggleKeepAlive
                            )
                        }
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.setting_boot_title)) },
                        supportingContent = { Text(stringResource(R.string.setting_boot_desc)) },
                        trailingContent = {
                            Switch(
                                checked = autoStartOnBoot,
                                onCheckedChange = onToggleAutoStartBoot
                            )
                        }
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            Icon(
                                imageVector = Icons.Rounded.BatteryChargingFull,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.setting_battery_title)) },
                        supportingContent = {
                            Text(
                                stringResource(
                                    if (batteryOptimizationIgnored) {
                                        R.string.setting_battery_unrestricted
                                    } else {
                                        R.string.setting_battery_restricted
                                    }
                                )
                            )
                        },
                        trailingContent = {
                            if (batteryOptimizationIgnored) {
                                Surface(
                                    shape = RoundedCornerShape(100.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer
                                ) {
                                    Text(
                                        text = stringResource(R.string.badge_unrestricted),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                    )
                                }
                            } else {
                                OutlinedButton(onClick = onRequestBatteryExemption) {
                                    Text(stringResource(R.string.action_allow))
                                }
                            }
                        }
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )
                    ListItem(
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = {
                            Icon(
                                imageVector = Icons.Rounded.BugReport,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.setting_diagnostics_title)) },
                        supportingContent = { Text(stringResource(R.string.setting_diagnostics_desc)) },
                        trailingContent = {
                            OutlinedButton(onClick = onExportDiagnostics) {
                                Text(stringResource(R.string.action_export))
                            }
                        },
                        modifier = Modifier.clickable { onExportDiagnostics() }
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        // App Preferences (Language + Replay Onboarding)
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                text = stringResource(R.string.section_app),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = stringResource(R.string.label_language),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val langs = AppLanguage.entries
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    langs.forEachIndexed { index, lang ->
                        SegmentedButton(
                            selected = lang == currentLanguage,
                            onClick = { onSelectLanguage(lang) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = langs.size),
                            label = {
                                Text(
                                    text = stringResource(
                                        when (lang) {
                                            AppLanguage.SYSTEM -> R.string.lang_system
                                            AppLanguage.ENGLISH -> R.string.lang_english
                                            AppLanguage.TURKISH -> R.string.lang_turkish
                                        }
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                }
            }

            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                ListItem(
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    leadingContent = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.HelpOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.setting_replay_tour_title)) },
                    supportingContent = { Text(stringResource(R.string.setting_replay_tour_desc)) },
                    trailingContent = {
                        OutlinedButton(onClick = onReplayOnboarding) {
                            Text(stringResource(R.string.action_show))
                        }
                    },
                    modifier = Modifier.clickable { onReplayOnboarding() }
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        ExperimentalCameraSettings(usbTargetLens, onUsbTargetLens)

        Spacer(Modifier.height(8.dp))
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExperimentalCameraSettings(
    targetLens: CameraLensFilter,
    onSelectLens: (CameraLensFilter) -> Unit
) {
    var showMenu by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.section_experimental), style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = { showMenu = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.usb_lens_title))
        }
    }
    if (showMenu) {
        AlertDialog(
            onDismissRequest = { showMenu = false },
            title = { Text(stringResource(R.string.usb_lens_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.usb_lens_help))
                    Text(stringResource(R.string.usb_lens_choice), style = MaterialTheme.typography.labelLarge)
                    val lenses = CameraLensFilter.entries
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        lenses.forEachIndexed { index, lens ->
                            SegmentedButton(
                                selected = lens == targetLens,
                                onClick = { onSelectLens(lens) },
                                shape = SegmentedButtonDefaults.itemShape(index = index, count = lenses.size),
                                label = { Text(stringResource(when (lens) {
                                    CameraLensFilter.ALL -> R.string.lens_all
                                    CameraLensFilter.BACK -> R.string.lens_back
                                    CameraLensFilter.FRONT -> R.string.lens_front
                                })) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMenu = false }) { Text(stringResource(R.string.usb_lens_done)) }
            }
        )
    }
}
