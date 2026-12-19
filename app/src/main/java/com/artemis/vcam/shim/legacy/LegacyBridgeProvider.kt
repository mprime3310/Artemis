package com.artemis.vcam.shim.legacy

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * App-side bridge for classic-Xposed loaders (MochiCloner etc.). Runs inside the Open-Vcam process and
 * exposes the live framing state plus the active image/MP4 to the hooked (cloned) app.
 * It reads Open-Vcam's own FramingRepository by reflection, so it needs no changes to the original code.
 */
class LegacyBridgeProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun repo(): Any {
        val cls = Class.forName("com.artemis.vcam.store.FramingRepository")
        val inst = cls.getField("INSTANCE").get(null)!!
        cls.getMethod("ensureInitialized", android.content.Context::class.java).invoke(inst, context!!.applicationContext)
        return inst
    }

    private fun currentState(repo: Any): Any {
        val flow = repo.javaClass.getMethod("getState").invoke(repo)!!
        return flow.javaClass.getMethod("getValue").invoke(flow)!!
    }

    private fun Any.get(name: String): Any? = javaClass.getMethod(name).invoke(this)

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method != "getState") return Bundle().apply { putString("error", "UNKNOWN_METHOD") }
        return runCatching {
            val r = repo()
            val s = currentState(r)
            Bundle().apply {
                putBoolean("usb_live", false)
                putString("usb_target_lens", "ALL")
                putBoolean("enabled", s.get("getEnabled") as Boolean)
                putLong("image_version", s.get("getImageVersion") as Long)
                putString("aspect", (s.get("getAspectRatio") as Enum<*>).name)
                putFloat("zoom", s.get("getZoom") as Float)
                putFloat("horizontal", s.get("getHorizontal") as Float)
                putFloat("vertical", s.get("getVertical") as Float)
                putFloat("rotation_deg", s.get("getRotationDegrees") as Float)
                putBoolean("mirror", s.get("getMirror") as Boolean)
                putString("lens_filter", (s.get("getLensFilter") as Enum<*>).name)
                putInt("target_fps", s.get("getTargetFps") as Int)
                putString("media_type", (s.get("getMediaType") as Enum<*>).name)
                putBoolean("playing", s.get("getPlaying") as Boolean)
                putBoolean("loop", s.get("getLoop") as Boolean)
                putFloat("playback_speed", s.get("getPlaybackSpeed") as Float)
                putBoolean("freeze_frame", s.get("getFreezeFrame") as Boolean)
                putLong("restart_token", s.get("getRestartToken") as Long)
                putLong("video_duration_ms", s.get("getVideoDurationMs") as Long)
                putLong("seek_target_ms", s.get("getSeekTargetMs") as Long)
                putLong("seek_token", s.get("getSeekToken") as Long)
                putLong("video_anchor_pos", privateLong(r, "videoAnchorPosMs"))
                putLong("video_anchor_time", privateLong(r, "videoAnchorWallMs"))
                StretchRows.load(context!!)
                StretchRows.lastPollMs = android.os.SystemClock.elapsedRealtime()
                putFloat("stretch_x", StretchRows.sx)
                putFloat("stretch_y", StretchRows.sy)
            }
        }.getOrElse { Bundle().apply { putString("error", it.toString()) } }
    }

    private fun privateLong(repo: Any, field: String): Long = runCatching {
        repo.javaClass.getDeclaredField(field).apply { isAccessible = true }.getLong(repo)
    }.getOrDefault(0L)

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r" || uri.lastPathSegment != "active_media") {
            throw FileNotFoundException("Unsupported uri/mode: $uri ($mode)")
        }
        val file = runCatching {
            val r = repo()
            val s = currentState(r)
            val isVideo = (s.get("getMediaType") as Enum<*>).name == "VIDEO"
            val path = if (isVideo) {
                r.javaClass.methods.first { it.name == "localVideoPath" }.invoke(r, s) as String?
            } else {
                s.get("getImagePath") as String?
            }
            path?.let { File(it) }?.takeIf { it.isFile }
        }.getOrNull() ?: throw FileNotFoundException("No active media")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
