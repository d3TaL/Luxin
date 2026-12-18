package io.github.d3tal.luxin.ui.map

import io.github.d3tal.luxin.data.LocalMarkerRecord
import io.github.d3tal.luxin.data.db.ProgressOrigins

/**
 * Collection-state filter for the interactive map (Stage 6A.2):
 * **Несобранные / Все / Собранные / Из импорта**.
 */
enum class CollectedFilter(val label: String) {
    UNCOLLECTED("Несобранные"),
    ALL("Все"),
    COLLECTED("Собранные"),
    IMPORTED("Из импорта")
}

sealed interface MapLayerMode {
    data object Surface : MapLayerMode
    data object All : MapLayerMode
    data class Level(val levelId: String) : MapLayerMode
}

data class MapMarkerItem(
    val record: LocalMarkerRecord,
    val isCollected: Boolean,
    val origin: String?,
    val isImported: Boolean,
    val isOnSelectedLayer: Boolean
)

data class MapFilterResult(
    val markers: List<MapMarkerItem>,
    val totalMatching: Int,
    val wasTruncated: Boolean
)

/**
 * Pure-Kotlin viewport marker filter for the in-app MapCompose screen.
 */
object MapMarkerFilter {

    /** Cap rendered Compose markers simultaneously so zoomed-out unfiltered maps stay smooth. */
    const val DEFAULT_MAX_MARKERS = 600

    private data class Candidate(
        val item: MapMarkerItem,
        val distSq: Double
    )

    fun filter(
        candidates: List<LocalMarkerRecord>,
        centerX: Double,
        centerY: Double,
        allowedItemIds: Set<Long>?,
        collectedIds: Set<Long>,
        hiddenIds: Set<Long>,
        markerOrigins: Map<Long, String>,
        collectedFilter: CollectedFilter,
        layerMode: MapLayerMode,
        selectedMarkerId: Long? = null,
        maxMarkers: Int = DEFAULT_MAX_MARKERS
    ): MapFilterResult {
        if (candidates.isEmpty()) {
            return MapFilterResult(emptyList(), 0, false)
        }

        val matched = ArrayList<Candidate>(candidates.size.coerceAtMost(maxMarkers * 2))
        var totalMatching = 0

        for (m in candidates) {
            if (m.id in hiddenIds) continue
            if (allowedItemIds != null && !m.hasAnyItemId(allowedItemIds)) continue

            val isCollected = m.id in collectedIds
            val origin = if (isCollected) markerOrigins[m.id] ?: ProgressOrigins.MANUAL else null
            val isImported = origin != null && ProgressOrigins.isImport(origin)

            val keepByState = when (collectedFilter) {
                CollectedFilter.UNCOLLECTED -> !isCollected
                CollectedFilter.ALL -> true
                CollectedFilter.COLLECTED -> isCollected
                CollectedFilter.IMPORTED -> isCollected && isImported
            }
            if (!keepByState && m.id != selectedMarkerId) continue

            val onLayer = when (layerMode) {
                MapLayerMode.All -> true
                MapLayerMode.Surface -> !m.isUnderground && m.levels.isEmpty()
                is MapLayerMode.Level -> {
                    when {
                        m.levels.isNotEmpty() -> layerMode.levelId in m.levels
                        // Legacy underground markers without specific level: shown dimmed on any level.
                        m.isUnderground -> false
                        else -> false
                    }
                }
            }

            totalMatching++
            val dx = m.x - centerX
            val dy = m.y - centerY
            matched.add(
                Candidate(
                    item = MapMarkerItem(
                        record = m,
                        isCollected = isCollected,
                        origin = origin,
                        isImported = isImported,
                        isOnSelectedLayer = onLayer
                    ),
                    distSq = dx * dx + dy * dy
                )
            )
        }

        if (matched.size <= maxMarkers) {
            return MapFilterResult(
                markers = matched.map { it.item },
                totalMatching = totalMatching,
                wasTruncated = false
            )
        }

        // Prioritize: selected marker > active layer > uncollected > closest to viewport center.
        matched.sortWith(
            compareByDescending<Candidate> { it.item.record.id == selectedMarkerId }
                .thenByDescending { it.item.isOnSelectedLayer }
                .thenBy { it.item.isCollected }
                .thenBy { it.distSq }
        )

        val limited = ArrayList<MapMarkerItem>(maxMarkers)
        for (i in 0 until maxMarkers) {
            limited.add(matched[i].item)
        }
        return MapFilterResult(
            markers = limited,
            totalMatching = totalMatching,
            wasTruncated = true
        )
    }
}
