package com.ambient.android.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ambient.android.agent.PlannerConfig
import java.io.IOException
import java.net.URI
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AiSettingsStore(context: Context) {
    companion object { private val KEY_LOCK = Any() }
    private val prefs = context.getSharedPreferences("ambient_ai", Context.MODE_PRIVATE)
    fun load(): PlannerConfig {
        val encoded = prefs.getString("encrypted_key", null)
        val key = if (encoded == null) "" else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(encoded, Base64.NO_WRAP)), Charsets.UTF_8)
        }
        return PlannerConfig(prefs.getString("endpoint", "https://api.openai.com/v1")!!,
            prefs.getString("model", "gpt-4.1-mini")!!, key)
    }
    fun save(endpoint: String, model: String, apiKey: String) {
        val uri = URI(endpoint)
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null && uri.query == null && uri.fragment == null && endpoint.length <= 512) {
            "Enter an HTTPS endpoint without credentials or query parameters"
        }
        require(model.isNotBlank() && model.length <= 128 && apiKey.length <= 4096) { "Invalid model or API key" }
        val editor = prefs.edit().putString("endpoint", endpoint.trimEnd('/')).putString("model", model)
        if (apiKey.isEmpty()) editor.remove("encrypted_key").remove("iv") else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            editor.putString("encrypted_key", Base64.encodeToString(cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
                .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
        }
        if (!editor.commit()) throw IOException("Unable to save AI settings")
    }
    private fun secretKey(): SecretKey = synchronized(KEY_LOCK) {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey("ambient_ai_key", null) as? SecretKey)?.let { return@synchronized it }
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("ambient_ai_key", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }
}
