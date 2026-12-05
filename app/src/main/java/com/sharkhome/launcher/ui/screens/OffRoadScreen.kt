package com.sharkhome.launcher.ui.screens

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DownhillSkiing
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import kotlinx.coroutines.launch
import com.sharkhome.launcher.dashcam.Cam
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.drawText
import com.sharkhome.launcher.car.ClusterMargins
import com.sharkhome.launcher.car.ClusterWidget
import com.sharkhome.launcher.car.TestLabBridge
import com.sharkhome.launcher.car.VehicleRepository
import com.sharkhome.launcher.container
import com.sharkhome.launcher.ui.C
import com.sharkhome.launcher.ui.LocalAccent
import com.sharkhome.launcher.ui.components.BtnStyle
import com.sharkhome.launcher.ui.components.Car
import com.sharkhome.launcher.ui.components.CarImage
import com.sharkhome.launcher.ui.components.CarView
import com.sharkhome.launcher.ui.components.ChevronButton
import com.sharkhome.launcher.ui.components.DButton
import com.sharkhome.launcher.ui.components.DCard
import com.sharkhome.launcher.ui.components.Eyebrow
import com.sharkhome.launcher.ui.components.Hairline
import com.sharkhome.launcher.ui.components.Ic
import com.sharkhome.launcher.ui.components.LabelValue
import com.sharkhome.launcher.ui.components.LineSegmented
import com.sharkhome.launcher.ui.components.LineToggles
import com.sharkhome.launcher.ui.components.PillSwitch
import com.sharkhome.launcher.ui.components.Radius4
import com.sharkhome.launcher.ui.components.SmallButton
import com.sharkhome.launcher.ui.components.T
import com.sharkhome.launcher.ui.components.ThinBar
import com.sharkhome.launcher.ui.components.ToggleTile
import com.sharkhome.launcher.ui.components.fmt
import com.sharkhome.launcher.ui.components.prefsTick
import com.sharkhome.launcher.ui.components.rememberCar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * The Drive page: Trail mode (a 4WD cockpit: attitude, trail mode, traction, tyres, position), Towing and Gauges.
 * Controls only send what has been confirmed on the car; everything else is read-only or says why it is disabled.
 */
@Composable
fun OffRoadScreen(initialTab: Int = 0) {
    var modeTab by rememberSaveable(initialTab) { mutableStateOf(initialTab.coerceIn(0, 2)) } // 0 = Terrain, 1 = Towing, 2 = Gauges (Cluster is its own tab now)
    val ctx = LocalContext.current
    val car = com.sharkhome.launcher.ui.components.rememberCar()
    prefsTick()

    Column(Modifier.fillMaxSize().padding(end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            val title = when (modeTab) {
                0 -> "Drive"
                1 -> "Towing"
                else -> "Gauges"
            }
            T(title, 32, FontWeight.Medium, lineHeight = 38, modifier = Modifier.weight(1f))
            // Trail mode shows 4WD mode, drive mode and the trail systems in its live card instead.
            if (modeTab != 0) {
                // Read-only chassis status in the header (these are the car's own systems).
                StatusBadge("Stability", if (car.label("chassis.stability") == "off") "OFF" else "ON", ok = car.label("chassis.stability") != "off", bad = car.label("chassis.stability") == "off")
                StatusBadge("Auto Hold", (car.label("chassis.autoHold") ?: "off").uppercase(), ok = car.on("chassis.autoHold"))
                StatusBadge("Trailer", if (car.on("trailer.mode")) "ON" else "OFF", ok = car.on("trailer.mode"))
            }
            DButton("360° Camera", {
                val intent = ctx.packageManager.getLaunchIntentForPackage("com.byd.avm")
                if (intent == null) Toast.makeText(ctx, "360° Camera isn't available on this unit", Toast.LENGTH_SHORT).show()
                else runCatching { ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure { Toast.makeText(ctx, "Couldn't open 360° Camera", Toast.LENGTH_SHORT).show() }
            }, style = BtnStyle.Primary, height = 48.dp, textSize = 15, minWidth = 148.dp)
            LineSegmented(
                options = listOf("Trail mode", "Towing", "Gauges"),
                selected = modeTab,
                onSelect = { modeTab = it },
                modifier = Modifier.width(420.dp),
                height = 52.dp,
            )
        }

        when (modeTab) {
            0 -> TrailBody(car)
            1 -> TowBody(car)
            else -> Box(Modifier.weight(1f).fillMaxWidth()) { GaugesScreen() }
        }
    }
}

@Composable
private fun StatusBadge(label: String, state: String, ok: Boolean, bad: Boolean = false) {
    Row(
        Modifier.clip(Radius4).background(C.SurfaceCard).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(if (bad) C.Alert else if (ok) C.Ok else C.InkMuted))
        T("$label · $state", 15, FontWeight.Medium, color = if (bad) C.Alert else if (ok) C.Ink else C.InkSecondary)
    }
}

/** What the car did with the last change: confirmed, or sent but not taken (so the driver is never left guessing). */
@Composable
private fun WriteStatus(modifier: Modifier = Modifier, reserve: Boolean = true) {
    val last by LocalContext.current.container.vehicle.lastWrite.collectAsState()
    // Reserve the two lines, so the layout doesn't jump when the first message appears (unless the card can absorb it).
    if (reserve || last != null) Box(modifier.fillMaxWidth().height(44.dp)) { WriteStatusText(last) }
}

@Composable
private fun WriteStatusText(w: com.sharkhome.launcher.car.WriteResult?) {
    if (w == null) return
    val name = when (w.key) {
        "drive.mode" -> "Drive mode"
        "drive.regenLevel" -> "Regen braking"
        "chassis.brakeFeel" -> "Brake feel"
        "chassis.steerFeel" -> "Steering feel"
        "trailer.mode" -> "Trailer mode"
        "trailer.size" -> "Trailer size"
        "trailer.lightCheck" -> "Light check"
        "drive.roadMode" -> "Trail mode"
        "drive.hillDescent" -> "Hill descent"
        "chassis.stability" -> "Stability control (ESC)"
        else -> w.key.substringAfter('.')
    }
    val text = when {
        w.confirmed -> "$name: confirmed by the car."
        w.sent -> "$name: sent, but the car did not change it. Some settings only change with the car switched on."
        else -> "$name: ${w.message}"
    }
    T(text, 15, color = if (w.confirmed) C.Ok else C.InkSecondary, maxLines = 2)
}

// ------------------------------------------------------------------------------------------------- Terrain

// ------------------------------------------------------------------------------------------------- Trail mode (4WD cockpit)

// Guideline colours only (not the car's limits): amber at "take care", red at "this is steep".
private const val ROLL_CAUTION = 25f
private const val ROLL_LIMIT = 30f
private const val PITCH_CAUTION = 30f
private const val PITCH_LIMIT = 40f

private fun tiltColor(angle: Float?, caution: Float, limit: Float): Color = when {
    angle == null -> C.Ink
    abs(angle) >= limit -> C.Alert
    abs(angle) >= caution -> C.Warn
    else -> C.Ink
}

/**
 * Everything a 4WD driver glances at: live strip on top, then attitude (pitch, roll, peaks), trail mode and the systems
 * you switch on the trail, and a right-hand column with traction (front/rear torque), tyres and position.
 */
@Composable
private fun TrailBody(car: Car) {
    val c = LocalContext.current.container
    val motion by c.motion.motion.collectAsState()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            LiveStrip(car, motion.speedKmh) { TrailTopBar(car, Modifier.fillMaxWidth()) }
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                TrailCameras(car, Modifier.weight(0.64f).fillMaxHeight())
                TractionCard(car, Modifier.weight(0.36f).fillMaxHeight())
            }
        }
        // What the car did with the last change, floating over the page for a few seconds.
        Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)) { RecentWriteStatus() }
    }
}

