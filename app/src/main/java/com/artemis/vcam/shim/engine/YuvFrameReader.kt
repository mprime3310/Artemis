package com.artemis.vcam.shim.engine

import android.graphics.Bitmap
import android.media.Image

internal object YuvFrameReader {
    fun toBitmap(image: Image, step: Int, pixels: IntArray): Bitmap? {
        val crop = image.cropRect
        val w = crop.width()
        val h = crop.height()
        if (w <= 0 || h <= 0 || image.planes.size < 3) return null

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixStride = vPlane.pixelStride

        val outW = w / step
        val outH = h / step
        if (outW <= 0 || outH <= 0) return null

        var idx = 0
        for (j in 0 until outH) {
            val sy = crop.top + j * step
            val yRow = sy * yRowStride
            val uvRow = (sy shr 1)
            val uRow = uvRow * uRowStride
            val vRow = uvRow * vRowStride

            for (i in 0 until outW) {
                val sx = crop.left + i * step
                val y = (yBuf.get(yRow + sx * yPixStride).toInt() and 0xFF) - 16
                val uvCol = sx shr 1
                val u = (uBuf.get(uRow + uvCol * uPixStride).toInt() and 0xFF) - 128
                val v = (vBuf.get(vRow + uvCol * vPixStride).toInt() and 0xFF) - 128

                val y1192 = if (y < 0) 0 else 1192 * y
                var r = (y1192 + 1634 * v) shr 10
                var g = (y1192 - 833 * v - 400 * u) shr 10
                var b = (y1192 + 2066 * u) shr 10

                if (r < 0) r = 0 else if (r > 255) r = 255
                if (g < 0) g = 0 else if (g > 255) g = 255
                if (b < 0) b = 0 else if (b > 255) b = 255

                pixels[idx++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, outW, 0, 0, outW, outH)
        return bmp
    }

}
