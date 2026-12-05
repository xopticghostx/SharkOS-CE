package com.sharkhome.launcher.system

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.sharkhome.launcher.MainActivity
import com.sharkhome.launcher.dashcam.DashCamEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A small SharkOS-CE icon in BYD's top bar, beside the Bluetooth/Wi-Fi icons. A red dot shows while the
 * dash cam is recording; tapping it brings the app to the front. It is a plain overlay window (the app already has
 * "Display over other apps"), kept in step with the "Show icon in the top bar" setting.
 */
class TopBarIcon(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val engine: DashCamEngine,
    private val adb: LocalAdb,
) {
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private var view: IconView? = null
    private var triedGrant = false
    private var lp: WindowManager.LayoutParams? = null
    private var iconX = ICON_X
    private var triedEnable = false
    private var viewAcc = false
    private var viewWm: WindowManager? = null

    fun start() {
        scope.launch(Dispatchers.IO) { while (true) { delay(8000); runCatching { autoPlace() }.onFailure { Log.e(TAG, "auto place: $it") } } }
        scope.launch(Dispatchers.Main) {
            while (true) {
                runCatching { sync() }.onFailure { Log.e(TAG, "top bar icon: $it") }
                delay(1000)
            }
        }
    }

    private suspend fun sync() {
        val want = engine.settings.value.topBarIcon
        if (!want) { remove(); return }
        val svc = TopBarService.instance
        if (svc == null && !triedEnable) {
            // Turn the (empty) accessibility service on through the app's own shell, keeping any services already enabled. Once per run.
            triedEnable = true
            withContext(Dispatchers.IO) { runCatching { enableService() } }
        }
        // Moved between the two window kinds (service came or went): rebuild the icon.
        if (view != null && viewAcc != (svc != null)) remove()
        if (svc == null && !Settings.canDrawOverlays(ctx)) {
            // Display over other apps is allowed through the app's own shell if the user hasn't granted it yet (once per run).
            if (!triedGrant) {
                triedGrant = true
                withContext(Dispatchers.IO) {
                    runCatching { if (adb.state.value == LocalAdb.State.CONNECTED || adb.connect()) adb.shell("appops set ${ctx.packageName} SYSTEM_ALERT_WINDOW allow") }
                }
            }
            if (!Settings.canDrawOverlays(ctx)) return
        }
        val v = view ?: IconView(ctx).also { iv ->
            iv.setOnClickListener {
                ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
            val p = WindowManager.LayoutParams(
                TILE, TILE, if (svc != null) TYPE_ACCESSIBILITY_OVERLAY else WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT,
            ).apply { gravity = Gravity.TOP or Gravity.START; x = iconX; y = (BAR - TILE) / 2 }
            lp = p
            val w = svc?.getSystemService(WindowManager::class.java) ?: wm
            w.addView(iv, p)
            view = iv; viewWm = w; viewAcc = svc != null
            Log.e(TAG, "top bar icon shown at x=$iconX (${if (svc != null) "accessibility overlay, above the bar" else "plain overlay, under the bar"})")
        }
        v.recording = engine.status.value.running
    }

    /**
     * BYD's status bar is drawn above this window and its icons spread leftwards when more appear (hotspot, CarPlay...), so a
     * fixed spot ends up under them. Every few seconds: screenshot the bar (through the app's own shell), find the leftmost
     * BYD icon in the right-hand group, and sit just to its left. Our own icon is ignored; a failed capture changes nothing.
     */
    private suspend fun autoPlace() {
        if (view == null || (adb.state.value != LocalAdb.State.CONNECTED && !adb.connect())) return
        val dir = ctx.getExternalFilesDir(null) ?: return
        val file = java.io.File(dir, "bar.png")
        adb.shell("screencap -p ${file.absolutePath}; chmod 644 ${file.absolutePath}")
        val bmp = android.graphics.BitmapFactory.decodeFile(file.absolutePath) ?: return
        try {
            if (bmp.width < 1800) return
            val own = iconX
            val px = IntArray(bmp.width)
            val lit = BooleanArray(bmp.width)
            for (y in 20..64 step 3) {
                bmp.getPixels(px, 0, bmp.width, 0, y, bmp.width, 1)
                for (x in 0 until bmp.width) {
                    val p = px[x]
                    val r = (p shr 16) and 255; val g = (p shr 8) and 255; val b = p and 255
                    // BYD's icons are white or near-white; the bar can be see-through over a bright wallpaper (sky),
                    // so only light grey to white pixels count (a dimmed icon is light grey).
                    if (minOf(r, g, b) > 100 && maxOf(r, g, b) - minOf(r, g, b) < 20) lit[x] = true
                    // Bright, strongly coloured icons count too: another app's cyan icon (5 Dec 2026) sat next to ours
                    // and its touch area covered part of our icon.
                    else if (maxOf(r, g, b) > 170 && maxOf(r, g, b) - minOf(r, g, b) > 90) lit[x] = true
                }
            }
            for (x in (own - 6).coerceAtLeast(0)..(own + TILE + 6).coerceAtMost(bmp.width - 1)) lit[x] = false
            // Most of the bar lit means the capture caught a bright picture, not icons: leave the icon where it is.
            if ((300..1895).count { lit[it] } > 700) return
            var edge = -1
            var x = 1895
            while (x >= 300) {
                if (lit[x]) { if (edge < 0 || edge - x <= 110) edge = x else break }
                x--
            }
            if (edge < 0) return
            val want = (edge - 30 - TILE).coerceIn(300, 1500)
            if (kotlin.math.abs(want - iconX) >= 10) {
                Log.e(TAG, "auto place: leftmost BYD icon at x=$edge -> icon x $iconX -> $want")
                iconX = want
                withContext(Dispatchers.Main) { lp?.let { it.x = want; view?.let { v -> runCatching { (viewWm ?: wm).updateViewLayout(v, it) } } } }
            }
        } finally { bmp.recycle() }
    }

    private suspend fun enableService() {
        if (adb.state.value != LocalAdb.State.CONNECTED && !adb.connect()) return
        val comp = "${ctx.packageName}/${TopBarService::class.java.name}"
        val cur = adb.shell("settings get secure enabled_accessibility_services").output.trim().let { if (it == "null") "" else it }
        val others = cur.split(":").filter { it.isNotBlank() && it != comp }
        // Already listed but not connected: Android marks the service as crashed when the app was stopped (the car
        // turning off does that) and won't bind it again until it is switched off and on. So take it out first.
        if (cur.split(":").contains(comp)) {
            adb.shell("settings put secure enabled_accessibility_services '${others.joinToString(":")}'")
            kotlinx.coroutines.delay(500)
        }
        adb.shell("settings put secure enabled_accessibility_services '${(others + comp).joinToString(":")}'")
        adb.shell("settings put secure accessibility_enabled 1")
        Log.e(TAG, "accessibility service enabled for the top bar icon")
    }

    private fun remove() {
        val v = view ?: return
        runCatching { (viewWm ?: wm).removeView(v) }
        view = null
    }

    private class IconView(ctx: Context) : View(ctx) {
        var recording = false
            set(value) { if (field != value) { field = value; invalidate() } }
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2F6FED.toInt() }
        private val fin = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        private val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFE5322D.toInt() }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2f }
        private val clip = Path()
        private val launcher = runCatching { ctx.getDrawable(com.sharkhome.launcher.R.drawable.ic_launcher)?.mutate() }.getOrNull()

        init { contentDescription = "Open SharkOS-CE" }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            // The app's own launcher icon (adaptive: only its centre two thirds show), clipped to rounded corners.
            val ic = launcher
            if (ic != null) {
                c.save()
                clip.reset(); clip.addRoundRect(RectF(0f, 0f, w, h), 8f, 8f, Path.Direction.CW); c.clipPath(clip)
                val e = (w * 0.25f).toInt()
                ic.setBounds(-e, -e, w.toInt() + e, h.toInt() + e)
                ic.draw(c)
                c.restore()
            } else c.drawRoundRect(RectF(0f, 0f, w, h), 8f, 8f, bg)
            if (recording) {
                val r = w * 0.15f
                c.drawCircle(w - r - 1f, r + 1f, r, red)
                c.drawCircle(w - r - 1f, r + 1f, r, ring)
            }
        }
    }

    companion object {
        private const val TAG = "SharkTopBar"
        private const val TYPE_ACCESSIBILITY_OVERLAY = 2032
        private const val TILE = 36          // px, same size as the other top bar icons
        private const val BAR = 84           // px, height of BYD's top bar
        /**
         * Left edge in px. BYD's top bar icons sit at x ~ 1535 (Bluetooth), ~1620 (Wi-Fi); other apps' icons can sit at ~1435-1471,
         * so this goes just to their left. Measured on the 1920 px wide screen, 29 Nov 2026.
         */
        private const val ICON_X = 1200
    }
}