/**
 * The Trail mode top bar: 4WD (terrain) mode and drive mode (read only), then the trail systems. Hill descent and ESC
 * switch with one tap, as BYD's own tiles do; Auto hold and Trailer are read only; Wading opens BYD's settings, where BYD
 * asks for its own confirmation.
 */
@Composable
private fun TrailTopBar(car: Car, modifier: Modifier) {
    val c = LocalContext.current.container
    val raw = car.n(VehicleRepository.ROAD_MODE)?.toInt()
    val fourWd = car.label(VehicleRepository.ROAD_MODE) ?: raw?.let { "Code $it" } ?: "--"
    val hill = car.on("drive.hillDescent")
    val escOff = car.label("chassis.stability") == "off"
    val hold = car.on("chassis.autoHold")
    val trailer = car.on("trailer.mode")
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val w = Modifier.weight(1f)
        TopChip("4WD mode", w, fourWd)
        TopChip("Drive mode", w, car.label("drive.mode") ?: "--")
        TopChip("Hill descent", w, if (hill) "ON" else "OFF", dot = if (hill) C.Ok else C.InkMuted, onClick = { car.toggle("drive.hillDescent") })
        TopChip("ESC", w, if (escOff) "OFF" else "ON", dot = C.Ok, alert = escOff,
            onClick = { car.steps { it.writeLabel("chassis.stability", if (escOff) "on" else "off") } })
        TopChip("Auto hold", w, if (hold) "ON" else "OFF", dot = if (hold) C.Ok else C.InkMuted)
        TopChip("Wading", w, "BYD settings", onClick = { c.apps.launchPackage("com.byd.carsettings", "BYD settings") })
        TopChip("Trailer", w, if (trailer) "ON" else "OFF", dot = if (trailer) C.Ok else C.InkMuted)
    }
}

/** A small two-line status in the top bar (name over value). Tappable ones have an outline. */
@Composable
private fun TopChip(label: String, modifier: Modifier, value: String, dot: Color? = null, alert: Boolean = false, onClick: (() -> Unit)? = null) {
    val ink = if (alert) Color.White else C.Ink
    Column(
        modifier.height(64.dp).clip(Radius4).background(if (alert) C.Alert else C.P.btnLightest)
            .let { if (onClick != null) it.border(1.dp, if (alert) C.Alert else C.Line, Radius4).clickable(onClick = onClick) else it }
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        T(label, 14, color = if (alert) Color.White else C.InkMuted, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (dot != null) Box(Modifier.size(10.dp).clip(CircleShape).background(if (alert) Color.White else dot))
            T(value, 21, FontWeight.Medium, ink, maxLines = 1)
        }
    }
}

/** What the car did with the last change from the top bar, shown for a few seconds after it. */
@Composable
private fun RecentWriteStatus() {
    val last by LocalContext.current.container.vehicle.lastWrite.collectAsState()
    var shown by remember { mutableStateOf<com.sharkhome.launcher.car.WriteResult?>(null) }
    androidx.compose.runtime.LaunchedEffect(last) {
        shown = last
        kotlinx.coroutines.delay(8000)
        shown = null
    }
    shown?.let { WriteStatusText(it) }
}

private val CAMERA_VIEWS = listOf("Front & rear", "Front", "Rear", "Sides", "All four", "Side by side")

/**
 * The car's cameras, from the DashCam recorder's live stream (straightened when DashCam's flat view is on), in the view
 * picked at the top (remembered). Pitch, roll and the compass sit over the first camera. The cameras stream whenever this
 * page is open, recording or not (recording only starts as set in DashCam). A recording without the side cameras can't
 * show them, so those tiles offer to record them too.
 */
@Composable
private fun TrailCameras(car: Car, modifier: Modifier) {
    val ctx = LocalContext.current
    val engine = ctx.container.dashcam
    val status by engine.status.collectAsState()
    val settings by engine.settings.collectAsState()
    val busy by engine.busy.collectAsState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val sp = remember { ctx.getSharedPreferences("trail_mode", android.content.Context.MODE_PRIVATE) }
    var view by remember { mutableStateOf(sp.getInt("cameraView", 0).coerceIn(0, CAMERA_VIEWS.lastIndex)) }
    var showSteer by remember { mutableStateOf(sp.getBoolean("steering", true)) }
    var showHorizon by remember { mutableStateOf(sp.getBoolean("horizon", true)) }
    var showInfo by remember { mutableStateOf(sp.getBoolean("info", true)) }
    var wide by remember { mutableStateOf(sp.getBoolean("wide", false)) }
    var mirrorRear by remember { mutableStateOf(sp.getBoolean("mirrorRear", false)) }
    var bright by remember { mutableStateOf(sp.getBoolean("bright", false)) }
    var grid by remember { mutableStateOf(sp.getBoolean("grid", false)) }
    var photoBusy by remember { mutableStateOf(false) }
    var showOpts by remember { mutableStateOf(false) }
    // Steering guide size: body width of the Shark 6 (1.97 m) and a camera-height guess that sets the perspective; both
    // adjustable in Options so the lines can be matched to BYD's own camera view by eye.
    var guideWidth by remember { mutableStateOf(sp.getFloat("guideWidth", 1.97f)) }
    var guideCamH by remember { mutableStateOf(sp.getFloat("guideCamH", 0.7f)) }
    val steer = car.n("chassis.steeringAngle")?.toFloat()
    val running = status.running
    val previewing by engine.previewing.collectAsState()
    // Tap a camera to show it on its own; tap again to go back.
    var focus by remember { mutableStateOf<Cam?>(null) }
    // In reverse the rear camera takes the whole card, and the chosen view comes back when you leave R.
    val gear = car.label("vehicle.gear")
    val reversing = gear == "R"
    // Follow gear: D shows the front camera, R the rear; P / N go back to the chosen view. Tapping a camera still works
    // in any gear (until the next change of gear).
    var followGear by remember { mutableStateOf(sp.getBoolean("followGear", true)) }
    androidx.compose.runtime.LaunchedEffect(gear, followGear) {
        if (followGear) focus = when (gear) { "D" -> Cam.FRONT; "R" -> Cam.REAR; else -> null }
    }
    val shown = focus
    // Rows of cameras. Sides: passenger (left on this right-hand-drive car) on the left, driver on the right.
    val rows = if (shown != null) listOf(listOf(shown)) else when (view) {
        1 -> listOf(listOf(Cam.FRONT))
        2 -> listOf(listOf(Cam.REAR))
        3 -> listOf(listOf(Cam.PASSENGER, Cam.DRIVER))
        4 -> listOf(listOf(Cam.FRONT, Cam.REAR), listOf(Cam.PASSENGER, Cam.DRIVER))
        5 -> listOf(listOf(Cam.FRONT, Cam.REAR))
        else -> listOf(listOf(Cam.FRONT), listOf(Cam.REAR))
    }
    val primary = rows.first().first()
    DCard(modifier, padding = 20.dp, spacing = 12.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            T("Cameras", 22, FontWeight.SemiBold)
            // Recording or only showing: always clear at a glance.
            Row(
                Modifier.clip(Radius4).background(if (running) C.Alert.copy(alpha = 0.15f) else C.P.btnLightest).padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(if (running) C.Alert else if (previewing) C.Ok else C.InkMuted))
                T(if (running) "Recording" else if (previewing) "Live · not recording" else "Starting…", 14, FontWeight.Medium, if (running) C.Alert else C.InkSecondary, maxLines = 1)
            }
            if (followGear && (gear == "R" || gear == "D") && focus != null) T(if (reversing) "R: rear camera" else "D: front camera", 14, color = C.InkSecondary, maxLines = 1)
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            DButton("Options", { showOpts = !showOpts }, style = if (showOpts) BtnStyle.Primary else BtnStyle.Lightest, height = 44.dp, minWidth = 90.dp)
            DButton(if (photoBusy) "Saving…" else "Photo", {
                if (!photoBusy) {
                    photoBusy = true
                    scope.launch {
                        val n = engine.takePhoto()
                        photoBusy = false
                        android.widget.Toast.makeText(ctx, if (n > 0) "Saved $n photo" + (if (n == 1) "" else "s") + " (DashCam › Photos)" else "Couldn't take a photo", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }, height = 44.dp, minWidth = 80.dp)
            DButton(
                if (busy != null) "…" else if (running) "Stop" else "Record",
                { if (busy == null) scope.launch { if (running) engine.stop(byUser = true) else engine.start() } },
                style = if (running) BtnStyle.Lightest else BtnStyle.Primary, height = 44.dp, minWidth = 100.dp,
            )
            LineSegmented(CAMERA_VIEWS, if (shown != null) null else view, { focus = null; view = it; sp.edit().putInt("cameraView", it).apply() }, Modifier.width(500.dp), height = 44.dp, textSize = 13)
        }
        // Picture and overlay options (shown in the Options panel).
        val opts = listOf(
            "Flat view" to settings.flatLive, "Wide" to wide, "Mirror rear" to mirrorRear, "Brighter" to bright,
            "Steering" to showSteer, "Horizon" to showHorizon, "Grid" to grid, "Info" to showInfo, "Follow gear" to followGear,
        )
        val toggle: (Int) -> Unit = { i ->
            val on = !opts[i].second
            when (i) {
                0 -> engine.update { it.copy(flatLive = on) }
                1 -> { wide = on; sp.edit().putBoolean("wide", on).apply() }
                2 -> { mirrorRear = on; sp.edit().putBoolean("mirrorRear", on).apply() }
                3 -> { bright = on; sp.edit().putBoolean("bright", on).apply() }
                4 -> { showSteer = on; sp.edit().putBoolean("steering", on).apply() }
                5 -> { showHorizon = on; sp.edit().putBoolean("horizon", on).apply() }
                6 -> { grid = on; sp.edit().putBoolean("grid", on).apply() }
                7 -> { showInfo = on; sp.edit().putBoolean("info", on).apply() }
                8 -> { followGear = on; sp.edit().putBoolean("followGear", on).apply() }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in rows) Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (cam in row) {
                    val m = Modifier.weight(1f).fillMaxHeight()
                    if (running && cam !in settings.cams) {
                        CameraNotRecorded(cam, m, busy == null) {
                            engine.update { it.copy(cams = it.cams + Cam.DRIVER + Cam.PASSENGER) }
                            // A running recorder picks up the new cameras when it restarts.
                            if (running) scope.launch { engine.stop(); engine.start() }
                        }
                    } else {
                        LivePreview(engine, cam, running, m, fill = !wide, mirror = mirrorRear && cam == Cam.REAR, bright = bright,
                            onClick = { focus = if (focus == null) cam else null }, overlay = {
                            if (grid) ThirdsGrid()
                            // Steering guide: on the front camera, and on the rear camera while reversing.
                            if (showSteer && steer != null && (cam == Cam.FRONT || (cam == Cam.REAR && reversing))) SteeringGuide(if (mirrorRear && cam == Cam.REAR) -steer else steer, guideWidth, guideCamH)
                            if (cam == primary) {
                                AttitudeOverlay(horizon = showHorizon && cam == Cam.FRONT, info = showInfo)
                                if (busy != null) T(busy ?: "", 16, color = Color(0xFFB8B8B8), modifier = Modifier.align(Alignment.Center))
                            }
                        })
                    }
                }
            }
        }
        if (showOpts) {
            // Tap outside the panel to close it.
            Box(Modifier.matchParentSize().clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, indication = null,
            ) { showOpts = false })
            CameraOptions(
                opts, toggle, guideWidth, guideCamH,
                onWidth = { guideWidth = it; sp.edit().putFloat("guideWidth", it).apply() },
                onCamH = { guideCamH = it; sp.edit().putFloat("guideCamH", it).apply() },
                modifier = Modifier.align(Alignment.TopEnd).width(600.dp),
            )
        }
        }
    }
}

