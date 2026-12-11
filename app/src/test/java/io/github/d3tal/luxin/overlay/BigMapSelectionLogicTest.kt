package io.github.d3tal.luxin.overlay

import io.github.d3tal.luxin.data.LocalMarkerRecord
import io.github.d3tal.luxin.tracker.BigMapGeometry
import io.github.d3tal.luxin.tracker.BigMapMarkerWithLayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BigMapSelectionLogicTest {

    private fun geometry(clipRightPx: Int? = null) = BigMapGeometry(
        space = "twt702",
        reference = "surface_0",
        matrix = listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0),
        frameWidth = 2340,
        frameHeight = 1080,
        timestampSeconds = 1.0,
        inliers = 50,
        matches = 60,
        errorPx = 0.5,
        support = 0.5,
        version = 2,
        clipRightPx = clipRightPx
    )

    private fun markerWithLayer(
        id: Long,
        x: Double,
        y: Double,
        selected: Boolean = true
    ) = BigMapMarkerWithLayer(
        record = LocalMarkerRecord(
            id = id,
            title = "M$id",
            x = x,
            y = y,
            itemId = 100L,
            iconId = 6L,
            areaId = 5L,
            space = "twt702",
            isUnderground = !selected,
            levels = emptyList()
        ),
        isSelectedLayer = selected
    )

    @Test
    fun `pickNearest selects closest pin within tap radius and returns null outside radius`() {
        val geom = geometry()
        val markers = listOf(
            markerWithLayer(1L, 500.0, 400.0),
            markerWithLayer(2L, 620.0, 400.0)
        )

        val picked = BigMapMarkerPicker.pickNearest(
            tapX = 515f,
            tapY = 390f,
            markers = markers,
            geometry = geom,
            displayWidth = 2340,
            displayHeight = 1080,
            maxRadiusPx = 60f,
            pinHeightPx = 40f
        )
        assertNotNull(picked)
        assertEquals(1L, picked!!.marker.record.id)

        val miss = BigMapMarkerPicker.pickNearest(
            tapX = 1200f,
            tapY = 900f,
            markers = markers,
            geometry = geom,
            displayWidth = 2340,
            displayHeight = 1080,
            maxRadiusPx = 60f
        )
        assertNull(miss)
    }

    @Test
    fun `pickNearest prefers active-floor pin when markers overlap across floors`() {
        val geom = geometry()
        val markers = listOf(
            markerWithLayer(1L, 500.0, 400.0, selected = false),
            markerWithLayer(2L, 504.0, 400.0, selected = true)
        )

        val picked = BigMapMarkerPicker.pickNearest(
            tapX = 500f,
            tapY = 400f,
            markers = markers,
            geometry = geom,
            displayWidth = 2340,
            displayHeight = 1080,
            maxRadiusPx = 50f,
            selectedFloorBiasPx = 12f
        )
        assertNotNull(picked)
        assertEquals(2L, picked!!.marker.record.id)
    }

    @Test
    fun `pickNearest ignores markers clipped behind right game panel`() {
        val geom = geometry(clipRightPx = 1600)
        val markers = listOf(markerWithLayer(1L, 1800.0, 500.0, selected = true))

        val picked = BigMapMarkerPicker.pickNearest(
            tapX = 1800f,
            tapY = 500f,
            markers = markers,
            geometry = geom,
            displayWidth = 2340,
            displayHeight = 1080,
            maxRadiusPx = 80f
        )
        assertNull(picked)
    }

    @Test
    fun `computePopupOffset places above marker when room permits and flips below near top`() {
        val above = MarkerCardPositioner.computePopupOffset(
            anchorX = 1000f,
            anchorY = 600f,
            cardWidthPx = 400f,
            cardHeightPx = 220f,
            screenWidthPx = 2340f,
            screenHeightPx = 1080f,
            marginPx = 24f,
            pinOffsetPx = 40f,
            topSafeInsetPx = 100f,
            rightSafeInsetPx = 180f
        )
        assertTrue(above.placedAbove)
        assertEquals(800f, above.x, 0.5f)
        assertEquals(340f, above.y, 0.5f)

        val below = MarkerCardPositioner.computePopupOffset(
            anchorX = 1000f,
            anchorY = 180f,
            cardWidthPx = 400f,
            cardHeightPx = 220f,
            screenWidthPx = 2340f,
            screenHeightPx = 1080f,
            marginPx = 24f,
            pinOffsetPx = 40f,
            topSafeInsetPx = 100f,
            rightSafeInsetPx = 180f
        )
        assertFalse(below.placedAbove)
        assertEquals(204f, below.y, 0.5f)
    }

    @Test
    fun `computePopupOffset shifts left to avoid right floor column and right to avoid left edge`() {
        val nearRight = MarkerCardPositioner.computePopupOffset(
            anchorX = 2200f,
            anchorY = 600f,
            cardWidthPx = 400f,
            cardHeightPx = 220f,
            screenWidthPx = 2340f,
            screenHeightPx = 1080f,
            marginPx = 24f,
            pinOffsetPx = 40f,
            topSafeInsetPx = 100f,
            rightSafeInsetPx = 180f
        )
        // Right edge of card must not exceed 2340 - 180 - 24 = 2136
        assertTrue(nearRight.x + 400f <= 2136.5f)

        val nearLeft = MarkerCardPositioner.computePopupOffset(
            anchorX = 40f,
            anchorY = 600f,
            cardWidthPx = 400f,
            cardHeightPx = 220f,
            screenWidthPx = 2340f,
            screenHeightPx = 1080f,
            marginPx = 24f,
            pinOffsetPx = 40f
        )
        assertEquals(24f, nearLeft.x, 0.5f)
    }
}
