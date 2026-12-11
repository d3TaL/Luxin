package io.github.d3tal.luxin.overlay

import io.github.d3tal.luxin.tracker.BigMapGeometry
import io.github.d3tal.luxin.tracker.BigMapMarkerWithLayer
import kotlin.math.hypot

/** Result of a user tap hit-test on the big-map selection overlay. */
data class PickedBigMapMarker(
    val marker: BigMapMarkerWithLayer,
    val screenX: Float,
    val screenY: Float,
    val distancePx: Float
)

/** Computed top-left screen coordinates (in px) for a [MarkerCardPlacement.NEAR_MARKER] popup. */
data class PopupOffsetPx(
    val x: Float,
    val y: Float,
    val placedAbove: Boolean
)

/**
 * Pure Kotlin hit-tester mapping a screen tap `(tapX, tapY)` to the closest visible big-map pin.
 */
object BigMapMarkerPicker {

    /**
     * Picks the nearest visible big-map marker within [maxRadiusPx] of `(tapX, tapY)`.
     *
     * Measures distance to the visual center of the teardrop pin `(dx, dy - pinHeightPx * 0.45f)`
     * and applies a slight preference ([selectedFloorBiasPx]) for markers on the active floor
     * when pins from different floors overlap.
     */
    fun pickNearest(
        tapX: Float,
        tapY: Float,
        markers: List<BigMapMarkerWithLayer>,
        geometry: BigMapGeometry?,
        displayWidth: Int,
        displayHeight: Int,
        maxRadiusPx: Float,
        pinHeightPx: Float = 0f,
        selectedFloorBiasPx: Float = 12f
    ): PickedBigMapMarker? {
        if (geometry == null || markers.isEmpty() || maxRadiusPx <= 0f) return null
        if (!tapX.isFinite() || !tapY.isFinite()) return null
        if (!geometry.fitsDisplay(displayWidth, displayHeight)) return null

        val clipRight = geometry.clipRightDisplayPx(displayWidth, displayHeight) ?: displayWidth.toFloat()
        val pinCenterLift = pinHeightPx * 0.45f

        var best: PickedBigMapMarker? = null
        var bestScore = Float.POSITIVE_INFINITY

        for (m in markers) {
            val (dx, dy) = try {
                geometry.toDisplay(m.record.x, m.record.y, displayWidth, displayHeight)
            } catch (_: IllegalArgumentException) {
                continue
            }
            if (!dx.isFinite() || !dy.isFinite()) continue
            val sx = dx.toFloat()
            val sy = dy.toFloat()
            if (sx < 0f || sx > clipRight || sy < 0f || sy > displayHeight.toFloat()) continue

            val visualCenterY = sy - pinCenterLift
            val dist = hypot((tapX - sx).toDouble(), (tapY - visualCenterY).toDouble()).toFloat()
            if (!dist.isFinite() || dist > maxRadiusPx) continue

            val score = if (m.isSelectedLayer) dist else dist + selectedFloorBiasPx
            if (score < bestScore) {
                bestScore = score
                best = PickedBigMapMarker(
                    marker = m,
                    screenX = sx,
                    screenY = sy,
                    distancePx = dist
                )
            }
        }
        return best
    }
}

/**
 * Pure Kotlin layout calculator for [MarkerCardPlacement.NEAR_MARKER] popups.
 * Keeps the card inside screen bounds and avoids Genshin's right-side floor selector column.
 */
object MarkerCardPositioner {

    fun computePopupOffset(
        anchorX: Float,
        anchorY: Float,
        cardWidthPx: Float,
        cardHeightPx: Float,
        screenWidthPx: Float,
        screenHeightPx: Float,
        marginPx: Float,
        pinOffsetPx: Float,
        topSafeInsetPx: Float = marginPx,
        rightSafeInsetPx: Float = 0f
    ): PopupOffsetPx {
        val safeLeft = marginPx
        val safeTop = maxOf(marginPx, topSafeInsetPx)
        val safeBottom = (screenHeightPx - marginPx).coerceAtLeast(safeTop + cardHeightPx)
        val preferredRight = (screenWidthPx - rightSafeInsetPx - marginPx)
            .coerceAtLeast(safeLeft + cardWidthPx)
        val maxX = (preferredRight - cardWidthPx).coerceAtLeast(safeLeft)
        val maxY = (safeBottom - cardHeightPx).coerceAtLeast(safeTop)

        // Prefer above the marker; flip below if there isn't enough room above.
        val aboveY = anchorY - pinOffsetPx - cardHeightPx
        val placedAbove = aboveY >= safeTop
        val y = if (placedAbove) {
            aboveY.coerceIn(safeTop, maxY)
        } else {
            (anchorY + marginPx).coerceIn(safeTop, maxY)
        }

        // Prefer horizontally centered on the marker, shifted away from edges & floor column.
        val centeredX = anchorX - cardWidthPx * 0.5f
        val x = centeredX.coerceIn(safeLeft, maxX)

        return PopupOffsetPx(x = x, y = y, placedAbove = placedAbove)
    }
}
