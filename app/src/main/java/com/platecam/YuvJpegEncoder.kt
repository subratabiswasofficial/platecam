package com.platecam

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageFormat
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.YuvImage
import androidx.camera.core.ImageProxy
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale

/**
 * Converts camera YUV_420_888 frames straight to JPEG.
 *
 * Hardware notes:
 *  - Stays in YUV the whole way: no RGBA conversion and no Bitmap per frame.
 *  - Rotation is folded into the single plane-copy pass that NV21 needs anyway.
 *  - The timestamp is blended into the luma plane from a mask that is re-rendered
 *    once per second, not once per frame.
 *  - Every buffer is reused between frames, so the GC stays quiet over long prints.
 *  - YuvImage.compressToJpeg runs in native, SIMD-accelerated libjpeg-turbo.
 * Must be used from a single thread (the analyzer thread).
 */
class YuvJpegEncoder {
    class Encoded(val jpeg: ByteArray, val width: Int, val height: Int)

    private var yBuf = ByteArray(0)
    private var uBuf = ByteArray(0)
    private var vBuf = ByteArray(0)
    private var nv21 = ByteArray(0)
    private val out = ByteArrayOutputStream(256 * 1024)
    private val rect = Rect()
    private val stamper = Stamper()

    private var curW = 0
    private var curH = 0
    private var small = ByteArray(0)

    /** Loads one upright frame. Call [jpeg] and/or [jpegWithin] afterwards. */
    fun load(image: ImageProxy, rotationDegrees: Int, timestamp: Boolean) {
        val w = image.width and 1.inv()
        val h = image.height and 1.inv()
        val planes = image.planes
        val yRS = planes[0].rowStride
        val uRS = planes[1].rowStride
        val uPS = planes[1].pixelStride
        val vRS = planes[2].rowStride
        val vPS = planes[2].pixelStride
        yBuf = copyPlane(planes[0].buffer, yBuf)
        uBuf = copyPlane(planes[1].buffer, uBuf)
        vBuf = copyPlane(planes[2].buffer, vBuf)

        val rot = ((rotationDegrees % 360) + 360) % 360
        val swap = rot == 90 || rot == 270
        val ow = if (swap) h else w
        val oh = if (swap) w else h
        val size = ow * oh * 3 / 2
        if (nv21.size != size) nv21 = ByteArray(size)
        val dst = nv21
        val ys = yBuf

        // Luma, rotated in place while copying.
        when (rot) {
            0 -> for (y in 0 until h) System.arraycopy(ys, y * yRS, dst, y * w, w)
            90 -> for (y in 0 until h) {
                val row = y * yRS; var d = h - 1 - y
                for (x in 0 until w) { dst[d] = ys[row + x]; d += h }
            }
            180 -> {
                var d = w * h - 1
                for (y in 0 until h) {
                    val row = y * yRS
                    for (x in 0 until w) { dst[d] = ys[row + x]; d-- }
                }
            }
            else -> for (y in 0 until h) { // 270
                val row = y * yRS; var d = (w - 1) * h + y
                for (x in 0 until w) { dst[d] = ys[row + x]; d -= h }
            }
        }

        // Chroma, interleaved V/U (NV21), rotated the same way at half resolution.
        val cw = w / 2
        val ch = h / 2
        val base = ow * oh
        val us = uBuf
        val vs = vBuf
        for (cy in 0 until ch) {
            var d: Int
            val step: Int
            when (rot) {
                0 -> { d = base + cy * ow; step = 2 }
                90 -> { d = base + (ch - 1 - cy) * 2; step = ow }
                180 -> { d = base + (ch - 1 - cy) * ow + (cw - 1) * 2; step = -2 }
                else -> { d = base + (cw - 1) * ow + cy * 2; step = -ow }
            }
            val uRow = cy * uRS
            val vRow = cy * vRS
            for (cx in 0 until cw) {
                dst[d] = vs[vRow + cx * vPS]
                dst[d + 1] = us[uRow + cx * uPS]
                d += step
            }
        }

        if (timestamp) stamper.apply(dst, ow, oh)

        curW = ow
        curH = oh
    }

    /** The loaded frame at full size. */
    fun jpeg(quality: Int): Encoded = compress(nv21, curW, curH, quality)

