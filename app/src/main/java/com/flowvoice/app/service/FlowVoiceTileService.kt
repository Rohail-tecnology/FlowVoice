package com.flowvoice.app.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.flowvoice.app.ui.util.PermissionHelper

/**
 * Android Quick Settings Tile letting users summon or dismiss the FlowVoice bubble in 1 tap
 * from the pull-down shade, without opening the app.
 */
class FlowVoiceTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        syncTile()
    }

    override fun onClick() {
        super.onClick()
        if (OverlayDictationService.isRunning.value) {
            OverlayDictationService.stop(this)
        } else if (PermissionHelper.hasMicPermission(this) && PermissionHelper.hasOverlayPermission(this)) {
            OverlayDictationService.start(this)
        }
        syncTile()
    }

    private fun syncTile() {
        val tile = qsTile ?: return
        val active = OverlayDictationService.isRunning.value
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "FlowVoice"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (active) "Active" else "Off"
        }
        tile.updateTile()
    }
}
