package com.sharkhome.launcher.car

import com.sharkhome.launcher.settings.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Advanced Settings Startup Memory: remembers BYD convenience settings the car resets on every start
 * (lane assist, speed-limit warning, driver monitoring, …) and puts them back after start-up.
 *
 * Nothing is changed unless the user ticks Remember on it. There is no blocklist (owner's decision, GitHub #7,
 * 20 Nov 2026): the user decides what is restored.
 */
class StartupMemory(
    private val scope: CoroutineScope,
    private val vehicle: VehicleRepository,
    private val prefs: Prefs,
) {
    data class Item(val key: String, val title: String, val options: List<String>, val note: String? = null)

    data class Result(val key: String, val ok: Boolean, val message: String, val at: Long)

    private val _results = MutableStateFlow<Map<String, Result>>(emptyMap())
    val results: StateFlow<Map<String, Result>> = _results

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    private val _lastRun = MutableStateFlow<String?>(null)
    val lastRun: StateFlow<String?> = _lastRun

    private val lock = Mutex()
    /** One manual change at a time, so two quick taps can't interleave their writes. */
    private val setLock = Mutex()

    fun remembered(): Map<String, String> = prefs.advancedMemory

    fun isRemembered(key: String) = prefs.advancedMemory.containsKey(key)

    /** Notes the car's current value of [key] as its "before SharkOS-CE" value, the first time only. */
    private fun noteOriginal(key: String) {
        if (key in prefs.bydOriginals) return
        val label = vehicle.labelFor(key, vehicle.readings.value[key]?.raw) ?: return
        prefs.bydOriginals = prefs.bydOriginals + (key to label)
    }

    /** Tick/untick "Remember". Ticking stores the car's current setting. */
    fun setRemember(key: String, on: Boolean) {
        if (on) noteOriginal(key)
        val m = prefs.advancedMemory.toMutableMap()
        if (!on) {
            m.remove(key)
        } else {
            val r = vehicle.readings.value[key]
            m[key] = vehicle.labelFor(key, r?.raw) ?: (ALL_ITEMS.first { it.key == key }.options.first())
        }
        prefs.advancedMemory = m
    }

    /**
     * Traffic Sign Recognition panel rule: the three speed-limit options are always remembered (stored with whatever the car
     * shows now, or "off"); the master switch is remembered only if its own Remember tick is set.
     */
    fun ensureTrafficSignMemory() {
        val m = prefs.advancedMemory.toMutableMap()
        var changed = false
        for (key in TRAFFIC_SIGN_KEYS.drop(1)) if (key !in m) {
            noteOriginal(key)
            m[key] = vehicle.labelFor(key, vehicle.readings.value[key]?.raw) ?: "off"
            changed = true
        }
        if (changed) prefs.advancedMemory = m
    }

    /** Remember [label] for [key] as the value restored at start-up. */
    fun rememberAs(key: String, label: String) { noteOriginal(key); prefs.advancedMemory = prefs.advancedMemory + (key to label) }

    /** Sets a value now; if it's remembered, the new choice becomes the one restored at start-up. */
    suspend fun set(key: String, label: String): WriteResult {
        noteOriginal(key)
        val res = setLock.withLock { vehicle.writeLabel(key, label) }
        _results.value = _results.value + (key to Result(key, res.confirmed, res.message, System.currentTimeMillis()))
        if (res.sent && isRemembered(key)) prefs.advancedMemory = prefs.advancedMemory + (key to label)
        return res
    }

    /** Restores every remembered setting. Waits for the car service, retries, and checks the car's reply. */
    fun restoreAll(reason: String) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
              try {
                // Older versions could remember the Android equaliser or ESC here. Equaliser never reached the car's
                // speakers, and ESC was moved to Quick Controls (not restored automatically at startup).
                val cleaned = prefs.advancedMemory - SOUND_EQ - "chassis.stability"
                if (cleaned.size != prefs.advancedMemory.size) {
                    android.util.Log.e("SharkCar", "startup memory: removed retired entries ${(prefs.advancedMemory.keys - cleaned.keys)}")
                    prefs.advancedMemory = cleaned
                }
                val wanted = cleaned
                if (wanted.isEmpty()) return@withLock
                _running.value = true
                // The car service can take a while after a cold start.
                var waited = 0
                while (vehicle.carAdapter.connected().isEmpty() && waited < 90_000) {
                    delay(2000)
                    waited += 2000
                }
                delay(3000) // let the car finish applying its own defaults first
                vehicle.pollOnce()
                for ((key, label) in wanted) {
                    _results.value = _results.value + (key to restoreOne(key, label))
                }
                _lastRun.value = "Last restore: $reason, ${SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date()).lowercase(Locale.getDefault())}"
              } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
              } catch (t: Throwable) {
                android.util.Log.e("SharkCar", "restore failed", t)
              } finally {
                _running.value = false
              }
            }
        }
    }

    /**
     * GitHub #12: Android gives an app no way to act when it's uninstalled, so this is the "before you uninstall" button.
     * Clears every Remember tick (nothing is restored at start-up any more) and puts each setting SharkOS-CE has
     * remembered or changed back: BYD's own start-up default for the driver aids, otherwise the value the car had
     * before SharkOS-CE first touched it. Settings with neither are left as they are.
     */
    fun restoreBydDefaults(onDone: (ok: Int, failed: List<String>) -> Unit) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                _running.value = true
                try {
                    val originals = prefs.bydOriginals
                    val keys = (prefs.advancedMemory.keys + originals.keys + BYD_DEFAULTS.keys).filter { k -> ALL_ITEMS.any { it.key == k } }.toSet()
                    prefs.advancedMemory = emptyMap()
                    vehicle.pollOnce()
                    var ok = 0
                    val failed = mutableListOf<String>()
                    for (key in keys) {
                        val want = BYD_DEFAULTS[key] ?: originals[key] ?: continue
                        val title = ALL_ITEMS.first { it.key == key }.title
                        // A setting this car doesn't have (never read) is skipped rather than reported as failed.
                        if (vehicle.readings.value[key]?.raw == null && key !in originals) continue
                        val r = restoreOne(key, want)
                        _results.value = _results.value + (key to r)
                        if (r.ok) ok++ else failed += title
                    }
                    android.util.Log.e("SharkCar", "restore BYD defaults: ok=$ok failed=$failed")
                    prefs.bydOriginals = emptyMap()
                    kotlinx.coroutines.withContext(Dispatchers.Main) { onDone(ok, failed) }
                } finally {
                    _running.value = false
                }
            }
        }
    }

    private suspend fun restoreOne(key: String, label: String): Result {
        val now = System.currentTimeMillis()
        repeat(5) { attempt ->
            val current = vehicle.readings.value[key]
            if (current?.raw != null && vehicle.labelFor(key, current.raw) == label) {
                return Result(key, true, if (attempt == 0) "Already $label" else "Restored to $label", now)
            }
            val res = vehicle.writeLabel(key, label)
            if (res.confirmed) return Result(key, true, "Restored to $label", now)
            delay(3000)
            vehicle.pollOnce()
        }
        val err = vehicle.readings.value[key]?.error
        return Result(key, false, err ?: "The car didn't accept $label", now)
    }

    companion object {
        /** Removed in v0.6.771 (the old Android-equaliser memory); kept only to clean up the stored entry. */
        const val SOUND_EQ = "advanced.soundEq"

        /** Original Advanced Settings items ONLY. */
        val ITEMS = listOf(
            Item("advanced.laneAssist", "Lane Assist", listOf("off", "on")),
            Item("advanced.trafficSign", "Traffic Sign Recognition", listOf("off", "on")),
            Item("advanced.speedLimitWarning", "Intelligent Speed Limit Warning", listOf("off", "on")),
            Item("advanced.speedLimitControl", "Intelligent Speed Limit Control", listOf("off", "on")),
            Item("advanced.speedLimitTone", "Speed Limit Change Prompt Tone", listOf("off", "on")),
            Item("advanced.driverMonitoring", "Driver Monitoring", listOf("off", "on")),
            Item("advanced.childPresence", "Child Presence Detection", listOf("off", "on"), "Leave this on if children ever travel in the car."),
            Item("advanced.dashMap", "Full-screen Dash Map", listOf("Simple", "Full screen")),
        )

        /** Items shown together in one Traffic Sign Recognition panel (master switch first). */
        val TRAFFIC_SIGN_KEYS = listOf("advanced.trafficSign", "advanced.speedLimitWarning", "advanced.speedLimitControl", "advanced.speedLimitTone")

        /** Items moved to the dedicated Quick Settings screen & tab. */
        val QUICK_ITEMS = listOf(
            Item("drive.regenLevel", "Regenerative Braking", listOf("Standard", "High")),
            Item("chassis.brakeFeel", "Brake Pedal Feel", listOf("Comfort", "Sport")),
            Item("chassis.steerFeel", "Steering Assist Feel", listOf("Comfort", "Sport")),
            Item("body.cargoLight", "Cargo Bed Light", listOf("off", "on")),
            Item("advanced.hud", "Head-Up Display (HUD)", listOf("off", "on")),
            Item("advanced.hudSnow", "HUD Snow Mode", listOf("off", "on"), "High-contrast projection for snow or glare."),
            Item("advanced.blindSpot", "Blind Spot Detection", listOf("off", "on")),
            Item("advanced.wirelessCharge", "Wireless Phone Charger", listOf("off", "on")),
            Item("advanced.mirrorFold", "Auto-Fold Mirrors", listOf("off", "on")),
            Item("energy.socSave", "HEV SOC Hold (AI-Save)", listOf("off", "on")),
        )

        val ALL_ITEMS = ITEMS + QUICK_ITEMS

        /** BYD's own value after every start for the driver aids it resets (the reason Startup memory exists). */
        val BYD_DEFAULTS = mapOf(
            "advanced.laneAssist" to "on",
            "advanced.trafficSign" to "on",
            "advanced.speedLimitWarning" to "on",
            "advanced.driverMonitoring" to "on",
            "advanced.childPresence" to "on",
        )
    }
}
