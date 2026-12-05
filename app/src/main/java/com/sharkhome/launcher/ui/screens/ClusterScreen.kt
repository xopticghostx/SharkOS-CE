package com.sharkhome.launcher.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.sharkhome.launcher.car.ClusterSlot
import com.sharkhome.launcher.car.ClusterView
import com.sharkhome.launcher.car.ClusterWidget
import com.sharkhome.launcher.car.TestLabBridge
import com.sharkhome.launcher.ui.C
import com.sharkhome.launcher.ui.components.BtnStyle
import com.sharkhome.launcher.ui.components.ChevronButton
import com.sharkhome.launcher.ui.components.DButton
import com.sharkhome.launcher.ui.components.DCard
import com.sharkhome.launcher.ui.components.Eyebrow
import com.sharkhome.launcher.ui.components.Ic
import com.sharkhome.launcher.ui.components.LineSegmented
import com.sharkhome.launcher.ui.components.PillSwitch
import com.sharkhome.launcher.ui.components.Radius4
import com.sharkhome.launcher.ui.components.T
import com.sharkhome.launcher.container
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.launch

/** What each cluster widget shows, for the editor. */
private fun ClusterWidget.blurb(): String = when (this) {
    ClusterWidget.SPEED -> "Speed in km/h and the gear"
    ClusterWidget.POWER -> "Drive power in kW, green while regenerating"
    ClusterWidget.BATTERY -> "Battery %, electric, fuel and total range"
    ClusterWidget.TYRES -> "Pressure and temperature at each wheel"
    ClusterWidget.TILT -> "Pitch and roll horizon for off-road"
    ClusterWidget.TRIP -> "Trip distance and time, odometer, outside"
    ClusterWidget.HEALTH -> "12 V battery voltage and engine oil life"
    ClusterWidget.CLOCK -> "Time and date"
    ClusterWidget.MEDIA -> "Song, artist and progress"
    ClusterWidget.CAMERA -> "Live front or rear camera (follows the gear by default)"
    ClusterWidget.HOME_ASSISTANT -> "Up to 4 Home Assistant entities, read only"
    ClusterWidget.SPACE -> "Leaves this part of the cluster empty"
}

private val SIZES = listOf("Small", "Medium", "Large", "Extra large")
private val STYLES = listOf("Clear", "Glass", "Cards")
private val STYLE_NOTES = listOf(
    "No cards: values float on the background, like BYD's own widgets.",
    "A faint see-through card behind each widget.",
    "Solid cards on the app's dark background.",
)

/** Ready-made layouts (6 columns each). */
private val PRESETS: List<Pair<String, List<ClusterSlot>>> = listOf(
    "Everyday" to TestLabBridge.DEFAULT_LAYOUT,
    "Off-road" to listOf(ClusterSlot(ClusterWidget.TILT, 2), ClusterSlot(ClusterWidget.CAMERA, 2), ClusterSlot(ClusterWidget.TYRES, 2)),
    "Camera" to listOf(ClusterSlot(ClusterWidget.SPEED, 1), ClusterSlot(ClusterWidget.CAMERA, 4), ClusterSlot(ClusterWidget.BATTERY, 1)),
    "Music" to listOf(ClusterSlot(ClusterWidget.CLOCK, 1), ClusterSlot(ClusterWidget.MEDIA, 3), ClusterSlot(ClusterWidget.BATTERY, 2)),
)

/**
 * The Cluster tab: widgets on the instrument cluster (the second screen, 1920 x 720, not a touch screen). The preview
 * at the top is exactly what the cluster draws; tap a widget in it to change, resize or move it. The visible area is
 * fixed (ClusterMargins.DEFAULT); the old Advanced tab (calibration, BYD map buttons that did nothing) was removed in 0.6.840.
 */
