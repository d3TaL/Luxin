package io.github.d3tal.luxin.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.data.FilterPresetSummary
import io.github.d3tal.luxin.data.wish.AccountWishSummary
import io.github.d3tal.luxin.data.wish.WishBannerGroup
import io.github.d3tal.luxin.tracker.LiveTrackingState
import io.github.d3tal.luxin.ui.PermissionState
import io.github.d3tal.luxin.ui.ReferencePackState
import io.github.d3tal.luxin.ui.components.ChipShape
import io.github.d3tal.luxin.ui.components.GoldProgressBar
import io.github.d3tal.luxin.ui.components.IconBadge
import io.github.d3tal.luxin.ui.components.LuxinCard
import io.github.d3tal.luxin.ui.components.SectionLabel
import io.github.d3tal.luxin.ui.components.StatusDot
import io.github.d3tal.luxin.ui.progress.AppProgressSummary
import io.github.d3tal.luxin.ui.theme.LuxinColors
import io.github.d3tal.luxin.ui.theme.Spacing
import io.github.d3tal.luxin.ui.wishes.WishPityBar
import io.github.d3tal.luxin.ui.wishes.wishFiveStarColor

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    permissions: PermissionState,
    pack: ReferencePackState,
    isKongyingReady: Boolean,
    isKongyingSyncing: Boolean,
    kongyingError: String?,
    isOverlayActive: Boolean,
    isCaptureActive: Boolean,
    liveTracking: LiveTrackingState,
    presets: List<FilterPresetSummary>,
    activeBroadFilterKeys: Set<String>,
    progress: AppProgressSummary,
    wishSummary: AccountWishSummary,
    onRequestOverlayPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onSyncKongying: () -> Unit,
    onImportPack: () -> Unit,
    onTogglePreset: (Long) -> Unit,
    onOpenPresets: () -> Unit,
    onOpenProgress: () -> Unit,
    onOpenWishes: () -> Unit,
    onStartSession: () -> Unit,
    onStopAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isAnyActive = isCaptureActive || isOverlayActive || liveTracking.enabled
    val missingOverlay = !permissions.overlay
    val missingNotifications = !permissions.notifications
    val missingKongying = !isKongyingReady
    val missingPack = !pack.installed
    val hasMissingItems = missingOverlay || missingNotifications || missingKongying || missingPack

    val (statusLabel, statusColor) = when {
        liveTracking.status == "error" -> (liveTracking.message.ifBlank { "Ошибка" }) to MaterialTheme.colorScheme.error
        liveTracking.enabled && liveTracking.status == "loading" -> "Подготовка…" to LuxinColors.extra.warning
        liveTracking.enabled -> "Оверлей активен" to LuxinColors.extra.success
        isCaptureActive || isOverlayActive -> "Оверлей активен" to LuxinColors.extra.success
        hasMissingItems -> "Требуется настройка" to LuxinColors.extra.warning
        else -> "Готов к запуску" to MaterialTheme.colorScheme.primary
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = Spacing.l)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(Spacing.m)
        ) {
            Spacer(Modifier.height(Spacing.s))

            // Brand header with live status pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.m)
                ) {
                    IconBadge(Icons.Default.Explore, size = 44)
                    Column {
                        Text(
                            text = "Luxin",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = if (isAnyActive) "Оверлей поверх игры" else "Интерактивный оверлей",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f)
                        )
                    }
                }
                StatusPill(label = statusLabel, color = statusColor)
            }

            // Readiness checklist — visible ONLY when something is missing
            if (hasMissingItems) {
                SectionLabel("Перед запуском")
                LuxinCard(contentPadding = 12) {
                    var shown = 0
                    @Composable
                    fun dividerIfNeeded() {
                        if (shown > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        shown++
                    }

                    if (missingOverlay) {
                        dividerIfNeeded()
                        ChecklistRow(
                            icon = Icons.Default.Layers,
                            title = "Поверх других окон",
                            subtitle = "Нужно для показа меток в игре",
                            actionLabel = "Включить",
                            onClick = onRequestOverlayPermission
                        )
                    }
                    if (missingNotifications) {
                        dividerIfNeeded()
                        ChecklistRow(
                            icon = Icons.Default.Notifications,
                            title = "Уведомления",
                            subtitle = "Для работы оверлея в фоне",
                            actionLabel = "Разрешить",
                            onClick = onRequestNotificationPermission
                        )
                    }
                    if (missingKongying) {
                        dividerIfNeeded()
                        ChecklistRow(
                            icon = Icons.Default.CloudDownload,
                            title = "База меток",
                            subtitle = kongyingError ?: "Загрузите каталог меток и предметов",
                            actionLabel = if (isKongyingSyncing) null else "Скачать",
                            loading = isKongyingSyncing,
                            isError = kongyingError != null,
                            onClick = onSyncKongying
                        )
                    }
                    if (missingPack) {
                        dividerIfNeeded()
                        ChecklistRow(
                            icon = Icons.Default.Map,
                            title = "Эталоны карты",
                            subtitle = pack.error ?: "Выберите архив для распознавания карты",
                            actionLabel = if (pack.importing) null else "Выбрать",
                            loading = pack.importing,
                            isError = pack.error != null,
                            onClick = onImportPack
                        )
                    }
                }
            }

            // Quick active presets selector
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = Spacing.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "АКТИВНЫЕ ПРЕСЕТЫ",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(start = Spacing.xs)
                )
                TextButton(onClick = onOpenPresets) {
                    Text(if (presets.isEmpty()) "Настроить" else "Все (${presets.size})")
                }
            }

            if (presets.isEmpty()) {
                LuxinCard(onClick = onOpenPresets) {
                    Text(
                        text = "Пресеты пока не созданы",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = "Выберите готовые (Окулусы, Сундуки) или соберите свой набор меток на вкладке «Пресеты».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s)
                ) {
                    for (preset in presets) {
                        val counts = progress.presetCounts[preset.id]
                        val label = if (counts != null && counts.total > 0) {
                            "${preset.name} · ${counts.collected}/${counts.total}"
                        } else {
                            preset.name
                        }
                        FilterChip(
                            selected = preset.enabled,
                            onClick = { onTogglePreset(preset.id) },
                            shape = ChipShape,
                            label = {
                                Text(
                                    text = label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = preset.enabled,
                                borderColor = MaterialTheme.colorScheme.outlineVariant,
                                selectedBorderColor = LuxinColors.extra.goldBorder
                            )
                        )
                    }
                }
                val activeCount = presets.count { it.enabled } + activeBroadFilterKeys.size
                if (activeCount == 0) {
                    Text(
                        text = "Ни один фильтр не выбран — на карте будут показаны все метки.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                        modifier = Modifier.padding(horizontal = Spacing.xs)
                    )
                } else if (activeBroadFilterKeys.isNotEmpty()) {
                    Text(
                        text = "Также активно категорий на карте: ${activeBroadFilterKeys.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = Spacing.xs)
                    )
                }
            }

            // Summary indicators: Map Progress + Wishes Pity side-by-side
            SectionLabel("Сводка")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.m)
            ) {
                // Map exploration progress card
                LuxinCard(
                    onClick = onOpenProgress,
                    contentPadding = 14,
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Карта",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "Открыть прогресс карты",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    val pct = if (progress.totalMarkers > 0) {
                        progress.totalCollected * 100f / progress.totalMarkers
                    } else 0f
                    Text(
                        text = "${progress.totalCollected}",
                        style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1
                    )
                    Text(
                        text = if (progress.totalMarkers > 0) {
                            "${"%.1f".format(pct)}% · из ${progress.totalMarkers}"
                        } else {
                            "собрано"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    GoldProgressBar(
                        fraction = if (progress.totalMarkers > 0) {
                            progress.totalCollected.toFloat() / progress.totalMarkers
                        } else 0f,
                        height = 6
                    )
                }

                // Wish counter pity card
                val charStats = wishSummary.characterEvent
                val weapStats = wishSummary.weaponEvent
                val showBanner = if (charStats.totalPulls > 0 || !wishSummary.hasData) charStats else weapStats
                val wishSubtitle: Pair<String, Color> = when {
                    !wishSummary.hasData -> "Добавить историю" to MaterialTheme.colorScheme.onSurfaceVariant
                    showBanner.isSoftPity -> "Софт-гарант" to LuxinColors.extra.warning
                    showBanner.banner == WishBannerGroup.CHARACTER_EVENT && showBanner.nextGuaranteed ->
                        "100% гарант" to wishFiveStarColor()
                    showBanner.banner == WishBannerGroup.CHARACTER_EVENT ->
                        "50/50 · всего ${wishSummary.totalPulls}" to MaterialTheme.colorScheme.onSurfaceVariant
                    else -> "${showBanner.banner.shortTitle} · ${wishSummary.totalPulls}" to MaterialTheme.colorScheme.onSurfaceVariant
                }
                LuxinCard(
                    onClick = onOpenWishes,
                    contentPadding = 14,
                    modifier = Modifier.weight(1f)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Молитвы",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 1
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = "Открыть счётчик молитв",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (wishSummary.hasData) "${showBanner.pity5}" else "—",
                            style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                            color = if (wishSummary.hasData && showBanner.isSoftPity) {
                                LuxinColors.extra.warning
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1
                        )
                        Text(
                            text = "/${showBanner.banner.hardPity5}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp),
                            maxLines = 1
                        )
                    }
                    Text(
                        text = wishSubtitle.first,
                        style = MaterialTheme.typography.bodySmall,
                        color = wishSubtitle.second,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    WishPityBar(
                        pity = if (wishSummary.hasData) showBanner.pity5 else 0,
                        softPity = showBanner.banner.softPity5,
                        hardPity = showBanner.banner.hardPity5,
                        height = 6
                    )
                }
            }

            Spacer(Modifier.height(Spacing.l))
        }

        // Primary CTA pinned in the thumb zone
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = Spacing.s, bottom = Spacing.l),
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Button(
                onClick = if (isAnyActive) onStopAll else onStartSession,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                shape = RoundedCornerShape(16.dp),
                colors = if (isAnyActive) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                } else {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                }
            ) {
                Icon(
                    imageVector = if (isAnyActive) Icons.Default.Stop else Icons.Default.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(Spacing.s))
                Text(
                    text = if (isAnyActive) "Остановить всё" else "Запустить",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }
    }
}

@Composable
private fun StatusPill(label: String, color: Color) {
    Surface(
        shape = CircleShape,
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.32f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Spacing.m, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusDot(color)
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ChecklistRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String?,
    onClick: () -> Unit,
    loading: Boolean = false,
    isError: Boolean = false
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Spacing.touch)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = !loading, onClick = onClick)
            .padding(vertical = Spacing.xs, horizontal = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(
                    if (isError) MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
                    else LuxinColors.extra.warning.copy(alpha = 0.14f)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isError) MaterialTheme.colorScheme.error else LuxinColors.extra.warning,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(Spacing.m))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.width(Spacing.s))
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier
                    .padding(end = Spacing.s)
                    .size(20.dp),
                strokeWidth = 2.dp
            )
        } else if (actionLabel != null) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
        }
    }
}
