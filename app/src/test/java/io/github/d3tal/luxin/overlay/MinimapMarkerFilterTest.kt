package io.github.d3tal.luxin.overlay

import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.LocalMarkerRecord
import io.github.d3tal.luxin.tracker.LivePosition
import io.github.d3tal.luxin.tracker.LiveTrackingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MinimapMarkerFilterTest {

    private val defaultRing = RingCalibration(cx = 399.5f, cy = 207.5f, r = 176f)

    private fun marker(
        id: Long,
        x: Double,
        y: Double,
        space: String = "twt702",
        itemId: Long = 100L,
        isUnderground: Boolean = false,
        levels: List<String> = emptyList()
    ) = LocalMarkerRecord(
        id = id,
        title = "M$id",
        x = x,
        y = y,
        itemId = itemId,
        iconId = 1L,
        areaId = 1L,
        space = space,
        isUnderground = isUnderground,
        levels = levels
    )

    private fun minimapState(
        space: String = "twt702",
        x: Double = 1000.0,
        y: Double = 2000.0,
        scale: Double = 0.75,
        layer: String? = "surface_0",
        layerMode: String = "known",
        frameHeight: Int = 1440,
        positionMode: String = "track",
        screenMode: String = "minimap"
    ) = LiveTrackingState(
        enabled = true,
        status = "tracking",
        screenMode = screenMode,
        position = LivePosition(space, x, y, scale),
        positionMode = positionMode,
        layer = layer,
        layerMode = layerMode,
        frameWidth = frameHeight * 3120 / 1440,
        frameHeight = frameHeight
    )

    @Before
    fun clearStore() {
        KongyingMarkerStore.replaceAll(emptyList())
    }

    @Test
    fun `surface layer projects inside markers and excludes underground or out-of-radius`() {
        KongyingMarkerStore.replaceAll(
            listOf(
                marker(1, x = 1040.0, y = 2000.0), // dx=+40u -> +30px (inside)
                marker(2, x = 1000.0, y = 2100.0, isUnderground = true, levels = listOf("UG1")), // underground -> excluded
                marker(3, x = 1300.0, y = 2000.0), // dx=+300u -> +225px > 176px (outside)
                marker(4, x = 1010.0, y = 2000.0, space = "kzsd2") // other space -> excluded
            )
        )

        val result = MinimapMarkerFilter.filterAndProject(
            state = minimapState(layer = "surface_0"),
            calibration = defaultRing,
            displayShortSide = 1440
        )

        assertEquals(1, result.size)
        assertEquals(1L, result[0].record.id)
        assertEquals(30f, result[0].offsetX, 0.05f)
        assertEquals(0f, result[0].offsetY, 0.05f)
        assertEquals(1f, result[0].alpha, 0.01f)
        assertEquals(MinimapLayerMatch.EXACT, result[0].layerMatch)
    }

    @Test
    fun `downscaled capture frame maps cleanly to display pixels`() {
        KongyingMarkerStore.replaceAll(
            listOf(marker(1, x = 1100.0, y = 1960.0)) // dx=+100u, dy=-40u
        )

        // Captured at 720p (half of 1440 display), so tracker reports scale = 0.375 frame_px/unit.
        // Display scale = 0.375 * (1440 / 720) = 0.75 display_px/unit -> (+75px, -30px).
        val result = MinimapMarkerFilter.filterAndProject(
            state = minimapState(scale = 0.375, frameHeight = 720),
            calibration = defaultRing,
            displayShortSide = 1440
        )

        assertEquals(1, result.size)
        assertEquals(75f, result[0].offsetX, 0.05f)
        assertEquals(-30f, result[0].offsetY, 0.05f)
    }

    @Test
    fun `underground layer shows exact matches at full alpha and legacy generic underground dimmed`() {
        KongyingMarkerStore.replaceAll(
            listOf(
                marker(1, x = 1020.0, y = 2000.0, isUnderground = true, levels = listOf("CH_UG1")),
                marker(2, x = 1040.0, y = 2000.0, isUnderground = true, levels = emptyList()), // legacy generic
                marker(3, x = 1030.0, y = 2000.0, isUnderground = true, levels = listOf("CH_UG2")), // other floor
                marker(4, x = 1010.0, y = 2000.0, isUnderground = false, levels = emptyList()) // surface
            )
        )

        val result = MinimapMarkerFilter.filterAndProject(
            state = minimapState(layer = "CH_UG1"),
            calibration = defaultRing,
            displayShortSide = 1440
        )

        assertEquals(2, result.size)
        assertEquals(1L, result[0].record.id)
        assertEquals(MinimapLayerMatch.EXACT, result[0].layerMatch)
        assertEquals(1f, result[0].alpha, 0.01f)

        assertEquals(2L, result[1].record.id)
        assertEquals(MinimapLayerMatch.GENERIC_UNDERGROUND, result[1].layerMatch)
        assertEquals(MinimapMarkerFilter.GENERIC_UNDERGROUND_ALPHA, result[1].alpha, 0.01f)
    }

    @Test
    fun `rim fade attenuates markers smoothly between fade start and ring radius`() {
        assertEquals(1f, MinimapMarkerFilter.edgeFadeAlpha(0f), 1e-5f)
        assertEquals(1f, MinimapMarkerFilter.edgeFadeAlpha(MinimapMarkerFilter.FADE_START_RATIO), 1e-5f)
        val mid = (MinimapMarkerFilter.FADE_START_RATIO + 1f) / 2f
        val midAlpha = MinimapMarkerFilter.edgeFadeAlpha(mid)
        assertTrue("mid fade should be strictly between 0 and 1, got $midAlpha", midAlpha in 0.4f..0.6f)
        assertEquals(0f, MinimapMarkerFilter.edgeFadeAlpha(1f), 1e-5f)
        assertEquals(0f, MinimapMarkerFilter.edgeFadeAlpha(1.2f), 1e-5f)
    }

    @Test
    fun `fail-closed returns empty when floor unknown or screen is not minimap`() {
        KongyingMarkerStore.replaceAll(listOf(marker(1, x = 1000.0, y = 2000.0)))

        assertTrue(
            MinimapMarkerFilter.filterAndProject(
                state = minimapState(layer = null, layerMode = "unknown"),
                calibration = defaultRing,
                displayShortSide = 1440
            ).isEmpty()
        )
        assertTrue(
            MinimapMarkerFilter.filterAndProject(
                state = minimapState(screenMode = "big_map"),
                calibration = defaultRing,
                displayShortSide = 1440
            ).isEmpty()
        )
    }

    @Test
    fun `allowedItemIds and maxMarkers keep closest matching markers`() {
        KongyingMarkerStore.replaceAll(
            listOf(
                marker(1, x = 1120.0, y = 2000.0, itemId = 10L),
                marker(2, x = 1010.0, y = 2000.0, itemId = 10L),
                marker(3, x = 1005.0, y = 2000.0, itemId = 99L), // filtered out by allowedItemIds
                marker(4, x = 1050.0, y = 2000.0, itemId = 10L)
            )
        )

        val result = MinimapMarkerFilter.filterAndProject(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            allowedItemIds = setOf(10L),
            maxMarkers = 2
        )

        assertEquals(listOf(2L, 4L), result.map { it.record.id })
    }

    @Test
    fun `hidden markers are excluded and collected markers follow showCollectedDimmed`() {
        KongyingMarkerStore.replaceAll(
            listOf(
                marker(1, x = 1010.0, y = 2000.0), // normal
                marker(2, x = 1020.0, y = 2000.0), // collected
                marker(3, x = 1030.0, y = 2000.0)  // hidden
            )
        )

        val defaultVisible = MinimapMarkerFilter.filterAndProject(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            collectedMarkerIds = setOf(2L),
            hiddenMarkerIds = setOf(3L),
            showCollectedDimmed = false
        )
        assertEquals(listOf(1L), defaultVisible.map { it.record.id })

        val withDimmed = MinimapMarkerFilter.filterAndProject(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            collectedMarkerIds = setOf(2L),
            hiddenMarkerIds = setOf(3L),
            showCollectedDimmed = true
        )
        assertEquals(listOf(1L, 2L), withDimmed.map { it.record.id })
        assertTrue(withDimmed[1].isCollected)
        assertEquals(MinimapMarkerFilter.COLLECTED_DIM_ALPHA, withDimmed[1].alpha, 0.01f)
    }
}
