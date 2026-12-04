package io.github.d3tal.luxin.diagnostics

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.d3tal.luxin.tracker.NativeSplitTracker
import io.github.d3tal.luxin.tracker.ReferencePackStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale

@Serializable
internal data class PackV2BenchStage(
    val mode: String = "skipped",
    val inliers: Int = 0,
    val keypoints: Int = 0,
    val refFeatures: Int = 0,
    val chunks: Int = 0,
    val refsChecked: Int = 0,
    val minMs: Double = 0.0,
    val medMs: Double = 0.0,
    val maxMs: Double = 0.0,
    val featuresMedMs: Double = 0.0,
    val matchMedMs: Double = 0.0,
    val validateMedMs: Double = 0.0
)

@Serializable
internal data class PackV2BenchFrameResult(
    val error: String? = null,
    val opt: Int = 0,
    val clang: Int = 0,
    val threads: Int = 0,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0,
    val layers: Int = 0,
    val chunks: Int = 0,
    val bmFeatures: Long = 0L,
    val global: PackV2BenchStage = PackV2BenchStage(),
    val local: PackV2BenchStage = PackV2BenchStage(),
    val localDrift: PackV2BenchStage = PackV2BenchStage(),
    val minimapGlobal: PackV2BenchStage = PackV2BenchStage(),
    val minimapLocal: PackV2BenchStage = PackV2BenchStage()
)

private val benchJson = Json { ignoreUnknownKeys = true }

internal fun formatPackV2BenchStage(name: String, s: PackV2BenchStage): String {
    if (s.mode == "skipped") return "  $name: skipped"
    return String.format(
        Locale.US,
        "  %s: mode=%s inl=%d kp=%d ref=%d ch=%d refs=%d med=%.1fms [%.1f..%.1f] (feat=%.1f match=%.1f val=%.1f)",
        name, s.mode, s.inliers, s.keypoints, s.refFeatures, s.chunks, s.refsChecked,
        s.medMs, s.minMs, s.maxMs, s.featuresMedMs, s.matchMedMs, s.validateMedMs
    )
}

internal fun formatPackV2BenchReport(
    loadMs: Double,
    warmupRuns: Int,
    measuredRuns: Int,
    frames: List<PackV2BenchFrameResult>
): String {
    val sb = StringBuilder()
    val first = frames.firstOrNull { it.error == null }
    if (first != null) {
        sb.appendLine(
            String.format(
                Locale.US,
                "PackV2 bench | opt=%d clang=%d threads=%d | layers=%d chunks=%d bmFeat=%d | load=%.2fms | runs=%d+%d",
                first.opt, first.clang, first.threads, first.layers, first.chunks, first.bmFeatures,
                loadMs, warmupRuns, measuredRuns
            )
        )
    } else {
        sb.appendLine(String.format(Locale.US, "PackV2 bench | load=%.2fms | runs=%d+%d", loadMs, warmupRuns, measuredRuns))
    }
    frames.forEachIndexed { idx, f ->
        if (f.error != null) {
            sb.appendLine("Frame #${idx + 1}: error=${f.error}")
        } else {
            sb.appendLine("Frame #${idx + 1} (${f.frameWidth}x${f.frameHeight}):")
            sb.appendLine(formatPackV2BenchStage("global", f.global))
            sb.appendLine(formatPackV2BenchStage("local", f.local))
            sb.appendLine(formatPackV2BenchStage("localDrift", f.localDrift))
            sb.appendLine(formatPackV2BenchStage("mmGlobal", f.minimapGlobal))
            sb.appendLine(formatPackV2BenchStage("mmLocal", f.minimapLocal))
        }
    }
    return sb.toString().trimEnd()
}

