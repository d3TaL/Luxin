package io.github.d3tal.luxin.data.filters

import android.content.Context
import io.github.d3tal.luxin.data.KongyingItem
import kotlinx.serialization.json.Json

/**
 * Immutable catalog of broad marker filters layered over Kongying items.
 * Pure Kotlin (JVM-testable via [parse]).
 */
class BroadFilterCatalog(
    val groups: List<BroadFilterGroup>,
    val filters: List<BroadFilterDefinition>
) {
    val groupsByKey: Map<String, BroadFilterGroup> = groups.associateBy { it.key }
    val filtersByKey: Map<String, BroadFilterDefinition> = filters.associateBy { it.key }

    val sortedGroups: List<BroadFilterGroup> = groups.sortedBy { it.sort }

    val filtersByGroup: Map<String, List<BroadFilterDefinition>> =
        filters.groupBy { it.group }

    val featuredFilters: List<BroadFilterDefinition> =
        filters.filter { it.featured }

    /** Resolves all transitive leaf keys for a filter (or itself if leaf). */
    fun expandFilterKeys(keys: Collection<String>): Set<String> {
        if (keys.isEmpty()) return emptySet()
        val visited = LinkedHashSet<String>(keys.size * 2)
        val stack = ArrayDeque<String>(keys)
        while (stack.isNotEmpty()) {
            val k = stack.removeLast()
            if (!visited.add(k)) continue
            val def = filtersByKey[k] ?: continue
            for (child in def.children) {
                if (child !in visited) stack.addLast(child)
            }
        }
        return visited
    }

    /**
     * Resolves this catalog against a live list of [KongyingItem]s, producing
     * fast lookup tables `filterKey -> Set<itemId>` and `itemId -> List<filterKey>`.
     */
    fun bindToItems(items: List<KongyingItem>): BroadFilterIndex {
        if (filters.isEmpty() || items.isEmpty()) {
            return BroadFilterIndex(this, emptyMap(), emptyMap())
        }

        // Step 1: evaluate own rules for every filter definition
        val ownMatches = HashMap<String, HashSet<Long>>(filters.size * 2)
        for (def in filters) {
            if (def.rules.isEmpty()) continue
            val matched = HashSet<Long>()
            for (item in items) {
                if (matchesAnyRule(item, def.rules)) {
                    matched.add(item.id)
                }
            }
            if (matched.isNotEmpty()) {
                ownMatches[def.key] = matched
            }
        }

        // Step 2: compute transitive union across children (cycle-safe memoization)
        val resolvedByFilter = HashMap<String, Set<Long>>(filters.size * 2)
        val visiting = HashSet<String>()

        fun resolve(key: String): Set<Long> {
            resolvedByFilter[key]?.let { return it }
            if (!visiting.add(key)) return emptySet()
            val def = filtersByKey[key]
            val combined = HashSet<Long>()
            ownMatches[key]?.let { combined.addAll(it) }
            if (def != null) {
                for (child in def.children) {
                    combined.addAll(resolve(child))
                }
            }
            visiting.remove(key)
            val result: Set<Long> = if (combined.isEmpty()) emptySet() else combined
            resolvedByFilter[key] = result
            return result
        }

        for (def in filters) {
            resolve(def.key)
        }

        // Step 3: inverted index itemId -> filterKeys
        val itemToFilters = HashMap<Long, MutableList<String>>(items.size)
        for ((filterKey, itemIds) in resolvedByFilter) {
            for (itemId in itemIds) {
                itemToFilters.getOrPut(itemId) { ArrayList(2) }.add(filterKey)
            }
        }

        return BroadFilterIndex(
            catalog = this,
            itemIdsByFilterKey = resolvedByFilter,
            filterKeysByItemId = itemToFilters
        )
    }

    companion object {
        private const val ASSET_PATH = "map_icons/broad_filter_catalog.json"

        private val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

        val EMPTY = BroadFilterCatalog(emptyList(), emptyList())

        @Volatile
        private var cached: BroadFilterCatalog? = null
        private val lock = Any()

        fun parse(rawJson: String): BroadFilterCatalog {
            val payload = json.decodeFromString(BroadFilterCatalogPayload.serializer(), rawJson)
            return BroadFilterCatalog(
                groups = payload.groups,
                filters = payload.filters
            )
        }

        fun load(context: Context): BroadFilterCatalog {
            cached?.let { return it }
            return synchronized(lock) {
                cached?.let { return@synchronized it }
                val loaded = runCatching {
                    val text = context.applicationContext.assets.open(ASSET_PATH)
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }
                    parse(text)
                }.getOrDefault(EMPTY)
                cached = loaded
                loaded
            }
        }

        internal fun matchesAnyRule(item: KongyingItem, rules: List<BroadFilterRule>): Boolean {
            for (rule in rules) {
                if (matchesRule(item, rule)) return true
            }
            return false
        }

        internal fun matchesRule(item: KongyingItem, rule: BroadFilterRule): Boolean {
            if (rule.includeTypeIds.isNotEmpty() && item.typeIdList.none { it in rule.includeTypeIds }) {
                return false
            }
            if (rule.excludeTypeIds.isNotEmpty() && item.typeIdList.any { it in rule.excludeTypeIds }) {
                return false
            }
            val name = item.name.trim()
            if (rule.excludeExactZh.isNotEmpty() && name in rule.excludeExactZh) {
                return false
            }
            if (rule.excludeContainsZh.isNotEmpty() && rule.excludeContainsZh.any { it in name }) {
                return false
            }

            val hasPositiveSelector = rule.explicitItemIds.isNotEmpty() ||
                rule.iconIds.isNotEmpty() ||
                rule.exactZh.isNotEmpty() ||
                rule.containsZh.isNotEmpty()

            if (!hasPositiveSelector) {
                return rule.includeTypeIds.isNotEmpty()
            }

            if (rule.explicitItemIds.isNotEmpty() && item.id in rule.explicitItemIds) return true
            if (rule.iconIds.isNotEmpty() && item.iconId in rule.iconIds) return true
            if (rule.exactZh.isNotEmpty() && name in rule.exactZh) return true
            if (rule.containsZh.isNotEmpty() && rule.containsZh.any { it in name }) return true
            return false
        }
    }
}
