package com.ambient.android.bank
import java.security.MessageDigest

data class OtpPlan(val keys: List<String>, val submitKey: String?, val payment: Boolean)

object OtpChallengeBinding {
    fun token(packageName: String, displayId: Int, generation: Int, plan: OtpPlan, text: String): String {
        val context = text.replace(Regex("(?i)(?:resend|expires?|retry|wait)[^\\n]{0,50}(?:[0-9]+\\s*(?:seconds?|minutes?|s)|[0-9]{1,2}:[0-9]{2})"), "[COUNTDOWN]")
        return MessageDigest.getInstance("SHA-256").digest("$packageName|$displayId|$generation|${plan.keys}|${plan.payment}|$context".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}

object OtpScreenPolicy {
    private val prompt = Regex("\\b(otp|one[- ]time password|verification code|sms code|code (?:we )?sent|security code sent)\\b", RegexOption.IGNORE_CASE)
    private val field = Regex("\\b(otp|verification|code)\\b", RegexOption.IGNORE_CASE)
    private val payment = Regex("\\b(payment|transaction|transfer|pay|authorize|authorise)\\b", RegexOption.IGNORE_CASE)
    fun plan(text: String, fields: List<LoginField>, buttons: Map<String, String>): OtpPlan? {
        if (!prompt.containsMatchIn(text) || fields.isEmpty() || fields.size > 8) return null
        if (fields.any { !it.password && it.inputType and 15 != 2 && !field.containsMatchIn(it.label) }) return null
        val submit = if (payment.containsMatchIn(text)) null else buttons.entries.singleOrNull {
            it.value.trim().matches(Regex("verify|verify otp|verify code", RegexOption.IGNORE_CASE))
        }?.key
        return OtpPlan(fields.map(LoginField::key), submit, payment.containsMatchIn(text))
    }
}

object SmsOtpParser {
    fun parse(message: String): String? {
        if (message.length > 4096) return null
        val labelled = Regex("(?:otp|one[- ]time password|verification code|code)\\D{0,35}([0-9]{4,8})(?![0-9])", RegexOption.IGNORE_CASE)
            .findAll(message).map { it.groupValues[1] }.distinct().toList()
        if (labelled.size == 1) return labelled.single()
        if (labelled.size > 1) return null
        if (message.trim().matches(Regex("[0-9]{4,8}"))) return message.trim()
        if (!Regex("\\b(otp|one[- ]time|verification|code)\\b", RegexOption.IGNORE_CASE).containsMatchIn(message)) return null
        return Regex("(?<![0-9])[0-9]{4,8}(?![0-9])").findAll(message).map { it.value }.distinct().toList().singleOrNull()
    }
}
