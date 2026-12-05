package com.sharkhome.launcher.homeassistant

import kotlin.math.roundToInt

/**
 * Pure-Kotlin capability extraction from live Home Assistant entity attributes.
 * Every domain control is gated strictly on live attribute/feature presence so unsupported controls are omitted.
 */
sealed class HaCapabilities {

    data class Climate(
        val currentTemp: Double?,
        val targetTemp: Double?,
        val minTemp: Double?,
        val maxTemp: Double?,
        val tempStep: Double,
        val canSetTemp: Boolean,
        val hvacModes: List<String>,
        val currentHvacMode: String?,
        val fanModes: List<String>,
        val currentFanMode: String?,
        val swingModes: List<String>,
        val currentSwingMode: String?,
    ) : HaCapabilities()

    data class Light(
        val isOn: Boolean,
        val supportsBrightness: Boolean,
        val brightnessPct: Int?,
        val supportsColorTemp: Boolean,
        val minKelvin: Int?,
        val maxKelvin: Int?,
        val kelvin: Int?,
        val colorModes: List<String>,
    ) : HaCapabilities()

    data class Fan(
        val isOn: Boolean,
        val supportsSpeed: Boolean,
        val percentage: Int?,
        val percentageStep: Double,
        val presetModes: List<String>,
        val presetMode: String?,
    ) : HaCapabilities()

    data class Cover(
        val state: String,
        val supportsStop: Boolean,
        val supportsPosition: Boolean,
        val currentPosition: Int?,
    ) : HaCapabilities()

    data class Select(
        val domain: String,
        val options: List<String>,
        val currentOption: String,
    ) : HaCapabilities()

    data class NumberValue(
        val domain: String,
        val min: Double?,
        val max: Double?,
        val step: Double,
        val value: Double?,
        val unit: String?,
    ) : HaCapabilities()

    data class MediaPlayer(
        val state: String,
        val isPlaying: Boolean,
        val supportsPlayPause: Boolean,
        val supportsPrev: Boolean,
        val supportsNext: Boolean,
        val supportsVolume: Boolean,
        val volumePct: Int?,
        val supportsMute: Boolean,
        val isMuted: Boolean?,
        val supportsSource: Boolean,
        val sourceList: List<String>,
        val currentSource: String?,
        val mediaTitle: String?,
        val mediaArtist: String?,
    ) : HaCapabilities()

    data class Vacuum(
        val state: String,
        val supportsStart: Boolean,
        val supportsPause: Boolean,
        val supportsStop: Boolean,
        val supportsDock: Boolean,
    ) : HaCapabilities()

    data class Lock(val isLocked: Boolean) : HaCapabilities()

    data class Toggle(val domain: String, val isOn: Boolean) : HaCapabilities()

    data class Trigger(val domain: String) : HaCapabilities()

    data class ReadOnly(val domain: String) : HaCapabilities()

