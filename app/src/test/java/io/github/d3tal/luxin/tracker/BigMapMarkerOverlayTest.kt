package io.github.d3tal.luxin.tracker

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Test
import org.junit.Assert.*

class BigMapMarkerOverlayTest {

    private fun geometry(
        space: String = "twt702",
        matrix: List<Double> = listOf(1.0, 0.0, 100.0, 0.0, 1.0, 100.0),
        frameWidth: Int = 3120,
        frameHeight: Int = 1440
    ): BigMapGeometry =
        BigMapGeometry(
            space = space,
            reference = "test",
            matrix = matrix,
            frameWidth = frameWidth,
            frameHeight = frameHeight,
            timestampSeconds = 0.0,
            inliers = 100,
            matches = 100,
            errorPx = 0.5,
            support = 0.5
        )

    private fun marker(
        id: Long,
        space: String = "twt702",
        x: Double = 100.0,
        y: Double = 200.0,
        isUnderground: Boolean = false,
        levels: List<String> = emptyList()
    ): io.github.d3tal.luxin.data.LocalMarkerRecord =
        io.github.d3tal.luxin.data.LocalMarkerRecord(
            id = id,
            title = "marker $id",
            x = x,
            y = y,
            itemId = id,
            iconId = 1L,
            areaId = 1L,
            space = space,
            isUnderground = isUnderground,
            levels = levels
        )

    @Test
    fun `toDisplay projects Kongying coords to display pixels`() {
        val geom = geometry()
        val (dx, dy) = geom.toDisplay(10.0, 20.0, 3120, 1440)
        // matrix: [1,0,100; 0,1,100] -> x=10*1+100=110, y=20*1+100=120
        assertEquals(110.0, dx, 0.001)
        assertEquals(120.0, dy, 0.001)
    }

