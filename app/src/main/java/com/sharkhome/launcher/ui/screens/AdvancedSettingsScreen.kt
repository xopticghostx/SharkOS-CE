package com.sharkhome.launcher.ui.screens

import com.sharkhome.launcher.ui.components.fmt
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sharkhome.launcher.Screen
import com.sharkhome.launcher.car.StartupMemory
import com.sharkhome.launcher.container
import com.sharkhome.launcher.system.UsbDebugging
import com.sharkhome.launcher.ui.C
import com.sharkhome.launcher.ui.LocalAccent
import com.sharkhome.launcher.ui.components.BtnStyle
import com.sharkhome.launcher.ui.components.Panel
import com.sharkhome.launcher.ui.components.Shape10
import com.sharkhome.launcher.ui.components.SmallButton
import com.sharkhome.launcher.ui.components.Txt
import com.sharkhome.launcher.ui.components.prefsTick
import kotlinx.coroutines.launch

/** Advanced Settings: remember BYD convenience settings and put them back after every start. */
@Composable
fun AdvancedSettingsScreen(go: (Screen) -> Unit, part: Int = 0) {
    val ctx = LocalContext.current
    val c = ctx.container
    val mem = c.startupMemory
    prefsTick()
    // Read the ticked list here, in the screen's own scope: the cards below are separately remembered, and reading the
    // settings file inside them meant a tap was saved but the box never redrew (owner: "tick boxes don't stay", 8 Nov).
    val memory = c.prefs.advancedMemory
    val readings by c.vehicle.readings.collectAsState()
    val results by mem.results.collectAsState()
    val running by mem.running.collectAsState()
    val lastRun by mem.lastRun.collectAsState()
    val scope = rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Txt(if (part == 0) "Startup controls" else "Startup memory", 32, FontWeight.Medium)
        if (part == 0) Txt("Tick Remember on the settings BYD resets, and they are put back after every start.", 16, color = C.Text2)

        val cards = StartupMemory.ITEMS.filter { it.key !in StartupMemory.TRAFFIC_SIGN_KEYS }.map { item ->
            @Composable { m: Modifier ->
                val r = readings[item.key]
                val current = c.vehicle.labelFor(item.key, r?.raw)
                val status = when {
                    r?.raw == null -> "Not found on this car yet"
                    current != null -> current.replaceFirstChar { it.uppercase() }
                    else -> "Unknown value ${r?.raw}"
                }
                SettingCard(
                    title = item.title,
                    status = status,
                    statusMuted = r?.raw == null,
                    note = listOfNotNull(results[item.key]?.message, item.note).joinToString(" · ").ifEmpty { null },
                    remembered = item.key in memory,
                    onRemember = { mem.setRemember(item.key, it) },
                    buttons = item.options.map { opt ->
                        Triple(opt.replaceFirstChar { it.uppercase() }, current == opt) {
                            scope.launch {
                                val res = mem.set(item.key, opt)
                                Toast.makeText(ctx, res.message, Toast.LENGTH_SHORT).show()
                            }
                            Unit
                        }
                    },
                    modifier = m,
                )
            }
        }

        val signTile: @Composable (Modifier) -> Unit = { tileMod ->
            TrafficSignPanel(
                items = StartupMemory.ITEMS.filter { it.key in StartupMemory.TRAFFIC_SIGN_KEYS }.sortedBy { StartupMemory.TRAFFIC_SIGN_KEYS.indexOf(it.key) },
                currentOf = { k -> c.vehicle.labelFor(k, readings[k]?.raw) },
                statusOf = { k -> val r = readings[k]; val cur = c.vehicle.labelFor(k, r?.raw); when { r?.raw == null -> "Not found on this car yet"; cur != null -> cur.replaceFirstChar { it.uppercase() }; else -> "Value ${r.raw}" } },
                onSet = { k, o ->
                    scope.launch {
                        val res = mem.set(k, o)
                        if (k != StartupMemory.TRAFFIC_SIGN_KEYS.first()) mem.rememberAs(k, o)
                        Toast.makeText(ctx, res.message, Toast.LENGTH_SHORT).show()
                    }
                },
                onInit = { mem.ensureTrafficSignMemory() },
                masterRemembered = StartupMemory.TRAFFIC_SIGN_KEYS.first() in memory,
                onMasterRemember = { mem.setRemember(StartupMemory.TRAFFIC_SIGN_KEYS.first(), it) },
                modifier = tileMod,
            )
        }

        if (part == 0) (listOf(signTile) + cards).chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                pair.forEach { it(Modifier.weight(1f).fillMaxHeight()) }
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }

        if (part == 1) Panel(Modifier.fillMaxWidth(), spacing = 14.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt("Startup memory", 22, FontWeight.Medium)
                    Txt(lastRun ?: "Ticked settings are restored each time the car starts.", 15, color = C.Text2)
                }
                SmallButton(if (running) "Restoring…" else "Restore now", { if (!running) mem.restoreAll("manual") }, primary = true)
            }
            CheckRow("Start SharkOS-CE when the car starts", c.prefs.autoStart) {
                c.prefs.autoStart = it
                if (it) com.sharkhome.launcher.StartupService.start(ctx)
            }
            CheckRow("Bring SharkOS-CE to the front after start-up", c.prefs.openOnStart) { c.prefs.openOnStart = it }
            // GitHub #9 / #10: BYD's Home key and its return-to-home after ~2 min idle both open the default Home app.
            val homeIntent = remember { android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME) }
            fun ourHome() = ctx.packageManager.resolveActivity(homeIntent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName == ctx.packageName
            var isHome by remember { mutableStateOf(ourHome()) }
            var homeNote by remember { mutableStateOf<String?>(null) }
            CheckRow("Use SharkOS-CE as the Home screen (BYD's Home key and the idle return come here)", isHome) { want ->
                scope.launch {
                    val target = if (want) "${ctx.packageName}/.MainActivity" else "com.android.launcher3/.home.MainActivity"
                    val r = runCatching { c.adb.shell("cmd package set-home-activity $target") }.getOrNull()
                    isHome = ourHome()
                    android.util.Log.e("SharkCar", "set home $target -> ${r?.exitCode} ${r?.output?.trim()} ourHome=$isHome")
                    homeNote = when {
                        isHome == want -> null
                        r == null || !r.ok -> "Couldn't change the Home app: the app's adb connection isn't working (Settings › Install)."
                        else -> "The head unit didn't accept the change."
                    }
                }
            }
            homeNote?.let { Txt(it, 15, color = C.Warn) }
            Txt("BYD's own home screen is still in the menu under BYD App List. Turn this off to make BYD's launcher the Home screen again.", 14, color = C.Text2, maxLines = 2)
        }

        if (part == 1) Panel(Modifier.fillMaxWidth(), spacing = 10.dp) {
            var confirm by remember { mutableStateOf(false) }
            var done by remember { mutableStateOf<String?>(null) }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    Txt("Restore BYD defaults", 18, FontWeight.Medium)
                    Txt(
                        done ?: "Use this before you uninstall SharkOS-CE. Clears every Remember tick and turns Driver Monitoring, " +
                            "Child Presence Detection, Lane Assist and traffic sign warnings back on. Other settings go back to how they were before SharkOS-CE changed them.",
                        15, color = if (confirm) C.Warn else C.Text2, maxLines = 3,
                    )
                }
                SmallButton(
                    when { running -> "Working…"; confirm -> "Tap again to restore"; else -> "Restore BYD defaults" },
                    {
                        if (running) return@SmallButton
                        if (!confirm) { confirm = true; done = null; return@SmallButton }
                        confirm = false
                        mem.restoreBydDefaults { ok, failed ->
                            done = "Done: $ok setting(s) put back." +
                                (if (failed.isNotEmpty()) " Not accepted: ${failed.joinToString()}. Set these in BYD's own settings." else "") +
                                " Nothing is restored at start-up any more."
                        }
                    },
                    primary = confirm,
                )
            }
            LaunchedEffect(confirm) { if (confirm) { kotlinx.coroutines.delay(6000); confirm = false } }
        }

        if (part == 1) Panel(Modifier.fillMaxWidth(), spacing = 10.dp) {
            Txt("A setting says \"Not found\"?", 18, FontWeight.Medium)
            Txt(
                "Each car firmware names these differently. Open the Car explorer, press Record, change the setting in BYD's own menu, " +
                    "and the value that moves is the one to use. Add its get/set names to shark6_codes.json under the matching advanced key.",
                15, color = C.Text2, maxLines = 4,
            )
            SmallButton("Open Car explorer", { go(Screen.EXPLORER) })
        }

        Txt(
            "SharkOS-CE never changes a setting by itself: only what you tick Remember on is restored at start-up.",
            // An explanation, not a warning: a normal muted colour, so it doesn't read as an error.
            16, FontWeight.Normal, C.Text2, modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )
    }
}

