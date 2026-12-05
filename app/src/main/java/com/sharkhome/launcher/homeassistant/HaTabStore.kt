package com.sharkhome.launcher.homeassistant

/**
 * Pure-Kotlin customizable card model, JSON codec, one-time seeding, and persistence coordinator
 * for the Home Assistant sidebar tab (R2). Zero Android / org.json dependencies so JVM tests run cleanly.
 */
data class HaTabCard(
    val id: String,
    val title: String,
    val entityIds: List<String> = emptyList(),
)

data class HaTabSeedResult(
    val cards: List<HaTabCard>,
    val seeded: Boolean,
    val changed: Boolean,
)

interface HaTabStorage {
    var haDefaultEntities: List<String>
    var haTabCards: List<HaTabCard>
    var haTabCardsSeeded: Boolean
    var haTabVisible: Boolean
    var haTabAutoShown: Boolean
}

object HaTabStore {

    fun encodeCards(cards: List<HaTabCard>): String {
        val list = cards.map { card ->
            mapOf(
                "id" to card.id,
                "title" to card.title.trim().ifBlank { "Home Assistant" },
                "entityIds" to card.entityIds.map { it.trim() }.filter { it.isNotBlank() }.distinct(),
            )
        }
        return HaJson.stringify(list)
    }

    fun decodeCards(raw: String): List<HaTabCard> {
        if (raw.isBlank()) return emptyList()
        val arr = runCatching { HaJson.parseArray(raw) }.getOrNull() ?: return emptyList()
        val usedIds = HashSet<String>()
        val out = ArrayList<HaTabCard>(arr.size)
        arr.forEachIndexed { idx, item ->
            val obj = item as? Map<*, *> ?: return@forEachIndexed
            val rawId = obj["id"]?.toString()?.trim()?.takeIf { it.isNotBlank() && it != "null" }
            var id = rawId ?: "card_${idx + 1}"
            while (id in usedIds) id = "${id}_$idx"
            usedIds.add(id)
            val title = obj["title"]?.toString()?.trim()?.takeIf { it.isNotBlank() && it != "null" } ?: "Home Assistant"
            val entitiesRaw = obj["entityIds"] as? Iterable<*> ?: emptyList<Any?>()
            val entityIds = entitiesRaw
                .mapNotNull { it?.toString()?.trim()?.takeIf { s -> s.isNotBlank() && s != "null" } }
                .distinct()
            out.add(HaTabCard(id = id, title = title, entityIds = entityIds))
        }
        return out
    }

    fun nextCardId(cards: List<HaTabCard>): String {
        val existing = cards.map { it.id }.toSet()
        var n = cards.size + 1
        while ("card_$n" in existing) n++
        return "card_$n"
    }

    fun addCard(cards: List<HaTabCard>, title: String, entityIds: List<String> = emptyList()): List<HaTabCard> {
        val cleanTitle = title.trim().ifBlank { "Card ${cards.size + 1}" }
        val cleanIds = entityIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        return cards + HaTabCard(id = nextCardId(cards), title = cleanTitle, entityIds = cleanIds)
    }

    fun renameCard(cards: List<HaTabCard>, cardId: String, newTitle: String): List<HaTabCard> {
        val clean = newTitle.trim()
        if (clean.isBlank()) return cards
        return cards.map { if (it.id == cardId) it.copy(title = clean) else it }
    }

    fun moveCard(cards: List<HaTabCard>, fromIndex: Int, toIndex: Int): List<HaTabCard> {
        if (fromIndex !in cards.indices || toIndex !in cards.indices || fromIndex == toIndex) return cards
        val mutable = cards.toMutableList()
        val item = mutable.removeAt(fromIndex)
        mutable.add(toIndex, item)
        return mutable
    }

    fun deleteCard(cards: List<HaTabCard>, cardId: String): List<HaTabCard> =
        cards.filterNot { it.id == cardId }

    fun toggleEntity(cards: List<HaTabCard>, cardId: String, entityId: String): List<HaTabCard> {
        val cleanId = entityId.trim()
        if (cleanId.isBlank()) return cards
        return cards.map { card ->
            if (card.id != cardId) card
            else {
                val next = if (cleanId in card.entityIds) {
                    card.entityIds.filterNot { it == cleanId }
                } else {
                    card.entityIds + cleanId
                }
                card.copy(entityIds = next.distinct())
            }
        }
    }

    fun setCardEntities(cards: List<HaTabCard>, cardId: String, entityIds: List<String>): List<HaTabCard> {
        val clean = entityIds.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        return cards.map { if (it.id == cardId) it.copy(entityIds = clean) else it }
    }

    fun seedIfNeeded(
        defaultEntities: List<String>,
        currentCards: List<HaTabCard>,
        alreadySeeded: Boolean,
    ): HaTabSeedResult {
        if (alreadySeeded) return HaTabSeedResult(currentCards, seeded = true, changed = false)
        if (currentCards.isNotEmpty()) return HaTabSeedResult(currentCards, seeded = true, changed = true)
        val cleanDefaults = defaultEntities.map { it.trim() }.filter { it.isNotBlank() }.distinct()
        val seededCards = if (cleanDefaults.isNotEmpty()) {
            listOf(HaTabCard(id = "card_1", title = "Pinned", entityIds = cleanDefaults))
        } else {
            emptyList()
        }
        return HaTabSeedResult(seededCards, seeded = true, changed = true)
    }

    fun seedStorageIfNeeded(storage: HaTabStorage): List<HaTabCard> {
        val res = seedIfNeeded(storage.haDefaultEntities, storage.haTabCards, storage.haTabCardsSeeded)
        if (res.changed) {
            storage.haTabCards = res.cards
            storage.haTabCardsSeeded = res.seeded
        }
        return res.cards
    }

    fun onConnected(storage: HaTabStorage) {
        if (!storage.haTabAutoShown) {
            storage.haTabAutoShown = true
            storage.haTabVisible = true
        }
    }

    fun setSidebarVisible(storage: HaTabStorage, visible: Boolean) {
        storage.haTabAutoShown = true
        storage.haTabVisible = visible
    }

    fun onClearCredentials(storage: HaTabStorage) {
        storage.haTabVisible = false
        storage.haTabAutoShown = false
    }
}
