package com.artemis.vcam.diagnostics

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.FileProvider
import com.artemis.vcam.R
import com.artemis.vcam.engine.FrameStreamHost
import com.artemis.vcam.overlay.FloatingControlService
import com.artemis.vcam.startup.CoreKeepAliveService
import com.artemis.vcam.store.FramingRepository
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight in-memory diagnostic ring buffer and local JSON report exporter
 * shared via Android's standard ShareSheet (FileProvider).
 */
object DiagnosticExporter {
    private const val MAX_EVENTS = 120
    private const val PROVIDER_SUFFIX = ".diagnostics"

    private val lock = Any()
    private val events = ArrayDeque<String>(MAX_EVENTS)

    fun record(tag: String, message: String) {
        val ts = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date())
        val line = "[$ts][$tag] $message"
        synchronized(lock) {
            if (events.size >= MAX_EVENTS) {
                events.removeFirst()
            }
            events.addLast(line)
        }
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun buildReportJson(context: Context): String {
        FramingRepository.ensureInitialized(context)
        val st = FramingRepository.state.value
        val pkgInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull()

        val root = JSONObject()
        root.put("generatedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US).format(Date()))

        root.put(
            "app",
            JSONObject()
                .put("packageName", context.packageName)
                .put("versionName", pkgInfo?.versionName ?: "unknown")
                .put("versionCode", pkgInfo?.longVersionCode ?: -1L)
        )

        root.put(
            "device",
            JSONObject()
                .put("manufacturer", Build.MANUFACTURER)
                .put("model", Build.MODEL)
                .put("androidRelease", Build.VERSION.RELEASE)
                .put("sdkInt", Build.VERSION.SDK_INT)
                .put("supportedAbis", JSONArray(Build.SUPPORTED_ABIS.toList()))
        )

        root.put(
            "status",
            JSONObject()
                .put("xposedServiceConnected", FramingRepository.xposedServiceConnected.value)
                .put("scopedPackages", JSONArray(FramingRepository.scopedPackages.value))
                .put("activeStreams", FrameStreamHost.activeStreamCount.value)
                .put("canDrawOverlays", Settings.canDrawOverlays(context))
                .put("floatingOverlayRunning", FloatingControlService.isRunning.value)
                .put("keepAliveEnabled", FramingRepository.keepAliveEnabled.value)
                .put("keepAliveRunning", CoreKeepAliveService.isRunning.value)
                .put("autoStartOnBoot", FramingRepository.autoStartOnBoot.value)
                .put("batteryOptimizationIgnored", isBatteryOptimizationIgnored(context))
        )

        root.put(
            "framing",
            JSONObject()
                .put("enabled", st.enabled)
                .put("mediaType", st.mediaType.name)
                .put("hasMedia", st.imagePath != null)
                .put("aspectRatio", st.aspectRatio.name)
                .put("zoom", st.zoom.toDouble())
                .put("rotationDegrees", st.rotationDegrees.toDouble())
                .put("mirror", st.mirror)
                .put("lensFilter", st.lensFilter.name)
                .put("targetFps", st.targetFps)
                .put("videoDurationMs", st.videoDurationMs)
                .put("libraryCount", FramingRepository.library.value.size)
                .put("presetCount", FramingRepository.presets.value.size)
                .put("playlistCount", FramingRepository.playlist.value.size)
                .put("playlistActive", FramingRepository.playlistActive.value)
        )

        val logArr = JSONArray()
        synchronized(lock) {
            events.forEach { logArr.put(it) }
        }
        root.put("recentEvents", logArr)

        return root.toString(2)
    }

    fun exportAndShare(context: Context): Boolean {
        return runCatching {
            val dir = File(context.cacheDir, "diagnostics").apply { mkdirs() }
            // Keep cache tidy (remove older diagnostic files)
            dir.listFiles()?.forEach { it.delete() }

            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "openvcam-diagnostics-$stamp.json")
            outFile.writeText(buildReportJson(context))

            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}$PROVIDER_SUFFIX",
                outFile
            )
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "OpenVCam Diagnostics ($stamp)")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(
                sendIntent,
                context.getString(R.string.diag_share_chooser)
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            record("Diagnostics", "Exported ${outFile.name} (${outFile.length()} bytes)")
            true
        }.onFailure {
            record("Diagnostics", "Export failed: ${it.message}")
        }.getOrDefault(false)
    }
}
