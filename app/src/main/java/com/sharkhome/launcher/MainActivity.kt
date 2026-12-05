package com.sharkhome.launcher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import com.sharkhome.launcher.ui.C
import com.sharkhome.launcher.ui.DesignCanvas
import com.sharkhome.launcher.ui.SharkTheme
import com.sharkhome.launcher.ui.components.NavRail
import com.sharkhome.launcher.ui.components.SideDrawer
import com.sharkhome.launcher.ui.components.prefsTick
import com.sharkhome.launcher.ui.components.rememberCar
import com.sharkhome.launcher.ui.components.rememberClock
import com.sharkhome.launcher.ui.components.StatusHeader
import com.sharkhome.launcher.ui.screens.AppsScreen
import com.sharkhome.launcher.ui.screens.ClimateScreen
import com.sharkhome.launcher.ui.screens.DashboardScreen
import com.sharkhome.launcher.ui.screens.ExplorerScreen
import com.sharkhome.launcher.ui.screens.OffRoadScreen
import com.sharkhome.launcher.ui.screens.QuickSettingsScreen
import com.sharkhome.launcher.ui.screens.CarScreen
import com.sharkhome.launcher.ui.screens.ControlsScreen
import com.sharkhome.launcher.ui.screens.DashCamScreen
import com.sharkhome.launcher.ui.screens.HaEntityDetailModal
import com.sharkhome.launcher.ui.screens.HomeAssistantTabScreen
import com.sharkhome.launcher.ui.screens.SettingsScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

enum class Screen { DASHBOARD, CLIMATE, APPS, VEHICLE, DASHCAM, OFFROAD, GAUGES, CLUSTER, CAMP, ADVANCED_SETTINGS, QUICK_SETTINGS, EXPLORER, INSTALL, UTILITIES, SETTINGS, HOME_ASSISTANT, HA_TAB }

/**
 * Every dangerous permission the app declares in its manifest that isn't granted yet. On this head unit the
 * standard Settings permission pages are stubbed out, but the runtime "Allow" dialog (com.android.permissioncontroller)
 * works, so requesting these is the one grant path that needs neither adb nor a PC — the point of the USB install for
 * owners who can't enable adb. "normal" permissions (all the BYDAUTO_* car signals) are granted at install and skipped;
 * pure "signature" ones can't be granted this way and are skipped too.
 */
private fun android.content.Context.ungrantedDangerousPermissions(): Array<String> {
    val pm = packageManager
    val requested = runCatching {
        pm.getPackageInfo(packageName, android.content.pm.PackageManager.GET_PERMISSIONS).requestedPermissions
    }.getOrNull() ?: return emptyArray()
    return requested.filter { name ->
        val info = runCatching { pm.getPermissionInfo(name, 0) }.getOrNull() ?: return@filter false
        info.protection == android.content.pm.PermissionInfo.PROTECTION_DANGEROUS &&
            checkSelfPermission(name) != android.content.pm.PackageManager.PERMISSION_GRANTED
    }.toTypedArray()
}

class MainActivity : ComponentActivity() {

    /** Bumped when the Home button is pressed while we're already in front. */
    private val homePresses = MutableStateFlow(0)

    /** Bumped when launched with `--es open "<route>"` (e.g. via ADB testing). */
    private val openRoute = MutableStateFlow<Pair<Int, String>?>(null)

    private fun handleRouteIntent(intent: Intent?) {
        val route = intent?.getStringExtra(EXTRA_OPEN)?.trim()?.takeIf { it.isNotEmpty() } ?: return
        openRoute.value = ((openRoute.value?.first ?: 0) + 1) to route
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyImmersiveMode()
        handleRouteIntent(intent)
        val c = container
        c.vehicle.uiVisible = true // before start(), so the first seconds poll at full speed
        c.vehicle.start()
        c.audio.initEq()
        c.media.start()
        c.homeAssistant.uiVisible = true
        c.homeAssistant.start()
        setContent { App(homePresses, openRoute, ::applyImmersiveMode) }
    }