private const val DEFAULT_QUICK_GRID =
    "qc_toggles,0,0,12,2;qc_driving,0,2,6,3;qc_battery_hold,6,2,6,3;qc_windows,0,5,8,3;qc_brightness,8,5,4,3"

private val QUICK_LAYOUT_PRESETS: List<Pair<String, String>> = listOf(
    "Default" to DEFAULT_QUICK_GRID,
    "Compact + ESC" to "qc_esc,0,0,3,2;qc_toggles,3,0,9,2;qc_driving,0,2,6,3;qc_windows,6,2,6,3;qc_battery_hold,0,5,8,3;qc_brightness,8,5,4,3",
    "Towing & trail" to "qc_esc,0,0,3,2;qc_toggles,3,0,9,2;tow,0,2,4,3;qc_driving,4,2,4,3;qc_battery_hold,8,2,4,3;qc_windows,0,5,8,3;tyres,8,5,4,3",
)

private val QUICK_ALL_TOGGLE_OPTIONS: List<WidgetOption> by lazy {
    (QUICK_TILES.filter { it.id != "regen" } + MORE_TILES).map { WidgetOption(it.id, it.label) } +
        WidgetOption("bluetooth", "Bluetooth")
}

private val QUICK_WIDGET_TYPES: List<WidgetType> by lazy {
    listOf(
        WidgetType(
            "qc_toggles", "Quick Toggles", "One-tap car & Bluetooth tiles (ESC, Wheel Heat, HUD, Blind Spot, Trailer, Auto Lock…).",
            12, 2, minW = 3, minH = 1, options = QUICK_ALL_TOGGLE_OPTIONS,
        ),
        WidgetType(
            "qc_esc", "ESC Toggle", "Large one-tap Stability Control (ESC) switch with high-visibility OFF warning.",
            3, 2, minW = 2, minH = 1,
        ),
        WidgetType(
            "qc_driving", "Driving Feel", "Regenerative braking, brake pedal feel and steering assist.",
            6, 3, minW = 4, minH = 2,
        ),
        WidgetType(
            "qc_battery_hold", "Battery Hold", "HEV SOC target (25–70 %), hold switch and 50 km energy split.",
            6, 3, minW = 4, minH = 2,
            options = listOf(WidgetOption("stats", "50 km breakdown & battery stats")),
        ),
        WidgetType(
            "qc_windows", "Windows", "All four windows: open %, Open / Vent / Close each or all, Close on Lock & Rain.",
            8, 3, minW = 4, minH = 2,
            options = listOf(
                WidgetOption("all_actions", "Both fronts Open / Vent / Close buttons"),
                WidgetOption("auto_switches", "Close on Lock & Close in Rain"),
            ),
        ),
        WidgetType(
            "qc_brightness", "Screen Brightness", "Centre display brightness slider (0–100 %).",
            4, 3, minW = 3, minH = 1,
        ),
    ) + listOfNotNull(
        widgetType("door_lock"),
        widgetType("tyres"),
        widgetType("charging"),
        widgetType("tow"),
        widgetType("power"),
        widgetType("trip"),
        widgetType("battery_12v"),
        widgetType("chassis"),
        widgetType("clock"),
        widgetType("gauge"),
        widgetType("home_assistant"),
    )
}

