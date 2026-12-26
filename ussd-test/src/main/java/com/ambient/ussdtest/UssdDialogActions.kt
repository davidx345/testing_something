package com.ambient.ussdtest

/**
 * The click/typing decisions, extracted from the AccessibilityService so they can
 * be unit-tested on the JVM.
 *
 * This matters because button labels differ between AOSP dialogs, MIUI dialogs
 * and carrier variants. Keeping the matching here means a wrong label is caught
 * by a test instead of silently doing nothing on a real phone.
 */
object UssdDialogActions {

    /** Candidate labels for "accept the charge", most specific first. */
    val ACCEPT_LABELS = listOf(
        "accept", "continue", "proceed", "agree", "yes", "ok",
    )

    /** Candidate labels for "submit what I typed". Order matters. */
    val SEND_LABELS = listOf(
        "send", "reply", "submit", "ok", "continue", "done",
    )

    /** Candidate labels for opening the reply box when the dialog offers one. */
    val REPLY_LABELS = listOf(
        "reply", "respond", "answer",
    )

    /**
     * Picks the button to click for an accept decision.
     *
     * Prefers the decision's own suggestion (the word found in the dialog text),
     * then falls back to the ordered candidates.
     */
    fun acceptButton(suggested: String, availableLabels: List<String>): String? {
        val candidates = buildList {
            add(suggested)
            addAll(ACCEPT_LABELS)
        }
        return firstMatch(candidates, availableLabels)
    }

    /** Picks the button that submits a typed reply. */
    fun sendButton(availableLabels: List<String>): String? =
        firstMatch(SEND_LABELS, availableLabels)

    /** Picks the button that opens the reply box, if the dialog has one. */
    fun replyButton(availableLabels: List<String>): String? =
        firstMatch(REPLY_LABELS, availableLabels)

    private fun firstMatch(candidates: List<String>, available: List<String>): String? {
        for (candidate in candidates) {
            val wanted = candidate.lowercase().trim()
            available.firstOrNull { it.lowercase().trim() == wanted }?.let { return it }
        }
        // Fall back to a contains match: MIUI sometimes labels a button
        // "Send reply" or "Reply now".
        for (candidate in candidates) {
            val wanted = candidate.lowercase().trim()
            available.firstOrNull { it.lowercase().contains(wanted) }?.let { return it }
        }
        return null
    }

    /**
     * True when the dialog has its own text box, so "1" can be typed into it.
     *
     * Some dialogs instead expect the keypad, in which case the caller must not
     * pretend it typed anything.
     */
    fun canTypeInto(hasEditableNode: Boolean): Boolean = hasEditableNode
}
