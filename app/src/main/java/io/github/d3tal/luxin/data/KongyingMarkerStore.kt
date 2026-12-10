package io.github.d3tal.luxin.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.floor

/**
 * Потокобезопасное хранилище маркеров Kongying с индексом по пространству (space)
 * и пространственной сеткой ячеек [CELL_SIZE]×[CELL_SIZE] единиц Kongying.
 *
 * Используется для фильтрации маркеров grande карты:
 * только маркеры того же space, что вернул трекер grande карты, могут отображаться.
 * Координаты разных пространств пересекаются — без индекса по space метки смешивать нельзя.
 *
 * Инварианты:
 * - Каждый id маркера встречается не более одного раза во всём хранилище и не более
 *   одного раза в списке каждого пространства.
 * - Мутации публикуют один консистентный снимок в Mutation Order (сначала лок и
 *   неизменяемый снимок сетки, потом StateFlow), поэтому читатели не могут получить
 *   устаревший снимок после нового и [markersInRect] не захватывает лок.
 */
object KongyingMarkerStore {
    const val CELL_SIZE: Double = 1024.0

    private class SpaceGrid(
        val cells: Map<Long, List<LocalMarkerRecord>>,
        val minCx: Int,
        val maxCx: Int,
        val minCy: Int,
        val maxCy: Int
    )

    private val lock = ReentrantLock()
    // Все загруженные маркеры, ключ — id маркера (LinkedHashMap сохраняет порядок вставки).
    private val markersById = mutableMapOf<Long, LocalMarkerRecord>()
    // Индекс: space -> список маркеров этого пространства (без дублей id).
    private val markersBySpace = mutableMapOf<String, MutableList<LocalMarkerRecord>>()
    // Неизменяемый снимок пространственной сетки (ключ — space в нижнем регистре).
    @Volatile
    private var spatialIndex: Map<String, SpaceGrid> = emptyMap()

    /** Все загруженные маркеры (копия, консистентный снимок). */
    val allMarkers: StateFlow<List<LocalMarkerRecord>>
        get() = _allMarkers.asStateFlow()
    private val _allMarkers = MutableStateFlow(emptyList<LocalMarkerRecord>())

    /** Количество загруженных маркеров. */
    val size: Int
        get() = lock.withLock { markersById.size }

    /**
     * Заменяет всё хранилище новым набором записей (вызывается после полной синхронизации).
     * Индексы по space и пространственной сетке перестраиваются.
     */
    fun replaceAll(records: List<LocalMarkerRecord>) {
        val snapshot: List<LocalMarkerRecord>
        lock.withLock {
            markersById.clear()
            markersBySpace.clear()
            for (r in records) {
                markersById[r.id] = r
            }
            val byNormalizedSpace = HashMap<String, MutableList<LocalMarkerRecord>>()
            for (r in markersById.values) {
                markersBySpace.getOrPut(r.space) { mutableListOf() }.add(r)
                byNormalizedSpace.getOrPut(normalizeSpace(r.space)) { mutableListOf() }.add(r)
            }
            val nextIndex = HashMap<String, SpaceGrid>(byNormalizedSpace.size)
            for ((normSpace, list) in byNormalizedSpace) {
                buildSpaceGrid(list)?.let { nextIndex[normSpace] = it }
            }
            spatialIndex = nextIndex
            snapshot = toSnapshotUnlocked()
        }
        _allMarkers.value = snapshot
    }

    /**
     * Добавляет или обновляет одну запись (инкрементальное обновление по MD5 чанка).
     * Если маркер с тем же id уже существует в другом space, старый индекс очищается.
     * Повторный upsert с тем же id заменяет старую запись, а не дублирует её.
     */
    fun upsert(record: LocalMarkerRecord) {
        val snapshot: List<LocalMarkerRecord>
        lock.withLock {
            val previous = markersById.put(record.id, record)
            if (previous != null) {
                markersBySpace[previous.space]?.let { list ->
                    list.removeAll { it.id == record.id }
                    if (list.isEmpty()) markersBySpace.remove(previous.space)
                }
            }
            markersBySpace.getOrPut(record.space) { mutableListOf() }.add(record)
            rebuildSpatialForSpacesUnlocked(previous?.space, record.space)
            snapshot = toSnapshotUnlocked()
        }
        _allMarkers.value = snapshot
    }

    /** Удаляет маркер по id. */
    fun remove(id: Long) {
        val snapshot: List<LocalMarkerRecord>
        lock.withLock {
            val removed = markersById.remove(id)
            if (removed != null) {
                markersBySpace[removed.space]?.let { list ->
                    list.removeAll { it.id == id }
                    if (list.isEmpty()) markersBySpace.remove(removed.space)
                }
                rebuildSpatialForSpacesUnlocked(removed.space, null)
            }
            snapshot = toSnapshotUnlocked()
        }
        _allMarkers.value = snapshot
    }

    /**
     * Возвращает маркеры заданного пространства.
     * Пустой список, если пространство неизвестно или не загружено.
     */
    fun markersForSpace(space: String): List<LocalMarkerRecord> {
        return lock.withLock {
            markersBySpace[space]?.toList() ?: emptyList()
        }
    }

