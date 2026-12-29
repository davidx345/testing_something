package com.ambient.android.handoff

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.os.Bundle
import android.window.OnBackInvokedDispatcher
import com.ambient.android.service.AmbientService
import com.ambient.android.ui.ScreenUi

class UserConfirmActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = ScreenUi.column(this)
        val token = intent.getStringExtra(AmbientService.EXTRA_TOKEN)
        ScreenUi.text(root, intent.getStringExtra(AmbientService.EXTRA_REASON)?.take(512) ?: "Complete this step yourself.")
        ScreenUi.text(root, "Saved login can be used with your consent. OTPs require your approval and are never saved. Review protected payment requests yourself; Continue only asks the agent to observe again.")
        val pkg = intent.getStringExtra(AmbientService.EXTRA_PACKAGE).orEmpty()
        ScreenUi.button(root, "Open bank app") {
            packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it, ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle()) }
        }
        fun respond(action: String) {
            if (AmbientService.isRunning && token != null) startService(Intent(this, AmbientService::class.java).setAction(action).putExtra(AmbientService.EXTRA_TOKEN, token))
            if (action == AmbientService.ACTION_RESUME) packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it, ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle()) }
            finish()
        }
        ScreenUi.button(root, "Continue") { respond(AmbientService.ACTION_RESUME) }
        ScreenUi.button(root, "Cancel") { respond(AmbientService.ACTION_CANCEL) }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) { respond(AmbientService.ACTION_CANCEL) }
    }
    override fun onStop() { super.onStop(); finish() }
}
