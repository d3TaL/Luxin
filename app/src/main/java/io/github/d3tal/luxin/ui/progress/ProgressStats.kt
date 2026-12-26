package io.github.d3tal.luxin.ui.progress

import io.github.d3tal.luxin.data.FilterPresetSummary
import io.github.d3tal.luxin.data.KongyingArea
import io.github.d3tal.luxin.data.KongyingItem
import io.github.d3tal.luxin.data.LocalMarkerRecord
import io.github.d3tal.luxin.data.LocalizedNameResolver
import io.github.d3tal.luxin.data.MapIconCatalog
import io.github.d3tal.luxin.data.MarkerPicturePlanner
import io.github.d3tal.luxin.data.RuLocalizationCatalog
import io.github.d3tal.luxin.data.db.ProgressOrigins
import io.github.d3tal.luxin.data.filters.BroadFilterIndex

data class CountPair(
    val collected: Int = 0,
    val total: Int = 0
)

data class ItemProgressRow(
    val itemId: Long,
    val name: String,
    val iconId: Long,
    val collected: Int,
    val total: Int
)

data class RegionProgressRow(
    val regionId: Long,
    val name: String,
    val collected: Int,
    val total: Int,
    val items: List<ItemProgressRow>
)

data class AppProgressSummary(
    val totalCollected: Int = 0,
    val totalMarkers: Int = 0,
    val importedCount: Int = 0,
    val importOriginBreakdown: List<Pair<String, Int>> = emptyList(),
    val presetCounts: Map<Long, CountPair> = emptyMap(),
    val broadFilterCounts: Map<String, CountPair> = emptyMap(),
    val itemCounts: Map<Long, CountPair> = emptyMap(),
    val regions: List<RegionProgressRow> = emptyList(),
    val isReady: Boolean = false
)

/**
 * Pure-Kotlin single-pass aggregator of marker progress across presets, broad marker
 * filters, items, and top-level regions. Intended to be called on `Dispatchers.Default`.
 * Hidden markers are excluded from totals.
 */
object ProgressStatsCalculator {

    private class MutableCount {
        var collected: Int = 0
        var total: Int = 0
        fun toPair() = CountPair(collected, total)
    }

    private class RegionItemGroup(
        var itemId: Long,
        val name: String,
        var iconId: Long
    ) {
        var collected: Int = 0
        var total: Int = 0
        var lastStamp: Int = 0
    }

