package com.ambient.android.settings

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import com.ambient.android.ui.ScreenUi
import com.ambient.android.R
import java.util.concurrent.Executors

class AiSettingsActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val root = ScreenUi.column(this)
        ScreenUi.text(root, "A configured key sends your task and normalized bank screen to this HTTPS endpoint. An empty key selects the deterministic PLANNER=STUB. Keys are encrypted with Android Keystore.")
        val endpoint = ScreenUi.input(root, "OpenAI-compatible base URL")
        val model = ScreenUi.input(root, "Model")
        val key = ScreenUi.input(root, "API key (empty = stub)", true)
        val status = ScreenUi.text(root, "")
        worker.execute {
            try {
                val config = AiSettingsStore(this).load()
                runOnUiThread { if (!isDestroyed) { endpoint.setText(config.endpoint); model.setText(config.model); key.setText(config.apiKey) } }
            } catch (exception: Exception) { runOnUiThread { status.text = getString(R.string.ai_unlock_error, exception.javaClass.simpleName) } }
        }
        ScreenUi.button(root, "Save") {
            val url = endpoint.text.toString().trim(); val name = model.text.toString().trim(); val secret = key.text.toString()
            worker.execute {
                try { AiSettingsStore(this).save(url, name, secret); runOnUiThread { finish() } }
                catch (exception: Exception) { runOnUiThread { status.text = getString(R.string.ai_save_error, exception.javaClass.simpleName) } }
            }
        }
    }
    override fun onDestroy() { worker.shutdownNow(); super.onDestroy() }
}
