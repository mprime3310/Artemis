package com.artemis.vcam.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageFormat
import android.media.ImageWriter
import android.os.IBinder
import android.util.Log
import android.view.Surface
import com.artemis.vcam.model.FramingState
import com.artemis.vcam.store.FramingRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages active virtual-camera output streams attached from target camera apps
 * via [com.artemis.vcam.ipc.VirtualCameraProvider].
 *
 * Supports:
 * - Preview surfaces (SurfaceView / TextureView / PRIVATE) via [EglSurfaceRenderer]
 * - ImageAnalysis / QR reader surfaces (YUV_420_888) via [ImageWriter] + [YuvJpegConverter]
 * - Still capture surfaces (JPEG) via [ImageWriter]
 */
object FrameStreamHost {
    private const val TAG = "OpenVCam-Host"
    private const val FRAME_INTERVAL_MS = 33L // ~30 FPS

    private val streams = ConcurrentHashMap<String, StreamSession>()
    private val _activeCount = MutableStateFlow(0)
    val activeStreamCount: StateFlow<Int> = _activeCount.asStateFlow()

    fun attach(
        context: Context,
        callerPackage: String,
        surface: Surface,
        width: Int,
        height: Int,
        format: Int,
        deathToken: IBinder?,
        usbOnly: Boolean = false
    ): String {
        FramingRepository.ensureInitialized(context)
        val id = UUID.randomUUID().toString()
        val session = StreamSession(
            id = id,
            appContext = context.applicationContext,
            callerPackage = callerPackage,
            surface = surface,
            requestedWidth = width,
            requestedHeight = height,
            format = format,
            deathToken = deathToken,
            usbOnly = usbOnly
        )
        streams[id] = session
        _activeCount.value = streams.size
        session.start()
        Log.i(TAG, "Attached stream=$id pkg=$callerPackage fmt=$format size=${width}x${height}")
        return id
    }

    fun detach(id: String) {
        val removed = streams.remove(id)
        if (removed != null) {
            removed.stop()
            _activeCount.value = streams.size
            Log.i(TAG, "Detached stream=$id")
        }
    }

    fun renderFramedBitmap(context: Context, width: Int, height: Int, usbOnly: Boolean): Bitmap? {
        val src = (if (usbOnly) UsbLiveSource.currentFrame() else FramingRepository.getLocalMediaBitmap(context)) ?: return null
        val state = FramingRepository.state.value
        val w = width.coerceIn(64, 4096)
        val h = height.coerceIn(64, 4096)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        state.drawToCanvas(Canvas(out), src, w, h)
        return out
    }