/** The camera Options panel: picture and overlay switches in two columns, then the steering guide's size. */
@Composable
private fun CameraOptions(
    opts: List<Pair<String, Boolean>>, onToggle: (Int) -> Unit, width: Float, camH: Float,
    onWidth: (Float) -> Unit, onCamH: (Float) -> Unit, modifier: Modifier,
) {
    DCard(modifier, padding = 20.dp, spacing = 10.dp) {
        Eyebrow("Picture & overlays")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            for (col in listOf(0, 1)) Column(Modifier.weight(1f)) {
                opts.indices.filter { it % 2 == col }.forEachIndexed { n, i ->
                    if (n > 0) Hairline()
                    Row(Modifier.fillMaxWidth().height(46.dp), verticalAlignment = Alignment.CenterVertically) {
                        T(opts[i].first, 16, modifier = Modifier.weight(1f), maxLines = 1)
                        PillSwitch(opts[i].second, { onToggle(i) })
                    }
                }
            }
        }
        Eyebrow("Steering guide", Modifier.padding(top = 6.dp))
        T("Open BYD's front or reverse camera and match these to its lines.", 14, color = C.InkMuted)
        @Composable fun stepper(label: String, value: String, minus: () -> Unit, plus: () -> Unit) {
            Row(Modifier.fillMaxWidth().height(50.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                T(label, 16, modifier = Modifier.weight(1f))
                SmallButton("−", minus, height = 44.dp)
                T(value, 16, FontWeight.Medium, modifier = Modifier.width(80.dp), maxLines = 1)
                SmallButton("+", plus, height = 44.dp)
            }
        }
        stepper("Width", "%.2f m".format(width), { onWidth((width - 0.05f).coerceAtLeast(1.2f)) }, { onWidth((width + 0.05f).coerceAtMost(3.0f)) })
        Hairline()
        stepper("Perspective", "%.2f".format(camH), { onCamH((camH - 0.05f).coerceAtLeast(0.3f)) }, { onCamH((camH + 0.05f).coerceAtMost(1.5f)) })
        Hairline()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            SmallButton("Reset guide", { onWidth(1.97f); onCamH(0.7f) }, height = 44.dp)
        }
    }
}

