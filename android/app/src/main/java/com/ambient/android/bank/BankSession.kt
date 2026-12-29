package com.ambient.android.bank

import android.content.Context
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.ambient.android.contracts.CredentialRedaction
import com.ambient.android.contracts.DisplayHandle
import com.ambient.android.contracts.LaunchResult
import com.ambient.android.display.DisplayAccessibility
import com.ambient.android.display.ProbeLog
import com.ambient.android.display.VirtualDisplayManager
import com.ambient.android.shell.ShellBridge
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/** Owned by AmbientPlugin's serial worker. Cancellation from the main thread never waits for ADB. */
class BankSession(private val context: Context, private val accessibility: DisplayAccessibility, private val shell: ShellBridge) {
    private val generation = AtomicInteger()
    private var backend: VirtualDisplayManager? = null
    private var handle: DisplayHandle? = null
    private var packageName = ""
    @Volatile private var active = false
    @Volatile private var activeGeneration = -1
    @Volatile var displayId: Int? = null
        private set
    val activeDisplayId: Int? get() = displayId.takeIf { active && activeGeneration == generation.get() }
    val sessionVersion: Int get() = generation.get()
    internal data class PaymentFrame(val text: String, val fields: List<TransferField>, val buttons: Map<String, String>,
        val names: List<String>, val nodes: Map<String, AccessibilityNodeInfo>) { override fun toString() = "PaymentFrame([LOCAL])" }
    internal fun paymentFrame(): PaymentFrame {
        val observed = snapshot()
        val text = observed.nodes.values.filter { !it.isEditable && !it.isPassword }.mapNotNull {
            it.text?.toString()?.takeIf(String::isNotBlank) ?: it.contentDescription?.toString()?.takeIf(String::isNotBlank)
        }.joinToString("\n")
        val named = observed.nodes.values.filter { !it.isEditable && !it.isPassword }
        val explicit = named.filter { Regex("recipient_?name|beneficiary_?name|receiver_?name|payee_?name", RegexOption.IGNORE_CASE).containsMatchIn(it.viewIdResourceName.orEmpty()) }
        val names = (if (explicit.isEmpty()) named.filter { Regex("account_?name", RegexOption.IGNORE_CASE).containsMatchIn(it.viewIdResourceName.orEmpty()) } else explicit)
            .mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }
        return PaymentFrame(text, observed.fields.map {
            val node = checkNotNull(observed.nodes[it.key])
            TransferField(it.key, node.viewIdResourceName.orEmpty(), it.label, node.text?.toString().orEmpty(), it.inputType, it.password)
        }, observed.buttons, if (names.isEmpty()) TransferUiPolicy.recipientNames(text) else names, observed.nodes)
    }
    internal fun paymentInput(field: TransferField, value: String): Boolean {
        val observed = paymentFrame()
        val fresh = observed.fields.singleOrNull { it.key == field.key && it.label == field.label } ?: return false
        val node = checkNotNull(observed.nodes[fresh.key])
        if (TransferUiPolicy.sameValue(value, fresh.value)) return true
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        val accepted = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (!accepted && BankKeyboardInput.type(packageName, checkNotNull(activeDisplayId), node, value) != KeyboardResult.VERIFIED) return false
        return paymentFrame().fields.any { it.key == field.key && TransferUiPolicy.sameValue(value, it.value) }
    }
    internal fun paymentPin(field: TransferField, value: String, allowed: () -> Boolean): Boolean {
        val observed = paymentFrame()
        if (!TransferUiPolicy.isTransactionPin(observed.text) || observed.fields.none { it.key == field.key && it.label == field.label }) return false
        val node = observed.nodes[field.key] ?: return false
        if (!allowed()) return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) ||
            BankKeyboardInput.type(packageName, checkNotNull(activeDisplayId), node, value) == KeyboardResult.VERIFIED
    }
    internal fun paymentClick(key: String): Boolean = paymentFrame().nodes[key]?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    internal fun paymentClickVerified(key: String, verify: (PaymentFrame) -> Boolean): Boolean {
        val fresh = paymentFrame()
        val node = fresh.nodes[key] ?: return false
        if (!verify(fresh)) return false
        return node.performAction(AccessibilityNodeInfo.ACTION_CLICK) ||
            verify(paymentFrame()) && accessibility.tapNodeAndWait(checkNotNull(activeDisplayId), android.graphics.Rect().also(node::getBoundsInScreen))
    }
    internal fun keypad(value: String, allowed: () -> Boolean, screen: (PaymentFrame) -> Boolean): Boolean {
        for (digit in value) {
            if (!allowed()) return false
            val fresh = paymentFrame()
            if (!screen(fresh)) return false
            val key = BankKeypadPolicy.digits(fresh.buttons)?.get(digit) ?: return false
            if (!paymentClickVerified(key) { allowed() && screen(it) && BankKeypadPolicy.digits(it.buttons)?.get(digit) == key }) return false
        }
        return allowed()
    }

    fun invalidate() { active = false; generation.incrementAndGet() }
    fun start(): Map<String, Any?> {
        stop()
        check(shell.isConnected()) { "Finish phone pairing before starting the bank test" }
        packageName = checkNotNull(BankTargetStore(context).selected()) { "Choose a bank app first" }
        val expected = generation.get()
        val manager = VirtualDisplayManager(context, accessibility, shell)
        backend = manager
        try {
            val created = manager.createVirtualDisplay(720, 1280, 320)
            handle = created; displayId = created.displayId
            check(expected == generation.get()) { "Bank test cancelled before launch" }
            val launched = manager.launchOnDisplay(packageName, created.displayId)
            check(launched is LaunchResult.Success) { (launched as? LaunchResult.Failure)?.reason ?: "Bank launch failed" }
            check(expected == generation.get()) { "Bank test cancelled" }
            activeGeneration = expected
            active = true
            return mapOf("displayId" to created.displayId, "package" to packageName, "opened" to true)
        } catch (exception: Exception) { resultLines(false, null, 0).forEach(ProbeLog::info); stop(); throw exception }
    }

    private data class Snapshot(val fields: List<LoginField>, val nodes: Map<String, AccessibilityNodeInfo>,
        val buttons: Map<String, String>, val text: String, val token: String, val nodeCount: Int)

    private fun snapshot(): Snapshot {
        check(activeDisplayId != null && BankTargetStore(context).selected() == packageName) { "Bank test stopped or selected app changed" }
        val id = checkNotNull(handle).displayId
        val root = checkNotNull(checkNotNull(backend).readTree(id)) { "The bank does not expose a tree on this display" }
        check(root.packageName?.toString() == packageName) { "The selected bank is not the active app on this display" }
        val fields = mutableListOf<LoginField>()
        val nodes = linkedMapOf<String, AccessibilityNodeInfo>()
        val buttons = linkedMapOf<String, String>()
        val labels = mutableListOf<String>()
        val visited = HashSet<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo?, path: String, depth: Int) {
            if (node == null || depth > 32 || visited.size >= 500 || !visited.add(node)) return
            if (node.isVisibleToUser) {
                val key = "${node.viewIdResourceName.orEmpty()}|path:$path"
                nodes[key] = node
                val label = CredentialRedaction.redact(packageName, "${node.hintText?.toString().orEmpty()} ${node.contentDescription?.toString().orEmpty()} ${node.viewIdResourceName.orEmpty()}")
                    .replace(Regex("([a-z])([A-Z])"), "$1 $2").replace('_', ' ').replace('/', ' ')
                if (node.isEditable && node.isEnabled) {
                    val kind = node.inputType and 15
                    val variation = node.inputType and 4080
                    val password = node.isPassword || (kind == 1 && variation in setOf(128, 144, 224)) || (kind == 2 && variation == 16)
                    fields.add(LoginField(key, label.take(200), node.inputType, password))
                } else if (!node.isPassword) {
                    val labelText = node.text?.toString()?.takeIf(String::isNotBlank) ?: node.contentDescription?.toString().orEmpty()
                    val text = CredentialRedaction.redact(packageName, labelText).trim()
                    if (text.isNotBlank()) labels.add(text.take(200))
                    if (node.isClickable && node.isEnabled) buttons[key] = text
                }
            }
            for (index in 0 until node.childCount.coerceAtMost(500)) {
                if (visited.size >= 500) break
                visit(node.getChild(index), "$path.$index", depth + 1)
            }
        }
        visit(root, "0", 0)
        check(visited.size < 500) { "Bank screen is too large to inspect safely" }
        // Some banks put labels in a child TextView and the click action on its parent.
        val paths = nodes.entries.associateBy { it.key.substringAfter("|path:") }
        for ((key, child) in nodes) {
            if (child.isEditable || child.isPassword) continue
            val rawLabel = child.text?.toString()?.trim().orEmpty()
            if (rawLabel.isBlank()) continue
            var path = key.substringAfter("|path:")
            for (depth in 0 until 8) {
                if (!path.contains('.')) break
                path = path.substringBeforeLast('.')
                val parent = paths[path] ?: continue
                if (parent.value.isClickable && parent.value.isEnabled) {
                    if (!buttons[parent.key].isNullOrBlank()) break
                    val labelsInParent = paths.filterKeys { it.startsWith(path + ".") }.values
                        .filter { !it.value.isEditable && !it.value.isPassword }.mapNotNull {
                            it.value.text?.toString()?.trim()?.takeIf(String::isNotBlank)
                        }.distinct()
                    if (labelsInParent.singleOrNull() == rawLabel ||
                        rawLabel.matches(Regex("[0-9]")) && labelsInParent.count { it.matches(Regex("[0-9]")) } == 1 &&
                        labelsInParent.all { it == rawLabel || it.matches(Regex("[a-zA-Z]{1,4}")) }) {
                        buttons[parent.key] = CredentialRedaction.redact(packageName, rawLabel)
                    }
                    break
                }
            }
        }
        val text = labels.joinToString("\n")
        val fingerprint = "$packageName|$id|${generation.get()}|$text|$fields|$buttons"
        val token = MessageDigest.getInstance("SHA-256").digest(fingerprint.toByteArray()).joinToString("") { "%02x".format(it) }
        return Snapshot(fields, nodes, buttons, text, token, visited.size)
    }

    fun inspect(): Map<String, Any?> {
        val id = checkNotNull(activeDisplayId) { "Start the bank test first" }
        val black = checkNotNull(backend).isScreenshotBlack(id)
        val observed = try { snapshot() } catch (exception: IllegalStateException) {
            val lines = resultLines(true, black, 0)
            lines.forEach(ProbeLog::info)
            return mapOf("displayId" to id, "lines" to lines, "canFill" to false, "reason" to exception.message)
        }
        val otp = OtpScreenPolicy.plan(observed.text, observed.fields, observed.buttons)
        val plan = if (otp == null) LoginScreenPolicy.plan(observed.text, observed.fields, observed.buttons) else null
        val lines = resultLines(true, black, observed.nodeCount)
        lines.forEach(ProbeLog::info)
        return mapOf("displayId" to id, "lines" to lines, "canFill" to (plan != null), "token" to observed.token,
            "otpToken" to otp?.let { otpToken(it, observed.text) }, "otpPayment" to otp?.payment,
            "otpContext" to if (otp != null) observed.text.take(4000) else null,
            "fields" to listOfNotNull(plan?.loginKey?.let { "Phone / email / login ID" }, plan?.passwordKey?.let { "Login password / PIN" }),
            "canSubmit" to (plan?.submitKey != null),
            "reason" to if (otp != null) "The bank requests an OTP." else if (plan == null) "No eligible login control on this screen. An unreadable custom control cannot be automated safely." else null)
    }

    fun fill(token: String, confirmed: Boolean): Map<String, Any?> {
        require(confirmed) { "Confirm login autofill before using saved credentials" }
        val before = snapshot()
        check(token == before.token) { "The bank screen changed; inspect it again before confirming" }
        check(OtpScreenPolicy.plan(before.text, before.fields, before.buttons) == null) { "Login credentials cannot be used for an OTP challenge" }
        val plan = checkNotNull(LoginScreenPolicy.plan(before.text, before.fields, before.buttons)) { "This screen is not eligible for login autofill" }
        val profile = checkNotNull(BankCredentialStore(context).read(packageName)) { "Save a login profile first" }
        CredentialRedaction.remember(packageName, profile.login, profile.password, profile.transactionPin)
        var filled = 0
        for ((key, value) in listOfNotNull(plan.loginKey?.let { it to profile.login }, plan.passwordKey?.let { it to profile.password })) {
            val fresh = snapshot()
            check(OtpScreenPolicy.plan(fresh.text, fresh.fields, fresh.buttons) == null) { "Bank now requests an OTP; saved login typing stopped" }
            val freshPlan = LoginScreenPolicy.plan(fresh.text, fresh.fields, fresh.buttons)
            check(freshPlan == plan) { "The bank screen changed during autofill; continue manually" }
            val node = checkNotNull(fresh.nodes[key]) { "Login control disappeared" }
            val arguments = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
            val accepted = node.text?.toString() == value || node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
            if (!accepted) {
                val typed = BankKeyboardInput.type(packageName, checkNotNull(handle).displayId, node, value)
                if (typed == KeyboardResult.REQUESTED) return mapOf("filled" to filled, "submitted" to false, "typingRequested" to true)
                check(typed == KeyboardResult.VERIFIED) { "The bank rejected verified login typing. Its controls may not support automation." }
            }
            filled++
        }
        // Filling is not authentication success. Refresh after input enables the login button.
        var submitted = false
        val fresh = try { snapshot() } catch (_: IllegalStateException) { null }
        if (fresh != null && OtpScreenPolicy.plan(fresh.text, fresh.fields, fresh.buttons) == null) {
            val after = LoginScreenPolicy.plan(fresh.text, fresh.fields, fresh.buttons)
            if (after?.loginKey == plan.loginKey && after?.passwordKey == plan.passwordKey && after?.submitKey != null) {
                submitted = fresh.nodes[after.submitKey]?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
            }
        }
        ProbeLog.info("LOGIN_FIELDS_FILLED=$filled LOGIN_SUBMITTED=$submitted")
        return mapOf("filled" to filled, "submitted" to submitted)
    }

    private fun resultLines(opened: Boolean, black: Boolean?, nodes: Int) = listOf(
        "RESULT OPENED=$opened", "RESULT SCREENSHOT_BLACK=${black ?: "UNKNOWN"}",
        "RESULT TREE_READABLE=${nodes > 0} NODES=$nodes",
    )
    private fun otpToken(plan: OtpPlan, text: String): String {
        return OtpChallengeBinding.token(packageName, checkNotNull(activeDisplayId), generation.get(), plan, text)
    }
    fun verifyOtpChallenge(token: String, paymentApproved: Boolean = false): String {
        val observed = snapshot()
        val plan = checkNotNull(OtpScreenPolicy.plan(observed.text, observed.fields, observed.buttons)) { "No readable OTP challenge is active" }
        check(otpToken(plan, observed.text) == token) { "OTP challenge changed; request a new code" }
        check(!plan.payment || paymentApproved) { "Review this bank request before approving a payment OTP" }
        return packageName
    }
    fun submitOtp(token: String, code: String, paymentApproved: Boolean = false): Map<String, Any?> {
        require(code.matches(Regex("[0-9]{4,8}"))) { "Enter the 4–8 digit OTP" }
        verifyOtpChallenge(token, paymentApproved)
        val observed = snapshot()
        val plan = checkNotNull(OtpScreenPolicy.plan(observed.text, observed.fields, observed.buttons))
        require(plan.keys.size == 1 || plan.keys.size == code.length) { "OTP control count does not match the code" }
        CredentialRedaction.rememberOtp(packageName, code)
        for ((index, key) in plan.keys.withIndex()) {
            verifyOtpChallenge(token, paymentApproved)
            val fresh = snapshot()
            val node = checkNotNull(fresh.nodes[key]) { "OTP field disappeared" }
            val value = if (plan.keys.size == 1) code else code[index].toString()
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value) }
            if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
                val typed = BankKeyboardInput.type(packageName, checkNotNull(handle).displayId, node, value)
                if (typed == KeyboardResult.REQUESTED) return mapOf("entered" to false, "submitted" to false, "typingRequested" to true)
                check(typed == KeyboardResult.VERIFIED) { "The bank rejected verified OTP typing" }
            }
        }
        var submitted = false
        val fresh = try { snapshot() } catch (_: IllegalStateException) { null }
        if (fresh != null) {
            val after = OtpScreenPolicy.plan(fresh.text, fresh.fields, fresh.buttons)
            if (after != null && after.keys == plan.keys && after.payment == plan.payment && after.submitKey != null)
                submitted = fresh.nodes[after.submitKey]?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        return mapOf("entered" to true, "submitted" to submitted)
    }
    fun returnToDisplay() {
        val id = checkNotNull(activeDisplayId) { "Start the bank test first" }
        check(BankTargetStore(context).selected() == packageName) { "Selected app changed" }
        val result = checkNotNull(backend).launchOnDisplay(packageName, id)
        check(result is LaunchResult.Success) { (result as? LaunchResult.Failure)?.reason ?: "Bank could not return to the test display" }
    }
    fun stop() {
        invalidate()
        CredentialRedaction.clearOtp(packageName)
        val manager = backend
        backend = null; handle = null; displayId = null
        manager?.close()
    }
}
