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
 * - Все этажи показываются всегда; метки выбранного этажа — синим, других этажей — серым.
 * - Пустой уровень маркера = поверхность; показывается только если этаж grande карты = поверхность
 *   ИЛИ если этаж grande карты неизвестен (показываем все, без выделения).
 * - Неизвестный этаж grande карты ≠ поверхность: все метки показываются как «другой слой».
 * - Маркеры за кадром отбрасываются по проекции T_K_to_F.
 */
object BigMapMarkerFilter {

    /**
     * Фильтрует маркеры grande карты для отрисовки на оверлее.
     *
     * @param space пространство grande карты (из registerBigMap).
     * @param layerDecision решение об этаже grande карты (из BigMapLayerDetector).
     * @param frameWidth ширина кадра захвата в пикселях.
     * @param frameHeight высота кадра захвата в пикселях.
     * @param geometry матрица T_K_to_F (Kongying units -> пиксели кадра).
     * @return все маркеры пространства с признаком принадлежности к выбранному этажу.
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
        showCollectedDimmed: Boolean = false
    ): List<BigMapMarkerWithLayer> {
        if (space.isNullOrBlank() || geometry == null || frameWidth <= 0 || frameHeight <= 0) {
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
        val result = ArrayList<BigMapMarkerWithLayer>(candidates.size)
        for (marker in candidates) {
            if (marker.id in hiddenMarkerIds) continue
            val collected = marker.id in collectedMarkerIds
            if (collected && !showCollectedDimmed) continue
            if (allowedItemIds != null && marker.itemId !in allowedItemIds) continue
            // Точная проверка попадания в кадр по проекции T_K_to_F.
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
                layerDecision.isSurface -> {
                    // Выбран этаж поверхности: поверхностные метки (пустой уровень, не underground)
                    // относятся к выбранному этажу, подземные — к другому.
                    marker.levels.isEmpty() && !marker.isUnderground
                }
                !layerDecision.isSurface && layerDecision.layerId != null -> {
                    // Выбран конкретный подземный/надземный этаж: совпадение по region_levels.
                    marker.levels.contains(layerDecision.layerId)
                }
                else -> false
            }
            result.add(BigMapMarkerWithLayer(marker, isSelected, collected))
        }
        return result
    }

    /** Applies user presets, hidden markers, and collected visibility to an already-projected list. */
    fun applyUserFilter(
        markers: List<BigMapMarkerWithLayer>,
        allowedItemIds: Set<Long>? = null,
        collectedMarkerIds: Set<Long> = emptySet(),
        hiddenMarkerIds: Set<Long> = emptySet(),
        showCollectedDimmed: Boolean = false
    ): List<BigMapMarkerWithLayer> {
        if (markers.isEmpty()) return emptyList()
        val out = ArrayList<BigMapMarkerWithLayer>(markers.size)
        for (m in markers) {
            if (m.record.id in hiddenMarkerIds) continue
            val collected = m.record.id in collectedMarkerIds
            if (collected && !showCollectedDimmed) continue
            if (allowedItemIds != null && m.record.itemId !in allowedItemIds) continue
            out.add(if (m.isCollected == collected) m else m.copy(isCollected = collected))
        }
        return out
    }
}
