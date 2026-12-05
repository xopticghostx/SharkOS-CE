package com.sharkhome.launcher.car

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import androidx.compose.ui.graphics.toArgb
import com.sharkhome.launcher.ui.DEFAULT_ACCENT
import com.sharkhome.launcher.ui.Palette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Everything the instrument-cluster widgets show, gathered from the car readings and the motion sensors. */
data class ClusterData(
    val speedKmh: Double? = null,
    val gear: String? = null,
    val powerKw: Double? = null,
    val batteryPct: Double? = null,
    val evRangeKm: Double? = null,
    val fuelPct: Double? = null,
    val fuelRangeKm: Double? = null,
    val totalRangeKm: Double? = null,
    val tyresPsi: List<Double?> = listOf(null, null, null, null),   // FL, FR, RL, RR
    val tyresC: List<Double?> = listOf(null, null, null, null),
    val pitchDeg: Float? = null,
    val rollDeg: Float? = null,
    val tripKm: Double? = null,
    val tripMin: Double? = null,
    val odometerKm: Double? = null,
    val volt12: Double? = null,
    val oilPct: Double? = null,
    val outsideC: Double? = null,
    /** Home Assistant widget rows, and a note shown instead when there are none (not set up, connecting...). */
    val ha: List<ClusterHaRow> = emptyList(),
    val haNote: String? = null,
    /** Now playing: title, artist, progress 0..1 (null when unknown), playing. */
    val mediaTitle: String? = null,
    val mediaArtist: String? = null,
    val mediaProgress: Float? = null,
    val mediaPlaying: Boolean = false,
) {
    companion object {
        fun from(r: Map<String, Reading>, gear: String?, motion: com.sharkhome.launcher.sensors.Motion?): ClusterData {
            fun n(k: String) = r[k]?.value
            return ClusterData(
                speedKmh = n("vehicle.speedKmh"), gear = gear, powerKw = n("vehicle.powerKw"),
                batteryPct = n("vehicle.batteryPct"), evRangeKm = n("vehicle.evRangeKm"),
                fuelPct = n("vehicle.fuelPct"), fuelRangeKm = n("vehicle.fuelRangeKm"), totalRangeKm = n("vehicle.rangeKm"),
                tyresPsi = listOf(n("tyre.fl"), n("tyre.fr"), n("tyre.rl"), n("tyre.rr")),
                tyresC = listOf(n("tyre.tempFl"), n("tyre.tempFr"), n("tyre.tempRl"), n("tyre.tempRr")),
                pitchDeg = motion?.pitch.takeIf { motion?.tiltLearned == true }, rollDeg = motion?.roll.takeIf { motion?.tiltLearned == true },
                tripKm = n("trip.distance"), tripMin = n("trip.time"), odometerKm = n("vehicle.odometerKm"),
                volt12 = n("battery.voltage"), oilPct = n("health.oilLifetime"), outsideC = n("climate.outsideTemp"),
            )
        }
    }
}

/** One Home Assistant entity on the cluster: its name and value, read only. */
data class ClusterHaRow(val name: String, val value: String, val alert: Boolean = false, val unavailable: Boolean = false)

/** Safe-area insets (px) applied to the 1920x720 cluster display so cards stay inside BYD's visible cluster cutout. */
data class ClusterMargins(
    val left: Int = 0,
    val right: Int = 0,
    val top: Int = 0,
    val bottom: Int = 0,
) {
    fun usableWidth(totalW: Int): Int = (totalW - left - right).coerceAtLeast(160)
    fun usableHeight(totalH: Int): Int = (totalH - top - bottom).coerceAtLeast(120)
    fun aspectRatio(totalW: Int, totalH: Int): Float = usableWidth(totalW).toFloat() / usableHeight(totalH).toFloat()

    companion object {
        /**
         * Used until the driver calibrates: BYD's cluster draws its own bars over the top 160 px and bottom 120 px of
         * the 1920 x 720 display, leaving 1920 x 440 (measured on the car by Nicholas, 2 Dec 2026).
         */
        val DEFAULT = ClusterMargins(left = 0, right = 0, top = 160, bottom = 120)
    }
}

/**
 * Colours for the cluster, taken from the app theme (always a dark palette: the cluster sits in front of the driver at
 * night). Defaults are the design tokens of the Dark palette and the default accent; the app passes the chosen ones.
 */
data class ClusterTheme(
    val bg: Int = Palette.Dark.surface.toArgb(),
    val card: Int = Palette.Dark.surfaceCard.toArgb(),
    val edge: Int = Palette.Dark.lineStrong.toArgb(),
    val ink: Int = Palette.Dark.ink.toArgb(),
    val muted: Int = Palette.Dark.inkMuted.toArgb(),
    val track: Int = Palette.Dark.track.toArgb(),
    val accent: Int = DEFAULT_ACCENT.toInt(),
    val ok: Int = Palette.Dark.ok.toArgb(),
    val warn: Int = Palette.Dark.warn.toArgb(),
    val alert: Int = Palette.Dark.alert.toArgb(),
)

