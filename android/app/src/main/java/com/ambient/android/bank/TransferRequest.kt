package com.ambient.android.bank

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

object TransferExecutionState {
    private val owner = AtomicReference<String?>(null)
    val active: Boolean get() = owner.get() != null
    fun begin(token: String) { check(owner.compareAndSet(null, token)) { "Another transfer is running" } }
    fun end(token: String) { owner.compareAndSet(token, null) }
}

data class TransferRequest(val id: String, val packageName: String, val signer: String,
    val bank: String, val account: String, val name: String, val amountMinor: Long) {
    init {
        require(account.matches(Regex("[0-9]{10,15}"))) { "Provide the recipient account or wallet number" }
        require(bank.any(Char::isLetter) && bank.length <= 80 && bank.none(Char::isISOControl) &&
            name.any(Char::isLetter) && name.length <= 120 && name.none(Char::isISOControl)) { "Provide the bank and recipient name" }
        require(amountMinor > 0) { "Provide the transfer amount" }
    }
    val amount: String get() = BigDecimal.valueOf(amountMinor, 2).toPlainString()
    fun review(): Map<String, Any> = mapOf("id" to id, "bank" to bank, "account" to account, "name" to name, "amount" to amount, "currency" to "NGN")
    override fun toString() = "TransferRequest(id=" + id + ", details=[LOCAL])"
    companion object {
        fun minor(value: String): Long {
            require(value.matches(Regex("-?(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]{1,2})?"))) { "Invalid amount format" }
            return BigDecimal(value.replace(",", "")).setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact()
        }
    }
}

/** An OS-authenticated, short-lived grant can start exactly one execution. It is never persisted. */
class TransferGrants(private val now: () -> Long) {
    private data class Grant(val request: TransferRequest, val expires: Long, val claimed: AtomicBoolean = AtomicBoolean())
    private val prepared = ConcurrentHashMap<String, TransferRequest>()
    private val grants = ConcurrentHashMap<String, Grant>()
    fun prepare(request: TransferRequest) { prepared.clear(); prepared[request.id] = request }
    fun request(id: String): TransferRequest = checkNotNull(prepared[id]) { "Transfer review expired; describe it again" }
    fun approve(id: String): String {
        val request = checkNotNull(prepared.remove(id)) { "Transfer review expired" }
        val token = UUID.randomUUID().toString()
        grants[token] = Grant(request, now() + 300_000)
        return token
    }
    fun claim(token: String): TransferRequest {
        val grant = checkNotNull(grants[token]) { "Authorize this transfer with Android first" }
        check(now() <= grant.expires && grant.claimed.compareAndSet(false, true)) { "Transfer authorization expired or was already used" }
        return grant.request
    }
    fun valid(token: String, request: TransferRequest): Boolean = grants[token]?.let {
        it.claimed.get() && now() <= it.expires && it.request == request
    } == true
    fun finish(token: String) { grants.remove(token) }
    fun clear() { prepared.clear(); grants.clear() }
}
