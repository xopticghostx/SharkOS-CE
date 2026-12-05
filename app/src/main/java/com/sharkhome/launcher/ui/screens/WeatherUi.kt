package com.sharkhome.launcher.ui.screens

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AcUnit
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Dehaze
import androidx.compose.material.icons.rounded.Grain
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.NightsStay
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Umbrella
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material.icons.rounded.WbCloudy
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sharkhome.launcher.container
import com.sharkhome.launcher.ui.C
import com.sharkhome.launcher.ui.LocalAccent
import com.sharkhome.launcher.ui.components.DButton
import com.sharkhome.launcher.ui.components.DCard
import com.sharkhome.launcher.ui.components.Eyebrow
import com.sharkhome.launcher.ui.components.Hairline
import com.sharkhome.launcher.ui.components.LineSegmented
import com.sharkhome.launcher.ui.components.Radius4
import com.sharkhome.launcher.ui.components.T
import com.sharkhome.launcher.ui.components.fmt
import com.sharkhome.launcher.ui.components.prefsTick
import com.sharkhome.launcher.ui.components.rememberClock
import com.sharkhome.launcher.weather.DayForecast
import com.sharkhome.launcher.weather.HourForecast
import com.sharkhome.launcher.weather.Weather
import com.sharkhome.launcher.weather.WeatherPlace
import com.sharkhome.launcher.weather.WeatherRepository
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.TextStyle as DateTextStyle
import java.util.Locale

/** One clear picture per kind of weather: sun, moon, part cloud, cloud, fog, rain drop, snowflake, storm. */
internal fun weatherIcon(code: Int, day: Boolean): ImageVector = when (code) {
    0, 1 -> if (day) Icons.Rounded.WbSunny else Icons.Rounded.NightsStay
    2 -> Icons.Rounded.WbCloudy
    3 -> Icons.Rounded.Cloud
    45, 48 -> Icons.Rounded.Dehaze
    51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> Icons.Rounded.WaterDrop
    71, 73, 75, 77, 85, 86 -> Icons.Rounded.AcUnit
    95, 96, 99 -> Icons.Rounded.Bolt
    else -> Icons.Rounded.Cloud
}

/** Colour that goes with [weatherIcon], so the kind of weather reads at a glance: amber sun, blue rain, icy snow, amber storm. */
@Composable
internal fun weatherTint(code: Int, day: Boolean): Color = when (code) {
    0, 1 -> if (day) C.Warn else C.InkSecondary
    51, 53, 55, 56, 57, 61, 63, 65, 66, 67, 80, 81, 82 -> C.Link
    71, 73, 75, 77, 85, 86 -> C.Link
    95, 96, 99 -> C.Warn
    else -> C.InkSecondary
}

private fun formatHourLabel(timeIso: String, is24h: Boolean, index: Int): String {
    if (index == 0) return "Now"
    val ldt = runCatching { LocalDateTime.parse(timeIso) }.getOrNull() ?: return timeIso.takeLast(5)
    val h = ldt.hour
    return if (is24h) {
        String.format(Locale.US, "%02d:00", h)
    } else {
        val h12 = when {
            h == 0 -> 12
            h > 12 -> h - 12
            else -> h
        }
        "$h12 ${if (h < 12) "AM" else "PM"}"
    }
}

private fun formatShortClock(iso: String?, is24h: Boolean): String? {
    if (iso.isNullOrBlank()) return null
    val ldt = runCatching { LocalDateTime.parse(iso) }.getOrNull() ?: return iso.takeLast(5)
    val h = ldt.hour
    val m = ldt.minute
    return if (is24h) {
        String.format(Locale.US, "%02d:%02d", h, m)
    } else {
        val h12 = when {
            h == 0 -> 12
            h > 12 -> h - 12
            else -> h
        }
        String.format(Locale.US, "%d:%02d %s", h12, m, if (h < 12) "AM" else "PM")
    }
}

private fun formatShortDay(dateIso: String, isToday: Boolean = false): String {
    if (isToday) return "Today"
    return runCatching {
        LocalDate.parse(dateIso).dayOfWeek.getDisplayName(DateTextStyle.SHORT, Locale.getDefault())
    }.getOrDefault("")
}