private fun quickWidgetType(id: String): WidgetType? =
    QUICK_WIDGET_TYPES.firstOrNull { it.id == id } ?: widgetType(id)

/**
 * Customisable Quick Controls screen: drag, resize, add/remove cards and switch grid density,
 * using the same editing engine as the Home screen.
 */
@Composable
fun QuickSettingsScreen(go: (Screen) -> Unit = {}) {
    val ctx = LocalContext.current
    val c = ctx.container
    val car = com.sharkhome.launcher.ui.components.rememberCar()
    val accent = LocalAccent.current
    prefsTick()

    val editing by QuickEdit.editing.collectAsState()
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var adbOn by remember { mutableStateOf(UsbDebugging.isEnabled(ctx)) }
    var adbBusy by remember { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                adbOn = UsbDebugging.isEnabled(ctx)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Android-level controls (not car signals): Bluetooth and screen brightness.
    val btAdapter = remember { runCatching { android.bluetooth.BluetoothAdapter.getDefaultAdapter() }.getOrNull() }
    var btOn by remember { mutableStateOf(runCatching { btAdapter?.isEnabled == true }.getOrDefault(false)) }
    var brightness by remember { mutableStateOf(readScreenBrightness(ctx)) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        while (true) {
            btOn = runCatching { btAdapter?.isEnabled == true }.getOrDefault(btOn)
            brightness = readScreenBrightness(ctx)
            kotlinx.coroutines.delay(1500)
        }
    }
    fun setBrightness(v: Int) {
        val n = v.coerceIn(10, 255)
        brightness = n
        scope.launch { runCatching { c.adb.shell("settings put system screen_brightness $n") } }
    }
    fun toggleBluetooth() {
        val adapter = btAdapter ?: return
        btOn = !btOn
        runCatching { if (btOn) adapter.enable() else adapter.disable() }
    }

    val gridPreset = GridPreset.fromId(c.prefs.quickGridSize)
    val cols = gridPreset.cols
    val rows = gridPreset.rows
    val stored = c.prefs.quickGrid
    val widgets = remember(stored, cols, rows) {
        val base = if (stored != null) parseGrid(stored, cols, rows, ::quickWidgetType)
        else rescaleGrid(parseGrid(DEFAULT_QUICK_GRID, GRID_COLS, GRID_ROWS, ::quickWidgetType), GRID_COLS, GRID_ROWS, cols, rows)
        base.ifEmpty { rescaleGrid(parseGrid(DEFAULT_QUICK_GRID, GRID_COLS, GRID_ROWS, ::quickWidgetType), GRID_COLS, GRID_ROWS, cols, rows) }
    }

    var picker by remember { mutableStateOf(false) }
    var optionsFor by remember { mutableStateOf<Int?>(null) }

    fun save(list: List<WidgetSpec>) {
        val s = serializeGrid(list)
        c.prefs.quickGrid = s
        c.prefs.quickGridBase = s
        c.prefs.quickGridBaseSize = gridPreset.id
    }

    fun switchGridSize(next: GridPreset) {
        val sw = switchGridLayout(widgets, gridPreset, next, c.prefs.quickGridBase, c.prefs.quickGridBaseSize, ::quickWidgetType)
        c.prefs.quickGridBase = sw.base
        c.prefs.quickGridBaseSize = sw.baseSize
        c.prefs.quickGridSize = next.id
        c.prefs.quickGrid = serializeGrid(sw.widgets)
    }

    val scaledPresets = remember(cols, rows) {
        QUICK_LAYOUT_PRESETS.map { (name, raw) ->
            name to rescaleGrid(parseGrid(raw, GRID_COLS, GRID_ROWS, ::quickWidgetType), GRID_COLS, GRID_ROWS, cols, rows)
        }
    }

    val renderWidget: @Composable (WidgetSpec, Modifier, Boolean) -> Unit = { spec, m, preview ->
        when (spec.type) {
            "qc_toggles" -> QuickTogglesCard(
                car = car,
                spec = spec,
                btAvailable = btAdapter != null,
                btOn = btOn,
                onToggleBt = ::toggleBluetooth,
                accent = accent,
                modifier = m,
                preview = preview,
            )
            "qc_esc" -> QuickEscCard(car = car, modifier = m)
            "qc_driving" -> QuickDrivingFeelCard(car = car, modifier = m)
            "qc_battery_hold" -> QuickBatteryHoldCard(car = car, spec = spec, accent = accent, modifier = m)
            "qc_windows" -> WindowsControlCard(car = car, modifier = m, hidden = spec.hidden, compact = spec.h <= 2)
            "qc_brightness" -> QuickBrightnessCard(
                brightness = brightness,
                onStep = { setBrightness(brightness + it) },
                accent = accent,
                compact = spec.h <= 1,
                modifier = m,
            )
            else -> WidgetContent(
                spec = spec,
                car = car,
                speed = null,
                driving = false,
                onNavigate = go,
                m = m,
                preview = preview,
            )
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (editing) {
                EditBanner(
                    title = "Editing quick controls",
                    addLabel = "+ Add control",
                    onAdd = { picker = true },
                    onReset = { save(scaledPresets.first().second) },
                    onDone = { QuickEdit.editing.value = false },
                    layoutName = scaledPresets.firstOrNull { layoutKey(it.second) == layoutKey(widgets) }?.first ?: "Custom",
                    onNextLayout = {
                        val cur = scaledPresets.indexOfFirst { layoutKey(it.second) == layoutKey(widgets) }
                        save(scaledPresets[(cur + 1) % scaledPresets.size].second)
                    },
                    gridLabel = gridPreset.shortLabel,
                    onNextGridSize = { switchGridSize(GridPreset.next(gridPreset)) },
                )
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        com.sharkhome.launcher.ui.components.T("Quick controls", 30, FontWeight.Medium)
                        com.sharkhome.launcher.ui.components.T(
                            "Hold any card or tap Edit layout to rearrange, resize or add controls.",
                            14,
                            color = C.InkMuted,
                            maxLines = 1,
                        )
                    }
                    com.sharkhome.launcher.ui.components.DButton(
                        text = "Edit layout",
                        onClick = { QuickEdit.editing.value = true },
                        style = BtnStyle.Lightest,
                        height = 46.dp,
                        textSize = 15,
                    )
                    com.sharkhome.launcher.ui.components.DButton(
                        text = when {
                            adbBusy -> "Enabling USB Debugging…"
                            adbOn -> "USB Debugging · ON"
                            else -> "Turn on USB Debugging"
                        },
                        onClick = {
                            if (adbBusy) return@DButton
                            scope.launch {
                                adbBusy = true
                                val res = UsbDebugging.enable(ctx, c.adb)
                                adbOn = res.enabled
                                Toast.makeText(ctx, res.message, Toast.LENGTH_SHORT).show()
                                adbBusy = false
                            }
                        },
                        style = if (adbOn) BtnStyle.Lightest else BtnStyle.Primary,
                        selected = adbOn,
                        height = 46.dp,
                        textSize = 15,
                    )
                    com.sharkhome.launcher.ui.components.DButton(
                        text = "BYD ADB Screen",
                        onClick = {
                            if (!UsbDebugging.openBydAdbScreen(ctx)) {
                                Toast.makeText(ctx, "BYD ADB screen unavailable", Toast.LENGTH_SHORT).show()
                            }
                        },
                        style = BtnStyle.Lightest,
                        height = 46.dp,
                        textSize = 15,
                    )
                }
            }

            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val availW = this.maxWidth
                val availH = this.maxHeight
                if (availW >= 1000.dp) {
                    GridArea(
                        widgets = widgets,
                        editing = editing,
                        editingState = QuickEdit.editing,
                        width = availW,
                        height = availH,
                        cols = cols,
                        rows = rows,
                        typeLookup = ::quickWidgetType,
                        save = ::save,
                        onOptions = { optionsFor = it },
                        content = { spec, m -> renderWidget(spec, m, false) },
                    )
                } else {
                    NarrowList(
                        widgets = widgets,
                        editing = editing,
                        editingState = QuickEdit.editing,
                        typeLookup = ::quickWidgetType,
                        save = ::save,
                        onOptions = { optionsFor = it },
                        content = { spec, m -> renderWidget(spec, m, false) },
                    )
                }
            }
        }

        if (picker) {
            WidgetPicker(
                car = car,
                present = widgets.map { it.type }.toSet(),
                onPick = { t ->
                    val spot = placeWidget(widgets, t, cols, rows)
                    if (spot == null) {
                        Toast.makeText(ctx, "No room for ${t.title}: make a card smaller or remove one first", Toast.LENGTH_LONG).show()
                    } else {
                        save(widgets + spot)
                    }
                    picker = false
                },
                onClose = { picker = false },
                types = QUICK_WIDGET_TYPES,
                title = "Add a control",
                addedText = "Already on Quick controls",
                previewContent = { spec, m -> renderWidget(spec, m, true) },
            )
        }

        optionsFor?.let { idx ->
            val spec = widgets.getOrNull(idx)
            if (spec == null) {
                optionsFor = null
            } else {
                WidgetOptions(
                    spec = spec,
                    typeLookup = ::quickWidgetType,
                    onChange = { updated -> save(widgets.toMutableList().apply { this[idx] = updated }) },
                    onRemove = { save(widgets.toMutableList().apply { removeAt(idx) }); optionsFor = null },
                    onClose = { optionsFor = null },
                    onOpenHaSettings = { optionsFor = null; go(Screen.HOME_ASSISTANT) },
                )
            }
        }
    }
}