/** Faint rule-of-thirds grid, for lining up on ruts or a ramp. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.ThirdsGrid() {
    Canvas(Modifier.matchParentSize()) {
        val col = Color.White.copy(alpha = 0.28f)
        val w = 1.dp.toPx()
        for (i in 1..2) {
            drawLine(col, Offset(size.width * i / 3f, 0f), Offset(size.width * i / 3f, size.height), w)
            drawLine(col, Offset(0f, size.height * i / 3f), Offset(size.width, size.height * i / 3f), w)
        }
    }
}

/**
 * Where the car is heading: two guide lines (the Shark 6's body width, 1.97 m, adjustable in Options) from just ahead of the camera out
 * to about 12 m, bending with the steering wheel. A simple bicycle model (wheelbase 3.26 m, steering ratio about 15:1)
 * projected with a flat-ground pinhole guess for the camera, so it's a guide, not a measurement. The ticks mark 2 m and 5 m.
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.SteeringGuide(steeringWheelDeg: Float, widthM: Float = 1.97f, camHeightM: Float = 0.7f) {
    val accent = Color(0xFFFFD54F)
    Canvas(Modifier.matchParentSize()) {
        val wheelDeg = (steeringWheelDeg / 15f).coerceIn(-38f, 38f)
        val tanA = kotlin.math.tan(Math.toRadians(wheelDeg.toDouble()))
        val radius = if (abs(tanA) < 1e-4) Double.POSITIVE_INFINITY else 3.26 / tanA   // > 0 = turning left
        val f = size.height * 0.9f
        val camH = camHeightM
        val horizonY = size.height * 0.42f
        val cx = size.width / 2f
        fun centreX(z: Double): Double = if (radius.isInfinite()) 0.0 else {
            val r = abs(radius); val zz = z.coerceAtMost(r * 0.95)
            -(r - kotlin.math.sqrt(r * r - zz * zz)) * kotlin.math.sign(radius)  // left turn bends the path to the left (−x)
        }
        fun project(x: Double, z: Double) = Offset(cx + (f * x / z).toFloat(), horizonY + (f * camH / z).toFloat())
        val zMax = if (radius.isInfinite()) 12.0 else minOf(12.0, abs(radius) * 0.95)
        val stroke = 2.5.dp.toPx()
        val half = widthM / 2.0
        for (side in listOf(-half, half)) {
            val path = androidx.compose.ui.graphics.Path()
            var z = 1.6
            var first = true
            while (z <= zMax) {
                val p = project(centreX(z) + side, z)
                if (first) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                first = false
                z += 0.25
            }
            drawPath(path, Color(0x66000000), style = Stroke(stroke + 2f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
            drawPath(path, accent.copy(alpha = 0.8f), style = Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        }
        for (d in listOf(2.0, 5.0)) if (d <= zMax) {
            val l = project(centreX(d) - half, d); val r = project(centreX(d) + half, d)
            val t = (r.x - l.x) * 0.18f
            drawLine(accent.copy(alpha = 0.8f), l, Offset(l.x + t, l.y), stroke)
            drawLine(accent.copy(alpha = 0.8f), r, Offset(r.x - t, r.y), stroke)
        }
    }
}

/** A side camera that DashCam doesn't record yet (so it can't stream), with a button to record the side cameras too. */
@Composable
private fun CameraNotRecorded(cam: Cam, modifier: Modifier, enabled: Boolean, onAdd: () -> Unit) {
    Box(modifier.clip(Radius4).background(Color(0xFF0B0B0B)).border(1.dp, C.Line, Radius4)) {
        Box(Modifier.align(Alignment.TopStart).padding(14.dp).clip(Radius4).background(Color(0xB3000000)).padding(horizontal = 16.dp, vertical = 8.dp)) {
            T(cam.label, 26, FontWeight.SemiBold, Color.White)
        }
        Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            T("DashCam is recording without the side cameras", 16, color = Color(0xFFB8B8B8))
            T("Recording them uses about twice the storage", 14, color = Color(0xFF8A8A8A))
            if (enabled) DButton("Record side cameras too", onAdd, style = BtnStyle.Primary, height = 52.dp, minWidth = 240.dp)
        }
    }
}

/** Compass top right; steep-slope warning top centre; pitch, roll, gradient and Level along the bottom. No backgrounds. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.AttitudeOverlay(horizon: Boolean, info: Boolean = true) {
    val ctx = LocalContext.current
    val c = ctx.container
    val motion by c.motion.motion.collectAsState()
    val pitch = motion.pitch
    val roll = motion.roll
    val peaks by c.motion.peaks.collectAsState()
    // Horizon: a level line that tilts against the car's roll (it stays level with the world), with fixed marks at the
    // sides showing the car's own level. Line and marks together show the side slope.
    if (horizon && motion.tiltLearned && roll != null) {
        val shadowC = Color(0x99000000)
        Canvas(Modifier.matchParentSize()) {
            val cx = size.width / 2f; val cy = size.height / 2f
            val half = size.width * 0.22f
            val w = 1.dp.toPx()
            val dash = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 8.dp.toPx()))
            rotate(-roll, Offset(cx, cy)) {
                drawLine(Color.White.copy(alpha = 0.4f), Offset(cx - half, cy), Offset(cx + half, cy), w, pathEffect = dash)
            }
            // Short fixed ticks at the ends: the car's own level.
            val m = 14.dp.toPx(); val gap = half + 10.dp.toPx()
            for (sx in listOf(-1f, 1f)) drawLine(Color.White.copy(alpha = 0.55f), Offset(cx + sx * gap, cy), Offset(cx + sx * (gap + m), cy), w * 1.5f)
        }
    }
    if (!info) return
    Compass(motion.heading, Modifier.align(Alignment.TopEnd).padding(16.dp).size(124.dp))
    val steep = (roll != null && abs(roll) >= ROLL_CAUTION) || (pitch != null && abs(pitch) >= PITCH_CAUTION)
    if (motion.tiltLearned && steep) {
        val severe = (roll != null && abs(roll) >= ROLL_LIMIT) || (pitch != null && abs(pitch) >= PITCH_LIMIT)
        Box(Modifier.align(Alignment.TopCenter).padding(top = 70.dp).clip(Radius4).background(if (severe) C.Alert else C.Warn).padding(horizontal = 14.dp, vertical = 8.dp)) {
            T(
                if (roll != null && abs(roll) >= ROLL_CAUTION) "Side slope ${abs(roll).fmt(0, "°")}: keep to the high side" else "Steep ${if ((pitch ?: 0f) > 0f) "climb" else "descent"} ${abs(pitch ?: 0f).fmt(0, "°")}",
                17, FontWeight.SemiBold, Color.White,
            )
        }
    }
    BoxWithConstraints(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
        val roomy = maxWidth > 640.dp // small tiles (side by side) drop the tilting car pictures
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (!motion.hasTiltSensor) {
                T("No tilt sensor in this head unit", 16, color = Color.White, modifier = Modifier.weight(1f))
            } else if (!motion.tiltLearned) {
                OverlayValue("Tilt", motion.tiltDeg.fmt(0, "°"))
                T("Pitch and roll appear after one gentle drive in a straight line.", 14, color = Color(0xFFD0D0D0), maxLines = 2, modifier = Modifier.weight(1f))
            } else {
                @Composable fun tilt(label: String, angle: Float?, caution: Float, limit: Float, view: CarView) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (roomy) Box(Modifier.size(width = 72.dp, height = 42.dp), contentAlignment = Alignment.Center) {
                            CarImage(Modifier.fillMaxSize().rotate(-(angle ?: 0f)), view)
                        }
                        val tone = tiltColor(angle, caution, limit)
                        OverlayValue(label, angle.fmt(0, "°"), if (tone == C.Ink) Color.White else tone)
                    }
                }
                tilt("Pitch", pitch, PITCH_CAUTION, PITCH_LIMIT, CarView.SIDE)
                tilt("Roll", roll, ROLL_CAUTION, ROLL_LIMIT, CarView.REAR)
                val grade = pitch?.let { kotlin.math.tan(Math.toRadians(it.toDouble())) * 100.0 }
                OverlayValue("Gradient", grade?.let { (if (it >= 0) "↑ " else "↓ ") + "%.0f %%".format(abs(it)) } ?: "--")
                if (roomy) OverlayValue("Trip peaks", "↑%.0f° ↓%.0f° ←%.0f° →%.0f°".format(peaks.up, peaks.down, peaks.left, peaks.right), size = 18)
                androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            }
            if (motion.hasTiltSensor) SmallButton("Level", {
                c.motion.calibrate()
                Toast.makeText(ctx, "Current position saved as level", Toast.LENGTH_SHORT).show()
            }, height = 44.dp)
        }
    }
}

/** A label over a value, white on the video with a soft shadow so it reads on bright pictures. */
@Composable
private fun OverlayValue(label: String, value: String, color: Color = Color.White, size: Int = 28) {
    val shadow = androidx.compose.ui.graphics.Shadow(Color(0xCC000000), Offset(0f, 1.5f), 6f)
    Column {
        androidx.compose.material3.Text(label, style = androidx.compose.ui.text.TextStyle(color = Color(0xFFE0E0E0), fontSize = 13.sp, shadow = shadow))
        androidx.compose.material3.Text(value, style = androidx.compose.ui.text.TextStyle(color = color, fontSize = size.sp, fontWeight = FontWeight.Light, shadow = shadow))
    }
}