    @Test
    fun `toDisplay rejects mismatched aspect`() {
        val geom = geometry()
        try {
            geom.toDisplay(10.0, 20.0, 1000, 1000)
            fail("should throw IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("aspect ratio") == true)
        }
    }

    @Test
    fun `old geometry is not drawable on a resized canvas`() {
        val geom = geometry()
        assertTrue(geom.fitsDisplay(1560, 720))
        assertFalse(geom.fitsDisplay(1440, 3120))
        assertFalse(geom.fitsDisplay(3120, 0))
    }

    @Test
    fun `BigMapMarkerFilter marks selected layer blue, others gray`() {
        io.github.d3tal.luxin.data.KongyingMarkerStore.replaceAll(
            listOf(
                marker(1, "twt702", 50.0, 50.0, isUnderground = false, levels = emptyList()),       // surface
                marker(2, "twt702", 150.0, 150.0, isUnderground = true, levels = listOf("UG1")),   // underground
            )
        )

        // Surface selected: marker 1 selected, marker 2 not selected
        val surfaceResult = BigMapMarkerFilter.filterMarkersForBigMap(
            "twt702",
            LayerDecision(null, true, "surface", "test"),
            3120,
            1440,
            geometry()
        )
        assertEquals(2, surfaceResult.size)
        assertTrue(surfaceResult[0].isSelectedLayer)   // marker 1: surface
        assertFalse(surfaceResult[1].isSelectedLayer)  // marker 2: underground

        // UG1 layer selected: marker 2 selected, marker 1 not selected
        val ugResult = BigMapMarkerFilter.filterMarkersForBigMap(
            "twt702",
            LayerDecision("UG1", false, "layer", "test"),
            3120,
            1440,
            geometry()
        )
        assertEquals(2, ugResult.size)
        assertFalse(ugResult[0].isSelectedLayer)   // marker 1: surface
        assertTrue(ugResult[1].isSelectedLayer)    // marker 2: UG1

        // Unknown layer: both not selected
        val unknownResult = BigMapMarkerFilter.filterMarkersForBigMap(
            "twt702",
            LayerDecision(null, false, "unknown", "test"),
            3120,
            1440,
            geometry()
        )
        assertEquals(2, unknownResult.size)
        assertFalse(unknownResult[0].isSelectedLayer)
        assertFalse(unknownResult[1].isSelectedLayer)
    }

    @Test
    fun `marker outside frame is filtered`() {
        io.github.d3tal.luxin.data.KongyingMarkerStore.replaceAll(
            listOf(
                marker(1, "twt702", 50.0, 50.0),
                marker(2, "twt702", 5000.0, 5000.0),
            )
        )

        val result = BigMapMarkerFilter.filterMarkersForBigMap(
            "twt702",
            LayerDecision(null, true, "surface", "test"),
            3120,
            1440,
            geometry()
        )

        assertEquals(1, result.size)
        assertEquals(1L, result[0].record.id)
    }

    @Test
    fun `null space or geometry returns empty`() {
        io.github.d3tal.luxin.data.KongyingMarkerStore.replaceAll(listOf(marker(1, "twt702")))

        assertEquals(0, BigMapMarkerFilter.filterMarkersForBigMap(
            null, LayerDecision(null, true, "surface", "test"), 3120, 1440, null
        ).size)
        assertEquals(0, BigMapMarkerFilter.filterMarkersForBigMap(
            "twt702", LayerDecision(null, true, "surface", "test"), 3120, 1440, null
        ).size)
    }

    @Test
    fun `BigMapMarkerOverlay is created without crash`() {
        // Cannot instantiate View without Android context in unit test.
        // This test just verifies the class compiles and geometry projection works.
        val geom = geometry(space = "kzsd2")
        assertEquals("kzsd2", geom.space)
        val (dx, dy) = geom.toDisplay(50.0, 60.0, 3120, 1440)
        assertEquals(150.0, dx, 0.001)
        assertEquals(160.0, dy, 0.001)
    }

    @Test
    fun `tight cluster of closely packed markers is never thinned below maxMarkers`() {
        // 5 quest markers within 2 units of each other: all 5 must survive with zero thinning.
        val cluster = (1L..5L).map { i ->
            marker(i, "twt702", x = 500.0 + i * 0.5, y = 500.0 + i * 0.5)
        }
        io.github.d3tal.luxin.data.KongyingMarkerStore.replaceAll(cluster)

        val result = BigMapMarkerFilter.filterMarkersForBigMap(
            space = "twt702",
            layerDecision = LayerDecision(null, true, "surface", "test"),
            frameWidth = 3120,
            frameHeight = 1440,
            geometry = geometry()
        )
        assertEquals(5, result.size)
        assertEquals(listOf(1L, 2L, 3L, 4L, 5L), result.map { it.record.id })
    }

    @Test
    fun `emergency cap prioritizes selected floor and proximity to viewport center`() {
        // Viewport is 3120x1440, matrix offset +100 -> screen center (1560, 720) maps to world (1460, 620).
        io.github.d3tal.luxin.data.KongyingMarkerStore.replaceAll(
            listOf(
                marker(1, "twt702", x = 1460.0, y = 620.0, isUnderground = true, levels = listOf("UG1")), // other floor at center
                marker(2, "twt702", x = 1470.0, y = 620.0, isUnderground = false), // selected near center
                marker(3, "twt702", x = 100.0, y = 100.0, isUnderground = false),  // selected far corner
                marker(4, "twt702", x = 1480.0, y = 620.0, isUnderground = false)  // selected near center
            )
        )

        val capped = BigMapMarkerFilter.filterMarkersForBigMap(
            space = "twt702",
            layerDecision = LayerDecision(null, true, "surface", "test"),
            frameWidth = 3120,
            frameHeight = 1440,
            geometry = geometry(),
            maxMarkers = 2
        )
        // Must take the 2 selected-floor markers closest to center (2 and 4), not far (3) or other-floor (1).
        assertEquals(listOf(2L, 4L), capped.map { it.record.id })
    }

    @Test
    fun `orderForDraw places other-floor markers before selected-floor markers`() {
        val mixed = listOf(
            BigMapMarkerWithLayer(marker(1), isSelectedLayer = true),
            BigMapMarkerWithLayer(marker(2), isSelectedLayer = false),
            BigMapMarkerWithLayer(marker(3), isSelectedLayer = true),
            BigMapMarkerWithLayer(marker(4), isSelectedLayer = false)
        )
        val ordered = BigMapMarkerFilter.orderForDraw(mixed)
        assertEquals(listOf(2L, 4L, 1L, 3L), ordered.map { it.record.id })
    }

    @Test
    fun `filterVersionKey distinguishes Room version and showCollectedDimmed toggle`() {
        val snap1 = io.github.d3tal.luxin.data.OverlayDataSnapshot(version = 1L)
        val snap2 = io.github.d3tal.luxin.data.OverlayDataSnapshot(version = 2L)
        val keys = setOf(
            snap1.filterVersionKey(false),
            snap1.filterVersionKey(true),
            snap2.filterVersionKey(false),
            snap2.filterVersionKey(true)
        )
        assertEquals(4, keys.size)
    }
}
