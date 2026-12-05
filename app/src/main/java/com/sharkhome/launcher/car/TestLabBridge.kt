package com.sharkhome.launcher.car

import android.app.Presentation
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Color as AColor
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.sharkhome.launcher.container
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class ClusterWidget(val id: String, val label: String) {
    SPEED("speed", "Speed"),
    POWER("power", "Power"),
    BATTERY("battery", "Battery"),
    TYRES("tyres", "Tyres"),
    TILT("tilt", "Attitude"),
    TRIP("trip", "Trip"),
    HEALTH("health", "12V & oil"),
    CLOCK("clock", "Clock"),
    MEDIA("media", "Now playing"),
    CAMERA("camera", "Camera"),
    HOME_ASSISTANT("ha", "Home Assistant"),
    /** Leaves part of the cluster clear (for BYD's own picture, when the cluster shows it through). Can be used more than once. */
    SPACE("space", "Space"),
}

/** One widget on the cluster and how many of the 6 columns it takes (1 small, 2 medium, 3 large, 4 extra large). */
data class ClusterSlot(val widget: ClusterWidget, val size: Int)

data class DisplaySummary(
    val id: Int,
    val name: String,
    val width: Int,
    val height: Int,
    val dpi: Int,
    val isPresentation: Boolean,
)

/**
 * Experimental bridge for second-screen cluster Presentation (displayId = 1, 1920x720),
 * ClusterCommManager IPC, AvmService AIDL, BydAutoService broadcasts, and cluster media metadata.
 */
object TestLabBridge {
    private const val TAG = "SharkLab"

    // ClusterCommManager constants from BydCarSettings InstrumentMediaManagerImpl
    const val DATA_TYPE_NAVI_SEND_DISPLAY_MODE = 30
    const val DATA_TYPE_NAVI_SEND_PRESENTATION_STATE = 31
    const val DATA_TYPE_NAVI_TBT_INFO = 32
    const val DATA_TYPE_NAVI_REQUEST_MAP_FOCUS = 33
    const val DATA_TYPE_NAVI_ABANDON_MAP_FOCUS = 34


    private val _avmBound = MutableStateFlow(false)
    val avmBound: StateFlow<Boolean> = _avmBound
    private var avmBinder: Any? = null
    private var avmConn: ServiceConnection? = null

