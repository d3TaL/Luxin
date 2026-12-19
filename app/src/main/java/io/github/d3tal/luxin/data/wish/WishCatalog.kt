package io.github.d3tal.luxin.data.wish

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class WishCatalogItem(
    val code: String,
    val en: String,
    val ru: String,
    val type: String,
    val rarity: Int,
    val standard: Boolean = false
)

@Serializable
private data class WishCatalogPayload(
    val items: List<WishCatalogItem> = emptyList(),
    val ruAliases: Map<String, String> = emptyMap()
)

/**
 * Offline dictionary mapping Genshin Impact characters & weapons between Paimon.moe codes,
 * exact English names (used by Paimon.moe Excel), and Russian names (displayed in Luxin).
 */
class WishCatalog(
    val items: List<WishCatalogItem>,
    ruAliases: Map<String, String> = emptyMap()
) {
    private val byCode = HashMap<String, WishCatalogItem>(items.size * 2)
    private val byEnNorm = HashMap<String, WishCatalogItem>(items.size * 2)
    private val byRuNorm = HashMap<String, WishCatalogItem>(items.size * 2)

    init {
        for (item in items) {
            byCode[item.code.lowercase()] = item
            byEnNorm[normalizeName(item.en)] = item
            byRuNorm[normalizeName(item.ru)] = item
        }
        for ((aliasRu, code) in ruAliases) {
            val target = byCode[code.lowercase()] ?: continue
            byRuNorm.putIfAbsent(normalizeName(aliasRu), target)
        }
    }

    fun findByCode(code: String?): WishCatalogItem? {
        val clean = code?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        byCode[clean]?.let { return it }
        val underscored = clean.replace('-', '_')
        return byCode[underscored]
    }

    fun findByName(name: String?): WishCatalogItem? {
        val norm = normalizeName(name ?: return null)
        if (norm.isEmpty()) return null
        return byRuNorm[norm] ?: byEnNorm[norm] ?: byCode[norm]
    }

    fun resolve(
        code: String? = null,
        nameEn: String? = null,
        nameRu: String? = null
    ): WishCatalogItem? =
        findByCode(code) ?: findByName(nameEn) ?: findByName(nameRu)

    /**
     * Returns true when a 5★ pull on Character Event counts as a standard 50/50 loss,
     * taking debut featured windows for Tighnari (3.0), Dehya (3.5), and Mizuki (5.4) into account.
     */
    fun isStandardFiveStar(itemKey: String, itemType: String, time: String): Boolean {
        val entry = findByCode(itemKey) ?: findByName(itemKey)
        if (entry != null) {
            if (entry.rarity != 5 || !entry.standard) return false
            // Tighnari, Dehya, and Mizuki were featured on their debut character event banners.
            if (entry.type == "character") {
                val debutWindow = DEBUT_FEATURED_WINDOWS[entry.code]
                if (debutWindow != null && time >= debutWindow.first && time <= debutWindow.second) {
                    return false
                }
            }
            return true
        }
        val normKey = itemKey.trim().lowercase()
        return when (itemType) {
            "character" -> normKey in FALLBACK_STANDARD_CHARS
            "weapon" -> normKey in FALLBACK_STANDARD_WEAPONS
            else -> false
        }
    }

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        private val PUNCT_REGEX = Regex("[\\s'’`\"«».,:;_\\-–—]+")

        private val DEBUT_FEATURED_WINDOWS = mapOf(
            "tighnari" to ("2022-08-24 00:00:00" to "2022-09-09 23:59:59"),
            "dehya" to ("2023-03-01 00:00:00" to "2023-03-21 23:59:59"),
            "yumemizuki_mizuki" to ("2025-02-12 00:00:00" to "2025-03-04 23:59:59")
        )

        private val FALLBACK_STANDARD_CHARS = setOf(
            "diluc", "jean", "qiqi", "mona", "keqing", "tighnari", "dehya", "yumemizuki_mizuki"
        )

        private val FALLBACK_STANDARD_WEAPONS = setOf(
            "amos_bow", "skyward_harp", "lost_prayer_to_the_sacred_winds", "skyward_atlas",
            "primordial_jade_winged_spear", "skyward_spine", "wolfs_gravestone",
            "skyward_pride", "skyward_blade", "aquila_favonia"
        )

        val EMPTY = WishCatalog(emptyList())

        fun normalizeName(raw: String): String =
            raw.trim().lowercase()
                .replace('ё', 'е')
                .replace(PUNCT_REGEX, "")

        fun slugify(raw: String): String =
            raw.trim().lowercase()
                .replace("'", "")
                .replace("\u2019", "")
                .replace(Regex("[^a-z0-9а-яё]+"), "_")
                .trim('_')

        fun normalizeItemType(raw: String?): String {
            val s = raw?.trim()?.lowercase().orEmpty()
            return when {
                s.contains("char") || s.contains("перс") || s.contains("角色") -> "character"
                s.contains("weap") || s.contains("оруж") || s.contains("武器") -> "weapon"
                else -> "weapon"
            }
        }

        fun parse(rawJson: String): WishCatalog {
            val payload = json.decodeFromString(WishCatalogPayload.serializer(), rawJson)
            return WishCatalog(payload.items, payload.ruAliases)
        }
    }
}

object WishCatalogStore {
    private const val ASSET_PATH = "wish_catalog.json"

    @Volatile
    private var cached: WishCatalog? = null
    private val lock = Any()

    fun catalog(context: Context): WishCatalog {
        cached?.let { return it }
        return synchronized(lock) {
            cached?.let { return@synchronized it }
            val loaded = runCatching {
                val raw = context.applicationContext.assets.open(ASSET_PATH)
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
                WishCatalog.parse(raw)
            }.getOrDefault(WishCatalog.EMPTY)
            cached = loaded
            loaded
        }
    }
}
