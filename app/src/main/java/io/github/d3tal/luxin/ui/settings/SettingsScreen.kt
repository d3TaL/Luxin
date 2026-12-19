package io.github.d3tal.luxin.ui.settings

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Map
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.data.LuxinModuleInfo
import io.github.d3tal.luxin.data.SyncSummary
import io.github.d3tal.luxin.overlay.AppThemeMode
import io.github.d3tal.luxin.overlay.HandleSide
import io.github.d3tal.luxin.overlay.MarkerCardPlacement
import io.github.d3tal.luxin.overlay.OverlayPreferences
import io.github.d3tal.luxin.overlay.OverlayPrefsStore
import io.github.d3tal.luxin.ui.ReferencePackState
import io.github.d3tal.luxin.ui.components.IconBadge
import io.github.d3tal.luxin.ui.components.LuxinCard
import io.github.d3tal.luxin.ui.components.NavRow
import io.github.d3tal.luxin.ui.components.ScreenHeader
import io.github.d3tal.luxin.ui.components.SectionLabel
import io.github.d3tal.luxin.ui.components.StatusDot
import io.github.d3tal.luxin.ui.components.SwitchRow
import io.github.d3tal.luxin.ui.presets.MarkerPicturesSyncCard
import io.github.d3tal.luxin.ui.theme.LuxinColors
import io.github.d3tal.luxin.ui.theme.Spacing