@Composable
fun ClusterScreen(@Suppress("UNUSED_PARAMETER") initialTab: Int = 0) {
    val ctx = LocalContext.current
    val enabled by TestLabBridge.enabled.collectAsState()
    val presenting by TestLabBridge.presenting.collectAsState()
    val status by TestLabBridge.status.collectAsState()
    val mapState by TestLabBridge.mapState.collectAsState()
    Column(Modifier.fillMaxSize().padding(end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            T("Cluster", 32, FontWeight.Medium, lineHeight = 38, modifier = Modifier.weight(1f))
            // Show on cluster: one switch, with what's happening under it.
            Row(
                Modifier.width(480.dp).height(56.dp).clip(Radius4).background(C.P.btnLightest)
                    .clickable { TestLabBridge.setEnabled(ctx, !enabled) }.padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    T("Show on cluster", 16, FontWeight.SemiBold)
                    // BYD's map must hold the cluster for the window to show (mapState is null when logs can't be read).
                    val mapOff = presenting && mapState != null && mapState != "OPEN_NAVI_FULL"
                    T(when {
                        !enabled -> "Off: BYD's own screen"
                        mapOff -> "BYD map is off: open BYD navigation"
                        presenting -> "Showing now"
                        else -> status ?: "Starting…"
                    }, 13, color = if (mapOff || (enabled && !presenting && status != null)) C.Warn else C.InkMuted, maxLines = 1)
                }
                PillSwitch(enabled, { TestLabBridge.setEnabled(ctx, it) })
            }
        }
        ClusterWidgets(Modifier.weight(1f).fillMaxWidth())
    }
}

