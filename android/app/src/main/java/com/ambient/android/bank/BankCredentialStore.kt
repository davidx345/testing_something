package com.ambient.android.bank

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ambient.android.contracts.CredentialRedaction
import org.json.JSONObject
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class BankLogin(val login: String, val password: String, val smsConsent: Boolean = false, val transactionPin: String = "") {
    override fun toString(): String = "BankLogin([REDACTED])"
}

/** AES-256-GCM ciphertext only; the signing identity binds a profile to the selected app. */
class BankCredentialStore(private val context: Context) {
    companion object { private val LOCK = Any(); private const val ALIAS = "ambient_bank_credentials" }
    private val prefs = context.getSharedPreferences(ALIAS, Context.MODE_PRIVATE)

    fun save(packageName: String, login: String, password: String, consent: Boolean, smsConsent: Boolean = false, transactionPin: String = "") = synchronized(LOCK) {
        require(consent) { "Consent to local login storage is required" }
        require(login.isNotBlank() && login.length <= 128 && login.none { it.isISOControl() }) { "Enter a valid phone number, email or login ID" }
        require(password.isNotEmpty() && password.length <= 256 && password.none { it.isISOControl() }) { "Enter a valid login password or PIN" }
        require(transactionPin.isEmpty() || transactionPin.matches(Regex("[0-9]{4,8}"))) { "Enter a 4–8 digit transaction PIN" }
        val signer = InstalledBankApps(context).signer(packageName)
        val record = JSONObject().put("package", packageName).put("signer", signer)
            .put("login", login).put("password", password).put("transactionPin", transactionPin).put("consent", true).put("smsConsent", smsConsent).toString()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        val encrypted = JSONObject().put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("cipher", Base64.encodeToString(cipher.doFinal(record.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
        if (!prefs.edit().putString(packageName, encrypted.toString()).commit()) throw IOException("Could not save encrypted login")
        CredentialRedaction.remember(packageName, login, password, transactionPin)
    }

    fun read(packageName: String): BankLogin? = synchronized(LOCK) {
        val encoded = prefs.getString(packageName, null) ?: return@synchronized null
        val envelope = JSONObject(encoded)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(envelope.getString("iv"), Base64.NO_WRAP)))
        }
        val record = JSONObject(String(cipher.doFinal(Base64.decode(envelope.getString("cipher"), Base64.NO_WRAP)), Charsets.UTF_8))
        check(record.getBoolean("consent") && record.getString("package") == packageName &&
            record.getString("signer") == InstalledBankApps(context).signer(packageName)) {
            "Saved login does not match the installed app; delete it and save a new profile"
        }
        val login = BankLogin(record.getString("login"), record.getString("password"), record.optBoolean("smsConsent", false), record.optString("transactionPin", ""))
        CredentialRedaction.remember(packageName, login.login, login.password, login.transactionPin)
        login
    }

    fun metadata(packageName: String): Map<String, Any?> {
        val profile = read(packageName)
        return mapOf("saved" to (profile != null), "loginHint" to profile?.login?.takeLast(4)?.let { "••••$it" }, "smsConsent" to (profile?.smsConsent == true), "hasTransactionPin" to (profile?.transactionPin?.isNotEmpty() == true))
    }

    fun delete(packageName: String) = synchronized(LOCK) {
        if (!prefs.edit().remove(packageName).commit()) throw IOException("Could not delete saved login")
        CredentialRedaction.clear(packageName)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(prefs.all.isEmpty()) { "Saved login encryption key is unavailable; delete the profile before saving again" }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
}
