package io.github.d3tal.luxin.data.filters

import io.github.d3tal.luxin.data.KongyingItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Resolved runtime index mapping broad filter keys <-> Kongying item IDs for the currently
 * loaded Kongying catalog.
 */
class BroadFilterIndex(
    val catalog: BroadFilterCatalog,
    val itemIdsByFilterKey: Map<String, Set<Long>>,
    val filterKeysByItemId: Map<Long, List<String>>
) {
    val isReady: Boolean
        get() = itemIdsByFilterKey.isNotEmpty()

    fun itemIdsFor(filterKey: String): Set<Long> = itemIdsByFilterKey[filterKey].orEmpty()

    fun resolveItemIds(filterKeys: Collection<String>): Set<Long> {
        if (filterKeys.isEmpty()) return emptySet()
        val union = HashSet<Long>()
        for (key in filterKeys) {
            itemIdsByFilterKey[key]?.let { union.addAll(it) }
        }
        return union
    }

    fun filterKeysForItem(itemId: Long): List<String> = filterKeysByItemId[itemId].orEmpty()

    /**
     * Checks whether [filterKey] is effectively enabled: directly present in [enabledKeys],
     * covered by an enabled parent broad filter, or (for a parent) all its children are enabled.
     */
    fun isFilterEffectiveEnabled(filterKey: String, enabledKeys: Set<String>): Boolean {
        if (filterKey in enabledKeys) return true
        if (catalog.filters.any { it.key in enabledKeys && filterKey in it.children }) return true
        val def = catalog.filtersByKey[filterKey] ?: return false
        if (def.children.isEmpty()) return false
        return def.children.all { it in enabledKeys }
    }

    /**
     * Toggles [filterKey] cleanly within [currentEnabled]:
     * - Turning ON a parent broad filter selects it and removes redundant individual children.
     * - Turning OFF a parent removes both the parent and any of its children.
     * - Turning OFF a child while its parent is enabled expands the parent into the remaining siblings.
     * - Turning ON the last remaining child collapses all children back into the parent key.
     */
    fun toggleFilterKey(currentEnabled: Set<String>, filterKey: String): Set<String> {
        val next = LinkedHashSet(currentEnabled)
        val def = catalog.filtersByKey[filterKey]
        if (def != null && def.children.isNotEmpty()) {
            val currentlyOn = isFilterEffectiveEnabled(filterKey, currentEnabled)
            if (currentlyOn) {
                next.remove(filterKey)
                next.removeAll(def.children.toSet())
            } else {
                next.removeAll(def.children.toSet())
                next.add(filterKey)
            }
            return next
        }

        // Leaf filter: check if covered by an enabled parent
        val parents = catalog.filters.filter { filterKey in it.children }
        val activeParent = parents.firstOrNull { it.key in next }
        if (activeParent != null) {
            // Uncheck this leaf by replacing the parent with all its other children
            next.remove(activeParent.key)
            for (sibling in activeParent.children) {
                if (sibling != filterKey) next.add(sibling)
            }
            return next
        }

        if (filterKey in next) {
            next.remove(filterKey)
        } else {
            next.add(filterKey)
            // Collapse into parent if all siblings are now enabled
            for (parent in parents) {
                if (parent.children.all { it in next }) {
                    next.removeAll(parent.children.toSet())
                    next.add(parent.key)
                }
            }
        }
        return next
    }

    companion object {
        val EMPTY = BroadFilterIndex(BroadFilterCatalog.EMPTY, emptyMap(), emptyMap())
    }
}

/**
 * Shared reactive holder of the resolved [BroadFilterIndex], rebuilt automatically whenever
 * [io.github.d3tal.luxin.data.KongyingCatalogStore] updates its item catalog.
 */
object BroadFilterStore {
    private val _index = MutableStateFlow(BroadFilterIndex.EMPTY)
    val index: StateFlow<BroadFilterIndex> = _index.asStateFlow()

    @Volatile
    private var loadedCatalog: BroadFilterCatalog = BroadFilterCatalog.EMPTY

    fun ensureCatalog(catalog: BroadFilterCatalog, currentItems: List<KongyingItem>) {
        if (catalog.filters.isEmpty()) return
        loadedCatalog = catalog
        if (currentItems.isNotEmpty()) {
            _index.value = catalog.bindToItems(currentItems)
        } else if (_index.value.catalog.filters.isEmpty()) {
            _index.value = BroadFilterIndex(catalog, emptyMap(), emptyMap())
        }
    }

    fun onItemsUpdated(items: List<KongyingItem>) {
        val cat = loadedCatalog
        if (cat.filters.isEmpty()) return
        _index.value = cat.bindToItems(items)
    }
}