@Composable
private fun QuickTogglesCard(
    car: com.sharkhome.launcher.ui.components.Car,
    spec: WidgetSpec,
    btAvailable: Boolean,
    btOn: Boolean,
    onToggleBt: () -> Unit,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    preview: Boolean = false,
) {
    val ctx = LocalContext.current
    val allCarTiles =(QUICK_TILES.filter { it.id != "regen" } + MORE_TILES)
        .filter { spec.shows(it.id) && (preview || car.available(it.key) || it.id == "esc") }
        .map { t ->
            val isEsc = t.id == "esc"
            val on = t.isOn(car)
            ControlTile(
                label = t.label,
                icon = t.icon,
                on = on,
                alertWhenOff = isEsc && car.label("chassis.stability") == "off",
                onClick = { if (!preview) tapQuickTile(t, car, ctx) },
            )
        }
    val btTile = if (spec.shows("bluetooth") && (btAvailable || preview)) {
        listOf(
            ControlTile(
                label = "Bluetooth",
                icon = com.sharkhome.launcher.ui.components.Ic.Bluetooth,
                on = btOn,
                onClick = { if (!preview) onToggleBt() },
            ),
        )
    } else emptyList()
    val tiles = allCarTiles + btTile

    if (tiles.isEmpty()) {
        com.sharkhome.launcher.ui.components.DCard(modifier, padding = 16.dp) {
            com.sharkhome.launcher.ui.components.T("No toggles selected — tap ⚙ Options in Edit layout.", 16, color = C.InkMuted)
        }
        return
    }

    BoxWithConstraints(modifier) {
        val availH = this.maxHeight
        val targetRows = when {
            availH < 140.dp -> 1
            tiles.size <= 7 -> 1
            availH < 290.dp -> 2
            else -> 3
        }
        val perRow = ((tiles.size + targetRows - 1) / targetRows).coerceIn(2, 8)
        val rows = tiles.chunked(perRow)
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            rows.forEach { row ->
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { t ->
                        val bg = when {
                            t.alertWhenOff -> C.Alert
                            t.on -> accent
                            else -> C.SurfaceCard
                        }
                        val borderCol = when {
                            t.alertWhenOff -> C.Alert
                            t.on -> accent
                            else -> C.Line
                        }
                        val fg = if (t.on || t.alertWhenOff) androidx.compose.ui.graphics.Color.White else C.Ink
                        Column(
                            Modifier.weight(1f).fillMaxHeight().clip(com.sharkhome.launcher.ui.components.Radius4)
                                .background(bg)
                                .border(1.dp, borderCol, com.sharkhome.launcher.ui.components.Radius4)
                                .clickable { t.onClick() }
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                com.sharkhome.launcher.ui.components.DsIcon(t.icon, if (t.on || t.alertWhenOff) fg else C.InkSecondary, 28.dp)
                                Box(Modifier.weight(1f))
                                com.sharkhome.launcher.ui.components.T(
                                    if (t.on) "ON" else "OFF",
                                    12,
                                    FontWeight.SemiBold,
                                    if (t.on || t.alertWhenOff) fg else C.InkMuted,
                                )
                            }
                            com.sharkhome.launcher.ui.components.T(t.label, 16, FontWeight.SemiBold, color = fg, maxLines = 1)
                        }
                    }
                    repeat((perRow - row.size).coerceAtLeast(0)) { Box(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun QuickEscCard(car: com.sharkhome.launcher.ui.components.Car, modifier: Modifier = Modifier) {
    val raw = car.label("chassis.stability")
    val isOff = raw == "off"
    val isOn = raw == "on"
    val accent = LocalAccent.current
    val ctx = LocalContext.current
    val bg = if (isOff) C.Alert else C.SurfaceCard
    val fg = if (isOff) androidx.compose.ui.graphics.Color.White else C.Ink
    Column(
        modifier
            .clip(com.sharkhome.launcher.ui.components.Radius4)
            .background(bg)
            .border(1.dp, if (isOff) C.Alert else C.Line, com.sharkhome.launcher.ui.components.Radius4)
            .clickable { EscConfirm.set(car, ctx, on = isOff) }
            .padding(18.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            com.sharkhome.launcher.ui.components.DsIcon(
                com.sharkhome.launcher.ui.components.Ic.Shield,
                if (isOff) fg else accent,
                30.dp,
            )
            com.sharkhome.launcher.ui.components.T("ESC", 22, FontWeight.SemiBold, fg, modifier = Modifier.weight(1f))
            com.sharkhome.launcher.ui.components.T(
                when {
                    isOff -> "OFF"
                    isOn -> "ON"
                    else -> "—"
                },
                15,
                FontWeight.Bold,
                if (isOff) fg else if (isOn) accent else C.InkMuted,
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            com.sharkhome.launcher.ui.components.T(
                if (isOff) "Stability control disabled" else "Electronic Stability Control",
                16,
                FontWeight.Medium,
                fg,
                maxLines = 1,
            )
            com.sharkhome.launcher.ui.components.T(
                if (isOff) "Tap to re-enable ESC" else "Tap twice to turn off for sand / mud",
                13,
                color = if (isOff) fg.copy(alpha = 0.85f) else C.InkMuted,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun QuickDrivingFeelCard(car: com.sharkhome.launcher.ui.components.Car, modifier: Modifier = Modifier) {
    com.sharkhome.launcher.ui.components.DCard(modifier, padding = 18.dp, spacing = 8.dp) {
        com.sharkhome.launcher.ui.components.T("Driving feel", 22, FontWeight.SemiBold)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.SpaceEvenly) {
            QuickModeRow(
                com.sharkhome.launcher.ui.components.Ic.Regen,
                "Regenerative braking",
                "Energy recovery when you lift off",
                listOf("Standard", "High"),
                car.label("drive.regenLevel"),
            ) { car.setLabel("drive.regenLevel", it) }
            QuickModeRow(
                com.sharkhome.launcher.ui.components.Ic.BrakeFeel,
                "Brake pedal feel",
                "Booster response",
                listOf("Comfort", "Sport"),
                car.label("chassis.brakeFeel"),
            ) { car.setLabel("chassis.brakeFeel", it) }
            QuickModeRow(
                com.sharkhome.launcher.ui.components.Ic.SteeringWheel,
                "Steering assist",
                "Steering weight",
                listOf("Comfort", "Sport"),
                car.label("chassis.steerFeel"),
            ) { car.setLabel("chassis.steerFeel", it) }
        }
    }
}

@Composable
private fun QuickBatteryHoldCard(
    car: com.sharkhome.launcher.ui.components.Car,
    spec: WidgetSpec,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    com.sharkhome.launcher.ui.components.DCard(modifier, padding = 14.dp, spacing = 6.dp) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            com.sharkhome.launcher.ui.components.DsIcon(com.sharkhome.launcher.ui.components.Ic.SocHold, accent, 24.dp)
            Column(Modifier.weight(1f)) {
                com.sharkhome.launcher.ui.components.T("Battery hold target", 20, FontWeight.SemiBold)
                com.sharkhome.launcher.ui.components.T("Charge kept in HEV mode (25–70 %)", 12, color = C.InkMuted, maxLines = 1)
            }
            if (car.available("energy.socSave")) {
                val on = car.on("energy.socSave")
                com.sharkhome.launcher.ui.components.DButton(
                    if (on) "Hold · ON" else "Hold · OFF",
                    { car.toggle("energy.socSave") },
                    selected = on,
                    height = 40.dp,
                    textSize = 14,
                )
            }
        }
        val target = car.n("energy.socTarget")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            com.sharkhome.launcher.ui.components.ChevronButton(
                com.sharkhome.launcher.ui.components.Ic.Minus,
                "Lower target",
                { target?.let { car.set("energy.socTarget", (it - 5).coerceIn(25.0, 70.0)) } },
                size = 42.dp,
                iconSize = 20.dp,
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                com.sharkhome.launcher.ui.components.T(target?.let { "${it.toInt()} %" } ?: "—", 32, FontWeight.Light, lineHeight = 36)
            }
            com.sharkhome.launcher.ui.components.ChevronButton(
                com.sharkhome.launcher.ui.components.Ic.Plus,
                "Raise target",
                { target?.let { car.set("energy.socTarget", (it + 5).coerceIn(25.0, 70.0)) } },
                size = 42.dp,
                iconSize = 20.dp,
            )
        }
        com.sharkhome.launcher.ui.components.ThinBar(target?.let { (it / 100).toFloat() }, color = accent, height = 5.dp)
        if (spec.shows("stats") && spec.h >= 3) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                com.sharkhome.launcher.ui.components.LabelValue("Driving", car.n("energy.drivePct50km").fmt(0, " %"), Modifier.weight(1f), valueSize = 16, labelSize = 11)
                com.sharkhome.launcher.ui.components.LabelValue("A/C", car.n("energy.acPct50km").fmt(0, " %"), Modifier.weight(1f), valueSize = 16, labelSize = 11)
                com.sharkhome.launcher.ui.components.LabelValue("Other", car.n("energy.auxPct50km").fmt(0, " %"), Modifier.weight(1f), valueSize = 16, labelSize = 11)
            }
            com.sharkhome.launcher.ui.components.Hairline()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                com.sharkhome.launcher.ui.components.LabelValue("HV battery", car.n("vehicle.batteryPct").fmt(0, " %"), Modifier.weight(1f), valueSize = 16, labelSize = 11)
                com.sharkhome.launcher.ui.components.LabelValue("12V", car.n("battery.voltage").fmt(1, " V"), Modifier.weight(1f), valueSize = 16, labelSize = 11)
                com.sharkhome.launcher.ui.components.LabelValue("Health", car.n("vehicle.batteryHealth").fmt(0, " %"), Modifier.weight(1f), valueSize = 16, labelSize = 11)
            }
        }
    }
}

@Composable
private fun QuickBrightnessCard(
    brightness: Int,
    onStep: (Int) -> Unit,
    accent: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    com.sharkhome.launcher.ui.components.DCard(
        modifier,
        padding = if (compact) 14.dp else 18.dp,
        spacing = if (compact) 6.dp else 12.dp,
    ) {
        if (!compact) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                com.sharkhome.launcher.ui.components.DsIcon(com.sharkhome.launcher.ui.components.Ic.Brightness, accent, 24.dp)
                com.sharkhome.launcher.ui.components.T("Screen brightness", 21, FontWeight.SemiBold, maxLines = 1)
            }
        }
        Row(
            Modifier.weight(1f).fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            com.sharkhome.launcher.ui.components.ChevronButton(
                com.sharkhome.launcher.ui.components.Ic.Minus,
                "Dimmer",
                { onStep(-15) },
                size = if (compact) 46.dp else 56.dp,
                iconSize = 22.dp,
            )
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                com.sharkhome.launcher.ui.components.T("${(brightness * 100 / 255)} %", if (compact) 30 else 38, FontWeight.Light, lineHeight = 44)
            }
            com.sharkhome.launcher.ui.components.ChevronButton(
                com.sharkhome.launcher.ui.components.Ic.Plus,
                "Brighter",
                { onStep(15) },
                size = if (compact) 46.dp else 56.dp,
                iconSize = 22.dp,
            )
        }
        com.sharkhome.launcher.ui.components.ThinBar(brightness / 255f, color = accent, height = 6.dp)
    }
}

