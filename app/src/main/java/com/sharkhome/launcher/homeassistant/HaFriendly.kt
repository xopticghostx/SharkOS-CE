package com.sharkhome.launcher.homeassistant

/**
 * Makes a big Home Assistant install readable on the car's screen:
 *  - [renameUnnamed] gives Zigbee devices that were never named (shown as their radio address, e.g. "0xa4c138515ca208a9 Child lock")
 *    a plain label such as "Smart plug ·08a9 · Child lock", worked out from what the device offers;
 *  - [starterCards] builds sensible first cards (lights, climate, plugs, doors, scenes, temperatures, people) from the real entities.
 * Pure Kotlin, nothing here talks to Home Assistant or changes anything in it.
 */
object HaFriendly {
    private val HEX = Regex("^(0x[0-9a-fA-F]{8,16})(.*)$")

    private fun hexOf(e: HaEntity): Pair<String, String>? {
        HEX.find(e.name.trim())?.let { return it.groupValues[1].lowercase() to it.groupValues[2].trim() }
        // No friendly name set: the entity id itself starts with the address (sensor.0xa4c1..._power).
        val rest = e.entityId.substringAfter('.')
        HEX.find(rest)?.let { m -> return m.groupValues[1].lowercase() to m.groupValues[2].trim('_').replace('_', ' ').replaceFirstChar { it.uppercase() } }
        return null
    }

    private fun kindOf(group: List<HaEntity>): String {
        val ids = group.map { it.entityId.lowercase() }
        val domains = group.map { it.domain }.toSet()
        fun has(s: String) = ids.any { it.contains(s) }
        return when {
            "light" in domains -> "Light"
            "cover" in domains -> "Blind"
            "climate" in domains -> "Thermostat"
            "switch" in domains && (has("_power") || has("_energy")) -> "Smart plug"
            has("water_leak") -> "Leak sensor"
            has("smoke") -> "Smoke alarm"
            has("contact") -> "Door/window sensor"
            has("occupancy") || has("presence") || has("motion") -> "Motion sensor"
            has("temperature") && has("humidity") -> "Temp & humidity sensor"
            has("temperature") -> "Temperature sensor"
            has("action") -> "Remote"
            "switch" in domains -> "Switch"
            else -> "Zigbee device"
        }
    }

    fun renameUnnamed(all: Map<String, HaEntity>): Map<String, HaEntity> {
        val parts = HashMap<String, Pair<String, String>>() // entity id -> (address, what is left of the name)
        val groups = HashMap<String, MutableList<HaEntity>>()
        for (e in all.values) {
            val p = hexOf(e) ?: continue
            parts[e.entityId] = p
            groups.getOrPut(p.first) { mutableListOf() }.add(e)
        }
        if (groups.isEmpty()) return all
        val label = groups.mapValues { (hex, es) -> "${kindOf(es)} ·${hex.takeLast(4)}" }
        val out = LinkedHashMap<String, HaEntity>(all.size)
        for ((id, e) in all) {
            val p = parts[id]
            out[id] = if (p == null) e else e.copy(name = label.getValue(p.first) + if (p.second.isBlank()) "" else " · ${p.second}")
        }
        return out
    }

    /** Settings-type entities (child lock, LED mode, countdown…) that nobody wants as a tile. */
    private val NOISE = listOf(
        "child_lock", "indicator", "power_outage", "switch_type", "backlight", "led_", "calibrat", "countdown", "identify",
        "_update", "linkquality", "last_seen", "_restart",
    )

    private val PLUGGY = Regex("plug|outlet|socket|power point|fan|pump|heater|sprinkler|irrigation|pool|kettle|lamp")

    private fun noise(e: HaEntity): Boolean = e.domain == "update" || e.domain == "button" || NOISE.any { e.entityId.contains(it) }

    /** (title, entity ids) for each starter card that has something in it, at most 12 entities each. */
    fun starterCards(all: Collection<HaEntity>): List<Pair<String, List<String>>> {
        val ok = all.filter { !it.isUnavailable && !noise(it) }.sortedBy { it.name.lowercase() }
        fun pick(f: (HaEntity) -> Boolean) = ok.filter(f).take(12).map { it.entityId }
        val doorClasses = setOf("door", "garage_door", "window", "opening")
        return listOf(
            "Lights" to pick { it.domain == "light" },
            "Climate" to pick { it.domain == "climate" },
            // Only real plugs and appliances: most "switch" entities are settings (camera flip, adaptive lighting modes, firmware).
            "Switches & plugs" to pick { it.domain == "switch" && (it.deviceClass == "outlet" || PLUGGY.containsMatchIn(it.name.lowercase())) },
            "Doors, windows & locks" to pick { it.domain == "lock" || it.domain == "cover" || (it.domain == "binary_sensor" && it.deviceClass in doorClasses) },
            "Scenes & scripts" to pick { it.domain == "scene" || it.domain == "script" },
            "Temperature & power" to pick { it.domain == "sensor" && it.deviceClass in setOf("temperature", "humidity", "power") },
            "People" to pick { it.domain == "person" },
        ).filter { it.second.isNotEmpty() }
    }
}
