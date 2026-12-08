package io.github.d3tal.luxin.tracker

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Решение об этаже большой карты.
 *
 * `layerId == null && isSurface == true` — выбрана поверхность.
 * `layerId != null && isSurface == false` — выбран подземный/надземный уровень.
 * `mode == "unknown"` — этаж не определён. Неизвестный этаж ≠ поверхность.
 *
 * `confirmed == true` выставляется только после согласования сигнала UI игры
 * ([BigMapLayerDetector.detectLayer]) и подтверждения по содержимому в C++
 * ([BigMapLayerDetector.fuse]).
 */
data class LayerDecision(
    val layerId: String?,
    val isSurface: Boolean,
    val mode: String, // "surface" | "layer" | "unknown"
    val reason: String?,
    val confirmed: Boolean = false,
    val layerName: String? = null
)

/**
 * Детектор UI-колонки этажей большой карты Genshin Impact + согласование с C++ контентом.
 *
 * Калиброван по реальным скриншотам (2340×1080 и 3120×1440) для обоих положений колонки:
 *  - Обычное положение (правая панель закрыта): центр колонки на `w - 0.168 * h`.
 *  - Сдвинутое положение (открыта бежевая правая панель метки): `panelLeftX - 0.070 * h`.
 *
 * Визуальное отличие кнопок:
 *  - Выбранный подземный/надземный этаж: светящийся голубой ромб в центре (cyanCore >= 0.15, whiteCore < 0.12).
 *  - Выбранная поверхность: крупное голубое кольцо вокруг белой иконки горы (spanY >= 0.055*h, whiteCore >= 0.15).
 *  - Отсутствие колонки (чистая поверхность вне многоуровневой зоны): нет голубого кластера на тёмной пилюле.
 */
object BigMapLayerDetector {

    private fun isBeigePanel(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return r > 195 && g > 190 && b > 170 && abs(r - b) < 40
    }

    private fun isCyanHighlight(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return b > 180 && g > 130 && (b - r) > 80
    }

    private fun isBrightWhite(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return r > 200 && g > 200 && b > 200
    }

    private fun isDarkPill(argb: Int): Boolean {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return r < 95 && g < 105 && b < 120 && b >= r - 5
    }

