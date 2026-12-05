package com.sharkhome.launcher.dashcam

import android.graphics.Bitmap
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Straightens the Shark 6's fisheye cameras into a normal-looking picture (rectilinear, 120° wide).
 * Model: equidistant fisheye, image radius = f * angle, f = 0.3 of the image width, lens centre in the middle.
 * The constants (f 0.3, centre 0.5/0.5, 120°) suit this car's cameras; recordings always stay fisheye.
 */
object Flatten {
    private const val LENS_F = 0.3f
    private const val LENS_CX = 0.5f
    private const val LENS_CY = 0.5f
    private const val FIELD_DEG = 120.0
    private const val RIM = 1.48f
    private val halfWidth = tan(Math.toRadians(FIELD_DEG / 2.0)).toFloat()

    /** Source position (0..1 of the fisheye frame) for a position (0..1) in the straightened picture. */
    private fun sourceInto(u: Float, v: Float, aspect: Float, out: FloatArray) {
        val x = (u - 0.5f) * 2f * halfWidth
        val y = (v - 0.5f) * 2f * halfWidth / aspect
        val r = sqrt(x * x + y * y)
        if (r == 0f) { out[0] = LENS_CX; out[1] = LENS_CY; return }
        val k = LENS_F * atan(r) / r
        out[0] = x * k + LENS_CX
        out[1] = y * k * aspect + LENS_CY
    }

    /** Where a point of the fisheye frame (0..1) lands in the straightened picture (0..1). Used to draw the live view. */
    private fun flatInto(u: Float, v: Float, aspect: Float, out: FloatArray) {
        val cx = u - LENS_CX
        val cy = (v - LENS_CY) / aspect
        val d = hypot(cx, cy)
        if (d == 0f) { out[0] = 0.5f; out[1] = 0.5f; return }
        val angle = (d / LENS_F).coerceAtMost(RIM)
        val k = tan(angle) / d
        out[0] = cx * k / (halfWidth * 2f) + 0.5f
        out[1] = cy * k * aspect / (halfWidth * 2f) + 0.5f
    }

    /**
     * Mesh vertices for Canvas.drawBitmapMesh: the fisheye bitmap is split into [cols] x [rows] cells, and each grid
     * point is moved to where it appears in the straightened picture, scaled into a [w] x [h] area at ([left], [top]).
     */
    fun mesh(cols: Int, rows: Int, aspect: Float, left: Float, top: Float, w: Float, h: Float): FloatArray {
        val verts = FloatArray((cols + 1) * (rows + 1) * 2)
        val p = FloatArray(2)
        var i = 0
        for (r in 0..rows) for (c in 0..cols) {
            flatInto(c.toFloat() / cols, r.toFloat() / rows, aspect, p)
            verts[i++] = left + p[0] * w
            verts[i++] = top + p[1] * h
        }
        return verts
    }

    /** Straightened copy of a fisheye photo, same size. Pixels with no source (outside the lens circle) are black. */
    fun flat(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val aspect = w.toFloat() / h
        val inPx = IntArray(w * h)
        src.getPixels(inPx, 0, w, 0, 0, w, h)
        val outPx = IntArray(w * h)
        val p = FloatArray(2)
        for (y in 0 until h) {
            val v = (y + 0.5f) / h
            val row = y * w
            for (x in 0 until w) {
                sourceInto((x + 0.5f) / w, v, aspect, p)
                val sx = p[0] * w - 0.5f
                val sy = p[1] * h - 0.5f
                if (sx < 0f || sy < 0f || sx > w - 1f || sy > h - 1f) { outPx[row + x] = 0xFF000000.toInt(); continue }
                val x0 = sx.toInt(); val y0 = sy.toInt()
                val x1 = if (x0 + 1 < w) x0 + 1 else x0
                val y1 = if (y0 + 1 < h) y0 + 1 else y0
                val fx = sx - x0; val fy = sy - y0
                val a = inPx[y0 * w + x0]; val b = inPx[y0 * w + x1]
                val c = inPx[y1 * w + x0]; val d = inPx[y1 * w + x1]
                var res = 0xFF shl 24
                var shift = 16
                while (shift >= 0) {
                    val top = ((a shr shift) and 0xFF) * (1 - fx) + ((b shr shift) and 0xFF) * fx
                    val bot = ((c shr shift) and 0xFF) * (1 - fx) + ((d shr shift) and 0xFF) * fx
                    res = res or (((top * (1 - fy) + bot * fy + 0.5f).toInt().coerceIn(0, 255)) shl shift)
                    shift -= 8
                }
                outPx[row + x] = res
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(outPx, 0, w, 0, 0, w, h)
        return out
    }
}