    companion object {
        fun from(entity: HaEntity): HaCapabilities {
            val attrs = entity.attributes
            val sf = intAttr(attrs, "supported_features")

            fun hasFeature(bit: Int): Boolean = sf != null && (sf and bit) != 0
            fun featureFlagOrDefault(mask: Int, defaultWhenAbsent: Boolean): Boolean =
                if (sf == null) defaultWhenAbsent else (sf and mask) != 0

            return when (entity.domain) {
                "climate" -> {
                    val minT = numAttr(attrs, "min_temp")
                    val maxT = numAttr(attrs, "max_temp")
                    val step = numAttr(attrs, "target_temp_step")?.takeIf { it > 0.0 } ?: 0.5
                    val canSetTemp = entity.targetTemp != null || hasFeature(1) || (minT != null && maxT != null)
                    Climate(
                        currentTemp = entity.currentTemp ?: numAttr(attrs, "current_temperature"),
                        targetTemp = entity.targetTemp ?: numAttr(attrs, "temperature"),
                        minTemp = minT,
                        maxTemp = maxT,
                        tempStep = step,
                        canSetTemp = canSetTemp,
                        hvacModes = strListAttr(attrs, "hvac_modes"),
                        currentHvacMode = entity.state.takeIf { it.isNotBlank() && !entity.isUnavailable },
                        fanModes = strListAttr(attrs, "fan_modes"),
                        currentFanMode = strAttr(attrs, "fan_mode"),
                        swingModes = strListAttr(attrs, "swing_modes"),
                        currentSwingMode = strAttr(attrs, "swing_mode"),
                    )
                }

                "light" -> {
                    val colorModes = strListAttr(attrs, "supported_color_modes")
                    val brightnessPct = numAttr(attrs, "brightness")
                        ?.let { ((it / 255.0) * 100.0).roundToInt().coerceIn(0, 100) }
                    val supportsBrightness = brightnessPct != null ||
                        colorModes.any { it !in setOf("onoff", "unknown") }

                    val kelvin = intAttr(attrs, "color_temp_kelvin")
                        ?: intAttr(attrs, "color_temp")?.takeIf { it > 0 }?.let { (1_000_000.0 / it).roundToInt() }
                    val rawMinK = intAttr(attrs, "min_color_temp_kelvin")
                        ?: intAttr(attrs, "max_mireds")?.takeIf { it > 0 }?.let { (1_000_000.0 / it).roundToInt() }
                    val rawMaxK = intAttr(attrs, "max_color_temp_kelvin")
                        ?: intAttr(attrs, "min_mireds")?.takeIf { it > 0 }?.let { (1_000_000.0 / it).roundToInt() }
                    val (minK, maxK) = if (rawMinK != null && rawMaxK != null && rawMinK > rawMaxK) {
                        rawMaxK to rawMinK
                    } else {
                        rawMinK to rawMaxK
                    }
                    val supportsColorTemp = "color_temp" in colorModes ||
                        kelvin != null ||
                        (minK != null && maxK != null)

                    Light(
                        isOn = entity.state == "on",
                        supportsBrightness = supportsBrightness,
                        brightnessPct = brightnessPct,
                        supportsColorTemp = supportsColorTemp,
                        minKelvin = minK,
                        maxKelvin = maxK,
                        kelvin = kelvin,
                        colorModes = colorModes,
                    )
                }

                "fan" -> {
                    val pct = intAttr(attrs, "percentage")?.coerceIn(0, 100)
                    val step = numAttr(attrs, "percentage_step")?.takeIf { it > 0.0 } ?: 10.0
                    val supportsSpeed = pct != null || hasFeature(1)
                    Fan(
                        isOn = entity.state == "on",
                        supportsSpeed = supportsSpeed,
                        percentage = pct,
                        percentageStep = step,
                        presetModes = strListAttr(attrs, "preset_modes"),
                        presetMode = strAttr(attrs, "preset_mode"),
                    )
                }

                "cover" -> {
                    val pos = intAttr(attrs, "current_position")?.coerceIn(0, 100)
                    Cover(
                        state = entity.state,
                        supportsStop = featureFlagOrDefault(8, true),
                        supportsPosition = pos != null || hasFeature(4),
                        currentPosition = pos,
                    )
                }

                "select", "input_select" -> Select(
                    domain = entity.domain,
                    options = strListAttr(attrs, "options"),
                    currentOption = entity.state,
                )

                "number", "input_number" -> NumberValue(
                    domain = entity.domain,
                    min = numAttr(attrs, "min"),
                    max = numAttr(attrs, "max"),
                    step = numAttr(attrs, "step")?.takeIf { it > 0.0 } ?: 1.0,
                    value = entity.state.toDoubleOrNull(),
                    unit = entity.unit ?: strAttr(attrs, "unit_of_measurement"),
                )

                "media_player" -> {
                    val volPct = numAttr(attrs, "volume_level")
                        ?.let { (it * 100.0).roundToInt().coerceIn(0, 100) }
                    val isMuted = boolAttr(attrs, "is_volume_muted")
                    val sources = strListAttr(attrs, "source_list")
                    MediaPlayer(
                        state = entity.state,
                        isPlaying = entity.state == "playing",
                        supportsPlayPause = featureFlagOrDefault(1 or 16384, true),
                        supportsPrev = featureFlagOrDefault(16, true),
                        supportsNext = featureFlagOrDefault(32, true),
                        supportsVolume = volPct != null || hasFeature(4) || hasFeature(1024),
                        volumePct = volPct,
                        supportsMute = isMuted != null || hasFeature(8),
                        isMuted = isMuted,
                        supportsSource = sources.isNotEmpty() && featureFlagOrDefault(2048, true),
                        sourceList = sources,
                        currentSource = strAttr(attrs, "source"),
                        mediaTitle = strAttr(attrs, "media_title"),
                        mediaArtist = strAttr(attrs, "media_artist"),
                    )
                }

                "vacuum" -> Vacuum(
                    state = entity.state,
                    supportsStart = featureFlagOrDefault(8192, true),
                    supportsPause = featureFlagOrDefault(4, true),
                    supportsStop = featureFlagOrDefault(8, false),
                    supportsDock = featureFlagOrDefault(16, true),
                )

                "lock" -> Lock(isLocked = entity.state == "locked")

                "switch", "input_boolean" -> Toggle(domain = entity.domain, isOn = entity.state == "on")

                "scene", "script", "button" -> Trigger(domain = entity.domain)

                else -> ReadOnly(domain = entity.domain)
            }
        }

        internal fun strAttr(attrs: Map<String, Any?>, key: String): String? =
            attrs[key]?.toString()?.takeIf { it.isNotBlank() && it != "null" }

        internal fun numAttr(attrs: Map<String, Any?>, key: String): Double? = when (val v = attrs[key]) {
            is Number -> v.toDouble().takeIf { it.isFinite() }
            is String -> v.toDoubleOrNull()?.takeIf { it.isFinite() }
            else -> null
        }

        internal fun intAttr(attrs: Map<String, Any?>, key: String): Int? =
            numAttr(attrs, key)?.roundToInt()

        internal fun boolAttr(attrs: Map<String, Any?>, key: String): Boolean? = when (val v = attrs[key]) {
            is Boolean -> v
            is String -> when (v.lowercase()) {
                "true" -> true
                "false" -> false
                else -> null
            }
            else -> null
        }

        internal fun strListAttr(attrs: Map<String, Any?>, key: String): List<String> {
            val raw = attrs[key] as? Iterable<*> ?: return emptyList()
            return raw.mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() && s != "null" } }
        }
    }
}
