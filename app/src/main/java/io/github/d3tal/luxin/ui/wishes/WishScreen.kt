package io.github.d3tal.luxin.ui.wishes

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.d3tal.luxin.data.ImportMode
import io.github.d3tal.luxin.data.LuxinModuleBridge
import io.github.d3tal.luxin.data.LuxinModuleInfo
import io.github.d3tal.luxin.data.wish.BannerSyncStatus
import io.github.d3tal.luxin.data.wish.BannerWishStats
import io.github.d3tal.luxin.data.wish.FiveStarOutcome
import io.github.d3tal.luxin.data.wish.WishBannerGroup
import io.github.d3tal.luxin.data.wish.WishDataSnapshot
import io.github.d3tal.luxin.data.wish.WishPullWithPity
import io.github.d3tal.luxin.data.wish.WishRepository
import io.github.d3tal.luxin.data.wish.WishSyncUiState
import io.github.d3tal.luxin.ui.components.ChipShape
import io.github.d3tal.luxin.ui.components.EmptyState
import io.github.d3tal.luxin.ui.components.IconBadge
import io.github.d3tal.luxin.ui.components.LuxinCard
import io.github.d3tal.luxin.ui.components.NavRow
import io.github.d3tal.luxin.ui.components.SectionLabel
import io.github.d3tal.luxin.ui.theme.LuxinColors
import io.github.d3tal.luxin.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val FiveStarDark = Color(0xFFE5A93C)
private val FiveStarLight = Color(0xFFB4720C)
private val FourStarDark = Color(0xFFA78BFA)
private val FourStarLight = Color(0xFF6D4AC7)

@Composable
fun wishFiveStarColor(): Color = if (LuxinColors.extra.isDark) FiveStarDark else FiveStarLight

@Composable
fun wishFourStarColor(): Color = if (LuxinColors.extra.isDark) FourStarDark else FourStarLight

/**
 * Rounded pity progress bar with a subtle soft-pity tick mark (74/90 or 63/80).
 * Switches to warm amber once in soft-pity range.
 */
@Composable
fun WishPityBar(
    pity: Int,
    softPity: Int,
    hardPity: Int,
    modifier: Modifier = Modifier,
    height: Int = 8
) {
    val fraction = if (hardPity > 0) (pity.toFloat() / hardPity).coerceIn(0f, 1f) else 0f
    val softFraction = if (hardPity > 0) (softPity.toFloat() / hardPity).coerceIn(0f, 1f) else 0.8f
    val inSoftPity = pity >= softPity
    val fillColor = if (inSoftPity) LuxinColors.extra.warning else MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val tickColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(height.dp)
    ) {
        val radius = size.height / 2f
        val corner = CornerRadius(radius, radius)
        drawRoundRect(color = trackColor, size = size, cornerRadius = corner)
        if (fraction > 0f && size.width > 0f) {
            val fillW = (size.width * fraction).coerceIn(size.height.coerceAtMost(size.width), size.width)
            drawRoundRect(color = fillColor, size = Size(fillW, size.height), cornerRadius = corner)
        }
        val tickX = size.width * softFraction
        drawLine(
            color = tickColor,
            start = Offset(tickX, 0f),
            end = Offset(tickX, size.height),
            strokeWidth = 1.5.dp.toPx()
        )
    }
}

