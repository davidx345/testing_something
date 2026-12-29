package com.ambient.android.bank

object BankKeypadPolicy {
    fun digits(buttons: Map<String, String>): Map<Char, String>? {
        val values = buttons.entries.filter { it.value.trim().matches(Regex("[0-9]")) }
        if (values.size != 10 || values.map { it.value.trim() }.distinct().size != 10) return null
        return values.associate { it.value.trim().single() to it.key }
    }
    fun login(text: String, password: String, buttons: Map<String, String>, hasFields: Boolean): Boolean =
        !hasFields && password.matches(Regex("[0-9]{4,8}")) && digits(buttons) != null &&
            Regex("log[ -]?in|sign[ -]?in|login password", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
            !Regex("transaction|payment|transfer|otp|verification code", RegexOption.IGNORE_CASE).containsMatchIn(text)
}
