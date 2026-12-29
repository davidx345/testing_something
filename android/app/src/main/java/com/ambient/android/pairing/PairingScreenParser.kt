package com.ambient.android.pairing

/**
 * Pure parsing helpers for the Android "Wireless debugging -> Pair with device" screen.
 *
 * This file deliberately has **no Android framework imports**: it only consumes a flat list of
 * node descriptors produced by [AutoPairCoordinator] from an AccessibilityNodeInfo tree, so it can
 * be unit tested on the JVM (`:app:testDebugUnitTest`).
 *
 * HARD RULES encoded here (see task-1):
 *  - Never invent a value. A missing match must surface as `null`, never as a default/guessed
 *    pairing code or port. There is no hardcoded code or port anywhere in this file.
 *  - The 6-digit pairing code must never reach a log or a tree dump. Use [redactCode] /
 *    [redactStandaloneSixDigit] before emitting anything.
 */
object PairingScreenParser {

    /** A flattened accessibility node. `viewId` is AccessibilityNodeInfo.viewIdResourceName. */
    data class PairingNode(
        val text: String?,
        val viewId: String?,
        val className: String? = null,
        val depth: Int = 0,
        val checked: Boolean? = null,
        val checkable: Boolean = false,
        val enabled: Boolean = true,
        val stateDescription: String? = null,
        val windowId: Int = 0,
        val path: String = "",
    )

    /** What the pairing dialog advertises. Any element may be `null` when not present/parsed. */
    data class PairingCredentials(
        val host: String? = null,
        val pairingPort: Int? = null,
        val code: String? = null,
    ) {
        val complete: Boolean get() = host != null && pairingPort != null && code != null

        /**
         * Safe representation. The code is *always* masked; ports/host are not secrets.
         * Never override toString() with the raw code.
         */
        override fun toString(): String = "PairingCredentials(host=$host, pairingPort=$pairingPort, code=${redactCode(code)})"
    }

    /** IPv4 with 4 dot-separated octets, 0-255. No IPv6: the pairing dialog never shows one. */
    private val IPV4 = Regex("\\b((?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(?:\\.(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3})\\b")

    /** Host:port pair as shown by the dialog ("192.168.1.20:41234" or "192.168.1.20 : 41234"). */
    private val IP_PORT = Regex("(\\d{1,3}(?:\\.\\d{1,3}){3})\\s*[:：]\\s*(\\d{2,5})")

    /** A standalone 6-digit sequence (the pairing code). */
    private val SIX_DIGIT = Regex("(?<!\\d)\\d{6}(?!\\d)")

    /** Port must be a usable TCP port; 0 and >65535 are rejected rather than "normalised". */
    private fun portOrNull(raw: String?): Int? {
        val value = raw?.trim()?.toIntOrNull() ?: return null
        return if (value in 1..65535) value else null
    }

    /**
     * Mask a pairing code for logs, dumps and reports. Returns "******" for any non-null input so
     * callers never accidentally print a partial code, and "null" when there is nothing to mask.
     */
    fun redactCode(code: String?): String = if (code == null) "null" else "******"

    /**
     * Redact every standalone 6-digit sequence in a free-form string. Used for the node-tree dump
     * that is handed back to Dart on failure: the dump is diagnostic, the code is a secret.
     */
    fun redactStandaloneSixDigit(text: String?): String =
        text?.replace(SIX_DIGIT, "******")
            ?.replace(Regex("(?<!\\d)\\d{3}[\\s-]+\\d{3}(?!\\d)"), "******") ?: ""

    // ---------------------------------------------------------------- navigation helpers

    /** First node whose text (or contentDescription, carried in `text`) equals/contains a candidate. */
    fun findNodeByText(nodes: List<PairingNode>, vararg candidates: String): PairingNode? {
        for (candidate in candidates) {
            val needle = candidate.trim()
            if (needle.isEmpty()) continue
            nodes.firstOrNull { it.text?.trim().equals(needle, ignoreCase = true) }?.let { return it }
        }
        for (candidate in candidates) {
            val needle = candidate.trim()
            if (needle.isEmpty()) continue
            nodes.firstOrNull { it.text?.contains(needle, ignoreCase = true) == true }?.let { return it }
        }
        return null
    }

    /** First node whose resource id contains any candidate fragment (Settings ids differ per ROM). */
    fun findNodeByResourceId(nodes: List<PairingNode>, vararg candidates: String): PairingNode? {
        for (candidate in candidates) {
            val needle = candidate.trim()
            if (needle.isEmpty()) continue
            nodes.firstOrNull { it.viewId?.contains(needle, ignoreCase = true) == true }?.let { return it }
        }
        return null
    }

