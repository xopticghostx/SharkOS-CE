package com.sharkhome.launcher.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sharkhome.launcher.container
import com.sharkhome.launcher.homeassistant.HaCapabilities
import com.sharkhome.launcher.homeassistant.HaEntity
import com.sharkhome.launcher.homeassistant.HaFriendly
import com.sharkhome.launcher.homeassistant.HaServiceCall
import com.sharkhome.launcher.homeassistant.HaServicePayloads
import com.sharkhome.launcher.homeassistant.HaTabCard
import com.sharkhome.launcher.homeassistant.HaTabStore
import com.sharkhome.launcher.ui.C
import com.sharkhome.launcher.ui.LocalAccent
import com.sharkhome.launcher.ui.components.BtnStyle
import com.sharkhome.launcher.ui.components.ChevronButton
import com.sharkhome.launcher.ui.components.DButton
import com.sharkhome.launcher.ui.components.DCard
import com.sharkhome.launcher.ui.components.DsIcon
import com.sharkhome.launcher.ui.components.Eyebrow
import com.sharkhome.launcher.ui.components.Hairline
import com.sharkhome.launcher.ui.components.Ic
import com.sharkhome.launcher.ui.components.LineSegmented
import com.sharkhome.launcher.ui.components.PillSwitch
import com.sharkhome.launcher.ui.components.Radius4
import com.sharkhome.launcher.ui.components.T
import com.sharkhome.launcher.ui.components.prefsTick
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Per-widget Home Assistant configuration encoded inside [WidgetSpec.param] using delimiter-safe characters
 * ("title|entity1~entity2~..."). Empty entity list means "use Prefs.haDefaultEntities".
 */
internal data class HaWidgetConfig(
    val title: String = "Home Assistant",
    val entities: List<String> = emptyList(),
) {
    fun encode(): String {
        val cleanTitle = title.trim().replace(",", " ").replace(";", " ").replace("|", " ").ifBlank { "Home Assistant" }
        val cleanIds = entities.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        return if (cleanTitle == "Home Assistant" && cleanIds.isEmpty()) "" else "$cleanTitle|${cleanIds.joinToString("~")}"
    }

    companion object {
        fun parse(param: String?): HaWidgetConfig {
            if (param.isNullOrBlank()) return HaWidgetConfig()
            val idx = param.indexOf('|')
            if (idx < 0) return HaWidgetConfig(title = param.trim().ifBlank { "Home Assistant" })
            val title = param.substring(0, idx).trim().ifBlank { "Home Assistant" }
            val ids = param.substring(idx + 1).split('~').map { it.trim() }.filter { it.isNotBlank() }
            return HaWidgetConfig(title = title, entities = ids)
        }
    }
}

private val PREVIEW_ENTITIES = listOf(
    HaEntity("sensor.solar_power", "sensor", "Solar", "4.2", "kW", "power", null, null, null),
    HaEntity("sensor.home_battery", "sensor", "Home Battery", "88", "%", "battery", null, null, null),
    HaEntity("sensor.living_room_temp", "sensor", "Living Room", "22.5", "°C", "temperature", null, null, null),
    HaEntity("binary_sensor.front_gate", "binary_sensor", "Front Gate", "off", null, "door", null, null, null),
    HaEntity("cover.garage_door", "cover", "Garage Door", "closed", null, "garage_door", null, null, null),
    HaEntity("light.driveway", "light", "Driveway", "on", null, null, null, null, null),
)