@Composable
private fun uvTint(uv: Double?): Color = when {
    uv == null -> C.Ink
    uv >= 8.0 -> C.Alert
    uv >= 6.0 -> C.Warn
    else -> C.Ink
}

// ---------------------------------------------------------------- home widget

@Composable
internal fun WeatherWidget(
    spec: WidgetSpec,
    m: Modifier,
    onOpenDetail: () -> Unit,
    preview: Boolean = false,
) {
    val ctx = LocalContext.current
    val c = ctx.container
    prefsTick()
    val w by c.weather.weather.collectAsState()
    val status by c.weather.status.collectAsState()
    val loading by c.weather.loading.collectAsState()
    val now = rememberClock()
    val is24h = DateFormat.is24HourFormat(ctx)
    val hidden = spec.hidden
    val wx: Weather? = w

    DCard(
        modifier = m,
        padding = if (spec.w <= 2 || spec.h <= 2) 16.dp else 20.dp,
        spacing = 0.dp,
        onClick = if (preview) null else {
            {
                if (wx != null) onOpenDetail() else c.weather.refreshNow()
            }
        },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val cardH = maxHeight
            val compact = maxWidth < 370.dp || cardH < 215.dp
            val wide = maxWidth >= 560.dp
            val tall = cardH >= 385.dp

            if (wx == null) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    T("Weather", 24, FontWeight.SemiBold)
                    T(if (loading) "Fetching weather…" else status, 18, color = C.InkMuted, maxLines = 2)
                    Spacer(Modifier.weight(1f))
                    T("Tap to retry, or pin a city in ⚙ Options.", 15, color = C.InkMuted, maxLines = 2)
                }
                return@BoxWithConstraints
            }

            val today = wx.days.firstOrNull()
            val showLocation = "location" !in hidden
            val showDetails = "details" !in hidden && maxHeight >= 245.dp
            val showForecast = "forecast" !in hidden && maxHeight >= 255.dp
            val forecastMode = c.prefs.weatherForecastMode

            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp)) {
                if (showLocation) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = if (wx.isPinnedLocation) Icons.Rounded.PushPin else Icons.Rounded.LocationOn,
                            contentDescription = null,
                            tint = C.InkMuted,
                            modifier = Modifier.size(15.dp),
                        )
                        T(
                            text = wx.locationName ?: if (wx.isPinnedLocation) "Pinned city" else "Current location",
                            size = 15,
                            weight = FontWeight.Medium,
                            color = C.InkSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        val age = if (loading) "Refreshing…" else WeatherRepository.formatUpdatedAgo(wx.fetchedAt, now)
                        if (age.isNotBlank()) {
                            T(age, 13, color = C.InkMuted)
                        }
                    }
                }

                if (compact) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(weatherIcon(wx.code, wx.isDay), null, tint = weatherTint(wx.code, wx.isDay), modifier = Modifier.size(44.dp))
                        T("${wx.tempC.fmt(0)}°", 50, FontWeight.Light, lineHeight = 54)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            T(WeatherRepository.describe(wx.code), 18, FontWeight.Medium)
                            today?.let { d ->
                                val rainStr = d.rainPct?.let { " · $it%" } ?: ""
                                T("H ${d.maxC.fmt(0)}° L ${d.minC.fmt(0)}°$rainStr", 14, color = C.InkMuted)
                            }
                        }
                    }
                    if (cardH >= 165.dp) {
                        Spacer(Modifier.weight(1f))
                        val line = listOfNotNull(
                            wx.feelsC?.let { "Feels ${it.fmt(0)}°" },
                            wx.humidity?.let { "Hum $it%" },
                            wx.windKmh?.let { "${it.fmt(0)} km/h" },
                        ).joinToString(" · ")
                        if (line.isNotBlank()) T(line, 14, color = C.InkMuted)
                    }
                } else {
                    // Hero row
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        Icon(weatherIcon(wx.code, wx.isDay), null, tint = weatherTint(wx.code, wx.isDay), modifier = Modifier.size(58.dp))
                        T("${wx.tempC.fmt(0)}°", 64, FontWeight.Light, lineHeight = 68)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            T(WeatherRepository.describe(wx.code), 21, FontWeight.Medium)
                            val windStr = wx.windKmh?.let { wSpd ->
                                val dir = WeatherRepository.compassDir(wx.windDirDeg)?.let { " $it" } ?: ""
                                "Wind ${wSpd.fmt(0)} km/h$dir"
                            }
                            T(
                                listOfNotNull(wx.feelsC?.let { "Feels ${it.fmt(0)}°" }, windStr).joinToString(" · "),
                                15,
                                color = C.InkMuted,
                            )
                            today?.let { d ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    T("H ${d.maxC.fmt(0)}°  L ${d.minC.fmt(0)}°", 15, color = C.InkMuted)
                                    d.rainPct?.let { rp ->
                                        T(
                                            "· Rain $rp%",
                                            15,
                                            weight = if (rp >= 20) FontWeight.Medium else FontWeight.Normal,
                                            color = if (rp >= 20) C.Link else C.InkMuted,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Spare height is shared out around the metrics strip instead of leaving one big gap above the forecast.
                    Spacer(Modifier.weight(0.5f))

                    // Compact metrics strip (Humidity, UV, Gusts/Rain, Sun time)
                    if (showDetails) {
                        val sunLabel = if (wx.isDay) {
                            formatShortClock(today?.sunsetIso, is24h)?.let { "Sunset" to it }
                        } else {
                            formatShortClock(today?.sunriseIso, is24h)?.let { "Sunrise" to it }
                        }
                        val items = buildList {
                            wx.humidity?.let { add("Humidity" to "$it%") }
                            wx.uvIndex?.let { add("UV" to "${it.fmt(0)} ${WeatherRepository.uvCategory(it)}") }
                            wx.windGustKmh?.takeIf { it > (wx.windKmh ?: 0.0) + 5.0 }?.let {
                                add("Gusts" to "${it.fmt(0)} km/h")
                            } ?: wx.rainMm?.takeIf { it > 0.0 }?.let {
                                add("Rain" to "${it.fmt(1)} mm")
                            }
                            sunLabel?.let { add(it) }
                        }.take(if (wide) 4 else 3)

                        if (items.isNotEmpty()) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clip(Radius4)
                                    .background(C.P.btnLightest)
                                    .border(1.dp, C.Line, Radius4)
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                items.forEach { (lbl, value) ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        T(lbl, 13, color = C.InkMuted)
                                        T(
                                            value,
                                            14,
                                            FontWeight.Medium,
                                            color = if (lbl == "UV") uvTint(wx.uvIndex) else C.Ink,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.weight(0.5f))

                    // Bottom forecast strip(s)
                    if (showForecast) {
                        val wantHourly = forecastMode == "hourly" || forecastMode == "both"
                        val wantDaily = forecastMode == "daily" || (forecastMode == "both" && tall)

                        if (wantHourly && wx.hours.isNotEmpty()) {
                            val hourCount = if (wide) 7 else 5
                            HourlyStrip(wx.hours.take(hourCount), is24h, roomy = cardH >= 290.dp)
                        }
                        if (wantHourly && wantDaily && wx.hours.isNotEmpty() && wx.days.size > 1) {
                            Hairline()
                        }
                        if (wantDaily && wx.days.size > 1) {
                            val dayCount = if (wide) 5 else 4
                            DailyStrip(wx.days.drop(1).take(dayCount), roomy = cardH >= 290.dp && !(wantHourly && wantDaily))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HourlyStrip(hours: List<HourForecast>, is24h: Boolean, roomy: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        hours.forEachIndexed { idx, h ->
            Column(
                Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (roomy) 8.dp else 4.dp),
            ) {
                T(formatHourLabel(h.timeIso, is24h, idx), if (roomy) 16 else 14, color = if (idx == 0) C.Ink else C.InkMuted)
                Icon(weatherIcon(h.code, h.isDay), null, tint = weatherTint(h.code, h.isDay), modifier = Modifier.size(if (roomy) 40.dp else 26.dp))
                T("${h.tempC.fmt(0)}°", if (roomy) 20 else 16, FontWeight.Medium)
                val rp = h.rainPct
                T(
                    text = if (rp != null && rp > 0) "$rp%" else " ",
                    size = if (roomy) 15 else 13,
                    weight = if ((rp ?: 0) >= 20) FontWeight.Medium else FontWeight.Normal,
                    color = if ((rp ?: 0) >= 20) C.Link else C.InkMuted,
                )
            }
        }
    }
}

@Composable
private fun DailyStrip(days: List<DayForecast>, roomy: Boolean = false) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        days.forEach { d ->
            Column(
                Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (roomy) 8.dp else 4.dp),
            ) {
                T(formatShortDay(d.dateIso), if (roomy) 18 else 15, color = C.InkMuted)
                Icon(weatherIcon(d.code, true), null, tint = weatherTint(d.code, true), modifier = Modifier.size(if (roomy) 40.dp else 26.dp))
                T("${d.maxC.fmt(0)}° / ${d.minC.fmt(0)}°", if (roomy) 18 else 15, FontWeight.Medium)
                val rp = d.rainPct
                T(
                    text = if (rp != null && rp > 0) "$rp%" else " ",
                    size = if (roomy) 15 else 13,
                    weight = if ((rp ?: 0) >= 20) FontWeight.Medium else FontWeight.Normal,
                    color = if ((rp ?: 0) >= 20) C.Link else C.InkMuted,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- detail modal

@Composable
internal fun WeatherDetailModal(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val c = ctx.container
    val w by c.weather.weather.collectAsState()
    val loading by c.weather.loading.collectAsState()
    val now = rememberClock()
    val is24h = DateFormat.is24HourFormat(ctx)
    val accent = LocalAccent.current
    val wx = w ?: run { onClose(); return }
    val today = wx.days.firstOrNull()
    BackHandler(onBack = onClose)

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.7f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.width(minOf(1280.dp, maxWidth * 0.94f))
                .fillMaxHeight(0.88f)
                .clip(Radius4)
                .background(C.SurfaceCard)
                .border(1.dp, C.Line, Radius4)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // Header
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Icon(
                    imageVector = if (wx.isPinnedLocation) Icons.Rounded.PushPin else Icons.Rounded.LocationOn,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(26.dp),
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T(wx.locationName ?: if (wx.isPinnedLocation) "Pinned city" else "Current location", 28, FontWeight.Medium)
                    val sourceLabel = if (wx.isPinnedLocation) "Pinned city" else "GPS location"
                    val ageLabel = if (loading) "Refreshing…" else "Updated ${WeatherRepository.formatUpdatedAgo(wx.fetchedAt, now)}"
                    T("$sourceLabel · $ageLabel", 15, color = C.InkMuted)
                }
                DButton(
                    text = if (loading) "Refreshing…" else "Refresh",
                    onClick = { c.weather.refreshNow() },
                    height = 50.dp,
                    minWidth = 140.dp,
                )
                DButton("Close", onClose, selected = true, height = 50.dp, minWidth = 128.dp)
            }

            Hairline()

            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                // Hero + 6 live metrics
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    // Left Hero panel
                    Column(
                        Modifier.weight(0.36f)
                            .clip(Radius4)
                            .background(C.P.btnLightest)
                            .border(1.dp, C.Line, Radius4)
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            Icon(weatherIcon(wx.code, wx.isDay), null, tint = weatherTint(wx.code, wx.isDay), modifier = Modifier.size(64.dp))
                            T("${wx.tempC.fmt(0)}°", 74, FontWeight.Light, lineHeight = 78)
                        }
                        T(WeatherRepository.describe(wx.code), 22, FontWeight.Medium)
                        val feelsHighLow = listOfNotNull(
                            wx.feelsC?.let { "Feels like ${it.fmt(0)}°" },
                            today?.let { "H ${it.maxC.fmt(0)}° · L ${it.minC.fmt(0)}°" },
                        ).joinToString("  ·  ")
                        if (feelsHighLow.isNotBlank()) T(feelsHighLow, 15, color = C.InkMuted)
                    }

                    // Right 3x2 Metrics grid
                    Column(Modifier.weight(0.64f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            MetricBox(
                                label = "Humidity",
                                value = wx.humidity?.let { "$it%" } ?: "—",
                                sub = "Relative humidity",
                                modifier = Modifier.weight(1f),
                            )
                            MetricBox(
                                label = "UV Index",
                                value = wx.uvIndex?.fmt(1) ?: "—",
                                sub = WeatherRepository.uvCategory(wx.uvIndex) + (today?.uvMax?.let { " · Max ${it.fmt(0)}" } ?: ""),
                                valueColor = uvTint(wx.uvIndex),
                                modifier = Modifier.weight(1f),
                            )
                            val dir = WeatherRepository.compassDir(wx.windDirDeg)?.let { " $it" } ?: ""
                            MetricBox(
                                label = "Wind",
                                value = wx.windKmh?.let { "${it.fmt(0)} km/h$dir" } ?: "—",
                                sub = wx.windGustKmh?.let { "Gusts ${it.fmt(0)} km/h" } ?: "Surface wind",
                                modifier = Modifier.weight(1f),
                            )
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val rainToday = listOfNotNull(
                                today?.rainPct?.let { "Today $it%" },
                                today?.rainMm?.let { "${it.fmt(1)} mm" },
                            ).joinToString(" · ").ifBlank { "No rain expected" }
                            MetricBox(
                                label = "Rain",
                                value = wx.rainMm?.let { "${it.fmt(1)} mm" } ?: "0.0 mm",
                                sub = rainToday,
                                valueColor = if ((today?.rainPct ?: 0) >= 20) C.Link else C.Ink,
                                modifier = Modifier.weight(1f),
                            )
                            val sunrise = formatShortClock(today?.sunriseIso, is24h) ?: "—"
                            val sunset = formatShortClock(today?.sunsetIso, is24h) ?: "—"
                            MetricBox(
                                label = "Sun",
                                value = "$sunrise / $sunset",
                                sub = "Sunrise / Sunset",
                                modifier = Modifier.weight(1f),
                            )
                            MetricBox(
                                label = "Pressure",
                                value = wx.pressureHpa?.let { "${it.fmt(0)} hPa" } ?: "—",
                                sub = "Surface pressure",
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                // Next 24 hours strip
                if (wx.hours.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Eyebrow("Next 24 hours")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            itemsIndexed(wx.hours) { idx, h ->
                                Column(
                                    Modifier.width(108.dp)
                                        .clip(Radius4)
                                        .background(if (idx == 0) accent.copy(alpha = 0.12f) else C.P.btnLightest)
                                        .border(1.dp, if (idx == 0) accent else C.Line, Radius4)
                                        .padding(vertical = 12.dp, horizontal = 8.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    T(
                                        formatHourLabel(h.timeIso, is24h, idx),
                                        14,
                                        weight = if (idx == 0) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (idx == 0) accent else C.InkMuted,
                                    )
                                    Icon(weatherIcon(h.code, h.isDay), null, tint = weatherTint(h.code, h.isDay), modifier = Modifier.size(30.dp))
                                    T("${h.tempC.fmt(0)}°", 21, FontWeight.Medium)
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        val rp = h.rainPct ?: 0
                                        Icon(
                                            Icons.Rounded.WaterDrop,
                                            null,
                                            tint = if (rp >= 20) C.Link else C.InkMuted.copy(alpha = 0.5f),
                                            modifier = Modifier.size(13.dp),
                                        )
                                        T(
                                            "$rp%",
                                            14,
                                            weight = if (rp >= 20) FontWeight.Medium else FontWeight.Normal,
                                            color = if (rp >= 20) C.Link else C.InkMuted,
                                        )
                                    }
                                    h.windKmh?.let { T("${it.fmt(0)} km/h", 13, color = C.InkMuted) }
                                }
                            }
                        }
                    }
                }

                // 7-day forecast table
                if (wx.days.isNotEmpty()) {
                    val weekMin = wx.days.minOf { it.minC }
                    val weekMax = wx.days.maxOf { it.maxC }
                    val span = (weekMax - weekMin).coerceAtLeast(1.0)

                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Eyebrow("${wx.days.size}-day forecast")
                        Column(
                            Modifier.fillMaxWidth()
                                .clip(Radius4)
                                .background(C.P.btnLightest)
                                .border(1.dp, C.Line, Radius4),
                        ) {
                            wx.days.forEachIndexed { idx, d ->
                                if (idx > 0) Hairline()
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    T(
                                        formatShortDay(d.dateIso, isToday = idx == 0),
                                        18,
                                        weight = if (idx == 0) FontWeight.SemiBold else FontWeight.Medium,
                                        modifier = Modifier.width(90.dp),
                                    )
                                    Icon(weatherIcon(d.code, true), null, tint = weatherTint(d.code, true), modifier = Modifier.size(28.dp))
                                    T(WeatherRepository.describe(d.code), 17, color = C.InkSecondary, modifier = Modifier.weight(1f))

                                    // Rain % + mm
                                    val rp = d.rainPct ?: 0
                                    val rainText = buildString {
                                        append("$rp%")
                                        val mm = d.rainMm
                                        if (mm != null && mm >= 0.1) append(" · ${mm.fmt(1)} mm")
                                    }
                                    Row(
                                        Modifier.width(150.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.WaterDrop,
                                            null,
                                            tint = if (rp >= 20) C.Link else C.InkMuted.copy(alpha = 0.45f),
                                            modifier = Modifier.size(15.dp),
                                        )
                                        T(
                                            rainText,
                                            15,
                                            weight = if (rp >= 20) FontWeight.Medium else FontWeight.Normal,
                                            color = if (rp >= 20) C.Link else C.InkMuted,
                                        )
                                    }

                                    // UV Max
                                    T(
                                        d.uvMax?.let { "UV ${it.fmt(0)}" } ?: "",
                                        15,
                                        color = if ((d.uvMax ?: 0.0) >= 6.0) uvTint(d.uvMax) else C.InkMuted,
                                        modifier = Modifier.width(68.dp),
                                    )

                                    // Min — range bar — Max
                                    T("${d.minC.fmt(0)}°", 17, color = C.InkMuted, align = TextAlign.End, modifier = Modifier.width(46.dp))
                                    TempRangeBar(
                                        startFrac = ((d.minC - weekMin) / span).toFloat().coerceIn(0f, 1f),
                                        endFrac = ((d.maxC - weekMin) / span).toFloat().coerceIn(0f, 1f),
                                        color = accent,
                                        modifier = Modifier.width(150.dp),
                                    )
                                    T("${d.maxC.fmt(0)}°", 17, FontWeight.Medium, align = TextAlign.End, modifier = Modifier.width(46.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricBox(
    label: String,
    value: String,
    sub: String,
    modifier: Modifier = Modifier,
    valueColor: Color = C.Ink,
) {
    Column(
        modifier.clip(Radius4)
            .background(C.P.btnLightest)
            .border(1.dp, C.Line, Radius4)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        T(label, 14, color = C.InkMuted)
        T(value, 22, FontWeight.Medium, color = valueColor)
        T(sub, 13, color = C.InkMuted)
    }
}

@Composable
private fun TempRangeBar(startFrac: Float, endFrac: Float, color: Color, modifier: Modifier = Modifier) {
    val safeStart = startFrac.coerceIn(0f, 0.92f)
    val widthFrac = (endFrac - safeStart).coerceIn(0.08f, 1f - safeStart)
    BoxWithConstraints(
        modifier.height(8.dp).clip(RoundedCornerShape(4.dp)).background(C.Raised),
    ) {
        Box(
            Modifier
                .padding(start = maxWidth * safeStart)
                .width(maxWidth * widthFrac)
                .fillMaxHeight()
                .clip(RoundedCornerShape(4.dp))
                .background(color),
        )
    }
}

// ---------------------------------------------------------------- widget options

@Composable
internal fun WeatherWidgetOptions() {
    val c = LocalContext.current.container
    val accent = LocalAccent.current
    val scope = rememberCoroutineScope()
    prefsTick()

    val forecastModes = listOf("daily", "hourly", "both")
    val forecastLabels = listOf("5-Day", "Hourly", "Both (tall)")
    T("Forecast strip", 20, FontWeight.Medium, C.InkSecondary)
    LineSegmented(
        options = forecastLabels,
        selected = forecastModes.indexOf(c.prefs.weatherForecastMode).coerceAtLeast(0),
        onSelect = { c.prefs.weatherForecastMode = forecastModes[it] },
    )
    T(
        when (c.prefs.weatherForecastMode) {
            "hourly" -> "Shows the next 5–7 hours with temperature and rain chance on the home card."
            "both" -> "Shows both Hourly and 5-Day when resized to 4+ rows tall (Hourly on shorter cards)."
            else -> "Shows the next 4–5 days with high/low temperatures and rain chance."
        },
        14,
        color = C.InkMuted,
        maxLines = 2,
    )

    T("Location", 20, FontWeight.Medium, C.InkSecondary)
    val useGps = c.prefs.weatherUseGps
    LineSegmented(
        options = listOf("Follow GPS", "Pinned city"),
        selected = if (useGps) 0 else 1,
        onSelect = { idx ->
            c.prefs.weatherUseGps = (idx == 0)
            c.weather.onSettingsChanged()
        },
    )

    val pinnedName = c.prefs.weatherPinnedName
    val hasPinned = pinnedName.isNotBlank() && c.prefs.weatherPinnedLat != null && c.prefs.weatherPinnedLon != null
    if (hasPinned) {
        Row(
            Modifier.fillMaxWidth()
                .clip(Radius4)
                .background(C.P.btnLightest)
                .border(1.dp, C.Line, Radius4)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Rounded.PushPin, null, tint = accent, modifier = Modifier.size(18.dp))
            Column(Modifier.weight(1f)) {
                T("Pinned city: $pinnedName", 16, FontWeight.Medium)
                T(
                    if (useGps) "Used as fallback when GPS has no fix" else "Active location for Weather widget",
                    13,
                    color = C.InkMuted,
                )
            }
            DButton("Clear", { c.weather.clearPinnedPlace() }, height = 42.dp, textSize = 15)
        }
    } else if (!useGps) {
        T("Search and tap a city below to pin it.", 14, color = C.Warn)
    }

    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var searchedOnce by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<WeatherPlace>>(emptyList()) }

    fun runSearch() {
        val q = query.trim()
        if (q.length < 2 || searching) return
        searching = true
        searchedOnce = true
        scope.launch {
            results = c.weather.searchPlaces(q)
            searching = false
        }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).height(52.dp).clip(Radius4).background(C.Field)
                .border(1.dp, C.Line, Radius4).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.weight(1f)) {
                if (query.isEmpty()) T("Search city (e.g. Brisbane, Sydney)…", 17, color = C.InkMuted)
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = C.Ink, fontSize = 17.sp, fontWeight = FontWeight.Medium),
                    cursorBrush = SolidColor(accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (query.isNotEmpty()) {
                T(
                    "Clear",
                    14,
                    FontWeight.Medium,
                    C.InkMuted,
                    modifier = Modifier.clickable { query = ""; results = emptyList(); searchedOnce = false }
                        .defaultMinSize(minWidth = 48.dp, minHeight = 40.dp)
                        .padding(8.dp),
                )
            }
        }
        DButton(
            text = if (searching) "Searching…" else "Search",
            onClick = ::runSearch,
            height = 52.dp,
            minWidth = 128.dp,
        )
    }

    if (results.isNotEmpty()) {
        Column(
            Modifier.fillMaxWidth()
                .clip(Radius4)
                .background(C.P.btnLightest)
                .border(1.dp, C.Line, Radius4),
        ) {
            results.forEachIndexed { idx, place ->
                if (idx > 0) Hairline()
                Row(
                    Modifier.fillMaxWidth()
                        .clickable {
                            c.weather.setPinnedPlace(place, switchToPinned = !useGps)
                            results = emptyList()
                            query = ""
                            searchedOnce = false
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Rounded.LocationOn, null, tint = C.InkSecondary, modifier = Modifier.size(18.dp))
                    Column(Modifier.weight(1f)) {
                        T(place.name, 17, FontWeight.Medium)
                        if (place.subtitle.isNotBlank()) T(place.subtitle, 14, color = C.InkMuted)
                    }
                    T("Pin", 15, FontWeight.Medium, C.Link)
                }
            }
        }
    } else if (searchedOnce && !searching) {
        T("No matching cities found.", 14, color = C.InkMuted)
    }
    T(
        "In Follow GPS mode, a pinned city also acts as an automatic fallback if GPS hasn't locked yet.",
        14,
        color = C.InkMuted,
        maxLines = 2,
    )
}
