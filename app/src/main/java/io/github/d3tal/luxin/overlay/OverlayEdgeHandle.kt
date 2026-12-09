package io.github.d3tal.luxin.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.d3tal.luxin.ui.theme.LuxinOverlayColors
import io.github.d3tal.luxin.ui.theme.LuxinOverlayTheme
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Slim translucent handle docked to the left or right screen edge.
 *
 * Uses raw screen touch coordinates so vertical dragging and left/right edge snapping
 * stay smooth while [android.view.WindowManager.updateViewLayout] moves the window.
 * Tap or inward swipe opens/toggles the overlay menu.
 */
@SuppressLint("ViewConstructor")
class OverlayEdgeHandleView(
    context: Context,
    private val uiStateFlow: StateFlow<OverlayUiState>,
    private val displayBoundsProvider: () -> Pair<Int, Int>,
    private val onDragPreview: (side: HandleSide, yPx: Int) -> Unit,
    private val onPositionCommitted: (side: HandleSide, yFraction: Float) -> Unit,
    private val onToggleMenu: () -> Unit
) : FrameLayout(context) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val swipeThresholdPx = 24f * resources.displayMetrics.density

    private var downRawX = 0f
    private var downRawY = 0f
    private var startWindowY = 0
    private var dragging = false
    private var swipeTriggered = false
    private var currentSide = uiStateFlow.value.preferences.handleSide
    private var currentWindowY = 0

    val composeView: ComposeView = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            LuxinOverlayTheme {
                val state by uiStateFlow.collectAsStateWithLifecycle()
                EdgeHandlePill(
                    side = state.preferences.handleSide,
                    quality = state.quality,
                    menuOpen = state.activePanel != ActiveOverlayPanel.NONE
                )
            }
        }
    }

    init {
        addView(composeView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun syncWindowY(yPx: Int, side: HandleSide) {
        currentWindowY = yPx
        currentSide = side
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val (screenW, screenH) = displayBoundsProvider()
        val usableH = (screenH - height).coerceAtLeast(1)
        val minY = (screenH * OverlayPreferences.MIN_HANDLE_Y_FRACTION).roundToInt().coerceIn(0, usableH)
        val maxY = (screenH * OverlayPreferences.MAX_HANDLE_Y_FRACTION).roundToInt().coerceIn(minY, usableH)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startWindowY = currentWindowY
                currentSide = uiStateFlow.value.preferences.handleSide
                dragging = false
                swipeTriggered = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (swipeTriggered) return true
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                val isInwardSwipe = when (currentSide) {
                    HandleSide.RIGHT -> dx < -swipeThresholdPx
                    HandleSide.LEFT -> dx > swipeThresholdPx
                }
                if (!dragging && isInwardSwipe && abs(dx) > abs(dy) * 1.35f) {
                    swipeTriggered = true
                    onToggleMenu()
                    return true
                }
                if (!dragging && (abs(dy) > touchSlop || abs(dx) > touchSlop * 2f)) {
                    dragging = true
                }
                if (dragging) {
                    val nextY = (startWindowY + dy.roundToInt()).coerceIn(minY, maxY)
                    val nextSide = if (event.rawX < screenW / 2f) HandleSide.LEFT else HandleSide.RIGHT
                    currentWindowY = nextY
                    currentSide = nextSide
                    onDragPreview(nextSide, nextY)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (swipeTriggered) return true
                if (dragging) {
                    val fraction = if (screenH > 0) currentWindowY.toFloat() / screenH.toFloat()
                    else OverlayPreferences.DEFAULT_HANDLE_Y_FRACTION
                    onPositionCommitted(currentSide, OverlayPreferences.clampHandleY(fraction))
                } else {
                    onToggleMenu()
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                swipeTriggered = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

@Composable
internal fun statusDotColor(quality: TrackingQuality): Color = when (quality) {
    TrackingQuality.TRACKING -> LuxinOverlayColors.StatusTracking
    TrackingQuality.UNCERTAIN -> LuxinOverlayColors.StatusUncertain
    TrackingQuality.ERROR -> LuxinOverlayColors.StatusError
    TrackingQuality.OFF, TrackingQuality.LOST -> LuxinOverlayColors.StatusOff
}

@Composable
private fun EdgeHandlePill(
    side: HandleSide,
    quality: TrackingQuality,
    menuOpen: Boolean
) {
    val dotColor = statusDotColor(quality)
    val shape = when (side) {
        HandleSide.RIGHT -> RoundedCornerShape(topStart = 14.dp, bottomStart = 14.dp)
        HandleSide.LEFT -> RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp)
    }
    val borderColor = if (menuOpen) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.GoldBorder

    // Outer 28x72dp touch target ensures effortless thumb/finger grab while keeping visual footprint tiny.
    Box(
        modifier = Modifier
            .width(28.dp)
            .height(72.dp),
        contentAlignment = if (side == HandleSide.RIGHT) Alignment.CenterEnd else Alignment.CenterStart
    ) {
        Box(
            modifier = Modifier
                .width(16.dp)
                .height(60.dp)
                .clip(shape)
                .background(LuxinOverlayColors.HandleSurface)
                .border(width = 1.dp, color = borderColor, shape = shape),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(vertical = 8.dp)
            ) {
                // Soft glow halo behind the status indicator dot
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(dotColor.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                }
                // Subtle vertical grip line
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight(0.55f)
                        .clip(RoundedCornerShape(2.dp))
                        .background(LuxinOverlayColors.GoldAccent.copy(alpha = 0.55f))
                )
            }
        }
    }
}
