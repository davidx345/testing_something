package com.ambient.android.pairing

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import com.ambient.android.AmbientAccessibilityService
import com.ambient.android.contracts.CredentialRedaction
import com.ambient.android.display.ProbeLog
import com.ambient.android.pairing.PairingScreenParser.PairingNode
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** User-started Settings navigation. All writes are verified; owner authentication is a handoff. */
class AutoPairCoordinator(private val context: Context) {
    enum class Step { DEV_OPTIONS_ENABLING, WIRELESS_DEBUGGING, READING_CODE, WAITING_FOR_DART, CONNECTION_PORT, DONE }
    companion object { fun wireStep(step: Step): String = step.name }
    sealed class Event {
        data class StepEvent(val step: Step) : Event()
        data class Credentials(val host: String, val pairingPort: Int, val code: String) : Event()
        data class ConnectionPort(val host: String, val port: Int) : Event()
        data class Error(val error: String, val treeDump: String?) : Event()
        data class RequiresUserAction(val instruction: String) : Event()
    }
    private data class Node(val info: AccessibilityNodeInfo, val value: PairingNode)
    private val service: AccessibilityService? get() = AmbientAccessibilityService.connected
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val version = AtomicInteger()
    private val running = AtomicBoolean()
    @Volatile private var stopped = true
    @Volatile private var listener: ((Event) -> Unit)? = null
    private var pairPort: Int? = null
    private var startedVersion = -1

