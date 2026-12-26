package io.github.d3tal.luxin.data

import android.content.Context
import io.github.d3tal.luxin.data.db.LocalizedEntityTypes
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RuLocalizationPayload(
    val chsToRu: Map<String, String> = emptyMap(),
    val areasById: Map<String, String> = emptyMap(),
    val itemTypesById: Map<String, String> = emptyMap(),
    val enToRu: Map<String, String> = emptyMap(),
    val layerGroupsById: Map<String, String> = emptyMap(),
    val layerLevelsById: Map<String, String> = emptyMap()
)

/**
 * Pure Kotlin localization resolver following the priority:
 * 1. Manual user override in Room (`source = "manual"`, keyed by Kongying ID)
 * 2. Official game TextMap RU translation (`kongying_ru_names.json`)
 * 3. English map dictionary (`type_names.json`), translated via `enToRu` when available
 * 4. Original Kongying name (`zh-Hans`)
 */
class RuLocalizationCatalog(
    val chsToRu: Map<String, String>,
    val areasById: Map<Long, String>,
    val itemTypesById: Map<Long, String>,
    val enToRu: Map<String, String> = emptyMap(),
    val layerGroupsById: Map<String, String> = emptyMap(),
    val layerLevelsById: Map<String, String> = emptyMap()
) {
    private val normalizedChsToRu: Map<String, String>
    private val partChsToRu: Map<String, String>
    private val normalizedEnToRu: Map<String, String>
    private val layerLevelByBareId: Map<String, String>
    private val layerGroupByBareId: Map<String, String>

    init {
        val norm = HashMap<String, String>(chsToRu.size * 2)
        val parts = HashMap<String, String>(64)
        for ((k, v) in chsToRu) {
            if (v.isBlank()) continue
            val nk = normalizeKey(k)
            if (nk.isNotEmpty() && nk !in norm) {
                norm[nk] = v
            }
            if ('-' in nk) {
                for (part in nk.split('-')) {
                    if (part.length >= 2 && part !in parts) {
                        parts[part] = v
                    }
                }
            }
        }
        normalizedChsToRu = norm
        partChsToRu = parts

        val enNorm = HashMap<String, String>(enToRu.size * 2)
        for ((k, v) in enToRu) {
            val ek = k.trim().lowercase()
            if (ek.isNotEmpty() && v.isNotBlank() && ek !in enNorm) {
                enNorm[ek] = v
            }
        }
        normalizedEnToRu = enNorm

        val bareLevels = HashMap<String, String>(layerLevelsById.size)
        for ((k, v) in layerLevelsById) {
            if (v.isBlank()) continue
            val firstColon = k.indexOf(':')
            if (firstColon > 0 && k.indexOf(':', firstColon + 1) < 0) {
                val bare = k.substring(firstColon + 1)
                if (bare.isNotEmpty() && bare !in bareLevels) {
                    bareLevels[bare] = v
                }
            }
        }
        layerLevelByBareId = bareLevels

        val bareGroups = HashMap<String, String>(layerGroupsById.size)
        for ((k, v) in layerGroupsById) {
            if (v.isBlank()) continue
            val colon = k.indexOf(':')
            val bare = if (colon > 0) k.substring(colon + 1) else k
            if (bare.isNotEmpty() && bare !in bareGroups) {
                bareGroups[bare] = v
            }
        }
        layerGroupByBareId = bareGroups
    }

    fun lookupChsToRu(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        lookupDirectOrNormalized(trimmed)?.let { return it }
        val withoutTrailingParen = trimmed.replace(TRAILING_PAREN_REGEX, "").trim()
        if (withoutTrailingParen.isNotEmpty() && withoutTrailingParen != trimmed) {
            lookupDirectOrNormalized(withoutTrailingParen)?.let { return it }
        }
        return null
    }

    fun lookupEnToRu(raw: String): String? {
        val key = raw.trim().lowercase()
        if (key.isEmpty()) return null
        return normalizedEnToRu[key]
    }

    fun lookupLayerGroup(space: String?, groupId: String): String? {
        val sp = space?.trim()?.lowercase().orEmpty()
        if (sp.isNotEmpty()) {
            layerGroupsById["$sp:$groupId"]?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return layerGroupsById[groupId]?.takeIf { it.isNotBlank() }
            ?: layerGroupByBareId[groupId]?.takeIf { it.isNotBlank() }
    }

    fun lookupLayerLevel(space: String?, levelId: String, groupId: String? = null): String? {
        val sp = space?.trim()?.lowercase().orEmpty()
        if (sp.isNotEmpty() && !groupId.isNullOrBlank()) {
            layerLevelsById["$sp:$groupId:$levelId"]?.takeIf { it.isNotBlank() }?.let { return it }
        }
        if (sp.isNotEmpty()) {
            layerLevelsById["$sp:$levelId"]?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return layerLevelsById[levelId]?.takeIf { it.isNotBlank() }
            ?: layerLevelByBareId[levelId]?.takeIf { it.isNotBlank() }
    }

    private fun lookupDirectOrNormalized(trimmed: String): String? {
        chsToRu[trimmed]?.takeIf { it.isNotBlank() }?.let { return it }
        val cleaned = trimmed.replace(BRACKETS_REGEX, "").trim()
        chsToRu[cleaned]?.takeIf { it.isNotBlank() }?.let { return it }
        val normalized = normalizeKey(trimmed)
        if (normalized.isEmpty()) return null
        normalizedChsToRu[normalized]?.let { return it }
        if ('-' in normalized) {
            for (part in normalized.split('-').asReversed()) {
                if (part.isNotEmpty()) {
                    normalizedChsToRu[part]?.let { return it }
                    partChsToRu[part]?.let { return it }
                }
            }
        } else {
            partChsToRu[normalized]?.let { return it }
        }
        return null
    }

    companion object {
        private val BRACKETS_REGEX = Regex("[「」【】（）()]")
        private val DASH_REGEX = Regex("\\s*[-–—－]\\s*")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val TRAILING_PAREN_REGEX = Regex("\\s*[（(][^（()）]*[)）]\\s*$")
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        val EMPTY = RuLocalizationCatalog(emptyMap(), emptyMap(), emptyMap(), emptyMap())

        private fun normalizeKey(raw: String): String =
            raw.replace(BRACKETS_REGEX, "")
                .replace(DASH_REGEX, "-")
                .replace(WHITESPACE_REGEX, " ")
                .trim()

        fun parse(rawJson: String): RuLocalizationCatalog {
            val payload = json.decodeFromString(RuLocalizationPayload.serializer(), rawJson)
            val areas = HashMap<Long, String>(payload.areasById.size)
            for ((k, v) in payload.areasById) {
                k.toLongOrNull()?.let { id -> if (v.isNotBlank()) areas[id] = v }
            }
            val types = HashMap<Long, String>(payload.itemTypesById.size)
            for ((k, v) in payload.itemTypesById) {
                k.toLongOrNull()?.let { id -> if (v.isNotBlank()) types[id] = v }
            }
            return RuLocalizationCatalog(
                chsToRu = payload.chsToRu,
                areasById = areas,
                itemTypesById = types,
                enToRu = payload.enToRu,
                layerGroupsById = payload.layerGroupsById,
                layerLevelsById = payload.layerLevelsById
            )
        }
    }
}

object LocalizedNameResolver {
    private const val ASSET_RU_NAMES = "map_icons/kongying_ru_names.json"

    @Volatile
    private var cachedRu: RuLocalizationCatalog? = null
    private val lock = Any()

    fun ruCatalog(context: Context): RuLocalizationCatalog {
        cachedRu?.let { return it }
        return synchronized(lock) {
            cachedRu?.let { return@synchronized it }
            val loaded = runCatching {
                val text = context.applicationContext.assets.open(ASSET_RU_NAMES)
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                RuLocalizationCatalog.parse(text)
            }.getOrDefault(RuLocalizationCatalog.EMPTY)
            cachedRu = loaded
            loaded
        }
    }

    fun resolveItemName(
        item: KongyingItem,
        manualOverrides: Map<Pair<String, Long>, String>,
        ruCatalog: RuLocalizationCatalog,
        iconCatalog: MapIconCatalog = MapIconCatalog.EMPTY
    ): String {
        manualOverrides[LocalizedEntityTypes.ITEM to item.id]
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        ruCatalog.lookupChsToRu(item.name)?.let { return it }
        val enFallback = iconCatalog.nameForIconId(item.iconId)?.takeIf { it.isNotBlank() }
        if (enFallback != null) {
            return ruCatalog.lookupEnToRu(enFallback) ?: enFallback
        }
        return item.name.ifBlank { "Предмет #${item.id}" }
    }

    fun resolveMarkerTitle(
        record: LocalMarkerRecord,
        item: KongyingItem?,
        manualOverrides: Map<Pair<String, Long>, String>,
        ruCatalog: RuLocalizationCatalog,
        iconCatalog: MapIconCatalog = MapIconCatalog.EMPTY
    ): String {
        if (item != null) {
            return resolveItemName(item, manualOverrides, ruCatalog, iconCatalog)
        }
        ruCatalog.lookupChsToRu(record.title)?.let { return it }
        val enFallback = iconCatalog.nameForIconId(record.iconId)?.takeIf { it.isNotBlank() }
        if (enFallback != null) {
            return ruCatalog.lookupEnToRu(enFallback) ?: enFallback
        }
        return record.title.ifBlank { "Метка #${record.id}" }
    }

    private val IGNORED_SECONDARY_ZH = setOf(
        "宝箱相关", "不计数", "坐标", "直接开启", "空宝箱", "概率不存在", "被奇馈覆盖", "璃月区域"
    )

    /**
     * Resolves meaningful secondary item labels from [LocalMarkerRecord.extraItemIds]
     * (for example, showing both a chest rarity and the linked puzzle mechanic in the marker card).
     * Service/meta Kongying tags like `宝箱相关` or `不计数` are filtered out.
     */
    fun resolveMarkerSecondaryLabels(
        record: LocalMarkerRecord,
        itemLookup: (Long) -> KongyingItem?,
        manualOverrides: Map<Pair<String, Long>, String>,
        ruCatalog: RuLocalizationCatalog,
        iconCatalog: MapIconCatalog = MapIconCatalog.EMPTY
    ): List<String> {
        if (record.extraItemIds.isEmpty()) return emptyList()
        val primaryName = itemLookup(record.itemId)?.let {
            resolveItemName(it, manualOverrides, ruCatalog, iconCatalog)
        }?.trim()?.lowercase()
        val result = ArrayList<String>(record.extraItemIds.size)
        val seen = HashSet<String>()
        if (!primaryName.isNullOrEmpty()) seen.add(primaryName)
        for (extraId in record.extraItemIds) {
            val item = itemLookup(extraId) ?: continue
            val rawZh = item.name.trim()
            if (rawZh in IGNORED_SECONDARY_ZH || rawZh.startsWith("计入")) continue
            val localized = resolveItemName(item, manualOverrides, ruCatalog, iconCatalog).trim()
            val norm = localized.lowercase()
            if (localized.isNotEmpty() && seen.add(norm)) {
                result.add(localized)
            }
        }
        return result
    }

    fun resolveAreaName(
        area: KongyingArea,
        manualOverrides: Map<Pair<String, Long>, String>,
        ruCatalog: RuLocalizationCatalog
    ): String {
        manualOverrides[LocalizedEntityTypes.AREA to area.id]
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        ruCatalog.areasById[area.id]?.let { return it }
        ruCatalog.lookupChsToRu(area.name)?.let { return it }
        return area.name.ifBlank { "Область #${area.id}" }
    }

    fun resolveItemTypeName(
        typeId: Long,
        manualOverrides: Map<Pair<String, Long>, String>,
        ruCatalog: RuLocalizationCatalog
    ): String {
        manualOverrides[LocalizedEntityTypes.ITEM_TYPE to typeId]
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
        return ruCatalog.itemTypesById[typeId] ?: "Тип #$typeId"
    }
}
