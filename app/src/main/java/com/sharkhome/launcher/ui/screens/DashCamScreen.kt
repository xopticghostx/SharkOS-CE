package com.sharkhome.launcher.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.TextureView
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.sharkhome.launcher.container
import com.sharkhome.launcher.dashcam.Cam
import com.sharkhome.launcher.dashcam.Clip
import com.sharkhome.launcher.dashcam.DashCamEngine
import com.sharkhome.launcher.dashcam.Flatten
import com.sharkhome.launcher.dashcam.Photo
import com.sharkhome.launcher.dashcam.Quality
import com.sharkhome.launcher.dashcam.StartMode
import com.sharkhome.launcher.dashcam.Trip
import com.sharkhome.launcher.ui.C
import com.sharkhome.launcher.ui.LocalAccent
import com.sharkhome.launcher.ui.components.BtnStyle
import com.sharkhome.launcher.ui.components.DButton
import com.sharkhome.launcher.ui.components.DCard
import com.sharkhome.launcher.ui.components.Eyebrow
import com.sharkhome.launcher.ui.components.Hairline
import com.sharkhome.launcher.ui.components.LineSegmented
import com.sharkhome.launcher.ui.components.PillSwitch
import com.sharkhome.launcher.ui.components.Radius4
import com.sharkhome.launcher.ui.components.T
import com.sharkhome.launcher.ui.components.ThinBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

private const val MESH_COLS = 32
private const val MESH_ROWS = 24
private val dayFmt = SimpleDateFormat("EEE d MMM", Locale.getDefault())
private val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault())

private fun bytesText(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1024.0 * 1024 * 1024))
    b >= 1L shl 20 -> "%d MB".format(b shr 20)
    else -> "%d KB".format(b shr 10)
}

private fun durText(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d h %02d min".format(s / 3600, (s % 3600) / 60) else if (s >= 60) "%d min".format(s / 60) else "$s s"
}

private fun clockText(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** DashCam: live status, trips, saved clips and settings. Recording is done by a helper running as the shell user. */
@Composable
fun DashCamScreen() {
    val ctx = LocalContext.current
    val engine = ctx.container.dashcam
    val scope = rememberCoroutineScope()
    val status by engine.status.collectAsState()
    val busy by engine.busy.collectAsState()
    val result by engine.lastResult.collectAsState()
    val cfg by engine.settings.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var toast by remember { mutableStateOf<String?>(null) }
    var photoRefresh by remember { mutableIntStateOf(0) }

    // Trips are re-read from disk every few seconds while the screen is open.
    var tripsLoaded by remember { mutableStateOf(false) }
    val trips by produceState(emptyList<Trip>(), tab, status.running) {
        while (true) {
            value = engine.scan()
            tripsLoaded = true
            delay(4000)
        }
    }

    LaunchedEffect(toast) { if (toast != null) { delay(4000); toast = null } }

    Column(Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            T("DashCam", 32, FontWeight.Medium)
            RecPill(status.running, status.startedMs, busy)
            Box(Modifier.weight(1f))
            LineSegmented(listOf("Live", if (tripsLoaded) "Trips (${trips.count { !it.moment }})" else "Trips", if (tripsLoaded) "Saved (${trips.count { it.moment || it.kept }})" else "Saved", "Photos", "Settings"), tab, { tab = it }, Modifier.width(800.dp), height = 52.dp)
            Box(Modifier.weight(1f))
            DButton(
                if (status.running) "Stop recording" else "Start recording",
                { scope.launch { if (status.running) engine.stop(byUser = true) else engine.start() } },
                style = if (status.running) BtnStyle.Dark else BtnStyle.Primary, height = 52.dp, minWidth = 190.dp,
            )
            DButton(
                "Take photo",
                {
                    scope.launch {
                        toast = "Taking photos…"
                        val n = engine.takePhoto()
                        toast = if (n > 0) "Saved $n photo${if (n == 1) "" else "s"} to Photos." + (engine.lastPhotoNote?.let { " $it" } ?: "")
                        else "No photo saved. Check the cameras and try again."
                        if (n > 0) photoRefresh++
                    }
                },
                height = 52.dp,
            )
            DButton(
                "Save last ${cfg.saveMinutes} min",
                {
                    scope.launch {
                        toast = "Saving the last ${cfg.saveMinutes} minutes…"
                        val n = engine.saveLastMinutes()
                        toast = if (n > 0) "Saved the last ${cfg.saveMinutes} minutes ($n clips) to Saved." else "Nothing to save yet. Start recording first."
                    }
                },
                height = 52.dp,
            )
        }

        val note = toast ?: result ?: busy
        if (note != null) {
            Box(Modifier.fillMaxWidth().clip(Radius4).background(C.SurfacePanel).border(1.dp, C.Line, Radius4).padding(horizontal = 20.dp, vertical = 12.dp)) {
                T(note, 17, color = if (result != null && toast == null) C.Alert else C.Ink, maxLines = 2)
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (tab) {
                0 -> LiveTab(engine, trips)
                1 -> LibraryTab(engine, trips.filter { !it.moment }, "No trips yet. Drives appear here once recording has run for a minute.")
                2 -> LibraryTab(engine, trips.filter { it.moment || it.kept }, "Nothing saved. Use Save last ${cfg.saveMinutes} min, or Keep on a trip.")
                3 -> PhotosTab(engine, photoRefresh)
                else -> SettingsTab(engine)
            }
        }
    }
}

// ------------------------------------------------------------------ photos

@Composable
private fun PhotosTab(engine: DashCamEngine, refresh: Int) {
    var bump by remember { mutableIntStateOf(0) }
    val photos by produceState(emptyList<Photo>(), refresh, bump) { value = withContext(Dispatchers.IO) { engine.listPhotos() } }
    var selectedPath by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    val selected = photos.firstOrNull { it.file.path == selectedPath } ?: photos.firstOrNull()
    LaunchedEffect(selected?.file?.path) { confirmDelete = false }
    if (photos.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { T("No photos yet. Tap Take photo to save one from each camera.", 20, color = C.InkMuted) }
        return
    }
    val accent = LocalAccent.current
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        LazyColumn(Modifier.width(560.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(photos, key = { it.file.path }) { p ->
                val thumb by produceState<Bitmap?>(null, p.file.path) {
                    value = withContext(Dispatchers.IO) {
                        runCatching { BitmapFactory.decodeFile(p.file.path, BitmapFactory.Options().apply { inSampleSize = 8 }) }.getOrNull()
                    }
                }
                val sel = p.file.path == selected?.file?.path
                Row(
                    Modifier.fillMaxWidth().clip(Radius4).background(C.SurfaceCard)
                        .border(if (sel) 2.dp else 1.dp, if (sel) accent else C.Line, Radius4)
                        .clickable { selectedPath = p.file.path }.padding(10.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(160.dp).height(108.dp).clip(Radius4).background(C.SurfacePanel)) {
                        thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        T("${dayFmt.format(p.takenMs)} · ${timeFmt.format(p.takenMs)}", 19, FontWeight.Medium)
                        T(p.cam?.label ?: "Camera", 16, color = C.InkSecondary)
                        T(bytesText(p.file.length()), 15, color = C.InkMuted)
                    }
                }
            }
        }
        if (selected != null) {
            val full by produceState<Bitmap?>(null, selected.file.path) {
                value = withContext(Dispatchers.IO) {
                    runCatching { BitmapFactory.decodeFile(selected.file.path, BitmapFactory.Options().apply { inSampleSize = 2 }) }.getOrNull()
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f).fillMaxWidth().clip(Radius4).background(C.SurfacePanel), contentAlignment = Alignment.Center) {
                    full?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    T("${dayFmt.format(selected.takenMs)} · ${timeFmt.format(selected.takenMs)} · ${selected.cam?.label ?: ""}", 18, color = C.InkSecondary, modifier = Modifier.weight(1f))
                    DButton(if (confirmDelete) "Tap again to delete" else "Delete", {
                        if (confirmDelete) { engine.deletePhoto(selected); selectedPath = null; bump++ } else confirmDelete = true
                    }, height = 48.dp)
                }
            }
        }
    }
}

