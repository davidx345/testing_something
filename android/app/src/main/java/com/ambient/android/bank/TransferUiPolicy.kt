package com.ambient.android.bank

data class TransferField(val key: String, val viewId: String, val label: String, val value: String,
    val inputType: Int, val password: Boolean) {
    override fun toString() = "TransferField(key=" + key + ", value=[LOCAL])"
}
object TransferUiPolicy {
    private fun normal(text: String) = text.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
    private val accountField = Regex("\\b(account|wallet|mobile|phone|beneficiary|recipient)\\b", RegexOption.IGNORE_CASE)
    private val amountField = Regex("\\bamount\\b", RegexOption.IGNORE_CASE)
    fun input(request: TransferRequest, field: TransferField, screen: String): String? {
        if (field.password || Regex("\\b(pin|password|otp|code)\\b", RegexOption.IGNORE_CASE).containsMatchIn(field.label)) return null
        if (amountField.containsMatchIn(field.label) && !Regex("\\b(fee|total|limit|balance)\\b", RegexOption.IGNORE_CASE).containsMatchIn(field.label)) return request.amount
        if (accountField.containsMatchIn(field.label) && !field.label.contains("name", true)) return request.account
        if (field.label.contains("search", true) && Regex("select bank|choose bank|bank list|all banks", RegexOption.IGNORE_CASE).containsMatchIn(screen)) return request.bank
        if (Regex("\\b(remark|reference|description)\\b", RegexOption.IGNORE_CASE).containsMatchIn(field.label)) return "Ambient transfer"
        return null
    }
    fun sameValue(expected: String, actual: String): Boolean {
        if (expected.matches(Regex("[0-9]{10,15}"))) return actual.filter(Char::isDigit) == expected
        if (expected.matches(Regex("[0-9]+\\.[0-9]{2}"))) {
            return try { TransferRequest.minor(actual.replace(Regex("[^0-9.,-]"), "")) == TransferRequest.minor(expected) } catch (_: IllegalArgumentException) { false } catch (_: ArithmeticException) { false }
        }
        return actual.trim().equals(expected, true)
    }
    fun nameMatches(request: TransferRequest, names: List<String>): Boolean =
        names.isNotEmpty() && names.map(::normal).distinct().singleOrNull() == normal(request.name)
    fun bankMatches(request: TransferRequest, text: String): Boolean =
        (" " + normal(text) + " ").contains(" " + normal(request.bank) + " ")
    fun accountMatches(request: TransferRequest, text: String): Boolean {
        val pattern = request.account.map { Regex.escape(it.toString()) }.joinToString("[\\s-]*")
        return Regex("(?<![0-9])" + pattern + "(?![0-9])").containsMatchIn(text)
    }
    fun maskedAccountMatches(request: TransferRequest, text: String): Boolean =
        Regex("(?:[*•xX]{2,}|\\.{3})\\s*" + Regex.escape(request.account.takeLast(4)) + "(?![0-9])").containsMatchIn(text)
    fun amountMatches(request: TransferRequest, text: String): Boolean =
        Regex("(?:^|\\n)(?:transfer amount|transaction amount|send amount|amount)\\s*[:\\n ]+\\s*(?:₦|NGN|Naira)?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)", RegexOption.IGNORE_CASE).findAll(text).any {
            try { TransferRequest.minor(it.groupValues[1]) == request.amountMinor } catch (_: ArithmeticException) { false } catch (_: IllegalArgumentException) { false }
        }
    fun reviewReady(request: TransferRequest, text: String, names: List<String>, fields: List<TransferField>,
        enteredAccount: Boolean, enteredAmount: Boolean): Boolean {
        if (!enteredAccount || !enteredAmount || !nameMatches(request, names) || !bankMatches(request, text)) return false
        val account = accountMatches(request, text) || maskedAccountMatches(request, text) || fields.any { input(request, it, text) == request.account && sameValue(request.account, it.value) }
        val amount = amountMatches(request, text) || fields.any { input(request, it, text) == request.amount && sameValue(request.amount, it.value) }
        val review = Regex("\\b(review|confirm transfer|transfer details|transaction details)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) ||
            fields.any { input(request, it, text) == request.amount && sameValue(request.amount, it.value) }
        return account && amount && review
    }
    fun isCommit(text: String) = text.trim().matches(Regex("send|send money|pay|confirm|confirm transfer|transfer|transfer now|submit|proceed", RegexOption.IGNORE_CASE))
    fun homeNavigation(target: String, text: String, fields: List<TransferField>): Boolean =
        target.trim().matches(Regex("send money|transfer|bank transfer|transfer to bank|transfer money|make a transfer", RegexOption.IGNORE_CASE)) &&
            fields.isEmpty() && Regex("available balance|account balance|wallet balance|my balance|\\bhome\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
            !Regex("review|confirm transfer|transfer details|transaction details|recipient|beneficiary|\\bamount\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)
    fun isTransactionPin(text: String) = !Regex("\\b(otp|verification code|sms code)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
        Regex("(transaction|payment|transfer)\\s*(pin|password)|enter (?:your )?pin", RegexOption.IGNORE_CASE).containsMatchIn(text)
    fun receiptMatches(request: TransferRequest, text: String, names: List<String>): Boolean =
        Regex("transfer successful|transaction successful|payment successful", RegexOption.IGNORE_CASE).containsMatchIn(text) &&
            nameMatches(request, names) && (accountMatches(request, text) || maskedAccountMatches(request, text)) && amountMatches(request, text)
    fun receiptReference(text: String): String? {
        val lines = text.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        for ((index, line) in lines.withIndex()) {
            if (line.matches(Regex("transaction id|transaction reference|reference|reference id|session id", RegexOption.IGNORE_CASE))) {
                return lines.getOrNull(index + 1)?.takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{5,119}")) }
            }
        }
        return null
    }
    fun recipientNames(text: String): List<String> {
        val lines = text.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
        return lines.mapIndexedNotNull { index, line ->
            if (line.matches(Regex("recipient name|beneficiary name|account name|account holder", RegexOption.IGNORE_CASE)))
                lines.getOrNull(index + 1) else null
        }
    }
}
