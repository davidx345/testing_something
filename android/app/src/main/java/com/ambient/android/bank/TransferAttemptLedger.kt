package com.ambient.android.bank

import android.content.Context
import java.security.MessageDigest

/** Persist before a potentially irreversible click. No credentials, OTPs or raw recipient details. */
class TransferAttemptLedger(context: Context) {
    companion object { private val LOCK = Any() }
    private val prefs = context.getSharedPreferences("ambient_transfer_attempts", Context.MODE_PRIVATE)
    private fun key(request: TransferRequest): String = MessageDigest.getInstance("SHA-256")
        .digest((request.packageName + "|" + request.account + "|" + request.amountMinor).toByteArray())
        .joinToString("") { "%02x".format(it) }
    fun available(request: TransferRequest) = synchronized(LOCK) {
        check(prefs.getString(key(request), null) != "PENDING") { "Previous transfer submission is uncertain. Check the bank history before retrying." }
    }
    fun reserve(request: TransferRequest) = synchronized(LOCK) {
        available(request)
        check(prefs.edit().putString(key(request), "PENDING").commit()) { "Could not record transfer attempt; bank submission stopped" }
    }
    private fun referenceHash(reference: String) = MessageDigest.getInstance("SHA-256").digest(reference.toByteArray()).joinToString("") { "%02x".format(it) }
    fun seen(request: TransferRequest, reference: String) = prefs.getString(key(request) + ".last", null) == referenceHash(reference)
    fun completed(request: TransferRequest, reference: String) = synchronized(LOCK) {
        check(prefs.edit().putString(key(request), "VERIFIED").putString(key(request) + ".last", referenceHash(reference)).commit()) { "Could not persist the bank result; check bank history" }
    }
}