private fun readScreenBrightness(ctx: android.content.Context): Int =
    runCatching { android.provider.Settings.System.getInt(ctx.contentResolver, "screen_brightness") }.getOrDefault(128)

/** One tile on the Quick controls screen (a car signal or an Android setting). */
private data class ControlTile(
    val label: String,
    val icon: com.sharkhome.launcher.ui.components.Ic,
    val on: Boolean,
    val alertWhenOff: Boolean = false,
    val onClick: () -> Unit,
)

private fun carToggle(id: String, label: String, icon: com.sharkhome.launcher.ui.components.Ic, key: String) =
    QuickTile(id, label, icon, key, { it.on(key) }, { it.toggle(key) })

/** Additional Quick controls toggles whose read and write were both confirmed on the car (see CHANGELOG v0.6.774). */
private val MORE_TILES = listOf(
    carToggle("closelock", "Close on Lock", com.sharkhome.launcher.ui.components.Ic.Window, "locks.lockCloseWindows"),
    carToggle("closerain", "Close in Rain", com.sharkhome.launcher.ui.components.Ic.Rain, "locks.rainCloseWindows"),
    carToggle("wiper", "Auto Wiper", com.sharkhome.launcher.ui.components.Ic.Wiper, "vehicle.autoWiper"),
    carToggle("courtesy", "Courtesy Light", com.sharkhome.launcher.ui.components.Ic.Headlight, "light.courtesyLight"),
    carToggle("autolock", "Auto Lock", com.sharkhome.launcher.ui.components.Ic.Lock, "locks.autoLock"),
    carToggle("reardemist", "Rear Demist", com.sharkhome.launcher.ui.components.Ic.RearDemist, "climate.defrostRear"),
)

