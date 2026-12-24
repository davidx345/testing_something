package com.ambient.android.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ambient.android.agent.PlannerConfig
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AiSettingsStore(context: Context) {
    companion object {
        private val KEY_LOCK = Any()

        /**
         * The only endpoint and model the app uses. The user supplies nothing but an API key.
         *
         * Kept here (not in the UI) so the plan loop and the settings screen can never
         * disagree, and so a stale value saved by an older build cannot survive.
         */
        const val ENDPOINT = "https://api.openai.com/v1"

        /**
         * Verified against the OpenAI model docs: `gpt-4o-mini` and `gpt-4.1-mini` are both
         * marked Deprecated, and `gpt-5-mini` is Shut down. `gpt-6.1-terra` is the current
         * latest model and supports Chat Completions + structured outputs, which is what
         * Planner.kt relies on.
         */
        const val MODEL = "gpt-6.1-terra"
    }

    private val prefs = context.getSharedPreferences("ambient_ai", Context.MODE_PRIVATE)
    fun load(): PlannerConfig {
        val encoded = prefs.getString("encrypted_key", null)
        val key = if (encoded == null) "" else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(prefs.getString("iv", ""), Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(encoded, Base64.NO_WRAP)), Charsets.UTF_8)
        }
        // Endpoint and model are always the constants: any value saved by an older build is ignored.
        return PlannerConfig(ENDPOINT, MODEL, key)
    }

    /** Saves only the key. The endpoint and model are fixed by the app. */
    fun saveKey(apiKey: String) {
        require(apiKey.length <= 4096) { "API key is too long" }
        val editor = prefs.edit()
        if (apiKey.isEmpty()) editor.remove("encrypted_key").remove("iv") else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            editor.putString("encrypted_key", Base64.encodeToString(cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
                .putString("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
        }
        // Drop legacy fields so an upgraded install cannot keep using an old endpoint/model.
        editor.remove("endpoint").remove("model")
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