    /** True when a node looks like a switch/toggle that is currently ON. */
    fun isSwitchOn(node: PairingNode): Boolean =
        node.checked == true || (node.checked == null &&
            (node.stateDescription?.equals("on", true) == true ||
                node.text?.contains("switch on", ignoreCase = true) == true || node.text?.trim() == "ON"))

    /** Host (IPv4) advertised by the pairing dialog; resourceId matches win over free text. */
    fun parseHost(nodes: List<PairingNode>): String? {
        findNodeByResourceId(nodes, "wifi_pairing_ip", "pairing_ip", "ip_address")?.text?.let { text ->
            IP_PORT.find(text)?.groupValues?.get(1)?.let { return it }
            IPV4.find(text)?.groupValues?.get(1)?.let { return it }
        }
        // "IP address & Port" row: prefer the value that also carries a port, that is the pairing host.
        nodes.forEach { node ->
            val text = node.text ?: return@forEach
            IP_PORT.find(text)?.groupValues?.get(1)?.let { return it }
        }
        nodes.forEach { node ->
            val text = node.text ?: return@forEach
            IPV4.find(text)?.groupValues?.get(1)?.let { return it }
        }
        return null
    }

    /**
     * Pairing port from the pairing dialog. Order: explicit resourceId, then the `IP:port` value,
     * then label proximity ("Pairing port" cell -> sibling/next value). Never a default value.
     */
    fun parsePairingPort(nodes: List<PairingNode>): Int? {
        val endpoints = nodes.mapNotNull { IP_PORT.find(it.text.orEmpty())?.groupValues?.get(2)?.let(::portOrNull) }.distinct()
        if (endpoints.size == 1) return endpoints.single()
        findNodeByResourceId(nodes, "wifi_pairing_port", "pairing_port", "pair_device_port")?.let { node ->
            portOrNull(node.text)?.let { return it }
            findPortNear(nodes, nodes.indexOf(node))?.let { return it }
        }
        findNodeByResourceId(nodes, "wifi_pairing_ip", "pairing_ip")?.text?.let {
            IP_PORT.find(it)?.groupValues?.get(2)?.let { value -> return portOrNull(value) }
        }
        findLabeledPort(nodes, listOf("pairing port", "pairing code port"))?.let { return it }
        return null
    }

    /**
     * Parse the pairing dialog. Every field is independent: a missing code does not erase a parsed
     * host/port, and an unparsed field stays `null` so the UI can fall back to manual entry.
     */
    fun parsePairingDialog(nodes: List<PairingNode>): PairingCredentials {
        val windows = nodes.groupBy { it.windowId }.values.filter { parseCode(it) != null }
        val scope = if (windows.size == 1) windows.single() else nodes
        return PairingCredentials(host = parseHost(scope), pairingPort = parsePairingPort(scope), code = parseCode(scope))
    }