private fun launchBydPackage(ctx: android.content.Context, label: String, pkg: String) {
    val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)
    if (intent == null) {
        Toast.makeText(ctx, "$label isn't available on this unit", Toast.LENGTH_SHORT).show()
        return
    }
    runCatching { ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { Toast.makeText(ctx, "Couldn't open $label", Toast.LENGTH_SHORT).show() }
}

/**
 * BYD settings tab (Controls › BYD settings): verified read/write BYD vehicle settings and HUD tuning.
 * Every control shown here passed live read-back confirmation (confirmed=true) on the Shark 6.
 */
@Composable
fun BydSettingsScreen() {
    val ctx = LocalContext.current
    val c = ctx.container
    val car = com.sharkhome.launcher.ui.components.rememberCar()
    val lastWrite by c.vehicle.lastWrite.collectAsState()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                com.sharkhome.launcher.ui.components.T("BYD settings", 32, FontWeight.Medium)
                com.sharkhome.launcher.ui.components.T("Direct controls verified against the Shark 6 ECU. Changes are read back from the car.", 15, color = C.InkMuted)
            }
            lastWrite?.let { w ->
                com.sharkhome.launcher.ui.components.T(
                    if (w.confirmed) "Confirmed by car" else w.message,
                    15,
                    FontWeight.Medium,
                    if (w.confirmed) C.Ok else C.InkSecondary,
                )
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            // Left column: Drive/Energy Memory + Locks, Windows, Wipers & Lights
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                com.sharkhome.launcher.ui.components.DCard(Modifier.fillMaxWidth(), spacing = 12.dp) {
                    com.sharkhome.launcher.ui.components.Eyebrow("Drive & energy memory")
                    BydSwitchRow(
                        title = "SAVE mode memory",
                        subtitle = "Keep SOC hold state across restarts",
                        car = car,
                        key = "energy.saveMemory",
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydSwitchRow(
                        title = "SPORT mode memory",
                        subtitle = "Keep Sport drive mode across restarts",
                        car = car,
                        key = "energy.sportMemory",
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            com.sharkhome.launcher.ui.components.T("Smart / scheduled charging", 18, FontWeight.Medium)
                            com.sharkhome.launcher.ui.components.T("Set charge windows and target SOC in BYD Smart Charging", 14, color = C.InkMuted)
                        }
                        com.sharkhome.launcher.ui.components.DButton(
                            "Open Smart Charging",
                            { launchBydPackage(ctx, "Smart Charging", "com.byd.smarttravel") },
                            height = 48.dp,
                            textSize = 15,
                        )
                    }
                }

                com.sharkhome.launcher.ui.components.DCard(Modifier.fillMaxWidth(), spacing = 12.dp) {
                    com.sharkhome.launcher.ui.components.Eyebrow("Locks, windows & wipers")
                    BydSwitchRow(
                        title = "Auto lock while driving",
                        subtitle = "Lock doors automatically at speed",
                        car = car,
                        key = "locks.autoLock",
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydSwitchRow(
                        title = "Auto close windows in rain",
                        subtitle = "Raise windows automatically when rain is detected",
                        car = car,
                        key = "locks.rainCloseWindows",
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydSwitchRow(
                        title = "Auto close windows on lock",
                        subtitle = "Close open windows automatically after locking the car",
                        car = car,
                        key = "locks.lockCloseWindows",
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydSwitchRow(
                        title = "Auto rain wiper",
                        subtitle = "Automatic front wiper rain sensing",
                        car = car,
                        key = "vehicle.autoWiper",
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydSwitchRow(
                        title = "Intelligent courtesy light",
                        subtitle = "Welcome lighting when approaching or unlocking",
                        car = car,
                        key = "light.courtesyLight",
                    )
                }
            }

            // Right column: Head-Up Display (HUD)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                com.sharkhome.launcher.ui.components.DCard(Modifier.fillMaxWidth(), spacing = 12.dp) {
                    com.sharkhome.launcher.ui.components.Eyebrow("Head-up display (HUD)")
                    BydSwitchRow(
                        title = "HUD master",
                        subtitle = "Windshield head-up projection",
                        car = car,
                        key = "advanced.hud",
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydSwitchRow(
                        title = "Snow mode",
                        subtitle = "High-contrast blue/orange HUD palette",
                        car = car,
                        key = "advanced.hudSnow",
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydStepperRow(
                        title = "Height",
                        subtitle = "Vertical projection position (−10 to +10)",
                        value = car.n("hud.height"),
                        min = -10.0,
                        max = 10.0,
                        format = { v -> val i = v.toInt(); if (i > 0) "+$i" else "$i" },
                        onStep = { car.set("hud.height", it) },
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydStepperRow(
                        title = "Brightness",
                        subtitle = "Display luminance level (1 to 11)",
                        value = car.n("hud.brightness"),
                        min = 1.0,
                        max = 11.0,
                        format = { v -> "${v.toInt()}" },
                        onStep = { car.set("hud.brightness", it) },
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydStepperRow(
                        title = "Angle",
                        subtitle = "Horizon tilt adjustment (−5° to +5°)",
                        value = car.n("hud.angle"),
                        min = -5.0,
                        max = 5.0,
                        format = { v -> val i = v.toInt(); if (i > 0) "+${i}°" else "${i}°" },
                        onStep = { car.set("hud.angle", it) },
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydSwitchRow(
                        title = "Show ADAS info on HUD",
                        subtitle = "Lane keeping, cruise & driver-assist graphics",
                        car = car,
                        key = "hud.adas",
                    )
                    com.sharkhome.launcher.ui.components.Hairline()
                    BydSwitchRow(
                        title = "Show navigation on HUD",
                        subtitle = "Turn-by-turn navigation prompts",
                        car = car,
                        key = "hud.navi",
                    )
                }
            }
        }
    }
}

@Composable
private fun BydSwitchRow(
    title: String,
    subtitle: String,
    car: com.sharkhome.launcher.ui.components.Car,
    key: String,
) {
    val available = car.available(key)
    val on = car.on(key)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            com.sharkhome.launcher.ui.components.T(title, 18, FontWeight.Medium)
            com.sharkhome.launcher.ui.components.T(if (available) subtitle else "Not reported by this unit", 14, color = C.InkMuted)
        }
        com.sharkhome.launcher.ui.components.T(
            if (!available) "—" else if (on) "ON" else "OFF",
            14,
            FontWeight.SemiBold,
            if (!available) C.InkSubtle else if (on) LocalAccent.current else C.InkMuted,
        )
        com.sharkhome.launcher.ui.components.PillSwitch(on, {
            if (available) car.setLabel(key, if (it) "on" else "off")
        })
    }
}

@Composable
private fun BydStepperRow(
    title: String,
    subtitle: String,
    value: Double?,
    min: Double,
    max: Double,
    format: (Double) -> String,
    onStep: (Double) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            com.sharkhome.launcher.ui.components.T(title, 18, FontWeight.Medium)
            com.sharkhome.launcher.ui.components.T(subtitle, 14, color = C.InkMuted)
        }
        com.sharkhome.launcher.ui.components.ChevronButton(
            com.sharkhome.launcher.ui.components.Ic.Minus,
            "Decrease $title",
            { value?.let { onStep((it - 1.0).coerceIn(min, max)) } },
            size = 48.dp,
            iconSize = 20.dp,
        )
        Box(Modifier.width(72.dp), contentAlignment = Alignment.Center) {
            com.sharkhome.launcher.ui.components.T(
                value?.let(format) ?: "—",
                22,
                FontWeight.SemiBold,
                if (value == null) C.InkSubtle else C.Ink,
            )
        }
        com.sharkhome.launcher.ui.components.ChevronButton(
            com.sharkhome.launcher.ui.components.Ic.Plus,
            "Increase $title",
            { value?.let { onStep((it + 1.0).coerceIn(min, max)) } },
            size = 48.dp,
            iconSize = 20.dp,
        )
    }
}