/**
 * Where the power is going, drawn over the top-view photo of the car (front to the left). The petrol engine charges the battery
 * and also drives the front wheels; the battery feeds the front and rear motors. Moving dashes follow the power;
 * blue = driving, green = regenerating, grey = idle. The engine's torque isn't reported, so its links are steady while it runs.
 * Tyre pressures and temperatures sit on the wheels.
 */
/**
 * A motor's torque in N·m, or null when it isn't reporting. The car sends raw 0 for a motor that has no data (the rear motor
 * does this parked, and on the last drive it sat at 0 the whole time), whereas a working motor sends 5000 for "zero torque",
 * so a raw 0 means "no signal", not "idle".
 */
private fun Car.torque(key: String): Double? {
    val raw = readings[key]?.raw ?: return null
    if (raw <= 0.0) return null
    val t = n(key) ?: return null
    // Positive = driving, negative = regenerating. The sign of a motor torque is relative to which way that motor turns (the
    // front motor reads negative rpm while the car drives forward), so a torque is regen only when it opposes the rotation.
    val rpm = n(if (key == "motor.frontTorque") "motor.frontRpm" else "motor.rearRpm")
    return if (rpm != null && abs(rpm) > 30.0 && rpm < 0.0) -t else t
}

/** Petrol engine rpm, or null when it is off or the car sends its "invalid" code (8191 while in EV mode). */
private fun Car.engineRpm(): Double? = n("engine.rpm")?.takeIf { it in 300.0..7000.0 }

/** A motor's rpm when it is clearly turning (the rpm signals read about 0 at rest), else null. */
private fun Car.spinning(key: String): Double? = n(key)?.takeIf { abs(it) > 150.0 && abs(it) < 25000.0 }

@Composable
private fun TractionCard(car: Car, modifier: Modifier) {
    val front = car.torque("motor.frontTorque")
    val rear = car.torque("motor.rearTorque")
    val f = (front ?: 0.0).coerceAtLeast(0.0)
    val r = (rear ?: 0.0).coerceAtLeast(0.0)
    // While moving, log what the car really sends for each motor so the rear motor's encoding can be worked out from a drive
    // (logcat: SharkCar:E "TRACTION"). Nothing is written to the car.
    val speed = car.n("vehicle.speedKmh") ?: 0.0
    val keys = listOf("motor.frontTorque", "motor.rearTorque", "motor.frontRpm", "motor.rearRpm", "motor.frontTemp", "motor.rearTemp", "engine.rpm", "vehicle.powerKw", "pedal.accelerator")
    val latest = androidx.compose.runtime.rememberUpdatedState(car)
    androidx.compose.runtime.LaunchedEffect(speed > 3.0) {
        while (speed > 3.0) {
            val cc = latest.value
            android.util.Log.e("SharkCar", "TRACTION v=%.0f ".format(cc.n("vehicle.speedKmh") ?: 0.0) +
                keys.joinToString(" ") { "$it=${cc.readings[it]?.raw}/${cc.n(it)}" })
            kotlinx.coroutines.delay(2000)
        }
    }
    DCard(modifier.fillMaxWidth(), padding = 20.dp, spacing = 8.dp) {
        T("Traction & tyres", 22, FontWeight.SemiBold)
        PowerFlow(car, Modifier.weight(1f).fillMaxWidth())
        // Three groups side by side, every reading the same size (label left, value right), so nothing jumps out but
        // the psi on the wheels.
        val split = if (front != null && rear != null && f + r > 5.0) "${"%.0f".format(f / (f + r) * 100)} / ${"%.0f".format(r / (f + r) * 100)} %" else "—"
        fun temp(k: String) = car.n(k)?.takeIf { it > -30.0 }.fmt(0, "°")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            ReadingGroup("Power", listOf(
                "Drive power" to (car.n("vehicle.powerKw")?.let { "%.0f kW".format(it) } ?: "—"),
                "Accelerator" to car.n("pedal.accelerator").fmt(0, " %"),
                "Torque F / R" to split,
                "Battery" to car.n("vehicle.batteryPct").fmt(0, " %"),
            ), Modifier.weight(1f))
            ReadingGroup("Motors", listOf(
                "Petrol engine" to (car.engineRpm()?.fmt(0, " rpm") ?: "Off"),
                "Front motor" to car.n("motor.frontRpm")?.let { abs(it) }.fmt(0, " rpm"),
                "Rear motor" to car.n("motor.rearRpm")?.let { abs(it) }.fmt(0, " rpm"),
                "Motor temp F / R" to "${temp("motor.frontTemp")} / ${temp("motor.rearTemp")}",
            ), Modifier.weight(1.1f))
            ReadingGroup("Tyre temp", listOf(
                "Front left" to car.n("tyre.tempFl").fmt(0, "°C"),
                "Front right" to car.n("tyre.tempFr").fmt(0, "°C"),
                "Rear left" to car.n("tyre.tempRl").fmt(0, "°C"),
                "Rear right" to car.n("tyre.tempRr").fmt(0, "°C"),
            ), Modifier.weight(0.9f))
        }
        TrailMap(Modifier.weight(1f).fillMaxWidth())
    }
}

/** A small heading over list rows (label left, value right, one size), with hairlines between the rows. */
@Composable
private fun ReadingGroup(title: String, rows: List<Pair<String, String>>, modifier: Modifier) {
    Column(modifier) {
        Eyebrow(title, Modifier.padding(bottom = 4.dp))
        rows.forEachIndexed { i, (label, value) ->
            if (i > 0) Hairline()
            Row(Modifier.fillMaxWidth().height(30.dp), verticalAlignment = Alignment.CenterVertically) {
                T(label, 13, color = C.InkMuted, maxLines = 1, modifier = Modifier.weight(1f))
                T(value, 16, FontWeight.Medium, maxLines = 1)
            }
        }
    }
}

/** Tyre pressure that is low (under 20 psi) or well away from the others. */
private fun tyreOff(psi: Double?, avg: Double?): Boolean = psi != null && avg != null && (psi < 20.0 || abs(psi - avg) > 6.0)

@Composable
private fun flowPhase(): Float {
    val p by androidx.compose.animation.core.rememberInfiniteTransition(label = "flow").animateFloat(
        initialValue = 0f, targetValue = 40f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(800, easing = androidx.compose.animation.core.LinearEasing)),
        label = "dash",
    )
    return p
}

