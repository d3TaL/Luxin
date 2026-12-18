package io.github.d3tal.luxin.ui.map

import java.util.Locale

/**
 * Tile-set definition for one Kongying Tavern map space (see `research/kongying.md` §5).
 *
 * All tile sets provide 4 native zoom levels `z = 10..13` with 256×256 px tiles.
 * At `z = 13`, 1 px equals 1 canonical Kongying marker coordinate unit (x right, y down).
 *
 * [paddedOffsetX] / [paddedOffsetY] align the mosaic origin down to an exact multiple of
 * [MIN_ZOOM_TILE_SPAN] (2048 px, one `z = 10` tile) so every MapCompose pyramid level
 * (`zoomLvl = 0..3`) maps to exact integer Kongying tile indices without half-tile drift
 * (needed for `twt702` whose raw `tilesOffsetX = -17408` is `-8.5 × 2048`).
 */
data class KongyingMapSpace(
    val code: String,
    val displayName: String,
    val centerX: Double,
    val centerY: Double,
    val rawWidth: Int,
    val rawHeight: Int,
    val tilesOffsetX: Int = 0,
    val tilesOffsetY: Int = 0,
    val extension: String = "png",
    val defaultCenterX: Double = 0.0,
    val defaultCenterY: Double = 0.0,
    val defaultScale: Float = 0.25f,
    val isEvent: Boolean = false
) {
    val paddedOffsetX: Int = Math.floorDiv(tilesOffsetX, MIN_ZOOM_TILE_SPAN) * MIN_ZOOM_TILE_SPAN
    val paddedOffsetY: Int = Math.floorDiv(tilesOffsetY, MIN_ZOOM_TILE_SPAN) * MIN_ZOOM_TILE_SPAN

    /** Mosaic width in `z = 13` pixels passed to MapCompose `MapState.fullWidth`. */
    val fullWidth: Int = rawWidth + (tilesOffsetX - paddedOffsetX)

    /** Mosaic height in `z = 13` pixels passed to MapCompose `MapState.fullHeight`. */
    val fullHeight: Int = rawHeight + (tilesOffsetY - paddedOffsetY)

    /** Marker coordinate (mx, my) → mosaic pixel coordinate at `z = 13`. */
    fun markerToMosaicX(mx: Double): Double = mx + centerX - paddedOffsetX
    fun markerToMosaicY(my: Double): Double = my + centerY - paddedOffsetY

    /** Marker coordinate (mx, my) → normalized MapCompose coordinate in `[0, 1]`. */
    fun markerToNormalizedX(mx: Double): Double = markerToMosaicX(mx) / fullWidth.toDouble()
    fun markerToNormalizedY(my: Double): Double = markerToMosaicY(my) / fullHeight.toDouble()

    /** Normalized MapCompose coordinate in `[0, 1]` → canonical marker coordinate. */
    fun normalizedToMarkerX(nx: Double): Double = nx * fullWidth.toDouble() + paddedOffsetX - centerX
    fun normalizedToMarkerY(ny: Double): Double = ny * fullHeight.toDouble() + paddedOffsetY - centerY

    /**
     * Converts a MapCompose tile `(zoomLvl, col, row)` (`zoomLvl` ∈ `0..3`) to the Kongying
     * tile triple `(z, kx, ky)` (`z` ∈ `10..13`).
     */
    fun tileToKongying(zoomLvl: Int, col: Int, row: Int): KongyingTileCoord {
        val clamped = zoomLvl.coerceIn(0, LEVEL_COUNT - 1)
        val z = MIN_ZOOM + clamped
        val scaleFactor = 1 shl (MAX_ZOOM - z)
        val tileSpan = TILE_SIZE * scaleFactor
        val kx = col + (paddedOffsetX / tileSpan)
        val ky = row + (paddedOffsetY / tileSpan)
        return KongyingTileCoord(z = z, x = kx, y = ky)
    }

    fun tileUrl(coord: KongyingTileCoord): String =
        "$TILE_BASE_URL/tiles_$code/${coord.z}/${coord.x}_${coord.y}.$extension"

    companion object {
        const val TILE_BASE_URL = "https://assets.yuanshen.site"
        const val TILE_SIZE = 256
        const val MIN_ZOOM = 10
        const val MAX_ZOOM = 13
        const val LEVEL_COUNT = MAX_ZOOM - MIN_ZOOM + 1 // 4
        const val MIN_ZOOM_TILE_SPAN = TILE_SIZE shl (MAX_ZOOM - MIN_ZOOM) // 2048
    }
}

data class KongyingTileCoord(
    val z: Int,
    val x: Int,
    val y: Int
)