@Composable
private fun RecPill(running: Boolean, startedMs: Long, busy: String?) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running) { while (running) { now = System.currentTimeMillis(); delay(1000) } }
    val col = if (running) C.Alert else C.InkMuted
    Row(
        Modifier.clip(Radius4).border(1.dp, if (running) C.Alert else C.Line, Radius4).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(col))
        T(
            when {
                busy != null -> "Working…"
                running -> "Recording · ${clockText(now - startedMs)}"
                else -> "Not recording"
            }, 16, FontWeight.Medium, col,
        )
    }
}

// ------------------------------------------------------------------ live

@Composable
private fun LiveTab(engine: DashCamEngine, trips: List<Trip>) {
    val settings by engine.settings.collectAsState()
    val status by engine.status.collectAsState()
    val cams = settings.cams.sortedBy { it.ordinal }
    // The cameras get the whole width and most of the height; the status cards sit in a slim strip underneath.
    // Tap a camera to make it fill the area (the strip hides); tap it again to go back.
    var focus by remember { mutableStateOf<Cam?>(null) }
    val focused = focus?.takeIf { it in cams }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (focused != null) {
                LivePreview(engine, focused, status.running, Modifier.fillMaxSize(), onClick = { focus = null })
            } else {
                val rows = if (cams.size <= 2) 1 else 2
                val perRow = if (cams.size <= 2) cams.size.coerceAtLeast(1) else 2
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (r in 0 until rows) {
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            for (c in 0 until perRow) {
                                val cam = cams.getOrNull(r * perRow + c)
                                if (cam != null) LivePreview(engine, cam, status.running, Modifier.weight(1f).fillMaxHeight(), onClick = { focus = cam })
                                else Box(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
        if (focused == null) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            val storage = engine.storage(trips)
            DCard(Modifier.weight(1f).fillMaxHeight()) {
                Eyebrow("Recorder")
                StatusLine("State", if (status.running) "Recording" else "Stopped", if (status.running) C.Ok else C.InkMuted)
                StatusLine("Start mode", when (settings.startMode) {
                    StartMode.AUTO -> "Starts in D or R"
                    StartMode.ASK -> "Asks in D or R"
                    StartMode.MANUAL -> "Manual"
                })
                StatusLine("Picture", "${settings.quality.label} · ${settings.quality.fps} fps · 1280×864")
                StatusLine("Clips", "One per drive, no sound")
                if (status.error.isNotEmpty()) T(status.error, 16, color = C.Alert, maxLines = 2)
            }
            DCard(Modifier.weight(1f).fillMaxHeight()) {
                Eyebrow("Cameras")
                Cam.entries.forEach { cam ->
                    val on = cam in settings.cams
                    val frames = status.frames[cam.folder]
                    StatusLine(cam.label, when {
                        !on -> "Off"
                        status.running && frames != null -> "%,d frames".format(frames)
                        else -> "Ready"
                    }, if (!on) C.InkSubtle else C.Ink)
                }
            }
            DCard(Modifier.weight(1f).fillMaxHeight()) {
                Eyebrow("Loop storage")
                val frac = if (storage.limitBytes > 0) storage.loopBytes.toFloat() / storage.limitBytes else 0f
                ThinBar(frac, color = LocalAccent.current, height = 8.dp)
                T("${bytesText(storage.loopBytes)} of ${settings.storageGb} GB used · ${bytesText(storage.freeBytes)} free", 16, color = C.InkSecondary, maxLines = 2)
                T("${settings.storageGb} GB holds about ${"%.0f".format(DashCamEngine.loopHours(settings.storageGb, settings.cams.size, settings.quality))} hours of driving", 15, color = C.InkMuted, maxLines = 1)
                T("Folder: ${settings.storagePath}", 15, FontWeight.Medium, C.Ink, maxLines = 1)
            }
        }
    }
}

@Composable
private fun StatusLine(label: String, value: String, valueColor: Color = C.Ink) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        T(label, 17, color = C.InkSecondary)
        T(value, 17, FontWeight.Medium, valueColor)
    }
}