/** One complete picture for the cluster: the widgets and their sizes, the data, the safe area, colours and style. */
data class ClusterFrame(
    val widgets: List<ClusterSlot> = emptyList(),
    val data: ClusterData = ClusterData(),
    val margins: ClusterMargins = ClusterMargins.DEFAULT,
    val calibration: Boolean = false,
    val theme: ClusterTheme = ClusterTheme(),
    /** Wall-clock minute: changes the frame once a minute so the Clock widget redraws even when no reading changes. */
    val minute: Long = 0L,
    /** 0 Clear, 1 Glass, 2 Cards (see [TestLabBridge.style]). */
    val style: Int = 0,
    /** The camera the Camera widget shows right now. */
    val camera: com.sharkhome.launcher.dashcam.Cam = com.sharkhome.launcher.dashcam.Cam.FRONT,
    /** Where the widgets sit: 0 fill the visible height, 1 top, 2 centre, 3 bottom (shorter band). */
    val band: Int = 0,
    /** Changes when the background picture changes (0 = black); the picture itself is [TestLabBridge.bgBitmap]. */
    val bgVersion: Int = 0,
    /** BYD background: draw nothing behind the widgets (transparent window). */
    val transparent: Boolean = false,
    /** The background picture is light: text is drawn dark. */
    val bgLight: Boolean = false,
)

/**
 * Draws the cluster widgets for the 1920x720 second screen. Read only (the cluster isn't a touch screen). One canvas,
 * no child views (live cameras are separate views placed under it, in the holes it leaves). It lays out on the
 * cluster's own 1920 x 720 canvas and scales that to its real size, so the Cluster tab's preview is exactly what the
 * cluster shows. The visible area is split into [TestLabBridge.UNITS] columns; each widget takes 1-4 of them and is
 * drawn for the size it gets, minimal: a small label, one big value, a few quiet rows.
 */
class ClusterView(ctx: Context) : View(ctx) {
    var frame: ClusterFrame = ClusterFrame()
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Cluster tab preview: shows only the visible area and always paints the background (black for Clear / Glass). */
    var preview = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** Preview only: outline this slot, and show where the Space slots are. -1 = none. */
    var selectedSlot = -1
        set(v) { if (field != v) { field = v; invalidate() } }

    private val widgets get() = frame.widgets
    private val data get() = frame.data
    private val margins get() = frame.margins
    private val calibrationMode get() = frame.calibration
    private val t get() = frame.theme

