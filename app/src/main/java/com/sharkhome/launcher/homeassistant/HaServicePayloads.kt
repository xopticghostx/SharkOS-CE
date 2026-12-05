package com.sharkhome.launcher.homeassistant

/**
 * Pure-Kotlin Home Assistant REST service-call payload builders (`/api/services/<domain>/<service>`).
 */
data class HaServiceCall(
    val domain: String,
    val service: String,
    val data: Map<String, Any?>,
)

object HaServicePayloads {

    fun quickTrigger(entity: HaEntity): HaServiceCall? = when (entity.domain) {
        "light", "switch", "fan", "input_boolean" -> HaServiceCall(
            domain = entity.domain,
            service = "toggle",
            data = mapOf("entity_id" to entity.entityId),
        )
        "cover" -> HaServiceCall(
            domain = "cover",
            service = if (entity.state == "open" || entity.state == "opening") "close_cover" else "open_cover",
            data = mapOf("entity_id" to entity.entityId),
        )
        "lock" -> HaServiceCall(
            domain = "lock",
            service = if (entity.state == "locked") "unlock" else "lock",
            data = mapOf("entity_id" to entity.entityId),
        )
        "scene" -> HaServiceCall("scene", "turn_on", mapOf("entity_id" to entity.entityId))
        "script" -> HaServiceCall("script", "turn_on", mapOf("entity_id" to entity.entityId))
        "button" -> HaServiceCall("button", "press", mapOf("entity_id" to entity.entityId))
        else -> null
    }

    // ---- Climate ----

    fun climateSetTemperature(entityId: String, temperature: Double): HaServiceCall =
        HaServiceCall("climate", "set_temperature", mapOf("entity_id" to entityId, "temperature" to temperature))

    fun climateSetHvacMode(entityId: String, hvacMode: String): HaServiceCall =
        HaServiceCall("climate", "set_hvac_mode", mapOf("entity_id" to entityId, "hvac_mode" to hvacMode))

    fun climateSetFanMode(entityId: String, fanMode: String): HaServiceCall =
        HaServiceCall("climate", "set_fan_mode", mapOf("entity_id" to entityId, "fan_mode" to fanMode))

    fun climateSetSwingMode(entityId: String, swingMode: String): HaServiceCall =
        HaServiceCall("climate", "set_swing_mode", mapOf("entity_id" to entityId, "swing_mode" to swingMode))

    // ---- Light ----

    fun lightTurnOn(
        entityId: String,
        brightnessPct: Int? = null,
        colorTempKelvin: Int? = null,
    ): HaServiceCall {
        val data = LinkedHashMap<String, Any?>()
        data["entity_id"] = entityId
        if (brightnessPct != null) data["brightness_pct"] = brightnessPct.coerceIn(0, 100)
        if (colorTempKelvin != null) data["color_temp_kelvin"] = colorTempKelvin.coerceAtLeast(1000)
        return HaServiceCall("light", "turn_on", data)
    }

    fun lightTurnOff(entityId: String): HaServiceCall =
        HaServiceCall("light", "turn_off", mapOf("entity_id" to entityId))

    // ---- Fan ----

    fun fanTurnOn(entityId: String): HaServiceCall =
        HaServiceCall("fan", "turn_on", mapOf("entity_id" to entityId))

    fun fanTurnOff(entityId: String): HaServiceCall =
        HaServiceCall("fan", "turn_off", mapOf("entity_id" to entityId))

    fun fanSetPercentage(entityId: String, percentage: Int): HaServiceCall =
        HaServiceCall("fan", "set_percentage", mapOf("entity_id" to entityId, "percentage" to percentage.coerceIn(0, 100)))

    fun fanSetPresetMode(entityId: String, presetMode: String): HaServiceCall =
        HaServiceCall("fan", "set_preset_mode", mapOf("entity_id" to entityId, "preset_mode" to presetMode))

    // ---- Cover ----

    fun coverOpen(entityId: String): HaServiceCall =
        HaServiceCall("cover", "open_cover", mapOf("entity_id" to entityId))

    fun coverStop(entityId: String): HaServiceCall =
        HaServiceCall("cover", "stop_cover", mapOf("entity_id" to entityId))

