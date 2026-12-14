package io.github.d3tal.luxin.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.tracker.BigMapMarkerOverlay
import io.github.d3tal.luxin.ui.theme.LuxinOverlayTheme
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Manages all [WindowManager] windows owned by [OverlayService]:
 * 1. Single passive full-screen container (non-touchable, [computePassiveAlpha]) hosting both
 *    [BigMapMarkerOverlay] and [MinimapMarkerOverlay] so Android's InputDispatcher sees only one
 *    obscuring window and markers can render at ~79% opacity instead of 50%.
 * 2. Draggable edge handle (small touchable Compose window).
 * 3. On-demand menu/filters/selection/calibration/dev panel (touchable Compose window, attached only while open).
 */
class OverlayWindowManager(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private var passiveContainer: FrameLayout? = null
    private var passiveParams: WindowManager.LayoutParams? = null

    var minimapOverlay: MinimapMarkerOverlay? = null
        private set
    private var minimapLayoutParams: FrameLayout.LayoutParams? = null

    var bigMapOverlay: BigMapMarkerOverlay? = null
        private set

    private var edgeHandleView: OverlayEdgeHandleView? = null
    private var edgeHandleParams: WindowManager.LayoutParams? = null
    private var handleLifecycle: OverlayComposeLifecycleOwner? = null

    private var panelView: ComposeView? = null
    private var panelLifecycle: OverlayComposeLifecycleOwner? = null

    private var quickCollectView: ComposeView? = null
    private var quickCollectParams: WindowManager.LayoutParams? = null
    private var quickCollectLifecycle: OverlayComposeLifecycleOwner? = null
    private var quickCollectExpanded: Boolean = false

    private var hintZoomView: ComposeView? = null
    private var hintZoomLifecycle: OverlayComposeLifecycleOwner? = null

    private var bigMapActionView: ComposeView? = null
    private var bigMapActionLifecycle: OverlayComposeLifecycleOwner? = null

    val isAttached: Boolean
        get() = passiveContainer != null

    fun displayBounds(): Pair<Int, Int> {
        val b = wm.maximumWindowMetrics.bounds
        return b.width() to b.height()
    }

    fun shortSidePx(): Int {
        val (w, h) = displayBounds()
        return minOf(w, h)
    }

    /**
     * Because minimap and big-map passive overlays share a single non-touchable window,
     * InputDispatcher checks `window.alpha <= maximumObscuringOpacityForTouch` directly
     * (no squared double-window penalty), allowing ~0.79 opacity on Android 12+ (limit 0.80)
     * while keeping every game touch unblocked.
     */
    private fun computePassiveAlpha(): Float {
        val opacityLimit = requireNotNull(context.getSystemService(InputManager::class.java))
            .maximumObscuringOpacityForTouch
        return computeSingleWindowPassiveAlpha(opacityLimit)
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

        val containerParams = WindowManager.LayoutParams(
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

        val mmView = MinimapMarkerOverlay(context).apply {
            setRingRadius(calibration.r)
            val invalidateMinimap: () -> Unit = { postInvalidate() }
            setIconResolver { iconId ->
                MapIconRepository.getCachedBitmapForIconId(context, iconId, invalidateMinimap)
            }
            visibility = View.INVISIBLE
        }
        val mmLayoutParams = FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.START)
        applyCalibrationToChild(mmView, mmLayoutParams, calibration)

        val bmView = BigMapMarkerOverlay(context).apply {
            setDisplayMetrics(context.resources.displayMetrics)
            val invalidateBigMap: () -> Unit = { postInvalidate() }
            setIconResolver { iconId ->
                MapIconRepository.getCachedBitmapForIconId(context, iconId, invalidateBigMap)
            }
            visibility = View.INVISIBLE
        }
        val bmLayoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )

        val container = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            addView(bmView, bmLayoutParams)
            addView(mmView, mmLayoutParams)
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

        passiveContainer = container
        passiveParams = containerParams
        minimapOverlay = mmView
        minimapLayoutParams = mmLayoutParams
        bigMapOverlay = bmView
        edgeHandleView = handleViewRef
        edgeHandleParams = handleParams
        handleLifecycle = hLifecycle

        try {
            wm.addView(container, containerParams)
            wm.addView(handleViewRef, handleParams)
        } catch (e: Exception) {
            detachAll()
            throw e
        }
    }

    fun updateMinimapCalibration(calibration: RingCalibration) {
        val params = minimapLayoutParams ?: return
        val view = minimapOverlay ?: return
        applyCalibrationToChild(view, params, calibration)
        view.setRingRadius(calibration.r)
        view.layoutParams = params
        view.invalidate()

        val qcView = quickCollectView
        val qcParams = quickCollectParams
        if (qcView != null && qcParams != null) {
            val placement = computeQuickCollectPlacement(calibration, quickCollectExpanded)
            if (qcParams.x != placement.x || qcParams.y != placement.y) {
                qcParams.x = placement.x
                qcParams.y = placement.y
                safeUpdateLayout(qcView, qcParams)
            }
        }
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

    fun attachQuickCollect(
        calibration: RingCalibration,
        hintExpanded: Boolean,
        content: @Composable () -> Unit
    ): Boolean {
        quickCollectExpanded = hintExpanded
        val placement = computeQuickCollectPlacement(calibration, hintExpanded)
        val existing = quickCollectView
        val existingParams = quickCollectParams
        if (existing != null && existingParams != null) {
            if (existingParams.x != placement.x || existingParams.y != placement.y) {
                existingParams.x = placement.x
                existingParams.y = placement.y
                safeUpdateLayout(existing, existingParams)
            }
            return placement.expandToLeft
        }

        val qcLifecycle = OverlayComposeLifecycleOwner()
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LuxinOverlayTheme {
                    content()
                }
            }
        }
        qcLifecycle.attachTo(view)
        qcLifecycle.start()

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            x = placement.x
            y = placement.y
        }

        quickCollectView = view
        quickCollectParams = params
        quickCollectLifecycle = qcLifecycle
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            detachQuickCollect()
            throw e
        }
        return placement.expandToLeft
    }

    fun detachQuickCollect() {
        quickCollectView?.let { safeRemoveView(it) }
        quickCollectLifecycle?.destroy()
        quickCollectView = null
        quickCollectParams = null
        quickCollectLifecycle = null
        quickCollectExpanded = false
    }

    fun attachHintZoom(content: @Composable () -> Unit) {
        if (hintZoomView != null) return
        val zLifecycle = OverlayComposeLifecycleOwner()
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LuxinOverlayTheme {
                    content()
                }
            }
        }
        zLifecycle.attachTo(view)
        zLifecycle.start()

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

        hintZoomView = view
        hintZoomLifecycle = zLifecycle
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            detachHintZoom()
            throw e
        }
    }

    fun detachHintZoom() {
        hintZoomView?.let { safeRemoveView(it) }
        hintZoomLifecycle?.destroy()
        hintZoomView = null
        hintZoomLifecycle = null
    }

    fun attachBigMapActionButton(content: @Composable () -> Unit) {
        if (bigMapActionView != null) return
        val bLifecycle = OverlayComposeLifecycleOwner()
        val view = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                LuxinOverlayTheme {
                    content()
                }
            }
        }
        bLifecycle.attachTo(view)
        bLifecycle.start()

        val topMarginPx = (12f * context.resources.displayMetrics.density).roundToInt()
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            x = 0
            y = topMarginPx
        }

        bigMapActionView = view
        bigMapActionLifecycle = bLifecycle
        try {
            wm.addView(view, params)
        } catch (e: Exception) {
            detachBigMapActionButton()
            throw e
        }
    }

    fun detachBigMapActionButton() {
        bigMapActionView?.let { safeRemoveView(it) }
        bigMapActionLifecycle?.destroy()
        bigMapActionView = null
        bigMapActionLifecycle = null
    }

    fun setMinimapTemporaryVisibility(visible: Boolean) {
        val view = minimapOverlay ?: return
        view.visibility = if (visible && view.hasVisibleContent) View.VISIBLE else View.INVISIBLE
        if (!visible) {
            detachQuickCollect()
            detachHintZoom()
            detachBigMapActionButton()
        }
    }

    fun detachAll() {
        detachPanel()
        detachBigMapActionButton()
        detachHintZoom()
        detachQuickCollect()
        edgeHandleView?.let { safeRemoveView(it) }
        handleLifecycle?.destroy()
        edgeHandleView = null
        edgeHandleParams = null
        handleLifecycle = null

        passiveContainer?.let { safeRemoveView(it) }
        passiveContainer = null
        passiveParams = null
        bigMapOverlay = null
        minimapOverlay = null
        minimapLayoutParams = null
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

    private fun applyCalibrationToChild(
        view: View,
        params: FrameLayout.LayoutParams,
        calibration: RingCalibration
    ) {
        val marginPx = ceil(16f * context.resources.displayMetrics.density)
        val size = ceil((calibration.r + marginPx) * 2f).toInt()
        params.width = size
        params.height = size
        view.translationX = calibration.cx - size / 2f
        view.translationY = calibration.cy - size / 2f
    }

    private fun computeQuickCollectPlacement(
        calibration: RingCalibration,
        hintExpanded: Boolean
    ): QuickCollectWindowPlacement {
        val (w, h) = displayBounds()
        val density = context.resources.displayMetrics.density
        val widthDp = if (hintExpanded) 440f else 212f
        val heightDp = if (hintExpanded) 128f else 78f
        return QuickCollectWindowPositioner.computePlacementPx(
            calibration = calibration,
            screenWidth = w,
            screenHeight = h,
            windowWidthPx = (widthDp * density).roundToInt(),
            windowHeightPx = (heightDp * density).roundToInt(),
            gapPx = (10f * density).roundToInt(),
            marginPx = (12f * density).roundToInt()
        )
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

    companion object {
        /**
         * Computes maximum safe passive overlay opacity for a single non-touchable window:
         * stays strictly below Android's [opacityLimit] (`maximumObscuringOpacityForTouch`, 0.80f
         * on Android 12+) so untrusted-touch filtering never blocks game touches.
         */
        internal fun computeSingleWindowPassiveAlpha(opacityLimit: Float): Float {
            val clamped = opacityLimit.coerceIn(0f, 1f)
            if (clamped <= 0f) return 0f
            return maxOf(clamped - 0.01f, clamped * 0.95f).coerceAtMost(0.95f)
        }
    }
}