@Composable
private fun ClusterWidgets(modifier: Modifier) {
    val ctx = LocalContext.current
    val accent = com.sharkhome.launcher.ui.LocalAccent.current
    val layout by TestLabBridge.layout.collectAsState()
    val frame by TestLabBridge.frame.collectAsState()
    val style by TestLabBridge.style.collectAsState()
    val band by TestLabBridge.band.collectAsState()
    val camSource by TestLabBridge.cameraSource.collectAsState()
    val background by TestLabBridge.background.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // The head unit has no Android file picker (and BYD's Photos only lists its own sources), so the app has its own.
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val pickPhoto = object { fun launch(@Suppress("UNUSED_PARAMETER") types: Array<String>) { showPicker = true } }
    val enabled by TestLabBridge.enabled.collectAsState()
    var sel by rememberSaveable { mutableStateOf(0) }
    // The layout before the last Remove or quick layout, for Undo (shown for a few seconds).
    var undo by androidx.compose.runtime.remember { mutableStateOf<List<ClusterSlot>?>(null) }
    androidx.compose.runtime.LaunchedEffect(undo) { if (undo != null) { kotlinx.coroutines.delay(8000); undo = null } }
    val used = layout.sumOf { it.size }
    val free = TestLabBridge.UNITS - used
    fun toast(s: String) = android.widget.Toast.makeText(ctx, s, android.widget.Toast.LENGTH_SHORT).show()
    fun save(list: List<ClusterSlot>) = TestLabBridge.setLayout(ctx, list)
    fun saveUndoable(list: List<ClusterSlot>): Boolean { val before = layout; return save(list).also { if (it) undo = before } }
    fun add(atStart: Boolean) {
        if (free <= 0) { toast("Full: make a widget smaller or remove one first"); return }
        val taken = layout.map { it.widget }
        val next = ClusterWidget.entries.firstOrNull { it != ClusterWidget.SPACE && it !in taken } ?: ClusterWidget.SPACE
        val slot = ClusterSlot(next, minOf(2, free))
        if (save(if (atStart) listOf(slot) + layout else layout + slot)) sel = if (atStart) 0 else layout.size
    }

    Box(modifier) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        DCard(Modifier.fillMaxWidth(), padding = 20.dp, spacing = 12.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Column(Modifier.weight(1f)) {
                    T("Preview", 22, FontWeight.SemiBold)
                    T(if (enabled) "Live: exactly what the cluster shows. Tap a widget to change it."
                      else "The cluster is off (showing BYD's screen); this is what it will show. Tap a widget to change it.", 14, color = C.InkMuted)
                }
                if (undo != null) DButton("Undo", { undo?.let { save(it); sel = 0 }; undo = null }, height = 48.dp, textSize = 15)
                // Columns used, as a fill bar.
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (i in 0 until TestLabBridge.UNITS) Box(Modifier.size(26.dp, 8.dp).clip(Radius4).background(if (i < used) accent else C.ControlOff))
                    }
                    T(if (free <= 0) "Full: shrink or remove a widget" else "$used of ${TestLabBridge.UNITS} columns used", 13,
                        color = if (free <= 0) C.InkSecondary else C.InkMuted)
                }
                DButton("Add widget", { add(false) }, style = if (free > 0) BtnStyle.Primary else BtnStyle.Lightest, height = 48.dp, textSize = 15)
            }
            ClusterPreview(layout, frame, sel, { sel = it }, ::add)
        }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            DCard(Modifier.weight(1.6f).fillMaxHeight(), padding = 20.dp, spacing = 12.dp) {
                val slot = layout.getOrNull(sel)
                if (slot == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        T("Tap a widget above to edit it, or tap Add widget.", 17, color = C.InkMuted)
                    }
                } else SlotEditor(layout, sel, slot, ::save, ::saveUndoable, ::toast) { sel = it }
            }
            DCard(Modifier.weight(1f).fillMaxHeight(), padding = 20.dp, spacing = 10.dp) {
                if (layout.getOrNull(sel)?.widget == ClusterWidget.HOME_ASSISTANT) HaClusterPicker()
                else Column(
                    Modifier.fillMaxSize().verticalScroll(androidx.compose.foundation.rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Scrolls: at larger font sizes the Camera widget row would be cut off at the bottom.
                    Eyebrow("Replace layout with")
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for ((name, l) in PRESETS) {
                            val on = layout == l
                            Column(
                                Modifier.weight(1f).heightIn(min = 60.dp).clip(Radius4).background(if (on) accent else C.P.btnLightest)
                                    .clickable { if (!on && saveUndoable(l)) sel = 0 }.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.Center,
                            ) {
                                T(name, 15, FontWeight.Medium, if (on) C.OnAccent else C.P.btnInk)
                                T(l.filter { it.widget != ClusterWidget.SPACE }.joinToString(" · ") { it.widget.label }, 11,
                                    color = if (on) C.OnAccent else C.InkMuted)
                            }
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Eyebrow("Look")
                            LineSegmented(STYLES, style, { TestLabBridge.setStyle(ctx, it) }, Modifier.fillMaxWidth(), height = 48.dp, textSize = 15)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Eyebrow("Position")
                            LineSegmented(listOf("Fill", "Top", "Middle", "Bottom"), band, { TestLabBridge.setBand(ctx, it) }, Modifier.fillMaxWidth(), height = 48.dp, textSize = 14)
                        }
                    }
                    val keepFull by TestLabBridge.keepFullMap.collectAsState()
                    Row(Modifier.fillMaxWidth().clip(Radius4).background(C.P.btnLightest).clickable { TestLabBridge.setKeepFullMap(ctx, !keepFull) }
                        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            T("Turn on BYD's full map", 15, FontWeight.SemiBold)
                            T("The widgets only show while BYD's map is on Full. Sets it at start and when the cluster comes back.",
                                13, color = C.InkMuted, maxLines = 2)
                        }
                        PillSwitch(keepFull, { TestLabBridge.setKeepFullMap(ctx, it) })
                    }
                    Eyebrow("Background", Modifier.padding(top = 2.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        // Shown order BYD, Black, Day, Night, Photo; stored values 4, 0, 1, 2, 3.
                        LineSegmented(listOf("BYD", "Black", "Day", "Night", "Photo"), if (background == 4) 0 else background + 1, { i ->
                            val mode = if (i == 0) 4 else i - 1
                            // Photo with none saved yet opens the picker straight away.
                            if (mode == 3 && !com.sharkhome.launcher.car.ClusterScene.photoFile(ctx).exists()) pickPhoto.launch(arrayOf("image/*"))
                            else TestLabBridge.setBackground(ctx, mode)
                        }, Modifier.weight(1f), height = 48.dp, textSize = 15)
                        DButton("Choose photo", { pickPhoto.launch(arrayOf("image/*")) }, height = 48.dp, textSize = 15)
                    }
                    if (!layout.any { it.widget == ClusterWidget.CAMERA })
                        T(if (background == 4) "BYD: no picture is sent, so the cluster's own background shows behind the widgets (needs BYD's full-screen map on)."
                        else STYLE_NOTES[style] + (if (background in 1..3) " Text turns dark on a light picture." else ""), 14, color = C.InkMuted, maxLines = 2)
                    if (layout.any { it.widget == ClusterWidget.CAMERA }) {
                        Eyebrow("Camera widget", Modifier.padding(top = 2.dp))
                        LineSegmented(listOf("Follow gear", "Front", "Rear"), camSource, { TestLabBridge.setCameraSource(ctx, it) }, Modifier.fillMaxWidth(), height = 48.dp, textSize = 15)
                    }
                }
            }
        }
    }
    if (showPicker) PicturePicker(onPick = { file ->
        showPicker = false
        scope.launch {
            if (!TestLabBridge.setPhoto(ctx, android.net.Uri.fromFile(file))) android.widget.Toast.makeText(ctx, "Couldn't read that picture", android.widget.Toast.LENGTH_SHORT).show()
        }
    }, onClose = { showPicker = false })
    }
}

