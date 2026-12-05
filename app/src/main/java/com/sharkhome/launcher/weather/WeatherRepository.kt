package com.sharkhome.launcher.weather

import android.content.Context
import android.location.Geocoder
import android.util.Log
import com.sharkhome.launcher.sensors.MotionRepository
import com.sharkhome.launcher.settings.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class HourForecast(
    val timeIso: String,
    val code: Int,
    val tempC: Double,
    val rainPct: Int?,
    val rainMm: Double?,
    val windKmh: Double?,
    val isDay: Boolean,
)

data class DayForecast(
    val dateIso: String,
    val code: Int,
    val maxC: Double,
    val minC: Double,
    val rainPct: Int?,
    val rainMm: Double? = null,
    val uvMax: Double? = null,
    val windMaxKmh: Double? = null,
    val sunriseIso: String? = null,
    val sunsetIso: String? = null,
)

data class Weather(
    val tempC: Double,
    val feelsC: Double?,
    val code: Int,
    val windKmh: Double?,
    val windGustKmh: Double? = null,
    val windDirDeg: Int? = null,
    val humidity: Int?,
    val uvIndex: Double? = null,
    val rainMm: Double? = null,
    val pressureHpa: Double? = null,
    val isDay: Boolean,
    val locationName: String? = null,
    val isPinnedLocation: Boolean = false,
    val lat: Double = Double.NaN,
    val lon: Double = Double.NaN,
    val hours: List<HourForecast> = emptyList(),
    val days: List<DayForecast>,
    val fetchedAt: Long,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("tempC", tempC)
        feelsC?.let { put("feelsC", it) }
        put("code", code)
        windKmh?.let { put("windKmh", it) }
        windGustKmh?.let { put("windGustKmh", it) }
        windDirDeg?.let { put("windDirDeg", it) }
        humidity?.let { put("humidity", it) }
        uvIndex?.let { put("uvIndex", it) }
        rainMm?.let { put("rainMm", it) }
        pressureHpa?.let { put("pressureHpa", it) }
        put("isDay", isDay)
        locationName?.let { put("locationName", it) }
        put("isPinnedLocation", isPinnedLocation)
        if (!lat.isNaN()) put("lat", lat)
        if (!lon.isNaN()) put("lon", lon)
        put("fetchedAt", fetchedAt)
        put("hours", JSONArray().apply {
            hours.forEach { h ->
                put(JSONObject().apply {
                    put("t", h.timeIso)
                    put("c", h.code)
                    put("v", h.tempC)
                    h.rainPct?.let { put("rp", it) }
                    h.rainMm?.let { put("rm", it) }
                    h.windKmh?.let { put("w", it) }
                    put("d", h.isDay)
                })
            }
        })
        put("days", JSONArray().apply {
            days.forEach { d ->
                put(JSONObject().apply {
                    put("dt", d.dateIso)
                    put("c", d.code)
                    put("hi", d.maxC)
                    put("lo", d.minC)
                    d.rainPct?.let { put("rp", it) }
                    d.rainMm?.let { put("rm", it) }
                    d.uvMax?.let { put("uv", it) }
                    d.windMaxKmh?.let { put("w", it) }
                    d.sunriseIso?.let { put("sr", it) }
                    d.sunsetIso?.let { put("ss", it) }
                })
            }
        })
    }

    companion object {
        fun fromJson(o: JSONObject): Weather {
            val hArr = o.optJSONArray("hours")
            val hours = if (hArr != null) (0 until hArr.length()).mapNotNull { i ->
                val h = hArr.optJSONObject(i) ?: return@mapNotNull null
                val temp = h.optDouble("v")
                if (temp.isNaN()) return@mapNotNull null
                HourForecast(
                    timeIso = h.optString("t"),
                    code = h.optInt("c"),
                    tempC = temp,
                    rainPct = if (h.has("rp") && !h.isNull("rp")) h.optInt("rp") else null,
                    rainMm = optDoubleOrNull(h, "rm"),
                    windKmh = optDoubleOrNull(h, "w"),
                    isDay = h.optBoolean("d", true),
                )
            } else emptyList()

            val dArr = o.optJSONArray("days")
            val days = if (dArr != null) (0 until dArr.length()).mapNotNull { i ->
                val d = dArr.optJSONObject(i) ?: return@mapNotNull null
                val hi = d.optDouble("hi")
                val lo = d.optDouble("lo")
                if (hi.isNaN() || lo.isNaN()) return@mapNotNull null
                DayForecast(
                    dateIso = d.optString("dt"),
                    code = d.optInt("c"),
                    maxC = hi,
                    minC = lo,
                    rainPct = if (d.has("rp") && !d.isNull("rp")) d.optInt("rp") else null,
                    rainMm = optDoubleOrNull(d, "rm"),
                    uvMax = optDoubleOrNull(d, "uv"),
                    windMaxKmh = optDoubleOrNull(d, "w"),
                    sunriseIso = d.optString("sr", "").ifBlank { null },
                    sunsetIso = d.optString("ss", "").ifBlank { null },
                )
            } else emptyList()

            return Weather(
                tempC = o.getDouble("tempC"),
                feelsC = optDoubleOrNull(o, "feelsC"),
                code = o.optInt("code"),
                windKmh = optDoubleOrNull(o, "windKmh"),
                windGustKmh = optDoubleOrNull(o, "windGustKmh"),
                windDirDeg = if (o.has("windDirDeg") && !o.isNull("windDirDeg")) o.optInt("windDirDeg") else null,
                humidity = if (o.has("humidity") && !o.isNull("humidity")) o.optInt("humidity") else null,
                uvIndex = optDoubleOrNull(o, "uvIndex"),
                rainMm = optDoubleOrNull(o, "rainMm"),
                pressureHpa = optDoubleOrNull(o, "pressureHpa"),
                isDay = o.optBoolean("isDay", true),
                locationName = o.optString("locationName", "").ifBlank { null },
                isPinnedLocation = o.optBoolean("isPinnedLocation", false),
                lat = optDoubleOrNull(o, "lat") ?: Double.NaN,
                lon = optDoubleOrNull(o, "lon") ?: Double.NaN,
                hours = hours,
                days = days,
                fetchedAt = o.optLong("fetchedAt", 0L),
            )
        }
    }
}

