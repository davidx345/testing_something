package com.ambient.android.pairing

import com.ambient.android.pairing.PairingScreenParser.PairingNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure pairing-screen parser. No Android framework is involved; the fixtures below
 * mirror what an AccessibilityNodeInfo tree looks like on AOSP and HyperOS.
 */
class PairingScreenParserTest {
    @Test fun resourceCodeWithoutTitleIsSupported() {
        assertEquals("123456", PairingScreenParser.parseCode(listOf(
            PairingNode("123456", "android:id/pairing_code"))))
    }
    @Test fun labelledPortReadsSiblingWithoutResourceId() {
        assertEquals(43219, PairingScreenParser.parsePairingPort(listOf(
            PairingNode("Pairing port", null, depth = 2), PairingNode("43219", null, depth = 2))))
    }
    @Test fun codeIsNeverMisreadAsNumericPort() {
        assertNull(PairingScreenParser.parsePairingPort(listOf(
            PairingNode("Pairing port", null), PairingNode("000123", null))))
    }
    @Test fun sixDigitPairedDeviceNameIsNotPairingCode() {
        assertNull(PairingScreenParser.parseCode(listOf(
            PairingNode("Pair device with pairing code", null), PairingNode("123456", null))))
    }
    @Test fun separateThreeDigitCodeGroupsAreJoined() {
        assertEquals("123456", PairingScreenParser.parseCode(listOf(PairingNode("Pairing code", null),
            PairingNode("123", null), PairingNode("456", null))))
    }
    @Test fun portLabelBetweenGroupsPreventsJoining() {
        assertNull(PairingScreenParser.parseCode(listOf(PairingNode("Pairing code", null),
            PairingNode("123", null), PairingNode("Port", null), PairingNode("456", null))))
    }
    @Test fun groupedCodeIsReadAndRedacted() {
        val nodes = listOf(PairingNode("Pairing code", null), PairingNode("123 456", null), PairingNode("10.0.0.2:45123", null))
        assertEquals("123456", PairingScreenParser.parseCode(nodes))
        assertFalse(PairingScreenParser.redactStandaloneSixDigit("Code: 123 456").contains("123"))
    }
    @Test fun popupWindowWinsOverConnectionWindow() {
        val nodes = listOf(PairingNode("10.0.0.2:43100", null, windowId = 1),
            PairingNode("Pair with device", null, windowId = 2),
            PairingNode("123456", null, windowId = 2),
            PairingNode("10.0.0.2:45123", null, windowId = 2))
        assertEquals(45123, PairingScreenParser.parsePairingDialog(nodes).pairingPort)
    }
    @Test fun ambiguousCodesNeverChooseFirst() {
        assertNull(PairingScreenParser.parseCode(listOf(PairingNode("123456", null), PairingNode("234567", null))))
    }
    @Test fun badEndpointPortDoesNotBecomePairingPort() {
        assertNull(PairingScreenParser.parsePairingPort(listOf(PairingNode("10.0.0.2:99999", null))))
    }
    @Test fun textCodePrecedesUnrelatedResourceValue() {
        assertEquals("123456", PairingScreenParser.parseCode(listOf(PairingNode("123456", null),
            PairingNode("Pairing code", "android:id/pairing_code"))))
    }

    private fun node(text: String?, viewId: String? = null, className: String = "android.widget.TextView", depth: Int = 3) =
        PairingNode(text, viewId, className, depth)

    /** AOSP/MIUI "Pair with device" dialog: IP:port row + pairing code row. */
    private val aospDialog = listOf(
        node("Pair with device", depth = 1),
        node("Wi-Fi pairing code", depth = 2),
        node("192.168.1.34:37105", "com.android.settings:id/wifi_pairing_ip", depth = 3),
        node("Pairing code", depth = 3),
        node("428915", "com.android.settings:id/wifi_pairing_code", depth = 4),
        node("Cancel", depth = 3),
    )

    /** HyperOS variant: label and value are separate siblings, resource ids are bare. */
    private val hyperOsDialog = listOf(
        node("Pair with device", depth = 1),
        node("Pairing code", depth = 2),
        node("731204", "android:id/pairing_code", depth = 3),
        node("IP address & Port", depth = 3),
        node("10.0.0.7:43219", "android:id/pairing_port", depth = 4),
    )

    @Test
    fun `parses ip port and code from aosp dialog`() {
        val parsed = PairingScreenParser.parsePairingDialog(aospDialog)
        assertEquals("192.168.1.34", parsed.host)
        assertEquals(37105, parsed.pairingPort)
        assertEquals("428915", parsed.code)
        assertTrue(parsed.complete)
    }

