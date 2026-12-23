package com.ambient.android

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import com.ambient.android.display.ProbeLog

/**
 * Admin receiver required for the device-owner provisioning path.
 *
 * It exists solely so `dpm set-device-owner` has a target component. Without
 * device-owner provisioning the app cannot write the gated
 * DEVELOPMENT_SETTINGS_ENABLED / ADB_ENABLED globals, and Stage 2 reports that
 * honestly instead of pretending a Settings click worked.
 *
 * This component deliberately declares no policies: it is not used to wipe,
 * lock, or otherwise administer the device.
 */
class AmbientDeviceAdminReceiver : DeviceAdminReceiver() {
    override fun onEnabled(context: Context, intent: Intent) {
        ProbeLog.info("DEVICE_OWNER_PROVISIONED")
    }

    override fun onDisabled(context: Context, intent: Intent) {
        ProbeLog.warn("DEVICE_OWNER_REMOVED")
    }
}
