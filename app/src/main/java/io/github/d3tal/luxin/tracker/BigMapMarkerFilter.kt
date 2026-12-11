package io.github.d3tal.luxin.tracker

import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.LocalMarkerRecord

/**
 * Маркер grande карты с признаком принадлежности к выбранному этажу.
 *
 * `isSelectedLayer == true` — метка относится к этажу, который сейчас выбран пользователем
 * (или к поверхности, если выбран поверхностный этаж).
 * `isSelectedLayer == false` — метка относится к другому этажу; показывается приглушённо
 * с значком слоя, как это делает сама игра с телепортами.
 */
data class BigMapMarkerWithLayer(
    val record: LocalMarkerRecord,
    val isSelectedLayer: Boolean,
    val isCollected: Boolean = false
)

/**
 * Фильтрация маркеров grande карты по пространству, этажу и видимости.
 *
 * Инвариант C1: Пространство ≠ Этаж ≠ Игрок.
 * - Только маркеры того же space, что вернул трекер grande карты.
 * - Все этажи показываются всегда; метки выбранного этажа — в полном цвете, других этажей — приглушённо.
 * - Пустой уровень маркера = поверхность; показывается только если этаж grande карты = поверхность
 *   ИЛИ если этаж grande карты неизвестен (показываем все, без выделения).
 * - Неизвестный этаж grande карты ≠ поверхность: все метки показываются как «другой слой».
 * - Маркеры за кадром отбрасываются по проекции T_K_to_F.
 * - Без пространственного прореживания: пока видимых меток <= [DEFAULT_MAX_MARKERS],
 *   рисуются все 100% меток, включая плотные скопления. Аварийный потолок срабатывает только
 *   при экстремальной перегрузке (например, вся карта без фильтров) с приоритетом выбранного этажа
 *   и близости к центру экрана.
 */
object BigMapMarkerFilter {

    /** Emergency per-frame cap preventing Main-thread overload on unfiltered zoomed-out viewports. */
    const val DEFAULT_MAX_MARKERS = 1500

    private data class ProjectedCandidate(
        val item: BigMapMarkerWithLayer,
        val distSqToCenter: Double
    )