    @Test
    fun `parses ip port and code from hyperos sibling layout`() {
        val parsed = PairingScreenParser.parsePairingDialog(hyperOsDialog)
        assertEquals("10.0.0.7", parsed.host)
        assertEquals(43219, parsed.pairingPort)
        assertEquals("731204", parsed.code)
    }

    @Test
    fun `missing code returns null code but keeps host and port`() {
        val parsed = PairingScreenParser.parsePairingDialog(aospDialog.filterNot { it.viewId?.contains("pairing_code") == true })
        assertEquals("192.168.1.34", parsed.host)
        assertEquals(37105, parsed.pairingPort)
        assertNull(parsed.code)
        assertFalse(parsed.complete)
    }

    @Test
    fun `missing port returns null port and never invents one`() {
        val parsed = PairingScreenParser.parsePairingDialog(listOf(
            node("Pair with device", depth = 1),
            node("Pairing code", depth = 2),
            node("428915", "com.android.settings:id/wifi_pairing_code", depth = 3),
        ))
        assertNull(parsed.pairingPort)
        assertEquals("428915", parsed.code)
        assertNull(parsed.host)
        assertFalse(parsed.complete)
    }

    @Test
    fun `empty tree yields all nulls`() {
        val parsed = PairingScreenParser.parsePairingDialog(emptyList())
        assertNull(parsed.host)
        assertNull(parsed.pairingPort)
        assertNull(parsed.code)
    }

    @Test
    fun `connection port must never equal the pairing port`() {
        val wirelessScreen = listOf(
            node("Wireless debugging", depth = 1),
            node("IP address & Port", depth = 2),
            node("192.168.1.34:41234", "com.android.settings:id/wifi_ip_address", depth = 3),
        )
        assertEquals(41234, PairingScreenParser.parseConnectionPort(wirelessScreen, pairingPort = 37105))
        // Same value as the pairing port: rejected rather than reused.
        assertNull(PairingScreenParser.parseConnectionPort(wirelessScreen, pairingPort = 41234))
    }

    @Test
    fun `connection port prefers resource id matches`() {
        val screen = listOf(
            node("Pairing code", depth = 1),
            node("11.11.11.11:35000", "com.android.settings:id/pairing_port", depth = 2),
            node("192.168.1.34:41234", "com.android.settings:id/wifi_ip_address", depth = 2),
        )
        assertEquals(41234, PairingScreenParser.parseConnectionPort(screen, pairingPort = 35000))
    }

    @Test
    fun `out of range ports are rejected`() {
        val screen = listOf(node("192.168.1.34:99999", "com.android.settings:id/wifi_ip_address", depth = 2))
        assertNull(PairingScreenParser.parseConnectionPort(screen))
    }

    @Test
    fun `find helpers locate nodes by text and resource id`() {
        assertNotNull(PairingScreenParser.findNodeByText(aospDialog, "pair with device"))
        assertNull(PairingScreenParser.findNodeByText(aospDialog, "does not exist"))
        assertNotNull(PairingScreenParser.findNodeByResourceId(aospDialog, "wifi_pairing_code"))
        assertNull(PairingScreenParser.findNodeByResourceId(aospDialog, "no_such_id"))
    }

    @Test
    fun `redactCode masks every non null code and never leaks digits`() {
        assertEquals("******", PairingScreenParser.redactCode("428915"))
        assertEquals("******", PairingScreenParser.redactCode("731204"))
        assertEquals("null", PairingScreenParser.redactCode(null))
    }

    @Test
    fun `toString does not expose the pairing code`() {
        val parsed = PairingScreenParser.parsePairingDialog(aospDialog)
        val rendered = parsed.toString()
        assertFalse(rendered.contains("428915"))
        assertTrue(rendered.contains("******"))
    }

    @Test
    fun `redactStandaloneSixDigit masks codes and leaves other text intact`() {
        val dump = "NODE text=Pairing code\nNODE text=428915\nNODE text=192.168.1.34:37105\nNODE text=Build number"
        val redacted = PairingScreenParser.redactStandaloneSixDigit(dump)
        assertFalse(redacted.contains("428915"))
        assertTrue(redacted.contains("******"))
        assertTrue(redacted.contains("192.168.1.34:37105"))
        assertTrue(redacted.contains("Build number"))
    }

    @Test
    fun `redactStandaloneSixDigit does not touch longer digit runs`() {
        assertEquals("1234567", PairingScreenParser.redactStandaloneSixDigit("1234567"))
        assertEquals("37105", PairingScreenParser.redactStandaloneSixDigit("37105"))
    }
}