    fun compute(
        markers: List<LocalMarkerRecord>,
        areas: List<KongyingArea>,
        items: List<KongyingItem>,
        presets: List<FilterPresetSummary>,
        collectedIds: Set<Long>,
        hiddenIds: Set<Long>,
        originCounts: Map<String, Int>,
        manualOverrides: Map<Pair<String, Long>, String>,
        ruCatalog: RuLocalizationCatalog,
        iconCatalog: MapIconCatalog,
        broadFilterIndex: BroadFilterIndex = BroadFilterIndex.EMPTY
    ): AppProgressSummary {
        val importBreakdown = originCounts.entries
            .filter { ProgressOrigins.isImport(it.key) && it.value > 0 }
            .sortedByDescending { it.value }
            .map { it.key to it.value }
        val importedTotal = importBreakdown.sumOf { it.second }

        if (markers.isEmpty()) {
            return AppProgressSummary(
                totalCollected = collectedIds.size,
                totalMarkers = 0,
                importedCount = importedTotal,
                importOriginBreakdown = importBreakdown,
                presetCounts = presets.associate { it.id to CountPair() },
                broadFilterCounts = emptyMap(),
                itemCounts = emptyMap(),
                regions = emptyList(),
                isReady = true
            )
        }

        val areaById = areas.associateBy { it.id }
        val itemById = items.associateBy { it.id }
        val topRegionCache = HashMap<Long, Long>(areas.size * 2 + 16)
        fun topRegionOf(areaId: Long): Long = topRegionCache.getOrPut(areaId) {
            MarkerPicturePlanner.resolveTopRegionId(areaId, areaById)
        }

        // Inverted index: itemId -> list of preset indices (including dynamic filterKeys on presets)
        val itemToPresetIndices = HashMap<Long, MutableList<Int>>()
        presets.forEachIndexed { idx, preset ->
            val effectiveIds = if (preset.filterKeys.isEmpty()) {
                preset.itemIds
            } else {
                HashSet<Long>(preset.itemIds.size + 16).apply {
                    addAll(preset.itemIds)
                    addAll(broadFilterIndex.resolveItemIds(preset.filterKeys))
                }
            }
            for (itemId in effectiveIds) {
                itemToPresetIndices.getOrPut(itemId) { ArrayList(2) }.add(idx)
            }
        }
        val presetCollected = IntArray(presets.size)
        val presetTotal = IntArray(presets.size)
        val presetStamp = IntArray(presets.size)

        // Inverted index: itemId -> list of broad filter indices for O(1) lookup without double-counting
        val broadDefs = broadFilterIndex.catalog.filters
        val filterIndexByKey = HashMap<String, Int>(broadDefs.size * 2)
        broadDefs.forEachIndexed { idx, def -> filterIndexByKey[def.key] = idx }
        val itemToBroadIndices = HashMap<Long, IntArray>(broadFilterIndex.filterKeysByItemId.size)
        for ((itemId, keys) in broadFilterIndex.filterKeysByItemId) {
            val arr = IntArray(keys.size)
            var len = 0
            for (k in keys) {
                val fIdx = filterIndexByKey[k]
                if (fIdx != null) arr[len++] = fIdx
            }
            if (len > 0) {
                itemToBroadIndices[itemId] = if (len == arr.size) arr else arr.copyOf(len)
            }
        }
        val broadCollected = IntArray(broadDefs.size)
        val broadTotal = IntArray(broadDefs.size)
        val broadStamp = IntArray(broadDefs.size)

        var currentStamp = 0

        val itemCounters = HashMap<Long, MutableCount>(items.size.coerceAtLeast(64))
        val regionCounters = HashMap<Long, MutableCount>(16)
        val regionItemGroups = HashMap<Long, HashMap<String, RegionItemGroup>>(16)
        val resolvedNameCache = HashMap<Long, String>(items.size.coerceAtLeast(64))
        val resolvedGroupKeyCache = HashMap<Long, String>(items.size.coerceAtLeast(64))

        fun resolvedNameOf(itemId: Long): String = resolvedNameCache.getOrPut(itemId) {
            val item = itemById[itemId]
            if (item != null) {
                LocalizedNameResolver.resolveItemName(item, manualOverrides, ruCatalog, iconCatalog)
            } else {
                "Предмет #$itemId"
            }
        }

        fun resolvedGroupKeyOf(itemId: Long): String = resolvedGroupKeyCache.getOrPut(itemId) {
            resolvedNameOf(itemId).trim().lowercase()
        }

        var totalVisible = 0
        var totalCollectedVisible = 0

        for (marker in markers) {
            if (marker.id in hiddenIds) continue
            val isCollected = marker.id in collectedIds
            totalVisible++
            if (isCollected) totalCollectedVisible++

            val topId = topRegionOf(marker.areaId)
            val rc = regionCounters.getOrPut(topId) { MutableCount() }
            rc.total++
            if (isCollected) rc.collected++

            val rGroups = regionItemGroups.getOrPut(topId) { HashMap(32) }

            // Primary item (+ deduplicated extra items)
            fun recordItem(itemId: Long, stamp: Int) {
                val ic = itemCounters.getOrPut(itemId) { MutableCount() }
                ic.total++
                if (isCollected) ic.collected++

                val groupKey = resolvedGroupKeyOf(itemId)
                val group = rGroups.getOrPut(groupKey) {
                    RegionItemGroup(
                        itemId = itemId,
                        name = resolvedNameOf(itemId),
                        iconId = itemById[itemId]?.iconId ?: 0L
                    )
                }
                if (group.iconId == 0L) {
                    val candidateIcon = itemById[itemId]?.iconId ?: 0L
                    if (candidateIcon != 0L) group.iconId = candidateIcon
                }
                if (itemId < group.itemId) {
                    group.itemId = itemId
                }
                if (group.lastStamp != stamp) {
                    group.lastStamp = stamp
                    group.total++
                    if (isCollected) group.collected++
                }

                val pList = itemToPresetIndices[itemId]
                if (pList != null) {
                    for (pIdx in pList) {
                        if (presetStamp[pIdx] != stamp) {
                            presetStamp[pIdx] = stamp
                            presetTotal[pIdx]++
                            if (isCollected) presetCollected[pIdx]++
                        }
                    }
                }

                val bArr = itemToBroadIndices[itemId]
                if (bArr != null) {
                    for (bIdx in bArr) {
                        if (broadStamp[bIdx] != stamp) {
                            broadStamp[bIdx] = stamp
                            broadTotal[bIdx]++
                            if (isCollected) broadCollected[bIdx]++
                        }
                    }
                }
            }

            currentStamp++
            val stamp = currentStamp
            val primaryId = marker.itemId
            if (primaryId > 0L) {
                recordItem(primaryId, stamp)
            }
            val extras = marker.extraItemIds
            if (extras.isNotEmpty()) {
                for (i in extras.indices) {
                    val eid = extras[i]
                    if (eid <= 0L || eid == primaryId) continue
                    var dup = false
                    for (j in 0 until i) {
                        if (extras[j] == eid) {
                            dup = true
                            break
                        }
                    }
                    if (!dup) recordItem(eid, stamp)
                }
            }
        }

        val presetCountsMap = LinkedHashMap<Long, CountPair>(presets.size)
        presets.forEachIndexed { idx, preset ->
            presetCountsMap[preset.id] = CountPair(presetCollected[idx], presetTotal[idx])
        }

        val broadCountsMap = LinkedHashMap<String, CountPair>(broadDefs.size)
        broadDefs.forEachIndexed { idx, def ->
            broadCountsMap[def.key] = CountPair(broadCollected[idx], broadTotal[idx])
        }

        val itemCountsMap = HashMap<Long, CountPair>(itemCounters.size)
        for ((id, c) in itemCounters) {
            itemCountsMap[id] = c.toPair()
        }

        val regionRows = regionCounters.entries.map { (regionId, rc) ->
            val area = areaById[regionId]
            val regionName = if (area != null) {
                LocalizedNameResolver.resolveAreaName(area, manualOverrides, ruCatalog)
            } else {
                "Область #$regionId"
            }
            val rItems = regionItemGroups[regionId].orEmpty().values.map { group ->
                ItemProgressRow(
                    itemId = group.itemId,
                    name = group.name,
                    iconId = group.iconId,
                    collected = group.collected,
                    total = group.total
                )
            }.sortedWith(compareByDescending<ItemProgressRow> { it.total }.thenBy { it.name.lowercase() })

            RegionProgressRow(
                regionId = regionId,
                name = regionName,
                collected = rc.collected,
                total = rc.total,
                items = rItems
            )
        }.sortedWith(compareByDescending<RegionProgressRow> { it.total }.thenBy { it.name.lowercase() })

        return AppProgressSummary(
            totalCollected = totalCollectedVisible,
            totalMarkers = totalVisible,
            importedCount = importedTotal,
            importOriginBreakdown = importBreakdown,
            presetCounts = presetCountsMap,
            broadFilterCounts = broadCountsMap,
            itemCounts = itemCountsMap,
            regions = regionRows,
            isReady = true
        )
    }
}