    private val BG get() = t.bg
    private val CARD get() = t.card
    private val EDGE get() = t.edge
    /** Dark text on a light background picture (not on Cards, whose cards stay dark). */
    private val darkText get() = frame.bgLight && frame.style != 2
    private val INK get() = if (darkText) Color.rgb(20, 28, 40) else t.ink
    private val MUTED get() = if (darkText) Color.rgb(70, 86, 104) else t.muted
    private val TRACK get() = if (darkText) Color.argb(60, 20, 28, 40) else t.track
    private val BLUE get() = t.accent
    private val GREEN get() = t.ok
    private val AMBER get() = t.warn
    private val RED get() = t.alert
    private fun mix(a: Int, b: Int, f: Float) = Color.rgb(
        (Color.red(a) * (1 - f) + Color.red(b) * f).toInt(), (Color.green(a) * (1 - f) + Color.green(b) * f).toInt(),
        (Color.blue(a) * (1 - f) + Color.blue(b) * f).toInt())
    private fun alpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))

    private val light = Typeface.create("sans-serif-light", Typeface.NORMAL)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val regular = Typeface.create("sans-serif", Typeface.NORMAL)

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    /** Soft shadow under text when there's no card behind it (Clear / Glass), so it reads over any picture. */
    private var shadow = false

    private fun text(c: Canvas, s: String, x: Float, y: Float, size: Float, color: Int, face: Typeface = regular,
                     align: Paint.Align = Paint.Align.LEFT, spacing: Float = 0f) {
        p.reset(); p.isAntiAlias = true
        p.color = color; p.textSize = size; p.typeface = face; p.textAlign = align; p.letterSpacing = spacing
        if (shadow) {
            if (darkText) p.setShadowLayer(10f, 0f, 0f, Color.argb(140, 255, 255, 255))
            else p.setShadowLayer(8f, 0f, 2f, Color.argb(150, 0, 0, 0))
        }
        c.drawText(s, x, y, p)
    }

    private fun textWidth(s: String, size: Float, face: Typeface): Float {
        p.reset(); p.isAntiAlias = true; p.textSize = size; p.typeface = face
        return p.measureText(s)
    }

    /** A big number with a smaller unit right after it; [align] places the pair as a whole. */
    private fun hero(c: Canvas, value: String, unit: String, x: Float, baseline: Float, size: Float, color: Int = INK,
                     align: Paint.Align = Paint.Align.LEFT, unitScale: Float = 0.28f) {
        val uSize = size * unitScale
        val total = textWidth(value, size, light) + (if (unit.isEmpty()) 0f else 10f + textWidth(unit, uSize, regular))
        val x0 = when (align) { Paint.Align.CENTER -> x - total / 2; Paint.Align.RIGHT -> x - total; else -> x }
        text(c, value, x0, baseline, size, color, light)
        if (unit.isNotEmpty()) text(c, unit, x0 + textWidth(value, size, light) + 10f, baseline, uSize, MUTED, regular)
    }

    private fun bar(c: Canvas, x: Float, y: Float, w: Float, h: Float, frac: Float, color: Int) {
        p.reset(); p.isAntiAlias = true
        p.color = alpha(TRACK, 200); rect.set(x, y, x + w, y + h); c.drawRoundRect(rect, h / 2, h / 2, p)
        val f = frac.coerceIn(0f, 1f)
        if (f > 0f) { p.color = color; rect.set(x, y, x + w * f, y + h); c.drawRoundRect(rect, h / 2, h / 2, p) }
    }

    /** [s] broken at spaces into lines no wider than [maxW]. */
    private fun wrap(s: String, maxW: Float, size: Float, face: Typeface): List<String> {
        val out = mutableListOf<String>(); var line = ""
        for (w in s.split(" ")) {
            val next = if (line.isEmpty()) w else "$line $w"
            if (line.isNotEmpty() && textWidth(next, size, face) > maxW) { out += line; line = w } else line = next
        }
        if (line.isNotEmpty()) out += line
        return out.map { ellipsize(it, maxW, size, face) }
    }

    /** [s] cut with … so it fits in [maxW] at [size]. */
    private fun ellipsize(s: String, maxW: Float, size: Float, face: Typeface): String {
        if (textWidth(s, size, face) <= maxW) return s
        var t = s
        while (t.length > 1 && textWidth("$t…", size, face) > maxW) t = t.dropLast(1)
        return "$t…"
    }

    private fun f0(v: Double?, unit: String = "") = v?.let { "${it.roundToInt()}$unit" } ?: "--"
    private fun f1(v: Double?, unit: String = "") = v?.let { "%.1f%s".format(it, unit) } ?: "--"

    private var cw = CANVAS_W.toInt()
    private var ch = CANVAS_H.toInt()

    override fun onDraw(canvas: Canvas) {
        val sa = safeArea(margins)
        val s = if (preview) width / sa.width() else width / CANVAS_W
        if (s <= 0f) return
        canvas.save()
        canvas.scale(s, s)
        if (preview) canvas.translate(-sa.left, -sa.top)
        cw = CANVAS_W.toInt(); ch = CANVAS_H.toInt()
        drawAll(canvas, sa)
        canvas.restore()
    }

    private fun drawAll(canvas: Canvas, sa: RectF) {
        val list = widgets
        val style = frame.style
        val rects = slotRects(list, margins, frame.band)
        // Background, with holes where the live cameras sit (they are views under this one).
        canvas.save()
        rects.forEachIndexed { i, r -> if (list[i].widget == ClusterWidget.CAMERA) canvas.clipOutRect(r) }
        val pic = if (frame.bgVersion != 0) TestLabBridge.bgBitmap else null
        if (pic != null) {
            rect.set(0f, 0f, CANVAS_W, CANVAS_H)
            canvas.drawBitmap(pic, null, rect, bmpPaint)
        } else if (frame.transparent) Unit // the window is translucent and starts each frame clear
        else canvas.drawColor(if (style == 2) BG else Color.BLACK)
        canvas.restore()
        shadow = style != 2

        if (list.isEmpty()) {
            text(canvas, "SharkOS-CE", sa.centerX(), sa.centerY(), 64f, INK, light, Paint.Align.CENTER)
        }
        list.forEachIndexed { i, slot ->
            val r = rects[i]
            val w = slot.widget
            if (w != ClusterWidget.SPACE && w != ClusterWidget.CAMERA && style != 0) {
                p.reset(); p.isAntiAlias = true
                p.color = if (style == 1) Color.argb(if (darkText) 90 else 30, 255, 255, 255) else CARD
                canvas.drawRoundRect(r, RADIUS, RADIUS, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 2f
                p.color = if (style == 1) Color.argb(if (darkText) 140 else 46, 255, 255, 255) else EDGE
                canvas.drawRoundRect(r, RADIUS, RADIUS, p)
            }
            canvas.save()
            canvas.clipRect(r)
            canvas.translate(r.left, r.top)
            W = r.width(); H = r.height(); P = if (style == 0) 14f else 30f
            drawWidget(canvas, w)
            canvas.restore()
            if (preview && w == ClusterWidget.SPACE) {
                p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = alpha(MUTED, 140)
                p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(14f, 12f), 0f)
                canvas.drawRoundRect(r, RADIUS, RADIUS, p)
                shadow = false
                text(canvas, "Space", r.centerX(), r.centerY() + 12f, 34f, alpha(MUTED, 200), regular, Paint.Align.CENTER)
                shadow = style != 2
            }
            if (preview && i == selectedSlot) {
                p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = BLUE
                rect.set(r.left - 5f, r.top - 5f, r.right + 5f, r.bottom + 5f)
                canvas.drawRoundRect(rect, RADIUS + 5f, RADIUS + 5f, p)
            }
        }

        if (preview) for ((r, _) in freeRects(list, margins, frame.band)) {
            p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = alpha(BLUE, 160)
            p.pathEffect = android.graphics.DashPathEffect(floatArrayOf(14f, 12f), 0f)
            canvas.drawRoundRect(r, RADIUS, RADIUS, p)
            shadow = false
            text(canvas, "+", r.centerX(), r.centerY() + 6f, 72f, BLUE, light, Paint.Align.CENTER)
            text(canvas, "Add widget", r.centerX(), r.centerY() + 56f, 28f, alpha(BLUE, 220), regular, Paint.Align.CENTER)
            shadow = style != 2
        }

        if (calibrationMode) {
            drawCalibrationOverlay(canvas, sa.left, sa.top, sa.right, sa.bottom)
        }
    }

    // The widget being drawn: its size and inner padding, in canvas px (origin at its top-left).
    private var W = 0f
    private var H = 0f
    private var P = 0f
    private val wide get() = W >= 560f

    private fun label(c: Canvas, s: String) = text(c, s, P, P + 26f, 28f, MUTED, regular)

    /** Label / value rows between [x0] and [x1], first baseline at [y]. */
    private fun rows(c: Canvas, list: List<Triple<String, String, Int>>, x0: Float, x1: Float, y: Float, step: Float) {
        list.forEachIndexed { i, (l, v, col) ->
            val by = y + i * step
            val vSize = 32f
            val vW = textWidth(v, vSize, medium)
            text(c, ellipsize(l, (x1 - x0) - vW - 16f, 27f, regular), x0, by, 27f, MUTED)
            text(c, v, x1, by, vSize, col, medium, Paint.Align.RIGHT)
        }
    }

    /**
     * The common shape: label, one big value (with an optional bar under it) and a few rows. Rows go under the value
     * when the widget is narrow and to its right when it's wide.
     */
    private fun stat(c: Canvas, title: String, value: String, unit: String, color: Int, bar: Float?, barColor: Int,
                     list: List<Triple<String, String, Int>>, sub: String? = null, subColor: Int = MUTED) {
        label(c, title)
        val leftW = if (wide) W * 0.48f else W
        val size = minOf(150f, (leftW - 2 * P) * 0.42f, H * 0.36f)
        val base = if (wide) H * 0.58f else P + 40f + size * 0.9f
        hero(c, value, unit, P, base, size, color)
        var y = base + 24f
        if (sub != null && (H > 320f || wide)) { text(c, sub, P, base + 44f, 28f, subColor, medium); y = base + 62f }
        if (bar != null) { bar(c, P, y, leftW - 2 * P, 12f, bar, barColor); y += 12f }
        if (list.isEmpty()) return
        if (wide) {
            val step = 56f
            val top = H / 2f - (list.size - 1) * step / 2f + 12f
            rows(c, list, W * 0.52f, W - P, top, step)
        } else {
            val step = 44f
            val room = ((H - P - (y + 40f)) / step).toInt() + 1
            rows(c, list.take(room.coerceAtLeast(0)), P, W - P, y + 48f, step)
        }
    }

    private fun drawWidget(c: Canvas, w: ClusterWidget) {
        val d = data
        when (w) {
            ClusterWidget.SPACE -> Unit
            ClusterWidget.CAMERA -> if (!preview) {
                // The picture is the live view under this one; just its name in the corner.
                val name = frame.camera.label.uppercase()
                val tw = textWidth(name, 22f, medium) + 28f
                p.reset(); p.isAntiAlias = true; p.color = Color.argb(150, 0, 0, 0)
                rect.set(16f, 16f, 16f + tw, 56f); c.drawRoundRect(rect, 8f, 8f, p)
                text(c, name, 30f, 44f, 22f, Color.WHITE, medium, spacing = 0.12f)
            }
            ClusterWidget.SPEED -> {
                if (frame.style != 0) label(c, "Speed")
                val sp = d.speedKmh?.roundToInt()?.toString() ?: "--"
                val size = minOf(H * 0.46f, (W - 2 * P) * 0.5f)
                text(c, sp, W / 2f, H * 0.56f, size, INK, light, Paint.Align.CENTER)
                text(c, "km/h", W / 2f, H * 0.56f + 44f, 28f, MUTED, regular, Paint.Align.CENTER)
                // The gear in use big and bold, the others faint.
                val gap = minOf(74f, (W - 2 * P) / 4.4f)
                listOf("P", "R", "N", "D").forEachIndexed { i, g ->
                    val on = d.gear == g
                    text(c, g, W / 2f + (i - 1.5f) * gap, H - P - 4f, if (on) 50f else 30f, if (on) BLUE else alpha(MUTED, 80),
                        if (on) medium else regular, Paint.Align.CENTER)
                }
            }
            ClusterWidget.POWER -> {
                val kw = d.powerKw
                val regen = (kw ?: 0.0) < 0
                stat(c, "Power", if (kw == null) "--" else abs(kw).roundToInt().toString(), "kW", if (regen) GREEN else INK, null, BLUE,
                    emptyList(), sub = if (kw == null) null else if (regen) "Regenerating" else if (kw > 1) "Driving" else "Idle",
                    subColor = if (regen) GREEN else MUTED)
                // Bar centred on zero: regen to the left, drive to the right.
                val x = P; val wBar = W - 2 * P; val y = H - P - (if (W >= 400) 46f else 16f); val h = 12f
                val min = -60.0; val max = 180.0
                bar(c, x, y, wBar, h, 0f, BLUE)
                val zero = x + wBar * (-min / (max - min)).toFloat()
                val vPos = x + wBar * (((kw ?: 0.0).coerceIn(min, max) - min) / (max - min)).toFloat()
                p.reset(); p.isAntiAlias = true; p.color = if (regen) GREEN else BLUE
                rect.set(minOf(zero, vPos), y, maxOf(zero, vPos), y + h); c.drawRoundRect(rect, h / 2, h / 2, p)
                p.color = INK; c.drawRect(zero - 2f, y - 6f, zero + 2f, y + h + 6f, p)
                if (W >= 400) {
                    text(c, "Regen", x, y + 40f, 22f, MUTED)
                    text(c, "180 kW", x + wBar, y + 40f, 22f, MUTED, regular, Paint.Align.RIGHT)
                }
            }
            ClusterWidget.BATTERY -> {
                val soc = d.batteryPct
                val low = (soc ?: 100.0) < 15
                stat(c, "Battery", f0(soc), "%", if (low) RED else INK, ((soc ?: 0.0) / 100).toFloat(), if (low) RED else GREEN, listOf(
                    Triple("Electric", f0(d.evRangeKm, " km"), INK),
                    Triple("Fuel", if (d.fuelPct == null || W < 450f) f0(d.fuelRangeKm, " km") else "${d.fuelPct.roundToInt()}% · ${f0(d.fuelRangeKm, " km")}", INK),
                    Triple("Total", f0(d.totalRangeKm, " km"), BLUE),
                ))
            }
            ClusterWidget.TRIP -> stat(c, "Trip", f1(d.tripKm), "km", INK, null, BLUE, listOf(
                Triple("Time", d.tripMin?.let { m -> if (m >= 60) "%d h %02d".format((m / 60).toInt(), (m % 60).toInt()) else "${m.roundToInt()} min" } ?: "--", INK),
                Triple("Odometer", d.odometerKm?.let { "%,d km".format(it.roundToInt()) } ?: "--", INK),
                Triple("Outside", f0(d.outsideC, "°C"), INK),
            ))
            ClusterWidget.HEALTH -> {
                val v = d.volt12
                stat(c, "12 V battery", f1(v), "V", if (v != null && v < 11.8) RED else INK, null, BLUE, listOf(
                    Triple("Oil life", d.oilPct?.takeIf { it in 0.0..100.0 }?.let { f0(it, "%") } ?: "--", INK),
                    Triple("Outside", f0(d.outsideC, "°C"), INK),
                ))
            }
            ClusterWidget.TYRES -> drawTyres(c, d)
            ClusterWidget.TILT -> drawTilt(c, d)
            ClusterWidget.CLOCK -> {
                val now = Date()
                val tm = SimpleDateFormat("h:mm", Locale.getDefault()).format(now)
                val size = minOf(H * 0.44f, (W - 2 * P) / (tm.length * 0.56f))
                text(c, tm, W / 2f, H * 0.56f, size, INK, light, Paint.Align.CENTER)
                val date = SimpleDateFormat(if (W >= 400) "EEEE d MMMM" else "EEE d MMM", Locale.getDefault()).format(now)
                text(c, ellipsize(date, W - 2 * P, 30f, regular), W / 2f, H * 0.56f + 58f, 30f, MUTED, regular, Paint.Align.CENTER)
            }
            ClusterWidget.MEDIA -> {
                label(c, if (!d.mediaPlaying && d.mediaArtist != null) "Paused" else "Now playing")
                // A paused session with no artist or length is the player's own "nothing playing" text.
                val title = d.mediaTitle?.takeIf { d.mediaPlaying || d.mediaArtist != null || d.mediaProgress != null }
                if (title == null) {
                    text(c, "Nothing playing", W / 2f, H / 2f + 12f, 32f, MUTED, regular, Paint.Align.CENTER)
                } else {
                    val size = if (wide) 48f else 38f
                    val lines = wrap(title, W - 2 * P, size, medium).take(2)
                    val top = H * 0.40f
                    lines.forEachIndexed { i, l -> text(c, l, P, top + i * size * 1.2f, size, INK, medium) }
                    d.mediaArtist?.let { text(c, ellipsize(it, W - 2 * P, 30f, regular), P, top + lines.size * size * 1.2f + 10f, 30f, MUTED) }
                    d.mediaProgress?.let { bar(c, P, H - P - 10f, W - 2 * P, 8f, it, BLUE) }
                }
            }
            ClusterWidget.HOME_ASSISTANT -> {
                label(c, "Home")
                val list = d.ha.take(4)
                if (list.isEmpty()) {
                    val note = d.haNote ?: "Pick entities in the Cluster tab"
                    val lines = wrap(note, W - 2 * P, 30f, regular).take(3)
                    val y0 = H / 2f - (lines.size - 1) * 20f
                    lines.forEachIndexed { i, l -> text(c, l, W / 2f, y0 + i * 42f, 30f, MUTED, regular, Paint.Align.CENTER) }
                } else {
                    // Name above value; two columns when there's room.
                    val cols = if (wide && list.size > 2) 2 else 1
                    val perCol = (list.size + cols - 1) / cols
                    val colW = (W - 2 * P - (cols - 1) * 24f) / cols
                    val top = P + 50f; val step = (H - P - top) / perCol
                    list.forEachIndexed { i, r ->
                        val x = P + (i / perCol) * (colW + 24f)
                        val y = top + (i % perCol) * step
                        text(c, ellipsize(r.name, colW, 26f, regular), x, y + 26f, 26f, MUTED)
                        val col = when { r.unavailable -> MUTED; r.alert -> AMBER; else -> INK }
                        text(c, ellipsize(r.value, colW, 40f, medium), x, y + 26f + 46f, 40f, col, medium)
                    }
                }
            }
        }
    }

    private fun tyreColor(v: Double?) = when { v == null -> MUTED; v < 28 -> RED; v < 32 -> AMBER; else -> INK }

    /** Tyres like BYD's own cluster: the truck from above with pressure and temperature at each wheel (a 2 x 2 grid when narrow). */
    private fun drawTyres(c: Canvas, d: ClusterData) {
        if (frame.style != 0) label(c, "Tyres")
        val psi = d.tyresPsi; val temp = d.tyresC
        // Like BYD's cluster: "35.0 psi" with "23 °C" under it.
        fun corner(i: Int, x: Float, y: Float, size: Float) {
            hero(c, psi[i]?.let { "%.1f".format(it) } ?: "--", "psi", x, y, size, tyreColor(psi[i]), Paint.Align.CENTER, unitScale = 0.45f)
            text(c, temp[i]?.let { "${it.roundToInt()} °C" } ?: "", x, y + size * 0.78f, size * 0.55f, MUTED, regular, Paint.Align.CENTER)
        }
        if (W < 480f) {
            val size = minOf(46f, W * 0.13f)
            for (i in 0..3) corner(i, if (i % 2 == 0) W * 0.27f else W * 0.73f, if (i < 2) H * 0.38f else H * 0.76f, size)
            return
        }
        // Truck outline in the middle, values either side.
        val bodyH = minOf(H * 0.62f, 250f); val bodyW = bodyH * 0.34f; val top = (H - bodyH) / 2f + 10f; val cx = W / 2f
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = alpha(MUTED, 170)
        rect.set(cx - bodyW / 2, top, cx + bodyW / 2, top + bodyH); c.drawRoundRect(rect, bodyW * 0.3f, bodyW * 0.3f, p)
        c.drawLine(cx - bodyW / 2 + 8f, top + bodyH * 0.45f, cx + bodyW / 2 - 8f, top + bodyH * 0.45f, p)   // cab / tray
        p.style = Paint.Style.FILL; p.color = alpha(MUTED, 120)
        for ((dx, fy) in listOf(-1f to 0.16f, 1f to 0.16f, -1f to 0.72f, 1f to 0.72f)) {
            val wx = cx + dx * (bodyW / 2 + 4f) - (if (dx < 0) 14f else 0f)
            rect.set(wx, top + bodyH * fy, wx + 14f, top + bodyH * fy + bodyH * 0.16f); c.drawRoundRect(rect, 5f, 5f, p)
        }
        val size = minOf(50f, H * 0.13f)
        val off = minOf(W * 0.3f, bodyW / 2 + 36f + size * 1.5f)
        corner(0, cx - off, top + bodyH * 0.26f, size); corner(1, cx + off, top + bodyH * 0.26f, size)
        corner(2, cx - off, top + bodyH * 0.82f, size); corner(3, cx + off, top + bodyH * 0.82f, size)
    }

    /** Whole degrees with a sign, never "-0". */
    private fun deg(v: Float): String { val r = v.roundToInt(); return if (r > 0) "+$r°" else "$r°" }

    private fun drawTilt(c: Canvas, d: ClusterData) {
        if (frame.style != 0 || !wide) label(c, "Attitude")
        val pitch = d.pitchDeg; val roll = d.rollDeg
        val r = if (wide) minOf(H * 0.34f, W * 0.2f) else minOf(H * 0.28f, (W - 2 * P) * 0.42f)
        val cx = if (wide) P + 20f + r else W / 2f
        val cy = if (wide) H / 2f + 16f else P + 52f + r
        c.save()
        path.reset(); path.addCircle(cx, cy, r, Path.Direction.CW); c.clipPath(path)
        c.rotate(-(roll ?: 0f), cx, cy)
        val horizon = cy + (pitch ?: 0f) * (r / 30f)
        p.reset(); p.color = alpha(BLUE, 70); c.drawRect(cx - 2 * r, cy - 2 * r, cx + 2 * r, horizon, p)
        p.color = alpha(AMBER, 45); c.drawRect(cx - 2 * r, horizon, cx + 2 * r, cy + 2 * r, p)
        p.color = INK; p.strokeWidth = 3f; c.drawLine(cx - 2 * r, horizon, cx + 2 * r, horizon, p)
        c.restore()
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = alpha(MUTED, 170)
        c.drawCircle(cx, cy, r, p)
        p.color = AMBER; p.strokeWidth = 5f
        c.drawLine(cx - r * 0.45f, cy, cx - r * 0.12f, cy, p); c.drawLine(cx + r * 0.12f, cy, cx + r * 0.45f, cy, p)
        if (pitch == null) {
            text(c, "Learning level…", if (wide) W * 0.72f else W / 2f, if (wide) H / 2f + 12f else H - P - 8f, 28f, MUTED, regular, Paint.Align.CENTER)
            return
        }
        if (wide) {
            val x = cx + r + 50f
            text(c, "Pitch", x, H * 0.36f, 28f, MUTED, regular)
            hero(c, deg(pitch), "", x, H * 0.36f + 76f, 80f)
            text(c, "Roll", x, H * 0.70f, 28f, MUTED, regular)
            hero(c, deg(roll ?: 0f), "", x, H * 0.70f + 76f, 80f)
        } else {
            text(c, "P ${deg(pitch)}   R ${deg(roll ?: 0f)}", W / 2f, H - P - 8f, 32f, INK, medium, Paint.Align.CENTER)
        }
    }

    private fun drawCalibrationOverlay(canvas: Canvas, safeL: Float, safeT: Float, safeR: Float, safeB: Float) {
        val safeW = (safeR - safeL).roundToInt()
        val safeH = (safeB - safeT).roundToInt()
        val ratio = if (safeH > 0) safeW.toFloat() / safeH.toFloat() else 0f

        // Dim cards slightly so the ruler and safe-area border stand out clearly on the cluster.
        p.reset(); p.color = Color.argb(145, Color.red(BG), Color.green(BG), Color.blue(BG))
        canvas.drawRect(0f, 0f, cw.toFloat(), ch.toFloat(), p)

        // Full-display 100px ruler grid with pixel coordinates along top & left.
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f; p.color = Color.argb(90, Color.red(MUTED), Color.green(MUTED), Color.blue(MUTED))
        var gx = 100
        while (gx < cw) {
            canvas.drawLine(gx.toFloat(), 0f, gx.toFloat(), ch.toFloat(), p)
            text(canvas, "$gx", gx.toFloat(), 26f, 18f, MUTED, regular, Paint.Align.CENTER)
            gx += 100
        }
        var gy = 100
        while (gy < ch) {
            canvas.drawLine(0f, gy.toFloat(), cw.toFloat(), gy.toFloat(), p)
            text(canvas, "$gy", 10f, gy.toFloat() - 6f, 18f, MUTED, regular, Paint.Align.LEFT)
            gy += 100
        }

        // Outer full-screen border (amber) showing raw HDMI bounds.
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = 4f; p.color = AMBER
        canvas.drawRect(2f, 2f, cw - 2f, ch - 2f, p)

        // Calibrated safe-area rectangle (bright green) + thick corner brackets.
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = GREEN
        canvas.drawRect(safeL + 3f, safeT + 3f, safeR - 3f, safeB - 3f, p)

        val arm = 48f
        p.strokeWidth = 10f; p.color = BLUE
        // Top-left
        canvas.drawLine(safeL, safeT + 5f, safeL + arm, safeT + 5f, p)
        canvas.drawLine(safeL + 5f, safeT, safeL + 5f, safeT + arm, p)
        // Top-right
        canvas.drawLine(safeR - arm, safeT + 5f, safeR, safeT + 5f, p)
        canvas.drawLine(safeR - 5f, safeT, safeR - 5f, safeT + arm, p)
        // Bottom-left
        canvas.drawLine(safeL, safeB - 5f, safeL + arm, safeB - 5f, p)
        canvas.drawLine(safeL + 5f, safeB - arm, safeL + 5f, safeB, p)
        // Bottom-right
        canvas.drawLine(safeR - arm, safeB - 5f, safeR, safeB - 5f, p)
        canvas.drawLine(safeR - 5f, safeB - arm, safeR - 5f, safeB, p)

        // Edge margin labels inside the safe box.
        val cx = (safeL + safeR) / 2f
        val cy = (safeT + safeB) / 2f
        text(canvas, "TOP ${margins.top}px", cx, safeT + 44f, 26f, GREEN, medium, Paint.Align.CENTER)
        text(canvas, "BOTTOM ${margins.bottom}px", cx, safeB - 20f, 26f, GREEN, medium, Paint.Align.CENTER)
        text(canvas, "L ${margins.left}px", safeL + 22f, cy, 26f, GREEN, medium, Paint.Align.LEFT)
        text(canvas, "R ${margins.right}px", safeR - 22f, cy, 26f, GREEN, medium, Paint.Align.RIGHT)

        // Centred info card with exact usable pixel dimensions and aspect ratio.
        val boxW = minOf(900f, (safeR - safeL) - 40f).coerceAtLeast(320f)
        val boxH = 190f
        rect.set(cx - boxW / 2f, cy - boxH / 2f, cx + boxW / 2f, cy + boxH / 2f)
        p.reset(); p.isAntiAlias = true; p.style = Paint.Style.FILL; p.color = Color.argb(235, Color.red(CARD), Color.green(CARD), Color.blue(CARD))
        canvas.drawRoundRect(rect, 20f, 20f, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 3f; p.color = GREEN
        canvas.drawRoundRect(rect, 20f, 20f, p)

        text(canvas, "VISIBLE AREA: $safeW × $safeH px  (%.2f : 1)".format(ratio), cx, cy - 26f, 38f, INK, medium, Paint.Align.CENTER)
        text(canvas, "Raw HDMI: $cw × $ch px  (%.2f : 1)".format(cw.toFloat() / ch.toFloat()), cx, cy + 26f, 26f, BLUE, regular, Paint.Align.CENTER)
        text(canvas, "Set L / R / T / B on the main screen (Cluster › Advanced) until all 4 green edges show", cx, cy + 68f, 22f, MUTED, regular, Paint.Align.CENTER)
    }

    companion object {
        const val CANVAS_W = 1920f
        const val CANVAS_H = 720f
        private const val RADIUS = 28f

        /** The visible part of the 1920 x 720 cluster (inside BYD's own bars), in canvas px. */
        fun safeArea(m: ClusterMargins): RectF {
            val l = m.left.toFloat().coerceIn(0f, CANVAS_W * 0.45f)
            val r = (CANVAS_W - m.right).coerceIn(l + 160f, CANVAS_W)
            val t = m.top.toFloat().coerceIn(0f, CANVAS_H * 0.45f)
            val b = (CANVAS_H - m.bottom).coerceIn(t + 120f, CANVAS_H)
            return RectF(l, t, r, b)
        }

        /** Where each slot goes, in canvas px: [TestLabBridge.UNITS] columns across the visible area, the group centred. */
        fun slotRects(slots: List<ClusterSlot>, m: ClusterMargins, band: Int = 0): List<RectF> {
            val sa = safeArea(m)
            val (top, bottom) = bandOf(sa, band)
            val units = TestLabBridge.UNITS
            val unitW = (sa.width() - 2 * PAD_X + GAP) / units
            val total = slots.sumOf { it.size }.coerceAtMost(units)
            var x = sa.left + PAD_X + (units - total) * unitW / 2f
            return slots.map { s ->
                RectF(x, top, x + s.size * unitW - GAP, bottom).also { x += s.size * unitW }
            }
        }

        /** Free room either side of the (centred) widgets, at least a column wide; true = before the first widget. */
        fun freeRects(slots: List<ClusterSlot>, m: ClusterMargins, band: Int = 0): List<Pair<RectF, Boolean>> {
            val sa = safeArea(m)
            val (top, bottom) = bandOf(sa, band)
            val unitW = (sa.width() - 2 * PAD_X + GAP) / TestLabBridge.UNITS
            val rects = slotRects(slots, m, band)
            val l = sa.left + PAD_X; val r = sa.right - PAD_X
            val first = rects.firstOrNull()?.left ?: r
            val last = rects.lastOrNull()?.right ?: l
            val out = mutableListOf<Pair<RectF, Boolean>>()
            if (rects.isNotEmpty() && first - GAP - l >= unitW * 0.9f) out += RectF(l, top, first - GAP, bottom) to true
            if (r - (last + GAP) >= unitW * 0.9f) out += RectF(if (rects.isEmpty()) l else last + GAP, top, r, bottom) to false
            return out
        }

        private const val PAD_X = 24f
        private const val GAP = 20f
        private const val PAD_Y = 20f

        /** Top and bottom of the widgets for [band]: the full visible height, or a 62% band at the top, middle or bottom. */
        private fun bandOf(sa: RectF, band: Int): Pair<Float, Float> {
            val full = sa.height() - 2 * PAD_Y
            val h = if (band == 0) full else full * 0.62f
            val top = when (band) { 2 -> sa.top + PAD_Y + (full - h) / 2f; 3 -> sa.bottom - PAD_Y - h; else -> sa.top + PAD_Y }
            return top to top + h
        }
    }
}
