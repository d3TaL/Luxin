package io.github.d3tal.luxin.overlay

import io.github.d3tal.luxin.tracker.BigMapGeometry
import io.github.d3tal.luxin.tracker.LayerDecision
import io.github.d3tal.luxin.tracker.LivePosition
import io.github.d3tal.luxin.tracker.LiveTrackingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayStateMachineTest {

    private fun sampleGeometry(space: String = "twt702") = BigMapGeometry(
        space = space,
        reference = "surface_0",
        matrix = listOf(1.0, 0.0, 100.0, 0.0, 1.0, 100.0),
        frameWidth = 3120,
        frameHeight = 1440,
        timestampSeconds = 1.0,
        inliers = 60,
        matches = 80,
        errorPx = 0.7,
        support = 0.65
    )

    @Test
    fun `disabled tracker maps to HIDDEN and OFF`() {
        val ui = OverlayStateMachine.reduce(
            live = LiveTrackingState(enabled = false, status = "off"),
            preferences = OverlayPreferences(),
            activePanel = ActiveOverlayPanel.NONE
        )
        assertEquals(OverlayScreenMode.HIDDEN, ui.screenMode)
        assertEquals(TrackingQuality.OFF, ui.quality)
        assertFalse(ui.shouldShowMinimapMarkers)
        assertFalse(ui.shouldShowBigMapMarkers)
    }

    @Test
    fun `error state maps to HIDDEN and ERROR`() {
        val ui = OverlayStateMachine.reduce(
            live = LiveTrackingState(enabled = false, status = "error", message = "Нет пака"),
            preferences = OverlayPreferences(),
            activePanel = ActiveOverlayPanel.NONE
        )
        assertEquals(OverlayScreenMode.HIDDEN, ui.screenMode)
        assertEquals(TrackingQuality.ERROR, ui.quality)
        assertEquals("Нет пака", ui.statusDetail)
    }

    @Test
    fun `minimap with confirmed position and known surface allows markers`() {
        val live = LiveTrackingState(
            enabled = true,
            status = "tracking",
            screenMode = "minimap",
            position = LivePosition("twt702", 1000.0, -500.0, 0.75),
            positionMode = "track",
            layer = "surface_0",
            layerMode = "known",
            frameWidth = 3120,
            frameHeight = 1440
        )
        val ui = OverlayStateMachine.reduce(live, OverlayPreferences(), ActiveOverlayPanel.NONE)
        assertEquals(OverlayScreenMode.MINIMAP, ui.screenMode)
        assertEquals(TrackingQuality.TRACKING, ui.quality)
        assertTrue(ui.shouldShowMinimapMarkers)
        assertFalse(ui.shouldShowBigMapMarkers)
        assertTrue(ui.statusHeadline.contains("Поверхность"))
        assertEquals("Тейват", ui.statusDetail)
    }

    @Test
    fun `minimap with position but unknown floor stays UNCERTAIN and hides markers`() {
        val live = LiveTrackingState(
            enabled = true,
            status = "tracking",
            screenMode = "minimap",
            position = LivePosition("twt702", 1000.0, -500.0, 0.75),
            positionMode = "found",
            layer = null,
            layerMode = "unknown",
            frameWidth = 3120,
            frameHeight = 1440
        )
        val ui = OverlayStateMachine.reduce(live, OverlayPreferences(), ActiveOverlayPanel.NONE)
        assertEquals(OverlayScreenMode.MINIMAP, ui.screenMode)
        assertEquals(TrackingQuality.UNCERTAIN, ui.quality)
        assertFalse(ui.shouldShowMinimapMarkers)
    }

    @Test
    fun `big map with confirmed floor allows big map markers only`() {
        val live = LiveTrackingState(
            enabled = true,
            status = "paused",
            screenMode = "big_map",
            bigMapGeometry = sampleGeometry(),
            bigMapGeometryMode = "tracking",
            bigMapLayerDecision = LayerDecision(null, true, "surface", "ok", confirmed = true),
            frameWidth = 3120,
            frameHeight = 1440
        )
        val ui = OverlayStateMachine.reduce(live, OverlayPreferences(), ActiveOverlayPanel.NONE)
        assertEquals(OverlayScreenMode.BIG_MAP, ui.screenMode)
        assertEquals(TrackingQuality.TRACKING, ui.quality)
        assertTrue(ui.shouldShowBigMapMarkers)
        assertFalse(ui.shouldShowMinimapMarkers)
    }

    @Test
    fun `big map with unconfirmed floor stays UNCERTAIN and hides markers`() {
        val live = LiveTrackingState(
            enabled = true,
            status = "paused",
            screenMode = "big_map",
            bigMapGeometry = sampleGeometry(),
            bigMapGeometryMode = "tracking",
            bigMapLayerDecision = LayerDecision(null, true, "surface", "unconfirmed", confirmed = false),
            frameWidth = 3120,
            frameHeight = 1440
        )
        val ui = OverlayStateMachine.reduce(live, OverlayPreferences(), ActiveOverlayPanel.NONE)
        assertEquals(OverlayScreenMode.BIG_MAP, ui.screenMode)
        assertEquals(TrackingQuality.UNCERTAIN, ui.quality)
        assertFalse(ui.shouldShowBigMapMarkers)
    }

    @Test
    fun `user layer preferences suppress markers even when tracking`() {
        val live = LiveTrackingState(
            enabled = true,
            status = "tracking",
            screenMode = "minimap",
            position = LivePosition("twt702", 0.0, 0.0, 0.75),
            positionMode = "track",
            layer = "surface_0",
            layerMode = "known"
        )
        val prefs = OverlayPreferences(showMinimapMarkers = false)
        val ui = OverlayStateMachine.reduce(live, prefs, ActiveOverlayPanel.NONE)
        assertEquals(TrackingQuality.TRACKING, ui.quality)
        assertFalse(ui.shouldShowMinimapMarkers)
    }

    @Test
    fun `disabling developer mode closes DEV_HUD panel back to MENU`() {
        val ui = OverlayStateMachine.reduce(
            live = LiveTrackingState(),
            preferences = OverlayPreferences(developerMode = false),
            activePanel = ActiveOverlayPanel.DEV_HUD
        )
        assertEquals(ActiveOverlayPanel.MENU, ui.activePanel)
    }

    @Test
    fun `selection mode stays open on big map and auto-exits when leaving big map`() {
        val onBigMap = LiveTrackingState(
            enabled = true,
            status = "paused",
            screenMode = "big_map",
            bigMapGeometry = sampleGeometry(),
            bigMapGeometryMode = "tracking",
            bigMapLayerDecision = LayerDecision(null, true, "surface", "ok", confirmed = true)
        )
        val openUi = OverlayStateMachine.reduce(onBigMap, OverlayPreferences(), ActiveOverlayPanel.SELECTION)
        assertTrue(openUi.canEnterSelectionMode)
        assertEquals(ActiveOverlayPanel.SELECTION, openUi.activePanel)

        val onMinimap = LiveTrackingState(
            enabled = true,
            status = "tracking",
            screenMode = "minimap",
            position = LivePosition("twt702", 0.0, 0.0, 0.75),
            positionMode = "track",
            layer = "surface_0",
            layerMode = "known"
        )
        val closedUi = OverlayStateMachine.reduce(onMinimap, OverlayPreferences(), ActiveOverlayPanel.SELECTION)
        assertFalse(closedUi.canEnterSelectionMode)
        assertEquals(ActiveOverlayPanel.NONE, closedUi.activePanel)
    }

    @Test
    fun `handle Y fraction clamps out-of-range and non-finite inputs`() {
        assertEquals(OverlayPreferences.MIN_HANDLE_Y_FRACTION, OverlayPreferences.clampHandleY(-0.5f), 1e-6f)
        assertEquals(OverlayPreferences.MAX_HANDLE_Y_FRACTION, OverlayPreferences.clampHandleY(1.5f), 1e-6f)
        assertEquals(OverlayPreferences.DEFAULT_HANDLE_Y_FRACTION, OverlayPreferences.clampHandleY(Float.NaN), 1e-6f)
        assertEquals(OverlayPreferences.DEFAULT_HANDLE_Y_FRACTION, OverlayPreferences.clampHandleY(Float.POSITIVE_INFINITY), 1e-6f)
        assertEquals(0.5f, OverlayPreferences.clampHandleY(0.5f), 1e-6f)
    }

    @Test
    fun `single-window passive alpha maximizes marker visibility while staying strictly below Android touch limit`() {
        val androidDefault = OverlayWindowManager.computeSingleWindowPassiveAlpha(0.8f)
        assertEquals(0.79f, androidDefault, 1e-5f)
        assertTrue(androidDefault < 0.8f)

        val strictLimit = OverlayWindowManager.computeSingleWindowPassiveAlpha(0.5f)
        assertEquals(0.49f, strictLimit, 1e-5f)
        assertTrue(strictLimit < 0.5f)

        val tinyLimit = OverlayWindowManager.computeSingleWindowPassiveAlpha(0.05f)
        assertTrue(tinyLimit > 0f && tinyLimit < 0.05f)

        assertEquals(0.95f, OverlayWindowManager.computeSingleWindowPassiveAlpha(1.0f), 1e-5f)
        assertEquals(0f, OverlayWindowManager.computeSingleWindowPassiveAlpha(0f), 1e-5f)
    }
}
