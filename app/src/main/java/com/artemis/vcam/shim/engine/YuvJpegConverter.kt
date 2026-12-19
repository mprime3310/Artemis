package com.artemis.vcam.shim.engine

import android.graphics.Bitmap
import android.media.Image
import java.io.ByteArrayOutputStream

/**
 * Pure Kotlin color-space and encoding helpers for virtual camera outputs:
 * - YUV_420_888 (Camera2 / CameraX ImageAnalysis / QR scanners)
 * - NV21 (Legacy Camera1 PreviewCallback)
 * - JPEG (Camera1 takePicture / Camera2 still capture)
 */
object YuvJpegConverter {

    /** Reuse planar YUV for repeated camera frames. ImageWriter still receives fresh buffers. */
    class PlanarFrame(private val width: Int, private val height: Int) {
        private val chromaW = (width + 1) / 2
        private val chromaH = (height + 1) / 2
        private val pixels = IntArray(width * height)
        private val y = ByteArray(width * height)
        private val u = ByteArray(chromaW * chromaH)
        private val v = ByteArray(chromaW * chromaH)

        fun update(bitmap: Bitmap) {
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            for (row in 0 until height) {
                val start = row * width
                for (col in 0 until width) {
                    val i = start + col
                    val color = pixels[i]
                    val r = (color ushr 16) and 255
                    val g = (color ushr 8) and 255
                    val b = color and 255
                    y[i] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
                    if (row % 2 == 0 && col % 2 == 0) {
                        val uv = (row / 2) * chromaW + col / 2
                        u[uv] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte()
                        v[uv] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte()
                    }
                }
            }
        }

        fun writeTo(image: Image) {
            val planes = image.planes
            copyPlane(planes[0], y, width, height)
            copyPlane(planes[1], u, chromaW, chromaH)
            copyPlane(planes[2], v, chromaW, chromaH)
        }

        private fun copyPlane(plane: Image.Plane, src: ByteArray, cols: Int, rows: Int) {
            val dest = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            if (pixelStride == 1 && rowStride == cols && dest.limit() >= src.size) {
                dest.position(0)
                dest.put(src)
                return
            }
            for (row in 0 until rows) {
                val dstOffset = row * rowStride
                val srcOffset = row * cols
                if (pixelStride == 1) {
                    dest.position(dstOffset)
                    dest.put(src, srcOffset, cols)
                } else {
                    for (col in 0 until cols) dest.put(dstOffset + col * pixelStride, src[srcOffset + col])
                }
            }
        }
    }

    /**
     * Converts an ARGB_8888 [bitmap] to NV21 byte array (Y plane + interleaved VU plane).
     */
    fun bitmapToNv21(bitmap: Bitmap, width: Int, height: Int): ByteArray {
        val src = if (bitmap.width == width && bitmap.height == height) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, width, height, true)
        }
        val pixels = IntArray(width * height)
        src.getPixels(pixels, 0, width, 0, 0, width, height)
        if (src !== bitmap) src.recycle()

        val frameSize = width * height
        val nv21 = ByteArray(frameSize + (frameSize / 2))
        var yIndex = 0
        var uvIndex = frameSize

        for (j in 0 until height) {
            val rowIdx = j * width
            for (i in 0 until width) {
                val argb = pixels[rowIdx + i]
                val r = (argb shr 16) and 0xFF
                val g = (argb shr 8) and 0xFF
                val b = argb and 0xFF

                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                nv21[yIndex++] = y.coerceIn(0, 255).toByte()

                if ((j and 1) == 0 && (i and 1) == 0 && uvIndex + 1 < nv21.size) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    nv21[uvIndex++] = v.coerceIn(0, 255).toByte()
                    nv21[uvIndex++] = u.coerceIn(0, 255).toByte()
                }
            }
        }
        return nv21
    }

    /**
     * Compresses an ARGB_8888 [bitmap] into JPEG bytes.
     */
    fun bitmapToJpeg(bitmap: Bitmap, quality: Int = 92): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 100), out)
        return out.toByteArray()
    }
}