    /**
     * Фильтрует маркеры grande карты для отрисовки на оверлее.
     *
     * @param space пространство grande карты (из registerBigMap).
     * @param layerDecision решение об этаже grande карты (из BigMapLayerDetector).
     * @param frameWidth ширина кадра захвата в пикселях.
     * @param frameHeight высота кадра захвата в пикселях.
     * @param geometry матрица T_K_to_F (Kongying units -> пиксели кадра).
     * @param maxMarkers аварийный потолок (ниже него прореживания нет вообще).
     * @return видимые маркеры с признаком принадлежности к выбранному этажу.
     */
    fun filterMarkersForBigMap(
        space: String?,
        layerDecision: LayerDecision,
        frameWidth: Int,
        frameHeight: Int,
        geometry: BigMapGeometry?,
        allowedItemIds: Set<Long>? = null,
        collectedMarkerIds: Set<Long> = emptySet(),
        hiddenMarkerIds: Set<Long> = emptySet(),
        showCollectedDimmed: Boolean = false,
        maxMarkers: Int = DEFAULT_MAX_MARKERS
    ): List<BigMapMarkerWithLayer> {
        if (space.isNullOrBlank() || geometry == null || frameWidth <= 0 || frameHeight <= 0 || maxMarkers <= 0) {
            return emptyList()
        }

        // Вычисляем AABB видимой области кадра в координатах Kongying и выбираем только
        // ячейки пространственной сетки 1024x1024 (без полного перебора всех маркеров мира).
        val corners = try {
            arrayOf(
                geometry.unproject(0.0, 0.0),
                geometry.unproject(frameWidth.toDouble(), 0.0),
                geometry.unproject(0.0, frameHeight.toDouble()),
                geometry.unproject(frameWidth.toDouble(), frameHeight.toDouble())
            )
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        for ((ux, uy) in corners) {
            if (ux < minX) minX = ux
            if (ux > maxX) maxX = ux
            if (uy < minY) minY = uy
            if (uy > maxY) maxY = uy
        }

        val candidates = KongyingMarkerStore.markersInRect(space, minX, minY, maxX, maxY)
        if (candidates.isEmpty()) return emptyList()

        val centerX = frameWidth * 0.5
        val centerY = frameHeight * 0.5
        val projected = ArrayList<ProjectedCandidate>(minOf(candidates.size, maxMarkers + 64))

        for (marker in candidates) {
            if (marker.id in hiddenMarkerIds) continue
            val collected = marker.id in collectedMarkerIds
            if (collected && !showCollectedDimmed) continue
            if (allowedItemIds != null && !marker.hasAnyItemId(allowedItemIds)) continue

            val (px, py) = try {
                geometry.project(marker.x, marker.y)
            } catch (_: IllegalArgumentException) {
                continue // An invalid imported point must not abort the entire HUD update.
            }
            if (px < 0.0 || px >= frameWidth || py < 0.0 || py >= frameHeight) {
                continue
            }
            val isSelected = when {
                layerDecision.mode == "unknown" -> false
                layerDecision.isSurface -> marker.levels.isEmpty() && !marker.isUnderground
                !layerDecision.isSurface && layerDecision.layerId != null -> marker.levels.contains(layerDecision.layerId)
                else -> false
            }
            val dx = px - centerX
            val dy = py - centerY
            projected.add(
                ProjectedCandidate(
                    item = BigMapMarkerWithLayer(marker, isSelected, collected),
                    distSqToCenter = dx * dx + dy * dy
                )
            )
        }

        if (projected.size <= maxMarkers) {
            val result = ArrayList<BigMapMarkerWithLayer>(projected.size)
            for (c in projected) result.add(c.item)
            return result
        }

        // Emergency overload cap: prioritize selected-floor markers closest to screen center,
        // then fill remaining slots with other-floor markers closest to screen center.
        val selected = ArrayList<ProjectedCandidate>()
        val other = ArrayList<ProjectedCandidate>()
        for (c in projected) {
            if (c.item.isSelectedLayer) selected.add(c) else other.add(c)
        }
        selected.sortBy { it.distSqToCenter }
        val result = ArrayList<BigMapMarkerWithLayer>(maxMarkers)
        val takeSelected = minOf(selected.size, maxMarkers)
        for (i in 0 until takeSelected) {
            result.add(selected[i].item)
        }
        val remaining = maxMarkers - result.size
        if (remaining > 0 && other.isNotEmpty()) {
            other.sortBy { it.distSqToCenter }
            val takeOther = minOf(other.size, remaining)
            for (i in 0 until takeOther) {
                result.add(other[i].item)
            }
        }
        return result
    }

    /** Orders markers for single-pass Canvas drawing: other-floor first, selected-floor on top. */
    fun orderForDraw(markers: List<BigMapMarkerWithLayer>): List<BigMapMarkerWithLayer> {
        if (markers.size <= 1) return markers
        val ordered = ArrayList<BigMapMarkerWithLayer>(markers.size)
        for (m in markers) if (!m.isSelectedLayer) ordered.add(m)
        for (m in markers) if (m.isSelectedLayer) ordered.add(m)
        return ordered
    }

    /** Applies user presets, hidden markers, and collected visibility to an already-projected list. */
    fun applyUserFilter(
        markers: List<BigMapMarkerWithLayer>,
        allowedItemIds: Set<Long>? = null,
        collectedMarkerIds: Set<Long> = emptySet(),
        hiddenMarkerIds: Set<Long> = emptySet(),
        showCollectedDimmed: Boolean = false,
        maxMarkers: Int = DEFAULT_MAX_MARKERS
    ): List<BigMapMarkerWithLayer> {
        if (markers.isEmpty() || maxMarkers <= 0) return emptyList()
        val out = ArrayList<BigMapMarkerWithLayer>(minOf(markers.size, maxMarkers))
        for (m in markers) {
            if (m.record.id in hiddenMarkerIds) continue
            val collected = m.record.id in collectedMarkerIds
            if (collected && !showCollectedDimmed) continue
            if (allowedItemIds != null && !m.record.hasAnyItemId(allowedItemIds)) continue
            out.add(if (m.isCollected == collected) m else m.copy(isCollected = collected))
            if (out.size >= maxMarkers) break
        }
        return out
    }
}
