package io.github.d3tal.luxin.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.tracker.BigMapMarkerOverlay
import io.github.d3tal.luxin.ui.theme.LuxinOverlayTheme
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Manages all [WindowManager] windows owned by [OverlayService]:
 * 1. Passive minimap marker overlay (non-touchable, [passiveAlpha]).
 * 2. Passive big-map marker overlay (non-touchable, [passiveAlpha]).
 * 3. Draggable edge handle (small touchable Compose window).
 * 4. On-demand menu/calibration/dev panel (touchable Compose window, attached only while open).
 */
class OverlayWindowManager(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    var minimapOverlay: MinimapMarkerOverlay? = null
        private set
    private var minimapParams: WindowManager.LayoutParams? = null

    var bigMapOverlay: BigMapMarkerOverlay? = null
        private set
    private var bigMapParams: WindowManager.LayoutParams? = null

    private var edgeHandleView: OverlayEdgeHandleView? = null
    private var edgeHandleParams: WindowManager.LayoutParams? = null
    private var handleLifecycle: OverlayComposeLifecycleOwner? = null

    private var panelView: ComposeView? = null
    private var panelLifecycle: OverlayComposeLifecycleOwner? = null

    val isAttached: Boolean
        get() = minimapOverlay != null

    fun displayBounds(): Pair<Int, Int> {
        val b = wm.maximumWindowMetrics.bounds
        return b.width() to b.height()
    }

    fun shortSidePx(): Int {
        val (w, h) = displayBounds()
        return minOf(w, h)
    }

    /**
     * InputDispatcher combines two overlapping non-touchable windows as 1 - (1 - alpha)^2.
     * Keep a small margin below [InputManager.maximumObscuringOpacityForTouch] so game touches pass through.
     */
    private fun computePassiveAlpha(): Float {
        val opacityLimit = requireNotNull(context.getSystemService(InputManager::class.java))
            .maximumObscuringOpacityForTouch
        return minOf(0.5f, 1f - sqrt(1f - 0.99f * opacityLimit.coerceIn(0f, 1f)))
    }

    fun attachBaseWindows(
        calibration: RingCalibration,
        uiStateFlow: StateFlow<OverlayUiState>,
        onHandlePositionCommitted: (HandleSide, Float) -> Unit,
        onToggleMenu: () -> Unit
    ) {
        if (isAttached) return
        MapIconRepository.preloadCatalogAsync(context)
        val passiveAlpha = computePassiveAlpha()

        val mmParams = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            alpha = passiveAlpha
        }
        applyCalibrationToParams(mmParams, calibration)
        val mmView = MinimapMarkerOverlay(context).apply {
            setRingRadius(calibration.r)
            val invalidateMinimap: () -> Unit = { postInvalidate() }
            setIconResolver { iconId ->
                MapIconRepository.getCachedBitmapForIconId(context, iconId, invalidateMinimap)
            }
            visibility = View.INVISIBLE
        }

        val bmParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            alpha = passiveAlpha
        }
        val bmView = BigMapMarkerOverlay(context).apply {
            setDisplayMetrics(context.resources.displayMetrics)
            val invalidateBigMap: () -> Unit = { postInvalidate() }
            setIconResolver { iconId ->
                MapIconRepository.getCachedBitmapForIconId(context, iconId, invalidateBigMap)
            }
            visibility = View.INVISIBLE
        }

        val prefs = uiStateFlow.value.preferences
        val (_, screenH) = displayBounds()
        val initialY = (screenH * prefs.handleYFraction).roundToInt()
        val handleParams = buildEdgeHandleParams(prefs.handleSide, initialY)

        val hLifecycle = OverlayComposeLifecycleOwner()
        lateinit var handleViewRef: OverlayEdgeHandleView
        handleViewRef = OverlayEdgeHandleView(
            context = context,
            uiStateFlow = uiStateFlow,
            displayBoundsProvider = ::displayBounds,
            onDragPreview = { side, yPx -> updateEdgeHandleLayout(side, yPx) },
            onPositionCommitted = { side, yFrac ->
                onHandlePositionCommitted(side, yFrac)
                val (_, h) = displayBounds()
                updateEdgeHandleLayout(side, (h * yFrac).roundToInt())
            },
            onToggleMenu = onToggleMenu
        ).apply {
            syncWindowY(initialY, prefs.handleSide)
        }
        hLifecycle.attachTo(handleViewRef)
        hLifecycle.start()

        minimapOverlay = mmView
        minimapParams = mmParams
        bigMapOverlay = bmView
        bigMapParams = bmParams
        edgeHandleView = handleViewRef
        edgeHandleParams = handleParams
        handleLifecycle = hLifecycle

        try {
            wm.addView(mmView, mmParams)
            wm.addView(bmView, bmParams)
            wm.addView(handleViewRef, handleParams)
        } catch (e: Exception) {
            detachAll()
            throw e
        }
    }

    fun updateMinimapCalibration(calibration: RingCalibration) {
        val params = minimapParams ?: return
        val view = minimapOverlay ?: return
        applyCalibrationToParams(params, calibration)
        view.setRingRadius(calibration.r)
        safeUpdateLayout(view, params)
        view.invalidate()
    }

    fun syncEdgeHandlePosition(side: HandleSide, yFraction: Float) {
        val (_, screenH) = displayBounds()
        val yPx = (screenH * OverlayPreferences.clampHandleY(yFraction)).roundToInt()
        updateEdgeHandleLayout(side, yPx)
    }

    private fun updateEdgeHandleLayout(side: HandleSide, yPx: Int) {
        val view = edgeHandleView ?: return
        val params = edgeHandleParams ?: return
        params.gravity = Gravity.TOP or if (side == HandleSide.LEFT) Gravity.START else Gravity.END
        params.x = 0
        params.y = yPx
        view.syncWindowY(yPx, side)
        safeUpdateLayout(view, params)
    }

    fun attachPanel(content: @Composable () -> Unit) {
        if (panelView != null) return
        val pLifecycle = OverlayComposeLifecycleOwner()
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LuxinOverlayTheme {
                    content()
                }
            }
        }
        pLifecycle.attachTo(view)
        pLifecycle.start()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        }

        panelView = view
        panelLifecycle = pLifecycle
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            detachPanel()
            throw e
        }
    }

    fun detachPanel() {
        panelView?.let { safeRemoveView(it) }
        panelLifecycle?.destroy()
        panelView = null
        panelLifecycle = null
    }

    fun setMinimapTemporaryVisibility(visible: Boolean) {
        val view = minimapOverlay ?: return
        view.visibility = if (visible && view.hasVisibleContent) View.VISIBLE else View.INVISIBLE
    }

    fun detachAll() {
        detachPanel()
        edgeHandleView?.let { safeRemoveView(it) }
        handleLifecycle?.destroy()
        edgeHandleView = null
        edgeHandleParams = null
        handleLifecycle = null

        bigMapOverlay?.let { safeRemoveView(it) }
        bigMapOverlay = null
        bigMapParams = null

        minimapOverlay?.let { safeRemoveView(it) }
        minimapOverlay = null
        minimapParams = null
    }

    private fun buildEdgeHandleParams(side: HandleSide, yPx: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or if (side == HandleSide.LEFT) Gravity.START else Gravity.END
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            x = 0
            y = yPx
        }

    private fun applyCalibrationToParams(params: WindowManager.LayoutParams, calibration: RingCalibration) {
        val size = ceil(calibration.r * 2f + 8f).toInt()
        params.width = size
        params.height = size
        params.x = (calibration.cx - size / 2f).roundToInt()
        params.y = (calibration.cy - size / 2f).roundToInt()
    }

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Exception) {
            // View may have been detached concurrently during service shutdown.
        }
    }

    private fun safeRemoveView(view: View) {
        try {
            wm.removeView(view)
        } catch (_: Exception) {
            // Already detached.
        }
    }
}
