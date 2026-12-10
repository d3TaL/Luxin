package io.github.d3tal.luxin.tracker

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.DisplayMetrics
import android.util.TypedValue
import android.util.Log
import android.view.View
import io.github.d3tal.luxin.data.LocalMarkerRecord
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Полноэкранный оверлей маркеров grande карты.
 *
 * Рисует метки Kongying, спроецированные через [BigMapGeometry.toDisplay] из координат
 * Kongying в пиксели экрана. Оверлей не касаемый, прозрачный, координаты совпадают с
 * захватом MediaProjection.
 *
 * Размер метки фиксирован в пикселях экрана и не зависит от масштаба карты (зума).
 *
 * Метки выбранного этажа — синие, метки других этажей — серые с серой обводкой.
 *
 * Отдельно, независимо от этажа и маркеров, рисуется диагностический слой: сетка в координатах Kongying,
 * тестовая метка, привязанная к точке мира, её след по кадрам и строка состояния (см. [BigMapTestProbe]).
 */
class BigMapMarkerOverlay(context: Context) : View(context) {

    private val selectedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(28, 27, 34) // Genshin dark disc #1C1B22
        style = Paint.Style.FILL
    }
    private val selectedOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(211, 188, 142) // Genshin gold ring #D3BC8E
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }
    private val selectedCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(236, 229, 216) // Warm cream core
        style = Paint.Style.FILL
    }
    private val otherPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(44, 43, 51)
        style = Paint.Style.FILL
        alpha = 165
    }
    private val otherOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(152, 149, 160)
        style = Paint.Style.STROKE
        strokeWidth = 2f
        alpha = 165
    }

    private var markers: List<BigMapMarkerWithLayer> = emptyList()
    private var geometry: BigMapGeometry? = null
    private val drawMotion = DrawMotionHistory()
    private var phase = "unknown"
    private var predictionEnabled = false
    private val ages = ArrayList<Long>(32)
    private val reasons = mutableMapOf<String,Int>()
    private var draws = 0

    internal fun setDrawMotion(g: BigMapGeometry?, phase: String, enabled: Boolean) {
        this.phase = phase
        if (predictionEnabled != enabled) { ages.clear(); reasons.clear(); draws = 0 }
        predictionEnabled = enabled
        drawMotion.observe(g,phase)
    }

    private fun recordDraw(pose: DrawPose) {
        pose.ageMs?.let { ages.add(it) }
        reasons[pose.reason] = 1+(reasons[pose.reason] ?: 0)
        if (++draws < 32) return
        ages.sort()
        val median = if (ages.isEmpty()) -1.0 else (ages[(ages.size-1)/2]+ages[ages.size/2])*.5
        val p95 = if (ages.isEmpty()) -1 else ages[(95*ages.size+99)/100-1]
        val predictions = (reasons["predicted"] ?: 0)+(reasons["damped"] ?: 0)
        Log.d("LuxinCapture","BigMap stage=draw clock=monotonic ageAtDrawMs=$median ageAtDrawP95Ms=$p95 " +
            "dtMs=${pose.dtMs} extrapolated=${pose.dtMs>0} sample=last_draw predictedDraws=$predictions disabledDraws=${reasons["disabled"] ?: 0} " +
            "invalidAgeDraws=${reasons["invalid_age"] ?: 0} noPoseDraws=${reasons["no_pose"] ?: 0} " +
            "nonMotionDraws=${reasons["non_motion"] ?: 0} measuredDraws=${reasons["measured"] ?: 0} dampedDraws=${reasons["damped"] ?: 0}")
        ages.clear(); reasons.clear(); draws = 0
    }
    private var showPoints = false
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.GREEN }
    private val pointOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK }

    /** Фиксированный радиус маркера в пикселях экрана (не меняется при зуме карты). */
    private val markerRadiusPx = 8f
    private var iconResolver: ((Long) -> Bitmap?)? = null
    private val iconRect = RectF()
    private val selectedBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val otherBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        alpha = 120
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.2f) })
    }
    private val collectedBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        alpha = 95
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.15f) })
    }
    private val collectedBadgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(103, 214, 139)
        style = Paint.Style.FILL
    }
    private val collectedBadgeStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(28, 27, 34)
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }

    // Диагностический слой «тест-метка и сетка». Окно оверлея полупрозрачно (alpha), поэтому цвета яркие.
    private val probe = BigMapTestProbe()
    private var testInfo: BigMapTestInfo? = null
    private var testPinFrame: Pair<Double, Double>? = null
    private fun dp(value: Float) = value * resources.displayMetrics.density
    private fun sp(value: Float) =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(0, 229, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
    }
    private val gridTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textSize = sp(11f)
    }
    private val textOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        textSize = sp(11f)
    }
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
    }
    private val pinOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = dp(6f)
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2f)
    }
    private val badgeBackground = Paint().apply { color = android.graphics.Color.argb(200, 0, 0, 0) }
    private val arrowPath = Path()

    /** Сохраняет метрики дисплея (зарезервировано для масштабирования меток под плотность экрана). */
    fun setDisplayMetrics(metrics: DisplayMetrics) {
        // Reserved for future density-based scaling; current implementation uses
        // canvas.width/height in onDraw() directly.
    }

    fun setIconResolver(resolver: ((Long) -> Bitmap?)?) {
        iconResolver = resolver
        invalidate()
    }

    fun setMarkers(markers: List<BigMapMarkerWithLayer>, geometry: BigMapGeometry?, debugPoints: Boolean = false) {
        this.markers = markers
        this.geometry = geometry
        showPoints = debugPoints
        invalidate()
    }

    fun clear() {
        markers = emptyList()
        geometry = null
        showPoints = false
        invalidate()
    }

    /** Включает или (null) выключает диагностический слой. Метка и след при этом сохраняются. */
    fun setTest(info: BigMapTestInfo?) {
        testInfo = info
        testPinFrame = info?.let { probe.update(it.geometry, it.phase, it.nowSeconds) }
        invalidate()
    }

    /** Сбрасывает тест-метку: следующая стабильная геометрия `tracking` ставит её в центр кадра. */
    fun resetTestPin() {
        probe.reset()
        testPinFrame = null
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val measured = geometry ?: testInfo?.geometry
        val nowNs = System.nanoTime()
        val pose = poseForDraw(measured,phase,nowNs,predictionEnabled,drawMotion.damped)
        recordDraw(pose)
        val displayed = pose.geometry
        drawTest(canvas,displayed)
        if (displayed != null && pose.dtMs > 0 && nowNs - (displayed.poseTimestampNs ?: nowNs) < 120_000_000L)
            postInvalidateOnAnimation()
        if (geometry == null) return
        val geom = displayed ?: return
        // A redraw can observe resized canvas bounds before capture publishes its invalidation.
        if (!geom.fitsDisplay(canvas.width, canvas.height)) return

        val clipRight = geom.clipRightDisplayPx(canvas.width, canvas.height)
        val maxDrawX = clipRight ?: canvas.width.toFloat()
        val savedClip = if (clipRight != null) {
            canvas.save().also {
                canvas.clipRect(0f, 0f, clipRight, canvas.height.toFloat())
            }
        } else null
        try {
            if (showPoints) {
                val scale = canvas.height.toDouble() / geom.frameHeight
                val radius = 2f * resources.displayMetrics.density
                for (i in geom.framePoints.indices step 2) {
                    val x = (geom.framePoints[i] * scale).toFloat()
                    val y = (geom.framePoints[i + 1] * scale).toFloat()
                    canvas.drawCircle(x, y, radius + 1.5f, pointOutline)
                    canvas.drawCircle(x, y, radius, pointPaint)
                }
            }

            val pinSize = dp(24f)
            val halfPin = pinSize * 0.5f
            val tipBottomOffset = pinSize * 0.06f
            val resolver = iconResolver

            // Draw other-floor markers first so selected-floor markers always render cleanly on top.
            for (passSelected in booleanArrayOf(false, true)) {
                for (markerWithLayer in markers) {
                    if (markerWithLayer.isSelectedLayer != passSelected) continue
                    val (dx, dy) = geom.toDisplay(markerWithLayer.record.x, markerWithLayer.record.y, canvas.width, canvas.height)

                    if (dx.isFinite() && dy.isFinite() && dx >= -halfPin && dx - halfPin <= maxDrawX &&
                        dx <= canvas.width + halfPin && dy >= -pinSize && dy <= canvas.height + pinSize
                    ) {
                        val bitmap = resolver?.invoke(markerWithLayer.record.iconId)
                        if (bitmap != null && !bitmap.isRecycled) {
                            val bottom = dy.toFloat() + tipBottomOffset
                            iconRect.set(dx.toFloat() - halfPin, bottom - pinSize, dx.toFloat() + halfPin, bottom)
                            val paint = when {
                                markerWithLayer.isCollected -> collectedBitmapPaint
                                passSelected -> selectedBitmapPaint
                                else -> otherBitmapPaint
                            }
                            canvas.drawBitmap(bitmap, null, iconRect, paint)
                            if (markerWithLayer.isCollected) {
                                val br = dp(3.5f)
                                val bx = dx.toFloat() + halfPin * 0.55f
                                val by = bottom - pinSize * 0.25f
                                canvas.drawCircle(bx, by, br, collectedBadgeFill)
                                canvas.drawCircle(bx, by, br, collectedBadgeStroke)
                            }
                        } else if (passSelected) {
                            canvas.drawCircle(dx.toFloat(), dy.toFloat(), markerRadiusPx, selectedPaint)
                            canvas.drawCircle(dx.toFloat(), dy.toFloat(), markerRadiusPx, selectedOutline)
                            canvas.drawCircle(dx.toFloat(), dy.toFloat(), markerRadiusPx * 0.36f, selectedCorePaint)
                        } else {
                            canvas.drawCircle(dx.toFloat(), dy.toFloat(), markerRadiusPx, otherPaint)
                            canvas.drawCircle(dx.toFloat(), dy.toFloat(), markerRadiusPx, otherOutline)
                        }
                    }
                }
            }
        } finally {
            if (savedClip != null) canvas.restoreToCount(savedClip)
        }
    }

    private fun phaseColor(phase: String) = when (phase) {
        "tracking" -> android.graphics.Color.rgb(0, 230, 70)
        "moving" -> android.graphics.Color.rgb(255, 170, 0)
        else -> android.graphics.Color.rgb(255, 60, 60)
    }

    private fun drawLabel(canvas: Canvas, text: String, x: Float, y: Float) {
        canvas.drawText(text, x, y, textOutlinePaint)
        canvas.drawText(text, x, y, gridTextPaint)
    }

    private fun drawTest(canvas: Canvas, displayed: BigMapGeometry?) {
        val info = testInfo ?: return
        val geom = displayed
        val pinFrame = if (geom === info.geometry) testPinFrame else probe.pin?.let { pin ->
            geom?.takeIf { it.space == pin.space }?.project(pin.x,pin.y)
        }
        val w = canvas.width.toFloat()
        val h = canvas.height.toFloat()
        var step = Double.NaN
        if (geom != null && geom.fitsDisplay(canvas.width, canvas.height)) {
            val s = canvas.height.toDouble() / geom.frameHeight
            val lines = BigMapTestGrid.lines(geom)
            step = BigMapTestGrid.stepOf(lines) ?: BigMapTestGrid.spacing(geom)
            val labelH = gridTextPaint.textSize
            for (line in lines) {
                canvas.drawLine((line.x0 * s).toFloat(), (line.y0 * s).toFloat(),
                    (line.x1 * s).toFloat(), (line.y1 * s).toFloat(), gridPaint)
                val text = BigMapTestGrid.label(step, line.unit)
                if (line.vertical) {
                    val x = (line.x0 * s).toFloat() + dp(3f)
                    if (x in 0f..w) drawLabel(canvas, "x $text", x, labelH + dp(2f))
                } else {
                    val y = (line.y0 * s).toFloat() - dp(3f)
                    if (y in 0f..h) drawLabel(canvas, "y $text", dp(4f), y)
                }
            }

            val color = phaseColor(info.phase)
            // След: где тест-метка рисовалась на последних кадрах. Ровная линия = геометрия едет вместе с картой.
            val trail = probe.trail()
            for (i in 1 until trail.size) {
                val a = trail[i - 1]
                val b = trail[i]
                trailPaint.color = (color and 0x00FFFFFF) or ((70 + 185 * i / trail.size) shl 24)
                canvas.drawLine((a.frameX * s).toFloat(), (a.frameY * s).toFloat(),
                    (b.frameX * s).toFloat(), (b.frameY * s).toFloat(), trailPaint)
            }
            for (point in trail) {
                trailPaint.style = Paint.Style.FILL
                trailPaint.color = (color and 0x00FFFFFF) or (160 shl 24)
                canvas.drawCircle((point.frameX * s).toFloat(), (point.frameY * s).toFloat(), dp(2.5f), trailPaint)
                trailPaint.style = Paint.Style.STROKE
            }

            pinFrame?.let { (fx, fy) ->
                val px = (fx * s).toFloat()
                val py = (fy * s).toFloat()
                val r = dp(14f)
                if (px in 0f..w && py in 0f..h) {
                    pinPaint.color = color
                    canvas.drawCircle(px, py, r, pinOutlinePaint)
                    canvas.drawCircle(px, py, r, pinPaint)
                    for ((dx, dy) in listOf(r * 1.8f to 0f, 0f to r * 1.8f)) {
                        canvas.drawLine(px - dx, py - dy, px + dx, py + dy, pinOutlinePaint)
                        canvas.drawLine(px - dx, py - dy, px + dx, py + dy, pinPaint)
                    }
                    probe.pin?.let { drawLabel(canvas, "ТЕСТ", px + r + dp(4f), py - r) }
                } else {
                    // Метка вне экрана: стрелка на краю в её сторону.
                    val inset = dp(36f)
                    val cx = px.coerceIn(inset, w - inset)
                    val cy = py.coerceIn(inset, h - inset)
                    val angle = atan2((py - cy).toDouble(), (px - cx).toDouble())
                    val tipX = cx + (cos(angle) * dp(16f)).toFloat()
                    val tipY = cy + (sin(angle) * dp(16f)).toFloat()
                    val sideX = (-sin(angle) * dp(9f)).toFloat()
                    val sideY = (cos(angle) * dp(9f)).toFloat()
                    arrowPath.reset()
                    arrowPath.moveTo(tipX, tipY)
                    arrowPath.lineTo(cx + sideX, cy + sideY)
                    arrowPath.lineTo(cx - sideX, cy - sideY)
                    arrowPath.close()
                    pinPaint.color = color
                    canvas.drawPath(arrowPath, pinOutlinePaint)
                    pinPaint.style = Paint.Style.FILL
                    canvas.drawPath(arrowPath, pinPaint)
                    pinPaint.style = Paint.Style.STROKE
                }
            }
        }
        drawBadge(canvas, if (geom === info.geometry) info else info.copy(geometry=geom), step, pinFrame)
    }

    private fun drawBadge(canvas: Canvas, info: BigMapTestInfo, step: Double, pinFrame: Pair<Double,Double>?) {
        val geom = info.geometry
        val pin = probe.pin
        val onScreen = pinFrame?.let { (fx, fy) ->
            geom != null && fx >= 0.0 && fx < geom.frameWidth && fy >= 0.0 && fy < geom.frameHeight
        }
        val lines = buildList {
            add(if (geom != null) "Тест: геометрия есть (${info.phase})" else "Тест: ГЕОМЕТРИИ НЕТ (${info.phase})")
            if (geom != null) {
                add(String.format(java.util.Locale.US, "точек %d | ошибка %.2f px | масштаб %.3f px/ед",
                    geom.inliers, geom.errorPx, geom.frameScale))
                add(String.format(java.util.Locale.US, "возраст кадра %s | %s | шаг сетки %s ед",
                    info.frameAgeMs?.let { "$it мс" } ?: "?",
                    info.fps?.let { String.format(java.util.Locale.US, "%.1f кадр/с", it) } ?: "? кадр/с",
                    if (step.isNaN()) "?" else BigMapTestGrid.label(step, step)))
            }
            add(when {
                pin == null -> "метка: ждёт стабильной привязки (tracking)"
                onScreen == null -> String.format(java.util.Locale.US, "метка x %.0f y %.0f: нет геометрии", pin.x, pin.y)
                else -> String.format(java.util.Locale.US, "метка x %.0f y %.0f: %s", pin.x, pin.y,
                    if (onScreen) "на экране" else "вне экрана")
            })
        }
        val pad = dp(6f)
        val lineH = gridTextPaint.textSize + dp(3f)
        val width = lines.maxOf { gridTextPaint.measureText(it) } + 2 * pad
        val left = dp(12f)
        val top = dp(12f)
        canvas.drawRect(left, top, left + width, top + pad * 2 + lineH * lines.size - dp(3f), badgeBackground)
        val saved = gridTextPaint.color
        lines.forEachIndexed { i, text ->
            gridTextPaint.color = if (i == 0) phaseColor(if (geom != null) info.phase else "none") else saved
            canvas.drawText(text, left + pad, top + pad + gridTextPaint.textSize + lineH * i, gridTextPaint)
        }
        gridTextPaint.color = saved
    }
}
