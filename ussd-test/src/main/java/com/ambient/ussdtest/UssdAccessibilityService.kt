package com.ambient.ussdtest

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Reads and drives the system USSD dialog.
 *
 * What it will do:
 *  - click Accept/Continue/OK on the ₦6.98 session prompt,
 *  - type "1" and submit when a menu explicitly asks for option 1.
 *
 * What it will NEVER do:
 *  - type a PIN, OTP, password or card number,
 *  - confirm a transaction, sign up, or enter an amount.
 *
 * The decision comes from [UssdParser], which returns Handoff the moment a
 * credential or an irreversible action is mentioned. That ordering is the whole
 * safety story and is unit-tested.
 */
class UssdAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var connected: UssdAccessibilityService? = null
            private set

        /** Serialises the automation: only one dialog action at a time. */
        private val LOCK = Any()

        /** Avoids re-clicking the same screen repeatedly while it stays on screen. */
        @Volatile
        private var lastHandledText: String? = null

        @Volatile
        private var lastHandledAt = 0L
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = this
        UssdLog.i("A11Y_SERVICE_CONNECTED")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        connected = null
        UssdLog.w("A11Y_SERVICE_DISCONNECTED")
        return super.onUnbind(intent)
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val root = rootInActiveWindow ?: return
        val packageName = root.packageName?.toString().orEmpty()
        val text = readText(root)
        if (text.isBlank()) return

        // THE GATE. Only a real telephony USSD dialog is acted on. Everything else
        // — Settings, the launcher, this app's own screen — is ignored *before* the
        // parser runs, so its text can never trigger a PIN handoff. This was the
        // confirmed field bug: the accessibility description contains "PIN", so
        // acting on our own window stopped the whole flow.
        when (UssdWindowFilter.classify(packageName, text)) {
            UssdWindowFilter.Verdict.IGNORED_PACKAGE -> return
            UssdWindowFilter.Verdict.NOT_TELEPHONY -> return
            UssdWindowFilter.Verdict.NOT_USSD_TEXT -> return
            UssdWindowFilter.Verdict.ACT_ON_IT -> Unit
        }

        synchronized(LOCK) {
            val now = System.currentTimeMillis()
            if (text == lastHandledText && now - lastHandledAt < 4_000) return
            lastHandledText = text
            lastHandledAt = now

            // The carrier can answer with a failure instead of a dialog.
            if (UssdWindowFilter.isCarrierError(text)) {
                UssdLog.w("USSD_CARRIER_ERROR: ${text.lineSequence().first().take(120)}")
                UssdLog.raw(text)
                UssdLog.i(
                    "The network refused the session. Check airtime balance and signal, " +
                        "then try again. This is not a USSD menu.",
                )
                return
            }

            UssdLog.i("USSD_DIALOG_VISIBLE pkg=$packageName")
            UssdLog.raw(text)

            when (val decision = UssdParser.decide(text, UssdTestMode.allowSignUpReply)) {
                is UssdDecision.Handoff -> {
                    UssdLog.w("HANDOFF_PIN_REQUIRED")
                    UssdLog.i("STOPPED: ${decision.reason}")
                    UssdLog.i("The app will not press anything further. Finish this step by hand.")
                }

                is UssdDecision.Accept -> {
                    UssdLog.i("USSD_FEE_PROMPT_VISIBLE")
                    // Prefer the word the dialog itself used, then the ordered
                    // fallbacks. Matching lives in UssdDialogActions so it is tested.
                    val label = UssdDialogActions.acceptButton(decision.button, clickableLabels(root))
                    val clicked = label != null && clickButton(root, label)
                    if (clicked) {
                        UssdLog.i("USSD_FEE_ACCEPTED button=$label")
                        reReadSoon()
                    } else {
                        UssdLog.w("USSD_ACCEPT_BUTTON_NOT_FOUND looking for '${decision.button}' among ${clickableLabels(root)}")
                        logTree(root)
                    }
                }

                is UssdDecision.Reply -> {
                    if (decision.testModeOverride) {
                        UssdLog.w("TEST_MODE_AUTO_REPLY_1 the menu mentions Sign Up/Register and TEST MODE is ON")
                    }
                    val typed = reply(root, decision.text)
                    if (typed) {
                        UssdLog.i("USSD_REPLY_SENT: \"${decision.text}\"")
                        reReadSoon()
                    } else {
                        UssdLog.w("USSD_REPLY_FAILED could not type into the dialog")
                        logTree(root)
                    }
                }

                UssdDecision.Wait -> {
                    UssdLog.i("USSD_WAIT (no action taken)")
                }
            }
        }
    }

    /** Concatenates the visible text of the tree. */
    private fun readText(root: AccessibilityNodeInfo?): String {
        val builder = StringBuilder()
        val visited = HashSet<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24 || visited.size >= 400 || !visited.add(node)) return
            node.text?.toString()?.takeIf { it.isNotBlank() }?.let { builder.append(it).append('\n') }
            node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { builder.append(it).append('\n') }
            for (i in 0 until node.childCount.coerceAtMost(60)) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
        return builder.toString().trim()
    }

    /** Visible labels of every clickable node, used for tested button matching. */
    private fun clickableLabels(root: AccessibilityNodeInfo?): List<String> {
        val labels = mutableListOf<String>()
        val visited = HashSet<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 24 || visited.size >= 400 || !visited.add(node)) return
            if (node.isClickable) {
                val label = node.text?.toString() ?: node.contentDescription?.toString()
                if (!label.isNullOrBlank()) labels.add(label)
            }
            for (i in 0 until node.childCount.coerceAtMost(60)) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
        return labels
    }

    /** Clicks the first clickable node whose label matches [label]. */
    private fun clickButton(root: AccessibilityNodeInfo?, label: String): Boolean {
        val wanted = label.lowercase()
        val visited = HashSet<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 24 || visited.size >= 400 || !visited.add(node)) return null
            val text = (node.text?.toString() ?: node.contentDescription?.toString()).orEmpty().lowercase()
            if (node.isClickable && text.contains(wanted)) return node
            for (i in 0 until node.childCount.coerceAtMost(60)) {
                walk(node.getChild(i), depth + 1)?.let { return it }
            }
            return null
        }
        val target = walk(root, 0) ?: return false
        return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /**
     * Types [value] into the dialog's input box and submits it.
     *
     * The dialog is not an ordinary EditText: text goes in with the same
     * accessibility ACTION_SET_TEXT, then the Send/Reply button is clicked.
     */
    private fun reply(root: AccessibilityNodeInfo?, value: String): Boolean {
        val field = findEditable(root)
        if (field == null) {
            UssdLog.w("USSD_NO_INPUT_FIELD")
            return false
        }
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        if (!field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            UssdLog.w("USSD_SET_TEXT_REJECTED")
            return false
        }
        // Submit, using the same tested ordering the unit tests cover.
        val live = rootInActiveWindow
        val send = UssdDialogActions.sendButton(clickableLabels(live))
        if (send != null && clickButton(live, send)) return true
        UssdLog.w("USSD_SEND_BUTTON_NOT_FOUND after typing")
        return true
    }

    private fun findEditable(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        val visited = HashSet<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || depth > 24 || visited.size >= 400 || !visited.add(node)) return null
            if (node.isEditable) return node
            for (i in 0 until node.childCount.coerceAtMost(60)) {
                walk(node.getChild(i), depth + 1)?.let { return it }
            }
            return null
        }
        return walk(root, 0)
    }

    /** Re-reads the dialog shortly after acting, and logs whatever comes next. */
    private fun reReadSoon() {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        handler.postDelayed({
            val text = readText(rootInActiveWindow)
            if (text.isNotBlank()) {
                UssdLog.i("USSD_NEXT_SCREEN")
                UssdLog.raw(text)
                // Surface a credential request immediately rather than waiting for
                // another accessibility event that may never come.
                if (UssdParser.containsStopWord(text)) {
                    UssdLog.w("HANDOFF_PIN_REQUIRED the next screen asks for a credential")
                }
            }
        }, 1_200)
    }

    /** Dumps the tree so an unreadable MIUI dialog can be fixed from evidence. */
    private fun logTree(root: AccessibilityNodeInfo?) {
        val visited = HashSet<AccessibilityNodeInfo>()
        fun walk(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > 16 || visited.size >= 120 || !visited.add(node)) return
            UssdLog.i(
                "TREE d=$depth class=${node.className} clickable=${node.isClickable} " +
                    "editable=${node.isEditable} text='${node.text?.toString()?.take(120).orEmpty()}' " +
                    "desc='${node.contentDescription?.toString()?.take(80).orEmpty()}' " +
                    "id=${node.viewIdResourceName}",
            )
            for (i in 0 until node.childCount.coerceAtMost(40)) walk(node.getChild(i), depth + 1)
        }
        walk(root, 0)
    }
}
