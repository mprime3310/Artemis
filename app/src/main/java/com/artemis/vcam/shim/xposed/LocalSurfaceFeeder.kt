package com.artemis.vcam.shim.xposed

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageFormat
import android.media.ImageWriter
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.artemis.vcam.shim.engine.EglSurfaceRenderer
import com.artemis.vcam.shim.engine.YuvJpegConverter
import com.artemis.vcam.shim.model.FramingState
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Feeds a single target camera [Surface] directly inside the hooked process
 * using [RemoteConfigBridge]'s live framing state and remote bitmap.
 */
class LocalSurfaceFeeder(
    private val surface: Surface,
    private val requestedWidth: Int,
    private val requestedHeight: Int,
    private val format: Int
) {
    private val running = AtomicBoolean(false)
    private var worker: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        worker = Thread(::loop, "OpenVCam-Feed-$format").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        worker?.interrupt()
        worker = null
    }

    private fun loop() {
        when (format) {
            ImageFormat.YUV_420_888 -> runYuvLoop()
            ImageFormat.JPEG -> runJpegLoop()
            else -> runPreviewLoop()
        }
    }

    private fun runYuvLoop() {
        val writer = runCatching { ImageWriter.newInstance(surface, 3) }.getOrNull()
        if (writer == null) {
            Log.w(TAG, "ImageWriter unavailable for YUV surface, falling back to EGL")
            runPreviewLoop()
            return
        }
        var cacheBitmap: Bitmap? = null
        var cacheCanvas: Canvas? = null
        var planar: YuvJpegConverter.PlanarFrame? = null
        var lastHash = Long.MIN_VALUE
        var lastW = 0
        var lastH = 0
        try {
            while (running.get() && surface.isValid) {
                val state = RemoteConfigBridge.currentState
                val src = if (state.enabled) RemoteConfigBridge.getActiveBitmap() else null
                if (src != null) {
                    val image = runCatching { writer.dequeueInputImage() }.getOrNull()
                    if (image != null) {
                        try {
                            val w = image.width
                            val h = image.height
                            val key = stateKey(state, w, h, src)
                            if (cacheBitmap == null || lastW != w || lastH != h) {
                                cacheBitmap?.recycle()
                                cacheBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                cacheCanvas = Canvas(cacheBitmap!!)
                                planar = YuvJpegConverter.PlanarFrame(w, h)
                                lastHash = Long.MIN_VALUE
                            }
                            if (lastW != w || lastH != h || lastHash != key) {
                                state.drawToCanvas(cacheCanvas!!, src, w, h)
                                planar!!.update(cacheBitmap!!)
                                lastW = w
                                lastH = h
                                lastHash = key
                            }
                            planar!!.writeTo(image)
                            image.timestamp = System.nanoTime()
                            writer.queueInputImage(image)
                        } catch (t: Throwable) {
                            runCatching { image.close() }
                            Log.w(TAG, "YUV write failed: ${t.message}")
                        }
                    }
                }
                val fps = RemoteConfigBridge.currentState.targetFps.coerceIn(10, 60)
                Thread.sleep(1000L / fps)
            }
        } catch (_: InterruptedException) {
            // shutdown
        } finally {
            cacheBitmap?.recycle()
            runCatching { writer.close() }
        }
    }

    private fun runJpegLoop() {
        val writer = runCatching { ImageWriter.newInstance(surface, 2) }.getOrNull() ?: return
        try {
            while (running.get() && surface.isValid) {
                val state = RemoteConfigBridge.currentState
                val src = if (state.enabled) RemoteConfigBridge.getActiveBitmap() else null
                if (src != null) {
                    val image = runCatching { writer.dequeueInputImage() }.getOrNull()
                    if (image != null) {
                        try {
                            val w = if (requestedWidth > 0) requestedWidth else image.width.coerceAtLeast(640)
                            val h = if (requestedHeight > 0) requestedHeight else image.height.coerceAtLeast(480)
                            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            state.drawToCanvas(Canvas(bmp), src, w, h)
                            val jpeg = YuvJpegConverter.bitmapToJpeg(bmp)
                            bmp.recycle()
                            val buf = image.planes[0].buffer
                            buf.rewind()
                            buf.put(jpeg, 0, jpeg.size.coerceAtMost(buf.remaining()))
                            image.timestamp = System.nanoTime()
                            writer.queueInputImage(image)
                        } catch (t: Throwable) {
                            runCatching { image.close() }
                        }
                    }
                }
                Thread.sleep(100L)
            }
        } catch (_: InterruptedException) {
            // shutdown
        } finally {
            runCatching { writer.close() }
        }
    }

    private fun runPreviewLoop() {
        val renderer = EglSurfaceRenderer(surface)
        val useEgl = renderer.init()
        Log.i(TAG, "Preview feeder started: useEgl=$useEgl req=${requestedWidth}x${requestedHeight}")
        var cacheBitmap: Bitmap? = null
        var cacheCanvas: Canvas? = null
        var lastHash = Long.MIN_VALUE
        var lastW = 0
        var lastH = 0
        var lastHbMs = 0L
        try {
            while (running.get() && surface.isValid) {
                val state = RemoteConfigBridge.currentState
                val src = if (state.enabled) RemoteConfigBridge.getActiveBitmap() else null
                if (useEgl) {
                    val (sw, sh) = renderer.querySurfaceSize()
                    val w = if (sw > 0) sw else requestedWidth.coerceAtLeast(640)
                    val h = if (sh > 0) sh else requestedHeight.coerceAtLeast(480)
                    val key = if (src != null) stateKey(state, w, h, src) else (-1L * w * 31L - h)
                    if (cacheBitmap == null || lastW != w || lastH != h) {
                        cacheBitmap?.recycle()
                        cacheBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        cacheCanvas = Canvas(cacheBitmap!!)
                        lastHash = Long.MIN_VALUE
                    }
                    if (lastW != w || lastH != h || lastHash != key) {
                        val c = cacheCanvas!!
                        if (src != null) {
                            state.drawToCanvas(c, src, w, h)
                        } else {
                            c.drawColor(android.graphics.Color.BLACK)
                        }
                        lastW = w
                        lastH = h
                        lastHash = key
                    }
                    if (!renderer.render(cacheBitmap!!, key)) break
                    val now = SystemClock.elapsedRealtime()
                    if (src != null && now - lastHbMs >= HEARTBEAT_INTERVAL_MS) {
                        lastHbMs = now
                        StreamClient.sendHeartbeat(true, w, h)
                    }
                } else {
                    val canvas = runCatching { surface.lockCanvas(null) }.getOrNull() ?: break
                    try {
                        if (src != null) {
                            state.drawToCanvas(canvas, src, canvas.width, canvas.height)
                        } else {
                            canvas.drawColor(android.graphics.Color.BLACK)
                        }
                    } finally {
                        runCatching { surface.unlockCanvasAndPost(canvas) }
                    }
                }
                val fps = RemoteConfigBridge.currentState.targetFps.coerceIn(10, 60)
                Thread.sleep(1000L / fps)
            }
        } catch (_: InterruptedException) {
            // shutdown
        } finally {
            cacheBitmap?.recycle()
            renderer.release()
        }
    }

    private fun stateKey(s: FramingState, w: Int, h: Int, src: Bitmap): Long {
        var res = s.imageVersion
        res = 31 * res + System.identityHashCode(src)
        res = 31 * res + s.aspectRatio.ordinal
        res = 31 * res + s.zoom.toBits()
        res = 31 * res + s.horizontal.toBits()
        res = 31 * res + s.vertical.toBits()
        res = 31 * res + s.rotationDegrees.toBits()
        res = 31 * res + (if (s.mirror) 1 else 0)
        res = 31 * res + s.stretchX.toBits()
        res = 31 * res + s.stretchY.toBits()
        res = 31 * res + w
        res = 31 * res + h
        return res
    }

    companion object {
        private const val TAG = "OpenVCam-Feeder"
        private const val FRAME_INTERVAL_MS = 33L
        private const val HEARTBEAT_INTERVAL_MS = 2000L
    }
}