private fun decodeArgb8888Bitmap(context: Context, uri: Uri): Bitmap? {
    val opts = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.ARGB_8888
        inMutable = false
    }
    val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
        BitmapFactory.decodeStream(stream, null, opts)
    } ?: return null
    if (decoded.config == Bitmap.Config.ARGB_8888) {
        return decoded
    }
    val converted = decoded.copy(Bitmap.Config.ARGB_8888, false)
    decoded.recycle()
    return converted
}

@Composable
internal fun PackV2BenchmarkCard() {
    val context = LocalContext.current.applicationContext
    val uiContext = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var progressText by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val pickImages = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedUris = uris
            error = null
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Бенчмарк ядра v2 (без игры)", style = MaterialTheme.typography.titleMedium)
            Text(
                "Измеряет PackV2::open, BigMap (global / local / drift) и MinimapTrackerV2 " +
                    "в 1 поток на выбранных скриншотах без запуска захвата и игры. " +
                    "В отчёте только скалярные метрики и тайминги.",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = if (selectedUris.isEmpty()) "Кадры не выбраны"
                else "Выбрано кадров: ${selectedUris.size}",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedButton(
                onClick = { pickImages.launch(arrayOf("image/*")) },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Выбрать изображения (1+)")
            }
            Button(
                onClick = {
                    val uris = selectedUris
                    if (busy || uris.isEmpty()) return@Button
                    busy = true
                    error = null
                    report = null
                    progressText = "Загрузка Pack v2…"
                    scope.launch {
                        try {
                            val summary = withContext(Dispatchers.Default) {
                                val installed = ReferencePackStore.loadInstalled(context)
                                    ?: error("Установленный пак эталонов не найден")
                                if (installed.manifest.schemaVersion != 2) {
                                    error("Требуется бинарный пак v2 (schemaVersion=2), сейчас v${installed.manifest.schemaVersion}")
                                }
                                val indexFile = installed.manifest.indexFile ?: "index_v2.bin"
                                val warmupRuns = 1
                                val measuredRuns = 3
                                NativeSplitTracker().use { tracker ->
                                    val loadStart = SystemClock.elapsedRealtimeNanos()
                                    val loaded = tracker.loadPackV2(installed.directory.absolutePath, indexFile)
                                    val loadMs = (SystemClock.elapsedRealtimeNanos() - loadStart) / 1_000_000.0
                                    if (!loaded) {
                                        error("Не удалось открыть PackV2 ($indexFile)")
                                    }
                                    val results = ArrayList<PackV2BenchFrameResult>(uris.size)
                                    uris.forEachIndexed { idx, uri ->
                                        withContext(Dispatchers.Main) {
                                            progressText = "Кадр ${idx + 1}/${uris.size}…"
                                        }
                                        val bitmap = decodeArgb8888Bitmap(context, uri)
                                        if (bitmap == null) {
                                            results.add(PackV2BenchFrameResult(error = "decode_failed"))
                                        } else {
                                            try {
                                                val raw = tracker.benchmarkPackV2Json(
                                                    frameBitmap = bitmap,
                                                    warmupRuns = warmupRuns,
                                                    measuredRuns = measuredRuns
                                                )
                                                results.add(
                                                    benchJson.decodeFromString(PackV2BenchFrameResult.serializer(), raw)
                                                )
                                            } finally {
                                                bitmap.recycle()
                                            }
                                        }
                                    }
                                    formatPackV2BenchReport(loadMs, warmupRuns, measuredRuns, results)
                                }
                            }
                            report = summary
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "Ошибка бенчмарка PackV2"
                        } finally {
                            progressText = null
                            busy = false
                        }
                    }
                },
                enabled = !busy && selectedUris.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (busy) "Идёт замер…" else "Запустить бенчмарк")
            }
            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                progressText?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall)
                }
            }
            error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            report?.let { text ->
                Text(
                    text = text,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    onClick = {
                        val cm = uiContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Luxin PackV2 Benchmark", text))
                        Toast.makeText(uiContext, "Отчёт скопирован", Toast.LENGTH_SHORT).show()
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Скопировать отчёт")
                }
            }
        }
    }
}
