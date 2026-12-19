package com.artemis.vcam.engine

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import android.net.LocalSocket
import android.net.LocalSocketAddress

/** One loopback connection and one decoder for Studio and all camera consumers. */
internal object UsbLiveSource {
    private const val ENDPOINT = "openvcam_usb"
    private const val MAX_UNIT_BYTES = 1024 * 1024
    private const val STALE_MS = 1200L
    private val _preview = MutableStateFlow<Bitmap?>(null)
    val preview = _preview.asStateFlow()
    @Volatile private var lastFrameMs = 0L
    private var session: Receiver? = null

    fun currentFrame(): Bitmap? = _preview.value?.takeIf {
        SystemClock.elapsedRealtime() - lastFrameMs <= STALE_MS
    }

    @Synchronized
    fun setRunning(enabled: Boolean) {
        if (enabled == (session != null)) return
        if (enabled) {
            val receiver = Receiver()
            session = receiver
            receiver.worker.start()
        } else {
            val old = session
            session = null
            old?.stop()
            _preview.value = null
        }
    }

    @Synchronized
    private fun publish(receiver: Receiver, frame: Bitmap?) {
        if (session != receiver) return
        lastFrameMs = if (frame == null) 0L else SystemClock.elapsedRealtime()
        _preview.value = frame
    }

    private fun parameterSets(unit: ByteArray): Pair<ByteArray, ByteArray> {
        val offsets = mutableListOf<Pair<Int, Int>>()
        var i = 0
        while (i + 3 < unit.size) {
            val prefix = if (unit[i] == 0.toByte() && unit[i + 1] == 0.toByte()) {
                if (unit[i + 2] == 1.toByte()) 3
                else if (unit[i + 2] == 0.toByte() && unit[i + 3] == 1.toByte()) 4 else 0
            } else 0
            if (prefix == 0) i++ else {
                if (i + prefix < unit.size) offsets.add(i to (unit[i + prefix].toInt() and 31))
                i += prefix
            }
        }
        fun find(type: Int): ByteArray {
            val index = offsets.indexOfFirst { it.second == type }
            if (index < 0) throw IOException("Missing AVC parameter set $type")
            return unit.copyOfRange(offsets[index].first, offsets.getOrNull(index + 1)?.first ?: unit.size)
        }
        return find(7) to find(8)
    }

    private class Receiver {
        @Volatile private var running = true
        @Volatile private var socket: LocalSocket? = null
        val worker = Thread(::run, "OpenVCam-USB").apply { isDaemon = true }

        fun stop() {
            running = false
            runCatching { socket?.close() }
            worker.interrupt()
        }

        private fun run() {
            var lastError: String? = null
            while (running) {
                try {
                    LocalSocket().use { connection ->
                        socket = connection
                        if (!running) return
                        connection.connect(LocalSocketAddress(ENDPOINT, LocalSocketAddress.Namespace.ABSTRACT))
                        connection.soTimeout = STALE_MS.toInt()
                        decode(DataInputStream(BufferedInputStream(connection.getInputStream())))
                    }
                } catch (error: Exception) {
                    val message = "${error.javaClass.simpleName}: ${error.message}"
                    if (running && lastError != message) Log.w("OpenVCam-USB", message)
                    lastError = message
                } finally {
                    socket = null
                    publish(this, null)
                }
                if (running) try { Thread.sleep(750) } catch (_: InterruptedException) { return }
            }
        }

        private fun decode(input: DataInputStream) {
            if (input.readInt() != 0x4F564331) throw IOException("Invalid OVC1 stream")
            val width = input.readInt()
            val height = input.readInt()
            val fps = input.readInt()
            if (width !in 2..1280 || height !in 2..720 || width % 2 != 0 || height % 2 != 0 || fps !in 1..30) {
                throw IOException("Unsupported capture format")
            }
            val firstLength = input.readInt()
            if (firstLength !in 1..MAX_UNIT_BYTES) throw IOException("Invalid first H.264 unit")
            val first = ByteArray(firstLength).also { input.readFully(it) }
            val config = parameterSets(first)
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_UNIT_BYTES)
                setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(config.first))
                setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(config.second))
                if (android.os.Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val info = MediaCodec.BufferInfo()
            val packet = ByteArray(MAX_UNIT_BYTES)
            var scratch = IntArray(width * height)
            var pts = 0L
            var lastDecoded = SystemClock.elapsedRealtime()
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                Log.i("OpenVCam-USB", "Connected: ${width}x$height at $fps fps (${codec.name})")
                fun drain(waitUs: Long) {
                    var wait = waitUs
                    var newest: Int? = null
                    while (running) {
                        val output = codec.dequeueOutputBuffer(info, wait)
                        wait = 0
                        if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
                        if (output < 0) break
                        if (info.size == 0) {
                            codec.releaseOutputBuffer(output, false)
                        } else {
                            newest?.let { codec.releaseOutputBuffer(it, false) }
                            newest = output
                        }
                    }
                    val output = newest ?: return
                    try {
                        codec.getOutputImage(output)?.use { image ->
                            val crop = image.cropRect
                            if (crop.width() !in 2..1280 || crop.height() !in 2..720) throw IOException("Unexpected decoded size")
                            val count = crop.width() * crop.height()
                            if (scratch.size < count) scratch = IntArray(count)
                            YuvFrameReader.toBitmap(image, 1, scratch)?.let {
                                publish(this, it)
                                lastDecoded = SystemClock.elapsedRealtime()
                            }
                        }
                    } finally { codec.releaseOutputBuffer(output, false) }
                }
                while (running) {
                    val isFirst = pts == 0L
                    val length = if (isFirst) firstLength else input.readInt()
                    if (length !in 1..packet.size) throw IOException("Invalid H.264 unit size")
                    if (!isFirst) input.readFully(packet, 0, length)
                    var index = codec.dequeueInputBuffer(3_000)
                    while (running && index < 0) {
                        drain(4_000)
                        if (SystemClock.elapsedRealtime() - lastDecoded > STALE_MS) throw IOException("Decoder stalled")
                        index = codec.dequeueInputBuffer(3_000)
                    }
                    if (!running) break
                    val buffer = codec.getInputBuffer(index) ?: throw IOException("Missing codec input")
                    if (length > buffer.capacity()) throw IOException("H.264 frame too large")
                    buffer.clear()
                    buffer.put(if (isFirst) first else packet, 0, length)
                    codec.queueInputBuffer(index, 0, length, pts, 0)
                    pts += 1_000_000L / fps
                    drain(2_000)
                    if (SystemClock.elapsedRealtime() - lastDecoded > STALE_MS) throw IOException("No decoded frames")
                }
            } finally { runCatching { codec.release() } }
        }
    }
}