    private class StreamSession(
        val id: String,
        val appContext: Context,
        val callerPackage: String,
        val surface: Surface,
        val requestedWidth: Int,
        val requestedHeight: Int,
        val format: Int,
        val deathToken: IBinder?,
        val usbOnly: Boolean
    ) {
        private val running = AtomicBoolean(false)
        private var worker: Thread? = null
        private var deathRecipient: IBinder.DeathRecipient? = null

        fun start() {
            if (!running.compareAndSet(false, true)) return
            deathToken?.let { token ->
                val recipient = IBinder.DeathRecipient { detach(id) }
                deathRecipient = recipient
                runCatching { token.linkToDeath(recipient, 0) }
            }
            worker = Thread(::loop, "OpenVCam-Stream-${id.take(6)}").apply {
                isDaemon = true
                start()
            }
        }

        fun stop() {
            if (!running.compareAndSet(true, false)) return
            deathToken?.let { token ->
                deathRecipient?.let { rec -> runCatching { token.unlinkToDeath(rec, 0) } }
            }
            worker?.interrupt()
            worker = null
            runCatching { surface.release() }
        }

        private fun loop() {
            when (format) {
                ImageFormat.YUV_420_888 -> runYuvImageWriterLoop()
                ImageFormat.JPEG -> runJpegImageWriterLoop()
                else -> runPreviewEglLoop()
            }
            detach(id)
        }

        private fun runYuvImageWriterLoop() {
            val writer = runCatching { ImageWriter.newInstance(surface, 3) }.getOrNull()
            if (writer == null) {
                Log.w(TAG, "ImageWriter unavailable for YUV surface, falling back to EGL")
                runPreviewEglLoop()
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
                    val state = FramingRepository.state.value
                    val src = when {
                        !state.enabled || usbOnly != FramingRepository.usbLive.value -> null
                        usbOnly && callerPackage in FramingRepository.scopedPackages.value -> UsbLiveSource.currentFrame()
                        usbOnly -> null
                        else -> FramingRepository.getLocalMediaBitmap(appContext)
                    }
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
                                Log.w(TAG, "YUV frame write failed: ${t.message}")
                            }
                        }
                    }
                    Thread.sleep(FRAME_INTERVAL_MS)
                }
            } catch (_: InterruptedException) {
                // normal shutdown
            } finally {
                cacheBitmap?.recycle()
                runCatching { writer.close() }
            }
        }

        private fun runJpegImageWriterLoop() {
            val writer = runCatching { ImageWriter.newInstance(surface, 2) }.getOrNull() ?: return
            try {
                while (running.get() && surface.isValid) {
                    val state = FramingRepository.state.value
                    val src = when {
                        !state.enabled || usbOnly != FramingRepository.usbLive.value -> null
                        usbOnly && callerPackage in FramingRepository.scopedPackages.value -> UsbLiveSource.currentFrame()
                        usbOnly -> null
                        else -> FramingRepository.getLocalMediaBitmap(appContext)
                    }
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
                                val toWrite = jpeg.size.coerceAtMost(buf.remaining())
                                buf.put(jpeg, 0, toWrite)
                                image.timestamp = System.nanoTime()
                                writer.queueInputImage(image)
                            } catch (t: Throwable) {
                                runCatching { image.close() }
                                Log.w(TAG, "JPEG frame write failed: ${t.message}")
                            }
                        }
                    }
                    Thread.sleep(100L)
                }
            } catch (_: InterruptedException) {
                // normal shutdown
            } finally {
                runCatching { writer.close() }
            }
        }

        private fun runPreviewEglLoop() {
            val renderer = EglSurfaceRenderer(surface)
            val useEgl = renderer.init()
            var cacheBitmap: Bitmap? = null
            var cacheCanvas: Canvas? = null
            var lastHash = Long.MIN_VALUE
            var lastW = 0
            var lastH = 0
            var lastHeartbeat = 0L
            var showingFrame = false
            try {
                while (running.get() && surface.isValid) {
                    val state = FramingRepository.state.value
                    val src = when {
                        !state.enabled || usbOnly != FramingRepository.usbLive.value -> null
                        usbOnly && callerPackage in FramingRepository.scopedPackages.value -> UsbLiveSource.currentFrame()
                        usbOnly -> null
                        else -> FramingRepository.getLocalMediaBitmap(appContext)
                    }
                    if (src != null || showingFrame) {
                        if (useEgl) {
                            val (sw, sh) = renderer.querySurfaceSize()
                            val w = if (sw > 0) sw else requestedWidth.coerceAtLeast(640)
                            val h = if (sh > 0) sh else requestedHeight.coerceAtLeast(480)
                            val key = stateKey(state, w, h, src)
                            if (cacheBitmap == null || lastW != w || lastH != h) {
                                cacheBitmap?.recycle()
                                cacheBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                cacheCanvas = Canvas(cacheBitmap!!)
                                lastHash = Long.MIN_VALUE
                            }
                            if (lastW != w || lastH != h || lastHash != key) {
                                if (src == null) cacheCanvas!!.drawColor(android.graphics.Color.BLACK)
                                else state.drawToCanvas(cacheCanvas!!, src, w, h)
                                lastW = w
                                lastH = h
                                lastHash = key
                            }
                            if (!renderer.render(cacheBitmap!!, key)) {
                                break
                            }
                        } else {
                            val canvas = runCatching { surface.lockCanvas(null) }.getOrNull() ?: break
                            try {
                                if (src == null) canvas.drawColor(android.graphics.Color.BLACK)
                                else state.drawToCanvas(canvas, src, canvas.width, canvas.height)
                            } finally {
                                runCatching { surface.unlockCanvasAndPost(canvas) }
                            }
                        }
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (usbOnly && (showingFrame != (src != null) || src != null && now - lastHeartbeat >= 2000)) {
                        FramingRepository.reportHookHeartbeat(callerPackage, src != null, lastW, lastH)
                        lastHeartbeat = now
                    }
                    showingFrame = src != null
                    Thread.sleep(FRAME_INTERVAL_MS)
                }
            } catch (_: InterruptedException) {
                // normal shutdown
            } finally {
                cacheBitmap?.recycle()
                renderer.release()
            }
        }

        private fun stateKey(s: FramingState, w: Int, h: Int, src: Bitmap?): Long {
            var res = s.imageVersion
            res = 31 * res + System.identityHashCode(src)
            res = 31 * res + s.aspectRatio.ordinal
            res = 31 * res + s.zoom.toBits()
            res = 31 * res + s.horizontal.toBits()
            res = 31 * res + s.vertical.toBits()
            res = 31 * res + s.rotationDegrees.toBits()
            res = 31 * res + (if (s.mirror) 1 else 0)
            res = 31 * res + w
            res = 31 * res + h
            return res
        }
    }
}
