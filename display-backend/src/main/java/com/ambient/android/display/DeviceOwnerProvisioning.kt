package com.ambient.android.display

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings

/**
 * The one honest automation path for the two Settings toggles that Stage 2 cannot click.
 *
 * Verified against android-35/android.jar:
 *   - DevicePolicyManager.setGlobalSetting(ComponentName, String, String)   [public API]
 *   - Settings.Global.DEVELOPMENT_SETTINGS_ENABLED                          [public constant]
 *   - Settings.Global.ADB_ENABLED                                           [public constant]
 *
 * An AccessibilityService clicking through Settings CANNOT enable Developer options
 * (the platform counts real input events on "Build number") and on HyperOS generally cannot
 * flip the first Wireless-debugging toggle either. A device owner can write those globals
 * directly, which is why this class exists.
 *
 * This is NOT self-grantable. The user must provision the app once as device owner:
 *   adb shell dpm set-device-owner com.ambient.android/.AmbientDeviceAdminReceiver
 * or by QR/zero-touch provisioning on a factory-fresh device. Without that provisioning
 * every method here reports [Status.NOT_DEVICE_OWNER] rather than pretending to have worked.
 */
class DeviceOwnerProvisioning(private val context: Context) {
    enum class Status { ALREADY_ENABLED, ENABLED, NOT_DEVICE_OWNER, UNSUPPORTED, FAILED }

    data class Outcome(val status: Status, val detail: String) {
        val ok: Boolean get() = status == Status.ENABLED || status == Status.ALREADY_ENABLED
    }

    private val policy: DevicePolicyManager? =
        context.getSystemService(DevicePolicyManager::class.java)

    /** True only when this app is actually provisioned as device owner. */
    val isDeviceOwner: Boolean
        get() = policy?.isDeviceOwnerApp(context.packageName) == true

    /**
     * Reads the live value of the gated toggles without changing anything, so the caller can
     * verify state instead of trusting a click that may have been silently ignored.
     */
    fun developmentSettingsEnabled(): Boolean =
        Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    fun adbEnabled(): Boolean =
        Settings.Global.getInt(context.contentResolver, Settings.Global.ADB_ENABLED, 0) == 1

    /**
     * Enables Developer options via the device-owner global write, then re-reads the setting to
     * confirm it actually took effect. Never reports success on the strength of the write alone.
     */
    fun enableDevelopmentSettings(): Outcome = setGlobal(
        Settings.Global.DEVELOPMENT_SETTINGS_ENABLED,
        verify = ::developmentSettingsEnabled,
        already = developmentSettingsEnabled(),
    )

    /** Enables ADB (the setting behind USB/developer debugging). Verified by re-read. */
    fun enableAdb(): Outcome = setGlobal(
        Settings.Global.ADB_ENABLED,
        verify = ::adbEnabled,
        already = adbEnabled(),
    )

    private fun setGlobal(key: String, verify: () -> Boolean, already: Boolean): Outcome {
        if (already) return Outcome(Status.ALREADY_ENABLED, "$key was already enabled")
        val manager = policy ?: return Outcome(Status.UNSUPPORTED, "DevicePolicyManager is unavailable on this device")
        if (!isDeviceOwner) {
            return Outcome(
                Status.NOT_DEVICE_OWNER,
                "$key requires device-owner provisioning; the app cannot grant this to itself",
            )
        }
        val admin = ComponentName(context.packageName, DEVICE_ADMIN_RECEIVER)
        return try {
            manager.setGlobalSetting(admin, key, "1")
            // Re-read rather than assume: an OEM can still refuse the write.
            if (verify()) Outcome(Status.ENABLED, "$key enabled and verified")
            else Outcome(Status.FAILED, "$key write did not take effect (OEM refused it)")
        } catch (exception: SecurityException) {
            Outcome(Status.FAILED, "$key rejected: ${exception.javaClass.simpleName}")
        } catch (exception: IllegalArgumentException) {
            Outcome(Status.FAILED, "$key unsupported by this OEM: ${exception.javaClass.simpleName}")
        }
    }

    /**
     * The exact one-time command the user must run for the gated toggles to become automatable.
     * Returned as text so the UI can show it verbatim instead of guessing.
     */
    fun provisioningInstructions(): String =
        "adb shell dpm set-device-owner ${context.packageName}/$DEVICE_ADMIN_RECEIVER"

    companion object {
        const val DEVICE_ADMIN_RECEIVER = "com.ambient.android.AmbientDeviceAdminReceiver"
        val isSupportedSdk: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
    }
}