    /**
     * Определяет UI-сигнал этажа на кадре большой карты (всегда `confirmed = false` до сверки с C++).
     */
    fun detectLayer(
        width: Int,
        height: Int,
        getPixel: (Int, Int) -> Int
    ): LayerDecision {
        if (width <= 0 || height <= 0) {
            return LayerDecision(null, false, "unknown", "empty bitmap", confirmed = false)
        }

        // 1. Проверяем, открыта ли бежевая правая боковая панель, и находим её левый край.
        val py0 = (height * 0.35).toInt().coerceIn(0, height - 1)
        val py1 = (height * 0.75).toInt().coerceIn(py0 + 1, height)
        val px0 = (width * 0.78).toInt().coerceIn(0, width - 1)
        val px1 = (width * 0.96).toInt().coerceIn(px0 + 1, width)
        val pStepY = maxOf(1, height / 90)
        val pStepX = maxOf(1, width / 180)
        var beigeHits = 0
        var beigeTotal = 0
        var y = py0
        while (y < py1) {
            var x = px0
            while (x < px1) {
                if (isBeigePanel(getPixel(x, y))) beigeHits++
                beigeTotal++
                x += pStepX
            }
            y += pStepY
        }
        val panelOpen = beigeTotal > 0 && beigeHits.toDouble() / beigeTotal > 0.35

        var panelLeftX: Int? = null
        if (panelOpen) {
            val minLeft = (width * 0.45).toInt().coerceAtLeast(0)
            var x = (width * 0.85).toInt().coerceIn(minLeft, width - 1)
            val edgeStepX = maxOf(1, width / 500)
            while (x > minLeft) {
                var colHits = 0
                var colTotal = 0
                var yy = py0
                while (yy < py1) {
                    if (isBeigePanel(getPixel(x, yy))) colHits++
                    colTotal++
                    yy += pStepY
                }
                if (colTotal == 0 || colHits.toDouble() / colTotal <= 0.35) break
                x -= edgeStepX
            }
            panelLeftX = x + edgeStepX
        }

        // 2. Полоса поиска колонки этажей: справа у края или слева от открытой панели.
        val xSearch0: Int
        val xSearch1: Int
        if (panelOpen && panelLeftX != null) {
            xSearch0 = (panelLeftX - 0.16 * height).toInt().coerceIn(0, width)
            xSearch1 = (panelLeftX - 0.01 * height).toInt().coerceIn(xSearch0, width)
        } else {
            xSearch0 = (width - 0.22 * height).toInt().coerceIn(0, width)
            xSearch1 = (width - 0.11 * height).toInt().coerceIn(xSearch0, width)
        }
        if (xSearch1 <= xSearch0) {
            return LayerDecision(null, false, "unknown", "layer column out of bounds", confirmed = false)
        }

        val y0 = (height * 0.20).toInt().coerceIn(0, height - 1)
        val y1 = (height * 0.85).toInt().coerceIn(y0 + 1, height)
        val step = maxOf(1, height / 540)

        val rowCounts = IntArray((y1 - y0 + step - 1) / step)
        val rowSumX = LongArray(rowCounts.size)

        var ri = 0
        var yy = y0
        while (yy < y1 && ri < rowCounts.size) {
            var xx = xSearch0
            while (xx < xSearch1) {
                if (isCyanHighlight(getPixel(xx, yy))) {
                    rowCounts[ri]++
                    rowSumX[ri] += xx
                }
                xx += step
            }
            yy += step
            ri++
        }

        // 3. Группируем активные строки в вертикальные кластеры (зазор <= 0.015 * h).
        val maxGapRows = maxOf(1, ((0.015 * height) / step).toInt())
        val minRowCyan = if (step == 1) 2 else 1
        var bestCount = 0
        var bestR0 = -1
        var bestR1 = -1
        var bestSumX = 0L
        var bestSumY = 0L

        var curR0 = -1
        var curR1 = -1
        var curCount = 0
        var curSumX = 0L
        var curSumY = 0L

        fun finishRun() {
            if (curCount > bestCount) {
                bestCount = curCount
                bestR0 = curR0
                bestR1 = curR1
                bestSumX = curSumX
                bestSumY = curSumY
            }
            curR0 = -1
            curR1 = -1
            curCount = 0
            curSumX = 0L
            curSumY = 0L
        }

        for (i in 0 until ri) {
            if (rowCounts[i] >= minRowCyan) {
                if (curR0 >= 0 && i - curR1 > maxGapRows) {
                    finishRun()
                }
                if (curR0 < 0) curR0 = i
                curR1 = i
                curCount += rowCounts[i]
                curSumX += rowSumX[i]
                curSumY += rowCounts[i].toLong() * (y0 + i * step)
            }
        }
        finishRun()

        if (bestCount == 0 || bestR0 < 0) {
            return LayerDecision(null, true, "surface", "no_column: no cyan floor highlight", confirmed = false)
        }

        val cx = (bestSumX / bestCount).toInt()
        val cy = (bestSumY / bestCount).toInt()
        val area = (bestCount.toDouble() * step * step) / (height.toDouble() * height.toDouble())
        val spanY = ((bestR1 - bestR0 + 1) * step).toDouble() / height.toDouble()

        // 4. Внутреннее ядро кнопки (белая гора vs сплошной голубой ромб) и тёмная подложка пилюли.
        val innerR = maxOf(3, (0.022 * height).toInt())
        val ix0 = (cx - innerR).coerceAtLeast(0)
        val ix1 = (cx + innerR).coerceAtMost(width)
        val iy0 = (cy - innerR).coerceAtLeast(0)
        val iy1 = (cy + innerR).coerceAtMost(height)
        var whiteHits = 0
        var cyanHits = 0
        var innerTotal = 0
        var iy = iy0
        while (iy < iy1) {
            var ix = ix0
            while (ix < ix1) {
                val c = getPixel(ix, iy)
                if (isBrightWhite(c)) whiteHits++
                if (isCyanHighlight(c)) cyanHits++
                innerTotal++
                ix += step
            }
            iy += step
        }
        val whiteCore = if (innerTotal > 0) whiteHits.toDouble() / innerTotal else 0.0
        val cyanCore = if (innerTotal > 0) cyanHits.toDouble() / innerTotal else 0.0

        val prX = maxOf(4, (0.035 * height).toInt())
        val prY = maxOf(4, (0.045 * height).toInt())
        val bx0 = (cx - prX).coerceAtLeast(0)
        val bx1 = (cx + prX).coerceAtMost(width)
        val by0 = (cy - prY).coerceAtLeast(0)
        val by1 = (cy + prY).coerceAtMost(height)
        var pillHits = 0
        var pillTotal = 0
        var by = by0
        while (by < by1) {
            var bx = bx0
            while (bx < bx1) {
                if (isDarkPill(getPixel(bx, by))) pillHits++
                pillTotal++
                bx += step
            }
            by += step
        }
        val darkPill = if (pillTotal > 0) pillHits.toDouble() / pillTotal else 0.0

        val loc = if (panelOpen) "panel" else "edge"
        return when {
            area < 0.00025 || darkPill < 0.30 ->
                LayerDecision(null, true, "surface", "no_column($loc): no dark floor pill", confirmed = false)
            spanY >= 0.055 && whiteCore >= 0.15 ->
                LayerDecision(null, true, "surface", "ui_surface($loc): cyan ring on mountain", confirmed = false)
            cyanCore >= 0.15 && whiteCore < 0.12 ->
                LayerDecision(null, false, "layer", "ui_layer($loc): cyan floor diamond", confirmed = false)
            else ->
                LayerDecision(null, false, "unknown", "ui_ambiguous($loc)", confirmed = false)
        }
    }

