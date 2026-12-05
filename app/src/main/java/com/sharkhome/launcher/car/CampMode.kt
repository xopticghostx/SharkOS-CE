package com.sharkhome.launcher.car

import android.content.Context
import android.util.Log
import com.sharkhome.launcher.container
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Camp: keeps the ute powered in P with screens dark; each change is restored when it finishes (Stop Camp,
 * leaving Park, or the next start-up if the ute was switched off during Camp).
 * Each step only runs if its switch is on, and only what was actually changed is put back.
 *
 * Car calls (verified on the car 5 Dec 2026 by write, read-back and restore): daytime lights
 * light.setDayTimeLightState 1 on / 2 off (camp.drl), mirrors bodywork.setAutoExternalRearMirrorFoldState 1 folded /
 * 2 out (camp.mirrorFold), cluster brightness instrument.setInstrumentBrightness (camp.clusterBrightness, seen 6).
 */
object CampMode {
    private const val TAG = "SharkCamp"

    enum class Step(val id: String, val label: String, val detail: String, val default: Boolean) {
        DARK("dark", "Dark screen", "Turns this display black at minimum brightness. A tap brings it back.", true),
        CLUSTER("cluster", "Dim the cluster", "Instrument panel turned right down, SharkOS widgets hidden.", true),
        DRL("drl", "Daytime lights off", "Switched on again afterwards.", true),
        MIRRORS("mirrors", "Mirrors folded in", "Unfolded again when you finish.", true),
        BLUETOOTH("bluetooth", "Bluetooth off", "Your phone disconnects, so no calls or audio overnight.", false),
        CLIMATE("climate", "Climate off", "Leave unticked to keep the air conditioning running.", false),
    }

    enum class State { OFF, STARTING, ON, STOPPING }

    private val _state = MutableStateFlow(State.OFF)
    val state: StateFlow<State> = _state
    private val _steps = MutableStateFlow(Step.entries.filter { it.default }.toSet())
    /** The steps switched on for Camp (remembered). */
    val steps: StateFlow<Set<Step>> = _steps
    private val _notes = MutableStateFlow<List<String>>(emptyList())
    /** What the last start or stop couldn't do (shown on the Camp page). */
    val notes: StateFlow<List<String>> = _notes
    private val _startedAt = MutableStateFlow(0L)
    val startedAt: StateFlow<Long> = _startedAt
    /** True while the dark camp screen has been woken by a tap. */
    val awake = MutableStateFlow(false)

    private val lock = Mutex()
    private var appCtx: Context? = null
    private var scope: CoroutineScope? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("camp", Context.MODE_PRIVATE)

    fun configure(ctx: Context, scope: CoroutineScope) {
        appCtx = ctx.applicationContext
        this.scope = scope
        val sp = prefs(ctx)
        sp.getString("steps", null)?.let { s -> _steps.value = Step.entries.filter { it.id in s.split(",") }.toSet() }
        // Switched off (or the head unit restarted) during Camp: put back what it changed.
        if (sp.getBoolean("on", false)) scope.launch {
            kotlinx.coroutines.delay(20_000) // let the car services come up first
            Log.e(TAG, "the app started with Camp still on: ending it and putting things back")
            stop(ctx, "The ute was switched off, so Camp stopped and your settings were restored.")
        }
        // Leaving Park ends Camp.
        scope.launch {
            ctx.container.vehicle.readings.collect { r ->
                if (_state.value != State.ON) return@collect
                val gear = r["vehicle.gear"]?.raw?.let { ctx.container.vehicle.labelFor("vehicle.gear", it) } ?: return@collect
                if (gear != "P") stop(ctx, "Camp ended: the ute left Park.")
            }
        }
    }

    fun setStep(ctx: Context, step: Step, on: Boolean) {
        _steps.value = if (on) _steps.value + step else _steps.value - step
        prefs(ctx).edit().putString("steps", _steps.value.joinToString(",") { it.id }).apply()
    }

    private fun gear(ctx: Context): String? =
        ctx.container.vehicle.readings.value["vehicle.gear"]?.raw?.let { ctx.container.vehicle.labelFor("vehicle.gear", it) }

