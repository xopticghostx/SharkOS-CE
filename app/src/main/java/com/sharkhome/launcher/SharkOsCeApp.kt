package com.sharkhome.launcher

import androidx.compose.ui.graphics.toArgb
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.sharkhome.launcher.apps.AppsRepository
import com.sharkhome.launcher.car.BydAutoBackend
import com.sharkhome.launcher.car.CarAdapterBackend
import com.sharkhome.launcher.car.CarCodes
import com.sharkhome.launcher.car.CarExplorer
import com.sharkhome.launcher.car.StartupMemory
import com.sharkhome.launcher.car.VehicleRepository
import com.sharkhome.launcher.media.AudioRepository
import com.sharkhome.launcher.media.MediaRepository
import com.sharkhome.launcher.sensors.MotionRepository
import com.sharkhome.launcher.settings.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class SharkOsCeApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        com.sharkhome.launcher.system.UsbDebugging.startWatchdog(this) { container.prefs.keepAdbOn }
        if (container.prefs.autoStart) StartupService.start(this)
        container.updater.checkIfStale()
    }
}

class AppContainer(val app: Application) {
    /**
     * App-wide scope for the pollers and repositories. The handler logs an uncaught exception instead of letting it kill the
     * launcher (a crash on a head unit drops the driver to BYD's own home screen); the long-running loops also catch their own
     * errors so one bad read doesn't stop them for good.
     */
    val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Default +
            kotlinx.coroutines.CoroutineExceptionHandler { _, t -> android.util.Log.e("SharkCrash", "uncaught in app scope: $t", t) },
    )
    val prefs = Prefs(app)
    @Volatile var codes: CarCodes = CarCodes.load(app)
        private set
    val carAdapter = CarAdapterBackend(app, scope)
    val bydAuto = BydAutoBackend(app)
    val vehicle = VehicleRepository(app, scope, codes, carAdapter, bydAuto, prefs)

    /** Reloads shark6_codes.json (external override file if present, else built-in asset) and re-polls live values. */
    fun reloadCodes(): CarCodes {
        val loaded = CarCodes.load(app)
        codes = loaded
        vehicle.reloadCodes(loaded)
        return loaded
    }
    val media = MediaRepository(app, scope)
    val audio = AudioRepository(app, prefs, bydAuto)
    val motion = MotionRepository(app, prefs)
    val apps = AppsRepository(app, prefs)
    val nav = NavLauncher(app, prefs)
    val weather = com.sharkhome.launcher.weather.WeatherRepository(app, scope, motion, prefs)
    val homeAssistant = com.sharkhome.launcher.homeassistant.HomeAssistantRepository(scope, prefs)
    val haSetupServer = com.sharkhome.launcher.homeassistant.HaSetupServer(scope, prefs, homeAssistant)
    val explorer = CarExplorer(app, scope, carAdapter, bydAuto)
    val startupMemory = StartupMemory(scope, vehicle, prefs)
    val adb = com.sharkhome.launcher.system.LocalAdb(app).also { audio.adb = it; media.adb = it }
    val updater = com.sharkhome.launcher.system.AppUpdater(app, scope, prefs, adb)
    val dashcam = com.sharkhome.launcher.dashcam.DashCamEngine(app, scope, adb, vehicle) { motion.fix.value }

    val topBarIcon = com.sharkhome.launcher.system.TopBarIcon(app, scope, dashcam, adb)

    init {
        topBarIcon.start()
        // Keeps the cluster (second) screen widgets fed with live car data, whichever screen is open.
        // Installs/updates the bundled wake helper a little after start-up (silent, over the head unit's own adb).
        scope.launch { kotlinx.coroutines.delay(25_000); updater.ensureHelperInstalled() }
        com.sharkhome.launcher.car.CampMode.configure(app, scope)
        com.sharkhome.launcher.car.TestLabBridge.configure(app, scope, theme = {
            // The cluster always uses a dark palette from the design tokens (Shark blue when that theme is chosen) and the accent.
            val p = if (prefs.themeMode == "shark") com.sharkhome.launcher.ui.Palette.Shark else com.sharkhome.launcher.ui.Palette.Dark
            fun argb(c: androidx.compose.ui.graphics.Color) = c.toArgb()
            com.sharkhome.launcher.car.ClusterTheme(
                bg = argb(p.surface), card = argb(p.surfaceCard), edge = argb(p.lineStrong), ink = argb(p.ink), muted = argb(p.inkMuted),
                track = argb(p.track), accent = prefs.accent.toInt(), ok = argb(p.ok), warn = argb(p.warn), alert = argb(p.alert),
            )
        }) {
            val r = vehicle.readings.value
            val gear = r["vehicle.gear"]?.raw?.let { vehicle.labelFor("vehicle.gear", it) }
            val np = media.nowPlaying.value
            val base = com.sharkhome.launcher.car.ClusterData.from(r, gear, motion.motion.value).copy(
                mediaTitle = np?.title?.takeIf { it.isNotBlank() }, mediaArtist = np?.artist?.takeIf { it.isNotBlank() },
                mediaProgress = np?.takeIf { it.durationMs > 0 }?.let { (it.positionMs.toFloat() / it.durationMs).coerceIn(0f, 1f) },
                mediaPlaying = np?.playing == true,
            )
            val bridge = com.sharkhome.launcher.car.TestLabBridge
            val wantHa = bridge.layout.value.any { it.widget == com.sharkhome.launcher.car.ClusterWidget.HOME_ASSISTANT }
            homeAssistant.clusterVisible = wantHa && bridge.presenting.value
            if (!wantHa) base else {
                if (prefs.haConfigured) homeAssistant.start()
                val all = homeAssistant.entities.value
                val ids = bridge.haEntities.value.ifEmpty { prefs.haDefaultEntities }.take(bridge.MAX_HA)
                val rows = ids.mapNotNull { all[it] }.map {
                    com.sharkhome.launcher.car.ClusterHaRow(it.name, it.displayValue(), alert = it.isAlert, unavailable = it.isUnavailable)
                }
                val note = when {
                    !prefs.haConfigured -> "Set up Home Assistant in Settings"
                    all.isEmpty() -> homeAssistant.status.value.error ?: "Connecting to Home Assistant…"
                    ids.isEmpty() -> "Pick entities in the Cluster tab"
                    rows.isEmpty() -> "Those entities aren't in Home Assistant"
                    else -> null
                }
                base.copy(ha = rows, haNote = note)
            }
        }
    }
}