@Composable
internal fun HomeAssistantWidget(
    spec: WidgetSpec,
    m: Modifier,
    preview: Boolean = false,
    onOpenSettings: () -> Unit,
    onOpenTab: () -> Unit = onOpenSettings,
    onOpenDetail: (String) -> Unit = {},
) {
    prefsTick()
    val c = LocalContext.current.container
    val status by c.homeAssistant.status.collectAsState()
    val allEntities by c.homeAssistant.entities.collectAsState()
    val cfg = remember(spec.param) { HaWidgetConfig.parse(spec.param) }
    val selectedIds = if (cfg.entities.isNotEmpty()) cfg.entities else c.prefs.haDefaultEntities
    val items = if (preview) {
        PREVIEW_ENTITIES
    } else {
        selectedIds.mapNotNull { allEntities[it] }
    }
    val sensors = items.filter { it.isSensor }
    val controls = items.filter { it.isControl }
    val accent = LocalAccent.current

    DCard(m, spacing = 12.dp, padding = 20.dp) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DsIcon(Ic.HomeAssistant, if (preview || status.connected) accent else C.InkMuted, 20.dp)
            T(
                cfg.title,
                22,
                FontWeight.SemiBold,
                modifier = Modifier.weight(1f).clickable(enabled = !preview) {
                    if (status.configured) onOpenTab() else onOpenSettings()
                },
            )
            if (preview) {
                T("Local", 14, color = C.InkMuted)
            } else if (!status.configured) {
                T("Setup ▸", 15, color = C.Link, modifier = Modifier.clickable(onClick = onOpenSettings))
            } else {
                Row(
                    Modifier
                        .clip(Radius4)
                        .clickable { c.homeAssistant.refreshNow() }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (status.connected) C.Ok else C.Alert),
                    )
                    T(
                        if (status.connected) status.endpointLabel.ifBlank { "Online" } else "Offline",
                        14,
                        color = if (status.connected) C.InkMuted else C.Alert,
                    )
                }
                T(
                    "Full ▸",
                    15,
                    FontWeight.Medium,
                    C.Link,
                    modifier = Modifier.clip(Radius4).clickable(onClick = onOpenTab).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }

        if (!preview && !status.configured) {
            Column(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            ) {
                T(
                    "Connect Home Assistant to view live sensors and control lights, climate, or scenes.",
                    16,
                    color = C.InkMuted,
                    maxLines = 3,
                )
                DButton(
                    text = "Set up Home Assistant",
                    onClick = onOpenSettings,
                    style = BtnStyle.Primary,
                    height = 50.dp,
                    textSize = 16,
                )
            }
            return@DCard
        }

        if (!preview && items.isEmpty()) {
            Column(
                Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
            ) {
                val msg = when {
                    !status.connected && status.error != null -> status.error ?: "Unable to reach Home Assistant."
                    status.entityCount == 0 -> "Connecting to Home Assistant…"
                    else -> "No sensors or controls picked yet. Use ⚙ Options or Settings › Home Assistant to pick entities."
                }
                T(msg, 15, color = if (!status.connected && status.error != null) C.Alert else C.InkMuted, maxLines = 3)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DButton("Pick entities", onOpenSettings, height = 46.dp, textSize = 15)
                    DButton("Retry", { c.homeAssistant.refreshNow() }, height = 46.dp, textSize = 15)
                }
            }
            return@DCard
        }

        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (sensors.isNotEmpty()) {
                val cols = if (spec.w <= 2) 1 else 2
                sensors.chunked(cols).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { entity ->
                            HaEntityTile(
                                entity = entity,
                                busy = false,
                                preview = preview,
                                enableLongPress = false,
                                modifier = Modifier.weight(1f),
                                onPrimaryClick = {},
                                onOpenDetail = { if (!preview) onOpenDetail(entity.entityId) },
                            )
                        }
                        repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            if (controls.isNotEmpty()) {
                val cols = if (spec.w <= 2) 1 else 2
                controls.chunked(cols).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { entity ->
                            HaEntityTile(
                                entity = entity,
                                busy = !preview && status.busyEntityId == entity.entityId,
                                preview = preview,
                                enableLongPress = false,
                                modifier = Modifier.weight(1f),
                                onPrimaryClick = { if (!preview) c.homeAssistant.trigger(entity) },
                                onOpenDetail = { if (!preview) onOpenDetail(entity.entityId) },
                            )
                        }
                        repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/**
 * Shared HA entity tile used across both Home widgets and [HomeAssistantTabScreen]:
 * - Sensor / read-only & multi-option domains (`climate`, `select`, `number`, `media_player`, `vacuum`, `sensor`, `binary_sensor`):
 *   tapping the tile opens [HaEntityDetailModal] directly.
 * - Quick-toggle / action domains (`light`, `switch`, `input_boolean`, `fan`, `cover`, `lock`, `scene`, `script`, `button`):
 *   tapping the tile invokes [onPrimaryClick] directly; tapping the trailing extra-options pill (`⋯`) — or long-pressing
 *   when [enableLongPress] is true (e.g. in the HA sidebar tab) — opens [HaEntityDetailModal].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HaEntityTile(
    entity: HaEntity,
    busy: Boolean,
    preview: Boolean = false,
    enableLongPress: Boolean = false,
    modifier: Modifier = Modifier,
    onPrimaryClick: () -> Unit,
    onOpenDetail: () -> Unit,
) {
    val accent = LocalAccent.current
    if (entity.isSensor) {
        val valueColor = when {
            entity.isAlert -> C.Alert
            entity.isActive -> accent
            entity.isUnavailable -> C.InkMuted
            else -> C.Ink
        }
        Column(
            modifier
                .clip(Radius4)
                .background(C.SurfacePanel)
                .let { if (!C.P.dark) it.border(1.dp, C.Line, Radius4) else it }
                .clickable(enabled = !preview, onClickLabel = "${entity.name} details") { onOpenDetail() }
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            T(entity.name, 13, color = C.InkMuted, maxLines = 1)
            T(entity.displayValue(), 20, FontWeight.SemiBold, valueColor, maxLines = 1)
        }
        return
    }

    val active = entity.isActive
    val alert = entity.isAlert
    val bg = when {
        alert -> C.Alert
        active -> accent
        else -> C.P.btnLightest
    }
    val fg = if (alert || active) C.OnAccent else C.P.btnInk
    val subFg = if (alert || active) C.OnAccent.copy(alpha = 0.8f) else C.InkMuted
    val pillBg = if (alert || active) C.OnAccent.copy(alpha = 0.16f) else C.SurfacePanel
    val tapModifier = when {
        preview -> Modifier
        entity.isQuickToggle && enableLongPress -> Modifier.combinedClickable(
            enabled = !busy,
            onClickLabel = entity.name,
            onLongClickLabel = "${entity.name} options",
            onClick = onPrimaryClick,
            onLongClick = onOpenDetail,
        )
        entity.isQuickToggle -> Modifier.clickable(enabled = !busy, onClickLabel = entity.name, onClick = onPrimaryClick)
        else -> Modifier.clickable(enabled = !busy, onClickLabel = "${entity.name} options", onClick = onOpenDetail)
    }

    Row(
        modifier
            .height(58.dp)
            .clip(Radius4)
            .background(bg)
            .let { if (!active && !alert && !C.P.dark) it.border(1.dp, C.Line, Radius4) else it }
            .then(tapModifier)
            .padding(start = 14.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
            T(entity.name, 15, FontWeight.Medium, fg, maxLines = 1)
            T(if (busy) "Sending…" else entity.controlSubLabel(), 13, color = subFg, maxLines = 1)
        }
        if (entity.isQuickToggle) {
            Box(
                Modifier
                    .size(34.dp)
                    .clip(Radius4)
                    .background(pillBg)
                    .let { if (!active && !alert && !C.P.dark) it.border(1.dp, C.Line, Radius4) else it }
                    .clickable(enabled = !preview, onClickLabel = "${entity.name} options") { onOpenDetail() },
                contentAlignment = Alignment.Center,
            ) {
                T("⋯", 16, FontWeight.Bold, fg)
            }
        } else {
            T("▸", 15, FontWeight.SemiBold, subFg)
        }
    }
}

// ---------------------------------------------------------------- universal detail / extra options modal (R1)

@Composable
internal fun HaEntityDetailModal(
    entity: HaEntity,
    busy: Boolean,
    onCallService: (HaServiceCall) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val accent = LocalAccent.current
    val caps = remember(entity) { HaCapabilities.from(entity) }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.7f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .width(minOf(980.dp, maxWidth * 0.94f))
                .heightIn(max = maxHeight * 0.88f)
                .clip(Radius4)
                .background(C.SurfaceCard)
                .border(1.dp, C.Line, Radius4)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            // Header
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                DsIcon(Ic.HomeAssistant, accent, 26.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T(entity.name, 26, FontWeight.Medium, maxLines = 1)
                    val updated = formatHaUpdated(entity.lastUpdated)
                    val subtitle = buildString {
                        append(entity.entityId)
                        append(" · ")
                        append(entity.domain)
                        if (updated != null) append(" · $updated")
                    }
                    T(subtitle, 14, color = C.InkMuted, maxLines = 1)
                }
                Box(
                    Modifier
                        .clip(Radius4)
                        .background(
                            when {
                                entity.isAlert -> C.Alert.copy(alpha = 0.16f)
                                entity.isActive -> accent.copy(alpha = 0.16f)
                                else -> C.SurfacePanel
                            },
                        )
                        .border(
                            1.dp,
                            when {
                                entity.isAlert -> C.Alert
                                entity.isActive -> accent
                                else -> C.Line
                            },
                            Radius4,
                        )
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    T(
                        if (busy) "Sending…" else entity.displayValue(),
                        16,
                        FontWeight.SemiBold,
                        color = when {
                            entity.isAlert -> C.Alert
                            entity.isActive -> accent
                            entity.isUnavailable -> C.InkMuted
                            else -> C.Ink
                        },
                    )
                }
                DButton("Close", onClose, selected = true, height = 50.dp, minWidth = 128.dp)
            }

            Hairline()

            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                when (caps) {
                    is HaCapabilities.Climate -> ClimateDetailBody(entity, caps, onCallService)
                    is HaCapabilities.Light -> LightDetailBody(entity, caps, onCallService)
                    is HaCapabilities.Fan -> FanDetailBody(entity, caps, onCallService)
                    is HaCapabilities.Cover -> CoverDetailBody(entity, caps, onCallService)
                    is HaCapabilities.Select -> SelectDetailBody(entity, caps, onCallService)
                    is HaCapabilities.NumberValue -> NumberDetailBody(entity, caps, onCallService)
                    is HaCapabilities.MediaPlayer -> MediaPlayerDetailBody(entity, caps, onCallService)
                    is HaCapabilities.Vacuum -> VacuumDetailBody(entity, caps, onCallService)
                    is HaCapabilities.Lock -> LockDetailBody(entity, caps, onCallService)
                    is HaCapabilities.Toggle -> ToggleDetailBody(entity, caps, onCallService)
                    is HaCapabilities.Trigger -> TriggerDetailBody(entity, caps, onCallService)
                    is HaCapabilities.ReadOnly -> ReadOnlyDetailBody(entity)
                }

                AttributesTable(entity)
            }
        }
    }
}

@Composable
private fun ClimateDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.Climate,
    onCallService: (HaServiceCall) -> Unit,
) {
    val unit = entity.unit ?: "°C"
    val accent = LocalAccent.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (caps.currentTemp != null) {
            DetailMetricBox("Current Temperature", "${fmtClean(caps.currentTemp)}$unit", Modifier.weight(1f))
        }
        DetailMetricBox(
            "HVAC State",
            HaEntity.prettyMode(caps.currentHvacMode ?: entity.state),
            Modifier.weight(1f),
            valueColor = if (entity.isActive) accent else C.Ink,
        )
        if (caps.currentFanMode != null) {
            DetailMetricBox("Fan", HaEntity.prettyMode(caps.currentFanMode), Modifier.weight(1f))
        }
        if (caps.currentSwingMode != null) {
            DetailMetricBox("Swing", HaEntity.prettyMode(caps.currentSwingMode), Modifier.weight(1f))
        }
    }

    if (caps.canSetTemp) {
        val baseTemp = caps.targetTemp ?: caps.minTemp ?: 22.0
        val minT = caps.minTemp
        val maxT = caps.maxTemp
        DetailSection("Target Temperature") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Radius4)
                    .background(C.SurfacePanel)
                    .border(1.dp, C.Line, Radius4)
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ChevronButton(Ic.Minus, "Decrease temperature", {
                    val next = ((baseTemp - caps.tempStep) * 10.0).roundToInt() / 10.0
                    val clamped = next.let { v -> if (minT != null) maxOf(minT, v) else v }
                    onCallService(HaServicePayloads.climateSetTemperature(entity.entityId, clamped))
                }, size = 64.dp, iconSize = 28.dp)
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    T(
                        caps.targetTemp?.let { "${fmtClean(it)}$unit" } ?: "—",
                        32,
                        FontWeight.SemiBold,
                    )
                    if (minT != null && maxT != null) {
                        T("Range ${fmtClean(minT)}–${fmtClean(maxT)}$unit · step ${fmtClean(caps.tempStep)}", 13, color = C.InkMuted)
                    }
                }
                ChevronButton(Ic.Plus, "Increase temperature", {
                    val next = ((baseTemp + caps.tempStep) * 10.0).roundToInt() / 10.0
                    val clamped = next.let { v -> if (maxT != null) minOf(maxT, v) else v }
                    onCallService(HaServicePayloads.climateSetTemperature(entity.entityId, clamped))
                }, size = 64.dp, iconSize = 28.dp)
            }
        }
    }

    if (caps.hvacModes.isNotEmpty()) {
        DetailSection("HVAC Mode") {
            OptionChipSelector(
                options = caps.hvacModes,
                selected = caps.currentHvacMode,
                onSelect = { onCallService(HaServicePayloads.climateSetHvacMode(entity.entityId, it)) },
            )
        }
    }

    if (caps.fanModes.isNotEmpty()) {
        DetailSection("Fan Speed") {
            OptionChipSelector(
                options = caps.fanModes,
                selected = caps.currentFanMode,
                onSelect = { onCallService(HaServicePayloads.climateSetFanMode(entity.entityId, it)) },
            )
        }
    }

    if (caps.swingModes.isNotEmpty()) {
        DetailSection("Swing Mode") {
            OptionChipSelector(
                options = caps.swingModes,
                selected = caps.currentSwingMode,
                onSelect = { onCallService(HaServicePayloads.climateSetSwingMode(entity.entityId, it)) },
            )
        }
    }
}

@Composable
private fun LightDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.Light,
    onCallService: (HaServiceCall) -> Unit,
) {
    DetailSection("Power") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DButton(
                text = "Turn On",
                onClick = { onCallService(HaServicePayloads.lightTurnOn(entity.entityId)) },
                selected = caps.isOn,
                modifier = Modifier.weight(1f),
            )
            DButton(
                text = "Turn Off",
                onClick = { onCallService(HaServicePayloads.lightTurnOff(entity.entityId)) },
                selected = !caps.isOn,
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (caps.supportsBrightness) {
        val curPct = caps.brightnessPct ?: if (caps.isOn) 100 else 0
        DetailSection("Brightness (${curPct}%)") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(Radius4)
                        .background(C.SurfacePanel)
                        .border(1.dp, C.Line, Radius4)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ChevronButton(Ic.Minus, "Dimmer", {
                        val next = (curPct - 10).coerceIn(0, 100)
                        onCallService(HaServicePayloads.lightTurnOn(entity.entityId, brightnessPct = next))
                    }, size = 48.dp)
                    PercentStepBar(
                        percent = curPct,
                        onPick = { pct -> onCallService(HaServicePayloads.lightTurnOn(entity.entityId, brightnessPct = pct)) },
                        modifier = Modifier.weight(1f),
                    )
                    ChevronButton(Ic.Plus, "Brighter", {
                        val next = (curPct + 10).coerceIn(0, 100)
                        onCallService(HaServicePayloads.lightTurnOn(entity.entityId, brightnessPct = next))
                    }, size = 48.dp)
                }
            }
        }
    }

    if (caps.supportsColorTemp) {
        val minK = caps.minKelvin ?: 2700
        val maxK = caps.maxKelvin ?: 6500
        val curK = caps.kelvin ?: ((minK + maxK) / 2)
        DetailSection("Color Temperature (${curK} K)") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(Radius4)
                        .background(C.SurfacePanel)
                        .border(1.dp, C.Line, Radius4)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ChevronButton(Ic.Minus, "Warmer", {
                        val next = (curK - 300).coerceIn(minK, maxK)
                        onCallService(HaServicePayloads.lightTurnOn(entity.entityId, colorTempKelvin = next))
                    }, size = 48.dp)
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        T("${curK} K", 20, FontWeight.SemiBold)
                        T("${minK} K (Warm) – ${maxK} K (Cool)", 13, color = C.InkMuted)
                    }
                    ChevronButton(Ic.Plus, "Cooler", {
                        val next = (curK + 300).coerceIn(minK, maxK)
                        onCallService(HaServicePayloads.lightTurnOn(entity.entityId, colorTempKelvin = next))
                    }, size = 48.dp)
                }
                val presets = listOf(minK, (minK + maxK) / 2, maxK).distinct()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    presets.forEach { k ->
                        DButton(
                            text = "${k}K",
                            onClick = { onCallService(HaServicePayloads.lightTurnOn(entity.entityId, colorTempKelvin = k)) },
                            selected = abs(curK - k) <= 150,
                            modifier = Modifier.weight(1f),
                            height = 46.dp,
                            textSize = 15,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FanDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.Fan,
    onCallService: (HaServiceCall) -> Unit,
) {
    DetailSection("Power") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DButton(
                text = "Turn On",
                onClick = { onCallService(HaServicePayloads.fanTurnOn(entity.entityId)) },
                selected = caps.isOn,
                modifier = Modifier.weight(1f),
            )
            DButton(
                text = "Turn Off",
                onClick = { onCallService(HaServicePayloads.fanTurnOff(entity.entityId)) },
                selected = !caps.isOn,
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (caps.supportsSpeed) {
        val step = caps.percentageStep.roundToInt().coerceAtLeast(1)
        val curPct = caps.percentage ?: if (caps.isOn) 100 else 0
        DetailSection("Fan Speed (${curPct}%)") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Radius4)
                    .background(C.SurfacePanel)
                    .border(1.dp, C.Line, Radius4)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ChevronButton(Ic.Minus, "Slower", {
                    val next = (curPct - step).coerceIn(0, 100)
                    onCallService(HaServicePayloads.fanSetPercentage(entity.entityId, next))
                }, size = 48.dp)
                PercentStepBar(
                    percent = curPct,
                    onPick = { pct -> onCallService(HaServicePayloads.fanSetPercentage(entity.entityId, pct)) },
                    modifier = Modifier.weight(1f),
                )
                ChevronButton(Ic.Plus, "Faster", {
                    val next = (curPct + step).coerceIn(0, 100)
                    onCallService(HaServicePayloads.fanSetPercentage(entity.entityId, next))
                }, size = 48.dp)
            }
        }
    }

    if (caps.presetModes.isNotEmpty()) {
        DetailSection("Preset Mode") {
            OptionChipSelector(
                options = caps.presetModes,
                selected = caps.presetMode,
                onSelect = { onCallService(HaServicePayloads.fanSetPresetMode(entity.entityId, it)) },
            )
        }
    }
}

@Composable
private fun CoverDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.Cover,
    onCallService: (HaServiceCall) -> Unit,
) {
    DetailSection("Cover Controls") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DButton(
                text = "Open",
                onClick = { onCallService(HaServicePayloads.coverOpen(entity.entityId)) },
                selected = caps.state == "open" || caps.state == "opening",
                modifier = Modifier.weight(1f),
            )
            if (caps.supportsStop) {
                DButton(
                    text = "Stop",
                    onClick = { onCallService(HaServicePayloads.coverStop(entity.entityId)) },
                    modifier = Modifier.weight(1f),
                )
            }
            DButton(
                text = "Close",
                onClick = { onCallService(HaServicePayloads.coverClose(entity.entityId)) },
                selected = caps.state == "closed" || caps.state == "closing",
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (caps.supportsPosition) {
        val curPos = caps.currentPosition ?: if (caps.state == "open") 100 else 0
        DetailSection("Position (${curPos}%)") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Radius4)
                    .background(C.SurfacePanel)
                    .border(1.dp, C.Line, Radius4)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ChevronButton(Ic.Minus, "Lower position", {
                    onCallService(HaServicePayloads.coverSetPosition(entity.entityId, (curPos - 10).coerceIn(0, 100)))
                }, size = 48.dp)
                PercentStepBar(
                    percent = curPos,
                    onPick = { pos -> onCallService(HaServicePayloads.coverSetPosition(entity.entityId, pos)) },
                    modifier = Modifier.weight(1f),
                )
                ChevronButton(Ic.Plus, "Raise position", {
                    onCallService(HaServicePayloads.coverSetPosition(entity.entityId, (curPos + 10).coerceIn(0, 100)))
                }, size = 48.dp)
            }
        }
    }
}

@Composable
private fun SelectDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.Select,
    onCallService: (HaServiceCall) -> Unit,
) {
    DetailSection("Options") {
        if (caps.options.isEmpty()) {
            T("No selectable options reported by Home Assistant.", 15, color = C.InkMuted)
        } else {
            OptionChipSelector(
                options = caps.options,
                selected = caps.currentOption,
                onSelect = { opt -> onCallService(HaServicePayloads.selectOption(caps.domain, entity.entityId, opt)) },
            )
        }
    }
}

@Composable
private fun NumberDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.NumberValue,
    onCallService: (HaServiceCall) -> Unit,
) {
    val current = caps.value ?: caps.min ?: 0.0
    val unitSuffix = caps.unit?.let { if (it == "%" || it.startsWith("°")) it else " $it" }.orEmpty()
    DetailSection("Value") {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Radius4)
                .background(C.SurfacePanel)
                .border(1.dp, C.Line, Radius4)
                .padding(horizontal = 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ChevronButton(Ic.Minus, "Decrease value", {
                onCallService(
                    HaServicePayloads.numberSetValue(
                        caps.domain,
                        entity.entityId,
                        current - caps.step,
                        caps.min,
                        caps.max,
                    ),
                )
            }, size = 64.dp, iconSize = 28.dp)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                T("${fmtClean(current)}$unitSuffix", 32, FontWeight.SemiBold)
                val rangeText = buildString {
                    if (caps.min != null && caps.max != null) {
                        append("Range ${fmtClean(caps.min)}–${fmtClean(caps.max)}$unitSuffix · ")
                    }
                    append("step ${fmtClean(caps.step)}")
                }
                T(rangeText, 13, color = C.InkMuted)
            }
            ChevronButton(Ic.Plus, "Increase value", {
                onCallService(
                    HaServicePayloads.numberSetValue(
                        caps.domain,
                        entity.entityId,
                        current + caps.step,
                        caps.min,
                        caps.max,
                    ),
                )
            }, size = 64.dp, iconSize = 28.dp)
        }
    }
}

@Composable
private fun MediaPlayerDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.MediaPlayer,
    onCallService: (HaServiceCall) -> Unit,
) {
    if (!caps.mediaTitle.isNullOrBlank() || !caps.mediaArtist.isNullOrBlank()) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(Radius4)
                .background(C.SurfacePanel)
                .border(1.dp, C.Line, Radius4)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Eyebrow("Now Playing")
            T(caps.mediaTitle ?: "Unknown title", 20, FontWeight.SemiBold, maxLines = 2)
            if (!caps.mediaArtist.isNullOrBlank()) {
                T(caps.mediaArtist, 15, color = C.InkSecondary, maxLines = 1)
            }
        }
    }

    if (caps.supportsPrev || caps.supportsPlayPause || caps.supportsNext) {
        DetailSection("Playback") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (caps.supportsPrev) {
                    DButton("Prev", { onCallService(HaServicePayloads.mediaPrevious(entity.entityId)) }, modifier = Modifier.weight(1f))
                }
                if (caps.supportsPlayPause) {
                    DButton(
                        text = if (caps.isPlaying) "Pause" else "Play / Pause",
                        onClick = { onCallService(HaServicePayloads.mediaPlayPause(entity.entityId)) },
                        selected = caps.isPlaying,
                        modifier = Modifier.weight(1.4f),
                    )
                }
                if (caps.supportsNext) {
                    DButton("Next", { onCallService(HaServicePayloads.mediaNext(entity.entityId)) }, modifier = Modifier.weight(1f))
                }
            }
        }
    }

    if (caps.supportsVolume || caps.supportsMute) {
        val curVol = caps.volumePct ?: 50
        DetailSection(if (caps.volumePct != null) "Volume (${curVol}%)" else "Volume") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(Radius4)
                    .background(C.SurfacePanel)
                    .border(1.dp, C.Line, Radius4)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (caps.supportsVolume) {
                    ChevronButton(Ic.Minus, "Volume down", {
                        onCallService(HaServicePayloads.mediaVolumeSet(entity.entityId, (curVol - 5).coerceIn(0, 100)))
                    }, size = 48.dp)
                    PercentStepBar(
                        percent = curVol,
                        onPick = { pct -> onCallService(HaServicePayloads.mediaVolumeSet(entity.entityId, pct)) },
                        modifier = Modifier.weight(1f),
                    )
                    ChevronButton(Ic.Plus, "Volume up", {
                        onCallService(HaServicePayloads.mediaVolumeSet(entity.entityId, (curVol + 5).coerceIn(0, 100)))
                    }, size = 48.dp)
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (caps.supportsMute) {
                    val muted = caps.isMuted == true
                    DButton(
                        text = if (muted) "Unmute" else "Mute",
                        onClick = { onCallService(HaServicePayloads.mediaVolumeMute(entity.entityId, !muted)) },
                        selected = muted,
                        height = 48.dp,
                        textSize = 15,
                    )
                }
            }
        }
    }

    if (caps.supportsSource && caps.sourceList.isNotEmpty()) {
        DetailSection("Source") {
            OptionChipSelector(
                options = caps.sourceList,
                selected = caps.currentSource,
                onSelect = { src -> onCallService(HaServicePayloads.mediaSelectSource(entity.entityId, src)) },
            )
        }
    }
}

@Composable
private fun VacuumDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.Vacuum,
    onCallService: (HaServiceCall) -> Unit,
) {
    DetailSection("Vacuum Controls") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (caps.supportsStart) {
                DButton(
                    text = "Start",
                    onClick = { onCallService(HaServicePayloads.vacuumStart(entity.entityId)) },
                    selected = caps.state == "cleaning",
                    modifier = Modifier.weight(1f),
                )
            }
            if (caps.supportsPause) {
                DButton(
                    text = "Pause",
                    onClick = { onCallService(HaServicePayloads.vacuumPause(entity.entityId)) },
                    selected = caps.state == "paused",
                    modifier = Modifier.weight(1f),
                )
            }
            if (caps.supportsStop) {
                DButton(
                    text = "Stop",
                    onClick = { onCallService(HaServicePayloads.vacuumStop(entity.entityId)) },
                    modifier = Modifier.weight(1f),
                )
            }
            if (caps.supportsDock) {
                DButton(
                    text = "Dock",
                    onClick = { onCallService(HaServicePayloads.vacuumDock(entity.entityId)) },
                    selected = caps.state == "docked" || caps.state == "returning",
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun LockDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.Lock,
    onCallService: (HaServiceCall) -> Unit,
) {
    DetailSection("Lock Actions") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DButton(
                text = "Lock",
                onClick = { onCallService(HaServicePayloads.lockLock(entity.entityId)) },
                selected = caps.isLocked,
                modifier = Modifier.weight(1f),
            )
            DButton(
                text = "Unlock",
                onClick = { onCallService(HaServicePayloads.lockUnlock(entity.entityId)) },
                selected = !caps.isLocked,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ToggleDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.Toggle,
    onCallService: (HaServiceCall) -> Unit,
) {
    DetailSection("Power") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DButton(
                text = "Turn On",
                onClick = { onCallService(HaServicePayloads.switchTurnOn(caps.domain, entity.entityId)) },
                selected = caps.isOn,
                modifier = Modifier.weight(1f),
            )
            DButton(
                text = "Turn Off",
                onClick = { onCallService(HaServicePayloads.switchTurnOff(caps.domain, entity.entityId)) },
                selected = !caps.isOn,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TriggerDetailBody(
    entity: HaEntity,
    caps: HaCapabilities.Trigger,
    onCallService: (HaServiceCall) -> Unit,
) {
    val label = when (caps.domain) {
        "scene" -> "Activate Scene"
        "script" -> "Run Script"
        "button" -> "Press Button"
        else -> "Trigger"
    }
    DetailSection("Action") {
        DButton(
            text = label,
            onClick = { HaServicePayloads.triggerAction(caps.domain, entity.entityId)?.let(onCallService) },
            style = BtnStyle.Primary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ReadOnlyDetailBody(entity: HaEntity) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        DetailMetricBox("Live Reading", entity.displayValue(), Modifier.weight(1f), valueColor = if (entity.isAlert) C.Alert else C.Ink)
        entity.deviceClass?.let { dc ->
            DetailMetricBox("Device Class", dc.replace('_', ' '), Modifier.weight(1f))
        }
        entity.unit?.let { u ->
            DetailMetricBox("Unit", u, Modifier.weight(0.7f))
        }
    }
}

@Composable
private fun AttributesTable(entity: HaEntity) {
    val hiddenKeys = remember { setOf("icon", "entity_picture") }
    val entries = remember(entity) {
        entity.attributes.entries
            .filter { it.key !in hiddenKeys && it.value != null }
            .sortedBy { it.key }
    }
    if (entries.isEmpty()) return
    var expanded by remember(entity.entityId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(Radius4)
                .background(C.SurfacePanel)
                .border(1.dp, C.Line, Radius4)
                .clickable { expanded = !expanded }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Eyebrow("Live Attributes (${entries.size})", modifier = Modifier.weight(1f))
            T(if (expanded) "Hide ▾" else "Show ▸", 14, FontWeight.Medium, C.Link)
        }
        if (expanded) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(Radius4)
                    .background(C.SurfacePanel)
                    .border(1.dp, C.Line, Radius4),
            ) {
                entries.forEachIndexed { idx, (k, v) ->
                    if (idx > 0) Hairline()
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        T(k, 14, color = C.InkMuted, modifier = Modifier.width(240.dp), maxLines = 1)
                        T(formatAttrValue(v), 14, FontWeight.Medium, C.Ink, modifier = Modifier.weight(1f), maxLines = 2)
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Eyebrow(title)
        content()
    }
}

@Composable
private fun DetailMetricBox(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = C.Ink,
) {
    Column(
        modifier
            .clip(Radius4)
            .background(C.SurfacePanel)
            .border(1.dp, C.Line, Radius4)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        T(label, 13, color = C.InkMuted, maxLines = 1)
        T(value, 22, FontWeight.SemiBold, valueColor, maxLines = 1)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OptionChipSelector(
    options: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
) {
    val displayLabels = remember(options) { options.map { HaEntity.prettyMode(it) } }
    if (options.size <= 5) {
        val selIdx = selected?.let { cur -> options.indexOfFirst { it.equals(cur, ignoreCase = true) } }?.takeIf { it >= 0 }
        LineSegmented(
            options = displayLabels,
            selected = selIdx,
            onSelect = { onSelect(options[it]) },
            modifier = Modifier.fillMaxWidth(),
            height = 52.dp,
            textSize = 15,
        )
    } else {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            options.forEachIndexed { idx, opt ->
                DButton(
                    text = displayLabels[idx],
                    onClick = { onSelect(opt) },
                    selected = selected != null && opt.equals(selected, ignoreCase = true),
                    height = 48.dp,
                    minWidth = 120.dp,
                    textSize = 15,
                )
            }
        }
    }
}

@Composable
private fun PercentStepBar(
    percent: Int,
    onPick: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = LocalAccent.current
    val steps = listOf(10, 20, 30, 40, 50, 60, 70, 80, 90, 100)
    Row(
        modifier
            .height(48.dp)
            .clip(Radius4)
            .background(if (C.P.dark) C.P.btnLightest else C.SurfaceCard)
            .border(1.dp, C.Line, Radius4),
    ) {
        steps.forEachIndexed { idx, stepPct ->
            val filled = percent >= stepPct - 4
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .background(if (filled) accent else Color.Transparent)
                    .let { if (idx > 0) it.border(0.dp, Color.Transparent) else it }
                    .clickable { onPick(stepPct) },
                contentAlignment = Alignment.Center,
            ) {
                if (stepPct % 20 == 0) {
                    T("$stepPct", 12, FontWeight.Medium, if (filled) C.OnAccent else C.InkMuted)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- customizable HA sidebar tab (R2)

@Composable
internal fun HomeAssistantTabScreen(
    onOpenSettings: () -> Unit,
    onOpenEntityDetail: (String) -> Unit,
) {
    prefsTick()
    val c = LocalContext.current.container
    val status by c.homeAssistant.status.collectAsState()
    val allEntities by c.homeAssistant.entities.collectAsState()

    LaunchedEffect(Unit) {
        c.prefs.seedHaTabCardsIfNeeded()
    }

    val cards = c.prefs.haTabCards
    var editMode by remember { mutableStateOf(false) }
    var cardModalMode by remember { mutableStateOf<CardModalState?>(null) }
    var pickingForCardId by remember { mutableStateOf<String?>(null) }
    val accent = LocalAccent.current

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // Header bar matching OffRoadScreen / VehicleScreen aesthetic
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DsIcon(Ic.HomeAssistant, if (status.connected) accent else C.InkMuted, 28.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T("Home Assistant", 32, FontWeight.Medium)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        status.connected -> C.Ok
                                        status.configured -> C.Alert
                                        else -> C.InkMuted
                                    },
                                ),
                        )
                        T(
                            when {
                                status.connected -> "Connected (${status.endpointLabel}) · ${status.entityCount} entities · ${cards.size} card${if (cards.size == 1) "" else "s"}"
                                status.configured -> status.error ?: "Offline"
                                else -> "Not configured"
                            },
                            15,
                            color = if (status.connected) C.InkMuted else if (status.configured) C.Alert else C.InkMuted,
                        )
                    }
                }
                if (status.configured) {
                    DButton(
                        text = "+ Add card",
                        onClick = { cardModalMode = CardModalState.Add },
                        style = BtnStyle.Primary,
                        height = 50.dp,
                        textSize = 16,
                    )
                    if (cards.isNotEmpty()) {
                        DButton(
                            text = if (editMode) "Done" else "Edit cards",
                            onClick = { editMode = !editMode },
                            selected = editMode,
                            height = 50.dp,
                            textSize = 16,
                        )
                    }
                }
                DButton(
                    text = "Refresh",
                    onClick = { c.homeAssistant.refreshNow() },
                    height = 50.dp,
                    textSize = 16,
                )
                DButton(
                    text = "HA Settings",
                    onClick = onOpenSettings,
                    height = 50.dp,
                    textSize = 16,
                )
            }

            if (!status.configured) {
                DCard(Modifier.fillMaxWidth().weight(1f), padding = 28.dp, spacing = 16.dp) {
                    Spacer(Modifier.weight(1f))
                    T("Connect Home Assistant", 24, FontWeight.SemiBold)
                    T(
                        "Set up your local or remote Home Assistant URL and Long-Lived Access Token in Settings › Home Assistant.",
                        17,
                        color = C.InkMuted,
                        maxLines = 3,
                    )
                    DButton(
                        text = "Open HA Settings",
                        onClick = onOpenSettings,
                        style = BtnStyle.Primary,
                        height = 52.dp,
                        textSize = 17,
                    )
                    Spacer(Modifier.weight(1f))
                }
            } else if (cards.isEmpty()) {
                DCard(Modifier.fillMaxWidth().weight(1f), padding = 28.dp, spacing = 16.dp) {
                    Spacer(Modifier.weight(1f))
                    T("No Home Assistant cards yet", 24, FontWeight.SemiBold)
                    T(
                        "Add a card to group rooms, climate zones, solar sensors, lights, or covers on this screen.",
                        17,
                        color = C.InkMuted,
                        maxLines = 3,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (allEntities.isNotEmpty()) {
                            DButton(
                                text = "Create starter cards",
                                onClick = {
                                    // Lights, climate, plugs, doors, scenes, temperatures, people: whatever your Home Assistant has.
                                    var cur = c.prefs.haTabCards
                                    HaFriendly.starterCards(allEntities.values).forEach { (title, ids) -> cur = HaTabStore.addCard(cur, title, ids) }
                                    c.prefs.haTabCards = cur
                                },
                                style = BtnStyle.Primary,
                                height = 52.dp,
                                textSize = 17,
                            )
                        }
                        DButton(
                            text = "+ Add card",
                            onClick = { cardModalMode = CardModalState.Add },
                            style = if (allEntities.isNotEmpty()) BtnStyle.Lightest else BtnStyle.Primary,
                            height = 52.dp,
                            textSize = 17,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                }
            } else {
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val cols = if (cards.size == 1) 1 else if (maxWidth >= 1100.dp) 2 else 1
                    val tileCols = if (cols == 1 && maxWidth >= 1100.dp) 3 else 2
                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        cards.chunked(cols).forEachIndexed { rowIdx, rowCards ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                rowCards.forEachIndexed { colOffset, card ->
                                    val cardIndex = rowIdx * cols + colOffset
                                    HaTabCardView(
                                        card = card,
                                        index = cardIndex,
                                        totalCards = cards.size,
                                        tileCols = tileCols,
                                        editMode = editMode,
                                        allEntities = allEntities,
                                        busyEntityId = status.busyEntityId,
                                        modifier = Modifier.weight(1f),
                                        onTrigger = { entity -> c.homeAssistant.trigger(entity) },
                                        onOpenDetail = { entity -> onOpenEntityDetail(entity.entityId) },
                                        onPickEntities = { pickingForCardId = card.id },
                                        onRename = { cardModalMode = CardModalState.Rename(card.id, card.title) },
                                        onMoveUp = {
                                            if (cardIndex > 0) {
                                                c.prefs.haTabCards = HaTabStore.moveCard(c.prefs.haTabCards, cardIndex, cardIndex - 1)
                                            }
                                        },
                                        onMoveDown = {
                                            if (cardIndex < cards.lastIndex) {
                                                c.prefs.haTabCards = HaTabStore.moveCard(c.prefs.haTabCards, cardIndex, cardIndex + 1)
                                            }
                                        },
                                        onDelete = {
                                            c.prefs.haTabCards = HaTabStore.deleteCard(c.prefs.haTabCards, card.id)
                                        },
                                    )
                                }
                                repeat(cols - rowCards.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
        }

        cardModalMode?.let { mode ->
            HaCardTitleModal(
                initialTitle = when (mode) {
                    CardModalState.Add -> ""
                    is CardModalState.Rename -> mode.currentTitle
                },
                heading = when (mode) {
                    CardModalState.Add -> "Add Home Assistant card"
                    is CardModalState.Rename -> "Rename card"
                },
                confirmLabel = when (mode) {
                    CardModalState.Add -> "Create card"
                    is CardModalState.Rename -> "Save"
                },
                onSave = { title ->
                    when (mode) {
                        CardModalState.Add -> {
                            val updated = HaTabStore.addCard(c.prefs.haTabCards, title)
                            c.prefs.haTabCards = updated
                            cardModalMode = null
                            pickingForCardId = updated.lastOrNull()?.id
                        }
                        is CardModalState.Rename -> {
                            c.prefs.haTabCards = HaTabStore.renameCard(c.prefs.haTabCards, mode.cardId, title)
                            cardModalMode = null
                        }
                    }
                },
                onClose = { cardModalMode = null },
            )
        }

        pickingForCardId?.let { cardId ->
            val card = cards.firstOrNull { it.id == cardId }
            if (card == null) {
                pickingForCardId = null
            } else {
                HaCardEntityPickerModal(
                    card = card,
                    allEntities = allEntities,
                    onToggleEntity = { entityId ->
                        c.prefs.haTabCards = HaTabStore.toggleEntity(c.prefs.haTabCards, card.id, entityId)
                    },
                    onClose = { pickingForCardId = null },
                )
            }
        }
    }
}

private sealed class CardModalState {
    object Add : CardModalState()
    data class Rename(val cardId: String, val currentTitle: String) : CardModalState()
}

@Composable
private fun HaTabCardView(
    card: HaTabCard,
    index: Int,
    totalCards: Int,
    tileCols: Int = 2,
    editMode: Boolean,
    allEntities: Map<String, HaEntity>,
    busyEntityId: String?,
    modifier: Modifier,
    onTrigger: (HaEntity) -> Unit,
    onOpenDetail: (HaEntity) -> Unit,
    onPickEntities: () -> Unit,
    onRename: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    val entities = card.entityIds.mapNotNull { allEntities[it] }
    val sensors = entities.filter { it.isSensor }
    val controls = entities.filter { it.isControl }
    var armedDelete by remember { mutableStateOf(false) }
    LaunchedEffect(armedDelete) {
        if (armedDelete) {
            delay(3000)
            armedDelete = false
        }
    }

    DCard(modifier, padding = 20.dp, spacing = 14.dp) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f)) {
                T(card.title, 22, FontWeight.SemiBold, maxLines = 1)
                T("${card.entityIds.size} item${if (card.entityIds.size == 1) "" else "s"}", 13, color = C.InkMuted)
            }
            if (editMode) {
                if (index > 0) ChevronButton(Ic.ChevronUp, "Move card up", onMoveUp, size = 44.dp, iconSize = 20.dp)
                if (index < totalCards - 1) ChevronButton(Ic.ChevronDown, "Move card down", onMoveDown, size = 44.dp, iconSize = 20.dp)
                DButton("Rename", onRename, height = 44.dp, textSize = 14)
                DButton("Pick", onPickEntities, style = BtnStyle.Primary, height = 44.dp, textSize = 14)
                Box(
                    Modifier
                        .height(44.dp)
                        .clip(Radius4)
                        .background(if (armedDelete) C.Alert else C.P.btnLightest)
                        .let { if (!armedDelete && !C.P.dark) it.border(1.dp, C.Line, Radius4) else it }
                        .clickable { if (armedDelete) onDelete() else armedDelete = true }
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    T(
                        if (armedDelete) "Confirm?" else "Delete",
                        14,
                        FontWeight.Medium,
                        if (armedDelete) Color.White else C.Alert,
                    )
                }
            } else {
                DButton("+ Entities", onPickEntities, height = 42.dp, textSize = 14)
            }
        }

        if (card.entityIds.isEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(Radius4)
                    .background(C.SurfacePanel)
                    .border(1.dp, C.Line, Radius4)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                T("No entities in this card yet.", 15, color = C.InkMuted)
                DButton("Pick entities", onPickEntities, height = 44.dp, textSize = 15)
            }
        } else if (entities.isEmpty()) {
            T("Waiting for entity states from Home Assistant…", 15, color = C.InkMuted)
        } else {
            if (sensors.isNotEmpty()) {
                sensors.chunked(tileCols).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { entity ->
                            HaEntityTile(
                                entity = entity,
                                busy = false,
                                enableLongPress = true,
                                modifier = Modifier.weight(1f),
                                onPrimaryClick = {},
                                onOpenDetail = { onOpenDetail(entity) },
                            )
                        }
                        repeat(tileCols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
            if (controls.isNotEmpty()) {
                controls.chunked(tileCols).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { entity ->
                            HaEntityTile(
                                entity = entity,
                                busy = busyEntityId == entity.entityId,
                                enableLongPress = true,
                                modifier = Modifier.weight(1f),
                                onPrimaryClick = { onTrigger(entity) },
                                onOpenDetail = { onOpenDetail(entity) },
                            )
                        }
                        repeat(tileCols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun HaCardTitleModal(
    initialTitle: String,
    heading: String,
    confirmLabel: String,
    onSave: (String) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    var title by remember(initialTitle) { mutableStateOf(initialTitle) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.7f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .width(minOf(680.dp, maxWidth * 0.9f))
                .clip(Radius4)
                .background(C.SurfaceCard)
                .border(1.dp, C.Line, Radius4)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                T(heading, 24, FontWeight.Medium, modifier = Modifier.weight(1f))
                DButton("Cancel", onClose, height = 46.dp, textSize = 15)
            }
            HaTextField(
                value = title,
                onValueChange = { title = it },
                placeholder = "e.g. Living Room, Solar & Energy, Climate…",
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DButton(
                    text = confirmLabel,
                    onClick = { onSave(title.trim().ifBlank { "Home Assistant" }) },
                    style = BtnStyle.Primary,
                    height = 50.dp,
                    minWidth = 160.dp,
                    textSize = 16,
                )
            }
        }
    }
}

@Composable
private fun HaCardEntityPickerModal(
    card: HaTabCard,
    allEntities: Map<String, HaEntity>,
    onToggleEntity: (String) -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    var search by remember { mutableStateOf("") }
    var filterIdx by remember { mutableStateOf(0) } // 0=All, 1=Sensors, 2=Controls, 3=Selected
    val selectedSet = remember(card.entityIds) { card.entityIds.toSet() }
    val q = search.trim().lowercase()
    val filtered = remember(allEntities, q, filterIdx, selectedSet) {
        allEntities.values.filter { e ->
            when (filterIdx) {
                1 -> e.isSensor
                2 -> e.isControl
                3 -> e.entityId in selectedSet
                else -> true
            } && (q.isEmpty() || e.name.lowercase().contains(q) || e.entityId.lowercase().contains(q))
        }.sortedWith(compareBy<HaEntity> { it.entityId !in selectedSet }.thenBy { it.name.lowercase() })
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.7f))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClose,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .width(minOf(1100.dp, maxWidth * 0.94f))
                .fillMaxHeight(0.86f)
                .clip(Radius4)
                .background(C.SurfaceCard)
                .border(1.dp, C.Line, Radius4)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {}
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    T("${card.title} · Pick entities", 26, FontWeight.Medium)
                    T("${selectedSet.size} selected", 14, color = C.InkMuted)
                }
                DButton("Done", onClose, selected = true, height = 50.dp, minWidth = 128.dp)
            }
            HaTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = "Search sensors, climate, lights, covers…",
            )
            LineSegmented(
                options = listOf("All", "Sensors", "Controls", "Selected (${selectedSet.size})"),
                selected = filterIdx,
                onSelect = { filterIdx = it },
            )
            Hairline()
            if (filtered.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    T("No matching entities.", 16, color = C.InkMuted)
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(filtered, key = { it.entityId }) { entity ->
                        HaEntityPickRow(
                            entity = entity,
                            selected = entity.entityId in selectedSet,
                            modifier = Modifier.fillMaxWidth(),
                            onToggle = { onToggleEntity(entity.entityId) },
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- widget options & settings tab

/** In-modal options section for a single Home Assistant widget (title + per-widget entity picker). */
@Composable
internal fun HomeAssistantWidgetOptions(
    spec: WidgetSpec,
    onChange: (WidgetSpec) -> Unit,
    onOpenSettings: () -> Unit,
) {
    prefsTick()
    val c = LocalContext.current.container
    val status by c.homeAssistant.status.collectAsState()
    val setupState by c.haSetupServer.state.collectAsState()
    val allEntities by c.homeAssistant.entities.collectAsState()
    val cfg = remember(spec.param) { HaWidgetConfig.parse(spec.param) }
    var title by remember(spec.param) { mutableStateOf(cfg.title) }
    var search by remember { mutableStateOf("") }
    var filterIdx by remember { mutableStateOf(0) } // 0=All, 1=Sensors, 2=Controls, 3=Selected
    val currentIds = if (cfg.entities.isNotEmpty()) cfg.entities else c.prefs.haDefaultEntities
    val selectedSet = remember(currentIds) { currentIds.toSet() }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                T("Widget title", 16, FontWeight.Medium, C.InkSecondary)
                HaTextField(
                    value = title,
                    onValueChange = { next ->
                        title = next
                        onChange(spec.copy(param = cfg.copy(title = next, entities = currentIds).encode()))
                    },
                    placeholder = "Home Assistant",
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), horizontalAlignment = Alignment.End) {
                T("Connection", 16, FontWeight.Medium, C.InkSecondary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DButton(
                        text = if (setupState.running) "Stop phone setup" else "Phone setup",
                        onClick = { if (setupState.running) c.haSetupServer.stop() else c.haSetupServer.start() },
                        selected = setupState.running,
                        height = 48.dp,
                        textSize = 15,
                    )
                    DButton("HA Settings", onOpenSettings, height = 48.dp, textSize = 15)
                }
            }
        }

        if (setupState.running && setupState.url != null) {
            Row(
                Modifier.fillMaxWidth().clip(Radius4).background(C.SurfacePanel).border(1.dp, LocalAccent.current, Radius4)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                T("Open on phone/PC:", 15, color = C.InkMuted)
                T(setupState.url ?: "", 18, FontWeight.SemiBold, LocalAccent.current, modifier = Modifier.weight(1f))
                T("${setupState.secondsLeft / 60}m ${setupState.secondsLeft % 60}s", 14, color = C.InkMuted)
            }
        }

        if (!status.configured) {
            T("Not connected yet. Tap Phone setup above (easiest) or HA Settings to enter your URL and token.", 16, color = C.InkMuted, maxLines = 2)
            return
        }

        HaTextField(
            value = search,
            onValueChange = { search = it },
            placeholder = "Search sensors, garage, solar, lights…",
        )
        LineSegmented(
            options = listOf("All", "Sensors", "Controls", "Selected (${selectedSet.size})"),
            selected = filterIdx,
            onSelect = { filterIdx = it },
        )

        val q = search.trim().lowercase()
        val filtered = remember(allEntities, q, filterIdx, selectedSet) {
            allEntities.values.filter { e ->
                when (filterIdx) {
                    1 -> e.isSensor
                    2 -> e.isControl
                    3 -> e.entityId in selectedSet
                    else -> true
                } && (q.isEmpty() || e.name.lowercase().contains(q) || e.entityId.lowercase().contains(q))
            }.sortedWith(compareBy<HaEntity> { it.entityId !in selectedSet }.thenBy { it.name.lowercase() }).take(60)
        }

        if (filtered.isEmpty()) {
            T(
                if (allEntities.isEmpty()) status.error ?: "Loading entities from Home Assistant…" else "No matching entities.",
                15,
                color = C.InkMuted,
            )
        } else {
            filtered.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { entity ->
                        val picked = entity.entityId in selectedSet
                        HaEntityPickRow(
                            entity = entity,
                            selected = picked,
                            modifier = Modifier.weight(1f),
                            onToggle = {
                                val next = if (picked) currentIds - entity.entityId else currentIds + entity.entityId
                                onChange(spec.copy(param = HaWidgetConfig(title = title, entities = next).encode()))
                            },
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** Settings › Home Assistant tab: temporary phone setup server, manual credentials, sidebar toggle, and live entity browser. */
@Composable
internal fun HomeAssistantSettingsTab(onOpenHaTab: () -> Unit = {}) {
    prefsTick()
    val c = LocalContext.current.container
    val status by c.homeAssistant.status.collectAsState()
    val setupState by c.haSetupServer.state.collectAsState()
    val allEntities by c.homeAssistant.entities.collectAsState()
    val scope = rememberCoroutineScope()

    var localUrl by remember(c.prefs.haLocalUrl) { mutableStateOf(c.prefs.haLocalUrl) }
    var remoteUrl by remember(c.prefs.haRemoteUrl) { mutableStateOf(c.prefs.haRemoteUrl) }
    var token by remember(c.prefs.haToken) { mutableStateOf(c.prefs.haToken) }
    var showToken by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf<Boolean?>(null) }

    var search by remember { mutableStateOf("") }
    var filterIdx by remember { mutableStateOf(0) }
    val defaultIds = c.prefs.haDefaultEntities
    val defaultSet = remember(defaultIds) { defaultIds.toSet() }
    val accent = LocalAccent.current

    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        // Left column: temporary local phone setup + manual connection settings + sidebar toggle
        Column(
            Modifier.width(700.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            DCard(Modifier.fillMaxWidth(), padding = 20.dp, spacing = 12.dp) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DsIcon(Ic.Wifi, if (setupState.running) accent else C.InkMuted, 22.dp)
                    Column(Modifier.weight(1f)) {
                        T("Phone / PC Quick Setup", 20, FontWeight.SemiBold)
                        T("Starts a temporary local page on your Wi-Fi so you can paste your token and pick sensors from your phone.", 14, color = C.InkMuted, maxLines = 3)
                    }
                    DButton(
                        text = if (setupState.running) "Stop" else "Start setup",
                        onClick = { if (setupState.running) c.haSetupServer.stop() else c.haSetupServer.start() },
                        style = if (setupState.running) BtnStyle.Lightest else BtnStyle.Primary,
                        height = 48.dp,
                        minWidth = 140.dp,
                        textSize = 16,
                    )
                }
                if (setupState.running && setupState.url != null) {
                    Row(
                        Modifier.fillMaxWidth().clip(Radius4).background(C.SurfacePanel).border(1.dp, accent, Radius4)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            T("Open in your phone or PC browser:", 13, color = C.InkMuted)
                            T(setupState.url ?: "", 24, FontWeight.SemiBold, accent)
                        }
                        T("Auto-stops in ${setupState.secondsLeft / 60}m ${setupState.secondsLeft % 60}s", 14, color = C.InkMuted)
                    }
                }
                setupState.lastEvent?.let { ev ->
                    T(ev, 14, color = C.InkSecondary, maxLines = 2)
                }
            }

            DCard(Modifier.fillMaxWidth(), padding = 20.dp, spacing = 12.dp) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    T("Connection", 20, FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            Modifier.size(9.dp).clip(CircleShape).background(
                                when {
                                    status.connected -> C.Ok
                                    status.configured -> C.Alert
                                    else -> C.InkMuted
                                },
                            ),
                        )
                        T(
                            when {
                                status.connected -> "Connected (${status.endpointLabel}) · ${status.entityCount} entities"
                                status.configured -> status.error ?: "Disconnected"
                                else -> "Not configured"
                            },
                            14,
                            color = if (status.connected) C.Ok else C.InkMuted,
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    T("Local URL (fast on home Wi-Fi)", 14, color = C.InkMuted)
                    HaTextField(localUrl, { localUrl = it }, "http://192.168.1.x:8123")
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    T("Remote URL (Nabu Casa / Cloudflare / VPN, optional)", 14, color = C.InkMuted)
                    HaTextField(remoteUrl, { remoteUrl = it }, "https://xxxx.ui.nabu.casa")
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        T("Long-Lived Access Token", 14, color = C.InkMuted, modifier = Modifier.weight(1f))
                        T(
                            if (showToken) "Hide" else "Show",
                            14,
                            color = C.Link,
                            modifier = Modifier.clickable { showToken = !showToken },
                        )
                    }
                    HaTextField(token, { token = it }, "eyJhbGciOi…", password = !showToken)
                }

                val pollOptions = listOf(10, 20, 30, 60)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    T("Refresh interval", 14, color = C.InkMuted)
                    LineSegmented(
                        options = pollOptions.map { "${it}s" },
                        selected = pollOptions.indexOf(c.prefs.haPollSeconds).coerceAtLeast(1),
                        onSelect = { c.prefs.haPollSeconds = pollOptions[it] },
                    )
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DButton(
                        text = if (testing) "Testing…" else "Test & Save",
                        onClick = {
                            if (testing) return@DButton
                            c.prefs.haLocalUrl = localUrl.trim()
                            c.prefs.haRemoteUrl = remoteUrl.trim()
                            c.prefs.haToken = token.trim()
                            testing = true
                            testMessage = null
                            scope.launch {
                                val res = c.homeAssistant.testConnection(localUrl, remoteUrl, token)
                                testing = false
                                testOk = res.ok
                                testMessage = if (res.ok) {
                                    "Connected via ${res.endpointLabel} — ${res.entityCount} entities loaded."
                                } else {
                                    res.error ?: "Connection failed"
                                }
                            }
                        },
                        style = BtnStyle.Primary,
                        modifier = Modifier.weight(1f),
                        height = 50.dp,
                        textSize = 16,
                    )
                    DButton(
                        text = "Refresh",
                        onClick = { c.homeAssistant.refreshNow() },
                        height = 50.dp,
                        minWidth = 120.dp,
                        textSize = 16,
                    )
                    if (c.prefs.haConfigured) {
                        DButton(
                            text = "Clear",
                            onClick = {
                                localUrl = ""
                                remoteUrl = ""
                                token = ""
                                c.prefs.clearHaCredentials()
                                c.homeAssistant.refreshNow()
                                testMessage = "Cleared saved Home Assistant credentials."
                                testOk = null
                            },
                            height = 50.dp,
                            minWidth = 100.dp,
                            textSize = 16,
                        )
                    }
                }
                testMessage?.let { msg ->
                    T(
                        msg,
                        14,
                        color = when (testOk) {
                            true -> C.Ok
                            false -> C.Alert
                            null -> C.InkMuted
                        },
                        maxLines = 2,
                    )
                }

                Hairline()

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        T("Show Home Assistant in sidebar", 17, FontWeight.Medium)
                        T("Adds a dedicated Home Assistant tab with customizable cards to the sidebar and drawer.", 13, color = C.InkMuted, maxLines = 2)
                    }
                    PillSwitch(
                        on = c.prefs.haTabVisible,
                        onChange = { visible -> HaTabStore.setSidebarVisible(c.prefs, visible) },
                    )
                    DButton(
                        text = "Open HA tab",
                        onClick = onOpenHaTab,
                        height = 44.dp,
                        textSize = 14,
                    )
                }
            }
        }

        // Right column: live entities browser & default widget picks
        DCard(Modifier.weight(1f).fillMaxHeight(), padding = 20.dp, spacing = 12.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    T("Sensors & Controls", 20, FontWeight.SemiBold)
                    T("Tap items to include them in your default Home Assistant widget (${defaultSet.size} selected).", 14, color = C.InkMuted)
                }
            }
            HaTextField(search, { search = it }, "Filter by name or entity_id…")
            LineSegmented(
                options = listOf("All", "Sensors", "Controls", "Selected"),
                selected = filterIdx,
                onSelect = { filterIdx = it },
            )
            Hairline()
            val q = search.trim().lowercase()
            val list = remember(allEntities, q, filterIdx, defaultSet) {
                allEntities.values.filter { e ->
                    when (filterIdx) {
                        1 -> e.isSensor
                        2 -> e.isControl
                        3 -> e.entityId in defaultSet
                        else -> true
                    } && (q.isEmpty() || e.name.lowercase().contains(q) || e.entityId.lowercase().contains(q))
                }.sortedWith(compareBy<HaEntity> { it.entityId !in defaultSet }.thenBy { it.name.lowercase() })
            }
            if (list.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    T(
                        if (!status.configured) "Start phone setup on the left to connect Home Assistant."
                        else if (allEntities.isEmpty()) status.error ?: "Waiting for entities…"
                        else "No entities match your filter.",
                        16,
                        color = C.InkMuted,
                        maxLines = 2,
                    )
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(list, key = { it.entityId }) { entity ->
                        val picked = entity.entityId in defaultSet
                        HaEntityPickRow(
                            entity = entity,
                            selected = picked,
                            modifier = Modifier.fillMaxWidth(),
                            onToggle = {
                                c.prefs.haDefaultEntities = if (picked) defaultIds - entity.entityId else defaultIds + entity.entityId
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun HaEntityPickRow(
    entity: HaEntity,
    selected: Boolean,
    modifier: Modifier,
    onToggle: () -> Unit,
) {
    val accent = LocalAccent.current
    Row(
        modifier
            .clip(Radius4)
            .background(if (selected) accent.copy(alpha = 0.16f) else C.SurfacePanel)
            .border(1.dp, if (selected) accent else C.Line, Radius4)
            .clickable(onClick = onToggle)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(18.dp)
                .clip(Radius4)
                .background(if (selected) accent else C.SurfaceCard)
                .border(1.dp, if (selected) accent else C.LineStrong, Radius4),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) T("✓", 12, FontWeight.Bold, C.OnAccent)
        }
        Column(Modifier.weight(1f)) {
            T(entity.name, 16, FontWeight.Medium, maxLines = 1)
            val kindLabel = when {
                entity.isMultiOptionControl -> "Multi-control (${entity.domain})"
                entity.isQuickToggle -> "Quick control (${entity.domain})"
                else -> "Sensor (${entity.domain})"
            }
            T("${entity.entityId} · $kindLabel", 12, color = C.InkMuted, maxLines = 1)
        }
        T(
            entity.displayValue(),
            15,
            FontWeight.SemiBold,
            if (entity.isAlert) C.Alert else if (entity.isActive) accent else C.InkSecondary,
        )
    }
}

@Composable
internal fun HaTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    password: Boolean = false,
) {
    Box(
        modifier
            .height(48.dp)
            .clip(Radius4)
            .background(C.SurfacePanel)
            .border(1.dp, C.Line, Radius4)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            T(placeholder, 15, color = C.InkMuted, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = if (password) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            textStyle = TextStyle(color = C.Ink, fontSize = 15.sp),
            cursorBrush = SolidColor(LocalAccent.current),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private fun fmtClean(d: Double): String {
    val rounded = kotlin.math.round(d)
    return if (abs(d - rounded) < 0.05) {
        rounded.toLong().toString()
    } else {
        String.format(Locale.US, "%.1f", d)
    }
}

private fun formatAttrValue(v: Any?): String = when (v) {
    null -> "—"
    is Iterable<*> -> v.joinToString(", ") { it?.toString().orEmpty() }.ifBlank { "[]" }
    is Map<*, *> -> v.entries.joinToString(", ") { "${it.key}=${it.value}" }.ifBlank { "{}" }
    is Double -> if (abs(v - kotlin.math.round(v)) < 0.0001) v.toLong().toString() else String.format(Locale.US, "%.2f", v)
    else -> v.toString()
}

private fun formatHaUpdated(raw: String?): String? {
    if (raw.isNullOrBlank()) return null
    val tIdx = raw.indexOf('T')
    if (tIdx < 0) return raw
    val time = raw.substring(tIdx + 1).substringBefore('.').substringBefore('+').substringBefore('Z')
    return time.take(8).ifBlank { null }
}

// ---------------------------------------------------------------- custom Home Assistant Gauge widget

/**
 * Per-widget Home Assistant gauge config stored in [WidgetSpec.param] as "entityId|label|min|max".
 * Blank min/max uses smart unit-based auto-scaling.
 */
internal data class HaGaugeConfig(
    val entityId: String = "",
    val label: String = "",
    val min: Double? = null,
    val max: Double? = null,
) {
    fun encode(): String {
        val cleanId = entityId.trim().replace(",", "").replace(";", "").replace("|", "")
        val cleanLabel = label.trim().replace(",", " ").replace(";", " ").replace("|", " ")
        val minStr = min?.let { fmtClean(it) }.orEmpty()
        val maxStr = max?.let { fmtClean(it) }.orEmpty()
        if (cleanId.isEmpty() && cleanLabel.isEmpty() && minStr.isEmpty() && maxStr.isEmpty()) return ""
        return "$cleanId|$cleanLabel|$minStr|$maxStr"
    }

    companion object {
        fun parse(param: String?): HaGaugeConfig {
            if (param.isNullOrBlank()) return HaGaugeConfig()
            val parts = param.split('|')
            return HaGaugeConfig(
                entityId = parts.getOrNull(0)?.trim().orEmpty(),
                label = parts.getOrNull(1)?.trim().orEmpty(),
                min = parts.getOrNull(2)?.trim()?.toDoubleOrNull(),
                max = parts.getOrNull(3)?.trim()?.toDoubleOrNull(),
            )
        }

        fun defaultRange(entity: HaEntity?, liveVal: Double?): Pair<Double, Double> {
            val u = entity?.unit?.trim().orEmpty()
            val dc = entity?.deviceClass?.trim()?.lowercase(Locale.US).orEmpty()
            val (baseMin, baseMax) = when {
                u == "%" || dc == "battery" || dc == "humidity" -> 0.0 to 100.0
                u.equals("W", ignoreCase = true) -> 0.0 to 6000.0
                u.equals("kW", ignoreCase = true) -> 0.0 to 10.0
                u.equals("kWh", ignoreCase = true) -> 0.0 to 50.0
                u.contains("°") || dc == "temperature" -> 0.0 to 45.0
                u.equals("V", ignoreCase = true) -> 0.0 to 260.0
                u.equals("A", ignoreCase = true) -> 0.0 to 40.0
                else -> 0.0 to 100.0
            }
            val effMin = if (liveVal != null && liveVal < baseMin) {
                if (u.equals("W", true)) -baseMax else liveVal
            } else baseMin
            val effMax = if (liveVal != null && liveVal > baseMax) {
                kotlin.math.ceil(liveVal / 1000.0) * 1000.0
            } else baseMax
            return effMin to if (effMax <= effMin) effMin + 100.0 else effMax
        }
    }
}

@Composable
internal fun HaGaugeWidget(
    spec: WidgetSpec,
    m: Modifier,
    preview: Boolean = false,
    onOpenSettings: () -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    prefsTick()
    val c = LocalContext.current.container
    val status by c.homeAssistant.status.collectAsState()
    val allEntities by c.homeAssistant.entities.collectAsState()
    val cfg = remember(spec.param) { HaGaugeConfig.parse(spec.param) }

    val entity: HaEntity? = if (preview) {
        HaEntity("sensor.total_dc_power", "sensor", "Solar Power", "4060", "W", "power", null, null, null)
    } else {
        val picked = cfg.entityId.takeIf { it.isNotBlank() }?.let { allEntities[it] }
        picked ?: c.prefs.haDefaultEntities.firstNotNullOfOrNull { id ->
            allEntities[id]?.takeIf { it.state.toDoubleOrNull() != null }
        } ?: allEntities.values.firstOrNull { it.domain == "sensor" && it.state.toDoubleOrNull() != null }
    }

    if (!preview && !status.configured) {
        DCard(m, spacing = 10.dp, padding = 20.dp, onClick = onOpenSettings) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DsIcon(Ic.HomeAssistant, C.InkMuted, 20.dp)
                T("HA Gauge", 20, FontWeight.SemiBold)
            }
            T("Connect Home Assistant to show a live sensor gauge.", 15, color = C.InkMuted, maxLines = 2)
        }
        return
    }

    val liveVal = entity?.state?.toDoubleOrNull()
    val (autoMin, autoMax) = HaGaugeConfig.defaultRange(entity, liveVal)
    val min = cfg.min ?: autoMin
    val max = (cfg.max ?: autoMax).let { if (it <= min) min + 100.0 else it }
    val centred = min < 0.0 && max > 0.0
    val unit = entity?.unit?.trim().orEmpty()
    val decimals = if (liveVal != null && abs(liveVal - kotlin.math.round(liveVal)) >= 0.05 && abs(max - min) <= 200.0) 1 else 0
    val label = cfg.label.ifBlank { entity?.name ?: "HA Gauge" }
    val gaugeDef = GaugeDef(
        id = "ha_${entity?.entityId ?: "none"}",
        label = label,
        unit = unit,
        min = min,
        max = max,
        decimals = decimals,
        centred = centred,
        read = { _, _ -> liveVal },
    )
    val colour = when {
        entity?.isAlert == true -> C.Alert
        else -> LocalAccent.current
    }
    val onClick = {
        if (!preview) {
            if (entity != null) onOpenDetail(entity.entityId) else onOpenSettings()
        }
    }

    if (spec.h <= 2 || spec.w <= 2) {
        BarGaugeRow(gaugeDef, liveVal, colour, m, onClick)
    } else {
        HeroGauge(gaugeDef, liveVal, colour, m, onClick)
    }
}

@Composable
internal fun HaGaugeWidgetOptions(
    spec: WidgetSpec,
    onChange: (WidgetSpec) -> Unit,
    onOpenSettings: () -> Unit,
) {
    prefsTick()
    val c = LocalContext.current.container
    val status by c.homeAssistant.status.collectAsState()
    val allEntities by c.homeAssistant.entities.collectAsState()
    val cfg = remember(spec.param) { HaGaugeConfig.parse(spec.param) }
    var label by remember(spec.param) { mutableStateOf(cfg.label) }
    var minText by remember(spec.param) { mutableStateOf(cfg.min?.let { fmtClean(it) }.orEmpty()) }
    var maxText by remember(spec.param) { mutableStateOf(cfg.max?.let { fmtClean(it) }.orEmpty()) }
    var search by remember { mutableStateOf("") }

    fun push(
        entityId: String = cfg.entityId,
        newLabel: String = label,
        newMin: String = minText,
        newMax: String = maxText,
    ) {
        onChange(
            spec.copy(
                param = HaGaugeConfig(
                    entityId = entityId,
                    label = newLabel,
                    min = newMin.trim().toDoubleOrNull(),
                    max = newMax.trim().toDoubleOrNull(),
                ).encode(),
            ),
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!status.configured) {
            T("Connect Home Assistant first to pick a numeric sensor.", 16, color = C.InkMuted)
            DButton("Open HA Settings", onOpenSettings, style = BtnStyle.Primary, height = 48.dp, textSize = 15)
            return
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1.4f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                T("Gauge title (optional)", 15, FontWeight.Medium, C.InkSecondary)
                HaTextField(label, { label = it; push(newLabel = it) }, "Auto from sensor name")
            }
            Column(Modifier.weight(0.8f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                T("Min (auto if blank)", 15, FontWeight.Medium, C.InkSecondary)
                HaTextField(minText, { minText = it; push(newMin = it) }, "Auto")
            }
            Column(Modifier.weight(0.8f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                T("Max (auto if blank)", 15, FontWeight.Medium, C.InkSecondary)
                HaTextField(maxText, { maxText = it; push(newMax = it) }, "Auto")
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val presets = listOf(
                Triple("Auto", "", ""),
                Triple("0 – 100%", "0", "100"),
                Triple("0 – 5000 W", "0", "5000"),
                Triple("0 – 10000 W", "0", "10000"),
                Triple("-5000 – 5000 W", "-5000", "5000"),
            )
            presets.forEach { (txt, lo, hi) ->
                DButton(
                    text = txt,
                    onClick = { minText = lo; maxText = hi; push(newMin = lo, newMax = hi) },
                    selected = minText == lo && maxText == hi,
                    modifier = Modifier.weight(1f),
                    height = 42.dp,
                    textSize = 14,
                )
            }
        }

        T("Numeric Home Assistant sensor", 16, FontWeight.Medium, C.InkSecondary)
        HaTextField(search, { search = it }, "Search power, solar, battery, temp…")

        val q = search.trim().lowercase()
        val numericEntities = remember(allEntities, q, cfg.entityId) {
            allEntities.values.filter { e ->
                e.state.toDoubleOrNull() != null &&
                    (q.isEmpty() || e.name.lowercase().contains(q) || e.entityId.lowercase().contains(q))
            }.sortedWith(
                compareBy<HaEntity> { it.entityId != cfg.entityId }
                    .thenBy { it.entityId !in c.prefs.haDefaultEntities }
                    .thenBy { it.name.lowercase() },
            ).take(40)
        }

        if (numericEntities.isEmpty()) {
            T("No matching numeric sensors found.", 15, color = C.InkMuted)
        } else {
            numericEntities.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    pair.forEach { entity ->
                        HaEntityPickRow(
                            entity = entity,
                            selected = entity.entityId == cfg.entityId,
                            modifier = Modifier.weight(1f),
                            onToggle = { push(entityId = entity.entityId) },
                        )
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}