/** Pictures on the head unit and any USB stick (jpg, png, webp), newest first. */
private fun findPictures(): List<java.io.File> {
    val roots = mutableListOf<java.io.File>()
    val ext = android.os.Environment.getExternalStorageDirectory()
    listOf("DCIM", "Pictures", "Download", "Wallpapers").forEach { roots += java.io.File(ext, it) }
    java.io.File("/storage").listFiles()?.filter { it.name != "emulated" && it.name != "self" }?.let { roots += it }
    val out = mutableListOf<java.io.File>()
    fun walk(d: java.io.File, depth: Int) {
        if (out.size >= 300 || depth > 4) return
        d.listFiles()?.forEach { f ->
            if (f.isDirectory) { if (!f.name.startsWith(".") && f.name != "Android") walk(f, depth + 1) }
            else if (f.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp") && f.length() > 20_000) out += f
        }
    }
    roots.forEach { walk(it, 0) }
    return out.sortedByDescending { it.lastModified() }
}

/** Full-page panel listing pictures to use as the cluster background. */
@Composable
private fun PicturePicker(onPick: (java.io.File) -> Unit, onClose: () -> Unit) {
    val pics by androidx.compose.runtime.produceState<List<java.io.File>?>(null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { findPictures() }.getOrDefault(emptyList()) }
    }
    Box(Modifier.fillMaxSize().background(C.Surface.copy(alpha = 0.85f)).clickable(
        interactionSource = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null, onClick = onClose,
    )) {
        DCard(Modifier.fillMaxSize().padding(40.dp), padding = 24.dp, spacing = 16.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    T("Choose a background picture", 24, FontWeight.SemiBold)
                    T("From the head unit (DCIM, Pictures, Download) and USB sticks. It's cropped to fill the cluster.", 15, color = C.InkMuted)
                }
                DButton("Close", onClose, height = 52.dp, textSize = 16)
            }
            val list = pics
            when {
                list == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { T("Looking for pictures…", 18, color = C.InkMuted) }
                list.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    T("No pictures found. Plug in a USB stick with pictures, or copy some into Pictures on the head unit.", 18, color = C.InkMuted, maxLines = 2)
                }
                else -> androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                    androidx.compose.foundation.lazy.grid.GridCells.Fixed(4), Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(list.size, key = { list[it].path }) { i ->
                        val f = list[i]
                        val thumb by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, f) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching {
                                    val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                    android.graphics.BitmapFactory.decodeFile(f.path, o)
                                    var sample = 1
                                    while (o.outWidth / (sample * 2) >= 400) sample *= 2
                                    android.graphics.BitmapFactory.decodeFile(f.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
                                        ?.asImageBitmap()
                                }.getOrNull()
                            }
                        }
                        Column(Modifier.clip(Radius4).background(C.P.btnLightest).clickable { onPick(f) }) {
                            Box(Modifier.fillMaxWidth().height(150.dp).background(C.SurfacePanel)) {
                                thumb?.let { androidx.compose.foundation.Image(it, f.name, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop) }
                            }
                            T(f.name, 13, color = C.InkSecondary, modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp))
                        }
                    }
                }
            }
        }
    }
}