    /**
     * Согласование двух независимых сигналов (UI игры + подтверждение по содержимому в C++).
     *
     * Снимает заглушку `confirmed = false` только когда:
     *  - Оба сигнала указывают на поверхность (`ui.mode == "surface"` и `content.mode == "surface"`), либо
     *  - UI видит выбранный неповерхностный этаж (`ui.mode == "layer"`), а C++ с 2-кадровой защёлкой
     *    подтверждает конкретный `layerId` (`content.mode == "layer"`).
     * При любом расхождении или отсутствии 2-кадровой защёлки возвращает `confirmed = false` (метки скрыты).
     */
    fun fuse(uiSignal: LayerDecision, content: NativeContentLayer?): LayerDecision {
        if (content == null || !content.confirmed) {
            return uiSignal.copy(
                layerId = null,
                confirmed = false,
                layerName = null,
                reason = "unconfirmed: content=${content?.mode ?: "none"}(latched=${content?.confirmed ?: false})"
            )
        }
        if (uiSignal.mode == "surface" && uiSignal.isSurface &&
            content.mode == "surface" && content.isSurface
        ) {
            return LayerDecision(
                layerId = null,
                isSurface = true,
                mode = "surface",
                reason = "confirmed: ui+content surface",
                confirmed = true,
                layerName = "Поверхность"
            )
        }
        if (uiSignal.mode == "layer" && !uiSignal.isSurface &&
            content.mode == "layer" && !content.isSurface &&
            !content.layerId.isNullOrBlank()
        ) {
            return LayerDecision(
                layerId = content.layerId,
                isSurface = false,
                mode = "layer",
                reason = "confirmed: ui+content floor",
                confirmed = true,
                layerName = content.layerName ?: content.layerId
            )
        }
        return LayerDecision(
            layerId = null,
            isSurface = false,
            mode = "unknown",
            reason = "disagreement: ui=${uiSignal.mode} content=${content.mode}",
            confirmed = false,
            layerName = null
        )
    }

    /**
     * android.graphics.Bitmap-адаптер для [detectLayer].
     * Вызывается из CaptureService, где уже есть Bitmap из MediaProjection.
     */
    fun detectLayer(bitmap: Bitmap): LayerDecision =
        detectLayer(bitmap.width, bitmap.height) { x, y -> bitmap.getPixel(x, y) }
}
