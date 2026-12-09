package io.github.d3tal.luxin.overlay

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.github.d3tal.luxin.MainActivity
import io.github.d3tal.luxin.capture.CaptureService

/**
 * Quick Settings tile for quick access to Luxin's in-game overlay menu.
 * - If overlay is active: toggles the overlay menu right over the game.
 * - If overlay is inactive: opens Luxin to start capture/overlay.
 */
class LuxinQuickSettingsTile : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        if (OverlayService.isShowing.value) {
            OverlayService.toggleMenu(this)
            refreshTile()
        } else {
            val launchIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pending = PendingIntent.getActivity(
                this,
                REQUEST_CODE_OPEN_APP,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pending)
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val overlayActive = OverlayService.isShowing.value
        val captureActive = CaptureService.isRunning.value
        tile.state = if (overlayActive || captureActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Luxin"
        tile.subtitle = when {
            overlayActive -> "Меню оверлея"
            captureActive -> "Захват активен"
            else -> "Открыть"
        }
        tile.updateTile()
    }

    companion object {
        private const val REQUEST_CODE_OPEN_APP = 2001

        fun requestUpdate(context: Context) {
            runCatching {
                requestListeningState(
                    context.applicationContext,
                    ComponentName(context.applicationContext, LuxinQuickSettingsTile::class.java)
                )
            }
        }
    }
}
