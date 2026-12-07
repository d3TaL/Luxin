package io.github.d3tal.luxin.tracker

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

class BigMapLayerDetectorTest {

    private fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun makeUiFrame(
        width: Int,
        height: Int,
        panelOpen: Boolean,
        kind: String, // "layer" | "surface" | "none"
        buttonCenterY: Int = height / 2
    ): (Int, Int) -> Int {
        val panelLeftX = (width * 0.70).toInt()
        val colCenterX = if (panelOpen) {
            (panelLeftX - 0.070 * height).toInt()
        } else {
            (width - 0.168 * height).toInt()
        }
        val pillHalfW = (0.044 * height).toInt()
        val pillTop = (height * 0.28).toInt()
        val pillBot = (height * 0.74).toInt()
        val cyanR = (0.014 * height).toInt()
        val ringOuterR = (0.036 * height).toInt()
        val ringInnerR = (0.026 * height).toInt()
        val mountainR = (0.018 * height).toInt()

        return { x, y ->
            when {
                panelOpen && x >= panelLeftX -> argb(255, 226, 220, 204) // beige right side panel
                kind == "layer" && abs(x - colCenterX) <= cyanR && abs(y - buttonCenterY) <= cyanR ->
                    argb(255, 55, 195, 250) // glowing cyan floor diamond
                kind == "surface" &&
                    (x - colCenterX) * (x - colCenterX) + (y - buttonCenterY) * (y - buttonCenterY) <= mountainR * mountainR ->
                    argb(255, 240, 240, 240) // bright white mountain inside ring
                kind == "surface" &&
                    (x - colCenterX) * (x - colCenterX) + (y - buttonCenterY) * (y - buttonCenterY) in
                    (ringInnerR * ringInnerR)..(ringOuterR * ringOuterR) ->
                    argb(255, 55, 195, 250) // cyan ring around mountain
                kind != "none" && abs(x - colCenterX) <= pillHalfW && y in pillTop..pillBot ->
                    argb(255, 45, 55, 70) // dark blue-gray pill backdrop
                else -> argb(255, 20, 24, 28)
            }
        }
    }

    @Test
    fun `right-edge cyan floor diamond returns unconfirmed layer`() {
        val d = BigMapLayerDetector.detectLayer(2340, 1080, makeUiFrame(2340, 1080, false, "layer"))
        assertEquals("layer", d.mode)
        assertFalse(d.isSurface)
        assertFalse(d.confirmed)
    }

    @Test
    fun `panel-shifted cyan floor diamond returns unconfirmed layer`() {
        val d = BigMapLayerDetector.detectLayer(2340, 1080, makeUiFrame(2340, 1080, true, "layer"))
        assertEquals("layer", d.mode)
        assertFalse(d.isSurface)
        assertFalse(d.confirmed)
    }

    @Test
    fun `cyan ring around white mountain returns unconfirmed surface`() {
        val d = BigMapLayerDetector.detectLayer(3120, 1440, makeUiFrame(3120, 1440, false, "surface"))
        assertEquals("surface", d.mode)
        assertTrue(d.isSurface)
        assertFalse(d.confirmed)
    }

    @Test
    fun `no floor column returns unconfirmed surface`() {
        val d = BigMapLayerDetector.detectLayer(3120, 1440, makeUiFrame(3120, 1440, false, "none"))
        assertEquals("surface", d.mode)
        assertTrue(d.isSurface)
        assertFalse(d.confirmed)
    }

    @Test
    fun `empty bitmap returns unknown`() {
        val d = BigMapLayerDetector.detectLayer(0, 0) { _, _ -> argb(255, 0, 0, 0) }
        assertEquals("unknown", d.mode)
        assertFalse(d.confirmed)
    }

    @Test
    fun `fuse confirms only when UI and latched C++ content agree`() {
        val uiSurface = LayerDecision(null, true, "surface", "ui_surface", confirmed = false)
        val uiLayer = LayerDecision(null, false, "layer", "ui_layer", confirmed = false)
        val cppSurface = NativeContentLayer(mode = "surface", isSurface = true, confirmed = true)
        val cppFloor = NativeContentLayer(
            mode = "layer", layerId = "ARAUMI_RUIN_UG1", layerName = "Руины Арауми · Подземный уровень 1",
            isSurface = false, confirmed = true
        )
        val cppUnlatched = cppFloor.copy(confirmed = false)

        // Agreement -> confirmed = true
        val okSurf = BigMapLayerDetector.fuse(uiSurface, cppSurface)
        assertTrue(okSurf.confirmed && okSurf.isSurface && okSurf.mode == "surface" && okSurf.layerId == null)

        val okFloor = BigMapLayerDetector.fuse(uiLayer, cppFloor)
        assertTrue(okFloor.confirmed && !okFloor.isSurface && okFloor.mode == "layer")
        assertEquals("ARAUMI_RUIN_UG1", okFloor.layerId)
        assertEquals("Руины Арауми · Подземный уровень 1", okFloor.layerName)

        // Unlatched C++ -> confirmed = false
        assertFalse(BigMapLayerDetector.fuse(uiLayer, cppUnlatched).confirmed)
        assertFalse(BigMapLayerDetector.fuse(uiSurface, null).confirmed)

        // Disagreement -> confirmed = false (markers hidden)
        val dis1 = BigMapLayerDetector.fuse(uiLayer, cppSurface)
        assertFalse(dis1.confirmed)
        assertEquals("unknown", dis1.mode)

        val dis2 = BigMapLayerDetector.fuse(uiSurface, cppFloor)
        assertFalse(dis2.confirmed)
        assertEquals("unknown", dis2.mode)
    }
}