@Composable
private fun QuickModeRow(
    icon: com.sharkhome.launcher.ui.components.Ic,
    label: String,
    subtitle: String,
    options: List<String>,
    current: String?,
    onSelect: (String) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        com.sharkhome.launcher.ui.components.DsIcon(icon, C.InkSecondary, 28.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            com.sharkhome.launcher.ui.components.T(label, 18, FontWeight.Medium)
            com.sharkhome.launcher.ui.components.T(subtitle, 14, color = C.InkMuted)
        }
        com.sharkhome.launcher.ui.components.LineSegmented(
            options = options,
            selected = options.indexOf(current).takeIf { it >= 0 },
            onSelect = { onSelect(options[it]) },
            modifier = Modifier.width(300.dp),
            height = 52.dp,
        )
    }
}

@Composable
private fun SettingCard(
    title: String,
    status: String,
    statusMuted: Boolean,
    note: String?,
    remembered: Boolean,
    onRemember: (Boolean) -> Unit,
    buttons: List<Triple<String, Boolean, () -> Unit>>,
    modifier: Modifier,
) {
    Panel(modifier, spacing = 12.dp) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Txt(title, 20, FontWeight.Medium)
                Txt(status, 16, color = C.Text2)
            }
            Checkbox("Remember at startup", remembered, onRemember)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            buttons.forEach { (label, active, onClick) ->
                // The selected option is always in the accent colour, "Off" included: a grey "selected Off" looked
                // the same as an unselected button in the dark theme (owner, 20 Nov 2026).
                val bg = if (active) LocalAccent.current else C.P.btnLightest
                Box(
                    Modifier.weight(1f).height(60.dp).clip(Shape10)
                        .background(bg)
                        .clickable { onClick() },
                    contentAlignment = Alignment.Center,
                ) { Txt(label, 18, if (active) FontWeight.Medium else FontWeight.Normal, if (active) androidx.compose.ui.graphics.Color.White else C.Text3) }
            }
        }
        if (note != null) Txt(note, 14, color = C.Text2)
    }
}