    /** Starts Camp; returns why it can't start, or null. */
    suspend fun start(ctx: Context): String? = lock.withLock {
        if (_state.value != State.OFF) return "Camp is already running."
        // The last Camp is still owed a restore (app restarted during Camp): starting now would overwrite the saved values.
        if (prefs(ctx).getBoolean("on", false)) return "Still restoring the last Camp. Try again in a few seconds."
        val g = gear(ctx)
        if (g != null && g != "P") return "Camp needs the gear in P."
        _state.value = State.STARTING
        val c = ctx.container
        val v = c.vehicle
        val sp = prefs(ctx)
        val owed = sp.edit().putBoolean("on", true).also { it.commit() }
        val failed = mutableListOf<String>()
        val on = _steps.value
        withContext(Dispatchers.IO) {
            suspend fun saveRaw(key: String, owedKey: String): Double? {
                val sig = v.codes.signals[key] ?: return null
                return v.read(sig).raw?.also { owed.putFloat(owedKey, it.toFloat()).commit() }
            }
            if (Step.CLUSTER in on) {
                TestLabBridge.campPaused = true
                if (saveRaw("camp.clusterBrightness", "cluster") != null) {
                    if (!v.write("camp.clusterBrightness", 1.0).confirmed) failed += "The cluster didn't dim."
                } else failed += "The cluster brightness couldn't be read, so it was left alone."
            }
            if (Step.DRL in on) {
                val was = saveRaw("camp.drl", "drl")
                if (was == null) failed += "The daytime lights couldn't be read, so they were left on."
                else if (was != 2.0 && !v.writeLabel("camp.drl", "off").confirmed) failed += "The daytime lights didn't turn off."
            }
            if (Step.MIRRORS in on) {
                val was = saveRaw("camp.mirrorFold", "mirrors")
                if (was == null) failed += "The mirrors couldn't be read, so they were left out."
                else if (was != 1.0 && !v.writeLabel("camp.mirrorFold", "folded").confirmed) failed += "The mirrors didn't fold."
            }
            if (Step.CLIMATE in on) {
                val label = v.codes.signals["climate.power"]?.let { v.read(it).raw }?.let { v.labelFor("climate.power", it) }
                if (label == "on") {
                    owed.putBoolean("climate", true).commit()
                    if (!v.writeLabel("climate.power", "off").confirmed) failed += "The climate didn't turn off."
                }
            }
            if (Step.BLUETOOTH in on) {
                val bt = runCatching { android.bluetooth.BluetoothAdapter.getDefaultAdapter() }.getOrNull()
                if (bt != null && runCatching { bt.isEnabled }.getOrDefault(false)) {
                    owed.putBoolean("bluetooth", true).commit()
                    if (runCatching { bt.disable() }.getOrDefault(false) != true) failed += "Bluetooth didn't turn off."
                }
            }
            if (Step.DARK in on) {
                val b = runCatching { android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS) }.getOrNull()
                if (b != null) {
                    owed.putInt("brightness", b).commit()
                    runCatching { c.adb.shell("settings put system screen_brightness 1") }
                }
            }
        }
        _notes.value = failed
        _startedAt.value = System.currentTimeMillis()
        awake.value = false
        _state.value = State.ON
        Log.e(TAG, "Camp on: steps=${on.joinToString { it.id }} failed=${failed.size}")
        null
    }

    /** Ends Camp and puts back what it changed. */
    suspend fun stop(ctx: Context, why: String? = null): Unit = lock.withLock {
        val sp = prefs(ctx)
        if (_state.value == State.OFF && !sp.getBoolean("on", false)) return@withLock
        _state.value = State.STOPPING
        val c = ctx.container
        val v = c.vehicle
        val failed = mutableListOf<String>()
        withContext(Dispatchers.IO) {
            if (sp.contains("brightness")) runCatching { c.adb.shell("settings put system screen_brightness ${sp.getInt("brightness", 128)}") }
            if (sp.getBoolean("bluetooth", false)) {
                val bt = runCatching { android.bluetooth.BluetoothAdapter.getDefaultAdapter() }.getOrNull()
                if (runCatching { bt?.enable() }.getOrNull() != true) failed += "Couldn't switch Bluetooth back on. Use BYD's quick panel."
            }
            if (sp.getBoolean("climate", false) && !v.writeLabel("climate.power", "on").confirmed)
                failed += "Couldn't switch the air conditioning back on. Use the climate controls."
            if (sp.contains("mirrors")) {
                val was = sp.getFloat("mirrors", 2f).toDouble()
                if (was != 1.0 && !v.write("camp.mirrorFold", was).confirmed) failed += "The mirrors didn't come back out. Use the mirror button."
            }
            if (sp.contains("drl")) {
                val was = sp.getFloat("drl", 1f).toDouble()
                if (was != 2.0 && !v.write("camp.drl", was).confirmed) failed += "Couldn't switch the daytime lights back on. Use BYD's vehicle settings."
            }
            if (sp.contains("cluster") && !v.write("camp.clusterBrightness", sp.getFloat("cluster", 6f).toDouble()).confirmed)
                failed += "The cluster brightness didn't go back. Set it in BYD Settings › Vehicle › Instrument."
        }
        TestLabBridge.campPaused = false
        sp.edit().clear().putString("steps", _steps.value.joinToString(",") { it.id }).apply()
        _notes.value = listOfNotNull(why) + failed
        awake.value = false
        _state.value = State.OFF
        Log.e(TAG, "Camp off (${why ?: "stopped"}): failed=${failed.size}")
    }

    /** Tap on the dark screen: normal brightness back for a while (the Camp page shows). */
    fun wake(ctx: Context) {
        if (_state.value != State.ON || awake.value) return
        awake.value = true
        val b = prefs(ctx).getInt("brightness", -1)
        if (b >= 0) scope?.launch { runCatching { ctx.container.adb.shell("settings put system screen_brightness $b") } }
    }

    /** Back to the dark screen. */
    fun darken(ctx: Context) {
        if (_state.value != State.ON) return
        awake.value = false
        if (Step.DARK in _steps.value && prefs(ctx).contains("brightness"))
            scope?.launch { runCatching { ctx.container.adb.shell("settings put system screen_brightness 1") } }
    }

    fun startAsync(ctx: Context, onResult: (String?) -> Unit = {}) {
        val s = scope ?: return
        s.launch { val r = start(ctx); withContext(Dispatchers.Main) { onResult(r) } }
    }

    fun stopAsync(ctx: Context) { scope?.launch { stop(ctx) } }
}