/** A live camera view outside Compose (the cluster window): same stream and drawing as the app's camera tiles. */
internal fun newLiveStreamView(ctx: Context, engine: DashCamEngine, cam: Cam, fill: Boolean): android.view.View =
    LiveStreamView(ctx, engine.livePort, { engine.liveToken }, cam.folder, { engine.settings.value.flatLive }, { fill })

/**
 * Live camera view fed by the recorder's localhost stream (RGB565 frames, ~15 fps). A reader thread draws each frame
 * straight onto a TextureView, so nothing runs on the UI thread and Compose doesn't recompose per frame.
 */
private class LiveStreamView(ctx: Context, private val port: Int, private val token: () -> String, private val cam: String, private val flat: () -> Boolean, private val fill: () -> Boolean = { false },
    private val mirror: () -> Boolean = { false }, private val bright: () -> Boolean = { false }) : TextureView(ctx) {
    /** "Brighter": more contrast and a lift in the shadows, for dark tracks at night. */
    private val brightFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix(floatArrayOf(
        1.35f, 0f, 0f, 0f, 30f,
        0f, 1.35f, 0f, 0f, 30f,
        0f, 0f, 1.35f, 0f, 30f,
        0f, 0f, 0f, 1f, 0f,
    )))
    var onStats: ((hasVideo: Boolean, fps: Int) -> Unit)? = null
    @Volatile private var active = false
    @Volatile private var socket: Socket? = null
    private var reader: Thread? = null
    private val surfaceLock = Object()
    private var surface: Surface? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()

    init {
        isOpaque = true
        surfaceTextureListener = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) { synchronized(surfaceLock) { surface = Surface(st) } }
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                synchronized(surfaceLock) { surface?.release(); surface = null }
                return true
            }
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        active = true
        reader = Thread({ readLoop() }, "live-$cam").apply { isDaemon = true; start() }
    }

    override fun onDetachedFromWindow() {
        active = false
        runCatching { socket?.close() }
        reader?.interrupt()
        reader = null
        super.onDetachedFromWindow()
    }

    private fun report(has: Boolean, fps: Int) { post { onStats?.invoke(has, fps) } }

    private fun readLoop() {
        var bmp: Bitmap? = null
        var buf = ByteArray(0)
        val hdr = ByteArray(16)
        while (active) {
            try {
                Socket().use { s ->
                    socket = s
                    s.tcpNoDelay = true
                    s.soTimeout = 4000
                    s.connect(InetSocketAddress("127.0.0.1", port), 1000)
                    s.getOutputStream().apply { write("${token()} $cam\n".toByteArray()); flush() }
                    val inp = DataInputStream(BufferedInputStream(s.getInputStream(), 1 shl 17))
                    var count = 0
                    var windowStart = SystemClock.uptimeMillis()
                    while (active) {
                        inp.readFully(hdr)
                        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
                        if (bb.getInt(0) != 0x564C4353) throw IOException("bad frame header")   // "SCLV"
                        val w = bb.getShort(4).toInt() and 0xFFFF
                        val h = bb.getShort(6).toInt() and 0xFFFF
                        val len = bb.getInt(12)
                        if (w <= 0 || h <= 0 || len != w * h * 2) throw IOException("bad frame size $w x $h / $len")
                        if (buf.size != len) buf = ByteArray(len)
                        inp.readFully(buf)
                        val b = bmp?.takeIf { it.width == w && it.height == h } ?: Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).also { bmp = it }
                        b.copyPixelsFromBuffer(ByteBuffer.wrap(buf))
                        draw(b)
                        count++
                        val now = SystemClock.uptimeMillis()
                        if (now - windowStart >= 1000) {
                            report(true, (count * 1000 / (now - windowStart)).toInt())
                            count = 0; windowStart = now
                        }
                    }
                }
            } catch (_: Exception) {
            }
            socket = null
            if (active) {
                report(false, 0)
                try { Thread.sleep(1000) } catch (_: InterruptedException) { }
            }
        }
    }

    private fun draw(b: Bitmap) {
        synchronized(surfaceLock) {
            val sf = surface ?: return
            // Hardware canvas: the GPU does the scaling, so the reader thread only copies pixels.
            val c = runCatching { sf.lockHardwareCanvas() }.getOrNull() ?: return
            try {
                val vw = width.toFloat(); val vh = height.toFloat()
                // Fit shows the whole frame; fill covers the view and crops the edges.
                val scale = if (fill()) maxOf(vw / b.width, vh / b.height) else minOf(vw / b.width, vh / b.height)
                val dw = b.width * scale; val dh = b.height * scale
                dst.set((vw - dw) / 2f, (vh - dh) / 2f, (vw + dw) / 2f, (vh + dh) / 2f)
                c.drawColor(android.graphics.Color.BLACK)
                paint.colorFilter = if (bright()) brightFilter else null
                // Mirror (rear camera, like BYD's reverse view): flip left-right around the centre.
                val mirrored = mirror()
                if (mirrored) { c.save(); c.scale(-1f, 1f, vw / 2f, vh / 2f) }
                if (flat()) {
                    // Straighten: the GPU draws the fisheye frame on a mesh whose points are moved to their flat positions.
                    c.save()
                    c.clipRect(maxOf(dst.left, 0f), maxOf(dst.top, 0f), minOf(dst.right, vw), minOf(dst.bottom, vh))
                    val verts = Flatten.mesh(MESH_COLS, MESH_ROWS, b.width.toFloat() / b.height, dst.left, dst.top, dw, dh)
                    c.drawBitmapMesh(b, MESH_COLS, MESH_ROWS, verts, 0, null, 0, paint)
                    c.restore()
                } else {
                    c.drawBitmap(b, null, dst, paint)
                }
                if (mirrored) c.restore()
            } finally {
                runCatching { sf.unlockCanvasAndPost(c) }
            }
        }
    }
}

