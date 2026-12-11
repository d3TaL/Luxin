package io.github.d3tal.luxin.overlay

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.data.KongyingCatalogStore
import io.github.d3tal.luxin.data.LocalizedNameResolver
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.data.MarkerPictureLoader
import io.github.d3tal.luxin.data.OverlayDataSnapshot
import io.github.d3tal.luxin.tracker.BigMapGeometry
import io.github.d3tal.luxin.tracker.BigMapMarkerWithLayer
import io.github.d3tal.luxin.ui.theme.LuxinOverlayColors
import io.github.d3tal.luxin.ui.theme.LuxinOverlayTypography
import kotlin.math.roundToInt

/**
 * Full-screen touchable overlay for big-map marker selection mode.
 *
 * While active, taps pick the nearest visible marker via [BigMapMarkerPicker] and open
 * [MarkerDetailCard] at either [MarkerCardPlacement.BOTTOM_CENTER] or
 * [MarkerCardPlacement.NEAR_MARKER].
 */
@Composable
fun OverlaySelectionHost(
    placement: MarkerCardPlacement,
    visibleMarkers: List<BigMapMarkerWithLayer>,
    geometry: BigMapGeometry?,
    dataSnapshot: OverlayDataSnapshot,
    selectedMarker: PickedBigMapMarker?,
    onSelectMarker: (PickedBigMapMarker?) -> Unit,
    onToggleCollected: (markerId: Long, collected: Boolean) -> Unit,
    onHideMarker: (markerId: Long) -> Unit,
    onExitSelection: () -> Unit
) {
    val density = LocalDensity.current
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var cardSize by remember { mutableStateOf(IntSize.Zero) }

    val maxTapRadiusPx = with(density) { 44.dp.toPx() }
    val pinHeightPx = with(density) { 24.dp.toPx() }
    val marginPx = with(density) { 16.dp.toPx() }
    val pinOffsetPx = with(density) { 28.dp.toPx() }
    val topSafeInsetPx = with(density) { 68.dp.toPx() }
    val rightSafeInsetPx = with(density) { 112.dp.toPx() }
    val defaultCardWidthPx = with(density) { 300.dp.toPx() }
    val defaultCardHeightPx = with(density) { 184.dp.toPx() }
    var missedTapHint by remember { mutableStateOf(false) }

    // Keep live references via rememberUpdatedState so pointerInput(Unit) is NEVER cancelled
    // mid-tap when BigMapGeometry updates 10-30 times per second.
    val latestMarkers by rememberUpdatedState(visibleMarkers)
    val latestGeometry by rememberUpdatedState(geometry)
    val latestContainerSize by rememberUpdatedState(containerSize)
    val latestOnSelectMarker by rememberUpdatedState(onSelectMarker)

    // Keep the selected marker's live screen coordinates synced if geometry updates slightly,
    // and clear if the marker disappeared from the active floor/filter.
    val activeSelection = remember(selectedMarker, visibleMarkers, geometry, containerSize) {
        val sel = selectedMarker ?: return@remember null
        val fresh = visibleMarkers.firstOrNull { it.record.id == sel.marker.record.id } ?: return@remember null
        if (geometry != null && containerSize.width > 0 && containerSize.height > 0 &&
            geometry.fitsDisplay(containerSize.width, containerSize.height)
        ) {
            val projected = runCatching {
                geometry.toDisplay(fresh.record.x, fresh.record.y, containerSize.width, containerSize.height)
            }.getOrNull()
            if (projected != null && projected.first.isFinite() && projected.second.isFinite()) {
                sel.copy(marker = fresh, screenX = projected.first.toFloat(), screenY = projected.second.toFloat())
            } else sel.copy(marker = fresh)
        } else {
            sel.copy(marker = fresh)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val size = latestContainerSize
                    val picked = BigMapMarkerPicker.pickNearest(
                        tapX = offset.x,
                        tapY = offset.y,
                        markers = latestMarkers,
                        geometry = latestGeometry,
                        displayWidth = size.width,
                        displayHeight = size.height,
                        maxRadiusPx = maxTapRadiusPx,
                        pinHeightPx = pinHeightPx
                    )
                    missedTapHint = picked == null
                    latestOnSelectMarker(picked)
                }
            }
    ) {
        // Subtle glowing gold ring highlighting the currently selected pin
        if (activeSelection != null) {
            val ringSizePx = with(density) { 34.dp.toPx() }
            val liftPx = pinHeightPx * 0.45f
            val rx = (activeSelection.screenX - ringSizePx / 2f).roundToInt()
            val ry = (activeSelection.screenY - liftPx - ringSizePx / 2f).roundToInt()
            Box(
                modifier = Modifier
                    .offset { IntOffset(rx, ry) }
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(LuxinOverlayColors.GoldAccent.copy(alpha = 0.20f))
                    .border(2.dp, LuxinOverlayColors.GoldAccent, CircleShape)
            )
        }

        // Compact top pill bar for clear mode visibility & one-tap exit
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(LuxinOverlayColors.PanelSurface)
                .border(1.dp, LuxinOverlayColors.GoldBorder, RoundedCornerShape(24.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {} // Consume taps on the bar itself
                )
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.TouchApp,
                contentDescription = null,
                tint = LuxinOverlayColors.GoldAccent,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = when {
                    activeSelection != null -> "Метка выбрана"
                    missedTapHint -> "Нет метки рядом · нажмите на иконку"
                    else -> "Режим выбора · нажмите на метку"
                },
                style = LuxinOverlayTypography.Body.copy(color = LuxinOverlayColors.CreamText),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Box(
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(LuxinOverlayColors.GoldAccent)
                    .clickable(onClick = onExitSelection)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Готово",
                    style = LuxinOverlayTypography.Title.copy(color = LuxinOverlayColors.PanelSurfaceSolid)
                )
            }
        }

        // Marker card positioned either at bottom-center or near the tapped marker
        if (activeSelection != null) {
            val isCollected = activeSelection.marker.record.id in dataSnapshot.collectedMarkerIds
            val cardModifier = when (placement) {
                MarkerCardPlacement.BOTTOM_CENTER -> Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 24.dp, vertical = 18.dp)
                    .widthIn(min = 264.dp, max = 340.dp)
                MarkerCardPlacement.NEAR_MARKER -> {
                    val wPx = if (cardSize.width > 0) cardSize.width.toFloat() else defaultCardWidthPx
                    val hPx = if (cardSize.height > 0) cardSize.height.toFloat() else defaultCardHeightPx
                    val popup = MarkerCardPositioner.computePopupOffset(
                        anchorX = activeSelection.screenX,
                        anchorY = activeSelection.screenY,
                        cardWidthPx = wPx,
                        cardHeightPx = hPx,
                        screenWidthPx = containerSize.width.toFloat().coerceAtLeast(wPx + marginPx * 2f),
                        screenHeightPx = containerSize.height.toFloat().coerceAtLeast(hPx + marginPx * 2f),
                        marginPx = marginPx,
                        pinOffsetPx = pinOffsetPx,
                        topSafeInsetPx = topSafeInsetPx,
                        rightSafeInsetPx = rightSafeInsetPx
                    )
                    Modifier
                        .offset { IntOffset(popup.x.roundToInt(), popup.y.roundToInt()) }
                        .widthIn(min = 256.dp, max = 312.dp)
                        .onGloballyPositioned { coords ->
                            if (coords.size != cardSize) cardSize = coords.size
                        }
                }
            }

            MarkerDetailCard(
                modifier = cardModifier,
                picked = activeSelection,
                isCollected = isCollected,
                manualOverrides = dataSnapshot.manualLocalizedNames,
                onToggleCollected = {
                    onToggleCollected(activeSelection.marker.record.id, !isCollected)
                },
                onHideForever = {
                    onHideMarker(activeSelection.marker.record.id)
                    onSelectMarker(null)
                }
            )
        }
    }
}

