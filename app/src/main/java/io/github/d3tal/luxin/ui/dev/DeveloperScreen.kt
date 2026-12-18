package io.github.d3tal.luxin.ui.dev

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.capture.CaptureResult
import io.github.d3tal.luxin.capture.CaptureService
import io.github.d3tal.luxin.diagnostics.BigMapFrameDumpCard
import io.github.d3tal.luxin.diagnostics.DiagnosticLogExportCard
import io.github.d3tal.luxin.diagnostics.PackV2BenchmarkCard
import io.github.d3tal.luxin.overlay.OverlayPrefsStore
import io.github.d3tal.luxin.overlay.OverlayService
import io.github.d3tal.luxin.tracker.LiveTrackingState
import io.github.d3tal.luxin.tracker.NativeSplitTracker
import io.github.d3tal.luxin.tracker.formatTrackingHud
import io.github.d3tal.luxin.ui.ReferencePackState
import io.github.d3tal.luxin.ui.components.LuxinCard
import io.github.d3tal.luxin.ui.components.StatusDot
import io.github.d3tal.luxin.ui.components.SwitchRow
import io.github.d3tal.luxin.ui.theme.LuxinColors
import io.github.d3tal.luxin.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Hidden developer screen (unlocked via 7 taps on the app version in Settings).
 * Houses all diagnostic tools moved out of the old CaptureSpikeScreen.
 */
@Composable
fun DeveloperScreen(
    developerMode: Boolean,
    hasOverlayPermission: Boolean,
    isOverlayActive: Boolean,
    isCaptureActive: Boolean,
    captureResult: CaptureResult?,
    liveTracking: LiveTrackingState,
    pack: ReferencePackState,
    onRequestOverlayPermission: () -> Unit,
    onRequestCaptureOnly: () -> Unit,
    onImportPack: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    var nativeJniStatus by remember { mutableStateOf("Проверка…") }

    LaunchedEffect(Unit) {
        nativeJniStatus = withContext(Dispatchers.Default) {
            try {
                NativeSplitTracker().use { it.runSelfTest() }
            } catch (e: Throwable) {
                "JNI Error: ${e.message}"
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.s, vertical = Spacing.s),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                }
                Text(
                    text = "Для разработчика",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Spacing.l),
                verticalArrangement = Arrangement.spacedBy(Spacing.m)
            ) {
                LuxinCard {
                    SwitchRow(
                        title = "Режим разработчика",
                        description = "Также включает инженерный HUD в меню оверлея",
                        checked = developerMode,
                        onCheckedChange = { enabled ->
                            OverlayPrefsStore.update(context) { it.copy(developerMode = enabled) }
                            if (!enabled) onBack()
                        }
                    )
                }

                // C++ JNI self-test
                LuxinCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(Spacing.s))
                        Text("Ядро C++17 (JNI)", style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = nativeJniStatus,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (nativeJniStatus.startsWith("OK")) {
                            LuxinColors.extra.success
                        } else {
                            LuxinColors.extra.warning
                        }
                    )
                }

                // Live tracker telemetry & manual controls
                LuxinCard {
                    Text("Живой трекер — диагностика", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = pack.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    pack.error?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    OutlinedButton(
                        onClick = onImportPack,
                        enabled = !pack.importing && !liveTracking.enabled,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (pack.importing) "Импорт эталонов…" else "Импортировать ZIP эталонов")
                    }
                    Button(
                        onClick = {
                            if (liveTracking.enabled) CaptureService.stopTracking(context)
                            else CaptureService.startTracking(context)
                        },
                        enabled = isCaptureActive && !pack.importing,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (liveTracking.enabled) "Остановить трекер" else "Запустить трекер вручную")
                    }
                    Text(
                        text = formatTrackingHud(liveTracking),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Existing diagnostic cards
                DiagnosticLogExportCard()
                PackV2BenchmarkCard()
                BigMapFrameDumpCard(isCaptureActive = isCaptureActive)

                // Manual overlay control
                LuxinCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(Spacing.s))
                        Text("Системный оверлей (вручную)", style = MaterialTheme.typography.titleMedium)
                    }
                    DevStatusRow(
                        label = "Разрешение «Поверх других окон»",
                        active = hasOverlayPermission,
                        activeText = "Предоставлено",
                        inactiveText = "Требуется"
                    )
                    if (!hasOverlayPermission) {
                        Button(
                            onClick = onRequestOverlayPermission,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Открыть настройки разрешений")
                        }
                    } else {
                        DevStatusRow(
                            label = "Служба оверлея",
                            active = isOverlayActive,
                            activeText = "Отображается",
                            inactiveText = "Скрыта"
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                        ) {
                            Button(
                                onClick = { OverlayService.start(context) },
                                enabled = !isOverlayActive,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Показать") }
                            OutlinedButton(
                                onClick = { OverlayService.stop(context) },
                                enabled = isOverlayActive,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.weight(1f)
                            ) { Text("Скрыть") }
                        }
                    }
                }

                // Manual MediaProjection capture control
                LuxinCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.CameraAlt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(Spacing.s))
                        Text("Захват экрана (MediaProjection)", style = MaterialTheme.typography.titleMedium)
                    }
                    DevStatusRow(
                        label = "Служба захвата",
                        active = isCaptureActive,
                        activeText = "Активна",
                        inactiveText = "Остановлена"
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                    ) {
                        Button(
                            onClick = onRequestCaptureOnly,
                            enabled = !isCaptureActive,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("Запустить") }
                        OutlinedButton(
                            onClick = { CaptureService.stop(context) },
                            enabled = isCaptureActive,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text("Остановить") }
                    }
                }

                // Snapshot & overlay leak check
                LuxinCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(Spacing.s))
                        Text("Проверка захвата и утечек оверлея", style = MaterialTheme.typography.titleMedium)
                    }
                    Button(
                        onClick = { CaptureService.takeSnapshot(context, hideOverlayDuringCapture = false) },
                        enabled = isCaptureActive,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Снимок (обычный)")
                    }
                    OutlinedButton(
                        onClick = { CaptureService.takeSnapshot(context, hideOverlayDuringCapture = true) },
                        enabled = isCaptureActive,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Снимок (скрыть оверлей на 1 кадр)")
                    }
                    if (captureResult != null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        DevCaptureResultView(result = captureResult)
                    }
                }

                Spacer(Modifier.height(Spacing.xl))
            }
        }
    }
}