/** Live view of one camera (straightened when DashCam's "flat" setting is on). Also used on Drive › Trail mode, with [overlay] on top. */
@Composable
internal fun LivePreview(
    engine: DashCamEngine, cam: Cam, recording: Boolean, modifier: Modifier, onClick: (() -> Unit)? = null,
    idleText: String = "Starting the cameras…",
    fill: Boolean = false,
    mirror: Boolean = false,
    bright: Boolean = false,
    overlay: @Composable androidx.compose.foundation.layout.BoxScope.() -> Unit = {},
) {
    // While this view is on screen (and the app is in front), the cameras stream even when nothing is recording.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    androidx.compose.runtime.DisposableEffect(lifecycle, engine) {
        var held = false
        fun hold(on: Boolean) { if (on != held) { held = on; if (on) engine.acquireLive() else engine.releaseLive() } }
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_START) hold(true)
            if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) hold(false)
        }
        lifecycle.addObserver(obs)
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) hold(true)
        onDispose { lifecycle.removeObserver(obs); hold(false) }
    }
    val previewing by engine.previewing.collectAsState()
    val fillNow by androidx.compose.runtime.rememberUpdatedState(fill)
    val mirrorNow by androidx.compose.runtime.rememberUpdatedState(mirror)
    val brightNow by androidx.compose.runtime.rememberUpdatedState(bright)
    @Suppress("NAME_SHADOWING") val recording = recording || previewing
    var streamOk by remember(cam) { mutableStateOf(false) }
    var fps by remember(cam) { mutableIntStateOf(0) }
    // Fallback while the stream isn't connected (e.g. an older recorder still running): the 1-a-second still frame.
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, cam, recording, streamOk) {
        var lastMod = -1L
        while (!streamOk) {
            val decoded = withContext(Dispatchers.IO) {
                val f = engine.previewFile(cam)
                val mod = f.lastModified()
                if (!recording || !f.exists() || System.currentTimeMillis() - mod >= 8000L) {
                    lastMod = -1L
                    Pair(true, null)
                } else if (mod != lastMod) {
                    val img = runCatching { BitmapFactory.decodeFile(f.path)?.asImageBitmap() }.getOrNull()
                    if (img != null) lastMod = mod
                    Pair(img != null, img)
                } else {
                    Pair(false, null)
                }
            }
            if (decoded.first) value = decoded.second
            delay(1000)
        }
    }
    Box(modifier.clip(Radius4).background(Color(0xFF0B0B0B)).border(1.dp, C.Line, Radius4)) {
        if (recording) {
            key(cam) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { c ->
                        LiveStreamView(c, engine.livePort, { engine.liveToken }, cam.folder, { engine.settings.value.flatLive }, { fillNow }, { mirrorNow }, { brightNow }).apply {
                            onStats = { has, f -> streamOk = has; fps = f }
                        }
                    },
                )
            }
        }
        val b = bmp
        if (!streamOk || !recording) {
            if (b != null && recording) Image(b, cam.label, Modifier.fillMaxSize().background(Color(0xFF0B0B0B)), contentScale = if (fill) ContentScale.Crop else ContentScale.Fit)
            else Box(Modifier.fillMaxSize().background(Color(0xFF0B0B0B)), contentAlignment = Alignment.Center) {
                T(if (recording) "Waiting for video…" else idleText.ifEmpty { "" }, 18, color = Color(0xFF8A8A8A))
            }
        }
        // Camera name, large enough to read at a glance.
        Row(
            Modifier.align(Alignment.TopStart).padding(14.dp).clip(Radius4).background(Color(0xB3000000)).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            T(cam.label, 26, FontWeight.SemiBold, Color.White)
            if (recording && streamOk) T("$fps fps", 17, FontWeight.Medium, Color(0xFFB8B8B8))
        }
        if (onClick != null) Box(Modifier.matchParentSize().clickable(onClick = onClick))
        overlay()
    }
}

// ------------------------------------------------------------------ trips / saved

@Composable
private fun LibraryTab(engine: DashCamEngine, items: List<Trip>, emptyText: String) {
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = items.firstOrNull { it.id == selectedId } ?: items.firstOrNull()
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { T(emptyText, 20, color = C.InkMuted) }
        return
    }
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        LazyColumn(Modifier.width(560.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { (if (it.moment) "m_" else "t_") + it.id }) { t ->
                TripRow(t, t.id == selected?.id && t.moment == selected.moment) { selectedId = t.id }
            }
        }
        if (selected != null) TripPlayer(engine, selected, Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun TripRow(t: Trip, selected: Boolean, onClick: () -> Unit) {
    val accent = LocalAccent.current
    Column(
        Modifier.fillMaxWidth().clip(Radius4).background(C.SurfaceCard)
            .border(if (selected) 2.dp else 1.dp, if (selected) accent else C.Line, Radius4)
            .clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            T("${dayFmt.format(t.startMs)} · ${timeFmt.format(t.startMs)}" + if (t.moment) " · Saved moment" else "", 19, FontWeight.Medium, modifier = Modifier.weight(1f))
            if (t.active) T("Recording now", 15, FontWeight.Medium, C.Alert) else if (t.kept) T("Kept", 15, FontWeight.Medium, accent)
        }
        val parts = buildList {
            add(durText(t.durationMs))
            t.distanceKm?.takeIf { it >= 0.1 }?.let { add("%.1f km".format(it)) }
            add(bytesText(t.sizeBytes))
            add(t.cams.joinToString(" ") { it.label.first().toString() })
        }
        T(parts.joinToString("  ·  "), 16, color = C.InkSecondary)
    }
}

