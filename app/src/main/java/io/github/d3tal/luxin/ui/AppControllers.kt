package io.github.d3tal.luxin.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import io.github.d3tal.luxin.data.KongyingCatalogStore
import io.github.d3tal.luxin.data.KongyingMarkerStore
import io.github.d3tal.luxin.data.KongyingSyncManager
import io.github.d3tal.luxin.data.LuxinModuleBridge
import io.github.d3tal.luxin.data.LuxinModuleInfo
import io.github.d3tal.luxin.data.MapIconRepository
import io.github.d3tal.luxin.data.OverlayDataRepository
import io.github.d3tal.luxin.data.wish.WishRepository
import io.github.d3tal.luxin.overlay.OverlayPrefsStore
import io.github.d3tal.luxin.tracker.LiveTrackingStatus
import io.github.d3tal.luxin.tracker.ReferencePackStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runtime permissions shown in the Home readiness checklist. Refreshed on every ON_RESUME. */
data class PermissionState(
    val overlay: Boolean = false,
    val notifications: Boolean = false
)

data class ReferencePackState(
    val installed: Boolean = false,
    val summary: String = "Эталоны не импортированы",
    val importing: Boolean = false,
    val error: String? = null
)

/**
 * App-wide controllers shared by tabs (Home checklist and Settings → «Данные и кэш» use the same
 * state). Plain singletons with StateFlow — no ViewModel dependency, same style as the data layer.
 */
object AppControllers {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _permissions = MutableStateFlow(PermissionState())
    val permissions: StateFlow<PermissionState> = _permissions.asStateFlow()

    private val _pack = MutableStateFlow(ReferencePackState())
    val pack: StateFlow<ReferencePackState> = _pack.asStateFlow()

    private val _kongyingSyncing = MutableStateFlow(false)
    val kongyingSyncing: StateFlow<Boolean> = _kongyingSyncing.asStateFlow()

    private val _appsampleModule = MutableStateFlow<LuxinModuleInfo?>(null)
    val appsampleModule: StateFlow<LuxinModuleInfo?> = _appsampleModule.asStateFlow()

    private val _wishModule = MutableStateFlow<LuxinModuleInfo?>(null)
    val wishModule: StateFlow<LuxinModuleInfo?> = _wishModule.asStateFlow()

    @Volatile
    private var started = false

    /** One-time app startup (was the LaunchedEffect of the old CaptureSpikeScreen). */
    fun ensureStarted(context: Context) {
        val app = context.applicationContext
        refreshPermissions(app)
        if (started) return
        started = true
        OverlayPrefsStore.load(app)
        OverlayDataRepository.ensureStarted(app)
        WishRepository.ensureStarted(app)
        MapIconRepository.preloadCatalogAsync(app)
        scope.launch {
            val restored = KongyingCatalogStore.restoreFromDiskCacheIfNeeded(app)
            if (restored) {
                OverlayDataRepository.seedStarterPresetsIfEmpty(app, KongyingCatalogStore.items.value)
            }
        }
        scope.launch { loadInstalledPack(app) }
    }

    fun refreshPermissions(context: Context) {
        val notif = ContextCompat.checkSelfPermission(
            context, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        _permissions.value = PermissionState(
            overlay = Settings.canDrawOverlays(context),
            notifications = notif
        )
        _appsampleModule.value = LuxinModuleBridge.detectAppsampleModule(context)
        _wishModule.value = LuxinModuleBridge.detectWishModule(context)
    }

    private suspend fun loadInstalledPack(context: Context) {
        val installed = try {
            withContext(Dispatchers.IO) { ReferencePackStore.loadInstalled(context) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _pack.update { it.copy(error = "Проверка сохранённых эталонов: ${e.message}") }
            return
        }
        if (installed != null) {
            _pack.update {
                it.copy(
                    installed = true,
                    summary = "${installed.manifest.title} — эталонов: ${installed.manifest.layers.size}",
                    error = null
                )
            }
        }
    }

    fun importReferencePack(context: Context, uri: Uri) {
        if (LiveTrackingStatus.state.value.enabled) {
            _pack.update { it.copy(error = "Сначала остановите трекер перед сменой набора") }
            return
        }
        val app = context.applicationContext
        _pack.update { it.copy(importing = true, error = null) }
        scope.launch {
            try {
                val pack = ReferencePackStore.importPack(app, uri)
                _pack.update {
                    it.copy(
                        installed = true,
                        summary = "${pack.manifest.title} — эталонов: ${pack.manifest.layers.size}",
                        error = null
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _pack.update { it.copy(error = e.message ?: "Не удалось импортировать набор") }
            } finally {
                _pack.update { it.copy(importing = false) }
            }
        }
    }

    fun syncKongying(context: Context) {
        if (_kongyingSyncing.value) return
        val app = context.applicationContext
        _kongyingSyncing.value = true
        scope.launch {
            try {
                KongyingSyncManager.syncMetadataAndSampleChunk(app)
                OverlayDataRepository.seedStarterPresetsIfEmpty(app, KongyingCatalogStore.items.value)
            } finally {
                _kongyingSyncing.value = false
            }
        }
    }

    /** Kongying base counts as ready when the item catalog and at least some markers are loaded. */
    fun isKongyingReady(): Boolean =
        KongyingCatalogStore.items.value.isNotEmpty() && KongyingMarkerStore.size > 0
}

/** Mime types accepted by the reference pack picker. */
val REFERENCE_PACK_MIME_TYPES = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
