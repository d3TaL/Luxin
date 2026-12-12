package io.github.d3tal.luxin.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Passive Canvas overlay anchored over the calibrated minimap circle.
 *
 * Renders:
 * 1. Projected Kongying markers inside the minimap circle in Genshin-styled circular badges
 *    with smooth alpha fade toward the rim (and a subtle gold halo on the active quick-collect target).
 * 2. Directional chevrons + mini icons along the minimap rim pointing toward the nearest off-minimap markers.
 * 3. Optional gold calibration ring while adjusting minimap alignment.
 * 4. Optional bright magenta ring for developer snapshot leak verification.
 */
class MinimapMarkerOverlay(context: Context) : View(context) {

    private var ringRadiusPx: Float = 176f
    private var markers: List<ProjectedMinimapMarker> = emptyList()
    private var directionIndicators: List<MinimapDirectionIndicator> = emptyList()
    private var highlightedMarkerId: Long? = null
    private var showCalibrationGuide: Boolean = false
    private var showLeakTestRing: Boolean = false
    private var iconResolver: ((Long) -> Bitmap?)? = null

    private fun dp(value: Float) = value * resources.displayMetrics.density

    private val clipPath = Path()
    private val indicatorClipPath = Path()
    private val chevronPath = Path()
    private val iconRect = RectF()
    private val diamondPath = Path()

    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(10, 10, 14)
        style = Paint.Style.FILL
    }
    private val backdropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(28, 27, 34)
        style = Paint.Style.FILL
    }
    private val exactRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(211, 188, 142) // Genshin gold #D3BC8E
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
    }
    private val genericRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(154, 168, 194)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
    }
    private val targetHaloFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(211, 188, 142)
        style = Paint.Style.FILL
    }
    private val targetHaloStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(211, 188, 142)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.75f)
    }
    private val chevronFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val chevronStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(20, 19, 25)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
        strokeJoin = Paint.Join.ROUND
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimmedColorFilter = ColorMatrixColorFilter(
        ColorMatrix().apply { setSaturation(0.35f) }
    )
    private val collectedBadgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(103, 214, 139) // #67D68B
        style = Paint.Style.FILL
    }
    private val collectedBadgeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(28, 27, 34)
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }

    // Calibration guide (Genshin gold)
    private val calFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(38, 211, 188, 142)
        style = Paint.Style.FILL
    }
    private val calStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 211, 188, 142)
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val calCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 236, 229, 216)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.25f)
    }

    // Legacy magenta leak-test ring (developer diagnostics only)
    private val leakFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(35, 255, 0, 255)
        style = Paint.Style.FILL
    }
    private val leakStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = OverlayService.TEST_MARKER_COLOR
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val leakCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 0)
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }

    /** Harmonious palette for marker center emblems until Kongying icon bitmaps are cached. */
    private val itemPalette = intArrayOf(
        Color.rgb(211, 188, 142), // gold
        Color.rgb(112, 214, 176), // anemo teal
        Color.rgb(122, 184, 245), // hydro blue
        Color.rgb(242, 179, 102), // geo amber
        Color.rgb(186, 146, 240), // electro violet
        Color.rgb(240, 128, 128), // pyro coral
        Color.rgb(154, 219, 118)  // dendro leaf
    )

    val hasVisibleContent: Boolean
        get() = markers.isNotEmpty() || directionIndicators.isNotEmpty() || showCalibrationGuide || showLeakTestRing

    fun setRingRadius(radiusPx: Float) {
        if (ringRadiusPx != radiusPx) {
            ringRadiusPx = radiusPx
            invalidate()
        }
    }

    fun setMarkers(
        newMarkers: List<ProjectedMinimapMarker>,
        newDirections: List<MinimapDirectionIndicator> = emptyList(),
        targetMarkerId: Long? = null
    ) {
        markers = newMarkers
        directionIndicators = newDirections
        highlightedMarkerId = targetMarkerId
        invalidate()
    }

    fun setGuides(calibrationGuide: Boolean, leakTestRing: Boolean) {
        if (showCalibrationGuide != calibrationGuide || showLeakTestRing != leakTestRing) {
            showCalibrationGuide = calibrationGuide
            showLeakTestRing = leakTestRing
            invalidate()
        }
    }

    fun setIconResolver(resolver: ((Long) -> Bitmap?)?) {
        iconResolver = resolver
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val r = ringRadiusPx

        if (markers.isNotEmpty()) {
            val saved = canvas.save()
            clipPath.reset()
            clipPath.addCircle(cx, cy, (r - dp(1f)).coerceAtLeast(1f), Path.Direction.CW)
            canvas.clipPath(clipPath)
            try {
                drawMarkers(canvas, cx, cy)
            } finally {
                canvas.restoreToCount(saved)
            }
        }

        if (directionIndicators.isNotEmpty()) {
            drawDirectionIndicators(canvas, cx, cy, r)
        }

        if (showCalibrationGuide) {
            canvas.drawCircle(cx, cy, r, calFillPaint)
            canvas.drawCircle(cx, cy, r, calStrokePaint)
            val arm = dp(12f)
            canvas.drawLine(cx - arm, cy, cx + arm, cy, calCrossPaint)
            canvas.drawLine(cx, cy - arm, cx, cy + arm, calCrossPaint)
        } else if (showLeakTestRing) {
            canvas.drawCircle(cx, cy, r, leakFillPaint)
            canvas.drawCircle(cx, cy, r, leakStrokePaint)
            canvas.drawLine(cx - 24f, cy, cx + 24f, cy, leakCrossPaint)
            canvas.drawLine(cx, cy - 24f, cx, cy + 24f, leakCrossPaint)
        }
    }

    private fun drawMarkers(canvas: Canvas, cx: Float, cy: Float) {
        val pinSize = dp(18f)
        val halfPin = pinSize * 0.5f
        val tipBottomOffset = pinSize * 0.06f
        val badgeRadius = dp(7.5f)
        val innerRadius = dp(3.5f)
        val shadowOffset = dp(1f)
        val resolver = iconResolver
        val highlightId = highlightedMarkerId

        for (item in markers) {
            val mx = cx + item.offsetX
            val my = cy + item.offsetY
            val a = item.alpha.coerceIn(0f, 1f)
            val isTarget = highlightId != null && item.record.id == highlightId

            if (isTarget) {
                val haloR = dp(12.5f)
                val haloY = my - pinSize * 0.35f
                targetHaloFillPaint.alpha = (55f * a).roundToInt()
                targetHaloStrokePaint.alpha = (230f * a).roundToInt()
                canvas.drawCircle(mx, haloY, haloR, targetHaloFillPaint)
                canvas.drawCircle(mx, haloY, haloR, targetHaloStrokePaint)
            }

            val bitmap = resolver?.invoke(item.record.iconId)
            if (bitmap != null && !bitmap.isRecycled) {
                val bottom = my + tipBottomOffset
                iconRect.set(mx - halfPin, bottom - pinSize, mx + halfPin, bottom)
                bitmapPaint.alpha = (255f * a).roundToInt()
                bitmapPaint.colorFilter = if (item.isCollected || item.layerMatch == MinimapLayerMatch.GENERIC_UNDERGROUND) {
                    dimmedColorFilter
                } else {
                    null
                }
                canvas.drawBitmap(bitmap, null, iconRect, bitmapPaint)
                if (item.isCollected) {
                    val br = dp(3f)
                    val bx = mx + halfPin * 0.55f
                    val by = bottom - pinSize * 0.25f
                    collectedBadgeFill.alpha = (220f * a.coerceAtLeast(0.5f)).roundToInt()
                    collectedBadgeStroke.alpha = (220f * a.coerceAtLeast(0.5f)).roundToInt()
                    canvas.drawCircle(bx, by, br, collectedBadgeFill)
                    canvas.drawCircle(bx, by, br, collectedBadgeStroke)
                }
            } else {
                shadowPaint.alpha = (115f * a).roundToInt()
                canvas.drawCircle(mx, my + shadowOffset, badgeRadius + dp(0.8f), shadowPaint)

                backdropPaint.alpha = (232f * a).roundToInt()
                canvas.drawCircle(mx, my, badgeRadius, backdropPaint)

                val ringPaint = if (item.layerMatch == MinimapLayerMatch.EXACT) exactRingPaint else genericRingPaint
                ringPaint.alpha = (240f * a).roundToInt()
                canvas.drawCircle(mx, my, badgeRadius, ringPaint)

                val color = itemPalette[(item.record.itemId.hashCode() and 0x7FFFFFFF) % itemPalette.size]
                glyphPaint.color = color
                glyphPaint.alpha = (245f * a).roundToInt()
                diamondPath.reset()
                diamondPath.moveTo(mx, my - innerRadius)
                diamondPath.lineTo(mx + innerRadius, my)
                diamondPath.lineTo(mx, my + innerRadius)
                diamondPath.lineTo(mx - innerRadius, my)
                diamondPath.close()
                canvas.drawPath(diamondPath, glyphPaint)
            }
        }
        bitmapPaint.colorFilter = null
    }

    private fun drawDirectionIndicators(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val resolver = iconResolver
        // Draw furthest first so the primary (closest) direction pointer always renders cleanly on top.
        for (idx in directionIndicators.indices.reversed()) {
            val ind = directionIndicators[idx]
            val a = ind.alpha.coerceIn(0f, 1f)
            val ux = cos(ind.angleRad.toDouble()).toFloat()
            val uy = sin(ind.angleRad.toDouble()).toFloat()
            // Perpendicular unit vector
            val px = -uy
            val py = ux

            // 1. Outward chevron pointer just outside the minimap ring edge
            val tipDist = r + if (ind.isPrimaryTarget) dp(8.5f) else dp(6.5f)
            val baseDist = r + dp(1.2f)
            val halfSpan = if (ind.isPrimaryTarget) dp(4.8f) else dp(3.8f)
            val notchDist = r + dp(2.4f)

            val tipX = cx + ux * tipDist
            val tipY = cy + uy * tipDist
            val leftX = cx + ux * baseDist + px * halfSpan
            val leftY = cy + uy * baseDist + py * halfSpan
            val notchX = cx + ux * notchDist
            val notchY = cy + uy * notchDist
            val rightX = cx + ux * baseDist - px * halfSpan
            val rightY = cy + uy * baseDist - py * halfSpan

            chevronPath.reset()
            chevronPath.moveTo(tipX, tipY)
            chevronPath.lineTo(leftX, leftY)
            chevronPath.lineTo(notchX, notchY)
            chevronPath.lineTo(rightX, rightY)
            chevronPath.close()

            chevronFillPaint.color = when {
                ind.layerMatch == MinimapLayerMatch.GENERIC_UNDERGROUND -> Color.rgb(154, 168, 194)
                ind.isPrimaryTarget -> Color.rgb(211, 188, 142) // Genshin gold
                else -> Color.rgb(236, 229, 216) // Warm cream
            }
            chevronFillPaint.alpha = (245f * a).roundToInt()
            chevronStrokePaint.alpha = (230f * a).roundToInt()
            canvas.drawPath(chevronPath, chevronFillPaint)
            canvas.drawPath(chevronPath, chevronStrokePaint)

            // 2. Compact icon badge right on the inner edge of the ring so the player sees WHAT is in that direction
            val badgeR = if (ind.isPrimaryTarget) dp(6.8f) else dp(5.5f)
            val badgeCenterDist = r - badgeR * 0.55f
            val bx = cx + ux * badgeCenterDist
            val by = cy + uy * badgeCenterDist

            backdropPaint.alpha = (230f * a).roundToInt()
            canvas.drawCircle(bx, by, badgeR, backdropPaint)

            val ringPaint = if (ind.isPrimaryTarget && ind.layerMatch == MinimapLayerMatch.EXACT) {
                exactRingPaint
            } else {
                genericRingPaint
            }
            ringPaint.alpha = (235f * a).roundToInt()
            canvas.drawCircle(bx, by, badgeR, ringPaint)

            val bitmap = resolver?.invoke(ind.record.iconId)
            if (bitmap != null && !bitmap.isRecycled) {
                val saved = canvas.save()
                indicatorClipPath.reset()
                indicatorClipPath.addCircle(bx, by, (badgeR - dp(1f)).coerceAtLeast(1f), Path.Direction.CW)
                canvas.clipPath(indicatorClipPath)
                try {
                    val iconHalf = badgeR * 0.92f
                    iconRect.set(bx - iconHalf, by - iconHalf, bx + iconHalf, by + iconHalf)
                    bitmapPaint.alpha = (245f * a).roundToInt()
                    bitmapPaint.colorFilter = if (ind.layerMatch == MinimapLayerMatch.GENERIC_UNDERGROUND) {
                        dimmedColorFilter
                    } else null
                    canvas.drawBitmap(bitmap, null, iconRect, bitmapPaint)
                } finally {
                    canvas.restoreToCount(saved)
                }
            } else {
                val dotR = badgeR * 0.45f
                glyphPaint.color = itemPalette[(ind.record.itemId.hashCode() and 0x7FFFFFFF) % itemPalette.size]
                glyphPaint.alpha = (240f * a).roundToInt()
                canvas.drawCircle(bx, by, dotR, glyphPaint)
            }
        }
        bitmapPaint.colorFilter = null
    }
}