    /**
     * 6-digit pairing code. Only a value that is genuinely on screen is returned:
     *  1. resourceId containing "pairing_code" / "wifi_pairing_code",
     *  2. the node right after a "Pairing code" label (HyperOS shows label and value as siblings),
     *  3. any standalone 6-digit text that is not a port-like / version-like value.
     */
    fun parseCode(nodes: List<PairingNode>): String? {
        val dialogContext = nodes.any { node ->
            val text = node.text.orEmpty()
            text.matches(Regex("pair with device|pair device", RegexOption.IGNORE_CASE)) ||
                text.contains("pairing code", true) && !text.contains("pair device with", true) ||
                node.viewId?.contains("pairing_code", true) == true && !text.contains("pair device with", true)
        }
        if (!dialogContext) return null
        fun code(text: String?): String? {
            val raw = text?.trim().orEmpty()
            if (raw.matches(Regex("[0-9][0-9\\s-]{4,12}[0-9]"))) {
                return raw.filter(Char::isDigit).takeIf { it.length == 6 }
            }
            if (raw.contains("pairing code", true)) {
                val labelledCode = Regex("(?i)pairing code\\s*[:：]?\\s*([0-9][0-9\\s-]{4,12}[0-9])").find(raw)
                    ?.groupValues?.get(1)?.filter(Char::isDigit)?.takeIf { it.length == 6 }
                return labelledCode ?: SIX_DIGIT.find(raw)?.value
            }
            return null
        }
        val labelled = nodes.mapNotNull { code(it.text) }.distinct()
        if (labelled.size == 1) return labelled.single()
        if (labelled.size > 1) return null
        val codeLabel = nodes.indexOfFirst { it.text?.contains("pairing code", true) == true &&
            it.text?.contains("pair device with", true) != true }
        if (codeLabel >= 0) {
            val groups = nodes.drop(codeLabel + 1).take(4).mapNotNull { it.text?.trim()?.takeIf(String::isNotBlank) }.take(2)
            if (groups.size == 2 && groups.all { it.matches(Regex("[0-9]{3}")) }) return groups.joinToString("")
        }
        findNodeByResourceId(nodes, "wifi_pairing_code", "pairing_code", "pair_code")?.let { node ->
            SIX_DIGIT.find(node.text ?: "")?.value?.let { return it }
            findCodeNear(nodes, nodes.indexOf(node))?.let { return it }
        }
        val labelIndex = nodes.indexOfFirst { it.text?.contains("pairing code", ignoreCase = true) == true && SIX_DIGIT.find(it.text).let { m -> m == null } }
        if (labelIndex >= 0) findCodeNear(nodes, labelIndex)?.let { return it }
        return nodes.asSequence().mapNotNull { node ->
            val text = node.text ?: return@mapNotNull null
            if (IP_PORT.containsMatchIn(text)) return@mapNotNull null
            SIX_DIGIT.find(text)?.value
        }.distinct().toList().singleOrNull()
    }

    /**
     * Port for the *connection* screen ("IP address & Port" under Wireless debugging).
     * `pairingPort` is excluded on purpose: the connection port is a different ephemeral port, and
     * reusing the pairing port silently produces a broken `adb connect`.
     */
    fun parseConnectionPort(nodes: List<PairingNode>, pairingPort: Int? = null): Int? {
        findNodeByResourceId(nodes, "wifi_ip_address", "ip_address_and_port", "adb_port", "wifi_port", "connection_port")?.let { node ->
            val text = node.text ?: ""
            IP_PORT.find(text)?.groupValues?.get(2)?.let { port -> portOrNull(port)?.takeIf { it != pairingPort }?.let { return it } }
        }
        nodes.forEach { node ->
            val text = node.text ?: return@forEach
            IP_PORT.find(text)?.groupValues?.get(2)?.let { raw ->
                portOrNull(raw)?.takeIf { it != pairingPort }?.let { return it }
            }
        }
        findLabeledPort(nodes, listOf("ip address & port", "ip address and port", "port"))?.let { port ->
            if (port != pairingPort) return port
        }
        return null
    }

    // ------------------------------------------------------------------------ internals

    /** Value cell that follows a label cell, as Android Settings renders label/value rows. */
    private fun findPortNear(nodes: List<PairingNode>, index: Int): Int? {
        if (index < 0) return null
        val depth = nodes[index].depth
        for (next in (index + 1) until nodes.size) {
            val candidate = nodes[next]
            if (candidate.depth < depth) break
            if (candidate.text?.trim()?.matches(Regex("[0-9]{6}")) == true) continue
            portOrNull(candidate.text)?.let { return it }
        }
        return null
    }

    private fun findCodeNear(nodes: List<PairingNode>, index: Int): String? {
        if (index < 0) return null
        val depth = nodes[index].depth
        for (next in (index + 1) until nodes.size) {
            val candidate = nodes[next]
            if (candidate.depth < depth) break
            SIX_DIGIT.find(candidate.text ?: "")?.value?.let { return it }
        }
        return null
    }

    /** Find `<label> ... <port>` where the value may sit next to, or inside, the label cell. */
    private fun findLabeledPort(nodes: List<PairingNode>, labels: List<String>): Int? {
        nodes.forEach { node ->
            val text = (node.text ?: "").lowercase()
            if (labels.none { it.isNotEmpty() && text.contains(it) }) return@forEach
            IP_PORT.find(node.text ?: "")?.groupValues?.get(2)?.let { portOrNull(it)?.let { value -> return value } }
            if (!IPV4.containsMatchIn(node.text.orEmpty())) {
                Regex("(?<![0-9])([0-9]{1,5})(?![0-9])").find(node.text.orEmpty())?.groupValues?.get(1)?.let { portOrNull(it)?.let { value -> return value } }
            }
            findPortNear(nodes, nodes.indexOf(node))?.let { return it }
        }
        return null
    }
}
