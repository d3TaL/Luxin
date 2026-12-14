package io.github.d3tal.luxin.overlay

import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.LocalMarkerRecord
import io.github.d3tal.luxin.tracker.LiveTrackingState
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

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
 * Directional rim pointer for an uncollected marker near or outside the minimap circle edge.
 */
data class MinimapDirectionIndicator(
    val record: LocalMarkerRecord,
    val angleRad: Float,
    val distanceRatio: Float,
    val alpha: Float,
    val layerMatch: MinimapLayerMatch,
    val isPrimaryTarget: Boolean
)

/**
 * Active nearby uncollected marker offered to the user via the quick-collect button.
 */
data class QuickCollectTarget(
    val record: LocalMarkerRecord,
    val distanceRatio: Float,
    val layerMatch: MinimapLayerMatch
)

/**
 * Combined minimap projection output: markers inside the circle, rim directional arrows,
 * and an optional nearby quick-collect target with hysteresis.
 */
data class MinimapOverlayProjection(
    val insideMarkers: List<ProjectedMinimapMarker> = emptyList(),
    val directionIndicators: List<MinimapDirectionIndicator> = emptyList(),
    val quickCollectTarget: QuickCollectTarget? = null,
    val nearbyQuickCollectCandidates: List<QuickCollectTarget> = emptyList()
)