private const val DEV_MODE_TAPS_REQUIRED = 7

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    prefs: OverlayPreferences,
    syncSummary: SyncSummary,
    isKongyingSyncing: Boolean,
    pack: ReferencePackState,
    isTrackingActive: Boolean,
    appVersionName: String,
    appsampleModule: LuxinModuleInfo?,
    wishModule: LuxinModuleInfo?,
    onSyncKongying: () -> Unit,
    onImportPack: () -> Unit,
    onOpenProgress: () -> Unit,
    onOpenWishes: () -> Unit,
    onOpenDeveloper: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var versionTapCount by remember { mutableIntStateOf(0) }

    fun updatePrefs(transform: (OverlayPreferences) -> OverlayPreferences) {
        OverlayPrefsStore.update(context, transform)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Spacing.l),
        verticalArrangement = Arrangement.spacedBy(Spacing.m)
    ) {
        ScreenHeader(
            title = "Настройки",
            subtitle = "Оформление, оверлей и офлайн-данные"
        )

        // Appearance
        SectionLabel("Оформление")
        LuxinCard {
            Text(
                text = "Тема приложения",
                style = MaterialTheme.typography.titleMedium
            )
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val options = listOf(
                    AppThemeMode.SYSTEM to "Система",
                    AppThemeMode.DARK to "Тёмная",
                    AppThemeMode.LIGHT to "Светлая"
                )
                options.forEachIndexed { idx, (mode, label) ->
                    SegmentedButton(
                        selected = prefs.appThemeMode == mode,
                        onClick = { updatePrefs { it.copy(appThemeMode = mode) } },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = options.size),
                        label = { Text(label, maxLines = 1) }
                    )
                }
            }
            Text(
                text = "Игровой оверлей всегда остаётся тёмным полупрозрачным, чтобы не терять читаемость поверх игры.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Overlay & launch
        SectionLabel("Оверлей и запуск")
        LuxinCard {
            SwitchRow(
                title = "Автозапуск Genshin Impact",
                description = "Открывать игру сразу после запуска",
                checked = prefs.autoLaunchGenshin,
                onCheckedChange = { enabled -> updatePrefs { it.copy(autoLaunchGenshin = enabled) } }
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text(
                    text = "Карточка метки на большой карте",
                    style = MaterialTheme.typography.bodyLarge
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = prefs.markerCardPlacement == MarkerCardPlacement.BOTTOM_CENTER,
                        onClick = { updatePrefs { it.copy(markerCardPlacement = MarkerCardPlacement.BOTTOM_CENTER) } },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        label = { Text("Снизу по центру", maxLines = 1) }
                    )
                    SegmentedButton(
                        selected = prefs.markerCardPlacement == MarkerCardPlacement.NEAR_MARKER,
                        onClick = { updatePrefs { it.copy(markerCardPlacement = MarkerCardPlacement.NEAR_MARKER) } },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        label = { Text("Рядом с меткой", maxLines = 1) }
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text(
                    text = "Сторона ручки оверлея",
                    style = MaterialTheme.typography.bodyLarge
                )
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = prefs.handleSide == HandleSide.LEFT,
                        onClick = { updatePrefs { it.copy(handleSide = HandleSide.LEFT) } },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        label = { Text("Слева", maxLines = 1) }
                    )
                    SegmentedButton(
                        selected = prefs.handleSide == HandleSide.RIGHT,
                        onClick = { updatePrefs { it.copy(handleSide = HandleSide.RIGHT) } },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        label = { Text("Справа", maxLines = 1) }
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Text(
                text = "Слои оверлея",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            SwitchRow(
                title = "Метки миникарты",
                checked = prefs.showMinimapMarkers,
                onCheckedChange = { v -> updatePrefs { it.copy(showMinimapMarkers = v) } }
            )
            SwitchRow(
                title = "Стрелки направлений",
                description = "Указатели к ближайшим меткам за пределами миникарты",
                checked = prefs.showMinimapDirections,
                onCheckedChange = { v -> updatePrefs { it.copy(showMinimapDirections = v) } }
            )
            SwitchRow(
                title = "Быстрый сбор",
                description = "Кнопка отметки ближайшей метки одним нажатием",
                checked = prefs.showQuickCollectButton,
                onCheckedChange = { v -> updatePrefs { it.copy(showQuickCollectButton = v) } }
            )
            SwitchRow(
                title = "Метки большой карты",
                checked = prefs.showBigMapMarkers,
                onCheckedChange = { v -> updatePrefs { it.copy(showBigMapMarkers = v) } }
            )
            SwitchRow(
                title = "Собранные приглушённо",
                description = "Показывать уже отмеченные метки полупрозрачными",
                checked = prefs.showCollectedDimmed,
                onCheckedChange = { v -> updatePrefs { it.copy(showCollectedDimmed = v) } }
            )
        }

        // Data & cache (directly on screen)
        SectionLabel("Данные и кэш")

        LuxinCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Default.CloudDownload, size = 36)
                Spacer(Modifier.width(Spacing.m))
                Column(Modifier.weight(1f)) {
                    Text("База меток", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = syncSummary.status,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (syncSummary.areaCount > 0 || syncSummary.itemCount > 0) {
                Text(
                    text = "Областей: ${syncSummary.areaCount} · Предметов: ${syncSummary.itemCount} · " +
                        "Меток: ${syncSummary.markerCountSample} (подземных: ${syncSummary.undergroundMarkerCount})",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            syncSummary.error?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Button(
                onClick = onSyncKongying,
                enabled = !isKongyingSyncing,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Spacing.touch)
            ) {
                if (isKongyingSyncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(Spacing.s))
                    Text("Синхронизация…")
                } else {
                    Text("Синхронизировать базу")
                }
            }
        }

        LuxinCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(Icons.Default.Map, size = 36)
                Spacer(Modifier.width(Spacing.m))
                Column(Modifier.weight(1f)) {
                    Text("Эталоны карты", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = pack.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            pack.error?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (isTrackingActive) {
                Text(
                    text = "Остановите оверлей перед заменой набора эталонов.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = onImportPack,
                enabled = !pack.importing && !isTrackingActive,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Spacing.touch)
            ) {
                if (pack.importing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(Spacing.s))
                    Text("Импорт эталонов…")
                } else {
                    Text("Выбрать архив эталонов")
                }
            }
        }

        MarkerPicturesSyncCard()

        // Modules
        SectionLabel("Модули")
        LuxinCard {
            val installed = appsampleModule != null
            val directReady = appsampleModule?.supportsDirectImport == true
            val dotColor = when {
                directReady -> LuxinColors.extra.success
                installed -> LuxinColors.extra.warning
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val moduleSubtitle = when {
                directReady -> "Установлен · прямой импорт доступен на вкладке «Прогресс»"
                installed -> "Требуется обновление модуля"
                else -> "Не установлен · добавляет прямой импорт на вкладке «Прогресс»"
            }
            NavRow(
                title = "Модуль AppSample",
                description = moduleSubtitle,
                icon = Icons.Default.Extension,
                onClick = { if (directReady) onOpenProgress() }
            ) {
                StatusDot(dotColor)
                if (directReady) {
                    Spacer(Modifier.width(Spacing.s))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            val wishInstalled = wishModule != null
            val wishReady = wishModule?.supportsDirectImport == true
            val wishDotColor = when {
                wishReady -> LuxinColors.extra.success
                wishInstalled -> LuxinColors.extra.warning
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            val wishSubtitle = when {
                wishReady -> "Установлен · загрузка истории доступна в разделе «Молитвы»"
                wishInstalled -> "Требуется обновление модуля"
                else -> "Не установлен · позволяет загружать историю молитв прямо из игры"
            }
            NavRow(
                title = "Модуль молитв",
                description = wishSubtitle,
                icon = Icons.Default.Extension,
                onClick = { if (wishReady) onOpenWishes() }
            ) {
                StatusDot(wishDotColor)
                if (wishReady) {
                    Spacer(Modifier.width(Spacing.s))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // About
        SectionLabel("О приложении")
        LuxinCard {
            NavRow(
                title = "Версия",
                description = "Luxin $appVersionName",
                icon = Icons.Default.Info,
                onClick = {
                    if (prefs.developerMode) {
                        Toast.makeText(context, "Режим разработчика уже включён", Toast.LENGTH_SHORT).show()
                    } else {
                        versionTapCount++
                        val remaining = DEV_MODE_TAPS_REQUIRED - versionTapCount
                        when {
                            remaining <= 0 -> {
                                versionTapCount = 0
                                updatePrefs { it.copy(developerMode = true) }
                                Toast.makeText(context, "Режим разработчика включён", Toast.LENGTH_SHORT).show()
                            }
                            remaining <= 3 -> {
                                Toast.makeText(
                                    context,
                                    "До режима разработчика осталось нажатий: $remaining",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }
            )

            if (prefs.developerMode) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                NavRow(
                    title = "Для разработчика",
                    description = "Телеметрия трекера, логи, бенчмарк, дамп кадров",
                    icon = Icons.Default.Code,
                    onClick = onOpenDeveloper
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        Spacer(Modifier.height(Spacing.xl))
    }
}
