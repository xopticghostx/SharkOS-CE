package com.sharkhome.launcher.car

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.net.Uri
import java.io.File
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/**
 * Background pictures for the cluster (it can't show BYD's own picture through, see [TestLabBridge]): a calm lake and
 * mountains scene in the spirit of BYD's cluster, drawn here (no BYD artwork), by day or night; or the driver's photo.
 * Everything is 1920 x 720, the cluster's own size.
 */
object ClusterScene {
    private const val W = 1920
    private const val H = 720
    private const val PHOTO = "cluster_photo.jpg"

    fun render(night: Boolean): Bitmap {
        val b = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val hz = 440f
        val col = if (night) NIGHT else DAY
        // Sky, with a soft glow over the horizon in the middle.
        p.shader = LinearGradient(0f, 0f, 0f, hz, col.skyTop, col.skyHorizon, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, W.toFloat(), hz, p)
        p.shader = RadialGradient(W / 2f, hz, 950f, col.glow, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, W.toFloat(), hz + 120f, p)
        // Water.
        p.shader = LinearGradient(0f, hz, 0f, H.toFloat(), col.waterTop, col.waterBottom, Shader.TileMode.CLAMP)
        c.drawRect(0f, hz, W.toFloat(), H.toFloat(), p)
        p.shader = null
        // Three ranges of mountains, low in the middle (where the road goes) and higher at the sides, mirrored in the lake.
        val ranges = listOf(Triple(150f, 1.0f, col.far), Triple(105f, 2.1f, col.mid), Triple(60f, 3.7f, col.near))
        for ((height, seed, colour) in ranges) {
            val top = Path(); val refl = Path()
            top.moveTo(0f, hz); refl.moveTo(0f, hz)
            var x = 0f
            while (x <= W) {
                val e = (abs(x - W / 2f) / (W / 2f)).toDouble().pow(1.4).toFloat()
                val n = (0.55f + 0.25f * sin(x / 170f + seed) + 0.14f * sin(x / 61f + seed * 2.3f) + 0.06f * sin(x / 23f + seed * 5.1f))
                val y = height * (0.12f + 0.88f * e) * n
                top.lineTo(x, hz - y); refl.lineTo(x, hz + y * 0.55f)
                x += 6f
            }
            top.lineTo(W.toFloat(), hz); top.close()
            refl.lineTo(W.toFloat(), hz); refl.close()
            p.color = colour; c.drawPath(top, p)
            p.color = Color.argb(70, Color.red(colour), Color.green(colour), Color.blue(colour)); c.drawPath(refl, p)
        }
        // A faint shoreline and a road running to the horizon, like BYD's driving scene.
        p.color = col.shore; c.drawRect(0f, hz - 1f, W.toFloat(), hz + 2f, p)
        val road = Path().apply { moveTo(W / 2f - 14f, hz + 2f); lineTo(W / 2f + 14f, hz + 2f); lineTo(W / 2f + 420f, H.toFloat()); lineTo(W / 2f - 420f, H.toFloat()); close() }
        p.shader = LinearGradient(0f, hz, 0f, H.toFloat(), Color.TRANSPARENT, col.road, Shader.TileMode.CLAMP)
        c.drawPath(road, p)
        p.shader = null
        return b
    }

    private class Colours(
        val skyTop: Int, val skyHorizon: Int, val glow: Int, val waterTop: Int, val waterBottom: Int,
        val far: Int, val mid: Int, val near: Int, val shore: Int, val road: Int,
    )
    private val DAY = Colours(
        Color.rgb(142, 195, 219), Color.rgb(228, 241, 245), Color.argb(150, 255, 255, 255), Color.rgb(214, 233, 240), Color.rgb(160, 203, 220),
        Color.rgb(168, 199, 214), Color.rgb(190, 214, 226), Color.rgb(216, 232, 239), Color.argb(90, 255, 255, 255), Color.argb(70, 120, 150, 165),
    )
    private val NIGHT = Colours(
        Color.rgb(8, 16, 30), Color.rgb(34, 56, 84), Color.argb(90, 90, 130, 180), Color.rgb(26, 44, 66), Color.rgb(8, 16, 28),
        Color.rgb(24, 40, 60), Color.rgb(31, 50, 73), Color.rgb(40, 62, 88), Color.argb(70, 120, 160, 210), Color.argb(90, 0, 0, 0),
    )

    fun photoFile(ctx: Context) = File(ctx.filesDir, PHOTO)

    /** Copies the picked picture in, cropped to fill 1920 x 720. Returns false if it couldn't be read. */
    fun savePhoto(ctx: Context, uri: Uri): Boolean = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return false
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= W && bounds.outHeight / (sample * 2) >= H) sample *= 2
        val src = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: return false
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        // Centre crop to the cluster's shape.
        val scale = maxOf(W.toFloat() / src.width, H.toFloat() / src.height)
        val cw = (W / scale).toInt(); val ch = (H / scale).toInt()
        val l = (src.width - cw) / 2; val t = (src.height - ch) / 2
        Canvas(out).drawBitmap(src, Rect(l, t, l + cw, t + ch), Rect(0, 0, W, H), Paint(Paint.FILTER_BITMAP_FLAG))
        src.recycle()
        photoFile(ctx).outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        out.recycle()
        true
    }.getOrDefault(false)

    fun loadPhoto(ctx: Context): Bitmap? = photoFile(ctx).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    /** True when the visible band (y 160-600) is light on average, so text should be dark. */
    fun isLight(b: Bitmap): Boolean {
        var sum = 0.0; var n = 0
        var y = 160
        while (y < minOf(600, b.height)) {
            var x = 0
            while (x < b.width) { sum += Color.luminance(b.getPixel(x, y)); n++; x += 24 }
            y += 20
        }
        return n > 0 && sum / n > 0.5
    }
}
