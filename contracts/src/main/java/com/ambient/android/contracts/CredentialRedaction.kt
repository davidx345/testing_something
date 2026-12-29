package com.ambient.android.contracts

import java.util.concurrent.ConcurrentHashMap

/** Native-only session values. Never expose these to the planner or diagnostic logs. */
object CredentialRedaction {
    private val values = ConcurrentHashMap<String, List<String>>()
    private val otpValues = ConcurrentHashMap<String, String>()
    fun remember(packageName: String, login: String, password: String, transactionPin: String = "") {
        values[packageName] = listOf(login, password, transactionPin).filter(String::isNotBlank)
    }
    fun redact(packageName: String, text: String): String {
        var result = text
        for (secret in (values[packageName].orEmpty() + listOfNotNull(otpValues[packageName])).sortedByDescending(String::length)) {
            result = result.replace(secret, "[REDACTED]", ignoreCase = true)
            val digits = secret.filter(Char::isDigit)
            if (digits.length >= 7 && secret.all { it.isDigit() || it in "+ -()" }) {
                val pattern = digits.map { Regex.escape(it.toString()) }.joinToString("[\\s()+-]*")
                result = result.replace(Regex(pattern), "[REDACTED]")
                if (digits.length > 10) {
                    val national = digits.takeLast(10).map { Regex.escape(it.toString()) }.joinToString("[\\s()+-]*")
                    result = result.replace(Regex(national), "[REDACTED]")
                }
            }
        }
        return result.replace(Regex("((?:otp|verification code|one[- ]time password|sms code)\\s*(?:is|:|=)?\\s*)([0-9]{4,8})(?![0-9])", RegexOption.IGNORE_CASE)) {
            "${it.groupValues[1]}[REDACTED]"
        }
    }
    fun clear(packageName: String) { values.remove(packageName); otpValues.remove(packageName) }
    fun rememberOtp(packageName: String, code: String) {
        otpValues[packageName] = code
    }
    fun clearOtp(packageName: String) { otpValues.remove(packageName) }
    fun redactAll(text: String): String = (values.keys + otpValues.keys).fold(text) { result, packageName -> redact(packageName, result) }
}
