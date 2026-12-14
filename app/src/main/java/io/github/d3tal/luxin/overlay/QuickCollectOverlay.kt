package io.github.d3tal.luxin.overlay

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.QuestionMark
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.data.KongyingCatalogStore
import io.github.d3tal.luxin.data.LocalizedNameResolver
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.data.MarkerPictureLoader
import io.github.d3tal.luxin.ui.theme.LuxinOverlayColors
import io.github.d3tal.luxin.ui.theme.LuxinOverlayTypography

/** State for the enlarged full-screen hint screenshot preview. */
data class HintZoomPayload(
    val pictureUrl: String,
    val title: String
)

/**
 * Compact Genshin-styled floating quick-collect pill shown beside the minimap for the nearest
 * uncollected marker, with:
 * - Compact single-line footprint (~128–212 × 40 dp)
 * - Optional `?` button expanding a 220×124 dp screenshot preview to the right (or left near right edge)
 * - Compact neighbor switcher strip below when 2+ uncollected markers are within reach
 */
@Composable
fun QuickCollectPill(
    target: QuickCollectTarget,
    nearbyCandidates: List<QuickCollectTarget>,
    manualOverrides: Map<Pair<String, Long>, String>,
    hintExpanded: Boolean,
    expandToLeft: Boolean,
    onToggleHint: () -> Unit,
    onOpenZoom: (pictureUrl: String, title: String) -> Unit,
    onSelectNeighbor: (markerId: Long) -> Unit,
    onCollect: (markerId: Long) -> Unit
) {
    val context = LocalContext.current
    val record = target.record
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

    val hasPicture = remember(record.picture) { MarkerPictureLoader.isValidUrl(record.picture) }
    val showHintCard = hintExpanded && hasPicture

    var iconTick by remember { mutableIntStateOf(0) }
    val iconBitmap = remember(record.iconId, iconTick) {
        MapIconRepository.getCachedBitmapForIconId(context, record.iconId) { iconTick++ }
    }

    val pillShape = RoundedCornerShape(20.dp)

    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (showHintCard && expandToLeft) {
            QuickCollectHintCard(
                pictureUrl = record.picture,
                onClick = { onOpenZoom(record.picture, displayName) }
            )
        }

        Column(
            horizontalAlignment = if (expandToLeft) Alignment.End else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier
                    .height(40.dp)
                    .widthIn(min = 128.dp, max = 212.dp)
                    .clip(pillShape)
                    .background(LuxinOverlayColors.PanelSurface)
                    .border(1.dp, LuxinOverlayColors.GoldAccent, pillShape),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Leading icon + single-line name clickable to collect
                Row(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxHeight()
                        .clickable { onCollect(record.id) }
                        .padding(start = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (iconBitmap != null && !iconBitmap.isRecycled) {
                        Image(
                            bitmap = iconBitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(LuxinOverlayColors.CardSurface)
                                .border(1.dp, LuxinOverlayColors.GoldAccent, CircleShape)
                        )
                    }

                    Text(
                        text = displayName,
                        style = LuxinOverlayTypography.Body.copy(
                            color = LuxinOverlayColors.CreamText,
                            fontWeight = FontWeight.SemiBold
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Optional `?` hint toggle button (only when the marker has a screenshot URL)
                if (hasPicture) {
                    val hintBg = if (hintExpanded) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.CardSurface
                    val hintBorder = if (hintExpanded) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.GoldBorder
                    val hintTint = if (hintExpanded) LuxinOverlayColors.PanelSurfaceSolid else LuxinOverlayColors.CreamText
                    Box(
                        modifier = Modifier
                            .size(width = 34.dp, height = 40.dp)
                            .clickable(onClick = onToggleHint),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(hintBg)
                                .border(1.dp, hintBorder, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.QuestionMark,
                                contentDescription = if (hintExpanded) "Скрыть подсказку" else "Показать подсказку",
                                tint = hintTint,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }

                // Collect checkmark button
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 40.dp)
                        .clickable { onCollect(record.id) }
                        .padding(end = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(LuxinOverlayColors.GoldAccent),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "Собрать метку",
                            tint = LuxinOverlayColors.PanelSurfaceSolid,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            // Compact neighbor switcher strip when 2+ markers are close together
            if (nearbyCandidates.size > 1) {
                val stripShape = RoundedCornerShape(16.dp)
                Row(
                    modifier = Modifier
                        .clip(stripShape)
                        .background(LuxinOverlayColors.PanelSurface)
                        .border(1.dp, LuxinOverlayColors.GoldBorderSoft, stripShape)
                        .padding(horizontal = 4.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (candidate in nearbyCandidates) {
                        val isSelected = candidate.record.id == record.id
                        NeighborMarkerChip(
                            iconId = candidate.record.iconId,
                            selected = isSelected,
                            onClick = { onSelectNeighbor(candidate.record.id) }
                        )
                    }
                }
            }
        }

        if (showHintCard && !expandToLeft) {
            QuickCollectHintCard(
                pictureUrl = record.picture,
                onClick = { onOpenZoom(record.picture, displayName) }
            )
        }
    }
}

@Composable
private fun NeighborMarkerChip(
    iconId: Long,
    selected: Boolean,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val bmp = remember(iconId, tick) {
        MapIconRepository.getCachedBitmapForIconId(context, iconId) { tick++ }
    }
    val borderColor = if (selected) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.GoldBorderSoft
    val bgColor = if (selected) LuxinOverlayColors.GoldSubtleFill else LuxinOverlayColors.CardSurface

    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(bgColor)
            .border(width = if (selected) 1.5.dp else 1.dp, color = borderColor, shape = CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.size(20.dp)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (selected) LuxinOverlayColors.GoldAccent else LuxinOverlayColors.CreamMuted)
            )
        }
    }
}

/**
 * Compact floating top-center pill on the Big Map enabling marker selection mode in one tap
 * without opening the overlay menu. Does not block map panning/zooming outside its small bounds.
 */
@Composable
fun BigMapQuickSelectPill(
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = Modifier
            .heightIn(min = 38.dp)
            .clip(shape)
            .background(LuxinOverlayColors.PanelSurface)
            .border(1.dp, LuxinOverlayColors.GoldBorder, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = Icons.Default.TouchApp,
            contentDescription = null,
            tint = LuxinOverlayColors.GoldAccent,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = "Выбор меток",
            style = LuxinOverlayTypography.Body.copy(
                color = LuxinOverlayColors.CreamText,
                fontWeight = FontWeight.Medium
            ),
            maxLines = 1
        )
    }
}

@Composable
private fun QuickCollectHintCard(
    pictureUrl: String,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var bitmap by remember(pictureUrl) {
        mutableStateOf<Bitmap?>(MarkerPictureLoader.getCached(pictureUrl))
    }
    var loading by remember(pictureUrl) {
        mutableStateOf(bitmap == null)
    }

    LaunchedEffect(pictureUrl) {
        val cached = MarkerPictureLoader.getCached(pictureUrl)
        if (cached != null) {
            bitmap = cached
            loading = false
        } else {
            loading = true
            bitmap = MarkerPictureLoader.load(context, pictureUrl)
            loading = false
        }
    }

    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .width(220.dp)
            .height(124.dp)
            .clip(shape)
            .background(LuxinOverlayColors.PanelSurface)
            .border(1.dp, LuxinOverlayColors.GoldBorder, shape)
            .clickable(enabled = bitmap != null && !bitmap!!.isRecycled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        val bmp = bitmap
        when {
            bmp != null && !bmp.isRecycled -> {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "Скриншот подсказки",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(LuxinOverlayColors.PanelSurface),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.ZoomIn,
                        contentDescription = "Увеличить",
                        tint = LuxinOverlayColors.GoldAccent,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            loading -> {
                Text(
                    text = "Загрузка подсказки…",
                    style = LuxinOverlayTypography.Caption,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(12.dp)
                )
            }
            else -> {
                Text(
                    text = "Нет в офлайн-кэше",
                    style = LuxinOverlayTypography.Caption.copy(color = LuxinOverlayColors.CreamMuted),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
    }
}

/**
 * Full-screen dimmed lightbox for inspecting the hint screenshot at ~60% screen height.
 * Tapping anywhere closes it and returns immediately to gameplay.
 */
@Composable
fun QuickCollectHintZoomOverlay(
    payload: HintZoomPayload,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var bitmap by remember(payload.pictureUrl) {
        mutableStateOf<Bitmap?>(MarkerPictureLoader.getCached(payload.pictureUrl))
    }

    LaunchedEffect(payload.pictureUrl) {
        if (bitmap == null) {
            bitmap = MarkerPictureLoader.load(context, payload.pictureUrl)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xA6000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss
            )
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        val cardShape = RoundedCornerShape(16.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth(0.72f)
                .fillMaxHeight(0.66f)
                .clip(cardShape)
                .background(LuxinOverlayColors.PanelSurface)
                .border(1.dp, LuxinOverlayColors.GoldAccent, cardShape)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = payload.title,
                    style = LuxinOverlayTypography.Title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(LuxinOverlayColors.CardSurface)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Закрыть",
                        tint = LuxinOverlayColors.CreamText,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(LuxinOverlayColors.CardSurface),
                contentAlignment = Alignment.Center
            ) {
                val bmp = bitmap
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Подсказка (крупно)",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        text = "Нет в офлайн-кэше",
                        style = LuxinOverlayTypography.Body.copy(color = LuxinOverlayColors.CreamMuted)
                    )
                }
            }

            Text(
                text = "Нажмите в любом месте, чтобы закрыть",
                style = LuxinOverlayTypography.Caption
            )
        }
    }
}