@Composable
private fun PowerFlow(car: Car, modifier: Modifier) {
    val accent = LocalAccent.current
    val front = car.torque("motor.frontTorque")
    val rear = car.torque("motor.rearTorque")
    val engineOn = car.engineRpm() != null
    val scale = maxOf(100.0, abs(front ?: 0.0), abs(rear ?: 0.0))
    fun level(t: Double?): Float = if (t == null || abs(t) < 5.0) 0f else (abs(t) / scale).toFloat().coerceIn(0.2f, 1f)
    // No torque signal but the motor is turning: show it as active at a steady level rather than as "idle".
    val rSpin = rear == null && car.spinning("motor.rearRpm") != null
    val fSpin = front == null && car.spinning("motor.frontRpm") != null
    val fLevel = if (fSpin) 0.35f else level(front)
    val rLevel = if (rSpin) 0.35f else level(rear)
    val fRegen = (front ?: 0.0) < -5.0
    val rRegen = (rear ?: 0.0) < -5.0
    // Dashes only move while power flows: an always-running animation redraws every frame and leaks native memory
    // on this head unit (see CarImage in Shark6Art.kt).
    val flowing = engineOn || fLevel > 0f || rLevel > 0f
    val phase = if (flowing) flowPhase() else 0f
    val idle = C.InkMuted.copy(alpha = 0.55f)
    val regenCol = C.Ok
    // Coordinates are in the top-view photo's own pixels (1308 x 539): front of the car on the left.
    val iw = 1308f
    val ih = 539f
    val tyres = listOf(Triple("tyre.fr", "tyre.tempFr", 262f to 38f), Triple("tyre.fl", "tyre.tempFl", 262f to 502f),
        Triple("tyre.rr", "tyre.tempRr", 1030f to 38f), Triple("tyre.rl", "tyre.tempRl", 1030f to 502f))
    val avg = tyres.mapNotNull { car.n(it.first) }.takeIf { it.isNotEmpty() }?.average()
    Column(modifier, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.weight(1f, fill = false).aspectRatio(iw / ih)) {
            CarImage(Modifier.fillMaxSize(), CarView.TOP)
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                val k = size.width / iw
                fun o(x: Float, y: Float) = Offset(x * k, y * k)
                fun tone(level: Float, regen: Boolean) = if (level <= 0f) idle else if (regen) regenCol else accent
                // A moving dashed path through [pts]; reversed when [reverse] (regen / charging back). Glow underneath so it reads on the paint.
                fun path(pts: List<Offset>, level: Float, reverse: Boolean, regen: Boolean, thin: Boolean = false) {
                    val active = level > 0f
                    val col = tone(level, regen)
                    val w = if (active) (if (thin) 5f else 7f) + 9f * level * k * 1.6f else 4f
                    val ps = if (reverse) pts.reversed() else pts
                    val pa = androidx.compose.ui.graphics.Path().apply {
                        moveTo(ps[0].x, ps[0].y)
                        for (i in 1 until ps.size) lineTo(ps[i].x, ps[i].y)
                    }
                    drawPath(pa, Color.Black.copy(alpha = 0.45f), style = androidx.compose.ui.graphics.drawscope.Stroke(w + 6f, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                    drawPath(pa, col, style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round,
                        pathEffect = if (active) androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(18f, 12f), -phase) else null))
                }
                val fx = 262f; val rx = 1030f; val yTop = 38f; val yBot = 502f; val cy = 270f
                val engine = o(110f, cy); val fMotor = o(fx, cy); val battery = o(640f, cy); val rMotor = o(rx, cy)
                val genLane = 345f   // engine -> battery (generator) runs along here
                val fLane = 195f     // battery -> front motor
                val engLevel = if (engineOn) 0.7f else 0f
                // engine charges the battery
                path(listOf(o(110f, cy), o(110f, genLane), o(600f, genLane), o(600f, 318f)), engLevel, false, false)
                // engine also supplies some power straight to the front wheels (drive link into the front motor/axle)
                path(listOf(o(110f, cy), o(fx, cy)), if (engineOn && fLevel > 0f && !fRegen) minOf(0.5f, fLevel) else 0f, false, false, thin = true)
                // battery <-> front motor, battery <-> rear motor (reversed when regenerating into the battery)
                path(listOf(o(640f, 222f), o(640f, fLane), o(fx, fLane), o(fx, 235f)), fLevel, fRegen, fRegen)
                path(listOf(o(700f, cy), o(rx, cy)), rLevel, rRegen, rRegen)
                // motors to the wheels each axle drives
                path(listOf(o(fx, cy), o(fx, yTop)), fLevel, fRegen, fRegen, thin = true)
                path(listOf(o(fx, cy), o(fx, yBot)), fLevel, fRegen, fRegen, thin = true)
                path(listOf(o(rx, cy), o(rx, yTop)), rLevel, rRegen, rRegen, thin = true)
                path(listOf(o(rx, cy), o(rx, yBot)), rLevel, rRegen, rRegen, thin = true)
                // components
                fun node(c: Offset, w: Float, h: Float, on: Boolean, level: Float, regen: Boolean) {
                    val col = if (on) (if (level > 0f) tone(level, regen) else accent) else idle
                    val tl = Offset(c.x - w * k / 2, c.y - h * k / 2)
                    val sz = androidx.compose.ui.geometry.Size(w * k, h * k)
                    drawRoundRect(Color.Black.copy(alpha = 0.55f), tl, sz, androidx.compose.ui.geometry.CornerRadius(14f))
                    drawRoundRect(col, tl, sz, androidx.compose.ui.geometry.CornerRadius(14f), style = androidx.compose.ui.graphics.drawscope.Stroke(4f))
                }
                node(engine, 110f, 130f, engineOn, 0f, false)
                node(fMotor, 70f, 90f, fLevel > 0f, fLevel, fRegen)
                node(battery, 230f, 110f, true, 0f, false)
                node(rMotor, 70f, 90f, rLevel > 0f, rLevel, rRegen)
            }
            // Tyre pressure and temperature on each wheel (front of the car on the left, so its right side is at the top).
            BoxWithConstraints(Modifier.matchParentSize()) {
                val k = maxWidth / iw
                for ((pKey, _, pos) in tyres) {
                    val psi = car.n(pKey)
                    val off = tyreOff(psi, avg)
                    Box(Modifier.offset(x = k * pos.first - 50.dp, y = k * pos.second - 16.dp).width(100.dp), contentAlignment = Alignment.Center) {
                        androidx.compose.material3.Text(
                            psi.fmt(0, " psi"), maxLines = 1,
                            style = androidx.compose.ui.text.TextStyle(
                                color = if (off) C.Warn else Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                                shadow = androidx.compose.ui.graphics.Shadow(Color(0xE6000000), Offset(0f, 1.5f), 8f),
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxWithConstraintsLabels(car: Car, front: String, rear: String, engineOn: Boolean, fLevel: Float, rLevel: Float) {
    // The engine and front-motor labels sit only about 80 dp apart (they sit over the car picture), so with larger text they
    // used the short names (Engine / Front / Rear) to keep them from running into each other.
    val short = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.05f
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().height(if (short) 54.dp else 46.dp)) {
        val w = maxWidth
        @Composable fun label(frac: Float, title: String, value: String, on: Boolean) {
            Column(Modifier.offset(x = w * frac - 46.dp).width(92.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                T(title, 14, color = C.InkMuted, maxLines = 1)
                T(value, 14, FontWeight.Medium, if (on) C.Ink else C.InkMuted, maxLines = 1)
            }
        }
        label(0.085f, if (short) "Engine" else "Petrol engine", if (engineOn) "Running" else "Off", engineOn)
        label(0.215f, if (short) "Front" else "Front motor", front, fLevel > 0f)
        label(0.49f, "Battery", car.n("vehicle.batteryPct").fmt(0, " %"), true)
        label(0.79f, if (short) "Rear" else "Rear motor", rear, rLevel > 0f)
    }
}

private fun torqueText(t: Double?, spinning: Boolean = false): String = when {
    t == null -> if (spinning) "Spinning" else "No signal"
    t < -5.0 -> "Regen %.0f N·m".format(-t)
    t < 5.0 -> "Idle"
    else -> "%.0f N·m".format(t)
}

/** Topo map that follows you, with GPS state, altitude and zoom / centre buttons. */
@Composable
private fun TrailMap(modifier: Modifier) {
    val c = LocalContext.current.container
    val motion by c.motion.motion.collectAsState()
    val mapHandle = remember { com.sharkhome.launcher.ui.components.MapHandle() }
    val hasFix = motion.lat != null && motion.lon != null
    Box(modifier.clip(Radius4).border(1.dp, C.Line, Radius4)) {
        val track by c.motion.track.collectAsState()
        com.sharkhome.launcher.ui.components.OsmMap(
            Modifier.fillMaxSize(), handle = mapHandle, zoom = 13.0, style = com.sharkhome.launcher.ui.components.MapStyle.TOPO,
            track = track.points, trackColor = LocalAccent.current,
        )
        // This trip: distance, climb and descent, with a reset (also clears the tilt peaks).
        Row(
            Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(Radius4).background(C.SurfacePanel.copy(alpha = 0.92f))
                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            T("Trip %.1f km · ↑ %.0f m · ↓ %.0f m".format(track.distanceM / 1000.0, track.climbM, track.descentM), 14, FontWeight.Medium, maxLines = 1)
            SmallButton("Reset", { c.motion.resetTrip() }, height = 36.dp)
        }
        Row(
            Modifier.align(Alignment.TopStart).padding(8.dp).clip(Radius4).background(C.SurfacePanel.copy(alpha = 0.9f))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (hasFix) C.Ok else if (motion.hasGps) C.Warn else C.Alert))
            T(
                when {
                    hasFix -> "GPS locked · altitude ${motion.altitudeM.fmt(0, " m")}"
                    motion.hasGps -> "Waiting for a GPS signal…"
                    else -> "GPS isn't available"
                },
                13, color = C.InkSecondary, maxLines = 1,
            )
        }
        Column(Modifier.align(Alignment.TopEnd).padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MapButton("Zoom in") { mapHandle.zoomIn() }
            MapButton("Zoom out") { mapHandle.zoomOut() }
            MapButton("Centre on me") { mapHandle.recenter() }
        }
    }
}

/** Small square button over the map: "Zoom in", "Zoom out" and "Centre on me" (the label is the accessibility text). */
@Composable
private fun MapButton(desc: String, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(Radius4).background(C.SurfacePanel.copy(alpha = 0.92f)).border(1.dp, C.Line, Radius4)
            .clickable(onClickLabel = desc, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        when (desc) {
            "Zoom in" -> T("+", 26, FontWeight.Medium)
            "Zoom out" -> T("−", 26, FontWeight.Medium)
            else -> androidx.compose.material3.Icon(Icons.Rounded.MyLocation, desc, tint = C.Ink, modifier = Modifier.size(26.dp))
        }
    }
}

/** Speed, gear, power, pedals and steering in one band: the things you glance at while driving. */
@Composable
private fun LiveStrip(car: Car, gpsKmh: Float?, extra: (@Composable () -> Unit)? = null) {
    val speed = car.n("vehicle.speedKmh")?.takeIf { it > 0.0 } ?: gpsKmh?.toDouble() ?: car.n("vehicle.speedKmh")
    val accel = car.n("pedal.accelerator") ?: 0.0
    val brake = car.n("pedal.brake") ?: 0.0
    val accent = LocalAccent.current
    DCard(Modifier.fillMaxWidth(), padding = 20.dp, spacing = 0.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T("Speed", 15, color = C.InkMuted)
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    T(speed?.let { "%.0f".format(it.coerceAtLeast(0.0)) } ?: "--", 56, FontWeight.Light, lineHeight = 60)
                    T("km/h", 18, color = C.InkMuted, modifier = Modifier.padding(bottom = 10.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T("Gear", 15, color = C.InkMuted)
                T(car.label("vehicle.gear") ?: "--", 40, FontWeight.Medium, lineHeight = 46)
                T(car.label("vehicle.powerMode") ?: "", 15, color = C.InkMuted)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T("Power", 15, color = C.InkMuted)
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    T(car.n("vehicle.powerKw").fmt(0), 40, FontWeight.Light, lineHeight = 46)
                    T("kW", 18, color = C.InkMuted, modifier = Modifier.padding(bottom = 6.dp))
                }
            }
            Column(Modifier.weight(1.6f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    T("Throttle", 15, color = C.InkMuted, modifier = Modifier.weight(1f))
                    T("${accel.toInt()}%", 15, FontWeight.Medium)
                }
                ThinBar((accel / 100.0).toFloat().coerceIn(0f, 1f), color = accent, height = 10.dp)
                Row(Modifier.fillMaxWidth()) {
                    T("Brake", 15, color = C.InkMuted, modifier = Modifier.weight(1f))
                    T("${brake.toInt()}%", 15, FontWeight.Medium, color = if (brake > 1.0) C.Alert else C.Ink)
                }
                ThinBar((brake / 100.0).toFloat().coerceIn(0f, 1f), color = C.Alert, height = 10.dp)
            }
            Column(Modifier.weight(1.3f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                // Real range: worked out from what this car has actually used (RangeEstimator), electric + petrol.
                T("Real range", 15, color = C.InkMuted)
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    T(car.totalKm().fmt(0), 40, FontWeight.Light, lineHeight = 46)
                    T("km", 18, color = C.InkMuted, modifier = Modifier.padding(bottom = 6.dp))
                }
                T("EV ${car.evKm().fmt(0)} · petrol ${car.fuelKm().fmt(0)} · BYD ${car.bydTotalKm().fmt(0)} km", 15, color = C.InkMuted, maxLines = 1)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T("Steering wheel", 15, color = C.InkMuted)
                T(car.n("chassis.steeringAngle").fmt(0, "°"), 40, FontWeight.Light, lineHeight = 46)
            }
        }
        if (extra != null) {
            androidx.compose.foundation.layout.Spacer(Modifier.height(14.dp))
            extra()
        }
    }
}

// ------------------------------------------------------------------------------------------------- Towing

private val TOW_CHECKS = listOf(
    "Hitch coupled and safety chains secured",
    "Trailer plug connected and lights working",
    "Trailer brakes (if fitted) and tyre pressures checked",
    "Mirrors adjusted for the trailer",
    "Indicators and brake lamps checked",
)

@Composable
private fun TowBody(car: Car) {
    val ctx = LocalContext.current
    val c = ctx.container
    prefsTick()
    val trailerOn = car.on("trailer.mode")
    val trailerSize = car.label("trailer.size")
    val brakeFeel = car.label("chassis.brakeFeel")
    val steerFeel = car.label("chassis.steerFeel")
    val regen = car.label("drive.regenLevel")
    val checks = c.prefs.towChecklist
    fun isChecked(i: Int) = (checks shr i) and 1 == 1

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            // Trailer mode restricts driver-assistance and safety functions, and BYD makes you confirm that on its own
            // screen (Vehicle > Towing Mode), so SharkOS-CE shows the state and opens that screen instead of switching it.
            DCard(Modifier.fillMaxWidth(), padding = 22.dp, spacing = 16.dp) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        T("Trailer mode", 24, FontWeight.SemiBold)
                        T(if (trailerOn) "On" else "Off", 16, color = if (trailerOn) C.Ok else C.InkMuted)
                    }
                    DButton(
                        text = "Open BYD towing settings",
                        onClick = { c.apps.launchPackage("com.byd.carsettings", "BYD settings") },
                        style = BtnStyle.Primary,
                        minWidth = 320.dp,
                    )
                }
                T("BYD asks you to confirm trailer mode because it limits acceleration and some driver-assistance functions. Switch it on in Vehicle > Towing Mode.", 15, color = C.InkMuted, maxLines = 2)
                Hairline()
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth()) {
                        T("Trailer weight class (set in BYD towing settings)", 16, FontWeight.Medium, C.InkSecondary, modifier = Modifier.weight(1f))
                        T(if (trailerOn) trailerSize ?: "--" else "Off", 16, color = C.InkMuted)
                    }
                    val sizes = listOf("Small", "Medium", "Large")
                    val ranges = listOf("0–749 kg", "750–1499 kg", "1500–2500 kg")
                    LineSegmented(
                        options = sizes.mapIndexed { i, s -> "$s · ${ranges[i]}" },
                        selected = sizes.indexOf(trailerSize).takeIf { it >= 0 },
                        onSelect = { Toast.makeText(ctx, "Set the weight class in BYD towing settings", Toast.LENGTH_SHORT).show() },
                        height = 60.dp,
                        textSize = 18,
                    )
                }
            }

            DCard(Modifier.fillMaxWidth().weight(1f), padding = 22.dp, spacing = 14.dp) {
                T("Handling", 22, FontWeight.SemiBold)
                val feel = listOf("Comfort", "Sport")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    T("Brake pedal feel", 18, color = C.InkSecondary, modifier = Modifier.width(210.dp))
                    LineSegmented(feel, feel.indexOf(brakeFeel).takeIf { it >= 0 }, { car.setLabel("chassis.brakeFeel", feel[it]) }, Modifier.weight(1f), height = 56.dp)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    T("Steering assist", 18, color = C.InkSecondary, modifier = Modifier.width(210.dp))
                    LineSegmented(feel, feel.indexOf(steerFeel).takeIf { it >= 0 }, { car.setLabel("chassis.steerFeel", feel[it]) }, Modifier.weight(1f), height = 56.dp)
                }
                val regenOpts = listOf("Standard", "High")
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    T("Regen braking", 18, color = C.InkSecondary, modifier = Modifier.width(210.dp))
                    LineSegmented(regenOpts, regenOpts.indexOf(regen).takeIf { it >= 0 }, { car.setLabel("drive.regenLevel", regenOpts[it]) }, Modifier.weight(1f), height = 56.dp)
                }
                Box(Modifier.weight(1f))
                DButton("Set Sport brake + Sport steering + High regen", {
                    car.setLabel("chassis.brakeFeel", "Sport")
                    car.setLabel("chassis.steerFeel", "Sport")
                    car.setLabel("drive.regenLevel", "High")
                }, Modifier.fillMaxWidth(), style = BtnStyle.Primary)
            }
        }

        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            DCard(Modifier.fillMaxWidth().weight(1f), padding = 22.dp, spacing = 12.dp) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    T("Before you set off", 22, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    val done = TOW_CHECKS.indices.count { isChecked(it) }
                    T("$done / ${TOW_CHECKS.size}", 16, color = if (done == TOW_CHECKS.size) C.Ok else C.InkMuted)
                }
                TOW_CHECKS.forEachIndexed { idx, text ->
                    val checked = isChecked(idx)
                    Row(
                        Modifier.fillMaxWidth().weight(1f).clip(Radius4)
                            .background(if (checked) LocalAccent.current.copy(alpha = 0.14f) else C.P.btnLightest)
                            .clickable { c.prefs.towChecklist = checks xor (1 shl idx) }
                            .padding(horizontal = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Box(
                            Modifier.size(32.dp).clip(Radius4)
                                .background(if (checked) LocalAccent.current else C.SurfacePanel)
                                .border(1.dp, if (checked) LocalAccent.current else C.LineStrong, Radius4),
                            contentAlignment = Alignment.Center,
                        ) { if (checked) Icon(Icons.Rounded.Check, null, tint = C.OnAccent, modifier = Modifier.size(22.dp)) }
                        T(text, 18, if (checked) FontWeight.Medium else FontWeight.Normal, color = C.Ink)
                    }
                }
                DButton("Clear ticks", { c.prefs.towChecklist = 0 }, Modifier.fillMaxWidth(), height = 52.dp)
            }
            DCard(Modifier.fillMaxWidth(), padding = 22.dp, spacing = 14.dp) {
                T("While towing", 20, FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    LabelValue("Trailer trip", car.n("trailer.mileage").fmt(0, " km"), Modifier.weight(1f), valueSize = 24, labelSize = 14)
                    LabelValue("12 V battery", car.n("battery.voltage").fmt(1, " V"), Modifier.weight(1f), valueSize = 24, labelSize = 14)
                    LabelValue("Rear left", car.n("tyre.rl").fmt(0, " psi"), Modifier.weight(1f), valueSize = 24, labelSize = 14)
                    LabelValue("Rear right", car.n("tyre.rr").fmt(0, " psi"), Modifier.weight(1f), valueSize = 24, labelSize = 14)
                }
            }
        }
    }
}

