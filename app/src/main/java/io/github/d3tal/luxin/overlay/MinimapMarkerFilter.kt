package io.github.d3tal.luxin.overlay

import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.LocalMarkerRecord
import io.github.d3tal.luxin.tracker.LiveTrackingState
import kotlin.math.hypot

enum class MinimapLayerMatch {
    /** Marker explicitly belongs to the confirmed current floor (surface or matching region_level). */
    EXACT,
    /** Legacy Kongying area marker flagged underground without a specific region_level. */
    GENERIC_UNDERGROUND
}

/**
 * A marker projected into minimap display coordinates relative to the calibrated ring center.
 */
data class ProjectedMinimapMarker(
    val record: LocalMarkerRecord,
    val offsetX: Float,
    val offsetY: Float,
    val distanceRatio: Float,
    val alpha: Float,
    val layerMatch: MinimapLayerMatch,
    val isCollected: Boolean = false
)

/**
 * Pure filtering and circular projection for minimap markers.
 *
 * Enforces all Luxin safety invariants:
 * - Fail-closed: returns empty unless minimap position AND floor are confirmed.
 * - Space isolation: queries only the space returned by the tracker via [KongyingMarkerStore.markersInRect].
 * - Rim behavior: keeps only markers inside the ring radius, with smooth alpha fade toward the rim.
 */
object MinimapMarkerFilter {

    /** Normalized radius where rim fade begins (0 = center, 1 = ring edge). */
    const val FADE_START_RATIO = 0.78f

    /** Alpha multiplier for legacy underground markers without a specific floor id. */
    const val GENERIC_UNDERGROUND_ALPHA = 0.55f

    /** Alpha multiplier for collected markers when "show collected dimmed" is enabled. */
    const val COLLECTED_DIM_ALPHA = 0.38f

    /** Default cap to keep dense areas legible and rendering fast. */
    const val DEFAULT_MAX_MARKERS = 80

    fun isSurfaceLayerId(layerId: String): Boolean =
        layerId == "surface" || layerId.startsWith("surface_")

    /** Smoothstep rim falloff: 1 inside [FADE_START_RATIO], smoothly fading to 0 at 1.0. */
    fun edgeFadeAlpha(distanceRatio: Float): Float {
        if (!distanceRatio.isFinite() || distanceRatio >= 1f) return 0f
        if (distanceRatio <= FADE_START_RATIO) return 1f
        val t = ((1f - distanceRatio) / (1f - FADE_START_RATIO)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    fun matchLayer(record: LocalMarkerRecord, activeLayerId: String): MinimapLayerMatch? {
        return if (isSurfaceLayerId(activeLayerId)) {
            if (record.levels.isEmpty() && !record.isUnderground) MinimapLayerMatch.EXACT else null
        } else {
            when {
                record.levels.contains(activeLayerId) -> MinimapLayerMatch.EXACT
                record.isUnderground && record.levels.isEmpty() -> MinimapLayerMatch.GENERIC_UNDERGROUND
                else -> null
            }
        }
    }

    fun filterAndProject(
        state: LiveTrackingState,
        calibration: RingCalibration,
        displayShortSide: Int,
        allowedItemIds: Set<Long>? = null,
        collectedMarkerIds: Set<Long> = emptySet(),
        hiddenMarkerIds: Set<Long> = emptySet(),
        showCollectedDimmed: Boolean = false,
        maxMarkers: Int = DEFAULT_MAX_MARKERS,
        queryRect: (space: String, minX: Double, minY: Double, maxX: Double, maxY: Double) -> List<LocalMarkerRecord> =
            KongyingMarkerStore::markersInRect
    ): List<ProjectedMinimapMarker> {
        if (!OverlayStateMachine.isMinimapLayerConfirmed(state)) return emptyList()
        if (state.frameHeight <= 0 || displayShortSide <= 0 || maxMarkers <= 0) return emptyList()

        val pos = state.position ?: return emptyList()
        val activeLayer = state.layer ?: return emptyList()
        val displayScale = pos.scale * (displayShortSide.toDouble() / state.frameHeight.toDouble())
        if (!displayScale.isFinite() || displayScale <= 1e-4) return emptyList()

        val radiusPx = calibration.r.toDouble()
        val worldRadius = radiusPx / displayScale
        if (!worldRadius.isFinite() || worldRadius <= 0.0) return emptyList()

        val candidates = queryRect(
            pos.space,
            pos.x - worldRadius,
            pos.y - worldRadius,
            pos.x + worldRadius,
            pos.y + worldRadius
        )
        if (candidates.isEmpty()) return emptyList()

        val projected = ArrayList<ProjectedMinimapMarker>(minOf(candidates.size, maxMarkers))
        for (record in candidates) {
            if (record.id in hiddenMarkerIds) continue
            val collected = record.id in collectedMarkerIds
            if (collected && !showCollectedDimmed) continue
            if (allowedItemIds != null && !record.hasAnyItemId(allowedItemIds)) continue
            if (!record.x.isFinite() || !record.y.isFinite()) continue
            val layerMatch = matchLayer(record, activeLayer) ?: continue

            val offsetX = ((record.x - pos.x) * displayScale).toFloat()
            val offsetY = ((record.y - pos.y) * displayScale).toFloat()
            if (!offsetX.isFinite() || !offsetY.isFinite()) continue

            val dist = hypot(offsetX.toDouble(), offsetY.toDouble()).toFloat()
            if (!dist.isFinite() || dist >= calibration.r) continue

            val distanceRatio = (dist / calibration.r).coerceIn(0f, 1f)
            val baseAlpha = edgeFadeAlpha(distanceRatio)
            var finalAlpha = if (layerMatch == MinimapLayerMatch.GENERIC_UNDERGROUND) {
                baseAlpha * GENERIC_UNDERGROUND_ALPHA
            } else {
                baseAlpha
            }
            if (collected) {
                finalAlpha *= COLLECTED_DIM_ALPHA
            }
            if (finalAlpha <= 0.02f) continue

            projected.add(
                ProjectedMinimapMarker(
                    record = record,
                    offsetX = offsetX,
                    offsetY = offsetY,
                    distanceRatio = distanceRatio,
                    alpha = finalAlpha,
                    layerMatch = layerMatch,
                    isCollected = collected
                )
            )
        }

        if (projected.size <= 1) return projected
        projected.sortBy { it.distanceRatio }
        return if (projected.size > maxMarkers) projected.subList(0, maxMarkers).toList() else projected
    }
}
