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
 * Guards start actions behind `unlockAndRun` when the device is locked and syncs tile state
 * strictly to actual service startup success.
 */
class FlowVoiceTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile(OverlayDictationService.isRunning.value)
    }

    override fun onClick() {
        super.onClick()
        val action = {
            handleToggle()
        }
        if (isLocked) {
            unlockAndRun(action)
        } else {
            action()
        }
    }

    private fun handleToggle() {
        val running = OverlayDictationService.isRunning.value
        when {
            running -> {
                OverlayDictationService.stop(this)
                syncTile(active = false)
            }
            PermissionHelper.hasMicPermission(this) && PermissionHelper.hasOverlayPermission(this) -> {
                val started = OverlayDictationService.start(this)
                syncTile(active = started)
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
                    runCatching { startActivityAndCollapse(pi) }
                } else {
                    @Suppress("DEPRECATION")
                    runCatching { startActivityAndCollapse(launch) }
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
