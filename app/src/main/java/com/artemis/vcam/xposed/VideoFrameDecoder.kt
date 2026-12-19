package com.artemis.vcam.xposed

import android.graphics.Bitmap
import com.artemis.vcam.engine.YuvFrameReader
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.ParcelFileDescriptor
import android.util.Log
import io.github.libxposed.api.XposedModule
import com.artemis.vcam.store.FramingRepository
import android.os.SystemClock
import android.graphics.Matrix

/**
 * Pure Android SDK (MediaExtractor + MediaCodec) MP4 decoder running inside
 * the hooked camera process. Decodes frames to ARGB_8888 [Bitmap] while respecting
 * play/pause, loop, speed, freeze-frame, and restart controls from [RemoteConfigBridge].
 */
class VideoFrameDecoder(private val module: XposedModule) {
    private var worker: Thread? = null
    @Volatile private var session = 0L
    private var loadedVersion = -1L
    private var nextRetryMs = 0L
    @Volatile private var frame: Pair<Long, Bitmap>? = null

    fun frameFor(version: Long): Bitmap? = frame?.takeIf { it.first == version }?.second

    @Synchronized
    fun ensureRunning(videoVersion: Long) {
        if (loadedVersion == videoVersion && (worker?.isAlive == true || SystemClock.elapsedRealtime() < nextRetryMs)) return
        stop()
        loadedVersion = videoVersion
        nextRetryMs = SystemClock.elapsedRealtime() + 3000
        val token = session
        worker = Thread({ decodeLoop(videoVersion, token) }, "OpenVCam-VideoDec").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        if (worker == null) return
        session++
        worker?.interrupt()
        worker = null
        frame = null
        loadedVersion = -1
    }

    private fun decodeLoop(version: Long, token: Long) {
        var pfd: ParcelFileDescriptor? = null
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        var lastRestartToken = RemoteConfigBridge.currentState.restartToken
        var lastSeekToken = RemoteConfigBridge.currentState.seekToken
        var decodeOneSeekFrame = true
        var discardBeforeUs = -1L
        var ended = false
        var scratch: IntArray? = null

        try {
            pfd = module.openRemoteFile(FramingRepository.remoteVideoName(version))
            extractor = MediaExtractor().apply {
                setDataSource(pfd.fileDescriptor)
            }
            var videoTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    videoTrack = i
                    format = f
                    break
                }
            }
            if (videoTrack < 0 || format == null) {
                Log.w(TAG, "No video track found in remote MP4")
                return
            }
            extractor.selectTrack(videoTrack)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
            format.setInteger(MediaFormat.KEY_ROTATION, 0)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            val initial = RemoteConfigBridge.currentState
            if (initial.videoAnchorTime > 0 && initial.videoDurationMs > 0) {
                val elapsed = if (initial.playing && !initial.freezeFrame) {
                    ((SystemClock.elapsedRealtime() - initial.videoAnchorTime).coerceAtLeast(0) * initial.playbackSpeed).toLong()
                } else 0L
                val raw = initial.videoAnchorPosition + elapsed
                val pos = if (initial.loop) raw % initial.videoDurationMs else raw.coerceAtMost(initial.videoDurationMs)
                discardBeforeUs = pos.coerceIn(0, (initial.videoDurationMs - 50).coerceAtLeast(0)) * 1000
                extractor.seekTo(discardBeforeUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val bufferInfo = MediaCodec.BufferInfo()
            var inputEos = false
            var lastPtsUs = -1L
            var lastWallMs = SystemClock.elapsedRealtime()

            Log.i(TAG, "Video decoder started: mime=$mime ver=$version")

            while (session == token && RemoteConfigBridge.currentState.enabled && RemoteConfigBridge.currentState.imageVersion == version) {
                val st = RemoteConfigBridge.currentState

                // Handle restart request
                if (st.restartToken != lastRestartToken) {
                    lastRestartToken = st.restartToken
                    extractor.seekTo(0L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    codec.flush()
                    inputEos = false
                    lastPtsUs = -1L
                    decodeOneSeekFrame = true
                    discardBeforeUs = -1L
                    ended = false
                }

                // Handle seek request
                if (st.seekToken != lastSeekToken) {
                    lastSeekToken = st.seekToken
                    val targetUs = st.seekTargetMs.coerceIn(0L, (st.videoDurationMs - 50).coerceAtLeast(0)) * 1000L
                    extractor.seekTo(targetUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    codec.flush()
                    inputEos = false
                    lastPtsUs = -1L
                    decodeOneSeekFrame = true
                    discardBeforeUs = targetUs
                    ended = false
                }

                if (ended) {
                    if (!st.loop) { Thread.sleep(50); continue }
                    extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    codec.flush()
                    inputEos = false
                    lastPtsUs = -1L
                    ended = false
                }

                // Pause or freeze frame (still allow decoding 1 frame after a seek)
                if ((!st.playing || st.freezeFrame) && !decodeOneSeekFrame) {
                    Thread.sleep(40L)
                    lastWallMs = SystemClock.elapsedRealtime()
                    continue
                }

                if (!inputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000L)
                if (outIdx >= 0) {
                    val isEos = (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                    val pts = bufferInfo.presentationTimeUs
                    val shouldRender = bufferInfo.size > 0 && (discardBeforeUs < 0L || pts >= discardBeforeUs)
                    try {
                        if (shouldRender) codec.getOutputImage(outIdx)?.use { img ->
                            val crop = img.cropRect
                            val step = maxOf(1, (maxOf(crop.width(), crop.height()) + 959) / 960)
                            val count = (crop.width() / step) * (crop.height() / step)
                            val pixels = scratch?.takeIf { it.size >= count } ?: IntArray(count).also { scratch = it }
                            var bitmap = YuvFrameReader.toBitmap(img, step, pixels)
                            if (bitmap != null && rotation != 0) {
                                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height,
                                    Matrix().apply { postRotate(rotation.toFloat()) }, true)
                                if (rotated !== bitmap) bitmap.recycle()
                                bitmap = rotated
                            }
                            if (bitmap != null) {
                                if (lastPtsUs >= 0 && pts > lastPtsUs) {
                                    val delay = ((pts - lastPtsUs) / 1000f / st.playbackSpeed).toLong().coerceAtMost(250)
                                    val remaining = delay - (SystemClock.elapsedRealtime() - lastWallMs)
                                    if (remaining > 0) Thread.sleep(remaining)
                                }
                                synchronized(this) {
                                    if (session == token) frame = version to bitmap
                                }
                                discardBeforeUs = -1L
                                decodeOneSeekFrame = false
                                lastPtsUs = pts
                                lastWallMs = SystemClock.elapsedRealtime()
                            }
                        }
                    } finally { codec.releaseOutputBuffer(outIdx, false) }
                    if (isEos) {
                        ended = true
                        discardBeforeUs = -1
                    }
                }
            }
        } catch (_: InterruptedException) {
            // shutdown
        } catch (t: Throwable) {
            Log.w(TAG, "Video decode error: ${t.message}")
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
            runCatching { pfd?.close() }
        }
    }

    companion object {
        private const val TAG = "OpenVCam-VideoDec"
    }
}