@Composable
private fun TripPlayer(engine: DashCamEngine, trip: Trip, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    var camIdx by remember(trip.id, trip.moment) { mutableIntStateOf(0) }
    var quad by remember(trip.id, trip.moment) { mutableStateOf(false) }
    var playing by remember(trip.id, trip.moment) { mutableStateOf(true) }
    var posMs by remember(trip.id, trip.moment) { mutableLongStateOf(0L) }
    var seekToken by remember(trip.id, trip.moment) { mutableIntStateOf(0) }
    var seekAbs by remember(trip.id, trip.moment) { mutableLongStateOf(trip.startMs) }
    var confirmDelete by remember(trip.id, trip.moment) { mutableStateOf(false) }
    val cams = trip.cams
    val cam = cams.getOrNull(camIdx) ?: cams.firstOrNull() ?: return
    val total = trip.durationMs.coerceAtLeast(1)

    fun seekTo(rel: Long) {
        val clamped = rel.coerceIn(0, total)
        seekAbs = trip.startMs + clamped
        posMs = clamped
        seekToken++
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            val labels = cams.map { it.label } + if (cams.size > 1) listOf("All") else emptyList()
            LineSegmented(labels, if (quad) cams.size else camIdx, { i -> if (i >= cams.size) quad = true else { quad = false; camIdx = i }; seekTo(posMs) }, Modifier.weight(1f), height = 48.dp, textSize = 16)
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(Radius4).background(Color.Black)) {
            if (quad) {
                Column(Modifier.fillMaxSize()) {
                    val rows = cams.chunked(2)
                    rows.forEachIndexed { ri, row ->
                        Row(Modifier.weight(1f).fillMaxWidth()) {
                            row.forEachIndexed { ci, c ->
                                Box(Modifier.weight(1f).fillMaxHeight().padding(1.dp)) {
                                    key(trip.id, trip.moment, c.folder) {
                                        VideoPane(trip.clipsFor(c), seekAbs, seekToken, playing, ri == 0 && ci == 0) { abs -> posMs = abs - trip.startMs }
                                    }
                                    Tag(c.label, Modifier.align(Alignment.TopStart))
                                }
                            }
                            if (row.size == 1) Box(Modifier.weight(1f))
                        }
                    }
                }
            } else {
                key(trip.id, trip.moment, cam.folder) {
                    VideoPane(trip.clipsFor(cam), seekAbs, seekToken, playing, true) { abs -> posMs = abs - trip.startMs }
                }
                Tag(cam.label, Modifier.align(Alignment.TopStart))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            DButton(if (playing) "Pause" else "Play", { playing = !playing }, minWidth = 100.dp, height = 48.dp)
            DButton("−15 s", { seekTo(posMs - 15_000) }, height = 48.dp)
            DButton("+15 s", { seekTo(posMs + 15_000) }, height = 48.dp)
            Scrubber(posMs.toFloat() / total, Modifier.weight(1f)) { f -> seekTo((f * total).toLong()) }
            T("${clockText(posMs)} / ${clockText(total)}", 16, color = C.InkSecondary)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!trip.moment) {
                DButton(if (trip.kept) "Remove keep" else "Keep this trip", { scope.launch { engine.setKept(trip, !trip.kept) } }, height = 48.dp)
            }
            DButton(
                if (confirmDelete) "Tap again to delete" else "Delete",
                {
                    if (trip.active) return@DButton
                    if (!confirmDelete) { confirmDelete = true; scope.launch { delay(4000); confirmDelete = false } }
                    else scope.launch { engine.delete(trip) }
                },
                style = if (confirmDelete) BtnStyle.Dark else BtnStyle.Lightest, height = 48.dp,
            )
            Box(Modifier.weight(1f))
            T("${bytesText(trip.sizeBytes)} · ${trip.clips.size} clips", 15, color = C.InkMuted, modifier = Modifier.align(Alignment.CenterVertically))
        }
    }
}

@Composable
private fun Tag(text: String, modifier: Modifier) {
    Box(modifier.padding(10.dp).clip(Radius4).background(Color(0x99000000)).padding(horizontal = 10.dp, vertical = 4.dp)) {
        T(text, 14, FontWeight.Medium, Color.White)
    }
}

@Composable
private fun Scrubber(fraction: Float, modifier: Modifier, onSeek: (Float) -> Unit) {
    val accent = LocalAccent.current
    // The gesture handlers live as long as the scrubber; read the latest onSeek (and so the latest trip length).
    val seek by rememberUpdatedState(onSeek)
    BoxWithConstraints(
        modifier.height(40.dp).pointerInput(Unit) { detectTapGestures { o -> seek(o.x / size.width) } }
            .pointerInput(Unit) { detectDragGestures { change, _ -> seek((change.position.x / size.width).coerceIn(0f, 1f)) } },
        contentAlignment = Alignment.CenterStart,
    ) {
        ThinBar(fraction, color = accent, height = 6.dp)
        Box(Modifier.padding(start = (maxWidth - 16.dp) * fraction.coerceIn(0f, 1f)).size(16.dp).clip(CircleShape).background(accent))
    }
}

private fun applyFitTransform(tv: TextureView, vw: Int, vh: Int) {
    val tw = tv.width.toFloat()
    val th = tv.height.toFloat()
    if (tw <= 0f || th <= 0f || vw <= 0 || vh <= 0) return
    val viewAspect = tw / th
    val vidAspect = vw.toFloat() / vh.toFloat()
    val sx: Float
    val sy: Float
    if (vidAspect > viewAspect) {
        sx = 1f
        sy = viewAspect / vidAspect
    } else {
        sx = vidAspect / viewAspect
        sy = 1f
    }
    val m = Matrix()
    m.setScale(sx, sy, tw / 2f, th / 2f)
    tv.setTransform(m)
}

