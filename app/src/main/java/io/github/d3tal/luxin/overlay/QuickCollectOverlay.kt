package io.github.d3tal.luxin.overlay

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.data.KongyingCatalogStore
import io.github.d3tal.luxin.data.LocalizedNameResolver
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.ui.theme.LuxinOverlayColors
import io.github.d3tal.luxin.ui.theme.LuxinOverlayTypography

/**
 * Compact Genshin-styled floating quick-collect pill shown beside the minimap when the player
 * approaches an uncollected marker.
 */
@Composable
fun QuickCollectPill(
    target: QuickCollectTarget,
    manualOverrides: Map<Pair<String, Long>, String>,
    onCollect: (markerId: Long) -> Unit,
    onSkip: (markerId: Long) -> Unit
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

    var iconTick by remember { mutableIntStateOf(0) }
    val iconBitmap = remember(record.iconId, iconTick) {
        MapIconRepository.getCachedBitmapForIconId(context, record.iconId) { iconTick++ }
    }

    val pillShape = RoundedCornerShape(24.dp)
    val subtitle = if (target.layerMatch == MinimapLayerMatch.GENERIC_UNDERGROUND) {
        "Собрать · подз."
    } else {
        "Собрать · рядом"
    }

    Row(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 156.dp, max = 252.dp)
            .clip(pillShape)
            .background(LuxinOverlayColors.PanelSurface)
            .border(1.dp, LuxinOverlayColors.GoldAccent, pillShape),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Primary tap target: icon + name + Check action (>= 48dp tall)
        Row(
            modifier = Modifier
                .weight(1f, fill = false)
                .heightIn(min = 48.dp)
                .clickable { onCollect(record.id) }
                .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (iconBitmap != null && !iconBitmap.isRecycled) {
                Image(
                    bitmap = iconBitmap.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.size(26.dp)
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(LuxinOverlayColors.CardSurface)
                        .border(1.dp, LuxinOverlayColors.GoldAccent, CircleShape)
                )
            }

            Column(modifier = Modifier.weight(1f, fill = false)) {
                Text(
                    text = displayName,
                    style = LuxinOverlayTypography.Body.copy(
                        color = LuxinOverlayColors.CreamText,
                        fontWeight = FontWeight.SemiBold
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    style = LuxinOverlayTypography.Caption.copy(color = LuxinOverlayColors.GoldAccent),
                    maxLines = 1
                )
            }

            Spacer(Modifier.width(2.dp))

            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(LuxinOverlayColors.GoldAccent),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = "Собрать метку",
                    tint = LuxinOverlayColors.PanelSurfaceSolid,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        // Secondary action: skip for current session (full 44dp touch box)
        Box(
            modifier = Modifier
                .size(width = 40.dp, height = 48.dp)
                .clickable { onSkip(record.id) },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Пропустить",
                tint = LuxinOverlayColors.CreamMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}