object KongyingMapSpaces {
    val TEYVAT = KongyingMapSpace(
        code = "twt702",
        displayName = "Тейват",
        centerX = 3568.0,
        centerY = 6969.0,
        rawWidth = 30370,
        rawHeight = 26624,
        tilesOffsetX = -17408,
        tilesOffsetY = -10240,
        extension = "png",
        defaultCenterX = 0.0,
        defaultCenterY = 0.0,
        defaultScale = 0.16f
    )

    val ALL: List<KongyingMapSpace> = listOf(
        TEYVAT,
        KongyingMapSpace(
            code = "cyjy",
            displayName = "Разлом: подземные шахты",
            centerX = 3568.0,
            centerY = 6286.0,
            rawWidth = 12288,
            rawHeight = 12288,
            defaultCenterX = 1600.0,
            defaultCenterY = -600.0,
            defaultScale = 0.25f
        ),
        KongyingMapSpace(
            code = "yxg",
            displayName = "Энканомия",
            centerX = 3568.0,
            centerY = 6286.0,
            rawWidth = 12288,
            rawHeight = 12288,
            defaultCenterX = 2500.0,
            defaultCenterY = 500.0,
            defaultScale = 0.25f
        ),
        KongyingMapSpace(
            code = "jrzh",
            displayName = "Море древности",
            centerX = 3568.0,
            centerY = 6286.0,
            rawWidth = 12288,
            rawHeight = 12288,
            defaultCenterX = -1650.0,
            defaultCenterY = -4300.0,
            defaultScale = 0.35f
        ),
        KongyingMapSpace(
            code = "ygss",
            displayName = "Древняя священная гора",
            centerX = 3568.0,
            centerY = 6286.0,
            rawWidth = 12288,
            rawHeight = 12288,
            defaultCenterX = 800.0,
            defaultCenterY = -2600.0,
            defaultScale = 0.35f
        ),
        KongyingMapSpace(
            code = "moon2",
            displayName = "Серебряная луна",
            centerX = 3568.0,
            centerY = 6286.0,
            rawWidth = 17408,
            rawHeight = 9216,
            defaultCenterX = 6400.0,
            defaultCenterY = -1900.0,
            defaultScale = 0.22f
        ),
        KongyingMapSpace(
            code = "kzsd2",
            displayName = "Храм пространства",
            centerX = 3568.0,
            centerY = 6286.0,
            rawWidth = 12288,
            rawHeight = 12288,
            defaultCenterX = -500.0,
            defaultCenterY = -3550.0,
            defaultScale = 0.32f
        ),
        KongyingMapSpace(
            code = "xmlk",
            displayName = "Симуланка (4.8)",
            centerX = 3568.0,
            centerY = 6286.0,
            rawWidth = 12288,
            rawHeight = 12288,
            defaultCenterX = 450.0,
            defaultCenterY = -3200.0,
            defaultScale = 0.30f,
            isEvent = true
        ),
        KongyingMapSpace(
            code = "lxsj",
            displayName = "Мираж Велуриям (3.8)",
            centerX = 3568.0,
            centerY = 6286.0,
            rawWidth = 12288,
            rawHeight = 12288,
            defaultCenterX = 2600.0,
            defaultCenterY = 200.0,
            defaultScale = 0.28f,
            isEvent = true
        ),
        KongyingMapSpace(
            code = "qd28",
            displayName = "Архипелаг Золотого Яблока (2.8)",
            centerX = 3568.0,
            centerY = 6286.0,
            rawWidth = 8192,
            rawHeight = 8192,
            defaultCenterX = 500.0,
            defaultCenterY = -2700.0,
            defaultScale = 0.30f,
            isEvent = true
        ),
        KongyingMapSpace(
            code = "qd1",
            displayName = "Архипелаг Золотого Яблока (1.6)",
            centerX = 3568.0,
            centerY = 6286.0,
            rawWidth = 8192,
            rawHeight = 8192,
            extension = "jpg",
            defaultCenterX = 600.0,
            defaultCenterY = -2190.0,
            defaultScale = 0.30f,
            isEvent = true
        )
    )

    val MAIN: List<KongyingMapSpace> = ALL.filterNot { it.isEvent }
    val EVENT: List<KongyingMapSpace> = ALL.filter { it.isEvent }

    private val byCode: Map<String, KongyingMapSpace> =
        ALL.associateBy { it.code.lowercase(Locale.ROOT) }

    fun findByCode(code: String?): KongyingMapSpace? =
        code?.lowercase(Locale.ROOT)?.let { byCode[it] }
}