/**
 * Plays one camera's clips back to back on a TextureView + MediaPlayer (avoiding SurfaceView Z-order glitches in
 * quad view). Resists background 4s scan refreshes — only reloads on explicit seeks or when advancing to the next clip.
 */
@Composable
private fun VideoPane(clips: List<Clip>, seekAbs: Long, seekToken: Int, playing: Boolean, report: Boolean, onPos: (Long) -> Unit) {
    val sorted = remember(clips) { clips.sortedBy { it.startMs } }
    val clipsNow by rememberUpdatedState(sorted)
    val playingNow by rememberUpdatedState(playing)
    val onPosNow by rememberUpdatedState(onPos)

    class Holder {
        var tv: TextureView? = null
        var surface: Surface? = null
        var mp: MediaPlayer? = null
        var prepared = false
        var loadedPath: String? = null
        var idx = -1
        var pendingOffset = 0L
        var videoW = 0
        var videoH = 0
        var disposed = false

        fun releasePlayer() {
            prepared = false
            loadedPath = null
            runCatching { mp?.setSurface(null) }
            runCatching { mp?.release() }
            mp = null
        }

        fun load(i: Int, offsetMs: Long) {
            if (disposed) return
            val list = clipsNow
            val c = list.getOrNull(i) ?: return
            val s = surface ?: return

            // Same clip already prepared: seek directly instead of tearing down MediaPlayer.
            if (loadedPath == c.file.path && prepared && mp != null) {
                idx = i
                runCatching {
                    mp?.seekTo(offsetMs.toInt().coerceAtLeast(0))
                    if (playingNow && mp?.isPlaying != true) mp?.start()
                }
                return
            }

            idx = i
            pendingOffset = offsetMs.coerceAtLeast(0L)
            loadedPath = c.file.path
            prepared = false
            val p = mp ?: MediaPlayer().also { mp = it }
            runCatching {
                p.reset()
                p.setSurface(s)
                p.setVolume(0f, 0f)
                p.isLooping = false
                p.setOnVideoSizeChangedListener { _, w, h ->
                    videoW = w; videoH = h
                    tv?.let { applyFitTransform(it, w, h) }
                }
                p.setOnPreparedListener { player ->
                    if (disposed) return@setOnPreparedListener
                    prepared = true
                    if (pendingOffset > 0) runCatching { player.seekTo(pendingOffset.toInt()) }
                    if (playingNow) runCatching { player.start() }
                }
                p.setOnCompletionListener {
                    if (disposed) return@setOnCompletionListener
                    val next = idx + 1
                    if (next < clipsNow.size) load(next, 0L)
                }
                p.setOnErrorListener { _, what, extra ->
                    Log.e("SharkDashCam", "playback error what=$what extra=$extra file=${c.file.name}")
                    if (!disposed) {
                        val next = idx + 1
                        if (next < clipsNow.size) load(next, 0L)
                    }
                    true
                }
                p.setDataSource(c.file.path)
                p.prepareAsync()
            }.onFailure {
                Log.e("SharkDashCam", "load failed for ${c.file.name}: ${it.message}")
            }
        }

        fun seekToWall(absMs: Long) {
            val list = clipsNow
            if (list.isEmpty()) return
            val i = list.indexOfLast { it.startMs <= absMs }.let { if (it < 0) 0 else it }
            val c = list[i]
            if (absMs > c.endMs && i + 1 < list.size) load(i + 1, 0L)
            else load(i, (absMs - c.startMs).coerceAtLeast(0L))
        }
    }

    val holder = remember { Holder() }
    var surfaceReady by remember { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        onDispose {
            holder.disposed = true
            holder.releasePlayer()
            runCatching { holder.surface?.release() }
            holder.surface = null
        }
    }

    // Load when the surface becomes available, on explicit seeks, or when the first clip appears (empty -> non-empty).
    val hasClips = sorted.isNotEmpty()
    LaunchedEffect(seekToken, surfaceReady, hasClips) {
        if (holder.surface != null && clipsNow.isNotEmpty()) {
            holder.seekToWall(seekAbs)
        }
    }
    LaunchedEffect(playing, surfaceReady) {
        val p = holder.mp ?: return@LaunchedEffect
        if (!holder.prepared) return@LaunchedEffect
        runCatching {
            if (playing && !p.isPlaying) p.start()
            else if (!playing && p.isPlaying) p.pause()
        }
    }
    LaunchedEffect(report, surfaceReady) {
        while (report) {
            val p = holder.mp
            val c = clipsNow.getOrNull(holder.idx)
            if (p != null && c != null && holder.prepared) {
                runCatching { if (p.isPlaying) onPosNow(c.startMs + p.currentPosition) }
            }
            delay(300)
        }
    }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { c ->
            TextureView(c).also { tv ->
                holder.tv = tv
                tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        runCatching { holder.surface?.release() }
                        holder.surface = Surface(st)
                        if (holder.videoW > 0 && holder.videoH > 0) applyFitTransform(tv, holder.videoW, holder.videoH)
                        surfaceReady++
                    }

                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                        if (holder.videoW > 0 && holder.videoH > 0) applyFitTransform(tv, holder.videoW, holder.videoH)
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        holder.releasePlayer()
                        runCatching { holder.surface?.release() }
                        holder.surface = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
    )
}

// ------------------------------------------------------------------ settings

