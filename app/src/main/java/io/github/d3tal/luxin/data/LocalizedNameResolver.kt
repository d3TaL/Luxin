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
    val enToRu: Map<String, String> = emptyMap()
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
    val enToRu: Map<String, String> = emptyMap()
) {
    private val normalizedChsToRu: Map<String, String>
    private val partChsToRu: Map<String, String>
    private val normalizedEnToRu: Map<String, String>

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
            return RuLocalizationCatalog(payload.chsToRu, areas, types, payload.enToRu)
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