    fun coverClose(entityId: String): HaServiceCall =
        HaServiceCall("cover", "close_cover", mapOf("entity_id" to entityId))

    fun coverSetPosition(entityId: String, position: Int): HaServiceCall =
        HaServiceCall("cover", "set_cover_position", mapOf("entity_id" to entityId, "position" to position.coerceIn(0, 100)))

    // ---- Select / Input Select ----

    fun selectOption(domain: String, entityId: String, option: String): HaServiceCall {
        val targetDomain = if (domain == "input_select") "input_select" else "select"
        return HaServiceCall(targetDomain, "select_option", mapOf("entity_id" to entityId, "option" to option))
    }

    // ---- Number / Input Number ----

    fun numberSetValue(
        domain: String,
        entityId: String,
        value: Double,
        min: Double? = null,
        max: Double? = null,
    ): HaServiceCall {
        val targetDomain = if (domain == "input_number") "input_number" else "number"
        var clamped = value
        if (min != null && clamped < min) clamped = min
        if (max != null && clamped > max) clamped = max
        return HaServiceCall(targetDomain, "set_value", mapOf("entity_id" to entityId, "value" to clamped))
    }

    // ---- Media Player ----

    fun mediaPlayPause(entityId: String): HaServiceCall =
        HaServiceCall("media_player", "media_play_pause", mapOf("entity_id" to entityId))

    fun mediaPrevious(entityId: String): HaServiceCall =
        HaServiceCall("media_player", "media_previous_track", mapOf("entity_id" to entityId))

    fun mediaNext(entityId: String): HaServiceCall =
        HaServiceCall("media_player", "media_next_track", mapOf("entity_id" to entityId))

    fun mediaVolumeSet(entityId: String, volumePct: Int): HaServiceCall {
        val level = volumePct.coerceIn(0, 100) / 100.0
        return HaServiceCall("media_player", "volume_set", mapOf("entity_id" to entityId, "volume_level" to level))
    }

    fun mediaVolumeMute(entityId: String, muted: Boolean): HaServiceCall =
        HaServiceCall("media_player", "volume_mute", mapOf("entity_id" to entityId, "is_volume_muted" to muted))

    fun mediaSelectSource(entityId: String, source: String): HaServiceCall =
        HaServiceCall("media_player", "select_source", mapOf("entity_id" to entityId, "source" to source))

    // ---- Vacuum ----

    fun vacuumStart(entityId: String): HaServiceCall =
        HaServiceCall("vacuum", "start", mapOf("entity_id" to entityId))

    fun vacuumPause(entityId: String): HaServiceCall =
        HaServiceCall("vacuum", "pause", mapOf("entity_id" to entityId))

    fun vacuumStop(entityId: String): HaServiceCall =
        HaServiceCall("vacuum", "stop", mapOf("entity_id" to entityId))

    fun vacuumDock(entityId: String): HaServiceCall =
        HaServiceCall("vacuum", "return_to_base", mapOf("entity_id" to entityId))

    // ---- Lock / Switch / Trigger ----

    fun lockLock(entityId: String): HaServiceCall =
        HaServiceCall("lock", "lock", mapOf("entity_id" to entityId))

    fun lockUnlock(entityId: String): HaServiceCall =
        HaServiceCall("lock", "unlock", mapOf("entity_id" to entityId))

    fun switchTurnOn(domain: String, entityId: String): HaServiceCall {
        val target = if (domain == "input_boolean") "input_boolean" else "switch"
        return HaServiceCall(target, "turn_on", mapOf("entity_id" to entityId))
    }

    fun switchTurnOff(domain: String, entityId: String): HaServiceCall {
        val target = if (domain == "input_boolean") "input_boolean" else "switch"
        return HaServiceCall(target, "turn_off", mapOf("entity_id" to entityId))
    }

    fun triggerAction(domain: String, entityId: String): HaServiceCall? = when (domain) {
        "scene" -> HaServiceCall("scene", "turn_on", mapOf("entity_id" to entityId))
        "script" -> HaServiceCall("script", "turn_on", mapOf("entity_id" to entityId))
        "button" -> HaServiceCall("button", "press", mapOf("entity_id" to entityId))
        else -> null
    }
}