@Composable
private fun SettingsTab(engine: DashCamEngine) {
    val ctx = LocalContext.current
    val s by engine.settings.collectAsState()
    val status by engine.status.collectAsState()
    val accent = LocalAccent.current
    var refreshKey by remember { mutableIntStateOf(0) }
    val locations = remember(refreshKey, s.storagePath) { engine.availableStorageLocations() }
    var customPath by remember(s.storagePath) { mutableStateOf(s.storagePath) }
    var pathNotice by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        // Save location card (shows current folder + internal presets + detected USB/SD + custom path)
        DCard(Modifier.fillMaxWidth(), spacing = 12.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Eyebrow("Save location")
                    T(
                        "Clips are saved inside loop/ and saved/ under this folder. Plug in a USB drive and tap Refresh drives to record directly to USB.",
                        15,
                        color = C.InkMuted,
                        maxLines = 2,
                    )
                }
                DButton("Refresh drives", { refreshKey++ }, height = 46.dp, textSize = 15)
                DButton("Reset default", {
                    val msg = engine.setStoragePath(DashCamEngine.DEFAULT_STORAGE_PATH)
                    customPath = DashCamEngine.DEFAULT_STORAGE_PATH
                    pathNotice = msg
                    android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                }, height = 46.dp, textSize = 15)
            }
            Row(
                Modifier.fillMaxWidth().clip(Radius4).background(C.SurfacePanel).border(1.dp, C.Line, Radius4).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                T("Current folder", 15, color = C.InkSecondary)
                T(s.storagePath, 17, FontWeight.SemiBold, C.Ink, modifier = Modifier.weight(1f), maxLines = 1)
                if (status.running) {
                    T("Changes apply on next recording", 14, FontWeight.Medium, C.Warn)
                }
            }
            T(
                "Changing the folder doesn't move or delete anything: earlier recordings stay where they are, and Trips and Saved show only the current folder. Switch back to see them.",
                14,
                color = C.InkMuted,
                maxLines = 2,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                locations.forEach { loc ->
                    val selected = s.storagePath.equals(loc.path, ignoreCase = false)
                    Column(
                        Modifier
                            .weight(1f)
                            .clip(Radius4)
                            .background(if (selected) accent.copy(alpha = 0.16f) else C.P.btnLightest)
                            .border(if (selected) 2.dp else 1.dp, if (selected) accent else C.Line, Radius4)
                            .clickable {
                                val msg = engine.setStoragePath(loc.path)
                                customPath = loc.path
                                pathNotice = msg
                                android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        T(loc.label, 16, FontWeight.SemiBold, if (selected) accent else C.Ink, maxLines = 1)
                        T(loc.path, 13, color = C.InkSecondary, maxLines = 1)
                        T(loc.detail, 13, color = C.InkMuted, maxLines = 1)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                T("Custom path", 15, color = C.InkSecondary, modifier = Modifier.width(110.dp))
                Box(
                    Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(Radius4)
                        .background(C.Field)
                        .border(1.dp, C.Line, Radius4)
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    BasicTextField(
                        value = customPath,
                        onValueChange = { customPath = it },
                        singleLine = true,
                        textStyle = TextStyle(color = C.Ink, fontSize = 16.sp, fontWeight = FontWeight.Medium),
                        cursorBrush = SolidColor(accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                DButton(
                    text = "Use folder",
                    onClick = {
                        val msg = engine.setStoragePath(customPath)
                        customPath = engine.shellRoot
                        pathNotice = msg
                        android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                    },
                    style = BtnStyle.Primary,
                    height = 48.dp,
                    minWidth = 140.dp,
                    textSize = 15,
                )
            }
            pathNotice?.let { T(it, 14, FontWeight.Medium, C.Ok, maxLines = 2) }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            DCard(Modifier.weight(1f)) {
                Eyebrow("When to record")
                LineSegmented(StartMode.entries.map { it.label }, s.startMode.ordinal, { i -> engine.update { it.copy(startMode = StartMode.entries[i]) } }, height = 52.dp)
                T(
                    when (s.startMode) {
                        StartMode.AUTO -> "Starts by itself when the car is in D or R, and stops two minutes after you park. You can still start and stop it from the top of this screen."
                        StartMode.ASK -> "Asks \"Record this drive?\" once when you shift into D or R. Say yes and it records like Automatic; not now and it won't ask again until you've been in Park."
                        StartMode.MANUAL -> "Only records when you press Start recording."
                    }, 16, color = C.InkMuted, maxLines = 3,
                )
                Hairline()
                T("Dash cam records while driving only: it always stops when the car is switched off.", 16, color = C.InkMuted, maxLines = 2)
            }
            DCard(Modifier.weight(1f)) {
                Eyebrow("Loop storage")
                LineSegmented(listOf(10, 25, 50).map { "$it GB" }, listOf(10, 25, 50).indexOf(s.storageGb).takeIf { it >= 0 }, { i -> engine.update { it.copy(storageGb = listOf(10, 25, 50)[i]) } }, height = 52.dp)
                T(
                    "${s.storageGb} GB holds about ${"%.0f".format(DashCamEngine.loopHours(s.storageGb, s.cams.size, s.quality))} hours of driving with ${s.cams.size} camera${if (s.cams.size == 1) "" else "s"} at ${s.quality.label} quality. " +
                        "When the loop is full the oldest clips are replaced. Kept trips and saved clips don't count and are never replaced.", 16, color = C.InkMuted, maxLines = 4,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            DCard(Modifier.weight(1f)) {
                Eyebrow("Cameras")
                Cam.entries.forEach { cam ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        T(cam.label, 19, modifier = Modifier.weight(1f))
                        PillSwitch(cam in s.cams, { on ->
                            engine.update { cur ->
                                val next = if (on) cur.cams + cam else cur.cams - cam
                                if (next.isEmpty()) cur else cur.copy(cams = next)
                            }
                        })
                    }
                    Hairline()
                }
                T("Front and rear are on by default. Changes apply the next time recording starts.", 15, color = C.InkMuted, maxLines = 2)
            }
            DCard(Modifier.weight(1f)) {
                Eyebrow("Picture quality")
                LineSegmented(Quality.entries.map { it.label }, s.quality.ordinal, { i -> engine.update { it.copy(quality = Quality.entries[i]) } }, height = 52.dp)
                T(s.quality.note, 16, color = C.InkMuted, maxLines = 2)
                Hairline()
                Eyebrow("Privacy")
                T("Only the four outside cameras are used, never the cabin. No sound is recorded. Footage stays in ${s.storagePath}.", 16, color = C.InkMuted, maxLines = 3)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            DCard(Modifier.weight(1f)) {
                Eyebrow("Save an event")
                val opts = listOf(1, 3, 5, 10, 15)
                LineSegmented(opts.map { "$it min" }, opts.indexOf(s.saveMinutes).takeIf { it >= 0 }, { i -> engine.update { it.copy(saveMinutes = opts[i]) } }, height = 52.dp)
                T("The Save button keeps this much footage from before you pressed it, from every camera, and files it under Saved. Saved events are never replaced.", 16, color = C.InkMuted, maxLines = 3)
            }
            DCard(Modifier.weight(1f)) {
                Eyebrow("Before turning on Automatic")
                T("Automatic and Ask me start the cameras when you shift into D or R. Check once in Park first: start recording, open the 360° view, shift to R briefly and make sure BYD's own camera view stays live. Then switch to Automatic or Ask me.", 16, color = C.InkMuted, maxLines = 5)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            DCard(Modifier.weight(1f)) {
                Eyebrow("Photos and picture")
                LineSegmented(listOf("Flat", "Fisheye"), if (s.flatPhotos) 0 else 1, { i -> engine.update { it.copy(flatPhotos = i == 0) } }, height = 52.dp)
                T("Photo style: Flat corrects the lens curve, Fisheye keeps the full wide angle.", 16, color = C.InkMuted, maxLines = 2)
                Hairline()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        T("Straighten the Live picture", 19)
                        T("Turn off to see the full lens view. Recordings are never cropped.", 15, color = C.InkMuted, maxLines = 2)
                    }
                    PillSwitch(s.flatLive, { on -> engine.update { it.copy(flatLive = on) } })
                }
                Hairline()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        T("Include GPS location in photos", 19)
                        T("Saved inside each photo. Anyone you share a photo with can see where it was taken.", 15, color = C.InkMuted, maxLines = 2)
                    }
                    PillSwitch(s.photoGps, { on -> engine.update { it.copy(photoGps = on) } })
                }
                Hairline()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        T("Show icon in the top bar", 19)
                        T("A small SharkOS-CE icon beside Bluetooth, with a red dot while recording. Tap it to open the app.", 15, color = C.InkMuted, maxLines = 2)
                    }
                    PillSwitch(s.topBarIcon, { on -> engine.update { it.copy(topBarIcon = on) } })
                }
            }
            DCard(Modifier.weight(1f)) {
                Eyebrow("Clear space")
                var sizeKey by remember { mutableIntStateOf(0) }
                // null while the (slow, on a full loop) folder scan is still running.
                val rec by produceState<Pair<Int, Long>?>(null, sizeKey) { value = null; value = engine.deletableRecordings() }
                val pho by produceState<Pair<Int, Long>?>(null, sizeKey) { value = null; value = withContext(Dispatchers.IO) { engine.photosSize() } }
                val r = rec
                ConfirmDeleteRow(
                    "Delete recordings",
                    when {
                        r == null -> "Checking…"
                        r.first == 0 -> "Nothing to delete"
                        else -> "${r.first} trip${if (r.first == 1) "" else "s"} · ${bytesText(r.second)}. Kept trips and Saved stay."
                    },
                    r != null && r.first > 0,
                ) { engine.deleteRecordings(); sizeKey++ }
                Hairline()
                val p = pho
                ConfirmDeleteRow(
                    "Delete photos",
                    when {
                        p == null -> "Checking…"
                        p.first == 0 -> "Nothing to delete"
                        else -> "${p.first} photo${if (p.first == 1) "" else "s"} · ${bytesText(p.second)}"
                    },
                    p != null && p.first > 0,
                ) { withContext(Dispatchers.IO) { engine.deleteAllPhotos() }; sizeKey++ }
            }
        }
    }
}

