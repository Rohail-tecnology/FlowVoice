package com.flowvoice.app.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.flowvoice.app.MainActivity
import com.flowvoice.app.ui.util.PermissionHelper

/**
 * Android Quick Settings Tile letting users summon or dismiss the FlowVoice pill in 1 tap.
 * Passes explicit target state on click to avoid async flicker, and opens MainActivity if
 * required permissions aren't granted yet.
 */
class FlowVoiceTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile(OverlayDictationService.isRunning.value)
    }

    override fun onClick() {
        super.onClick()
        val running = OverlayDictationService.isRunning.value
        when {
            running -> {
                OverlayDictationService.stop(this)
                syncTile(active = false)
            }
            PermissionHelper.hasMicPermission(this) && PermissionHelper.hasOverlayPermission(this) -> {
                OverlayDictationService.start(this)
                syncTile(active = true)
            }
            else -> {
                val launch = Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    val pi = PendingIntent.getActivity(
                        this,
                        0,
                        launch,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                    )
                    startActivityAndCollapse(pi)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(launch)
                }
            }
        }
    }

    private fun syncTile(active: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "FlowVoice"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (active) "Active" else "Off"
        }
        tile.updateTile()
    }
}