    fun setListener(listener: ((Event) -> Unit)?) { this.listener = listener }
    fun isAborted(): Boolean = stopped
    fun abort(notify: Boolean = false) {
        stopped = true; version.incrementAndGet()
        ProbeLog.info("AUTOPAIR ABORTED")
        if (notify) {
            val expected = version.get()
            val target = listener
            main.post { if (stopped && version.get() == expected) target?.invoke(Event.Error("SETUP_CANCELLED", null)) }
        }
    }
    fun close() { abort(); listener = null; worker.shutdownNow() }
    private fun active() = !stopped && version.get() == startedVersion
    private fun guard() { check(active() && service != null) { "SETUP_CANCELLED_OR_ACCESSIBILITY_DISCONNECTED" } }
    private fun emit(event: Event) {
        if (!active()) return
        val expected = startedVersion
        val target = listener ?: return
        main.post { if (!stopped && version.get() == expected) target(event) }
    }
    private fun step(value: Step) {
        guard(); ProbeLog.info("AUTOPAIR step=" + value.name); emit(Event.StepEvent(value))
    }
    fun start() {
        if (!running.compareAndSet(false, true)) return
        stopped = false
        val expected = version.incrementAndGet()
        worker.execute {
            startedVersion = expected
            try {
                guard(); pairPort = null
                ProbeLog.info("PAIR_DEVICE brand=" + Build.MANUFACTURER + " model=" + Build.MODEL +
                    " android=" + Build.VERSION.RELEASE + " sdk=" + Build.VERSION.SDK_INT)
                runSetup()
            } catch (error: Exception) {
                if (active()) fail("AUTOPAIR_EXCEPTION:" + error.javaClass.simpleName, "Open Ambient and retry setup")
            } finally { running.set(false) }
        }
    }
    private fun developerEnabled() = Settings.Global.getInt(context.contentResolver,
        Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
    private fun ownerPrompt(): Boolean = nodes().any { node ->
        val text = node.value.text.orEmpty()
        text.contains("confirm your", true) ||
            Regex("\\b(confirm|enter|draw|verify)\\b.*\\b(pin|password|pattern|identity|screen lock)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) ||
            text.contains("enter your pin", true) ||
            text.contains("enter your password", true) || text.contains("verify your identity", true) ||
            text.contains("confirm screen lock", true) || node.info.isPassword
    }

    private fun runSetup() {
        step(Step.DEV_OPTIONS_ENABLING)
        if (!developerEnabled()) {
            launch(Settings.ACTION_DEVICE_INFO_SETTINGS); pause(700)
            var build = find("build number", "build_number", "miui_build_number", "miui version", "os version")
            if (build == null) {
                click("detailed info and specs", "all specs", "all specifications", "software information")
                pause(500)
                build = find("build number", "build_number", "miui_build_number", "miui version", "os version")
            }
            if (build == null) { fail("BUILD_NUMBER_NOT_FOUND", "Settings > About phone > Build number / OS version"); return }
            var outcome = SettingsSetupPolicy.enableDeveloperOptions(::developerEnabled, ::ownerPrompt, {
                guard()
                click("build number", "build_number", "miui_build_number", "miui version", "os version")
            }, { pause(220) })
            if (outcome == SettingsSetupPolicy.DeveloperResult.NOT_ENABLED) {
                ProbeLog.warn("DEV_OPTIONS_ACTION_CLICK_NOT_EFFECTIVE; trying observed-node gestures")
                outcome = SettingsSetupPolicy.enableDeveloperOptions(::developerEnabled, ::ownerPrompt, {
                    val target = find("build number", "build_number", "miui_build_number", "miui version", "os version")
                    target != null && performClick(target, true)
                }, { pause(220) })
            }
            if (outcome != SettingsSetupPolicy.DeveloperResult.ENABLED) {
                fail("DEV_OPTIONS_" + outcome.name, if (outcome == SettingsSetupPolicy.DeveloperResult.OWNER_CONFIRMATION)
                    "Confirm your phone's screen lock in Settings, then return to Ambient"
                    else "Settings > About phone > Build number / OS version; developer mode did not become enabled")
                return
            }
        }
        guard(); check(developerEnabled())
        ProbeLog.info("DEV_OPTIONS_ENABLED=true")
        step(Step.WIRELESS_DEBUGGING)
        if (!openWireless()) { fail("WIRELESS_DEBUGGING_ENTRY_NOT_FOUND", "Settings > System / Additional settings > Developer options > Wireless debugging"); return }
        var screen = values()
        if (!SettingsSetupPolicy.wirelessEnabled(screen)) {
            val toggle = SettingsSetupPolicy.wirelessSwitch(screen)
            if (toggle == null || !clickValue(toggle)) {
                fail("WIRELESS_DEBUGGING_SWITCH_NOT_FOUND", "Wireless debugging > Use wireless debugging switch"); return
            }
            repeat(10) {
                pause(300)
                if (!SettingsSetupPolicy.wirelessEnabled(values())) confirmNetworkDialog()
            }
            screen = values()
            if (!SettingsSetupPolicy.wirelessEnabled(screen)) {
                fail("WIRELESS_DEBUGGING_NOT_ENABLED", "Wireless debugging > Use wireless debugging; approve Allow wireless debugging on this network"); return
            }
        }
        ProbeLog.info("WIRELESS_DEBUGGING_ON=true")
        // Before the dialog opens, retain the real connection port when it is already exposed.
        val beforePort = PairingScreenParser.parseConnectionPort(screen)
        if (beforePort != null) ProbeLog.info("CONNECTION_PORT_BEFORE_PAIRING=" + beforePort)
        if (!click("pair device with pairing code", "pair device with code", "pair_device_with_code")) {
            fail("PAIRING_CONTROL_NOT_FOUND", "Wireless debugging > Pair device with pairing code"); return
        }
        step(Step.READING_CODE)
        var parsed = PairingScreenParser.PairingCredentials()
        for (attempt in 0 until 15) {
            pause(250)
            parsed = PairingScreenParser.parsePairingDialog(values())
            if (parsed.code != null && parsed.pairingPort != null) break
        }
        val code = parsed.code
        val port = parsed.pairingPort
        if (code == null || port == null) {
            fail("PAIRING_DIALOG_UNPARSED", "Wireless debugging > Pair device with pairing code: pairing code and IP address & Port"); return
        }
        guard(); pairPort = port
        ProbeLog.info("PAIRING_CODE_READ=true")
        ProbeLog.info("PAIRING_PORT_READ=" + port)
        // The advertised LAN address is diagnostic only. Same-phone pairing uses loopback.
        emit(Event.Credentials("127.0.0.1", port, code))
        step(Step.WAITING_FOR_DART)
        // Keep the popup open until Dart confirms pair success: closing early can stop its listener.
    }

    fun confirmPaired() {
        val expected = version.get()
        worker.execute {
            if (stopped || version.get() != expected) return@execute
            try {
                guard()
                val screenBeforeClose = values()
                val popupVisible = PairingScreenParser.parseCode(screenBeforeClose) != null ||
                    screenBeforeClose.any { it.text?.trim()?.matches(Regex("pair with device|pair device", RegexOption.IGNORE_CASE)) == true }
                if (popupVisible && !service!!.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) {
                    fail("PAIRING_POPUP_CLOSE_FAILED", "Close the Pair with device popup"); return@execute
                }
                step(Step.CONNECTION_PORT)
                var port: Int? = null
                for (attempt in 0 until 15) {
                    pause(250)
                    val screen = values()
                    // A still-visible pairing code is never accepted as the main connection screen.
                    if (PairingScreenParser.parseCode(screen) == null)
                        port = PairingScreenParser.parseConnectionPort(screen, pairPort)
                    if (port != null) break
                }
                if (port == null) { fail("CONNECTION_PORT_NOT_FOUND", "Wireless debugging > IP address & Port (outside the pairing popup)"); return@execute }
                ProbeLog.info("CONNECTION_PORT_READ=" + port)
                emit(Event.ConnectionPort("127.0.0.1", port))
                step(Step.DONE)
            } catch (error: Exception) {
                if (active()) fail("CONNECTION_PORT_EXCEPTION:" + error.javaClass.simpleName, "Wireless debugging > IP address & Port")
            }
        }
    }
    fun readConnectionPort(): Pair<Int?, String?> {
        val port = PairingScreenParser.parseConnectionPort(values(), pairPort)
        return port to if (port == null) null else "127.0.0.1"
    }
    private fun openWireless(): Boolean {
        launch(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS); pause(650)
        if (find("wireless debugging", "wireless_debugging") != null)
            return click("wireless debugging", "wireless_debugging").also { pause(500) }
        // Samsung, Xiaomi and stock Android have different parent menus.
        launch(Settings.ACTION_SETTINGS); pause(500)
        click("system", "additional settings"); pause(350)
        if (!click("developer options", "development settings", "development_settings")) return false
        pause(450)
        return click("wireless debugging", "wireless_debugging").also { pause(500) }
    }
    private fun confirmNetworkDialog() {
        val entries = nodes()
        if (entries.none { it.value.text?.contains("allow wireless debugging", true) == true }) return
        // Consent covers this connection. Do not tick "Always allow" or any unrelated permission.
        val allow = entries.firstOrNull { it.value.text?.trim().equals("allow", true) } ?: return
        performClick(allow)
    }
    private fun values(): List<PairingNode> = nodes().map { it.value }
    private fun settingsPackage(name: String) = name == "com.android.settings" ||
        name == "com.android.systemui" || name == "com.miui.securitycenter" ||
        name == "com.miui.securityadd" || name == "com.xiaomi.securitycenter"
    private fun nodes(): List<Node> {
        val connected = service ?: return emptyList()
        val roots = connected.windows.filter { it.displayId == 0 }.mapNotNull { it.root }.toMutableList()
        connected.rootInActiveWindow?.takeIf { it.window?.displayId == 0 }?.let { roots.add(it) }
        val result = mutableListOf<Node>()
        val seen = HashSet<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo?, depth: Int, path: String) {
            if (node == null || depth > 40 || seen.size >= 2000 || !seen.add(node)) return
            if (!settingsPackage(node.packageName?.toString().orEmpty())) return
            if (node.isVisibleToUser) {
                val pairingValue = Regex("pairing_code|wifi_pairing_ip|pairing_port", RegexOption.IGNORE_CASE).containsMatchIn(node.viewIdResourceName.orEmpty())
                val text = if ((node.isPassword || node.isEditable) && !pairingValue) "[REDACTED]" else
                    node.text?.toString()?.takeIf { it.isNotBlank() } ?: node.contentDescription?.toString()
                result.add(Node(node, PairingNode(text?.take(512), node.viewIdResourceName,
                    node.className?.toString(), depth, if (node.isCheckable) node.isChecked else null,
                    node.isCheckable, node.isEnabled, node.stateDescription?.toString(),
                    node.windowId, path)))
            }
            for (index in 0 until node.childCount.coerceAtMost(200)) {
                if (seen.size >= 2000) break
                visit(node.getChild(index), depth + 1, path + "." + index)
            }
        }
        roots.forEach { visit(it, 0, "0") }
        return result
    }
    private fun match(entries: List<Node>, candidates: Array<out String>): Node? {
        for (candidate in candidates) entries.firstOrNull { it.value.enabled &&
            it.value.text?.trim().equals(candidate, true) }?.let { return it }
        for (candidate in candidates) entries.firstOrNull { it.value.enabled &&
            it.value.text?.contains(candidate, true) == true }?.let { return it }
        for (candidate in candidates) entries.firstOrNull { it.value.enabled &&
            it.value.viewId?.contains(candidate, true) == true }?.let { return it }
        return null
    }
    private fun find(vararg candidates: String): Node? {
        guard()
        for (direction in listOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
            for (attempt in 0 until 9) {
                match(nodes(), candidates)?.let { return it }
                val list = nodes().firstOrNull { it.info.isScrollable && it.info.packageName?.toString() == "com.android.settings" } ?: break
                if (!list.info.performAction(direction)) break
                pause(180)
            }
        }
        return null
    }
    private fun click(vararg candidates: String): Boolean = find(*candidates)?.let { performClick(it) } == true
    private fun clickValue(value: PairingNode): Boolean = nodes().firstOrNull {
        it.value.windowId == value.windowId && it.value.path == value.path && it.value.viewId == value.viewId
    }?.let { performClick(it) } == true
    private fun performClick(target: Node, gestureOnly: Boolean = false): Boolean {
        guard()
        var node: AccessibilityNodeInfo? = target.info
        while (!gestureOnly && node != null) {
            if (node.isClickable && node.isEnabled) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                break
            }
            node = node.parent
        }
        // HyperOS can reject ACTION_CLICK. Gesture fallback is tied to the observed Settings node.
        val bounds = Rect().also { target.info.getBoundsInScreen(it) }
        if (bounds.isEmpty || !target.info.isVisibleToUser || !target.info.isEnabled) return false
        val latch = CountDownLatch(1)
        val success = AtomicBoolean()
        val connected = service ?: return false
        val expected = version.get()
        main.post {
            if (stopped || version.get() != expected) { latch.countDown(); return@post }
            val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
            val gesture = GestureDescription.Builder().setDisplayId(0)
                .addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
            if (!connected.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(description: GestureDescription?) { success.set(true); latch.countDown() }
                override fun onCancelled(description: GestureDescription?) { latch.countDown() }
            }, main)) latch.countDown()
        }
        return latch.await(1500, TimeUnit.MILLISECONDS) && success.get() && active()
    }
    private fun launch(action: String) {
        guard(); context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    private fun pause(ms: Long) { guard(); Thread.sleep(ms); guard() }
    fun dumpTree(): String {
        if (ownerPrompt()) return "OWNER_AUTHENTICATION_WINDOW=[REDACTED]"
        return PairingScreenParser.redactStandaloneSixDigit(CredentialRedaction.redactAll(
        values().joinToString("\n") { "window=" + it.windowId + " path=" + it.path +
            " id=" + it.viewId + " class=" + it.className + " checked=" + it.checked +
            " enabled=" + it.enabled + " state=" + it.stateDescription + " text=" +
            if (it.text?.trim()?.matches(Regex("[0-9]{3}")) == true) "***" else it.text }
    )).take(16000)
    }
    private fun fail(reason: String, control: String) {
        if (!active()) return
        val detail = reason + "; required control: " + control
        val dump = try { dumpTree() } catch (error: Exception) { "TREE_UNAVAILABLE:" + error.javaClass.simpleName }
        ProbeLog.warn("AUTOPAIR_BLOCKED " + detail)
        dump.chunked(3000).forEach { ProbeLog.warn("AUTOPAIR_TREE " + it) }
        emit(Event.Error(detail, dump))
    }
}