val Context.container: AppContainer get() = (applicationContext as SharkOsCeApp).container

/** Hands navigation off to the map app the user picked (or any app that handles geo: links). */
class NavLauncher(private val ctx: Context, private val prefs: Prefs) {

    /** Opens the chosen map app, else Google Maps, Waze, BYD's navigation, or anything that handles geo: links. */
    fun openNavApp() {
        val pm = ctx.packageManager
        val chosen = prefs.navPackage?.let { pm.getLaunchIntentForPackage(it) }
        val known = KNOWN_NAV.firstNotNullOfOrNull { pm.getLaunchIntentForPackage(it) }
        val byLabel = run {
            val all = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            all.firstOrNull { it.loadLabel(pm).toString().equals("Navigation", ignoreCase = true) }
                ?.let { Intent(Intent.ACTION_MAIN).setClassName(it.activityInfo.packageName, it.activityInfo.name) }
        }
        val geo = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0")).takeIf { it.resolveActivity(pm) != null }
        val target = chosen ?: known ?: byLabel ?: geo
        if (target == null) toast("No navigation app found — pick one in Display & themes") else start(target)
    }

    /**
     * Opens BYD's built-in Navigation (com.neusoft.na.navigation) the same way its own home-screen widget does:
     * com.neusoft.na.mots.MainActivity with an int extra "type" (-1 = map, 1 = Home, 2 = Work; read from BydAppWidget).
     * Home and Work are the places saved in BYD Navigation.
     */
    fun openBydNav(type: Int = BYD_MAP, split: Boolean = false): Boolean {
        val i = Intent().setClassName(BYD_NAV_PKG, BYD_NAV_ACTIVITY).putExtra("type", type)
        return launch(i, split)
    }

    /** Opens the Android Auto projection screen (ThunderSoft). */
    fun openAndroidAuto(split: Boolean = false): Boolean =
        launch(Intent().setClassName("com.ts.androidauto.app", "com.ts.androidauto.app.display.AapActivity"), split)

    /** Opens the Apple CarPlay projection screen (ThunderSoft, verified from ts-carplay-app.apk). */
    fun openCarPlay(split: Boolean = false): Boolean =
        launch(Intent().setClassName("com.ts.carplay.app", "com.ts.carplay.app.ui.display.view.CarPlayDisplayActivity"), split)

    /** Starts [i] full screen, or in split screen next to SharkOS-CE. Returns false if nothing could be started. */
    private fun launch(i: Intent, split: Boolean): Boolean {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        if (split) i.addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        val options = if (split) splitOptions() else null
        return try {
            ctx.startActivity(i, options)
            true
        } catch (t: Throwable) {
            android.util.Log.e("SharkNav", "launch ${i.component} split=$split failed", t)
            false
        }
    }

    /** ActivityOptions asking for the split-screen primary window (hidden API; ignored if the head unit refuses). */
    private fun splitOptions(): android.os.Bundle = android.app.ActivityOptions.makeBasic().also { opts ->
        runCatching {
            android.app.ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                .invoke(opts, WINDOWING_MODE_SPLIT_SCREEN_PRIMARY)
        }
    }.toBundle()

    private fun start(i: Intent) {
        try {
            ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (t: Throwable) {
            toast("No navigation app found — pick one in Vehicle › Display")
        }
    }

    companion object {
        private val KNOWN_NAV = listOf("com.google.android.apps.maps", "com.waze", "com.here.app.maps", "com.sygic.aura")
        const val BYD_NAV_PKG = "com.neusoft.na.navigation"
        const val BYD_NAV_ACTIVITY = "com.neusoft.na.mots.MainActivity"
        const val BYD_MAP = -1
        const val BYD_HOME = 1
        const val BYD_WORK = 2
        private const val WINDOWING_MODE_SPLIT_SCREEN_PRIMARY = 3
    }

    private fun toast(msg: String) = Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
}