/** A row with a Delete button that needs a second tap (and resets itself after 4 s). */
@Composable
private fun ConfirmDeleteRow(title: String, detail: String, enabled: Boolean, onDelete: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(confirm) { if (confirm) { delay(4000); confirm = false } }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f)) {
            T(title, 19)
            T(detail, 15, color = C.InkMuted, maxLines = 2)
        }
        DButton(if (confirm) "Tap again" else "Delete", {
            if (!enabled) return@DButton
            if (confirm) { confirm = false; scope.launch { onDelete() } } else confirm = true
        }, height = 48.dp, minWidth = 150.dp)
    }
}

/**
 * "Record this drive?" for start mode Ask me. Shown over whatever screen is open once you shift into D or R. Doing
 * nothing for 30 seconds counts as Not now.
 */
@Composable
fun DashCamAskDialog() {
    val engine = LocalContext.current.container.dashcam
    val ask by engine.askPrompt.collectAsState()
    if (!ask) return
    LaunchedEffect(Unit) { delay(30_000); engine.answerAsk(false) }
    androidx.compose.ui.window.Dialog(onDismissRequest = { engine.answerAsk(false) }) {
        DCard(Modifier.width(640.dp), spacing = 16.dp) {
            T("Record this drive?", 28, FontWeight.SemiBold)
            T("The dash cam will record the front and rear cameras until you park.", 18, color = C.InkSecondary, maxLines = 2)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                DButton("Record", { engine.answerAsk(true) }, style = BtnStyle.Primary, height = 56.dp, modifier = Modifier.weight(1f))
                DButton("Not now", { engine.answerAsk(false) }, height = 56.dp, modifier = Modifier.weight(1f))
            }
        }
    }
}