// ------------------------------------------------------------------------------------------------- Bits

private fun cardinal(deg: Float): String {
    val names = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    return names[(((deg % 360) + 360) % 360 / 45f + 0.5f).toInt() % 8]
}

@Composable
private fun TiltDial(label: String, angle: Float?, modifier: Modifier, caution: Float, limit: Float, art: @Composable (Modifier) -> Unit) {
    val tone = tiltColor(angle, caution, limit)
    Column(
        modifier.clip(Radius4).background(C.P.btnLightest).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        T(label, 18, color = C.InkSecondary)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val y = size.height * 0.72f
                drawLine(C.Raised, Offset(0f, y), Offset(size.width, y), 2f)
            }
            art(Modifier.fillMaxWidth(0.8f).height(140.dp).rotate(-(angle ?: 0f)))
        }
        T(angle.fmt(0, "°"), 48, FontWeight.Light, tone)
    }
}

/**
 * Minimal compass for the camera overlay: a thin ring that turns so the car's heading is at the top (marked by a small
 * fixed notch), N in red and E / S / W in white, and the heading in degrees in the middle. Drawn with a soft shadow, no
 * background, so it sits on the video.
 */
@Composable
private fun Compass(heading: Float?, modifier: Modifier) {
    val accent = LocalAccent.current
    val tm = androidx.compose.ui.text.rememberTextMeasurer()
    val shadow = androidx.compose.ui.graphics.Shadow(Color(0xCC000000), Offset(0f, 1.5f), 6f)
    val letterStyle = androidx.compose.ui.text.TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, shadow = shadow)
    val centreStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Light, shadow = shadow)
    val subStyle = androidx.compose.ui.text.TextStyle(color = Color(0xFFE0E0E0), fontSize = 12.sp, fontWeight = FontWeight.Medium, shadow = shadow)
    Canvas(modifier) {
        val c = center
        val r = size.minDimension / 2 - 8.dp.toPx()
        val h = heading ?: 0f
        val dim = if (heading == null) 0.5f else 1f
        val soft = Color(0x66000000)
        // Ring (shadow underneath, then a thin white line).
        drawCircle(soft, r, c, style = Stroke(4.dp.toPx()))
        drawCircle(Color.White.copy(alpha = 0.85f * dim), r, c, style = Stroke(1.5.dp.toPx()))
        // Small ticks every 30° between the letters.
        for (i in 0 until 12) {
            if (i % 3 == 0) continue
            val a = Math.toRadians(i * 30.0 - h - 90.0)
            val o = Offset(c.x + (r * cos(a)).toFloat(), c.y + (r * sin(a)).toFloat())
            val ii = Offset(c.x + ((r - 6.dp.toPx()) * cos(a)).toFloat(), c.y + ((r - 6.dp.toPx()) * sin(a)).toFloat())
            drawLine(Color.White.copy(alpha = 0.7f * dim), ii, o, 1.5.dp.toPx())
        }
        // Cardinal letters, kept upright, just inside the ring.
        for ((i, l) in listOf("N", "E", "S", "W").withIndex()) {
            val a = Math.toRadians(i * 90.0 - h - 90.0)
            val rr = r - 14.dp.toPx()
            val res = tm.measure(l, letterStyle.copy(color = (if (l == "N") Color(0xFFFF5A4F) else Color.White).copy(alpha = dim)))
            drawText(res, topLeft = Offset(c.x + (rr * cos(a)).toFloat() - res.size.width / 2f, c.y + (rr * sin(a)).toFloat() - res.size.height / 2f))
        }
        // Fixed notch at the top: the way the car points.
        val notch = androidx.compose.ui.graphics.Path().apply {
            moveTo(c.x, c.y - r + 3.dp.toPx())
            lineTo(c.x - 6.dp.toPx(), c.y - r - 7.dp.toPx())
            lineTo(c.x + 6.dp.toPx(), c.y - r - 7.dp.toPx())
            close()
        }
        drawPath(notch, accent)
        // Heading in the middle.
        val deg = tm.measure(heading?.let { "%.0f°".format(((it % 360) + 360) % 360) } ?: "--", centreStyle)
        val sub = tm.measure(heading?.let { cardinal(it) } ?: "moving", subStyle)
        val top = c.y - (deg.size.height + sub.size.height) / 2f
        drawText(deg, topLeft = Offset(c.x - deg.size.width / 2f, top))
        drawText(sub, topLeft = Offset(c.x - sub.size.width / 2f, top + deg.size.height - 2.dp.toPx()))
    }
}