@Composable
private fun DevStatusRow(
    label: String,
    active: Boolean,
    activeText: String,
    inactiveText: String
) {
    val color = if (active) LuxinColors.extra.success else MaterialTheme.colorScheme.error
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f)
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StatusDot(color)
            Text(
                text = if (active) activeText else inactiveText,
                style = MaterialTheme.typography.labelMedium,
                color = color
            )
        }
    }
}

@Composable
private fun DevCaptureResultView(result: CaptureResult) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
        Text(
            text = "Результат анализа кадра (${result.timestamp}):",
            style = MaterialTheme.typography.titleSmall
        )
        if (result.error != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                Text(
                    text = result.error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        } else {
            Text(
                text = "Кадр: ${result.width} × ${result.height} | ${result.captureMs} мс",
                style = MaterialTheme.typography.bodySmall
            )
            val tint = if (result.overlayLeaked) MaterialTheme.colorScheme.error else LuxinColors.extra.warning
            Surface(
                color = tint.copy(alpha = 0.16f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(Spacing.m),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                ) {
                    Icon(
                        imageVector = if (result.overlayLeaked) Icons.Default.Warning else Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = tint
                    )
                    Column {
                        Text(
                            text = when {
                                !result.markerChecked -> "Проверка метки недоступна"
                                result.overlayLeaked -> "Тестовая метка обнаружена"
                                else -> "Тестовая метка не найдена"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = tint
                        )
                        Text(
                            text = "${result.magentaPixelCount} пурпурных px. ${result.markerCheckNote}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
            if (result.filePath.isNotEmpty()) {
                Text(
                    text = "Файл:\n${result.filePath}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