    fun fits(longSide: Int, shortSide: Int) = maxOf(curW, curH) <= longSide && minOf(curW, curH) <= shortSide

    /** The loaded frame, shrunk by a whole-number factor if needed to fit the given size. */
    fun jpegWithin(longSide: Int, shortSide: Int, quality: Int): Encoded {
        var f = 1
        while (maxOf(curW, curH) / f > longSide || minOf(curW, curH) / f > shortSide) f++
        if (f == 1) return jpeg(quality)
        val w = (curW / f) and 1.inv()
        val h = (curH / f) and 1.inv()
        if (small.size != w * h * 3 / 2) small = ByteArray(w * h * 3 / 2)
        val src = nv21
        val dst = small
        val area = f * f
        var d = 0
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0
            for (j in 0 until f) {
                val row = (y * f + j) * curW + x * f
                for (i in 0 until f) sum += src[row + i].toInt() and 0xFF
            }
            dst[d++] = (sum / area).toByte()
        }
        val base = curW * curH
        for (y in 0 until h / 2) {
            val row = base + y * f * curW
            for (x in 0 until w / 2) {
                val s = row + x * f * 2
                dst[d++] = src[s]
                dst[d++] = src[s + 1]
            }
        }
        return compress(dst, w, h, quality)
    }

    private fun compress(data: ByteArray, w: Int, h: Int, quality: Int): Encoded {
        out.reset()
        rect.set(0, 0, w, h)
        YuvImage(data, ImageFormat.NV21, w, h, null).compressToJpeg(rect, quality.coerceIn(20, 100), out)
        return Encoded(out.toByteArray(), w, h)
    }

    private fun copyPlane(buf: ByteBuffer, reuse: ByteArray): ByteArray {
        buf.rewind()
        val n = buf.remaining()
        val arr = if (reuse.size >= n) reuse else ByteArray(n)
        buf.get(arr, 0, n)
        return arr
    }

    /** Burns "PlateCam · date time" into the bottom-left of an NV21 frame. */
    private class Stamper {
        private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        private var key = ""
        private var mask = ByteArray(0)
        private var mStride = 0
        private var mw = 0
        private var mh = 0

        fun apply(nv21: ByteArray, w: Int, h: Int) {
            val text = "PlateCam  " + fmt.format(Date())
            val textSize = (minOf(w, h) / 34f).coerceIn(12f, 32f)
            val k = "$text|$textSize"
            if (k != key) { render(text, textSize); key = k }

            val pad = ((minOf(w, h) / 50).coerceAtLeast(6)) and 1.inv()
            val x0 = pad
            val y0 = (h - mh - pad) and 1.inv()
            if (x0 + mw > w || y0 < 0) return

            // Luma: darken the box, then lay the text on top.
            for (j in 0 until mh) {
                val row = (y0 + j) * w + x0
                val mrow = j * mStride
                for (i in 0 until mw) {
                    val a = mask[mrow + i].toInt() and 0xFF
                    val yv = ((nv21[row + i].toInt() and 0xFF) * 2) / 5
                    nv21[row + i] = (yv + (((235 - yv) * a) shr 8)).toByte()
                }
            }
            // Chroma: neutral grey so the box has no colour cast.
            val base = w * h
            for (j in 0 until mh / 2) {
                val row = base + (y0 / 2 + j) * w + x0
                Arrays.fill(nv21, row, row + mw, 128.toByte())
            }
        }

        private fun render(text: String, size: Float) {
            paint.textSize = size
            val padX = (size * 0.6f).toInt()
            val padY = (size * 0.35f).toInt()
            val fm = paint.fontMetricsInt
            mw = ((paint.measureText(text) + padX * 2).toInt() + 1) and 1.inv()
            mh = ((fm.descent - fm.ascent) + padY * 2 + 1) and 1.inv()
            val bmp = Bitmap.createBitmap(mw, mh, Bitmap.Config.ALPHA_8)
            Canvas(bmp).drawText(text, padX.toFloat(), (padY - fm.ascent).toFloat(), paint)
            mStride = bmp.rowBytes
            val buf = ByteBuffer.allocate(mStride * mh)
            bmp.copyPixelsToBuffer(buf)
            bmp.recycle()
            mask = buf.array()
        }
    }
}
