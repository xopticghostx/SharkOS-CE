package com.sharkhome.launcher.homeassistant

import android.util.Log
import com.sharkhome.launcher.settings.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class HaEntity(
    val entityId: String,
    val domain: String,
    val name: String,
    val state: String,
    val unit: String?,
    val deviceClass: String?,
    val currentTemp: Double?,
    val targetTemp: Double?,
    val lastUpdated: String?,
    val attributes: Map<String, Any?> = emptyMap(),
) {
    val isQuickToggle: Boolean
        get() = domain in QUICK_TOGGLE_DOMAINS

    val isMultiOptionControl: Boolean
        get() = domain in MULTI_CONTROL_DOMAINS

    val isControl: Boolean
        get() = domain in CONTROL_DOMAINS

    val isSensor: Boolean
        get() = !isControl

    val isUnavailable: Boolean
        get() = state.equals("unavailable", true) || state.equals("unknown", true) || state.isBlank()

    val isActive: Boolean
        get() = when (domain) {
            "cover" -> state == "open" || state == "opening"
            "lock" -> state == "locked"
            "climate" -> state != "off" && !isUnavailable
            "vacuum" -> state == "cleaning" || state == "returning"
            "alarm_control_panel" -> state != "disarmed" && !isUnavailable
            "person", "device_tracker" -> state == "home"
            else -> state == "on" || state == "playing" || state == "open"
        }

    val isAlert: Boolean
        get() = when {
            isUnavailable -> false
            domain == "cover" && (state == "open" || state == "opening") -> true
            domain == "alarm_control_panel" && state == "triggered" -> true
            domain == "binary_sensor" && state == "on" && deviceClass in ALERT_CLASSES -> true
            else -> false
        }

    /** Compact, human-readable value with units for sensors and status badges. */
    fun displayValue(): String {
        if (isUnavailable) return "—"
        if (domain == "climate") {
            val cur = currentTemp?.let { fmtNum(it) + (unit ?: "°") }
            val tgt = targetTemp?.let { fmtNum(it) + (unit ?: "°") }
            return when {
                cur != null && tgt != null -> "$cur · $tgt"
                cur != null -> cur
                tgt != null -> tgt
                else -> cap(state)
            }
        }
        if (domain == "binary_sensor") {
            val on = state == "on"
            return when (deviceClass) {
                "door", "garage_door", "window", "opening" -> if (on) "Open" else "Closed"
                "motion", "occupancy", "presence" -> if (on) "Detected" else "Clear"
                "lock" -> if (on) "Unlocked" else "Locked"
                "plug", "power" -> if (on) "On" else "Off"
                "battery" -> if (on) "Low" else "Normal"
                "battery_charging" -> if (on) "Charging" else "Not charging"
                "connectivity" -> if (on) "Connected" else "Offline"
                "smoke", "gas", "moisture", "safety", "problem", "tamper", "vibration" -> if (on) "Alert" else "OK"
                else -> if (on) "On" else "Off"
            }
        }
        if (domain == "person" || domain == "device_tracker") {
            return when (state) {
                "home" -> "Home"
                "not_home" -> "Away"
                else -> cap(state)
            }
        }
        // A raw timestamp (e.g. 2026-11-28T12:12:23.431234+00:00) reads as a short local date and time.
        if (state.length >= 19 && state[4] == '-' && state[10] == 'T') {
            runCatching {
                java.time.OffsetDateTime.parse(state).atZoneSameInstant(java.time.ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm"))
            }.getOrNull()?.let { return it }
        }
        val num = state.toDoubleOrNull()
        val formatted = if (num != null) fmtNum(num) else cap(state)
        return when {
            unit.isNullOrBlank() -> formatted
            unit == "%" || unit.startsWith("°") -> "$formatted$unit"
            else -> "$formatted $unit"
        }
    }

    /** Short state text shown inside control tiles. */
    fun controlSubLabel(): String = when (domain) {
        "scene" -> "Scene"
        "script" -> "Run"
        "button" -> "Press"
        "climate" -> {
            if (isUnavailable) "—"
            else {
                val u = unit ?: "°"
                val cur = currentTemp?.let { fmtNum(it) + u }
                val tgt = targetTemp?.let { fmtNum(it) + u }
                val tempPart = when {
                    cur != null && tgt != null -> "$cur → $tgt"
                    cur != null -> cur
                    tgt != null -> tgt
                    else -> null
                }
                val modePart = prettyMode(state)
                if (tempPart != null) "$tempPart · $modePart" else modePart
            }
        }
        else -> displayValue()
    }

    companion object {
        val QUICK_TOGGLE_DOMAINS = setOf(
            "light", "switch", "fan", "cover", "lock", "scene", "script", "button", "input_boolean",
        )
        val MULTI_CONTROL_DOMAINS = setOf(
            "climate", "select", "input_select", "number", "input_number", "media_player", "vacuum",
        )
        val CONTROL_DOMAINS = QUICK_TOGGLE_DOMAINS + MULTI_CONTROL_DOMAINS
        private val ALERT_CLASSES = setOf(
            "door", "garage_door", "window", "opening", "motion", "smoke", "gas",
            "moisture", "problem", "tamper", "vibration", "safety",
        )

        private fun cap(s: String): String =
            s.replace('_', ' ').replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }

        fun prettyMode(raw: String): String = when (raw.trim().lowercase(Locale.US)) {
            "heat_cool" -> "Auto"
            "fan_only" -> "Fan Only"
            "off" -> "Off"
            "on" -> "On"
            "cool" -> "Cool"
            "heat" -> "Heat"
            "dry" -> "Dry"
            "auto" -> "Auto"
            "low" -> "Low"
            "medium", "med" -> "Medium"
            "high" -> "High"
            "turbo" -> "Turbo"
            "quiet" -> "Quiet"
            "intelligent" -> "Intelligent"
            else -> raw.trim().split('_', '-').filter { it.isNotBlank() }
                .joinToString(" ") { w -> w.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() } }
                .ifBlank { raw }
        }

        private fun fmtNum(d: Double): String {
            val rounded = kotlin.math.round(d)
            return if (kotlin.math.abs(d - rounded) < 0.05) {
                rounded.toLong().toString()
            } else {
                String.format(Locale.US, "%.1f", d)
            }
        }
    }
}

