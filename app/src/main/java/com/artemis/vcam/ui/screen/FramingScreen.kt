package com.artemis.vcam.ui.screen

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Collections
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.artemis.vcam.R
import com.artemis.vcam.diagnostics.DiagnosticExporter
import com.artemis.vcam.model.MediaType
import com.artemis.vcam.overlay.FloatingControlService
import com.artemis.vcam.startup.CoreKeepAliveService
import com.artemis.vcam.store.FramingRepository
import com.artemis.vcam.ui.AppLanguage
import com.artemis.vcam.ui.components.select
import com.artemis.vcam.update.ReleaseUpdates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private enum class AppTab(@StringRes val labelRes: Int, val icon: ImageVector) {
    STUDIO(R.string.tab_studio, Icons.Rounded.Tune),
    LIBRARY(R.string.tab_library, Icons.Rounded.Collections),
    SETTINGS(R.string.tab_settings, Icons.Rounded.Settings)
}

private data class PreviewMedia(val path: String?, val version: Long, val type: MediaType)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FramingScreen(
    updates: ReleaseUpdates,
    currentLanguage: AppLanguage,
    onSelectLanguage: (AppLanguage) -> Unit,
    onReplayOnboarding: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val state = FramingRepository.state.collectAsState()
    val enabled by state.select { it.enabled }
    val media = state.select { PreviewMedia(it.imagePath, it.imageVersion, it.mediaType) }.value
    val usbTargetLens by FramingRepository.usbTargetLens.collectAsState()
    val usbLive by FramingRepository.usbLive.collectAsState()
    val framingLocks by FramingRepository.framingLocks.collectAsState()
    val library by FramingRepository.library.collectAsState()
    val presets by FramingRepository.presets.collectAsState()
    val activePresetSlot by FramingRepository.activePresetSlot.collectAsState()
    val xposedConnected by FramingRepository.xposedServiceConnected.collectAsState()
    val scopedPackages by FramingRepository.scopedPackages.collectAsState()
    val overlayRunning by FloatingControlService.isRunning.collectAsState()
    val playlist by FramingRepository.playlist.collectAsState()
    val playlistActive by FramingRepository.playlistActive.collectAsState()
    val playlistLoop by FramingRepository.playlistLoop.collectAsState()
    val playlistIndex by FramingRepository.playlistIndex.collectAsState()
    val keepAliveEnabled by FramingRepository.keepAliveEnabled.collectAsState()
    val keepAliveRunning by CoreKeepAliveService.isRunning.collectAsState()
    val autoStartOnBoot by FramingRepository.autoStartOnBoot.collectAsState()

    var selectedTabIndex by rememberSaveable { mutableIntStateOf(0) }
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var batteryIgnored by remember { mutableStateOf(DiagnosticExporter.isBatteryOptimizationIgnored(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Settings.canDrawOverlays(context)
                batteryIgnored = DiagnosticExporter.isBatteryOptimizationIgnored(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val scope = rememberCoroutineScope()
    val importError = stringResource(R.string.media_import_error)
    var importing by remember { mutableStateOf(false) }
    var videoAudible by rememberSaveable { mutableStateOf(false) }
    val videoPath = remember(media, library) {
        FramingRepository.localVideoPath(FramingRepository.state.value)
    }
    val activeBitmap by key(media, usbLive) {
        produceState<Bitmap?>(null) {
            if (!usbLive && media.path != null) {
                value = withContext(Dispatchers.IO) { FramingRepository.getActivePreviewBitmap(context) }
            }
        }
    }

    val mediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null && !importing) {
            scope.launch {
                importing = true
                try {
                    if (FramingRepository.importMedia(context, uri)) {
                        FramingRepository.setUsbLive(false)
                    } else {
                        android.widget.Toast.makeText(context, importError, android.widget.Toast.LENGTH_LONG).show()
                    }
                } finally { importing = false }
            }
        }
    }

    val launchPicker = {
        if (!importing) mediaPicker.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
        )
    }

    val requestOverlayPermission = {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        )
        context.startActivity(intent)
    }

    val toggleOverlay: (Boolean) -> Unit = { wantOn ->
        if (!canDrawOverlays) {
            requestOverlayPermission()
        } else if (wantOn) {
            FloatingControlService.start(context)
        } else {
            FloatingControlService.stop(context)
        }
    }

    val currentTab = AppTab.entries[selectedTabIndex]

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                title = {
                    Column {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (xposedConnected && enabled) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.outline
                                        }
                                    )
                            )
                            Text(
                                text = stringResource(
                                    when {
                                        !xposedConnected -> R.string.status_lsposed_inactive
                                        enabled -> R.string.status_lsposed_ready
                                        else -> R.string.status_paused
                                    }
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                actions = {
                    FilledTonalIconToggleButton(
                        checked = overlayRunning,
                        onCheckedChange = toggleOverlay
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PictureInPictureAlt,
                            contentDescription = stringResource(R.string.cd_floating_controller)
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Switch(
                        checked = enabled,
                        onCheckedChange = { checked ->
                            FramingRepository.update(clearPresetHighlight = false) {
                                it.copy(enabled = checked)
                            }
                        },
                        modifier = Modifier.padding(end = 12.dp)
                    )
                }
            )
        },
        bottomBar = {
            NavigationBar {
                AppTab.entries.forEachIndexed { index, tab ->
                    val label = stringResource(tab.labelRes)
                    NavigationBarItem(
                        selected = selectedTabIndex == index,
                        onClick = { selectedTabIndex = index },
                        icon = { Icon(tab.icon, contentDescription = label) },
                        label = { Text(label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (currentTab) {
                AppTab.STUDIO -> StudioTab(
                    state = state,
                    activeBitmap = activeBitmap,
                    videoPath = videoPath.takeUnless { usbLive },
                    mediaVersion = media.version,
                    isVideo = media.type == MediaType.VIDEO,
                    usbLive = usbLive,
                    onToggleUsb = { FramingRepository.setUsbLive(!usbLive) },
                    videoAudible = videoAudible,
                    onToggleVideoAudio = { videoAudible = !videoAudible },
                    framingLocks = framingLocks,
                    onToggleFramingLock = FramingRepository::toggleFramingLock,
                    onPickMedia = launchPicker,
                    onSelectAspect = { preset ->
                        FramingRepository.update { it.copy(aspectRatio = preset) }
                    },
                    onTransform = { gesture ->
                        if (FramingRepository.usbLive.value == usbLive) {
                            FramingRepository.update { current ->
                                if (!usbLive && current.imageVersion != media.version) current
                                else current.applyPreviewGesture(
                                    dxPx = gesture.pan.x,
                                    dyPx = gesture.pan.y,
                                    zoomFactor = gesture.zoomFactor,
                                    rotationDegrees = gesture.rotationDegrees,
                                    focusX = gesture.focus.x,
                                    focusY = gesture.focus.y,
                                    viewW = gesture.viewSize.width.toFloat(),
                                    viewH = gesture.viewSize.height.toFloat(),
                                    srcW = gesture.sourceSize.width,
                                    srcH = gesture.sourceSize.height,
                                    locks = FramingRepository.framingLocks.value
                                )
                            }
                        }
                    },
                    onRotate = {
                        FramingRepository.update { it.rotatedBy90() }
                    },
                    onToggleMirror = {
                        FramingRepository.update { it.copy(mirror = !it.mirror) }
                    },
                    onReset = { FramingRepository.resetFraming() },
                    onZoomChange = { z -> FramingRepository.update { it.copy(zoom = z) } },
                    onRotationChange = { deg -> FramingRepository.update { it.copy(rotationDegrees = deg) } },
                    onHorizontalChange = { h -> FramingRepository.update { it.copy(horizontal = h) } },
                    onVerticalChange = { v -> FramingRepository.update { it.copy(vertical = v) } },
                    onTogglePlay = {
                        FramingRepository.update(clearPresetHighlight = false) {
                            it.copy(playing = !it.playing)
                        }
                    },
                    onRestartVideo = {
                        FramingRepository.update(clearPresetHighlight = false) {
                            it.copy(restartToken = it.restartToken + 1L, playing = true, freezeFrame = false)
                        }
                    },
                    onToggleLoop = {
                        FramingRepository.update(clearPresetHighlight = false) {
                            it.copy(loop = !it.loop)
                        }
                    },
                    onCycleSpeed = {
                        val speeds = listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f)
                        FramingRepository.update(clearPresetHighlight = false) { current ->
                            val idx = speeds.indexOfFirst { abs(it - current.playbackSpeed) < 0.05f }
                            current.copy(playbackSpeed = speeds[(idx + 1) % speeds.size])
                        }
                    },
                    onToggleFreeze = {
                        FramingRepository.update(clearPresetHighlight = false) {
                            it.copy(freezeFrame = !it.freezeFrame)
                        }
                    },
                    onSeekTo = { posMs -> FramingRepository.seekVideoTo(posMs) },
                    onSeekBy = { deltaMs -> FramingRepository.seekVideoBy(deltaMs) }
                )

                AppTab.LIBRARY -> LibraryTab(
                    library = library,
                    activePath = media.path,
                    presets = presets,
                    activePresetSlot = activePresetSlot,
                    hasActiveMedia = media.path != null,
                    playlist = playlist,
                    playlistActive = playlistActive,
                    playlistLoop = playlistLoop,
                    playlistIndex = playlistIndex,
                    onApplyPreset = { slot -> FramingRepository.applyPreset(context, slot) },
                    onSavePreset = { slot -> FramingRepository.savePreset(slot) },
                    onClearPreset = { slot -> FramingRepository.clearPreset(slot) },
                    onSelectMedia = { id ->
                        if (FramingRepository.selectMediaItem(context, id)) FramingRepository.setUsbLive(false)
                    },
                    onDeleteMedia = { id -> FramingRepository.deleteMediaItem(context, id) },
                    onAddMedia = launchPicker,
                    onAddToPlaylist = { id -> FramingRepository.addToPlaylist(id) },
                    onRemoveFromPlaylist = { id -> FramingRepository.removeFromPlaylist(id) },
                    onMovePlaylistItem = { idx, delta -> FramingRepository.movePlaylistItem(idx, delta) },
                    onClearPlaylist = { FramingRepository.clearPlaylist() },
                    onTogglePlaylistActive = { FramingRepository.setPlaylistActive(context, !playlistActive) },
                    onTogglePlaylistLoop = { FramingRepository.setPlaylistLoop(!playlistLoop) },
                    onPlaylistPrev = { FramingRepository.playlistPrev(context) },
                    onPlaylistNext = { FramingRepository.playlistNext(context) }
                )

                AppTab.SETTINGS -> SettingsTab(
                    updates = updates,
                    lensFilter = state.select { it.lensFilter }.value,
                    targetFps = state.select { it.targetFps }.value,
                    usbTargetLens = usbTargetLens,
                    onUsbTargetLens = FramingRepository::setUsbTargetLens,
                    canDrawOverlays = canDrawOverlays,
                    overlayRunning = overlayRunning,
                    xposedConnected = xposedConnected,
                    scopedPackages = scopedPackages,
                    currentLanguage = currentLanguage,
                    keepAliveEnabled = keepAliveEnabled || keepAliveRunning,
                    autoStartOnBoot = autoStartOnBoot,
                    batteryOptimizationIgnored = batteryIgnored,
                    onToggleOverlay = toggleOverlay,
                    onRequestOverlayPermission = requestOverlayPermission,
                    onSelectLens = { lens ->
                        FramingRepository.update(clearPresetHighlight = false) { it.copy(lensFilter = lens) }
                    },
                    onSelectFps = { fps ->
                        FramingRepository.update(clearPresetHighlight = false) { it.copy(targetFps = fps) }
                    },
                    onLaunchPackage = { pkg ->
                        val launchIntent = context.packageManager.getLaunchIntentForPackage(pkg)
                        if (launchIntent != null) {
                            context.startActivity(launchIntent)
                        }
                    },
                    onToggleKeepAlive = { wantOn ->
                        FramingRepository.setKeepAliveEnabled(wantOn)
                        if (wantOn) {
                            CoreKeepAliveService.start(context)
                        } else {
                            CoreKeepAliveService.stop(context)
                        }
                    },
                    onToggleAutoStartBoot = { wantOn ->
                        FramingRepository.setAutoStartOnBoot(wantOn)
                    },
                    onRequestBatteryExemption = {
                        runCatching {
                            val intent = Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            )
                            context.startActivity(intent)
                        }.onFailure {
                            runCatching {
                                context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            }
                        }
                    },
                    onExportDiagnostics = {
                        DiagnosticExporter.exportAndShare(context)
                    },
                    onSelectLanguage = onSelectLanguage,
                    onReplayOnboarding = onReplayOnboarding
                )
            }
        }
    }
}
