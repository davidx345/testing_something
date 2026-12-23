package com.ambient.android.onboarding

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.ambient.android.R
import com.ambient.android.ui.ScreenUi

class ConsentActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = ScreenUi.column(this)
        ScreenUi.text(root, getString(R.string.pairing_disclosure))
        ScreenUi.text(root, "Back cancels without starting pairing. A bundled Android adb binary is absent; this build guides computer-based pairing.")
        ScreenUi.button(root, "I consent") {
            Log.i("AmbientPair", "PAIRING_CONSENT_GRANTED")
            startActivity(Intent(this, PairingActivity::class.java).putExtra(PairingActivity.EXTRA_CONSENT, true))
            finish()
        }
    }
}
