package com.ambient.android.trigger

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.ambient.android.MainActivity
import com.ambient.android.R
import com.ambient.android.display.ProbeLog

/**
 * Quick Settings tile: "Talk to Ambient".
 *
 * Single tap opens [AmbientTriggerActivity] and captures one spoken task. The tile never starts the
 * microphone by itself — the trigger activity does that only after the user tapped the tile, and it
 * stops listening when it leaves the screen.
 *
 * Long-press falls through to the Ambient app so the user can change the trigger mode.
 */
class AmbientTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            label = getString(R.string.trigger_tile_label)
            icon = Icon.createWithResource(this@AmbientTileService, R.drawable.ic_ambient)
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        ProbeLog.info("TRIGGER_TILE_TAPPED")
        if (isLocked) {
            // Do not capture audio from a locked device; ask the user to unlock first.
            unlockAndRun { openTrigger(wakeMode = false) }
            return
        }
        openTrigger(wakeMode = false)
    }

    override fun onTileAdded() {
        super.onTileAdded()
        ProbeLog.info("TRIGGER_TILE_ADDED")
    }

    private fun openTrigger(wakeMode: Boolean) {
        // Android 14 (API 34) added a PendingIntent overload and deprecated the Intent one;
        // on 14+ the Intent overload can also be refused for background-started activities.
        // Use the supported overload where it exists and keep the Intent form for API 33.
        val trigger = AmbientTriggerActivity.intentFor(this, wakeMode)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(
                        this,
                        0,
                        trigger,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                )
            } else {
                @Suppress("StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(trigger)
            }
        } catch (exception: Exception) {
            ProbeLog.warn("TRIGGER_TILE_START_FAILED ${exception.javaClass.simpleName}")
            // Fall back to the app rather than silently doing nothing.
            openApp()
        }
    }

    private fun openApp() {
        val fallback = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            @Suppress("StartActivityAndCollapseDeprecated")
            startActivityAndCollapse(fallback)
        } catch (exception: Exception) {
            ProbeLog.warn("TRIGGER_TILE_FALLBACK_FAILED ${exception.javaClass.simpleName}")
        }
    }
}