/** The live preview: the same view the cluster uses, cropped to the visible area, with the cameras under it and tap targets over it. */
@Composable
private fun ClusterPreview(layout: List<ClusterSlot>, frame: com.sharkhome.launcher.car.ClusterFrame, sel: Int, onSelect: (Int) -> Unit, onAdd: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    val engine = ctx.container.dashcam
    val status by engine.status.collectAsState()
    val sa = ClusterView.safeArea(frame.margins)
    val rects = ClusterView.slotRects(layout, frame.margins, frame.band)
    val free = ClusterView.freeRects(layout, frame.margins, frame.band)
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val boxW = minOf(maxWidth, 390.dp * (sa.width() / sa.height()))
        val s = boxW / sa.width()
        Box(Modifier.size(boxW, s * sa.height()).clip(Radius4).border(1.dp, C.Line, Radius4)) {
            rects.forEachIndexed { i, r ->
                if (layout[i].widget == ClusterWidget.CAMERA) LivePreview(engine, frame.camera, status.running,
                    Modifier.offset(s * (r.left - sa.left), s * (r.top - sa.top)).size(s * r.width(), s * r.height()), fill = true, idleText = "Starting camera…")
            }
            AndroidView(factory = { ClusterView(it).apply { preview = true } }, update = { it.frame = frame; it.selectedSlot = sel }, modifier = Modifier.fillMaxSize())
            rects.forEachIndexed { i, r ->
                Box(Modifier.offset(s * (r.left - sa.left), s * (r.top - sa.top)).size(s * r.width(), s * r.height()).clickable { onSelect(i) })
            }
            for ((r, atStart) in free) {
                Box(Modifier.offset(s * (r.left - sa.left), s * (r.top - sa.top)).size(s * r.width(), s * r.height()).clickable { onAdd(atStart) })
            }
        }
    }
}

/** Change the selected widget: its place, its size, what it shows. */
@Composable
private fun ColumnScope.SlotEditor(
    layout: List<ClusterSlot>, sel: Int, slot: ClusterSlot, save: (List<ClusterSlot>) -> Boolean, saveUndoable: (List<ClusterSlot>) -> Boolean,
    toast: (String) -> Unit, onSelect: (Int) -> Unit,
) {
    val used = layout.sumOf { it.size }
    fun move(d: Int) {
        val to = sel + d
        if (to !in layout.indices) return
        val l = layout.toMutableList(); l[sel] = layout[to]; l[to] = slot
        if (save(l)) onSelect(to)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f)) {
            T(slot.widget.label, 24, FontWeight.Medium)
            T(slot.widget.blurb(), 14, color = C.InkMuted)
        }
        T("Move", 15, color = C.InkSecondary)
        ChevronButton(Ic.ChevronLeft, "Move left", { move(-1) }, size = 56.dp, iconSize = 24.dp)
        ChevronButton(Ic.ChevronRight, "Move right", { move(1) }, size = 56.dp, iconSize = 24.dp)
        Box(Modifier.width(12.dp))
        DButton("Remove", {
            if (layout.size <= 1) toast("The cluster needs at least one widget")
            else if (saveUndoable(layout.filterIndexed { i, _ -> i != sel })) onSelect((sel - 1).coerceAtLeast(0))
        }, height = 56.dp, textSize = 15)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        T("Size", 15, color = C.InkSecondary, modifier = Modifier.width(120.dp))
        SIZES.forEachIndexed { n, name ->
            val size = n + 1
            val fits = used - slot.size + size <= TestLabBridge.UNITS
            DButton("$name · $size col", {
                if (!fits) toast("Not enough room: make another widget smaller or remove one")
                else if (size != slot.size) save(layout.toMutableList().also { it[sel] = slot.copy(size = size) })
            }, Modifier.weight(1f).alpha(if (fits) 1f else 0.4f), height = 56.dp, textSize = 14, selected = size == slot.size)
        }
    }
    // Every widget; one already on the cluster swaps places with this one.
    val rows = ClusterWidget.entries.chunked(4)   // 4 a row so "· in use" labels fit at larger font sizes
    rows.forEachIndexed { ri, chunk ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            T(if (ri == 0) "Change to" else "", 15, color = C.InkSecondary, modifier = Modifier.width(120.dp))
            for (w in chunk) {
                val inUse = w != ClusterWidget.SPACE && w != slot.widget && layout.any { it.widget == w }
                DButton(if (inUse) "${w.label} · in use" else w.label, {
                    if (w == slot.widget) return@DButton
                    val l = layout.toMutableList()
                    val other = layout.indexOfFirst { it.widget == w }
                    if (inUse && other >= 0) l[other] = layout[other].copy(widget = slot.widget)
                    l[sel] = slot.copy(widget = w)
                    save(l)
                }, Modifier.weight(1f), height = 56.dp, textSize = 14, selected = w == slot.widget)
            }
        }
    }
}

