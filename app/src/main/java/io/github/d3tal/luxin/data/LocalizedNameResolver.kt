package io.github.d3tal.luxin.data

import android.content.Context
import io.github.d3tal.luxin.data.db.LocalizedEntityTypes
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class RuLocalizationPayload(
    val chsToRu: Map<String, String> = emptyMap(),
    val areasById: Map<String, String> = emptyMap(),
    val itemTypesById: Map<String, String> = emptyMap()
)

/**
 * Pure Kotlin localization resolver following the priority:
 * 1. Manual user override in Room (`source = "manual"`, keyed by Kongying ID)
 * 2. Official game TextMap RU translation (`kongying_ru_names.json`)
 * 3. English map dictionary (`type_names.json`) for items when no RU match exists
 * 4. Original Kongying name (`zh-Hans`)
 */
class RuLocalizationCatalog(
    val chsToRu: Map<String, String>,
    val areasById: Map<Long, String>,
    val itemTypesById: Map<Long, String>
) {
    fun lookupChsToRu(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        chsToRu[trimmed]?.let { return it }
        val cleaned = trimmed.replace(BRACKETS_REGEX, "").trim()
        chsToRu[cleaned]?.let { return it }
        if ('-' in cleaned) {
            for (part in cleaned.split('-').asReversed()) {
                val p = part.trim()
                if (p.isNotEmpty()) chsToRu[p]?.let { return it }
            }
        }
        return null
    }

    companion object {
        private val BRACKETS_REGEX = Regex("[「」【】（）()]")
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        val EMPTY = RuLocalizationCatalog(emptyMap(), emptyMap(), emptyMap())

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
            return RuLocalizationCatalog(payload.chsToRu, areas, types)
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
        iconCatalog.nameForIconId(item.iconId)?.takeIf { it.isNotBlank() }?.let { return it }
        return item.name.ifBlank { "Предмет #${item.id}" }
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
