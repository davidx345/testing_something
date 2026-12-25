package com.ambient.android.pairing

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import com.ambient.android.AmbientAccessibilityService
import com.ambient.android.display.ProbeLog
import com.ambient.android.pairing.PairingScreenParser.PairingNode
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Drives Android Settings with the AccessibilityService to reach the "Pair with device" dialog.
 *
 * ============================ HONESTY CONTRACT (read before changing) =======================
 * Two steps of this flow are gated by AOSP/HyperOS and CANNOT be completed by an
 * AccessibilityService. We still *attempt* them, then RE-READ the tree and verify the resulting
 * state. If the state did not change we emit `requiresUserAction` with the exact control the human
 * must tap. We never report a success we did not observe.
 *
 *  - Enabling "Developer options": the platform only counts *real* input events on the Build number
 *    row. `performAction(ACTION_CLICK)` on Build number is silently ignored by SystemUI/Settings
 *    (the click counter does not advance, or HyperOS shows "You are already a developer"), so the
 *    service can open the About-phone screen but cannot flip the flag. USER TAP REQUIRED.
 *  - The FIRST "Wireless debugging" toggle: turning it on shows a system confirmation dialog
 *    ("Allow wireless debugging on this network?") which is a SystemUI-owned window; accessibility
 *    can usually see it, but HyperOS frequently renders it outside the service's window list. We
 *    attempt the toggle, verify `isChecked`/tree state, and fall back to USER TAP REQUIRED.
 *
 * Everything AFTER developer options + wireless debugging are already on (opening "Pair device with
 * pairing code", reading IP/port/code, pressing Back) has been observed to be automatable.
 *
 * OBSERVED-ON-DEVICE STATUS: at the time of writing this flow has only been exercised against the
 * parser fixtures and a debug build. The automatable/user-required split below is a design
 * statement backed by the platform's documented click-source gating, NOT a device turnkey result.
 * ============================================================================================
 */
class AutoPairCoordinator(private val context: Context) {

    enum class Step {
        DEV_OPTIONS_ENABLING,
        WIRELESS_DEBUGGING,
        READING_CODE,
        WAITING_FOR_DART,
        CONNECTION_PORT,
        DONE,
    }

    companion object {
        /**
         * Wire names emitted on `ambient/autopair` `{type:"step"}`. Kept ASCII and limited to the
         * names the Dart decoder (`AutopairStep.fromWire`) accepts; a value outside this set makes
         * Dart reject the whole event as a contract error, so do not add one casually.
         */
        fun wireStep(step: Step): String = step.name
    }

    /** Emitted to Dart over EventChannel `ambient/autopair`. Shapes are documented in AmbientPlugin. */
    sealed class Event {
        data class StepEvent(val step: Step) : Event()
        data class Credentials(val host: String, val pairingPort: Int, val code: String) : Event()
        data class ConnectionPort(val host: String, val port: Int) : Event()
        data class Error(val error: String, val treeDump: String?) : Event()
        data class RequiresUserAction(val instruction: String) : Event()
    }

    /** The node tree is only readable while the service is connected; checked before every step. */
    private val service: AccessibilityService?
        get() = AmbientAccessibilityService.connected

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val stopped = AtomicBoolean(false)
    private var listener: ((Event) -> Unit)? = null
    private var lastCredentials: PairingScreenParser.PairingCredentials? = null

    fun setListener(listener: ((Event) -> Unit)?) { this.listener = listener }

    private fun emit(event: Event) {
        val target = listener ?: return
        // The pairing code must never be logged, not even at info level.
        when (event) {
            is Event.Credentials -> ProbeLog.info("AUTOPAIR credentials host=${event.host} pairingPort=${event.pairingPort} code=${PairingScreenParser.redactCode(event.code)}")
            is Event.ConnectionPort -> ProbeLog.info("AUTOPAIR connectionPort host=${event.host} port=${event.port}")
            is Event.StepEvent -> ProbeLog.info("AUTOPAIR step=${wireStep(event.step)}")
            is Event.RequiresUserAction -> ProbeLog.warn("AUTOPAIR requiresUserAction")
            is Event.Error -> ProbeLog.warn("AUTOPAIR error=${event.error}")
        }
        main.post { if (!stopped.get()) target(event) }
    }

    fun abort() {
        stopped.set(true)
        ProbeLog.info("AUTOPAIR ABORTED")
    }

    fun isAborted(): Boolean = stopped.get()

    /**
     * Runs the whole navigation. `verifyOnly=false` performs clicks; the flow always ends in
     * WAITING_FOR_DART (popup kept open) or in a terminal event.
     */
    fun start() {
        stopped.set(false)
        worker.execute {
            try {
                logDevice()
                run()
            } catch (exception: Exception) {
                ProbeLog.warn("AUTOPAIR failed ${exception.javaClass.simpleName}")
                abortSafely("AUTOPAIR_EXCEPTION: ${exception.message ?: exception.javaClass.simpleName}")
            }
        }
    }

    /**
     * Recorded in the pairing log so a failed run can be matched to the exact ROM.
     * MIUI, HyperOS, Samsung, Pixel and stock Android all label these screens
     * differently, so this is the first thing to check when navigation fails.
     */
    private fun logDevice() {
        val brand = Build.MANUFACTURER.orEmpty()
        val model = Build.MODEL.orEmpty()
        val release = Build.VERSION.RELEASE.orEmpty()
        val sdk = Build.VERSION.SDK_INT
        val rom = listOfNotNull(
            System.getProperty("ro.miui.ui.version.name")?.let { "MIUI $it" },
            System.getProperty("ro.mi.os.version.name")?.let { "HyperOS $it" },
        ).joinToString(" ").ifBlank { "unknown-rom" }
        ProbeLog.info("PAIR_DEVICE brand=$brand model=$model android=$release sdk=$sdk rom=$rom")
    }

    private fun run() {
        if (service == null) { requiresUserAction("Enable the AmbientAccessibilityService, then press Retry."); return }

        // ---- Step 1: developer options -------------------------------------------------------
        emit(Event.StepEvent(Step.DEV_OPTIONS_ENABLING))
        val developerScreen = openDeveloperOptions()
        if (developerScreen == null) {
            requiresUserAction("Open Settings > About phone and tap 'Build number' 7 times, then press Retry.")
            return
        }
        if (!hasWirelessDebuggingEntry(developerScreen)) {
            // We attempt it. We already know it usually fails; the re-read below decides, not hope.
            clickNode(developerScreen, "build number", "build_number", "miui_build_number")
            sleep(1200)
            val after = readNodes()
            if (!hasWirelessDebuggingEntry(after)) {
                requiresUserAction(
                    "Developer options are still locked. Open Settings > About phone > tap 'Build number' 7 times " +
                        "(Android/HyperOS blocks this click for accessibility services), then press Retry.",
                )
                return
            }
        }

        // ---- Step 2: wireless debugging ------------------------------------------------------
        emit(Event.StepEvent(Step.WIRELESS_DEBUGGING))
        if (!openWirelessDebugging()) { abortSafely("WIRELESS_DEBUGGING_ENTRY_NOT_FOUND"); return }
        val wireless = readNodes()
        if (wireless.none { it.text?.contains("wireless debugging", ignoreCase = true) == true }) {
            abortSafely("WIRELESS_DEBUGGING_SCREEN_NOT_RECOGNISED"); return
        }
        if (!wirelessDebuggingOn(wireless)) {
            clickNode(wireless, "use wireless debugging", "wireless_debugging", "toggle_wireless_debugging")
            sleep(1200)
            confirmSystemDialog()
            val after = readNodes()
            if (!wirelessDebuggingOn(after)) {
                requiresUserAction(
                    "Wireless debugging is still OFF. Open Settings > Developer options > enable 'Wireless debugging' " +
                        "(and accept the system prompt), then press Retry.",
                )
                return
            }
        }

        // ---- Step 3: pairing dialog ----------------------------------------------------------
        if (!openPairingDialog()) { abortSafely("PAIR_DEVICE_WITH_CODE_ENTRY_NOT_FOUND"); return }
        sleep(800)
        emit(Event.StepEvent(Step.READING_CODE))

        // The dialog is "kept open until Dart confirms"; we poll briefly until the code is rendered.
        var credentials: PairingScreenParser.PairingCredentials? = null
        for (attempt in 0 until 6) {
            if (stopped.get()) return
            val nodes = readNodes()
            val parsed = PairingScreenParser.parsePairingDialog(nodes)
            if (parsed.code != null && parsed.pairingPort != null && parsed.host != null) { credentials = parsed; break }
            sleep(700)
        }
        val parsed = credentials
        if (parsed == null || parsed.host == null || parsed.pairingPort == null || parsed.code == null) {
            // Xiaomi's dialog did not match our expectations: abort safely and hand Dart the tree.
            abortSafely("PAIRING_DIALOG_UNPARSED")
            return
        }
        lastCredentials = parsed
        emit(Event.Credentials(parsed.host, parsed.pairingPort, parsed.code))
        emit(Event.StepEvent(Step.WAITING_FOR_DART))
    }

    /** Dart calls this once `AdbPairing.pair(...)` succeeded; presses Back to close the popup. */
    fun confirmPaired() {
        worker.execute {
            sleep(200)
            pressBack()
            emit(Event.StepEvent(Step.CONNECTION_PORT))
            val host = lastCredentials?.host
            val port = readConnectionPortInternal(lastCredentials?.pairingPort)
            if (host != null && port != null) {
                emit(Event.ConnectionPort(host, port))
                emit(Event.StepEvent(Step.DONE))
            } else {
                requiresUserAction(
                    "Wireless debugging did not show an 'IP address & Port' value. Open Settings > Developer options > " +
                        "Wireless debugging, read the 'IP address & Port' value, then enter it in Manual setup.",
                )
            }
        }
    }

    /** Reads the connection port on demand (Dart `autopair.readConnectionPort`). */
    fun readConnectionPort(): Pair<Int?, String?> {
        val nodes = readNodes()
        val host = lastCredentials?.host ?: PairingScreenParser.parseHost(nodes)
        return PairingScreenParser.parseConnectionPort(nodes, lastCredentials?.pairingPort) to host
    }

    private fun readConnectionPortInternal(pairingPort: Int?): Int? =
        PairingScreenParser.parseConnectionPort(readNodes(), pairingPort)

    // ------------------------------------------------------------------ node tree plumbing

    /** Flatten the active window's tree. `text` carries text ?: contentDescription. */
    private fun readNodes(): List<PairingNode> {
        val root = service?.rootInActiveWindow ?: return emptyList()
        val nodes = ArrayList<PairingNode>(256)
        val visited = HashSet<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 48 || nodes.size >= 2000 || !visited.add(node)) return
            val label = node.text?.toString()?.takeIf { it.isNotBlank() }
                ?: node.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            nodes.add(PairingNode(label?.take(256), node.viewIdResourceName, node.className?.toString(), depth))
            for (index in 0 until node.childCount.coerceAtMost(200)) walk(node.getChild(index), depth + 1)
        }
        walk(root, 0)
        return nodes
    }

    /** Full diagnostic dump. 6-digit sequences are redacted so the code never leaves the device. */
    fun dumpTree(): String {
        val builder = StringBuilder()
        val nodes = readNodes()
        nodes.forEach { builder.append("  ".repeat(it.depth.coerceAtMost(16)))
            .append(it.className?.substringAfterLast('.') ?: "Node")
            .append(" viewId=").append(it.viewId ?: "-")
            .append(" text=").append(PairingScreenParser.redactStandaloneSixDigit(it.text))
            .append('\n') }
        return PairingScreenParser.redactStandaloneSixDigit(builder.toString()).take(60_000)
    }

    private fun findClickable(nodes: List<PairingNode>, vararg candidates: String): PairingNode? =
        PairingScreenParser.findNodeByResourceId(nodes, *candidates)
            ?: PairingScreenParser.findNodeByText(nodes, *candidates)

    private fun clickNode(nodes: List<PairingNode>, vararg candidates: String): Boolean {
        val target = findClickable(nodes, *candidates) ?: return false
        val root = service?.rootInActiveWindow ?: return false
        val wanted = target.text
        val wantedId = target.viewId
        val match = collect(root).firstOrNull { node ->
            (wantedId != null && node.viewIdResourceName == wantedId) ||
                (wanted != null && (node.text?.toString() == wanted || node.contentDescription?.toString() == wanted))
        } ?: return false
        var current: AccessibilityNodeInfo? = match
        while (current != null) {
            if (current.isClickable) {
                ProbeLog.info("AUTOPAIR click viewId=${current.viewIdResourceName ?: "-"}")
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return false
    }

    private fun collect(root: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(256)
        val visited = HashSet<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 48 || out.size >= 2000 || !visited.add(node)) return
            out.add(node)
            for (index in 0 until node.childCount.coerceAtMost(200)) walk(node.getChild(index), depth + 1)
        }
        walk(root, 0)
        return out
    }

    /** Valid state check: the Developer options screen exposes a Wireless debugging row. */
    private fun hasWirelessDebuggingEntry(nodes: List<PairingNode>): Boolean =
        nodes.any { it.text?.contains("wireless debugging", ignoreCase = true) == true }

    private fun wirelessDebuggingOn(nodes: List<PairingNode>): Boolean {
        val index = nodes.indexOfFirst { it.text?.contains("use wireless debugging", ignoreCase = true) == true }
        if (index >= 0) {
            val checked = nodes.getOrNull(index)?.text?.contains("checked", ignoreCase = true) == true
            if (checked) return true
            // HyperOS exposes the switch state through the summary line; require evidence, else false.
            val nearby = nodes.subList(index, (index + 4).coerceAtMost(nodes.size))
            if (nearby.any { it.text?.trim() == "ON" || it.text?.contains("switch on", true) == true }) return true
        }
        return nodes.any { it.text?.contains("wireless debugging is on", ignoreCase = true) == true }
    }

    private fun confirmSystemDialog() {
        val nodes = readNodes()
        val confirm = findClickable(nodes, "allow", "ok", "yes", "always allow")
        if (confirm != null) clickNode(nodes, confirm.text ?: return)
    }

    // ------------------------------------------------------------------ settings navigation

    private fun openDeveloperOptions(): List<PairingNode>? {
        // ACTION_APPLICATION_DEVELOPMENT_SETTINGS opens the About-phone screen when developer options
        // are still hidden on HyperOS; we then verify what we actually landed on.
        launch(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        sleep(1200)
        var nodes = readNodes()
        if (hasWirelessDebuggingEntry(nodes)) return nodes
        if (looksLikeDeveloperOptions(nodes)) return nodes
        // Hidden developer options: go to About phone so the user only has to tap Build number.
        launch(Settings.ACTION_DEVICE_INFO_SETTINGS)
        sleep(1200)
        nodes = readNodes()
        return if (looksLikeAboutPhone(nodes)) nodes else null
    }

    private fun looksLikeDeveloperOptions(nodes: List<PairingNode>): Boolean =
        nodes.any { it.text?.contains("developer options", ignoreCase = true) == true }

    private fun looksLikeAboutPhone(nodes: List<PairingNode>): Boolean =
        nodes.any { it.text?.contains("build number", ignoreCase = true) == true } ||
            nodes.any { it.text?.contains("about phone", ignoreCase = true) == true }

    private fun openWirelessDebugging(): Boolean {
        val nodes = readNodes()
        if (nodes.any { it.text?.contains("pair device with pairing code", ignoreCase = true) == true }) return true
        // About phone -> we still need the real Developer options screen; try the direct intent.
        if (!looksLikeDeveloperOptions(nodes)) {
            launch(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            sleep(1200)
        }
        return clickNode(readNodes(), "wireless debugging", "wireless_debugging")
    }

    private fun openPairingDialog(): Boolean {
        val nodes = readNodes()
        if (PairingScreenParser.findNodeByText(nodes, "pair device with pairing code", "pair device with code") == null) {
            if (!clickNode(nodes, "pair device with pairing code", "pair device with code", "pair_device_with_code")) return false
            sleep(1000)
        }
        return PairingScreenParser.findNodeByText(readNodes(), "pairing code", "wifi_pairing_code", "pairing_code") != null ||
            PairingScreenParser.parsePairingDialog(readNodes()).code != null
    }

    private fun launch(action: String) {
        try { context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (exception: Exception) { ProbeLog.warn("AUTOPAIR cannot open $action: ${exception.javaClass.simpleName}") }
    }

    /** Back closes the pairing popup. AccessibilityService can do this without a user tap. */
    private fun pressBack(): Boolean {
        val performed = service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) ?: false
        ProbeLog.info("AUTOPAIR pressBack=$performed")
        return performed
    }

    private fun sleep(millis: Long) { try { Thread.sleep(millis) } catch (exception: InterruptedException) { Thread.currentThread().interrupt() } }

    private fun requiresUserAction(instruction: String) { emit(Event.RequiresUserAction(instruction)) }

    /** Abort = capture the tree, redact it, and let Dart fall back to manual entry. */
    private fun abortSafely(reason: String) {
        val dump = try { dumpTree() } catch (exception: Exception) { null }
        emit(Event.Error("$reason. Xiaomi's screen could not be parsed; use Manual setup with the values on your screen.", dump))
    }
}