    /**
     * Возвращает маркеры пространства [space] (регистронезависимо), попадающие в
     * прямоугольник `[minX..maxX] × [minY..maxY]` (в единицах Kongying), используя
     * пространственную сетку ячеек [CELL_SIZE]×[CELL_SIZE].
     * Читает неизменяемый снимок сетки без захвата лока и без полного перебора мира.
     */
    fun markersInRect(
        space: String,
        minX: Double,
        minY: Double,
        maxX: Double,
        maxY: Double
    ): List<LocalMarkerRecord> {
        if (space.isBlank() || !minX.isFinite() || !minY.isFinite() || !maxX.isFinite() || !maxY.isFinite()) {
            return emptyList()
        }
        val grid = spatialIndex[normalizeSpace(space)] ?: return emptyList()
        val x0 = minOf(minX, maxX)
        val x1 = maxOf(minX, maxX)
        val y0 = minOf(minY, maxY)
        val y1 = maxOf(minY, maxY)

        val rawCx0 = floor(x0 / CELL_SIZE)
        val rawCx1 = floor(x1 / CELL_SIZE)
        val rawCy0 = floor(y0 / CELL_SIZE)
        val rawCy1 = floor(y1 / CELL_SIZE)
        if (rawCx1 < grid.minCx.toDouble() || rawCx0 > grid.maxCx.toDouble() ||
            rawCy1 < grid.minCy.toDouble() || rawCy0 > grid.maxCy.toDouble()
        ) {
            return emptyList()
        }

        val cx0 = rawCx0.coerceIn(grid.minCx.toDouble(), grid.maxCx.toDouble()).toInt()
        val cx1 = rawCx1.coerceIn(grid.minCx.toDouble(), grid.maxCx.toDouble()).toInt()
        val cy0 = rawCy0.coerceIn(grid.minCy.toDouble(), grid.maxCy.toDouble()).toInt()
        val cy1 = rawCy1.coerceIn(grid.minCy.toDouble(), grid.maxCy.toDouble()).toInt()

        val result = ArrayList<LocalMarkerRecord>()
        val spanX = cx1.toLong() - cx0.toLong() + 1L
        val spanY = cy1.toLong() - cy0.toLong() + 1L
        val limit = grid.cells.size.toLong() * 2L
        val iterateByCoords = spanX <= limit && spanY <= (limit / spanX)

        if (iterateByCoords) {
            for (cx in cx0..cx1) {
                for (cy in cy0..cy1) {
                    val bucket = grid.cells[cellKey(cx, cy)] ?: continue
                    for (r in bucket) {
                        if (r.x in x0..x1 && r.y in y0..y1) {
                            result.add(r)
                        }
                    }
                }
            }
        } else {
            for ((key, bucket) in grid.cells) {
                val cx = (key shr 32).toInt()
                val cy = key.toInt()
                if (cx !in cx0..cx1 || cy !in cy0..cy1) continue
                for (r in bucket) {
                    if (r.x in x0..x1 && r.y in y0..y1) {
                        result.add(r)
                    }
                }
            }
        }
        return result
    }

    /** Возвращает маркер по id. */
    fun markerById(id: Long): LocalMarkerRecord? {
        return lock.withLock { markersById[id] }
    }

    /**
     * Поток маркеров заданного пространства.
     * При любой мутации хранилища публикуется новый снимок всем подписчикам через
     * [_allMarkers]; фильтрация по space применяется к каждому снимку.
     */
    fun markersForSpaceFlow(space: String): Flow<List<LocalMarkerRecord>> =
        _allMarkers.map { it.filter { it.space == space } }

    /** Текущий снимок всех маркеров (вызывается только изнутри локета). */
    private fun toSnapshotUnlocked(): List<LocalMarkerRecord> {
        return markersById.values.toList()
    }

    private fun normalizeSpace(space: String): String = space.lowercase(Locale.ROOT)

    private fun cellCoord(value: Double): Int? {
        if (!value.isFinite()) return null
        val scaled = floor(value / CELL_SIZE)
        if (!scaled.isFinite() || scaled < Int.MIN_VALUE.toDouble() || scaled > Int.MAX_VALUE.toDouble()) {
            return null
        }
        return scaled.toInt()
    }

    private fun cellKey(cx: Int, cy: Int): Long =
        (cx.toLong() shl 32) or (cy.toLong() and 0xFFFF_FFFFL)

    private fun buildSpaceGrid(records: Collection<LocalMarkerRecord>): SpaceGrid? {
        if (records.isEmpty()) return null
        val mutableCells = HashMap<Long, MutableList<LocalMarkerRecord>>()
        var minCx = Int.MAX_VALUE
        var maxCx = Int.MIN_VALUE
        var minCy = Int.MAX_VALUE
        var maxCy = Int.MIN_VALUE
        for (record in records) {
            val cx = cellCoord(record.x) ?: continue
            val cy = cellCoord(record.y) ?: continue
            if (cx < minCx) minCx = cx
            if (cx > maxCx) maxCx = cx
            if (cy < minCy) minCy = cy
            if (cy > maxCy) maxCy = cy
            mutableCells.getOrPut(cellKey(cx, cy)) { ArrayList(4) }.add(record)
        }
        if (mutableCells.isEmpty()) return null
        return SpaceGrid(mutableCells, minCx, maxCx, minCy, maxCy)
    }

    private fun rebuildSpatialForSpacesUnlocked(spaceA: String?, spaceB: String?) {
        val affected = HashSet<String>(2)
        spaceA?.let { affected.add(normalizeSpace(it)) }
        spaceB?.let { affected.add(normalizeSpace(it)) }
        if (affected.isEmpty()) return
        val nextIndex = HashMap(spatialIndex)
        for (norm in affected) {
            val matching = ArrayList<LocalMarkerRecord>()
            for ((rawSpace, list) in markersBySpace) {
                if (normalizeSpace(rawSpace) == norm) {
                    matching.addAll(list)
                }
            }
            val grid = buildSpaceGrid(matching)
            if (grid != null) nextIndex[norm] = grid else nextIndex.remove(norm)
        }
        spatialIndex = nextIndex
    }
}