@Composable
private fun MarkerDetailCard(
    modifier: Modifier,
    picked: PickedBigMapMarker,
    isCollected: Boolean,
    manualOverrides: Map<Pair<String, Long>, String>,
    onToggleCollected: () -> Unit,
    onHideForever: () -> Unit
) {
    val context = LocalContext.current
    val record = picked.marker.record
    val ruCatalog = remember { LocalizedNameResolver.ruCatalog(context) }
    val iconCatalog = remember { MapIconRepository.catalog(context) }

    val displayName = remember(record.id, record.itemId, record.title, manualOverrides) {
        val item = KongyingCatalogStore.itemById(record.itemId)
        when {
            item != null -> LocalizedNameResolver.resolveItemName(item, manualOverrides, ruCatalog, iconCatalog)
            else -> ruCatalog.lookupChsToRu(record.title)
                ?: iconCatalog.nameForIconId(record.iconId)
                ?: record.title.ifBlank { "Метка #${record.id}" }
        }
    }

    var iconTick by remember { mutableIntStateOf(0) }
    val iconBitmap = remember(record.iconId, iconTick) {
        MapIconRepository.getCachedBitmapForIconId(context, record.iconId) { iconTick++ }
    }

    var screenshot by remember(record.picture) {
        mutableStateOf<Bitmap?>(MarkerPictureLoader.getCached(record.picture))
    }
    var loadingPicture by remember(record.picture) {
        mutableStateOf(record.picture.isNotBlank() && screenshot == null)
    }

    LaunchedEffect(record.picture) {
        if (record.picture.isBlank()) {
            screenshot = null
            loadingPicture = false
            return@LaunchedEffect
        }
        val cached = MarkerPictureLoader.getCached(record.picture)
        if (cached != null) {
            screenshot = cached
            loadingPicture = false
        } else {
            loadingPicture = true
            screenshot = MarkerPictureLoader.load(context, record.picture)
            loadingPicture = false
        }
    }

    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(LuxinOverlayColors.PanelSurface)
            .border(1.dp, LuxinOverlayColors.GoldBorder, shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {} // Consume taps inside card so background tap doesn't dismiss it
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (iconBitmap != null && !iconBitmap.isRecycled) {
                Image(
                    bitmap = iconBitmap.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.size(30.dp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(LuxinOverlayColors.CardSurface)
                        .border(1.dp, LuxinOverlayColors.GoldAccent, CircleShape)
                )
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayName,
                    style = LuxinOverlayTypography.Title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!picked.marker.isSelectedLayer) {
                    Text(
                        text = "Другой этаж",
                        style = LuxinOverlayTypography.Caption
                    )
                }
            }
            Spacer(Modifier.width(6.dp))

            // Small icon button: Eye (hide permanently)
            MarkerCardIconAction(
                icon = Icons.Default.VisibilityOff,
                contentDescription = "Скрыть навсегда",
                active = false,
                activeColor = LuxinOverlayColors.GoldAccent,
                onClick = onHideForever
            )
            Spacer(Modifier.width(6.dp))

            // Small icon button: Checkmark (collected)
            MarkerCardIconAction(
                icon = Icons.Default.Check,
                contentDescription = if (isCollected) "Снять отметку" else "Отметить собранным",
                active = isCollected,
                activeColor = LuxinOverlayColors.StatusTracking,
                onClick = onToggleCollected
            )
        }

        if (screenshot != null && !screenshot!!.isRecycled) {
            Image(
                bitmap = screenshot!!.asImageBitmap(),
                contentDescription = "Скриншот метки",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(132.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, LuxinOverlayColors.GoldBorderSoft, RoundedCornerShape(10.dp))
            )
        } else if (loadingPicture) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(92.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(LuxinOverlayColors.CardSurface)
                    .border(1.dp, LuxinOverlayColors.GoldBorderSoft, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Загрузка скриншота…",
                    style = LuxinOverlayTypography.Caption
                )
            }
        }
    }
}

@Composable
private fun MarkerCardIconAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit
) {
    val bg = if (active) activeColor else LuxinOverlayColors.CardSurface
    val border = if (active) activeColor else LuxinOverlayColors.GoldBorder
    val tint = if (active) LuxinOverlayColors.PanelSurfaceSolid else LuxinOverlayColors.CreamText

    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(bg)
                .border(1.dp, border, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
