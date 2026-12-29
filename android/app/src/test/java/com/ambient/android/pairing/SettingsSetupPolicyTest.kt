package com.ambient.android.pairing

import com.ambient.android.pairing.PairingScreenParser.PairingNode
import org.junit.Assert.*
import org.junit.Test

class SettingsSetupPolicyTest {
    @Test fun sevenTapsMustChangeActualFlag() {
        var count = 0
        val result = SettingsSetupPolicy.enableDeveloperOptions({ count == 7 }, { false }, { count++; true }, {})
        assertEquals(7, count)
        assertEquals(SettingsSetupPolicy.DeveloperResult.ENABLED, result)
    }
    @Test fun acceptedClicksWithoutStateChangeAreNotSuccess() {
        var count = 0
        val result = SettingsSetupPolicy.enableDeveloperOptions({ false }, { false }, { count++; true }, {})
        assertEquals(7, count)
        assertEquals(SettingsSetupPolicy.DeveloperResult.NOT_ENABLED, result)
    }
    @Test fun alreadyEnabledDoesNotTapAgain() {
        val result = SettingsSetupPolicy.enableDeveloperOptions({ true }, { false }, { fail("Unexpected tap"); false }, {})
        assertEquals(SettingsSetupPolicy.DeveloperResult.ENABLED, result)
    }
    @Test fun ownerAuthenticationStopsTypingOrFurtherTaps() {
        var count = 0
        val result = SettingsSetupPolicy.enableDeveloperOptions({ false }, { count == 7 }, { count++; true }, {})
        assertEquals(SettingsSetupPolicy.DeveloperResult.OWNER_CONFIRMATION, result)
    }
    @Test fun missingControlStopsImmediately() {
        var count = 0
        val result = SettingsSetupPolicy.enableDeveloperOptions({ false }, { false }, { count++; false }, {})
        assertEquals(1, count)
        assertEquals(SettingsSetupPolicy.DeveloperResult.CONTROL_MISSING, result)
    }
    @Test fun disabledSwitchWithOnTextIsStillOff() {
        val node = PairingNode("ON", "android:id/switch_widget", "android.widget.Switch", checked = false, checkable = true)
        assertFalse(SettingsSetupPolicy.wirelessEnabled(listOf(node)))
    }
    @Test fun checkedSwitchUsesRealStateWithoutOnText() {
        val node = PairingNode(null, "android:id/switch_widget", "android.widget.Switch", checked = true, checkable = true)
        assertTrue(SettingsSetupPolicy.wirelessEnabled(listOf(node)))
    }
    @Test fun networkAlwaysAllowCheckboxIsNotWirelessSwitch() {
        val checkbox = PairingNode("Always allow", "android:id/checkbox", "android.widget.CheckBox", checked = true, checkable = true)
        assertFalse(SettingsSetupPolicy.wirelessEnabled(listOf(checkbox)))
    }
    @Test fun multipleSwitchesAreAmbiguous() {
        val node = PairingNode(null, "android:id/switch_widget", "android.widget.Switch", checked = true, checkable = true)
        assertNull(SettingsSetupPolicy.wirelessSwitch(listOf(node, node.copy(path = "1"))))
    }
    @Test fun realConnectionAddressAndEnabledPairingControlVerifyListening() {
        assertTrue(SettingsSetupPolicy.wirelessEnabled(listOf(
            PairingNode("127.0.0.1:43210", null), PairingNode("Pair device with pairing code", null))))
    }
}
