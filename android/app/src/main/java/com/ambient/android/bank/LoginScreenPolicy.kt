package com.ambient.android.bank

data class LoginField(val key: String, val label: String, val inputType: Int, val password: Boolean)
data class LoginPlan(val loginKey: String?, val passwordKey: String?, val submitKey: String?)

/** Applies to normal login screens, independently of bank-specific resource IDs. */
object LoginScreenPolicy {
    private val blocked = Regex("\\b(enter (?:your )?otp|otp (?:required|sent)|one[- ]time|verification code|verify code|security code|authentication code|authenticator|sms code|code (?:we )?sent|transaction|transfer|beneficiary|recipient|payment|amount|authorize|authorise)\\b", RegexOption.IGNORE_CASE)
    private val loginScreen = Regex("\\b(log[ -]?in|sign[ -]?in)\\b", RegexOption.IGNORE_CASE)
    private val loginField = Regex("\\b(phone|mobile|email|user(?:name)?|login id|customer id)\\b", RegexOption.IGNORE_CASE)
    private val otpField = Regex("\\b(otp|one[- ]time|verification|verify|code|transaction|payment)\\b", RegexOption.IGNORE_CASE)

    fun plan(text: String, fields: List<LoginField>, buttons: Map<String, String>): LoginPlan? {
        if (blocked.containsMatchIn(text) || !loginScreen.containsMatchIn(text)) return null
        val heading = text.lineSequence().take(3).joinToString(" ")
        if (Regex("\\b(sign[ -]?up|register|create account)\\b", RegexOption.IGNORE_CASE).containsMatchIn(heading)) return null
        if (fields.any { otpField.containsMatchIn(it.label) }) return null
        val passwords = fields.filter { it.password }
        val logins = fields.filter {
            val kind = it.inputType and 15
            val variation = it.inputType and 4080
            !it.password && (kind == 3 || (kind == 1 && variation in setOf(32, 160)) || loginField.containsMatchIn(it.label))
        }
        if (passwords.size > 1 || logins.size > 1 || (passwords.isEmpty() && logins.isEmpty())) return null
        // An unidentified input can be an OTP, a payment PIN, or a custom keyboard: pause.
        if (fields.size != passwords.size + logins.size) return null
        val submit = buttons.entries.filter { it.value.trim().matches(Regex("(?:log[ -]?in|sign[ -]?in)", RegexOption.IGNORE_CASE)) }
        val phoneStep = if (passwords.isEmpty() && logins.size == 1 && loginScreen.containsMatchIn(heading))
            buttons.entries.singleOrNull { it.value.trim().matches(Regex("continue|next", RegexOption.IGNORE_CASE)) }?.key else null
        return LoginPlan(logins.singleOrNull()?.key, passwords.singleOrNull()?.key, submit.singleOrNull()?.key ?: phoneStep)
    }
}
