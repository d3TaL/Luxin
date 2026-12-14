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

    @Test
    fun `direction indicators prioritize exact floor nearest uncollected markers and cover rim zone`() {
        // scale=0.75, r=176 -> 1x radius = 234.67 units
        KongyingMarkerStore.replaceAll(
            listOf(
                marker(1, x = 1050.0, y = 2000.0), // inside cleanly (ratio ~0.21) -> NO direction arrow
                marker(2, x = 1220.0, y = 2000.0), // faded rim (dx=+220u -> +165px, ratio ~0.94 >= 0.88) -> arrow East (0 rad)
                marker(3, x = 1000.0, y = 1600.0), // outside North (dy=-400u -> -300px, ratio ~1.70) -> arrow North (-pi/2)
                marker(4, x = 700.0, y = 2000.0, isUnderground = true, levels = listOf("UG_OTHER")), // wrong floor -> excluded
                marker(5, x = 1000.0, y = 2300.0), // collected South -> excluded even with showCollectedDimmed
                marker(6, x = 600.0, y = 2000.0), // outside West (ratio ~1.70)
                marker(7, x = 2000.0, y = 2000.0)  // far East (~4.26x) -> capped beyond top 3
            )
        )

        val proj = MinimapMarkerFilter.projectOverlay(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            collectedMarkerIds = setOf(5L),
            showCollectedDimmed = true,
            includeDirections = true,
            maxIndicators = 3
        )

        assertEquals(listOf(2L, 3L, 6L), proj.directionIndicators.map { it.record.id })
        assertTrue(proj.directionIndicators[0].isPrimaryTarget)
        assertEquals(0f, proj.directionIndicators[0].angleRad, 0.02f)
        assertEquals((-kotlin.math.PI / 2.0).toFloat(), proj.directionIndicators[1].angleRad, 0.02f)
        assertEquals(false, proj.directionIndicators[1].isPrimaryTarget)
        assertTrue(proj.directionIndicators[0].alpha > proj.directionIndicators[1].alpha)
    }

    @Test
    fun `quick collect dynamically switches to nearest marker, lists neighbors and respects manual neighbor selection`() {
        // scale=0.75, r=176
        KongyingMarkerStore.replaceAll(
            listOf(
                marker(10, x = 1045.0, y = 2000.0), // +33.75px / 176 = 0.192R
                marker(11, x = 1030.0, y = 2000.0), // +22.50px / 176 = 0.128R (clearly closer by 0.064R)
                marker(12, x = 1080.0, y = 2000.0)  // +60.00px / 176 = 0.341R (outside enter)
            )
        )

        // Fresh lock picks closest inside ENTER_RATIO (marker 11) and lists both nearby neighbors
        val initial = MinimapMarkerFilter.projectOverlay(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            previousQuickCollectId = null
        )
        assertEquals(11L, initial.quickCollectTarget?.record?.id)
        assertEquals(listOf(11L, 10L), initial.nearbyQuickCollectCandidates.map { it.record.id })

        // Dynamic nearest switching: even if previous target was 10, walking closer to 11 switches immediately!
        val switched = MinimapMarkerFilter.projectOverlay(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            previousQuickCollectId = 10L
        )
        assertEquals(11L, switched.quickCollectTarget?.record?.id)

        // Explicit manual neighbor pick keeps marker 10 selected even while 11 is closer
        val manual = MinimapMarkerFilter.projectOverlay(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            previousQuickCollectId = 11L,
            manualQuickCollectId = 10L
        )
        assertEquals(10L, manual.quickCollectTarget?.record?.id)

        // Once both 10 and 11 are collected, 12 (outside ENTER_RATIO) does not trigger popup
        val afterCollect = MinimapMarkerFilter.projectOverlay(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            collectedMarkerIds = setOf(10L, 11L),
            previousQuickCollectId = null
        )
        assertEquals(null, afterCollect.quickCollectTarget)
        assertTrue(afterCollect.nearbyQuickCollectCandidates.isEmpty())
    }

    @Test
    fun `quick collect window positioner places beside minimap and flips when near right edge`() {
        val leftRing = RingCalibration(cx = 400f, cy = 208f, r = 176f)
        val (rx, ry) = QuickCollectWindowPositioner.computePositionPx(
            calibration = leftRing,
            screenWidth = 3120,
            screenHeight = 1440,
            pillWidthPx = 600,
            pillHeightPx = 140,
            gapPx = 30,
            marginPx = 36
        )
        assertTrue("Expected right of minimap: x=$rx", rx >= (leftRing.cx + leftRing.r).toInt())
        assertTrue("Expected within screen height: y=$ry", ry in 36..1264)

        val rightRing = RingCalibration(cx = 2900f, cy = 208f, r = 176f)
        val rightPlacement = QuickCollectWindowPositioner.computePlacementPx(
            calibration = rightRing,
            screenWidth = 3120,
            screenHeight = 1440,
            windowWidthPx = 600,
            windowHeightPx = 140,
            gapPx = 30,
            marginPx = 36
        )
        assertTrue("Expected flipped to left of minimap: x=${rightPlacement.x}", rightPlacement.x + 600 <= (rightRing.cx - rightRing.r).toInt())
        assertTrue("Expected expandToLeft=true near right edge", rightPlacement.expandToLeft)

        val leftPlacement = QuickCollectWindowPositioner.computePlacementPx(
            calibration = leftRing,
            screenWidth = 3120,
            screenHeight = 1440,
            windowWidthPx = 1400,
            windowHeightPx = 380,
            gapPx = 30,
            marginPx = 36
        )
        assertEquals(false, leftPlacement.expandToLeft)
    }

    @Test
    fun `pinned quick collect target stays locked up to minimap rim and resists closer challengers while hint is open`() {
        // scale=0.75, r=176 -> 1.0R = 234.67u
        KongyingMarkerStore.replaceAll(
            listOf(
                marker(20, x = 1180.0, y = 2000.0), // +135px / 176 = 0.767R (between 0.36R and 1.0R)
                marker(21, x = 1010.0, y = 2000.0)  // +7.5px / 176 = 0.043R (right on top of player)
            )
        )

        // When hint is NOT pinned, 20 at 0.767R is dropped and 21 takes over
        val unpinned = MinimapMarkerFilter.projectOverlay(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            previousQuickCollectId = 20L,
            pinQuickCollectTarget = false
        )
        assertEquals(21L, unpinned.quickCollectTarget?.record?.id)

        // When hint IS open (pinned), 20 stays locked at 0.767R even though 21 is right beside the player
        val pinned = MinimapMarkerFilter.projectOverlay(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            previousQuickCollectId = 20L,
            pinQuickCollectTarget = true
        )
        assertEquals(20L, pinned.quickCollectTarget?.record?.id)

        // Once 20 leaves the minimap ring (> 1.0R), pin releases cleanly
        KongyingMarkerStore.replaceAll(
            listOf(marker(20, x = 1300.0, y = 2000.0)) // +225px > 176px (> 1.0R)
        )
        val escaped = MinimapMarkerFilter.projectOverlay(
            state = minimapState(),
            calibration = defaultRing,
            displayShortSide = 1440,
            previousQuickCollectId = 20L,
            pinQuickCollectTarget = true
        )
        assertEquals(null, escaped.quickCollectTarget)
    }
}