    fun listDisplays(ctx: Context): List<DisplaySummary> {
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return emptyList()
        val presIds = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).map { it.displayId }.toSet()
        return dm.displays.map { d ->
            val m = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            d.getRealMetrics(m)
            DisplaySummary(
                id = d.displayId,
                name = d.name ?: "Display ${d.displayId}",
                width = m.widthPixels,
                height = m.heightPixels,
                dpi = m.densityDpi,
                isPresentation = d.displayId in presIds || (d.flags and Display.FLAG_PRESENTATION) != 0,
            )
        }
    }

    private var provider: (() -> ClusterData)? = null
    private var themeProvider: (() -> ClusterTheme)? = null

    val DEFAULT_LAYOUT = listOf(ClusterSlot(ClusterWidget.BATTERY, 2), ClusterSlot(ClusterWidget.SPACE, 2), ClusterSlot(ClusterWidget.TYRES, 2))
    private val _layout = MutableStateFlow(DEFAULT_LAYOUT)
    /** Widgets on the cluster, left to right, with their sizes (at most [UNITS] columns in all). Remembered. */
    val layout: StateFlow<List<ClusterSlot>> = _layout

    private val _style = MutableStateFlow(0)
    /** 0 Clear (no cards, transparent window), 1 Glass (faint cards), 2 Cards (solid, theme background). */
    val style: StateFlow<Int> = _style
    private val _background = MutableStateFlow(0)
    /** 0 black, 1 day scene, 2 night scene, 3 the driver's photo, 4 BYD (transparent window: no picture sent). */
    val background: StateFlow<Int> = _background
    /** The background picture now in use (null for black), and whether it's light (dark text then). */
    @Volatile var bgBitmap: android.graphics.Bitmap? = null
        private set
    @Volatile private var bgLight = false
    @Volatile private var bgVersion = 0

    private fun loadBackground(ctx: Context) {
        val mode = _background.value
        val b = when (mode) { 1 -> ClusterScene.render(false); 2 -> ClusterScene.render(true); 3 -> ClusterScene.loadPhoto(ctx); else -> null }
        bgLight = b != null && ClusterScene.isLight(b)
        bgBitmap = b
        bgVersion++
    }

    fun setBackground(ctx: Context, v: Int) {
        val wasByd = _background.value == 4
        _background.value = v.coerceIn(0, 4)
        // The window's transparency is fixed when it opens, so switching to or from BYD reopens it.
        if (wasByd != (_background.value == 4)) kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main).launch { detach() }
        ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE).edit().putInt("background", _background.value).apply()
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default).launch {
            loadBackground(ctx.applicationContext)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { tick() }
        }
    }

    /** Uses a picked photo as the background; false if it couldn't be read. */
    suspend fun setPhoto(ctx: Context, uri: android.net.Uri): Boolean {
        val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { ClusterScene.savePhoto(ctx, uri) }
        if (ok) setBackground(ctx, 3)
        return ok
    }

    private val _band = MutableStateFlow(0)
    /** 0 widgets fill the visible height, 1 top, 2 centre, 3 bottom (a shorter band). */
    val band: StateFlow<Int> = _band
    private val _cameraSource = MutableStateFlow(0)
    /** Camera widget: 0 follows the gear (rear in R, front otherwise), 1 always front, 2 always rear. */
    val cameraSource: StateFlow<Int> = _cameraSource

    private val _enabled = MutableStateFlow(false)
    /** The driver's "Show on cluster" switch. Remembered, so the widgets come back by themselves after standby. */
    val enabled: StateFlow<Boolean> = _enabled

    private val _margins = MutableStateFlow(ClusterMargins.DEFAULT)
    /** Safe-area margins (px) inset from the 1920x720 display edges. Remembered between launches. */
    val margins: StateFlow<ClusterMargins> = _margins

    private val _haEntities = MutableStateFlow<List<String>>(emptyList())
    /** Home Assistant entity ids on the cluster's Home Assistant widget (up to [MAX_HA]); empty = the Home widget's picks. */
    val haEntities: StateFlow<List<String>> = _haEntities
    const val MAX_HA = 4

    fun setHaEntities(ctx: Context, ids: List<String>) {
        val list = ids.distinct().take(MAX_HA)
        _haEntities.value = list
        ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE).edit().putString("haEntities", list.joinToString("~")).apply()
        tick()
    }

    private val _calibrationMode = MutableStateFlow(false)
    /** Draws a bright safe-area border, pixel grid and aspect-ratio readout on the cluster display. */
    val calibrationMode: StateFlow<Boolean> = _calibrationMode

    private val _frame = MutableStateFlow(ClusterFrame())
    /** Everything the cluster is drawing right now; the Cluster tab's preview draws the same frame. */
    val frame: StateFlow<ClusterFrame> = _frame

    /** True while the widgets window is up on the cluster display. */
    private val _presenting = MutableStateFlow(false)
    val presenting: StateFlow<Boolean> = _presenting
    private val _status = MutableStateFlow<String?>(null)
    /** Why the cluster isn't showing (no display, no overlay permission...), or null. */
    val status: StateFlow<String?> = _status

    private var appCtx: Context? = null
    private var clusterWm: WindowManager? = null
    private var clusterView: ClusterView? = null
    private var clusterRoot: android.widget.FrameLayout? = null
    private var nextAttachMs = 0L

    /** Called once at start-up: restores the choices and keeps the cluster window up and fed while it's switched on. */
    fun configure(ctx: Context, scope: kotlinx.coroutines.CoroutineScope, theme: () -> ClusterTheme, dataProvider: () -> ClusterData) {
        appCtx = ctx.applicationContext
        bridgeScope = scope
        _keepFullMap.value = ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE).getBoolean("keepFullMap", true)
        armFullMap()
        provider = dataProvider
        themeProvider = theme
        val sp = ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE)
        val saved = sp.getString("layout", null)?.let { parseLayout(it) }
            // Before v0.6.836: 1-3 widget ids, each drawn the same size.
            ?: sp.getString("widgets", null)?.split(",")?.mapNotNull { id -> ClusterWidget.entries.firstOrNull { it.id == id } }
                ?.distinct()?.take(3)?.map { ClusterSlot(it, 2) }
        if (!saved.isNullOrEmpty()) _layout.value = saved
        _style.value = sp.getInt("style", 0).coerceIn(0, 2)
        _cameraSource.value = sp.getInt("cameraSource", 0).coerceIn(0, 2)
        _band.value = sp.getInt("band", 0).coerceIn(0, 3)
        _background.value = sp.getInt("background", 0).coerceIn(0, 4)
        // 0.6.839 left a test screenshot as the saved photo under this name; real photos are saved as cluster_photo.jpg.
        runCatching { java.io.File(ctx.filesDir, "cluster_bg.jpg").delete() }
        if (_background.value in 1..3) scope.launch(kotlinx.coroutines.Dispatchers.Default) { loadBackground(ctx.applicationContext) }
        _enabled.value = sp.getBoolean("enabled", false)
        _haEntities.value = (sp.getString("haEntities", "") ?: "").split("~").filter { it.isNotBlank() }.take(MAX_HA)
        // The visible area is fixed at the size measured on the car (0.6.840 removed the calibration controls).
        _margins.value = ClusterMargins.DEFAULT
        feedJob?.cancel()
        feedJob = scope.launch(kotlinx.coroutines.Dispatchers.Main) {
            while (true) {
                runCatching { tick() }.onFailure { Log.e(TAG, "cluster tick: $it") }
                kotlinx.coroutines.delay(500)
            }
        }
    }
    private var feedJob: kotlinx.coroutines.Job? = null

    private fun tick() {
        val data = provider?.invoke() ?: ClusterData()
        val f = ClusterFrame(_layout.value, data, _margins.value, _calibrationMode.value,
            themeProvider?.invoke() ?: ClusterTheme(), System.currentTimeMillis() / 60_000L,
            style = _style.value, camera = cameraFor(data.gear), band = _band.value,
            bgVersion = if (bgBitmap == null) 0 else bgVersion, bgLight = bgBitmap != null && bgLight,
            transparent = _background.value == 4)
        _frame.value = f
        val ctx = appCtx ?: return
        checkFullMap(ctx)
        checkMapState(ctx)
        if (_enabled.value && !campPaused && clusterView == null && android.os.SystemClock.uptimeMillis() >= nextAttachMs) {
            val why = attach(ctx)
            _status.value = why
            if (why != null) nextAttachMs = android.os.SystemClock.uptimeMillis() + 5_000L
        } else if ((!_enabled.value || campPaused) && clusterView != null) detach()
        clusterView?.let { v ->
            if (!v.isAttachedToWindow && v.windowToken == null && android.os.SystemClock.uptimeMillis() > nextAttachMs + 3_000L) {
                // The display went away (standby): drop it and attach again when it's back.
                detach(); return
            }
            v.frame = f
            syncCameras(f)
        }
    }

    /** Which camera the Camera widget shows for [gear]. */
    fun cameraFor(gear: String?): com.sharkhome.launcher.dashcam.Cam = when (_cameraSource.value) {
        1 -> com.sharkhome.launcher.dashcam.Cam.FRONT
        2 -> com.sharkhome.launcher.dashcam.Cam.REAR
        else -> if (gear == "R") com.sharkhome.launcher.dashcam.Cam.REAR else com.sharkhome.launcher.dashcam.Cam.FRONT
    }

    // Live camera views on the cluster window, one per Camera widget, under the widgets view (which leaves their space clear).
    private var camViews: List<View> = emptyList()
    private var camKey: String? = null
    private var holdingLive = false

    private fun syncCameras(f: ClusterFrame) {
        val root = clusterRoot ?: return
        val ctx = appCtx ?: return
        val rects = ClusterView.slotRects(f.widgets, f.margins, f.band).filterIndexed { i, _ -> f.widgets[i].widget == ClusterWidget.CAMERA }
        val key = if (rects.isEmpty()) null else f.camera.folder + rects.joinToString { "${it.left.toInt()},${it.width().toInt()},${it.height().toInt()}" } + root.width
        val engine = ctx.container.dashcam
        val want = rects.isNotEmpty()
        if (want != holdingLive) { holdingLive = want; if (want) engine.acquireLive() else engine.releaseLive() }
        if (key == camKey) return
        camKey = key
        camViews.forEach { root.removeView(it) }
        if (root.width <= 0) { camKey = null; camViews = emptyList(); return }
        val s = root.width / ClusterView.CANVAS_W
        camViews = rects.map { r ->
            // A black backing, so the camera's space never shows what's behind (the BYD map) before its first frame.
            android.widget.FrameLayout(root.context).also { box ->
                box.setBackgroundColor(android.graphics.Color.BLACK)
                box.addView(com.sharkhome.launcher.ui.screens.newLiveStreamView(root.context, engine, f.camera, fill = true),
                    android.widget.FrameLayout.LayoutParams(-1, -1))
                val lp = android.widget.FrameLayout.LayoutParams((r.width() * s).toInt(), (r.height() * s).toInt())
                lp.leftMargin = (r.left * s).toInt(); lp.topMargin = (r.top * s).toInt()
                root.addView(box, 0, lp)
            }
        }
    }

    /** Puts the widgets window on the cluster display; returns why it couldn't, or null when it's showing. */
    private fun attach(ctx: Context): String? {
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return "DisplayManager unavailable"
        val target = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).firstOrNull() ?: dm.getDisplay(1)
            ?: return "The cluster screen isn't connected"
        if (!android.provider.Settings.canDrawOverlays(ctx)) return "Needs \"Display over other apps\" (Settings › Permissions)"
        return try {
            val dctx = ctx.createDisplayContext(target)
            val wm = dctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val v = ClusterView(dctx)
            v.frame = _frame.value
            val root = android.widget.FrameLayout(dctx)
            root.addView(v, android.widget.FrameLayout.LayoutParams(-1, -1))
            // Only a real size change rebuilds the cameras: this fires on every layout pass, and adding a camera view causes one,
            // so resetting on each pass rebuilt the cameras every tick (flicker, and a see-through gap on the BYD background).
            root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) camKey = null }
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                // Opaque: the cluster takes this as a plain video feed with no transparency, and showed nothing at all
                // from a translucent window (4 Dec 2026).
                // BYD background: translucent, so nothing is drawn where there are no widgets (tried 4 Dec before the
                // full-screen map was on, when even opaque showed nothing; needs a recheck with the map on).
                if (_background.value == 4) android.graphics.PixelFormat.TRANSLUCENT else android.graphics.PixelFormat.OPAQUE,
            ).apply { title = "SharkOS-CE cluster" }
            wm.addView(root, lp)
            clusterWm = wm; clusterView = v; clusterRoot = root
            nextAttachMs = android.os.SystemClock.uptimeMillis()
            _presenting.value = true
            armFullMap() // the cluster screen is (back) up: make sure BYD's map is on Full
            Log.e(TAG, "cluster widgets shown on display ${target.displayId} (${target.name})")
            null
        } catch (t: Throwable) {
            Log.e(TAG, "cluster attach failed", t)
            "Couldn't open the cluster screen: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun detach() {
        clusterView ?: return
        runCatching { clusterWm?.removeViewImmediate(clusterRoot) }
        clusterView = null; clusterWm = null; clusterRoot = null
        camViews = emptyList(); camKey = null
        if (holdingLive) { holdingLive = false; appCtx?.container?.dashcam?.releaseLive() }
        _presenting.value = false
    }

    /** Columns across the cluster's visible area. */
    const val UNITS = 6

    private fun parseLayout(s: String): List<ClusterSlot>? = s.split(",").mapNotNull { part ->
        val (id, size) = part.split(":").let { it[0] to (it.getOrNull(1)?.toIntOrNull() ?: 2) }
        ClusterWidget.entries.firstOrNull { it.id == id }?.let { ClusterSlot(it, size.coerceIn(1, 4)) }
    }.takeIf { it.isNotEmpty() }

    /**
     * New layout, left to right. Each widget except Space once, sizes 1-4, at most [UNITS] columns and at least one
     * widget; anything else changes nothing and returns false.
     */
    fun setLayout(ctx: Context, slots: List<ClusterSlot>): Boolean {
        if (slots.isEmpty() || slots.sumOf { it.size } > UNITS || slots.any { it.size !in 1..4 }) return false
        val named = slots.filter { it.widget != ClusterWidget.SPACE }.map { it.widget }
        if (named.size != named.distinct().size) return false
        _layout.value = slots
        ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE).edit()
            .putString("layout", slots.joinToString(",") { "${it.widget.id}:${it.size}" }).apply()
        tick()
        return true
    }

    fun setStyle(ctx: Context, v: Int) {
        _style.value = v.coerceIn(0, 2)
        ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE).edit().putInt("style", _style.value).apply()
        tick()
    }

    fun setBand(ctx: Context, v: Int) {
        _band.value = v.coerceIn(0, 3)
        ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE).edit().putInt("band", _band.value).apply()
        tick()
    }

    fun setCameraSource(ctx: Context, v: Int) {
        _cameraSource.value = v.coerceIn(0, 2)
        ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE).edit().putInt("cameraSource", _cameraSource.value).apply()
        tick()
    }

    // ---- BYD's full map. The cluster shows this app's window only while BYD navigation presents its map, which needs
    // Settings › Vehicle › Instrument › Instrument Navigation Display = Full (getInsNaviDisplayMode 4, read 5 Dec 2026).
    // After a restart it can come back as something else, so for 2 minutes after the app starts, Show on cluster is
    // turned on or the cluster screen comes back, this sets Full if it isn't. (Writing Settings.Global cluster_view
    // turned the map OFF with 1 but didn't bring it back with 4 on 5 Dec, so the instrument call is used.)
    private val _keepFullMap = MutableStateFlow(true)
    val keepFullMap: StateFlow<Boolean> = _keepFullMap
    @Volatile private var fullMapUntil = 0L
    @Volatile private var fullMapNext = 0L
    @Volatile private var fullMapBusy = false
    private var bridgeScope: kotlinx.coroutines.CoroutineScope? = null

    fun setKeepFullMap(ctx: Context, on: Boolean) {
        _keepFullMap.value = on
        ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE).edit().putBoolean("keepFullMap", on).apply()
        if (on) armFullMap()
    }

    private fun armFullMap() { fullMapUntil = android.os.SystemClock.uptimeMillis() + 120_000L; fullMapNext = 0L; navOpened = false; mapNext = 0L }
    @Volatile private var fullMapIsFull = false
    @Volatile private var navOpened = false

    /**
     * After a restart BYD navigation hasn't started, so nothing presents the map and the cluster ignores this app's
     * window (the bridge logs MAP_NOT_AGREED or nothing). Opening BYD navigation's screen once brings its map up
     * (OPEN_NAVI_FULL, seen 5 Dec 2026); SharkOS comes back to the front 4 s later.
     */
    private suspend fun openNavIfNeeded(ctx: Context) {
        val state = _mapState.value ?: return // unknown (logs unreadable): leave BYD navigation alone
        if (state == "OPEN_NAVI_FULL" || navOpened) { if (state == "OPEN_NAVI_FULL") fullMapUntil = 0L; return }
        navOpened = true
        Log.e(TAG, "cluster: BYD's map isn't up ($state), opening BYD navigation once")
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            runCatching {
                ctx.startActivity(android.content.Intent().setClassName("com.neusoft.na.navigation", "com.neusoft.na.mots.MainActivity")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { Log.e(TAG, "cluster: couldn't open BYD navigation: $it") }
        }
        kotlinx.coroutines.delay(4_000L)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            runCatching {
                ctx.startActivity(android.content.Intent(ctx, com.sharkhome.launcher.MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        }
        mapNext = 0L
    }

    private fun checkFullMap(ctx: Context) {
        val now = android.os.SystemClock.uptimeMillis()
        if (!_enabled.value || campPaused || !_keepFullMap.value || now > fullMapUntil || now < fullMapNext || fullMapBusy) return
        val scope = bridgeScope ?: return
        fullMapNext = now + 10_000L
        fullMapBusy = true
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val vehicle = ctx.container.vehicle
                val sig = vehicle.codes.signals["advanced.dashMap"] ?: return@launch
                val r = vehicle.read(sig)
                Log.e(TAG, "cluster: full map check: dashMap=${r.raw} map=${_mapState.value} ${r.error ?: ""}")
                val raw = r.raw ?: return@launch // the car isn't answering yet: try again in 10 s
                if (raw == 4.0) { fullMapIsFull = true; openNavIfNeeded(ctx); return@launch }
                fullMapIsFull = false
                val res = vehicle.writeLabel("advanced.dashMap", "Full screen")
                Log.e(TAG, "cluster: BYD's map was $raw, set Full: ${res.confirmed} ${res.message}")
            } catch (t: Throwable) {
                Log.e(TAG, "cluster: full map check failed: $t")
            } finally { fullMapBusy = false }
        }
    }

    // ---- Whether BYD's map really holds the cluster: BYD's cluster bridge logs "navigation_pop_info: OPEN_NAVI_FULL"
    // (QnxMessageCenter, W) when it does. Needs READ_LOGS (adb: pm grant com.sharkhome.launcher android.permission.READ_LOGS);
    // without it this stays null and nothing is said.
    private val _mapState = MutableStateFlow<String?>(null)
    val mapState: StateFlow<String?> = _mapState
    @Volatile private var mapNext = 0L
    @Volatile private var mapBusy = false
    private val popInfo = Regex("navigation_pop_info: ([A-Z_]+)")

    private fun checkMapState(ctx: Context) {
        val now = android.os.SystemClock.uptimeMillis()
        if (!_enabled.value || now < mapNext || mapBusy) return
        val direct = ctx.checkSelfPermission(android.Manifest.permission.READ_LOGS) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val adb = ctx.container.adb
        // Without READ_LOGS, the app's own adb connection (when it's set up) can read the line, less often.
        if (!direct && adb.state.value != com.sharkhome.launcher.system.LocalAdb.State.CONNECTED) { mapNext = now + 30_000L; return }
        mapNext = now + if (direct) 15_000L else 30_000L
        val scope = bridgeScope ?: return
        mapBusy = true
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val text = if (direct) {
                    val p = ProcessBuilder("logcat", "-d", "-s", "QnxMessageCenter:W").redirectErrorStream(true).start()
                    p.inputStream.bufferedReader().readText().also { p.waitFor() }
                } else adb.shell("logcat -d -s QnxMessageCenter:W | grep navigation_pop_info | tail -n 3").output
                // NONE: readable, but the bridge hasn't said anything since the head unit started.
                _mapState.value = popInfo.findAll(text).lastOrNull()?.groupValues?.get(1) ?: "NONE"
            } catch (_: Throwable) {
            } finally { mapBusy = false }
        }
    }

    /** Camp's dim cluster: the widgets window comes down while Camp is on (Show on cluster itself is left as set). */
    @Volatile var campPaused = false

    /** The "Show on cluster" switch. */
    fun setEnabled(ctx: Context, on: Boolean) {
        appCtx = ctx.applicationContext
        _enabled.value = on
        if (on) armFullMap()
        nextAttachMs = 0L
        ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply()
        if (!on) _status.value = null
        tick()
    }

    fun setMargins(ctx: Context, m: ClusterMargins) {
        val clamped = ClusterMargins(
            left = m.left.coerceIn(0, 700),
            right = m.right.coerceIn(0, 700),
            top = m.top.coerceIn(0, 260),
            bottom = m.bottom.coerceIn(0, 260),
        )
        _margins.value = clamped
        ctx.getSharedPreferences("cluster", Context.MODE_PRIVATE).edit()
            .putInt("marginLeft", clamped.left)
            .putInt("marginRight", clamped.right)
            .putInt("marginTop", clamped.top)
            .putInt("marginBottom", clamped.bottom)
            .apply()
        tick()
    }

    fun setCalibrationMode(on: Boolean) {
        _calibrationMode.value = on
        tick()
    }

    /** Test tab / old callers: same as the "Show on cluster" switch. */
    fun startPresentation(ctx: Context, @Suppress("UNUSED_PARAMETER") displayId: Int): String {
        setEnabled(ctx, true)
        return _status.value ?: "Showing the widgets on the cluster screen"
    }

    fun stopPresentation(): String {
        appCtx?.let { setEnabled(it, false) } ?: detach()
        return "Cluster widgets off"
    }

    fun getDashMapMode(byd: BydAutoBackend): Int? {
        val dev = byd.target("instrument.BYDAutoInstrumentDevice") ?: return null
        return try {
            dev.javaClass.getMethod("getInsNaviDisplayMode").invoke(dev) as? Int
        } catch (_: Throwable) {
            null
        }
    }

    fun setDashMapMode(byd: BydAutoBackend, mode: Int): String {
        val dev = byd.target("instrument.BYDAutoInstrumentDevice")
            ?: return "BYDAutoInstrumentDevice unavailable"
        return try {
            val r = dev.javaClass.getMethod("setInsNaviDisplayMode", Int::class.javaPrimitiveType).invoke(dev, mode)
            "setInsNaviDisplayMode($mode) -> $r"
        } catch (t: Throwable) {
            "setInsNaviDisplayMode($mode) error: ${(t.cause ?: t).message}"
        }
    }

    fun sendClusterCommand(ctx: Context, dataType: Int, bundle: Bundle): String {
        return try {
            val cl = SystemApk.classLoader(ctx, "com.byd.carsettings")
            val cls = Class.forName("com.ts.lib.cluster.ClusterCommManager", true, cl)
            val mgr = cls.getMethod("getInstance", Context::class.java).invoke(null, ctx)
                ?: return "ClusterCommManager.getInstance returned null"
            val ready = cls.getMethod("isServiceReady").invoke(mgr) as? Boolean ?: false
            val ok = cls.getMethod("sendCommand", Int::class.javaPrimitiveType, Bundle::class.java)
                .invoke(mgr, dataType, bundle)
            "ClusterCommManager.sendCommand($dataType, $bundle) ready=$ready -> $ok"
        } catch (t: Throwable) {
            val c = t.cause ?: t
            Log.e(TAG, "ClusterCommManager failed", c)
            "ClusterComm error: ${c.javaClass.simpleName}: ${c.message}"
        }
    }

    fun bindAvm(ctx: Context, onResult: (String) -> Unit) {
        if (avmBinder != null) {
            onResult("AvmService already bound")
            return
        }
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                try {
                    val cl = SystemApk.classLoader(ctx, "com.ts.avm")
                    val stub = Class.forName("com.ts.avm.IAvmServiceInterface\$Stub", true, cl)
                    avmBinder = stub.getMethod("asInterface", IBinder::class.java).invoke(null, service)
                    _avmBound.value = avmBinder != null
                    onResult("AvmService connected: ${avmBinder != null}")
                } catch (t: Throwable) {
                    val c = t.cause ?: t
                    onResult("AvmService bind error: ${c.message}")
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                avmBinder = null
                _avmBound.value = false
            }
        }
        avmConn = conn
        val intent = Intent().apply {
            component = ComponentName("com.ts.avm", "com.ts.avm.AvmAndroidService")
        }
        val ok = try {
            ctx.applicationContext.bindService(intent, conn, Context.BIND_AUTO_CREATE)
        } catch (t: Throwable) {
            onResult("bindService failed: ${t.message}")
            false
        }
        if (!ok) onResult("bindService(com.ts.avm.AvmAndroidService) returned false")
    }

    fun callAvm(method: String): String {
        val b = avmBinder ?: return "AvmService not bound"
        return try {
            val res = b.javaClass.getMethod(method).invoke(b)
            "AvmService.$method() -> $res"
        } catch (t: Throwable) {
            val c = t.cause ?: t
            "AvmService.$method() error: ${c.javaClass.simpleName}: ${c.message}"
        }
    }

    fun sendBydBroadcast(ctx: Context, action: String): String {
        return try {
            ctx.sendBroadcast(Intent(action))
            "Sent broadcast: $action"
        } catch (t: Throwable) {
            "Broadcast error ($action): ${t.message}"
        }
    }

    fun sendClusterMedia(byd: BydAutoBackend, title: String, artist: String): String {
        val dev = byd.target("instrument.BYDAutoInstrumentDevice")
            ?: return "BYDAutoInstrumentDevice unavailable"
        return try {
            val cls = dev.javaClass
            val r1 = cls.getMethod("setMusicName", String::class.java).invoke(dev, title)
            val r2 = cls.getMethod("setMusicSingerName", String::class.java).invoke(dev, artist)
            cls.getMethod("setPadTotalTime", Int::class.javaPrimitiveType).invoke(dev, 210)
            cls.getMethod("setPadPrsntTime", Int::class.javaPrimitiveType).invoke(dev, 45)
            "Sent cluster media '$title - $artist' -> name=$r1 artist=$r2"
        } catch (t: Throwable) {
            val c = t.cause ?: t
            "Cluster media error: ${c.javaClass.simpleName}: ${c.message}"
        }
    }
}
