package com.artemis.vcam.overlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.artemis.vcam.R
import com.artemis.vcam.model.FramingState
import com.artemis.vcam.model.MediaType
import com.artemis.vcam.overlay.OverlayStyle.Tone
import com.artemis.vcam.store.FramingRepository
import com.artemis.vcam.ui.AppLocaleManager
import com.artemis.vcam.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Hosts the non-focusable control panel and the separate framing touchpad window. */
class FloatingControlService : Service() {
    private lateinit var windowManager: WindowManager
    private lateinit var viewContext: Context
    private lateinit var style: OverlayStyle
    private val prefs by lazy { getSharedPreferences(OVERLAY_PREFS, Context.MODE_PRIVATE) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val refitWindows = Runnable {
        val area = availableSize()
        controls?.fit(area)
        touchpad?.fit(area)
    }

    private var controls: Controls? = null
    private var touchpad: Touchpad? = null
    private var alphaIndex = 0

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleManager.wrapContext(newBase))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        FramingRepository.ensureInitialized(this)
        val windowContext = overlayContext()
        windowManager = windowContext.getSystemService(WindowManager::class.java)!!
        viewContext = AppLocaleManager.wrapContext(windowContext)
        style = OverlayStyle(viewContext)
        alphaIndex = prefs.getInt(KEY_ALPHA_IDX, 0).coerceIn(ALPHA_LEVELS.indices)
        startForegroundCompat()
        observeRepository()
    }

    @Suppress("DEPRECATION")
    private fun overlayContext(): Context {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return this
        val display = (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay
        return createDisplayContext(display).createWindowContext(
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val expand = when (intent?.action) {
            ACTION_EXPAND -> true
            ACTION_COLLAPSE -> false
            else -> null
        }
        if (!showControls(expand) && touchpad == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        scheduleRefit()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        mainHandler.removeCallbacksAndMessages(null)
        touchpad?.window?.dismiss()
        controls?.window?.dismiss()
        touchpad = null
        controls = null
        FramingRepository.setScopeOverlayVisible(false)
        _isRunning.value = false
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val manager = getSystemService(NotificationManager::class.java)!!
        val channel = NotificationChannel(
            CHANNEL_ID, getString(R.string.overlay_notif_channel_name), NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.overlay_notif_channel_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this, 1, Intent(this, FloatingControlService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(getString(R.string.overlay_notif_title))
            .setContentText(getString(R.string.overlay_notif_text_windows))
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null, getString(R.string.overlay_action_stop), stopIntent).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun showControls(expand: Boolean? = null): Boolean {
        controls?.let {
            if (expand != null) it.setExpanded(expand)
            return true
        }
        if (!Settings.canDrawOverlays(this)) return false
        val next = Controls(newWindow(R.string.app_name, KEY_X, KEY_Y, dp(16), dp(180)))
        next.setExpanded(expand == true)
        if (!next.window.show()) return false
        controls = next
        next.updateState(FramingRepository.state.value, null)
        next.updatePresets()
        next.updatePlaylist()
        next.updateHookBanner()
        next.updateTouchpadButton()
        touchpad?.updateRestoreButton()
        if (!_isRunning.value) {
            FramingRepository.setScopeOverlayVisible(true)
            _isRunning.value = true
        }
        return true
    }

    private fun closeControls() {
        val previous = controls ?: return
        controls = null
        previous.window.dismiss()
        touchpad?.updateRestoreButton() ?: stopSelf()
    }

    private fun toggleTouchpad() {
        if (touchpad != null) closeTouchpad() else showTouchpad()
    }

    private fun showTouchpad() {
        if (!Settings.canDrawOverlays(this)) {
            toast(R.string.overlay_touchpad_unavailable)
            return
        }
        val area = availableSize()
        val origin = initialTouchpadPosition(area)
        val next = Touchpad(newWindow(R.string.overlay_touchpad_title, KEY_PAD_X, KEY_PAD_Y, origin.first, origin.second))
        next.fit(area, heightHint = dp(PAD_HEIGHT_DP))
        if (!next.window.show()) {
            toast(R.string.overlay_touchpad_unavailable)
            return
        }
        touchpad = next
        next.updateReadout(FramingRepository.state.value)
        next.updateRestoreButton()
        controls?.updateTouchpadButton()
    }

    private fun closeTouchpad() {
        val previous = touchpad ?: return
        touchpad = null
        previous.window.dismiss()
        controls?.updateTouchpadButton() ?: stopSelf()
    }

    private fun initialTouchpadPosition(area: Size): Pair<Int, Int> {
        val edge = dp(8)
        val width = dp(PAD_WIDTH_DP)
        val height = dp(PAD_HEIGHT_DP)
        val panel = controls?.window ?: return edge to edge
        val right = panel.windowX + panel.width + edge
        val left = panel.windowX - width - edge
        val below = panel.windowY + panel.height + edge
        return when {
            right + width + edge <= area.width -> right to panel.windowY
            left >= edge -> left to panel.windowY
            panel.windowY >= height + 2 * edge -> panel.windowX to (panel.windowY - height - edge)
            below + height + edge <= area.height -> panel.windowX to below
            // If both cannot fit side by side, keep the panel's title bar reachable.
            area.height - height - edge >= panel.windowY + dp(56) -> panel.windowX to (area.height - height - edge)
            else -> panel.windowX to edge
        }
    }

    private fun newWindow(title: Int, keyX: String, keyY: String, defaultX: Int, defaultY: Int): OverlayWindow =
        OverlayWindow(viewContext, windowManager, getString(title), prefs.getInt(keyX, defaultX), prefs.getInt(keyY, defaultY)) { x, y ->
            prefs.edit().putInt(keyX, x).putInt(keyY, y).apply()
        }.apply {
            setOnApplyWindowInsetsListener { _, insets ->
                scheduleRefit()
                insets
            }
        }

    private fun scheduleRefit() {
        mainHandler.removeCallbacks(refitWindows)
        mainHandler.post(refitWindows)
    }

    private fun availableSize(): Size = OverlayWindow.availableSize(viewContext, windowManager)

    private fun observeRepository() {
        serviceScope.launch {
            var previous: FramingState? = null
            FramingRepository.state.collect { state ->
                val old = previous
                controls?.updateState(state, old)
                if (readoutChanged(state, old)) touchpad?.updateReadout(state)
                if (state.enabled != old?.enabled) controls?.updateHookBanner()
                previous = state
            }
        }
        watch(FramingRepository.presets, FramingRepository.activePresetSlot) { controls?.updatePresets() }
        watch(FramingRepository.playlist, FramingRepository.playlistActive) { controls?.updatePlaylist() }
        watch(
            FramingRepository.activeHookPackage, FramingRepository.activeHookResolution,
            FramingRepository.xposedServiceConnected, FramingRepository.scopedPackages
        ) { controls?.updateHookBanner() }
    }

    private fun watch(vararg flows: StateFlow<*>, update: () -> Unit) {
        flows.forEach { flow -> serviceScope.launch { flow.collect { update() } } }
    }

    private fun triggerReopenTarget() {
        val packageName = FramingRepository.scopedPackages.value.singleOrNull() ?: return
        val opened = runCatching {
            // Refresh the repository-managed grant even when the target is already visible.
            if (!FramingRepository.grantScopedStatusVisibility(packageName)) return@runCatching false
            val launch = packageManager.getLaunchIntentForPackage(packageName) ?: return@runCatching false
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
        if (!opened) toast(R.string.overlay_reopen_failed)
    }

    private fun applyTouchpadTransform(panX: Float, panY: Float, zoomFactor: Float, rotation: Float) {
        FramingRepository.update { state ->
            state.copy(
                horizontal = state.horizontal + panX,
                vertical = state.vertical + panY,
                zoom = if (zoomFactor != 1f) state.zoomBy(zoomFactor) else state.zoom,
                rotationDegrees = state.rotationDegrees + (if (state.mirror) -rotation else rotation)
            )
        }
    }

    private inner class Controls(val window: OverlayWindow) {
        private val bubble = style.button(
            getString(R.string.overlay_bubble_label), getString(R.string.overlay_expand_controls),
            size = 16f, radius = 32, tone = Tone.PRIMARY
        ) { setExpanded(true) }
        private val card = style.card()
        private val opacity = style.button("◐", size = 19f) {
            alphaIndex = (alphaIndex + 1) % ALPHA_LEVELS.size
            prefs.edit().putInt(KEY_ALPHA_IDX, alphaIndex).apply()
            updateOpacity()
        }
        private val feed = style.button("") {
            FramingRepository.update(clearPresetHighlight = false) { it.copy(enabled = !it.enabled) }
        }
        private val status = style.label(size = 14f, strong = true).apply {
            gravity = Gravity.CENTER
            minHeight = dp(48)
            background = style.tintBackground()
            fontFeatureSettings = "tnum"
        }
        private val hookStatus = style.label(size = 12f).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        private val reopen = style.button(getString(R.string.overlay_action_reopen), size = 13f) { triggerReopenTarget() }
        private val touchpadButton = style.button(getString(R.string.overlay_touchpad_open), tone = Tone.TONAL) { toggleTouchpad() }
        private val mirror = icon("⇆", R.string.cd_mirror) {
            FramingRepository.update { it.copy(mirror = !it.mirror) }
        }
        private val presets = (1..4).map { slot ->
            style.button("P$slot", getString(R.string.preset_title, slot)) {
                if (FramingRepository.presets.value.containsKey(slot)) {
                    FramingRepository.applyPreset(this@FloatingControlService, slot)
                } else {
                    FramingRepository.savePreset(slot)
                }
            }.apply {
                setOnLongClickListener {
                    FramingRepository.savePreset(slot)
                    true
                }
            }
        }
        private val playPause = icon("▶", R.string.video_play) {
            FramingRepository.update(clearPresetHighlight = false) { it.copy(playing = !it.playing) }
        }
        private val speed = style.button("", size = 13f) {
            FramingRepository.update(clearPresetHighlight = false) { state ->
                val index = PLAYBACK_SPEEDS.indexOfFirst { abs(it - state.playbackSpeed) < 0.05f }
                state.copy(playbackSpeed = PLAYBACK_SPEEDS[(index + 1) % PLAYBACK_SPEEDS.size])
            }
        }
        private val freeze = icon("❄", R.string.video_freeze) {
            FramingRepository.update(clearPresetHighlight = false) { it.copy(freezeFrame = !it.freezeFrame) }
        }
        private val video = style.row().apply {
            addWeighted(icon("−5", R.string.cd_seek_back_5s) { FramingRepository.seekVideoBy(-5_000L) })
            addWeighted(playPause)
            addWeighted(icon("+5", R.string.cd_seek_forward_5s) { FramingRepository.seekVideoBy(5_000L) })
            addWeighted(speed, weight = 1.15f)
            addWeighted(freeze)
        }
        private val playlistToggle = style.button("", size = 13f) {
            FramingRepository.setPlaylistActive(this@FloatingControlService, !FramingRepository.playlistActive.value)
        }
        private val playlist = style.row().apply {
            addWeighted(icon("⏮", R.string.cd_playlist_prev) { FramingRepository.playlistPrev(this@FloatingControlService) })
            addWeighted(playlistToggle, weight = 2f)
            addWeighted(icon("⏭", R.string.cd_playlist_next) { FramingRepository.playlistNext(this@FloatingControlService) })
        }
        private val playback = sectionLabel(R.string.overlay_section_playback)
        private var expanded = false

        init {
            val header = style.row().apply {
                addWeighted(dragTitle(window, R.string.app_name))
                addHeaderIcon(opacity)
                addHeaderIcon(icon("−", R.string.overlay_collapse_controls) { setExpanded(false) })
                addHeaderIcon(icon("×", R.string.overlay_close_controls) { closeControls() })
            }
            card.addBlock(header)
            val content = LinearLayout(viewContext).apply {
                orientation = LinearLayout.VERTICAL
                addBlock(style.row().apply {
                    addWeighted(feed)
                    addWeighted(status, weight = 1.6f)
                })
                addBlock(touchpadButton, top = 8)
                addBlock(style.row().apply {
                    setPadding(dp(10), dp(3), dp(4), dp(3))
                    minimumHeight = dp(44)
                    background = style.tintBackground()
                    addWeighted(hookStatus)
                    addView(reopen, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(6) })
                }, top = 6)
                addBlock(sectionLabel(R.string.overlay_section_framing), top = 12)
                buildFramingRows(this)
                addBlock(sectionLabel(R.string.section_quick_presets), top = 12)
                addBlock(style.row().apply { presets.forEach { addWeighted(it) } }, top = 4)
                addBlock(style.label(getString(R.string.overlay_preset_hint), 11f), top = 3)
                addBlock(playback, top = 12)
                addBlock(video, top = 4)
                addBlock(playlist, top = 6)
                addBlock(style.button(getString(R.string.overlay_open_studio)) {
                    startActivity(Intent(this@FloatingControlService, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }, top = 10)
            }
            card.addBlock(ScrollView(viewContext).apply {
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, top = 8)

            window.addView(bubble, FrameLayout.LayoutParams(MATCH_PARENT, dp(BUBBLE_DP)))
            bubble.elevation = dp(6).toFloat()
            window.makeDraggable(bubble)
            window.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            updateOpacity()
        }

        private fun buildFramingRows(content: LinearLayout) {
            fun row(top: Int, vararg buttons: Button) {
                content.addBlock(style.row().apply {
                    layoutDirection = View.LAYOUT_DIRECTION_LTR
                    buttons.forEach { addWeighted(it) }
                }, top = top)
            }
            row(4,
                repeatIcon("−", R.string.overlay_zoom_out) { FramingRepository.update { it.copy(zoom = it.zoom - ZOOM_STEP) } },
                repeatIcon("↑", R.string.overlay_pan_up) { FramingRepository.update { it.copy(vertical = it.vertical - PAN_STEP) } },
                repeatIcon("+", R.string.overlay_zoom_in) { FramingRepository.update { it.copy(zoom = it.zoom + ZOOM_STEP) } }
            )
            row(4,
                repeatIcon("←", R.string.overlay_pan_left) { FramingRepository.update { it.copy(horizontal = it.horizontal - PAN_STEP) } },
                icon("◎", R.string.cd_reset_framing) { FramingRepository.resetFraming() },
                repeatIcon("→", R.string.overlay_pan_right) { FramingRepository.update { it.copy(horizontal = it.horizontal + PAN_STEP) } }
            )
            row(4,
                icon("90°", R.string.cd_rotate_90, size = 15f) { FramingRepository.update { it.rotatedBy90() } },
                repeatIcon("↓", R.string.overlay_pan_down) { FramingRepository.update { it.copy(vertical = it.vertical + PAN_STEP) } },
                mirror
            )
            com.artemis.vcam.shim.legacy.StretchRows.addTo(content)
        }

        fun setExpanded(expand: Boolean) {
            expanded = expand
            bubble.visibility = if (expand) View.GONE else View.VISIBLE
            card.visibility = if (expand) View.VISIBLE else View.GONE
            fit(availableSize())
        }

        fun fit(area: Size) {
            val width = dp(if (expanded) PANEL_WIDTH_DP else BUBBLE_DP)
            val limit = dp(if (expanded) PANEL_MAX_HEIGHT_DP else BUBBLE_DP)
            window.fit(area, width, limit, if (expanded) window.height else limit)
        }

        private fun updateOpacity() {
            window.alpha = ALPHA_LEVELS[alphaIndex]
            val description = getString(R.string.overlay_opacity_cd, (window.alpha * 100).roundToInt())
            opacity.contentDescription = description
            opacity.tooltipText = description
        }

        fun updateTouchpadButton() {
            val opened = touchpad != null
            touchpadButton.text = getString(if (opened) R.string.overlay_touchpad_close else R.string.overlay_touchpad_open)
            paintSelection(touchpadButton, opened, Tone.TONAL)
        }

        fun updateState(state: FramingState, previous: FramingState?) {
            if (state.enabled != previous?.enabled) {
                feed.text = getString(if (state.enabled) R.string.overlay_state_on else R.string.overlay_state_off)
                feed.contentDescription = getString(if (state.enabled) R.string.overlay_feed_disable else R.string.overlay_feed_enable)
                paintSelection(feed, state.enabled)
                style.paint(bubble, if (state.enabled) Tone.PRIMARY else Tone.NEUTRAL, radius = 32)
            }
            if (readoutChanged(state, previous)) status.text = framingReadout(state)
            if (state.mirror != previous?.mirror) paintSelection(mirror, state.mirror)
            val isVideo = state.mediaType == MediaType.VIDEO
            if (state.mediaType != previous?.mediaType) {
                video.visibility = if (isVideo) View.VISIBLE else View.GONE
                updatePlaybackHeading()
            }
            if (!isVideo) return
            if (state.mediaType != previous?.mediaType || state.playing != previous?.playing) {
                playPause.text = if (state.playing) "⏸" else "▶"
                describe(playPause, if (state.playing) R.string.video_pause else R.string.video_play)
            }
            if (state.mediaType != previous?.mediaType || state.playbackSpeed != previous?.playbackSpeed) {
                val label = state.playbackSpeed.toString().removeSuffix(".0")
                speed.text = "$label×"
                speed.contentDescription = getString(R.string.overlay_playback_speed, label)
            }
            if (state.mediaType != previous?.mediaType || state.freezeFrame != previous?.freezeFrame) {
                paintSelection(freeze, state.freezeFrame)
            }
        }

        fun updatePresets() {
            val saved = FramingRepository.presets.value
            val active = FramingRepository.activePresetSlot.value
            presets.forEachIndexed { index, button ->
                val slot = index + 1
                val hasPreset = saved.containsKey(slot)
                val description = if (hasPreset) R.string.preset_title else R.string.cd_save_preset
                button.contentDescription = getString(description, slot)
                paintSelection(button, slot == active, if (hasPreset) Tone.TONAL else Tone.NEUTRAL)
            }
        }

        fun updatePlaylist() {
            val active = FramingRepository.playlistActive.value
            playlist.visibility = if (FramingRepository.playlist.value.isNotEmpty()) View.VISIBLE else View.GONE
            val tag = getString(R.string.overlay_playlist_short)
            playlistToggle.text = if (active) "⏹ $tag" else "▶ $tag"
            describe(playlistToggle, if (active) R.string.playlist_stop else R.string.playlist_play)
            paintSelection(playlistToggle, active)
            updatePlaybackHeading()
        }

        private fun updatePlaybackHeading() {
            playback.visibility = if (video.visibility == View.VISIBLE || playlist.visibility == View.VISIBLE) {
                View.VISIBLE
            } else View.GONE
        }

        fun updateHookBanner() {
            val enabled = FramingRepository.state.value.enabled
            val activePackage = FramingRepository.activeHookPackage.value
            val connected = FramingRepository.xposedServiceConnected.value
            hookStatus.setTextColor(if (enabled && activePackage != null) style.accentColor else style.mutedColor)
            hookStatus.text = when {
                !enabled -> getString(R.string.status_paused)
                activePackage != null -> {
                    val appLabel = activePackage.substringAfterLast('.').replaceFirstChar { it.uppercase() }
                    val resolution = FramingRepository.activeHookResolution.value
                    if (resolution == null) getString(R.string.overlay_hook_live, appLabel)
                    else getString(R.string.overlay_hook_live_res, appLabel, resolution)
                }
                !connected -> getString(R.string.overlay_hook_lsposed_off)
                else -> getString(R.string.overlay_hook_reopen_hint)
            }
            reopen.visibility = if (enabled && activePackage == null && connected &&
                FramingRepository.scopedPackages.value.size == 1
            ) View.VISIBLE else View.GONE
        }
    }

    private inner class Touchpad(val window: OverlayWindow) {
        private val surface = FramingTouchpadView(viewContext, style.guideColor, ::applyTouchpadTransform).apply {
            background = style.padBackground()
            minimumHeight = dp(144)
            twistEnabled = prefs.getBoolean(KEY_PAD_TWIST, false)
        }
        private val status = style.label(size = 15f, strong = true).apply {
            gravity = Gravity.CENTER
            fontFeatureSettings = "tnum"
            setPadding(dp(8), dp(2), dp(8), dp(2))
            background = style.tintBackground()
        }
        private val hint = style.label(size = 11f).apply {
            gravity = Gravity.CENTER
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            background = style.tintBackground()
        }
        private val restoreControls = icon("⊞", R.string.overlay_expand_controls) {
            if (!showControls(expand = true)) toast(R.string.overlay_controls_unavailable)
        }
        private val twist = icon("↻", R.string.overlay_touchpad_twist_on) {
            surface.twistEnabled = !surface.twistEnabled
            prefs.edit().putBoolean(KEY_PAD_TWIST, surface.twistEnabled).apply()
            updateTwist()
        }

        init {
            val card = style.card()
            card.addBlock(style.row().apply {
                addWeighted(dragTitle(window, R.string.overlay_touchpad_title))
                addHeaderIcon(restoreControls)
                addHeaderIcon(twist)
                addHeaderIcon(icon("×", R.string.overlay_touchpad_close) { closeTouchpad() })
            })
            surface.addView(status, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER))
            surface.addView(hint, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply {
                setMargins(dp(4), 0, dp(4), dp(4))
            })
            card.addBlock(surface, top = 6)
            window.addView(card, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            updateRestoreButton()
            updateTwist()
        }

        fun fit(area: Size, heightHint: Int = window.height) {
            window.fit(area, dp(PAD_WIDTH_DP), dp(PAD_HEIGHT_DP), heightHint)
        }

        fun updateReadout(state: FramingState) {
            status.text = framingReadout(state)
        }

        fun updateRestoreButton() {
            restoreControls.visibility = if (controls == null) View.VISIBLE else View.GONE
        }

        private fun updateTwist() {
            val enabled = surface.twistEnabled
            hint.text = getString(if (enabled) R.string.overlay_touchpad_hint_twist else R.string.overlay_touchpad_hint)
            describe(twist, if (enabled) R.string.overlay_touchpad_twist_off else R.string.overlay_touchpad_twist_on)
            paintSelection(twist, enabled)
        }
    }

    private fun dragTitle(window: OverlayWindow, title: Int): TextView =
        style.label("⠿  ${getString(title)}", size = 15f, strong = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            tooltipText = getString(R.string.overlay_drag_window)
            window.makeDraggable(this)
        }

    private fun sectionLabel(title: Int): TextView = style.label(getString(title), size = 13f, strong = true)

    private fun icon(text: String, description: Int, size: Float = 19f, action: () -> Unit): Button =
        style.button(text, size = size, action = action).apply { describe(this, description) }

    private fun describe(button: Button, description: Int) {
        val value = getString(description)
        button.contentDescription = value
        button.tooltipText = value
    }

    private fun repeatIcon(text: String, description: Int, action: () -> Unit): Button =
        icon(text, description, action = action).apply {
            // Keep standard click/accessibility semantics; only a held physical press repeats.
            tooltipText = null
            val repeat = object : Runnable {
                override fun run() {
                    if (!isAttachedToWindow || !isShown || !isPressed) return
                    action()
                    mainHandler.postDelayed(this, REPEAT_INTERVAL_MS)
                }
            }
            setOnLongClickListener {
                action()
                if (isPressed) mainHandler.postDelayed(repeat, REPEAT_INTERVAL_MS)
                true
            }
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    mainHandler.removeCallbacks(repeat)
                }
                false
            }
        }

    private fun paintSelection(button: Button, selected: Boolean, normal: Tone = Tone.NEUTRAL) {
        button.isSelected = selected
        style.paint(button, if (selected) Tone.PRIMARY else normal)
    }

    private fun LinearLayout.addBlock(view: View, top: Int = 0) {
        addView(view, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) })
    }

    private fun LinearLayout.addWeighted(view: View, weight: Float = 1f) {
        val gap = if (childCount == 0) 0 else dp(4)
        addView(view, LinearLayout.LayoutParams(0, WRAP_CONTENT, weight).apply { marginStart = gap })
    }

    private fun LinearLayout.addHeaderIcon(button: Button) {
        addView(button, LinearLayout.LayoutParams(dp(48), WRAP_CONTENT).apply { marginStart = dp(4) })
    }

    private fun framingReadout(state: FramingState): String {
        val reading = getString(R.string.overlay_framing_value, zoomPercent(state), rotationDegrees(state))
        return if (state.mirror) "$reading · ${getString(R.string.badge_mirror_short)}" else reading
    }

    private fun readoutChanged(state: FramingState, previous: FramingState?): Boolean =
        previous == null || zoomPercent(state) != zoomPercent(previous) ||
            rotationDegrees(state) != rotationDegrees(previous) || state.mirror != previous.mirror

    private fun zoomPercent(state: FramingState): Int = (state.zoom * 100).roundToInt()

    private fun rotationDegrees(state: FramingState): Int = state.rotationDegrees.roundToInt() % 360

    private fun toast(message: Int) = Toast.makeText(viewContext, message, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int): Int = style.dp(value)

    companion object {
        private const val CHANNEL_ID = "openvcam_floating_controls"
        private const val NOTIF_ID = 1001
        private const val OVERLAY_PREFS = "openvcam_overlay"
        private const val KEY_X = "x"
        private const val KEY_Y = "y"
        private const val KEY_ALPHA_IDX = "alpha_idx"
        private const val KEY_PAD_X = "touchpad_x"
        private const val KEY_PAD_Y = "touchpad_y"
        private const val KEY_PAD_TWIST = "touchpad_twist"
        private const val BUBBLE_DP = 56
        private const val PANEL_WIDTH_DP = 304
        private const val PANEL_MAX_HEIGHT_DP = 620
        private const val PAD_WIDTH_DP = 256
        private const val PAD_HEIGHT_DP = 222
        private const val PAN_STEP = 0.04f
        private const val ZOOM_STEP = 0.10f
        private const val REPEAT_INTERVAL_MS = 60L
        private val ALPHA_LEVELS = floatArrayOf(1f, 0.85f, 0.70f)
        private val PLAYBACK_SPEEDS = floatArrayOf(0.5f, 1f, 1.25f, 1.5f, 2f)

        const val ACTION_START = "com.artemis.vcam.overlay.START"
        const val ACTION_STOP = "com.artemis.vcam.overlay.STOP"
        const val ACTION_EXPAND = "com.artemis.vcam.overlay.EXPAND"
        const val ACTION_COLLAPSE = "com.artemis.vcam.overlay.COLLAPSE"

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

        fun start(context: Context) {
            context.startForegroundService(Intent(context, FloatingControlService::class.java).setAction(ACTION_START))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, FloatingControlService::class.java).setAction(ACTION_STOP))
        }
    }
}