/**
 * Which Home Assistant entities the cluster's Home Assistant widget shows (up to [TestLabBridge.MAX_HA]). With none
 * picked it shows the Home screen widget's entities.
 */
@Composable
private fun ColumnScope.HaClusterPicker() {
    val ctx = LocalContext.current
    val c = ctx.container
    val all by c.homeAssistant.entities.collectAsState()
    val status by c.homeAssistant.status.collectAsState()
    val picked by TestLabBridge.haEntities.collectAsState()
    var search by rememberSaveable { mutableStateOf("") }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T("Home Assistant on the cluster", 18, FontWeight.SemiBold)
            T(if (picked.isEmpty()) "None picked: showing your Home widget's entities. Tap up to ${TestLabBridge.MAX_HA}."
              else "${picked.size} of ${TestLabBridge.MAX_HA} picked, shown top to bottom in this order.", 14, color = C.InkMuted, maxLines = 2)
        }
        if (picked.isNotEmpty()) com.sharkhome.launcher.ui.components.DButton("Clear", { TestLabBridge.setHaEntities(ctx, emptyList()) }, height = 44.dp, textSize = 14)
    }
    HaTextField(search, { search = it }, "Filter by name or entity_id…")
    val q = search.trim().lowercase()
    val list = androidx.compose.runtime.remember(all, q, picked) {
        all.values.filter { e -> q.isEmpty() || e.name.lowercase().contains(q) || e.entityId.lowercase().contains(q) }
            .sortedWith(compareBy<com.sharkhome.launcher.homeassistant.HaEntity> { it.entityId !in picked }
                .thenBy { picked.indexOf(it.entityId) }.thenBy { it.name.lowercase() })
    }
    if (list.isEmpty()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            T(if (!status.configured) "Set up Home Assistant in Settings › Home Assistant first."
              else if (all.isEmpty()) status.error ?: "Waiting for entities…" else "No entities match your filter.", 16, color = C.InkMuted, maxLines = 2)
        }
    } else {
        androidx.compose.foundation.lazy.LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list.size, key = { list[it].entityId }) { i ->
                val e = list[i]
                val on = e.entityId in picked
                HaEntityPickRow(entity = e, selected = on, modifier = Modifier.fillMaxWidth(), onToggle = {
                    if (on) TestLabBridge.setHaEntities(ctx, picked - e.entityId)
                    else if (picked.size < TestLabBridge.MAX_HA) TestLabBridge.setHaEntities(ctx, picked + e.entityId)
                    else android.widget.Toast.makeText(ctx, "Up to ${TestLabBridge.MAX_HA} entities fit on the cluster", android.widget.Toast.LENGTH_SHORT).show()
                })
            }
        }
    }
}