data class HaStatus(
    val configured: Boolean = false,
    val connected: Boolean = false,
    val endpointLabel: String = "",
    val entityCount: Int = 0,
    val lastUpdatedMs: Long = 0L,
    val error: String? = null,
    val busyEntityId: String? = null,
)

data class HaTestResult(
    val ok: Boolean,
    val endpointLabel: String,
    val entityCount: Int,
    val error: String? = null,
)

/**
 * Talks directly to Home Assistant's REST API (/api/states & /api/services) with automatic Local -> Remote fallback.
 * Uses only standard HttpURLConnection + org.json (no extra libraries).
 */
class HomeAssistantRepository(
    private val scope: CoroutineScope,
    private val prefs: Prefs,
) {
    private val _entities = MutableStateFlow<Map<String, HaEntity>>(emptyMap())
    val entities: StateFlow<Map<String, HaEntity>> = _entities

    private val _status = MutableStateFlow(HaStatus(configured = prefs.haConfigured))
    val status: StateFlow<HaStatus> = _status

    @Volatile var uiVisible: Boolean = true
    /** True while the cluster shows the Home Assistant widget: keep polling even when SharkOS-CE isn't on screen. */
    @Volatile var clusterVisible: Boolean = false
    private var started = false
    @Volatile private var lastGoodEndpoint: String? = null // "local" or "remote"

    fun start() {
        if (started) return
        started = true
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                val configured = prefs.haConfigured
                if (!configured) {
                    if (_status.value.configured) {
                        _entities.value = emptyMap()
                        _status.value = HaStatus(configured = false)
                    }
                    delay(5_000L)
                    continue
                }
                if (uiVisible || clusterVisible || _entities.value.isEmpty()) {
                    try {
                        fetchAllInternal(prefs.haLocalUrl, prefs.haRemoteUrl, prefs.haToken)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        android.util.Log.e("SharkHA", "poll failed: $t")
                    }
                }
                val intervalMs = prefs.haPollSeconds.coerceIn(5, 300) * 1000L
                val waitMs = if (_status.value.connected) intervalMs else intervalMs.coerceAtLeast(15_000L)
                delay(waitMs)
            }
        }
    }

    fun refreshNow() {
        scope.launch(Dispatchers.IO) {
            if (!prefs.haConfigured) {
                _entities.value = emptyMap()
                _status.value = HaStatus(configured = false)
                return@launch
            }
            fetchAllInternal(prefs.haLocalUrl, prefs.haRemoteUrl, prefs.haToken)
        }
    }

    suspend fun testConnection(localUrl: String, remoteUrl: String, token: String): HaTestResult =
        withContext(Dispatchers.IO) {
            fetchAllInternal(localUrl, remoteUrl, token)
        }

    fun trigger(entity: HaEntity) {
        if (!prefs.haConfigured || !entity.isQuickToggle) return
        val call = HaServicePayloads.quickTrigger(entity) ?: return
        callService(call)
    }

    fun callService(call: HaServiceCall) {
        callService(call.domain, call.service, call.data)
    }

    fun callService(domain: String, service: String, data: Map<String, Any?>) {
        if (!prefs.haConfigured) return
        val targetId = data["entity_id"]?.toString()
        scope.launch(Dispatchers.IO) {
            _status.value = _status.value.copy(busyEntityId = targetId)
            val body = HaJson.stringify(data)
            var ok = false
            var lastErr: String? = null
            for ((label, base, timeout) in orderedEndpoints(prefs.haLocalUrl, prefs.haRemoteUrl)) {
                try {
                    val code = httpPost("$base/api/services/$domain/$service", prefs.haToken, body, timeout)
                    if (code in 200..299) {
                        lastGoodEndpoint = label
                        ok = true
                        Log.e(TAG, "service $domain.$service($targetId) via $label -> HTTP $code")
                        break
                    } else {
                        lastErr = "HTTP $code ($label)"
                    }
                } catch (t: Throwable) {
                    lastErr = "${t.javaClass.simpleName}: ${t.message}"
                }
            }
            if (!ok && lastErr != null) {
                Log.e(TAG, "service $domain.$service($targetId) failed: $lastErr")
                _status.value = _status.value.copy(error = lastErr, busyEntityId = null)
                return@launch
            }
            delay(650L)
            fetchAllInternal(prefs.haLocalUrl, prefs.haRemoteUrl, prefs.haToken)
            _status.value = _status.value.copy(busyEntityId = null)
        }
    }

    private fun orderedEndpoints(localRaw: String, remoteRaw: String): List<Triple<String, String, Int>> {
        val local = normalizeUrl(localRaw)
        val remote = normalizeUrl(remoteRaw)
        val list = mutableListOf<Triple<String, String, Int>>()
        val localEntry = local?.let { Triple("Local", it, 2_500) }
        val remoteEntry = remote?.let { Triple("Remote", it, 8_000) }
        if (lastGoodEndpoint == "Remote" && remoteEntry != null) {
            list.add(remoteEntry)
            if (localEntry != null) list.add(localEntry)
        } else {
            if (localEntry != null) list.add(localEntry)
            if (remoteEntry != null) list.add(remoteEntry)
        }
        return list
    }

    private fun fetchAllInternal(localUrl: String, remoteUrl: String, token: String): HaTestResult {
        val cleanToken = token.trim()
        val endpoints = orderedEndpoints(localUrl, remoteUrl)
        if (endpoints.isEmpty() || cleanToken.isBlank()) {
            _status.value = HaStatus(configured = false)
            return HaTestResult(false, "", 0, "Enter a Home Assistant URL and Long-Lived Access Token")
        }
        var lastError = "Could not reach Home Assistant"
        for ((label, base, timeout) in endpoints) {
            try {
                val (code, text) = httpGet("$base/api/states", cleanToken, timeout)
                if (code == 401 || code == 403) {
                    lastError = "Access token rejected (HTTP $code)"
                    Log.e(TAG, "GET $base/api/states -> HTTP $code")
                    continue
                }
                if (code !in 200..299) {
                    lastError = "$label returned HTTP $code"
                    Log.e(TAG, "GET $base/api/states -> HTTP $code")
                    continue
                }
                val parsed = parseStatesJson(text)
                lastGoodEndpoint = label
                _entities.value = parsed
                HaTabStore.onConnected(prefs)
                _status.value = HaStatus(
                    configured = true,
                    connected = true,
                    endpointLabel = label,
                    entityCount = parsed.size,
                    lastUpdatedMs = System.currentTimeMillis(),
                    error = null,
                    busyEntityId = _status.value.busyEntityId,
                )
                return HaTestResult(true, label, parsed.size, null)
            } catch (t: Throwable) {
                lastError = "$label: ${t.javaClass.simpleName}${t.message?.let { " ($it)" } ?: ""}"
                Log.e(TAG, "GET $base/api/states failed: $lastError")
            }
        }
        _status.value = _status.value.copy(
            configured = true,
            connected = false,
            error = lastError,
        )
        return HaTestResult(false, "", 0, lastError)
    }

    private fun httpGet(url: String, token: String, connectMs: Int): Pair<Int, String> {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectMs
            readTimeout = 8_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "SharkOS-CE")
        }
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            code to body
        } finally {
            conn.disconnect()
        }
    }

    private fun httpPost(url: String, token: String, jsonBody: String, connectMs: Int): Int {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = connectMs
            readTimeout = 8_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", "SharkOS-CE")
        }
        return try {
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            (if (code in 200..299) conn.inputStream else conn.errorStream)?.close()
            code
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val TAG = "SharkHA"

        @Suppress("UNCHECKED_CAST")
        fun parseStatesJson(jsonText: String): Map<String, HaEntity> {
            val arr = HaJson.parseArray(jsonText)
            val out = LinkedHashMap<String, HaEntity>(arr.size)
            for (item in arr) {
                val o = item as? Map<*, *> ?: continue
                val id = o["entity_id"]?.toString()?.trim().orEmpty()
                if (id.isEmpty() || '.' !in id) continue
                val domain = id.substringBefore('.')
                val state = o["state"]?.toString()?.takeIf { it != "null" }.orEmpty()
                val rawAttrs = o["attributes"] as? Map<*, *>
                val attrs = LinkedHashMap<String, Any?>()
                if (rawAttrs != null) {
                    for ((k, v) in rawAttrs) {
                        if (k != null) attrs[k.toString()] = v
                    }
                }
                val name = attrs["friendly_name"]?.toString()?.trim()?.takeIf { it.isNotBlank() && it != "null" }
                    ?: id.substringAfter('.').replace('_', ' ')
                        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
                val unit = attrs["unit_of_measurement"]?.toString()?.trim()?.takeIf { it.isNotBlank() && it != "null" }
                val deviceClass = attrs["device_class"]?.toString()?.trim()?.takeIf { it.isNotBlank() && it != "null" }
                val curTemp = (attrs["current_temperature"] as? Number)?.toDouble()?.takeIf { it.isFinite() }
                    ?: attrs["current_temperature"]?.toString()?.toDoubleOrNull()?.takeIf { it.isFinite() }
                val tgtTemp = (attrs["temperature"] as? Number)?.toDouble()?.takeIf { it.isFinite() }
                    ?: attrs["temperature"]?.toString()?.toDoubleOrNull()?.takeIf { it.isFinite() }
                val updated = o["last_updated"]?.toString()?.trim()?.takeIf { it.isNotBlank() && it != "null" }
                out[id] = HaEntity(
                    entityId = id,
                    domain = domain,
                    name = name,
                    state = state,
                    unit = unit,
                    deviceClass = deviceClass,
                    currentTemp = curTemp,
                    targetTemp = tgtTemp,
                    lastUpdated = updated,
                    attributes = attrs,
                )
            }
            return HaFriendly.renameUnnamed(out)
        }

        fun normalizeUrl(raw: String): String? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            return if (trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) {
                trimmed
            } else {
                "http://$trimmed"
            }
        }
    }
}