    override fun onResume() {
        super.onResume()
        applyImmersiveMode()
        val c = container
        c.media.start()
        c.audio.refresh()
        c.motion.start()
        c.updater.checkIfStale()
        lifecycleScope.launch { c.apps.refresh() }
    }

    override fun onStart() {
        super.onStart()
        val c = container
        c.vehicle.uiVisible = true
        c.media.uiVisible = true
        c.homeAssistant.uiVisible = true
    }

    /** Not visible any more (another app is in front): stop GPS/sensors and the fast polling until we're back. */
    override fun onStop() {
        val c = container
        c.vehicle.uiVisible = false
        c.media.uiVisible = false
        c.homeAssistant.uiVisible = false
        c.motion.stop()
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveMode()
    }

    fun applyImmersiveMode(fullScreen: Boolean = container.prefs.fullScreenMode) {
        val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
        if (!fullScreen) {
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, true)
            controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = android.view.View.SYSTEM_UI_FLAG_VISIBLE
            return
        }
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) homePresses.value = homePresses.value + 1
        handleRouteIntent(intent)
    }

    companion object {
        const val EXTRA_OPEN = "open"
    }
}

@Composable
private fun App(
    homePresses: MutableStateFlow<Int>,
    openRoute: MutableStateFlow<Pair<Int, String>?>,
    onFullScreenChanged: (Boolean) -> Unit,
) {
    val c = LocalContext.current.container
    val tick = prefsTick()
    val defaultScreen = Screen.DASHBOARD
    var screen by rememberSaveable { mutableStateOf(defaultScreen) }
    var drawerOpen by remember { mutableStateOf(false) }
    var panelOpen by remember { mutableStateOf(false) }
    var controlsTab by rememberSaveable { mutableStateOf(0) }
    var driveTab by rememberSaveable { mutableStateOf(0) }
    var clusterTab by rememberSaveable { mutableStateOf(0) }
    var settingsTab by rememberSaveable { mutableStateOf(0) }
    var routeNonce by remember { mutableStateOf(0) }
    var haDetailEntityId by remember { mutableStateOf<String?>(null) }
    val home by homePresses.collectAsState()
    val routeEvent by openRoute.collectAsState()
    val haEntities by c.homeAssistant.entities.collectAsState()
    val haStatus by c.homeAssistant.status.collectAsState()

    LaunchedEffect(c.prefs.fullScreenMode) {
        onFullScreenChanged(c.prefs.fullScreenMode)
    }

    LaunchedEffect(home) {
        if (home > 0) {
            drawerOpen = false; panelOpen = false; haDetailEntityId = null
            com.sharkhome.launcher.ui.screens.HomeEdit.editing.value = false
            com.sharkhome.launcher.ui.screens.QuickEdit.editing.value = false
            screen = defaultScreen
        }
    }

    LaunchedEffect(routeEvent) {
        val route = routeEvent?.second?.lowercase() ?: return@LaunchedEffect
        drawerOpen = false
        panelOpen = false
        haDetailEntityId = null
        com.sharkhome.launcher.ui.screens.HomeEdit.editing.value = false
        com.sharkhome.launcher.ui.screens.QuickEdit.editing.value = false
        val parts = route.split(':', limit = 2)
        val head = parts[0]
        val arg = parts.getOrNull(1)
        when (head) {
            "home", "dashboard" -> screen = Screen.DASHBOARD
            "climate", "ac" -> screen = Screen.CLIMATE
            "controls", "quick" -> {
                controlsTab = when (arg) {
                    "1", "startup", "advanced" -> 1
                    "2", "byd", "settings" -> 2
                    else -> arg?.toIntOrNull()?.coerceIn(0, 2) ?: 0
                }
                screen = Screen.QUICK_SETTINGS
            }
            "advanced" -> { controlsTab = 1; screen = Screen.QUICK_SETTINGS }
            "byd" -> { controlsTab = 2; screen = Screen.QUICK_SETTINGS }
            "drive", "offroad" -> {
                driveTab = when (arg) {
                    "1", "towing", "tow" -> 1
                    "2", "gauges", "gauge" -> 2
                    "3", "cluster" -> 3
                    else -> arg?.toIntOrNull()?.coerceIn(0, 3) ?: 0
                }
                if (driveTab == 3) clusterTab = 0   // old "drive:3" links: Cluster is its own tab now
                screen = when (driveTab) {
                    2 -> Screen.GAUGES
                    3 -> Screen.CLUSTER
                    else -> Screen.OFFROAD
                }
            }
            "towing", "tow" -> { driveTab = 1; screen = Screen.OFFROAD }
            "gauges" -> { driveTab = 2; screen = Screen.GAUGES }
            "cluster" -> { clusterTab = if (arg == "1" || arg == "advanced") 1 else 0; screen = Screen.CLUSTER }
            "camp" -> screen = Screen.CAMP
            "apps" -> screen = Screen.APPS
            "car", "vehicle" -> screen = Screen.VEHICLE
            "dashcam" -> screen = Screen.DASHCAM
            "explorer" -> screen = Screen.EXPLORER
            "test" -> { settingsTab = 5; screen = Screen.SETTINGS }
            "ha", "homeassistant" -> { settingsTab = 7; screen = Screen.SETTINGS }
            "ha-tab", "hatab", "ha_tab", "home-assistant-tab" -> screen = Screen.HA_TAB
            "settings" -> {
                settingsTab = when (arg) {
                    "0", "display" -> 0
                    "1", "permissions", "adb" -> 1
                    "2", "install" -> 2
                    "3", "startup" -> 3
                    "4", "diagnostics", "diag" -> 4
                    "5", "test" -> 5
                    "6", "updates", "about" -> 6
                    "7", "ha", "homeassistant" -> 7
                    else -> arg?.toIntOrNull()?.coerceIn(0, 7) ?: 0
                }
                screen = Screen.SETTINGS
            }
            else -> return@LaunchedEffect
        }
        routeNonce++
        android.util.Log.e("SharkCar", "ADB_TEST open route=$route -> screen=$screen tabs=($controlsTab,$driveTab,$settingsTab)")
    }
    BackHandler(enabled = haDetailEntityId != null || screen != defaultScreen || drawerOpen || panelOpen) {
        if (haDetailEntityId != null) haDetailEntityId = null
        else if (panelOpen) panelOpen = false
        else if (drawerOpen) drawerOpen = false
        else screen = defaultScreen
    }

    val ctx = LocalContext.current
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { c.motion.start() }
    LaunchedEffect(Unit) {
        // One Allow-dialog round grants everything a USB install can get without adb or a PC: the BYDAUTO_* car
        // permissions are "normal" and already granted at install, so only the dangerous ones (location, phone
        // state, car energy…) are left, and those are exactly what this standard request shows a dialog for.
        val need = ctx.ungrantedDangerousPermissions()
        if (need.isNotEmpty()) permissions.launch(need)
    }

    val car = rememberCar()
    val uiNight = androidx.compose.ui.platform.LocalConfiguration.current.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK
    val hour = remember(rememberClock() / 600_000) { java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) }
    val dark = when (c.prefs.themeMode) {
        "dark", "shark" -> true
        "light" -> false
        // Auto: follow BYD's own light/dark theme, which BYD's system sets as Android's UI night mode. The instrument
        // cluster's day/night signal is only a fallback: it read "day" (1) while BYD was in dark mode (20 Nov 2026,
        // GitHub #8), so it must not override the theme the driver picked. Last resort: the time of day.
        else -> when (uiNight) {
            android.content.res.Configuration.UI_MODE_NIGHT_YES -> true
            android.content.res.Configuration.UI_MODE_NIGHT_NO -> false
            else -> car.label("display.dayNight")?.let { it == "night" } ?: (hour >= 19 || hour < 6)
        }
    }

    val go: (Screen) -> Unit = { target ->
        if (target != Screen.DASHBOARD) com.sharkhome.launcher.ui.screens.HomeEdit.editing.value = false
        if (target != Screen.QUICK_SETTINGS) com.sharkhome.launcher.ui.screens.QuickEdit.editing.value = false
        when (target) {
            Screen.OFFROAD -> { driveTab = 0; routeNonce++; screen = Screen.OFFROAD }
            Screen.GAUGES -> { driveTab = 2; routeNonce++; screen = Screen.GAUGES }
            Screen.CLUSTER -> { clusterTab = 0; routeNonce++; screen = Screen.CLUSTER }
            Screen.QUICK_SETTINGS -> { controlsTab = 0; routeNonce++; screen = Screen.QUICK_SETTINGS }
            Screen.ADVANCED_SETTINGS -> { controlsTab = 1; routeNonce++; screen = Screen.QUICK_SETTINGS }
            Screen.SETTINGS -> { settingsTab = 0; routeNonce++; screen = Screen.SETTINGS }
            Screen.UTILITIES -> { settingsTab = 1; routeNonce++; screen = Screen.SETTINGS }
            Screen.INSTALL -> { settingsTab = 2; routeNonce++; screen = Screen.SETTINGS }
            Screen.HOME_ASSISTANT -> { settingsTab = 7; routeNonce++; screen = Screen.SETTINGS }
            else -> screen = target
        }
    }

    val openUpdates: () -> Unit = {
        com.sharkhome.launcher.ui.screens.HomeEdit.editing.value = false
        com.sharkhome.launcher.ui.screens.QuickEdit.editing.value = false
        settingsTab = 6
        routeNonce++
        screen = Screen.SETTINGS
    }

    SharkTheme(accent = Color(c.prefs.accent), dark = dark, shark = c.prefs.themeMode == "shark") {
        DesignCanvas(com.sharkhome.launcher.ui.FontScales[c.prefs.fontSize]) {
            Column(Modifier.fillMaxSize().background(C.Surface)) {
                // BYD's own status bar is visible when not full screen, so ours would be a duplicate.
                if (c.prefs.fullScreenMode) StatusHeader(car, onOpenPanel = { panelOpen = true })
                com.sharkhome.launcher.ui.components.UpdateBanner(onOpenUpdates = openUpdates)
                val pos = c.prefs.navPosition
                val vertical = pos == "left" || pos == "right"
                // The left rail doubles as the page's left margin; every other position needs it added.
                val eff = if (c.prefs.sidebarHidden && !vertical) "left" else pos
                val content: @Composable (Modifier) -> Unit = { m ->
                    Box(m.padding(start = if (eff != "left") 24.dp else 0.dp)) {
                        when (screen) {
                            Screen.DASHBOARD -> DashboardScreen(
                                onNavigate = go,
                                haDetailOpen = haDetailEntityId != null,
                                onOpenHaDetail = { haDetailEntityId = it },
                            )
                            Screen.CLIMATE -> ClimateScreen(go)
                            Screen.QUICK_SETTINGS, Screen.ADVANCED_SETTINGS -> key(routeNonce) { ControlsScreen(go, controlsTab) }
                            Screen.APPS -> AppsScreen()
                            Screen.VEHICLE -> CarScreen()
                            Screen.DASHCAM -> DashCamScreen()
                            Screen.HA_TAB -> HomeAssistantTabScreen(
                                onOpenSettings = { go(Screen.HOME_ASSISTANT) },
                                onOpenEntityDetail = { haDetailEntityId = it },
                            )
                            Screen.SETTINGS, Screen.UTILITIES, Screen.INSTALL, Screen.HOME_ASSISTANT -> key(routeNonce) { SettingsScreen(go, settingsTab) }
                            Screen.OFFROAD, Screen.GAUGES -> key(routeNonce) { OffRoadScreen(initialTab = driveTab) }
                            Screen.CLUSTER -> key(routeNonce) { com.sharkhome.launcher.ui.screens.ClusterScreen(initialTab = clusterTab) }
                            Screen.CAMP -> com.sharkhome.launcher.ui.screens.CampScreen()
                            Screen.EXPLORER -> ExplorerScreen()
                        }
                    }
                }
                val uiScale = com.sharkhome.launcher.ui.UiScales[c.prefs.uiSize]
                val bar: @Composable () -> Unit = {
                    com.sharkhome.launcher.ui.UiScale(uiScale) {
                        if (c.prefs.sidebarHidden) {
                            if (vertical) com.sharkhome.launcher.ui.components.EdgeTab(onOpen = { drawerOpen = true }, right = pos == "right")
                            else com.sharkhome.launcher.ui.components.EdgeTab(onOpen = { drawerOpen = true })
                        } else {
                            NavRail(current = screen, onGo = go, onOpenDrawer = { drawerOpen = true }, position = pos)
                        }
                    }
                }
                // Hidden bar on top or bottom: just the pull tab on the left edge.
                when (eff) {
                    "top" -> Column(Modifier.weight(1f).fillMaxWidth()) { bar(); content(Modifier.weight(1f).fillMaxWidth()) }
                    "bottom" -> Column(Modifier.weight(1f).fillMaxWidth()) { content(Modifier.weight(1f).fillMaxWidth()); bar() }
                    "right" -> Row(Modifier.weight(1f).fillMaxWidth()) { content(Modifier.weight(1f).fillMaxHeight()); bar() }
                    else -> Row(Modifier.weight(1f).fillMaxWidth()) { bar(); content(Modifier.weight(1f).fillMaxHeight()) }
                }
            }
            com.sharkhome.launcher.ui.components.NotificationPanel(panelOpen && c.prefs.fullScreenMode, car) { panelOpen = false }
            com.sharkhome.launcher.ui.components.SupportPrompt()
            com.sharkhome.launcher.ui.screens.DashCamAskDialog()
            val gear = car.label("vehicle.gear")
            com.sharkhome.launcher.ui.components.UpdateAlertDialog(
                onOpenUpdates = openUpdates,
                driving = gear == "D" || gear == "R" || (car.n("vehicle.speedKmh") ?: 0.0) > 3.0,
            )
            com.sharkhome.launcher.ui.UiScale(com.sharkhome.launcher.ui.UiScales[c.prefs.uiSize]) {
            SideDrawer(
                open = drawerOpen,
                current = screen,
                onClose = { drawerOpen = false },
                onGo = { go(it); drawerOpen = false },
                onControlsTab = {
                    com.sharkhome.launcher.ui.screens.QuickEdit.editing.value = false
                    controlsTab = it; routeNonce++; screen = Screen.QUICK_SETTINGS; drawerOpen = false
                },
                onDriveTab = {
                    driveTab = it; routeNonce++
                    screen = when (it) {
                        2 -> Screen.GAUGES
                        3 -> Screen.CLUSTER
                        else -> Screen.OFFROAD
                    }
                    drawerOpen = false
                },
                onSettingsTab = { settingsTab = it; routeNonce++; screen = Screen.SETTINGS; drawerOpen = false },
                fromRight = c.prefs.navPosition == "right",
            )
            }
            // Camp's dark screen covers everything (drawer and dialogs too) until it's tapped.
            com.sharkhome.launcher.ui.screens.CampDarkScreen(onWake = { go(Screen.CAMP) })
            haDetailEntityId?.let { detailId ->
                val detailEntity = haEntities[detailId]
                if (detailEntity == null) {
                    haDetailEntityId = null
                } else {
                    HaEntityDetailModal(
                        entity = detailEntity,
                        busy = haStatus.busyEntityId == detailEntity.entityId,
                        onCallService = { call -> c.homeAssistant.callService(call) },
                        onClose = { haDetailEntityId = null },
                    )
                }
            }
        }
    }
}