@Composable
private fun Checkbox(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.height(52.dp).clip(Shape10).clickable { onChange(!on) }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier.size(24.dp).clip(Shape10).background(if (on) LocalAccent.current else C.Seg).border(1.dp, C.Text2, Shape10),
            contentAlignment = Alignment.Center,
        ) { if (on) Icon(Icons.Rounded.Check, null, tint = C.OnAccent, modifier = Modifier.size(18.dp)) }
        Txt(label, 15)
    }
}

@Composable
private fun CheckRow(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp).clickable { onChange(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Txt(label, 17, modifier = Modifier.weight(1f))
        Box(Modifier.width(52.dp).height(28.dp).clip(Shape10).background(if (on) LocalAccent.current else C.Raised), contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) {
            Box(Modifier.padding(3.dp).size(22.dp).clip(Shape10).background(androidx.compose.ui.graphics.Color.White))
        }
    }
}

/**
 * Traffic Sign Recognition, built from the same pieces as the other startup cards (title, status, Remember at startup,
 * big Off / On buttons) with the three speed-limit options (always remembered at start-up) as switches in a row underneath.
 */
@Composable
private fun TrafficSignPanel(
    items: List<StartupMemory.Item>,
    currentOf: (String) -> String?,
    statusOf: (String) -> String,
    onSet: (String, String) -> Unit,
    onInit: () -> Unit,
    masterRemembered: Boolean,
    onMasterRemember: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.compose.runtime.LaunchedEffect(Unit) { onInit() }
    val master = items.first()
    val masterOff = currentOf(master.key) == "off"
    Panel(modifier, spacing = 12.dp) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Txt("Traffic Sign Recognition", 20, FontWeight.Medium)
                Txt(statusOf(master.key), 16, color = C.Text2)
            }
            Checkbox("Remember at startup", masterRemembered, onMasterRemember)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            master.options.forEach { opt ->
                val active = currentOf(master.key) == opt
                Box(
                    Modifier.weight(1f).height(60.dp).clip(Shape10)
                        .background(if (active) LocalAccent.current else C.P.btnLightest)
                        .clickable { onSet(master.key, opt) },
                    contentAlignment = Alignment.Center,
                ) { Txt(opt.replaceFirstChar { it.uppercase() }, 18, if (active) FontWeight.Medium else FontWeight.Normal, if (active) androidx.compose.ui.graphics.Color.White else C.Text3) }
            }
        }
        // The three speed-limit options; greyed while Traffic Sign Recognition itself is off.
        Row(
            Modifier.fillMaxWidth().let { if (masterOff) it.alpha(0.5f) else it },
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items.drop(1).forEach { item ->
                val on = currentOf(item.key) == "on"
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Txt(item.title.removePrefix("Intelligent "), 14, modifier = Modifier.weight(1f), maxLines = 2)
                    com.sharkhome.launcher.ui.components.PillSwitch(on, { onSet(item.key, if (it) "on" else "off") })
                }
            }
        }
    }
}