/**
 * Pure filtering and circular projection for minimap markers, rim direction indicators,
 * and nearby quick-collect targeting.
 *
 * Enforces all Luxin safety invariants:
 * - Fail-closed: returns empty unless minimap position AND floor are confirmed.
 * - Space isolation: queries only the space returned by the tracker via [KongyingMarkerStore.markersInRect].
 * - Rim behavior: keeps interior markers inside the ring radius, with smooth alpha fade toward the rim.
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

    /** Minimum normalized radius before drawing a rim arrow so fading rim markers stay seamless. */
    const val INDICATOR_MIN_RATIO = 0.88f

    /** Maximum normalized radius (in multiples of minimap ring radius) for rim direction arrows. */
    const val INDICATOR_MAX_RADIUS_MULT = 5.0f

    /** Upper cap in Kongying world units for direction queries to keep spatial lookups tiny. */
    const val MAX_INDICATOR_WORLD_RADIUS = 1500.0

    /** Maximum number of simultaneous direction chevrons drawn around the minimap rim. */
    const val DEFAULT_MAX_INDICATORS = 3

    /** Normalized radius within which a marker triggers the quick-collect button. */
    const val QUICK_COLLECT_ENTER_RATIO = 0.28f

    /** Hysteresis exit radius for an explicitly selected neighbor or boundary jitter. */
    const val QUICK_COLLECT_EXIT_RATIO = 0.34f

    /**
     * Tiny tie-breaker advantage (in normalized ring radius) so genuinely equidistant markers do not
     * flicker frame-to-frame, while walking closer to a neighbor switches immediately.
     */
    const val QUICK_COLLECT_SWITCH_ADVANTAGE = 0.015f

    /** Maximum number of neighboring markers offered in the quick-collect switcher strip. */
    const val MAX_NEARBY_QUICK_COLLECT = 5

    /**
     * Exit radius while the hint preview is open: the target stays pinned anywhere inside the
     * minimap ring so the player can walk around the spot while looking at the screenshot.
     */
    const val QUICK_COLLECT_PINNED_EXIT_RATIO = 1.0f

    fun isSurfaceLayerId(layerId: String): Boolean =
        layerId == "surface" || layerId.startsWith("surface_")

    /** Smoothstep rim falloff: 1 inside [FADE_START_RATIO], smoothly fading to 0 at 1.0. */
    fun edgeFadeAlpha(distanceRatio: Float): Float {
        if (!distanceRatio.isFinite() || distanceRatio >= 1f) return 0f
        if (distanceRatio <= FADE_START_RATIO) return 1f
        val t = ((1f - distanceRatio) / (1f - FADE_START_RATIO)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /** Distance-based opacity for rim direction indicators (`~0.95` near rim to `~0.50` at max range). */
    fun indicatorAlpha(distanceRatio: Float, layerMatch: MinimapLayerMatch): Float {
        if (!distanceRatio.isFinite() || distanceRatio > INDICATOR_MAX_RADIUS_MULT) return 0f
        val t = ((distanceRatio - 1f) / (INDICATOR_MAX_RADIUS_MULT - 1f)).coerceIn(0f, 1f)
        val base = 0.95f - 0.45f * t
        return if (layerMatch == MinimapLayerMatch.GENERIC_UNDERGROUND) {
            base * GENERIC_UNDERGROUND_ALPHA
        } else {
            base
        }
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
    ): List<ProjectedMinimapMarker> = projectOverlay(
        state = state,
        calibration = calibration,
        displayShortSide = displayShortSide,
        allowedItemIds = allowedItemIds,
        collectedMarkerIds = collectedMarkerIds,
        hiddenMarkerIds = hiddenMarkerIds,
        showCollectedDimmed = showCollectedDimmed,
        includeDirections = false,
        includeQuickCollect = false,
        maxMarkers = maxMarkers,
        queryRect = queryRect
    ).insideMarkers

    fun projectOverlay(
        state: LiveTrackingState,
        calibration: RingCalibration,
        displayShortSide: Int,
        allowedItemIds: Set<Long>? = null,
        collectedMarkerIds: Set<Long> = emptySet(),
        hiddenMarkerIds: Set<Long> = emptySet(),
        showCollectedDimmed: Boolean = false,
        includeDirections: Boolean = true,
        includeQuickCollect: Boolean = true,
        skippedQuickCollectIds: Set<Long> = emptySet(),
        previousQuickCollectId: Long? = null,
        manualQuickCollectId: Long? = null,
        pinQuickCollectTarget: Boolean = false,
        maxMarkers: Int = DEFAULT_MAX_MARKERS,
        maxIndicators: Int = DEFAULT_MAX_INDICATORS,
        queryRect: (space: String, minX: Double, minY: Double, maxX: Double, maxY: Double) -> List<LocalMarkerRecord> =
            KongyingMarkerStore::markersInRect
    ): MinimapOverlayProjection {
        if (!OverlayStateMachine.isMinimapLayerConfirmed(state)) return MinimapOverlayProjection()
        if (state.frameHeight <= 0 || displayShortSide <= 0 || maxMarkers <= 0) return MinimapOverlayProjection()

        val pos = state.position ?: return MinimapOverlayProjection()
        val activeLayer = state.layer ?: return MinimapOverlayProjection()
        val displayScale = pos.scale * (displayShortSide.toDouble() / state.frameHeight.toDouble())
        if (!displayScale.isFinite() || displayScale <= 1e-4) return MinimapOverlayProjection()

        val radiusPx = calibration.r.toDouble()
        val worldRadius = radiusPx / displayScale
        if (!worldRadius.isFinite() || worldRadius <= 0.0) return MinimapOverlayProjection()

        val queryRadius = if (includeDirections && maxIndicators > 0) {
            minOf(worldRadius * INDICATOR_MAX_RADIUS_MULT, MAX_INDICATOR_WORLD_RADIUS)
        } else {
            worldRadius
        }

        val candidates = queryRect(
            pos.space,
            pos.x - queryRadius,
            pos.y - queryRadius,
            pos.x + queryRadius,
            pos.y + queryRadius
        )
        if (candidates.isEmpty()) return MinimapOverlayProjection()

        val inside = ArrayList<ProjectedMinimapMarker>(minOf(candidates.size, maxMarkers))
        val directionCandidates = if (includeDirections && maxIndicators > 0) {
            ArrayList<MinimapDirectionIndicator>()
        } else null
        val proximityCandidates = if (includeQuickCollect) {
            ArrayList<QuickCollectTarget>(4)
        } else null
        val quickExitRatio = if (pinQuickCollectTarget && previousQuickCollectId != null) {
            QUICK_COLLECT_PINNED_EXIT_RATIO
        } else {
            QUICK_COLLECT_EXIT_RATIO
        }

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
            if (!dist.isFinite()) continue
            val distanceRatio = (dist / calibration.r).coerceAtLeast(0f)

            if (dist < calibration.r) {
                val baseAlpha = edgeFadeAlpha(distanceRatio)
                var finalAlpha = if (layerMatch == MinimapLayerMatch.GENERIC_UNDERGROUND) {
                    baseAlpha * GENERIC_UNDERGROUND_ALPHA
                } else {
                    baseAlpha
                }
                if (collected) {
                    finalAlpha *= COLLECTED_DIM_ALPHA
                }
                if (finalAlpha > 0.02f) {
                    inside.add(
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

                if (proximityCandidates != null &&
                    !collected &&
                    record.id !in skippedQuickCollectIds &&
                    distanceRatio <= quickExitRatio
                ) {
                    proximityCandidates.add(
                        QuickCollectTarget(
                            record = record,
                            distanceRatio = distanceRatio,
                            layerMatch = layerMatch
                        )
                    )
                }
            }

            if (directionCandidates != null &&
                !collected &&
                distanceRatio >= INDICATOR_MIN_RATIO &&
                distanceRatio <= INDICATOR_MAX_RADIUS_MULT
            ) {
                val alpha = indicatorAlpha(distanceRatio, layerMatch)
                if (alpha > 0.05f) {
                    directionCandidates.add(
                        MinimapDirectionIndicator(
                            record = record,
                            angleRad = atan2(offsetY, offsetX),
                            distanceRatio = distanceRatio,
                            alpha = alpha,
                            layerMatch = layerMatch,
                            isPrimaryTarget = false
                        )
                    )
                }
            }
        }

        if (inside.size > 1) {
            inside.sortBy { it.distanceRatio }
        }
        val cappedInside = if (inside.size > maxMarkers) inside.subList(0, maxMarkers).toList() else inside

        val cappedDirections = if (directionCandidates != null && directionCandidates.isNotEmpty()) {
            directionCandidates.sortWith(
                compareBy<MinimapDirectionIndicator> { it.layerMatch != MinimapLayerMatch.EXACT }
                    .thenBy { it.distanceRatio }
            )
            val limit = minOf(directionCandidates.size, maxIndicators)
            val selected = ArrayList<MinimapDirectionIndicator>(limit)
            for (i in 0 until limit) {
                val item = directionCandidates[i]
                selected.add(item.copy(isPrimaryTarget = (i == 0)))
            }
            selected
        } else {
            emptyList()
        }

        val quickTarget = if (proximityCandidates != null) {
            selectQuickCollectTarget(
                candidates = proximityCandidates,
                previousTargetId = previousQuickCollectId,
                manualSelectedId = manualQuickCollectId,
                exitRatio = quickExitRatio,
                allowSteal = !pinQuickCollectTarget
            )
        } else null

        val nearbyCandidates = if (proximityCandidates != null && proximityCandidates.isNotEmpty()) {
            val sorted = proximityCandidates
                .filter { it.distanceRatio <= QUICK_COLLECT_ENTER_RATIO || it.record.id == quickTarget?.record?.id }
                .sortedWith(
                    compareBy<QuickCollectTarget> { it.layerMatch != MinimapLayerMatch.EXACT }
                        .thenBy { it.distanceRatio }
                )
            val capped = if (sorted.size > MAX_NEARBY_QUICK_COLLECT) {
                sorted.subList(0, MAX_NEARBY_QUICK_COLLECT).toMutableList()
            } else {
                sorted.toMutableList()
            }
            if (quickTarget != null && capped.none { it.record.id == quickTarget.record.id }) {
                if (capped.size >= MAX_NEARBY_QUICK_COLLECT) capped[capped.lastIndex] = quickTarget
                else capped.add(quickTarget)
            }
            capped
        } else {
            emptyList()
        }

        return MinimapOverlayProjection(
            insideMarkers = cappedInside,
            directionIndicators = cappedDirections,
            quickCollectTarget = quickTarget,
            nearbyQuickCollectCandidates = nearbyCandidates
        )
    }

    /**
     * Picks the active nearby quick-collect marker:
     * - If [pinQuickCollectTarget] is active (`allowSteal = false`), keeps [previousTargetId] up to [exitRatio].
     * - If the user explicitly tapped a neighbor ([manualSelectedId]), keeps that neighbor while within [exitRatio].
     * - Otherwise always tracks the closest eligible marker within [QUICK_COLLECT_ENTER_RATIO] (preferring
     *   [MinimapLayerMatch.EXACT] floor), using only a tiny tie-breaker ([QUICK_COLLECT_SWITCH_ADVANTAGE])
     *   so movement naturally switches to the nearest marker without sticking to an older one.
     */
    fun selectQuickCollectTarget(
        candidates: List<QuickCollectTarget>,
        previousTargetId: Long?,
        manualSelectedId: Long? = null,
        exitRatio: Float = QUICK_COLLECT_EXIT_RATIO,
        allowSteal: Boolean = true
    ): QuickCollectTarget? {
        if (candidates.isEmpty()) return null

        val bestNew = candidates.minWithOrNull(
            compareBy<QuickCollectTarget> { it.layerMatch != MinimapLayerMatch.EXACT }
                .thenBy { it.distanceRatio }
        )

        // 1. Pinned hint preview keeps current target until it leaves the minimap ring.
        if (!allowSteal && previousTargetId != null) {
            candidates.firstOrNull { it.record.id == previousTargetId && it.distanceRatio <= exitRatio }
                ?.let { return it }
        }

        // 2. Explicit neighbor tap keeps that marker while it remains in proximity.
        if (manualSelectedId != null) {
            candidates.firstOrNull { it.record.id == manualSelectedId && it.distanceRatio <= exitRatio }
                ?.let { return it }
        }

        // 3. Default dynamic nearest tracking: always follow the closest marker in enter radius.
        val current = previousTargetId?.let { prevId ->
            candidates.firstOrNull { it.record.id == prevId && it.distanceRatio <= QUICK_COLLECT_ENTER_RATIO }
        }
        if (current != null && bestNew != null && bestNew.record.id != current.record.id) {
            val bestInEnter = bestNew.distanceRatio <= QUICK_COLLECT_ENTER_RATIO
            val upgradesFloor = current.layerMatch != MinimapLayerMatch.EXACT &&
                bestNew.layerMatch == MinimapLayerMatch.EXACT
            val closerSameTier = bestNew.layerMatch == current.layerMatch &&
                bestNew.distanceRatio + QUICK_COLLECT_SWITCH_ADVANTAGE < current.distanceRatio
            if (bestInEnter && (upgradesFloor || closerSameTier)) {
                return bestNew
            }
            return current
        }

        return bestNew?.takeIf { it.distanceRatio <= QUICK_COLLECT_ENTER_RATIO }
    }
}

data class QuickCollectWindowPlacement(
    val x: Int,
    val y: Int,
    val expandToLeft: Boolean
)

/**
 * Pure screen-coordinate helper for placing the floating quick-collect pill next to the minimap
 * ring without overlapping the minimap or clipping past display edges.
 */
object QuickCollectWindowPositioner {

    fun computePlacementPx(
        calibration: RingCalibration,
        screenWidth: Int,
        screenHeight: Int,
        windowWidthPx: Int,
        windowHeightPx: Int,
        gapPx: Int,
        marginPx: Int
    ): QuickCollectWindowPlacement {
        val safeW = screenWidth.coerceAtLeast(windowWidthPx + marginPx * 2)
        val safeH = screenHeight.coerceAtLeast(windowHeightPx + marginPx * 2)
        val rightCandidate = (calibration.cx + calibration.r + gapPx).roundToInt()
        val (x, expandToLeft) = if (rightCandidate + windowWidthPx <= safeW - marginPx) {
            rightCandidate to false
        } else {
            val leftCandidate = (calibration.cx - calibration.r - gapPx - windowWidthPx).roundToInt()
            if (leftCandidate >= marginPx) {
                leftCandidate to true
            } else {
                rightCandidate.coerceIn(marginPx, safeW - windowWidthPx - marginPx) to false
            }
        }
        val preferredY = (calibration.cy + calibration.r * 0.10f).roundToInt()
        val y = preferredY.coerceIn(marginPx, safeH - windowHeightPx - marginPx)
        return QuickCollectWindowPlacement(x = x, y = y, expandToLeft = expandToLeft)
    }

    fun computePositionPx(
        calibration: RingCalibration,
        screenWidth: Int,
        screenHeight: Int,
        pillWidthPx: Int,
        pillHeightPx: Int,
        gapPx: Int,
        marginPx: Int
    ): Pair<Int, Int> {
        val placement = computePlacementPx(
            calibration = calibration,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            windowWidthPx = pillWidthPx,
            windowHeightPx = pillHeightPx,
            gapPx = gapPx,
            marginPx = marginPx
        )
        return placement.x to placement.y
    }
}
