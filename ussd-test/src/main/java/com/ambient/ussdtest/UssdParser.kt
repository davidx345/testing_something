package com.ambient.ussdtest

/**
 * The bank table. Code is editable in the UI; the default is what ships.
 *
 * Kuda is listed with no USSD transfer code on purpose: it does not offer USSD
 * banking, and pretending otherwise would waste a tester's time.
 */
data class Bank(val name: String, val code: String, val note: String? = null)

object Banks {
    val ALL: List<Bank> = listOf(
        Bank("UBA", "*919#"),
        Bank("Zenith", "*966#"),
        Bank("Access", "*901#"),
        Bank("GTBank", "*737#"),
        Bank("FirstBank", "*894#"),
        Bank("OPay", "*955#"),
        Bank("Moniepoint", "*5573#"),
        Bank("PalmPay", "*861#"),
        Bank("Kuda", "", "No USSD transfer — Kuda is app-only"),
    )

    fun byName(name: String): Bank? = ALL.firstOrNull { it.name.equals(name, true) }
}

/** What the automation decided to do with a screen of USSD text. */
sealed interface UssdDecision {
    /** Nothing to do; keep waiting for a dialog. */
    data object Wait : UssdDecision

    /** Click the fee/session confirmation button. */
    data class Accept(val button: String) : UssdDecision

    /** Type [text] into the reply box and submit, because the menu asked for it. */
    data class Reply(val text: String) : UssdDecision

    /** STOP. A credential or an irreversible action is being requested. */
    data class Handoff(val reason: String) : UssdDecision
}

/**
 * Decides what to do from the raw text of a USSD dialog.
 *
 * This is pure and heavily tested because the failure mode is dangerous: sending
 * "1" to a PIN prompt or auto-accepting a transaction would be worse than doing
 * nothing at all. When in doubt this returns [UssdDecision.Handoff].
 */
object UssdParser {

    /** Words that mean "a human must take over". Checked FIRST, always. */
    private val STOP_WORDS = listOf(
        "pin", "otp", "one time password", "one-time password", "password",
        "authorise", "authorize", "authorization", "authorisation",
        "sign up", "signup", "register", "confirm transaction", "confirm the transaction",
        "enter amount", "amount", "debit card", "card number", "cvv", "expiry",
        "date of birth", "bvn", "security question",
    )

    /** Phrases that are a session/fee confirmation we may safely accept. */
    private val ACCEPT_WORDS = listOf(
        "6.98", "₦6.98", "n6.98", "ngn 6.98",
        "session charge", "service charge", "transaction fee", "network charge",
        "charge of", "will be charged", "deducted",
    )

    /** Button labels that answer a confirmation dialog. */
    private val ACCEPT_BUTTONS = listOf("accept", "continue", "ok", "yes", "proceed", "agree")

    /** Button labels that submit a typed reply. */
    private val SEND_BUTTONS = listOf("send", "reply", "submit", "ok", "continue")

    /**
     * True when the text asks the user to pick option 1.
     *
     * Matches "1. Sign Up", "1.Sign Up", "Select 1 to get started",
     * "Reply 1", "1 Sign Up" — but never a bare "1" on its own, and never when a
     * stop word is present (the caller checks that first).
     */
    fun asksForOptionOne(text: String): Boolean {
        val t = text.lowercase()
        val numbered = Regex("""(^|\s)1\s*[.)\-]\s*\p{L}""").containsMatchIn(t)
        val selectOne = Regex("""\b(select|reply|press|choose|enter)\s+1\b""").containsMatchIn(t)
        return numbered || selectOne
    }

    fun containsStopWord(text: String): Boolean {
        val t = text.lowercase()
        return STOP_WORDS.any { t.contains(it) }
    }

    private fun mentionsFee(text: String): Boolean {
        val t = text.lowercase()
        return ACCEPT_WORDS.any { t.contains(it) }
    }

    /**
     * The single entry point. Order matters and is the whole safety story:
     *   1. any credential / irreversible word  -> Handoff (never click)
     *   2. fee or session confirmation         -> Accept
     *   3. a menu that explicitly asks for 1   -> Reply("1")
     *   4. otherwise                           -> Wait
     */
    fun decide(text: String): UssdDecision {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return UssdDecision.Wait

        // 1. Safety first. "Confirm transaction" also contains "confirm", which
        //    could look like an accept button, so this must run before step 2.
        val stop = STOP_WORDS.firstOrNull { trimmed.lowercase().contains(it) }
        if (stop != null) {
            return UssdDecision.Handoff("Screen asks for \"$stop\" — a human must handle this.")
        }

        // 2. Fee / session confirmation.
        if (mentionsFee(trimmed)) {
            val button = ACCEPT_BUTTONS.firstOrNull { trimmed.lowercase().contains(it) }
            return UssdDecision.Accept(button ?: "OK")
        }

        // 3. A menu asking for option 1.
        if (asksForOptionOne(trimmed)) {
            return UssdDecision.Reply("1")
        }

        return UssdDecision.Wait
    }

    /** True when [text] is the UBA-style welcome menu. Used by tests and logging. */
    fun looksLikeWelcomeMenu(text: String): Boolean {
        val t = text.lowercase()
        return t.contains("welcome") && (t.contains("magic banking") || t.contains("banking"))
    }
}