data class WeatherPlace(
    val name: String,
    val subtitle: String,
    val lat: Double,
    val lon: Double,
) {
    val displayName: String get() = if (subtitle.isBlank()) name else "$name, $subtitle"
}

private data class ResolvedTarget(
    val lat: Double,
    val lon: Double,
    val pinnedName: String?,
    val isPinned: Boolean,
)

/**
 * Current weather, 24-hour hourly forecast, and 7-day forecast from Open-Meteo (free, no account or key).
 * Uses the car's GPS position rounded to ~1 km (or a pinned city from widget Options), caches the last fetch in
 * [Prefs] for instant boot display, and refreshes every 30 minutes or when the car has moved ~10 km.
 */
class WeatherRepository(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val motion: MotionRepository,
    private val prefs: Prefs,
) {

    private val _weather = MutableStateFlow<Weather?>(null)
    val weather: StateFlow<Weather?> = _weather

    private val _status = MutableStateFlow("Waiting for GPS position…")
    val status: StateFlow<String> = _status

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading

    private var started = false
    @Volatile private var failed = false
    private var lastLat = Double.NaN
    private var lastLon = Double.NaN
    private var lastWasPinned: Boolean? = null
    private var cachedPlaceKey: String? = null
    private var cachedPlaceName: String? = null

    init {
        prefs.weatherCacheJson?.let { raw ->
            runCatching { Weather.fromJson(JSONObject(raw)) }.getOrNull()?.let { cached ->
                _weather.value = cached
                lastLat = cached.lat
                lastLon = cached.lon
                lastWasPinned = cached.isPinnedLocation
                if (!cached.isPinnedLocation && !cached.lat.isNaN() && !cached.lon.isNaN() && cached.locationName != null) {
                    cachedPlaceKey = coordKey(cached.lat, cached.lon)
                    cachedPlaceName = cached.locationName
                }
                _status.value = "Cached"
            }
        }
    }

    fun start() {
        if (started) return
        started = true
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                val target = resolveTarget()
                if (target != null) {
                    val modeChanged = lastWasPinned != null && lastWasPinned != target.isPinned
                    val moved = lastLat.isNaN() ||
                        kotlin.math.abs(target.lat - lastLat) > 0.1 ||
                        kotlin.math.abs(target.lon - lastLon) > 0.1
                    val stale = (_weather.value?.fetchedAt ?: 0L) < System.currentTimeMillis() - 30 * 60_000L
                    if (modeChanged || moved || stale) fetch(target)
                } else if (_weather.value == null) {
                    _status.value = "Waiting for GPS position…"
                }
                // After a failed fetch (no data connection) wait 5 minutes rather than retrying every 15 s.
                delay(if (failed) 300_000L else if (_weather.value == null) 15_000L else 60_000L)
            }
        }
    }

    fun refreshNow() {
        scope.launch(Dispatchers.IO) {
            val target = resolveTarget()
            if (target == null) {
                _status.value = "Waiting for GPS position…"
                return@launch
            }
            fetch(target)
        }
    }

    fun onSettingsChanged() {
        failed = false
        refreshNow()
    }

    fun setPinnedPlace(place: WeatherPlace, switchToPinned: Boolean = false) {
        prefs.weatherPinnedName = place.name
        prefs.weatherPinnedLat = place.lat
        prefs.weatherPinnedLon = place.lon
        if (switchToPinned) prefs.weatherUseGps = false
        onSettingsChanged()
    }

    fun clearPinnedPlace() {
        prefs.weatherPinnedName = ""
        prefs.weatherPinnedLat = null
        prefs.weatherPinnedLon = null
        prefs.weatherUseGps = true
        onSettingsChanged()
    }

    /** Free Open-Meteo city search for pinning a city or fallback location (no API key). */
    suspend fun searchPlaces(query: String): List<WeatherPlace> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.length < 2) return@withContext emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=$encoded&count=6&language=en&format=json"
        try {
            val body = httpGet(url, timeoutMs = 8_000)
            val results = JSONObject(body).optJSONArray("results") ?: return@withContext emptyList()
            (0 until results.length()).mapNotNull { i ->
                val r = results.optJSONObject(i) ?: return@mapNotNull null
                val name = r.optString("name").ifBlank { return@mapNotNull null }
                val lat = r.optDouble("latitude")
                val lon = r.optDouble("longitude")
                if (lat.isNaN() || lon.isNaN()) return@mapNotNull null
                val sub = listOf(r.optString("admin1"), r.optString("country"))
                    .filter { it.isNotBlank() }
                    .joinToString(", ")
                WeatherPlace(name = name, subtitle = sub, lat = lat, lon = lon)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "geocoding search failed: ${t.javaClass.simpleName}: ${t.message}")
            emptyList()
        }
    }

    private fun resolveTarget(): ResolvedTarget? {
        val pLat = prefs.weatherPinnedLat
        val pLon = prefs.weatherPinnedLon
        val pName = prefs.weatherPinnedName.ifBlank { null }

        if (!prefs.weatherUseGps && pLat != null && pLon != null) {
            return ResolvedTarget(pLat, pLon, pName, isPinned = true)
        }

        val m = motion.motion.value
        val gLat = m.lat
        val gLon = m.lon
        if (gLat != null && gLon != null) {
            if (prefs.weatherLastLat == null ||
                kotlin.math.abs(gLat - (prefs.weatherLastLat ?: 0.0)) > 0.02 ||
                kotlin.math.abs(gLon - (prefs.weatherLastLon ?: 0.0)) > 0.02
            ) {
                prefs.weatherLastLat = gLat
                prefs.weatherLastLon = gLon
            }
            return ResolvedTarget(gLat, gLon, pinnedName = null, isPinned = false)
        }

        if (pLat != null && pLon != null) {
            return ResolvedTarget(pLat, pLon, pName, isPinned = true)
        }

        val lastSavedLat = prefs.weatherLastLat
        val lastSavedLon = prefs.weatherLastLon
        if (lastSavedLat != null && lastSavedLon != null) {
            return ResolvedTarget(lastSavedLat, lastSavedLon, pinnedName = null, isPinned = false)
        }

        return null
    }

    private fun fetch(target: ResolvedTarget) {
        if (_loading.value) return
        _loading.value = true
        val la = String.format(Locale.US, "%.2f", target.lat)
        val lo = String.format(Locale.US, "%.2f", target.lon)
        val url = "https://api.open-meteo.com/v1/forecast?latitude=$la&longitude=$lo" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,precipitation,weather_code,wind_speed_10m,wind_direction_10m,wind_gusts_10m,surface_pressure,is_day" +
            "&hourly=temperature_2m,precipitation_probability,precipitation,weather_code,wind_speed_10m,uv_index,is_day" +
            "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,precipitation_sum,uv_index_max,wind_speed_10m_max,sunrise,sunset" +
            "&timezone=auto&forecast_days=7"
        try {
            val body = httpGet(url, timeoutMs = 10_000)
            val o = JSONObject(body)
            val cur = o.getJSONObject("current")
            val curTime = cur.optString("time", "")

            val hObj = o.optJSONObject("hourly")
            var currentUv: Double? = null
            val hours = if (hObj != null) {
                val hTimes = hObj.optJSONArray("time")
                val hTemps = hObj.optJSONArray("temperature_2m")
                val hCodes = hObj.optJSONArray("weather_code")
                val hRainPct = hObj.optJSONArray("precipitation_probability")
                val hRainMm = hObj.optJSONArray("precipitation")
                val hWind = hObj.optJSONArray("wind_speed_10m")
                val hUv = hObj.optJSONArray("uv_index")
                val hIsDay = hObj.optJSONArray("is_day")
                val count = hTimes?.length() ?: 0
                val curHourPrefix = if (curTime.length >= 13) curTime.substring(0, 13) + ":00" else ""
                var startIdx = 0
                if (curHourPrefix.isNotBlank() && hTimes != null) {
                    val found = (0 until count).indexOfFirst { hTimes.optString(it) >= curHourPrefix }
                    if (found >= 0) startIdx = found
                }
                if (hUv != null && startIdx < hUv.length()) {
                    currentUv = optDoubleAt(hUv, startIdx)
                }
                val endIdx = minOf(count, startIdx + 24)
                (startIdx until endIdx).mapNotNull { i ->
                    val t = optDoubleAt(hTemps, i) ?: return@mapNotNull null
                    HourForecast(
                        timeIso = hTimes?.optString(i).orEmpty(),
                        code = hCodes?.optInt(i) ?: 0,
                        tempC = t,
                        rainPct = optIntAt(hRainPct, i),
                        rainMm = optDoubleAt(hRainMm, i),
                        windKmh = optDoubleAt(hWind, i),
                        isDay = (hIsDay?.optInt(i, 1) ?: 1) == 1,
                    )
                }
            } else emptyList()

            val d = o.getJSONObject("daily")
            val dates = d.getJSONArray("time")
            val dCodes = d.optJSONArray("weather_code")
            val dMax = d.optJSONArray("temperature_2m_max")
            val dMin = d.optJSONArray("temperature_2m_min")
            val dRainPct = d.optJSONArray("precipitation_probability_max")
            val dRainMm = d.optJSONArray("precipitation_sum")
            val dUv = d.optJSONArray("uv_index_max")
            val dWind = d.optJSONArray("wind_speed_10m_max")
            val dSunrise = d.optJSONArray("sunrise")
            val dSunset = d.optJSONArray("sunset")
            val days = (0 until dates.length()).map { i ->
                DayForecast(
                    dateIso = dates.getString(i),
                    code = dCodes?.optInt(i) ?: 0,
                    maxC = optDoubleAt(dMax, i) ?: 0.0,
                    minC = optDoubleAt(dMin, i) ?: 0.0,
                    rainPct = optIntAt(dRainPct, i),
                    rainMm = optDoubleAt(dRainMm, i),
                    uvMax = optDoubleAt(dUv, i),
                    windMaxKmh = optDoubleAt(dWind, i),
                    sunriseIso = dSunrise?.optString(i)?.ifBlank { null },
                    sunsetIso = dSunset?.optString(i)?.ifBlank { null },
                )
            }

            val placeName = if (target.isPinned) {
                target.pinnedName ?: "Pinned location"
            } else {
                resolvePlaceName(target.lat, target.lon)
            }

            val parsed = Weather(
                tempC = cur.getDouble("temperature_2m"),
                feelsC = optDoubleOrNull(cur, "apparent_temperature"),
                code = cur.optInt("weather_code"),
                windKmh = optDoubleOrNull(cur, "wind_speed_10m"),
                windGustKmh = optDoubleOrNull(cur, "wind_gusts_10m"),
                windDirDeg = if (cur.has("wind_direction_10m") && !cur.isNull("wind_direction_10m")) cur.optInt("wind_direction_10m") else null,
                humidity = cur.optInt("relative_humidity_2m", -1).takeIf { it >= 0 },
                uvIndex = currentUv,
                rainMm = optDoubleOrNull(cur, "precipitation"),
                pressureHpa = optDoubleOrNull(cur, "surface_pressure"),
                isDay = cur.optInt("is_day", 1) == 1,
                locationName = placeName,
                isPinnedLocation = target.isPinned,
                lat = target.lat,
                lon = target.lon,
                hours = hours,
                days = days,
                fetchedAt = System.currentTimeMillis(),
            )
            _weather.value = parsed
            runCatching { prefs.weatherCacheJson = parsed.toJson().toString() }
            lastLat = target.lat
            lastLon = target.lon
            lastWasPinned = target.isPinned
            failed = false
            _status.value = "Updated"
        } catch (t: Throwable) {
            failed = true
            Log.e(TAG, "weather fetch failed: ${t.javaClass.simpleName}: ${t.message}")
            _status.value = "No weather (${t.javaClass.simpleName})"
        } finally {
            _loading.value = false
        }
    }

    private fun resolvePlaceName(lat: Double, lon: Double): String? {
        val key = coordKey(lat, lon)
        if (key == cachedPlaceKey && cachedPlaceName != null) return cachedPlaceName

        // 1. Try Android's built-in Geocoder first.
        val fromGeocoder = runCatching {
            if (!Geocoder.isPresent()) return@runCatching null
            @Suppress("DEPRECATION")
            val addr = Geocoder(ctx, Locale.getDefault()).getFromLocation(lat, lon, 1)?.firstOrNull()
            addr?.locality ?: addr?.subLocality ?: addr?.subAdminArea ?: addr?.adminArea
        }.getOrNull()?.takeIf { it.isNotBlank() }

        if (fromGeocoder != null) {
            cachedPlaceKey = key
            cachedPlaceName = fromGeocoder
            return fromGeocoder
        }

        // 2. Fallback: OpenStreetMap Nominatim reverse lookup (useful on head units without Google Geocoder).
        val fromNominatim = runCatching {
            val la = String.format(Locale.US, "%.3f", lat)
            val lo = String.format(Locale.US, "%.3f", lon)
            val body = httpGet("https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=$la&lon=$lo&zoom=12", timeoutMs = 6_000)
            val addr = JSONObject(body).optJSONObject("address") ?: return@runCatching null
            listOf("suburb", "town", "city", "village", "municipality", "county", "state")
                .firstNotNullOfOrNull { k -> addr.optString(k, "").takeIf { it.isNotBlank() } }
        }.getOrNull()

        if (fromNominatim != null) {
            cachedPlaceKey = key
            cachedPlaceName = fromNominatim
            return fromNominatim
        }

        return cachedPlaceName
    }

    private fun httpGet(url: String, timeoutMs: Int): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", "SharkOS-CE")
        }
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        private const val TAG = "SharkWeather"

        private fun coordKey(lat: Double, lon: Double): String =
            String.format(Locale.US, "%.2f,%.2f", lat, lon)

        /** WMO weather code -> short description. */
        fun describe(code: Int): String = when (code) {
            0 -> "Clear"
            1 -> "Mostly clear"
            2 -> "Partly cloudy"
            3 -> "Overcast"
            45, 48 -> "Fog"
            51, 53, 55, 56, 57 -> "Drizzle"
            61, 63, 66 -> "Rain"
            65, 67 -> "Heavy rain"
            71, 73, 75, 77 -> "Snow"
            80, 81 -> "Showers"
            82 -> "Heavy showers"
            85, 86 -> "Snow showers"
            95 -> "Thunderstorm"
            96, 99 -> "Storm with hail"
            else -> "—"
        }

        /** Wind bearing in degrees -> 8-point compass direction. */
        fun compassDir(deg: Int?): String? {
            if (deg == null) return null
            val dirs = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
            val idx = (((deg % 360) + 360 + 22) % 360) / 45
            return dirs[idx.coerceIn(0, 7)]
        }

        /** UV index -> short risk category. */
        fun uvCategory(uv: Double?): String = when {
            uv == null -> "—"
            uv < 3.0 -> "Low"
            uv < 6.0 -> "Moderate"
            uv < 8.0 -> "High"
            uv < 11.0 -> "Very high"
            else -> "Extreme"
        }

        /** Human-readable relative age for a weather fetch timestamp. */
        fun formatUpdatedAgo(fetchedAt: Long, nowMs: Long = System.currentTimeMillis()): String {
            if (fetchedAt <= 0L) return ""
            val mins = ((nowMs - fetchedAt) / 60_000L).coerceAtLeast(0L)
            return when {
                mins < 1L -> "Just now"
                mins < 60L -> "${mins}m ago"
                mins < 24 * 60L -> "Cached · ${mins / 60}h ago"
                else -> "Cached · ${mins / (24 * 60)}d ago"
            }
        }
    }
}

private fun optDoubleOrNull(o: JSONObject, key: String): Double? {
    if (!o.has(key) || o.isNull(key)) return null
    val v = o.optDouble(key)
    return if (v.isNaN()) null else v
}

private fun optDoubleAt(a: JSONArray?, i: Int): Double? {
    if (a == null || i < 0 || i >= a.length() || a.isNull(i)) return null
    val v = a.optDouble(i)
    return if (v.isNaN()) null else v
}

private fun optIntAt(a: JSONArray?, i: Int): Int? {
    if (a == null || i < 0 || i >= a.length() || a.isNull(i)) return null
    return a.optInt(i)
}