/**
 * Main Wish Counter content rendered inside the Progress tab when "Молитвы" is selected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WishCounterContent(
    wishSnapshot: WishDataSnapshot,
    syncState: WishSyncUiState,
    wishModule: LuxinModuleInfo?,
    darkTheme: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedBannerCode by rememberSaveable { mutableStateOf(WishBannerGroup.CHARACTER_EVENT.code) }
    val selectedBanner = remember(selectedBannerCode) {
        WishBannerGroup.fromRawGachaType(selectedBannerCode) ?: WishBannerGroup.CHARACTER_EVENT
    }

    var importMode by remember { mutableStateOf(ImportMode.MERGE) }
    var isImportingFile by remember { mutableStateOf(false) }
    var isExportingFile by remember { mutableStateOf(false) }
    var feedbackSuccess by remember { mutableStateOf<String?>(null) }
    var feedbackError by remember { mutableStateOf<String?>(null) }

    var showTransferSheet by remember { mutableStateOf(false) }
    var showManualUrlDialog by remember { mutableStateOf(false) }
    var showFullHistory by remember { mutableStateOf(false) }
    var showAccountMenu by remember { mutableStateOf(false) }
    var confirmDeleteUid by remember { mutableStateOf<String?>(null) }
    var pendingFullScan by remember { mutableStateOf(false) }

    val directWishModule = wishModule?.takeIf { it.supportsDirectImport }

    val wishModuleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val extracted = LuxinModuleBridge.extractWishResult(result.data)
        if (extracted == null) {
            feedbackError = "Модуль молитв не вернул ссылку"
            return@rememberLauncherForActivityResult
        }
        feedbackError = null
        feedbackSuccess = null
        WishRepository.syncFromWishUrl(
            context = context,
            rawUrl = extracted.wishUrl,
            preferredEndpoint = extracted.apiEndpoint,
            fullScan = pendingFullScan
        )
        pendingFullScan = false
    }

    val importFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        feedbackError = null
        feedbackSuccess = null
        isImportingFile = true
        scope.launch {
            try {
                runCatching {
                    val bytes = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: error("Не удалось прочитать файл")
                    }
                    WishRepository.importFromBytes(context, bytes, importMode)
                }.onSuccess { report ->
                    feedbackSuccess = report.toUserMessage()
                }.onFailure { err ->
                    feedbackError = err.message ?: "Ошибка импорта файла"
                }
            } finally {
                isImportingFile = false
            }
        }
    }

    val exportPaimonXlsxLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        )
    ) { uri ->
        val uid = wishSnapshot.selectedUid
        if (uri == null || uid.isBlank()) return@rememberLauncherForActivityResult
        isExportingFile = true
        scope.launch {
            try {
                runCatching {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            WishRepository.exportToPaimonXlsx(context, uid, out)
                        } ?: error("Не удалось открыть файл для записи")
                    }
                }.onSuccess {
                    Toast.makeText(context, "Файл для Paimon.moe сохранён", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    feedbackError = err.message ?: "Ошибка экспорта"
                }
            } finally {
                isExportingFile = false
            }
        }
    }

    val exportUigfLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val uid = wishSnapshot.selectedUid
        if (uri == null || uid.isBlank()) return@rememberLauncherForActivityResult
        isExportingFile = true
        scope.launch {
            try {
                runCatching {
                    val jsonText = WishRepository.exportToUigfJson(context, uid)
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(jsonText.toByteArray(Charsets.UTF_8))
                        } ?: error("Не удалось открыть файл для записи")
                    }
                }.onSuccess {
                    Toast.makeText(context, "Файл UIGF сохранён", Toast.LENGTH_SHORT).show()
                }.onFailure { err ->
                    feedbackError = err.message ?: "Ошибка экспорта"
                }
            } finally {
                isExportingFile = false
            }
        }
    }

    val importMimeTypes = remember {
        arrayOf(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/json",
            "text/plain",
            "application/octet-stream",
            "*/*"
        )
    }

    fun triggerUpdateFromGame(fullScan: Boolean = false) {
        if (syncState.running) return
        if (directWishModule != null) {
            pendingFullScan = fullScan
            runCatching {
                wishModuleLauncher.launch(LuxinModuleBridge.createWishFetchIntent(directWishModule, darkTheme))
            }.onFailure { err ->
                feedbackError = "Не удалось открыть модуль молитв: ${err.message}"
            }
        } else {
            showManualUrlDialog = true
        }
    }

    val summary = wishSnapshot.summary
    val availableBanners = remember(summary) {
        if (summary.beginners.totalPulls > 0) {
            WishBannerGroup.PRIMARY_TABS + WishBannerGroup.BEGINNERS
        } else {
            WishBannerGroup.PRIMARY_TABS
        }
    }
    val activeStats = summary.byBanner[selectedBanner] ?: BannerWishStats(selectedBanner)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = Spacing.xxl),
        verticalArrangement = Arrangement.spacedBy(Spacing.m)
    ) {
        // Live sync progress card
        if (syncState.running) {
            item(key = "sync_running") {
                WishSyncProgressCard(
                    syncState = syncState,
                    onCancel = { WishRepository.cancelSync() }
                )
            }
        }

        // Sync result or import feedback banners
        val bannerOk = syncState.statusMessage?.takeIf { !syncState.running } ?: feedbackSuccess
        val bannerErr = syncState.errorMessage?.takeIf { !syncState.running } ?: feedbackError
        if (bannerOk != null || bannerErr != null) {
            item(key = "feedback_banner") {
                WishFeedbackBanner(
                    successText = bannerOk,
                    newFiveStars = if (!syncState.running) syncState.newFiveStars else emptyList(),
                    errorText = bannerErr,
                    onDismiss = {
                        feedbackSuccess = null
                        feedbackError = null
                        WishRepository.clearSyncFeedback()
                    }
                )
            }
        }

        if (!summary.hasData) {
            // Welcoming empty state with clear actions
            item(key = "empty_wishes") {
                LuxinCard {
                    EmptyState(
                        icon = Icons.Default.AutoAwesome,
                        title = "История молитв",
                        message = "Отслеживайте гарант, выигрыши 50/50 и статистику круток. Данные хранятся локально на устройстве."
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(Spacing.s)
                        ) {
                            Button(
                                onClick = { triggerUpdateFromGame(false) },
                                enabled = !syncState.running && !isImportingFile,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = Spacing.touch)
                            ) {
                                Icon(
                                    imageVector = if (directWishModule != null) Icons.Default.Extension else Icons.Default.Link,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(Spacing.s))
                                Text(if (directWishModule != null) "Загрузить из игры" else "Загрузить по ссылке")
                            }
                            OutlinedButton(
                                onClick = { importFileLauncher.launch(importMimeTypes) },
                                enabled = !syncState.running && !isImportingFile,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = Spacing.touch)
                            ) {
                                Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(Spacing.s))
                                Text(if (isImportingFile) "Импорт…" else "Импорт из Paimon.moe")
                            }
                            if (directWishModule != null) {
                                TextButton(
                                    onClick = { showManualUrlDialog = true },
                                    modifier = Modifier.align(Alignment.CenterHorizontally)
                                ) {
                                    Text("Вставить ссылку вручную")
                                }
                            }
                        }
                    }
                }
            }
        } else {
            // Compact account & action toolbar
            item(key = "wish_toolbar") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Box {
                        val acct = wishSnapshot.activeAccount
                        val uidLabel = formatAccountLabel(wishSnapshot.selectedUid)
                        val updatedText = acct?.lastSyncedAt?.takeIf { it > 0L }?.let { formatShortDate(it) }
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = wishSnapshot.accounts.size > 1) { showAccountMenu = true }
                                .padding(horizontal = Spacing.xs, vertical = Spacing.xs),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = uidLabel,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onBackground
                                    )
                                    if (wishSnapshot.accounts.size > 1) {
                                        Icon(
                                            imageVector = Icons.Default.KeyboardArrowDown,
                                            contentDescription = "Сменить аккаунт",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                if (updatedText != null) {
                                    Text(
                                        text = "Обновлено $updatedText",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f)
                                    )
                                }
                            }
                        }

                        DropdownMenu(
                            expanded = showAccountMenu,
                            onDismissRequest = { showAccountMenu = false }
                        ) {
                            for (a in wishSnapshot.accounts) {
                                DropdownMenuItem(
                                    text = { Text(formatAccountLabel(a.uid)) },
                                    onClick = {
                                        showAccountMenu = false
                                        WishRepository.selectAccount(a.uid)
                                    }
                                )
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                        IconButton(
                            onClick = { triggerUpdateFromGame(false) },
                            enabled = !syncState.running
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Обновить из игры",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                        IconButton(onClick = { showTransferSheet = true }) {
                            Icon(
                                imageVector = Icons.Default.SwapVert,
                                contentDescription = "Импорт и экспорт",
                                tint = MaterialTheme.colorScheme.onBackground
                            )
                        }
                    }
                }
            }

            // Banner filter chips
            item(key = "banner_chips") {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                ) {
                    items(availableBanners, key = { it.code }) { banner ->
                        val st = summary.byBanner[banner]
                        val selected = banner == selectedBanner
                        val chipLabel = if (st != null && st.totalPulls > 0) {
                            "${banner.shortTitle} · ${st.pity5}"
                        } else {
                            banner.shortTitle
                        }
                        FilterChip(
                            selected = selected,
                            onClick = { selectedBannerCode = banner.code },
                            shape = ChipShape,
                            label = { Text(chipLabel, maxLines = 1) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            ),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = MaterialTheme.colorScheme.outlineVariant,
                                selectedBorderColor = LuxinColors.extra.goldBorder
                            )
                        )
                    }
                }
            }

            // Hero pity card for active banner
            item(key = "hero_pity_${selectedBanner.code}") {
                BannerHeroPityCard(stats = activeStats)
            }

            // 5★ history section
            item(key = "five_star_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Spacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "ИСТОРИЯ 5★",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = Spacing.xs)
                    )
                    if (activeStats.totalPulls > 0) {
                        TextButton(onClick = { showFullHistory = true }) {
                            Text("Вся история (${activeStats.totalPulls})")
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            item(key = "five_star_list_${selectedBanner.code}") {
                if (activeStats.fiveStarHistory.isEmpty()) {
                    LuxinCard {
                        Text(
                            text = if (activeStats.totalPulls == 0) {
                                "На этом баннере пока нет сохранённых молитв."
                            } else {
                                "5★ предметы на этом баннере ещё не выпадали."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LuxinCard(contentPadding = 12) {
                        activeStats.fiveStarHistory.forEachIndexed { idx, entry ->
                            if (idx > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            FiveStarPullRow(
                                entry = entry,
                                softPity = activeStats.banner.softPity5
                            )
                        }
                    }
                }
            }

            // Bottom quick action bar
            item(key = "bottom_actions") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = Spacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.s)
                ) {
                    Button(
                        onClick = { triggerUpdateFromGame(false) },
                        enabled = !syncState.running,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = Spacing.touch)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text("Обновить", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { showTransferSheet = true },
                        enabled = !isImportingFile && !isExportingFile,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = Spacing.touch)
                    ) {
                        Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text("Paimon.moe", maxLines = 1)
                    }
                }
            }
        }
    }

    // Import & Export bottom sheet
    if (showTransferSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTransferSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = MaterialTheme.colorScheme.surfaceContainer
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.l)
                    .padding(bottom = Spacing.xxl),
                verticalArrangement = Arrangement.spacedBy(Spacing.m)
            ) {
                Text("Импорт и экспорт молитв", style = MaterialTheme.typography.titleLarge)

                Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    Text(
                        text = "Режим импорта",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        SegmentedButton(
                            selected = importMode == ImportMode.MERGE,
                            onClick = { importMode = ImportMode.MERGE },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                            label = { Text("Слияние") }
                        )
                        SegmentedButton(
                            selected = importMode == ImportMode.REPLACE,
                            onClick = { importMode = ImportMode.REPLACE },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                            label = { Text("Замена") }
                        )
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                if (directWishModule != null) {
                    NavRow(
                        title = "Загрузить из игры (модуль)",
                        description = "Быстрое обновление новых круток через модуль",
                        icon = Icons.Default.Extension,
                        onClick = {
                            showTransferSheet = false
                            triggerUpdateFromGame(false)
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }

                NavRow(
                    title = "Загрузить по ссылке",
                    description = "Вставить ссылку истории молитв вручную",
                    icon = Icons.Default.Link,
                    onClick = {
                        showTransferSheet = false
                        showManualUrlDialog = true
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                NavRow(
                    title = "Импорт из Paimon.moe",
                    description = "Таблица Excel (.xlsx), бэкап Paimon.moe или UIGF (.json)",
                    icon = Icons.Default.FileDownload,
                    onClick = {
                        showTransferSheet = false
                        importFileLauncher.launch(importMimeTypes)
                    }
                ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                if (summary.hasData) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    val uidSuffix = wishSnapshot.selectedUid.takeIf { it.all { c -> c.isDigit() } }?.let { "_$it" }.orEmpty()
                    NavRow(
                        title = "Экспорт в Paimon.moe (.xlsx)",
                        description = "Готовая таблица для раздела Import → Excel на сайте",
                        icon = Icons.Default.FileUpload,
                        onClick = {
                            showTransferSheet = false
                            exportPaimonXlsxLauncher.launch("paimon_wishes$uidSuffix.xlsx")
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    NavRow(
                        title = "Экспорт в UIGF (.json)",
                        description = "Универсальный стандарт для сторонних трекеров",
                        icon = Icons.Default.FileUpload,
                        onClick = {
                            showTransferSheet = false
                            exportUigfLauncher.launch("luxin_wishes$uidSuffix.json")
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    NavRow(
                        title = "Очистить историю (${formatAccountLabel(wishSnapshot.selectedUid)})",
                        description = "Удалит сохранённые молитвы для этого аккаунта",
                        icon = Icons.Default.DeleteOutline,
                        onClick = {
                            showTransferSheet = false
                            confirmDeleteUid = wishSnapshot.selectedUid
                        }
                    )
                }
            }
        }
    }

    // Manual URL paste dialog
    if (showManualUrlDialog) {
        ManualWishUrlDialog(
            hasModuleInstalled = directWishModule != null,
            onDismiss = { showManualUrlDialog = false },
            onSubmit = { rawUrl, fullScan ->
                showManualUrlDialog = false
                feedbackError = null
                feedbackSuccess = null
                WishRepository.syncFromWishUrl(context, rawUrl, fullScan = fullScan)
            }
        )
    }

    // Full pull history dialog
    if (showFullHistory) {
        WishFullHistoryDialog(
            stats = activeStats,
            onDismiss = { showFullHistory = false }
        )
    }

    // Confirm delete account dialog
    confirmDeleteUid?.let { uidToDelete ->
        AlertDialog(
            onDismissRequest = { confirmDeleteUid = null },
            title = { Text("Очистить историю молитв?") },
            text = { Text("Все сохранённые крутки для «${formatAccountLabel(uidToDelete)}» будут удалены с устройства.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDeleteUid = null
                        scope.launch {
                            WishRepository.deleteAccount(context, uidToDelete)
                            Toast.makeText(context, "История молитв удалена", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Удалить")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteUid = null }) { Text("Отмена") }
            }
        )
    }
}

@Composable
private fun BannerHeroPityCard(stats: BannerWishStats) {
    val banner = stats.banner
    val badgeInfo: Pair<String, Color>? = when {
        banner == WishBannerGroup.CHARACTER_EVENT && stats.nextGuaranteed ->
            "100% гарант" to wishFiveStarColor()
        banner == WishBannerGroup.CHARACTER_EVENT && stats.consecutiveLosses5050 >= 3 ->
            "✦ Сияние" to wishFiveStarColor()
        banner == WishBannerGroup.CHARACTER_EVENT && stats.totalPulls > 0 ->
            "50/50" to MaterialTheme.colorScheme.onSurfaceVariant
        banner == WishBannerGroup.WEAPON_EVENT && stats.nextGuaranteed ->
            "Гарант события" to wishFiveStarColor()
        banner == WishBannerGroup.WEAPON_EVENT && stats.totalPulls > 0 ->
            "75/25" to MaterialTheme.colorScheme.onSurfaceVariant
        stats.isSoftPity -> "Софт-гарант" to LuxinColors.extra.warning
        else -> null
    }

    LuxinCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = banner.fullTitle,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (badgeInfo != null) {
                Spacer(Modifier.width(Spacing.s))
                Surface(
                    shape = CircleShape,
                    color = badgeInfo.second.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, badgeInfo.second.copy(alpha = 0.32f))
                ) {
                    Text(
                        text = badgeInfo.first,
                        style = MaterialTheme.typography.labelMedium,
                        color = badgeInfo.second,
                        modifier = Modifier.padding(horizontal = Spacing.m, vertical = 4.dp)
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Text(
                    text = if (stats.isSoftPity) "До 5★ · софт-гарант" else "До 5★ гаранта",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (stats.isSoftPity) LuxinColors.extra.warning else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    Text(
                        text = "${stats.pity5}",
                        style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                        color = if (stats.isSoftPity) LuxinColors.extra.warning else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "/ ${banner.hardPity5}",
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = "До 4★",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${stats.pity4} / ${banner.hardPity4}",
                    style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    color = wishFourStarColor()
                )
            }
        }

        WishPityBar(
            pity = stats.pity5,
            softPity = banner.softPity5,
            hardPity = banner.hardPity5,
            height = 8
        )

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            StatMiniColumn(
                value = "${stats.totalPulls}",
                label = "круток",
                sub = formatPrimogems(stats.primogemsSpent),
                modifier = Modifier.weight(1f)
            )
            StatMiniColumn(
                value = stats.averagePity5?.let { String.format(Locale.US, "%.1f", it) } ?: "—",
                label = "средн. 5★",
                modifier = Modifier.weight(1f)
            )
            if (banner == WishBannerGroup.CHARACTER_EVENT) {
                StatMiniColumn(
                    value = stats.winRate5050Percent?.let { "$it%" } ?: "—",
                    label = "побед 50/50",
                    modifier = Modifier.weight(1f)
                )
            } else {
                StatMiniColumn(
                    value = "${stats.fiveStarCount}",
                    label = "выпало 5★",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun StatMiniColumn(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    sub: String? = null
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.Start
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        if (sub != null) {
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FiveStarPullRow(
    entry: WishPullWithPity,
    softPity: Int
) {
    val rec = entry.record
    val gold = wishFiveStarColor()
    val pityColor = when {
        entry.pity <= 45 -> LuxinColors.extra.success
        entry.pity < softPity -> gold
        else -> MaterialTheme.colorScheme.error
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp, horizontal = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(gold.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (rec.itemType == "character") Icons.Default.Person else Icons.Default.AutoAwesome,
                contentDescription = null,
                tint = gold,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(Spacing.m))
        Column(Modifier.weight(1f)) {
            Text(
                text = rec.nameRu.ifBlank { rec.nameEn },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = formatPullDate(rec.time),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val outcomeLabel = entry.outcome?.badgeLabel
        if (outcomeLabel != null) {
            val badgeColor = when (entry.outcome) {
                FiveStarOutcome.WON_50_50, FiveStarOutcome.FEATURED -> LuxinColors.extra.success
                FiveStarOutcome.LOST_50_50, FiveStarOutcome.OFF_BANNER -> MaterialTheme.colorScheme.error
                FiveStarOutcome.GUARANTEED, FiveStarOutcome.CAPTURING_RADIANCE -> gold
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = badgeColor.copy(alpha = 0.14f)
            ) {
                Text(
                    text = outcomeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
            Spacer(Modifier.width(Spacing.s))
        }
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = pityColor.copy(alpha = 0.16f)
        ) {
            Text(
                text = "${entry.pity}",
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                color = pityColor,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun WishSyncProgressCard(
    syncState: WishSyncUiState,
    onCancel: () -> Unit
) {
    LuxinCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(Spacing.m))
            Text(
                text = "Загрузка истории молитв…",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onCancel) { Text("Стоп") }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (bp in syncState.bannerProgress) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    when (bp.status) {
                        BannerSyncStatus.DONE -> Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = LuxinColors.extra.success,
                            modifier = Modifier.size(16.dp)
                        )
                        BannerSyncStatus.SYNCING -> CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp
                        )
                        BannerSyncStatus.PENDING -> Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.outlineVariant)
                        )
                    }
                    Spacer(Modifier.width(Spacing.s))
                    Text(
                        text = bp.banner.fullTitle,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (bp.fetchedCount > 0) {
                        Text(
                            text = "+${bp.fetchedCount}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WishFeedbackBanner(
    successText: String?,
    newFiveStars: List<String>,
    errorText: String?,
    onDismiss: () -> Unit
) {
    val isError = errorText != null
    val bg = if (isError) MaterialTheme.colorScheme.error.copy(alpha = 0.12f) else LuxinColors.extra.goldSubtleFill
    val tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary

    Surface(
        color = bg,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.25f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(start = Spacing.m, top = Spacing.s, bottom = Spacing.s, end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = errorText ?: successText.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = tint
                )
                if (!isError && newFiveStars.isNotEmpty()) {
                    Text(
                        text = "Новые 5★: ${newFiveStars.joinToString(", ")}",
                        style = MaterialTheme.typography.labelMedium,
                        color = wishFiveStarColor()
                    )
                }
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = tint, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun ManualWishUrlDialog(
    hasModuleInstalled: Boolean,
    onDismiss: () -> Unit,
    onSubmit: (url: String, fullScan: Boolean) -> Unit
) {
    val context = LocalContext.current
    var urlInput by remember { mutableStateOf("") }
    var fullScan by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Загрузить по ссылке") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.s)) {
                Text(
                    text = if (hasModuleInstalled) {
                        "Вставьте скопированную ссылку истории молитв Genshin Impact."
                    } else {
                        "Вставьте ссылку истории молитв или установите модуль молитв для автоматического получения."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text("https://…") },
                    maxLines = 4,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                )
                TextButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (clip.isNotBlank()) urlInput = clip
                    },
                    contentPadding = PaddingValues(horizontal = Spacing.xs)
                ) {
                    Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Вставить из буфера")
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { fullScan = !fullScan }
                ) {
                    Checkbox(checked = fullScan, onCheckedChange = { fullScan = it })
                    Text("Полная проверка за год", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(urlInput, fullScan) },
                enabled = urlInput.isNotBlank()
            ) {
                Text("Загрузить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
private fun WishFullHistoryDialog(
    stats: BannerWishStats,
    onDismiss: () -> Unit
) {
    var rarityFilter by remember { mutableStateOf<Int?>(null) }
    var query by remember { mutableStateOf("") }

    val filtered = remember(stats.allPulls, rarityFilter, query) {
        val q = query.trim().lowercase()
        stats.allPulls.filter { item ->
            if (rarityFilter != null && item.record.rarity != rarityFilter) return@filter false
            if (q.isEmpty()) true
            else q in item.record.nameRu.lowercase() || q in item.record.nameEn.lowercase()
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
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
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Назад")
                    }
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stats.banner.fullTitle,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Всего: ${stats.totalPulls}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.l),
                    verticalArrangement = Arrangement.spacedBy(Spacing.s)
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Поиск по названию") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Очистить")
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.s)) {
                        val chips = listOf(null to "Все", 5 to "5★", 4 to "4★", 3 to "3★")
                        for ((r, label) in chips) {
                            FilterChip(
                                selected = rarityFilter == r,
                                onClick = { rarityFilter = r },
                                shape = ChipShape,
                                label = { Text(label) }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(Spacing.s))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = Spacing.l, vertical = Spacing.s),
                    verticalArrangement = Arrangement.spacedBy(Spacing.xs)
                ) {
                    items(filtered, key = { "${it.record.recordId}_${it.pullNumber}" }) { item ->
                        val rec = item.record
                        val rarityColor = when (rec.rarity) {
                            5 -> wishFiveStarColor()
                            4 -> wishFourStarColor()
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(4.dp)
                                    .height(30.dp)
                                    .clip(CircleShape)
                                    .background(rarityColor)
                            )
                            Spacer(Modifier.width(Spacing.m))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = rec.nameRu.ifBlank { rec.nameEn },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (rec.rarity >= 4) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (rec.rarity >= 4) rarityColor else MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "#${item.pullNumber} · ${rec.time}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (rec.rarity >= 4) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = rarityColor.copy(alpha = 0.14f)
                                ) {
                                    Text(
                                        text = "${item.pity}",
                                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                        color = rarityColor,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Star,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatAccountLabel(uid: String): String = when {
    uid.isBlank() || uid == WishRepository.DEFAULT_IMPORTED_UID -> "Импортированная история"
    else -> "UID $uid"
}

private fun formatShortDate(epochMs: Long): String {
    val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}

private fun formatPullDate(timeStr: String): String =
    timeStr.take(10)

private fun formatPrimogems(amount: Long): String {
    val str = amount.toString()
    val grouped = str.reversed().chunked(3).joinToString(" ").reversed()
    return "$grouped примог."
}
