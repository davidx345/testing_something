package com.ambient.ussdtest

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.TelephonyManager
import android.telephony.TelephonyManager.UssdResponseCallback
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * The whole test UI on one screen: pick a bank, optionally edit the code, send,
 * and watch the log.
 *
 * USSD facts this screen is honest about:
 *  - `sendUssdRequest` needs CALL_PHONE, and on many ROMs it only works while
 *    this app is in the foreground.
 *  - Android ALWAYS shows the system USSD dialog. It cannot be suppressed. The
 *    AccessibilityService automates the tapping; the dialog itself is visible.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var logView: TextView
    private lateinit var codeField: EditText
    private lateinit var statusView: TextView
    private lateinit var testModeSwitch: android.widget.Switch
    private val handler = Handler(Looper.getMainLooper())
    private var subscription: AutoCloseable? = null

    private val requestCall = 1001
    private val requestNotifications = 1002

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildUi())
        subscription = UssdLog.subscribe { line -> handler.post { appendLine(line) } }
        UssdLog.snapshot().forEach { appendLine(it) }
        UssdLog.i("DEVICE brand=${Build.MANUFACTURER} model=${Build.MODEL} android=${Build.VERSION.RELEASE}")
        askPermissions()
        startForegroundService()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onDestroy() {
        subscription?.close()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- UI

    private fun buildUi(): ScrollView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }

        root.addView(TextView(this).apply {
            text = "Ambient USSD test"
            textSize = 22f
        })

        root.addView(TextView(this).apply {
            text = "USSD sessions cost N6.98 from airtime — ensure airtime balance and network are available."
            textSize = 12f
            setPadding(0, 12, 0, 12)
        })

        statusView = TextView(this).apply { textSize = 13f }
        root.addView(statusView)

        root.addView(TextView(this).apply {
            text = "Bank"
            textSize = 13f
            setPadding(0, 20, 0, 4)
        })

        val bankSpinner = Spinner(this)
        bankSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            Banks.ALL.map { if (it.code.isEmpty()) it.name else "${it.name}  ${it.code}" },
        )
        root.addView(bankSpinner)

        root.addView(TextView(this).apply {
            text = "USSD code (editable)"
            textSize = 13f
            setPadding(0, 20, 0, 4)
        })
        codeField = EditText(this).apply { setText(Banks.ALL.first().code) }
        root.addView(codeField)

        bankSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                val bank = Banks.ALL[position]
                if (bank.code.isNotEmpty()) codeField.setText(bank.code)
                bank.note?.let { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show() }
            }
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) = Unit
        }

        root.addView(Button(this).apply {
            text = "Send USSD"
            setOnClickListener { sendUssd() }
        })

        // TEST MODE. Default OFF, and labelled so its purpose is unmistakable.
        testModeSwitch = android.widget.Switch(this).apply {
            text = "TEST MODE: allow auto-reply 1 even if menu contains Sign Up / Register"
            textSize = 12f
            isChecked = UssdTestMode.allowSignUpReply
            setPadding(0, 16, 0, 16)
            setOnCheckedChangeListener { _, checked ->
                UssdTestMode.allowSignUpReply = checked
                UssdLog.w(
                    if (checked) {
                        "TEST_MODE_ON auto-reply 1 is allowed on Sign Up / Register menus. " +
                            "PIN, OTP, password, authorize and confirm-transaction still STOP."
                    } else {
                        "TEST_MODE_OFF Sign Up / Register menus will hand off again."
                    },
                )
            }
        }
        root.addView(testModeSwitch)

        root.addView(Button(this).apply {
            text = "Open Accessibility settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })

        root.addView(Button(this).apply {
            text = "Clear log"
            setOnClickListener {
                UssdLog.clear()
                logView.text = ""
            }
        })

        root.addView(Button(this).apply {
            text = "Copy log to clipboard"
            setOnClickListener {
                val clipboard = getSystemService(android.content.ClipboardManager::class.java)
                clipboard.setPrimaryClip(
                    android.content.ClipData.newPlainText("Ambient USSD log", UssdLog.snapshot().joinToString("\n")),
                )
                Toast.makeText(this@MainActivity, "Log copied", Toast.LENGTH_SHORT).show()
            }
        })

        logView = TextView(this).apply {
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(0, 24, 0, 24)
        }
        root.addView(logView)
        return ScrollView(this).apply { addView(root) }
    }

    private fun appendLine(line: String) {
        logView.append(if (logView.text.isEmpty()) line else "\n$line")
    }

    private fun refreshStatus() {
        val call = ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
        val a11y = UssdAccessibilityService.connected != null
        statusView.text = buildString {
            append("CALL_PHONE=")
            append(if (call) "granted" else "NOT granted")
            append("\nAccessibility=")
            append(if (a11y) "enabled" else "NOT enabled (required for auto-accept/reply)")
        }
    }

    // ---------------------------------------------------------------- permissions

    private fun askPermissions() {
        val wanted = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            wanted.add(Manifest.permission.CALL_PHONE)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (wanted.isNotEmpty()) ActivityCompat.requestPermissions(this, wanted.toTypedArray(), requestCall)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshStatus()
    }

    private fun startForegroundService() {
        val intent = Intent(this, UssdForegroundService::class.java)
        if (UssdForegroundService.isRunning) startService(intent) else startForegroundService(intent)
    }

    // ---------------------------------------------------------------- USSD

    private fun sendUssd() {
        val code = codeField.text.toString().trim()
        if (code.isEmpty()) {
            UssdLog.w("USSD_UNSUPPORTED no code entered")
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            UssdLog.w("USSD_ERROR_NOT_ALLOWED CALL_PHONE not granted")
            askPermissions()
            return
        }
        if (UssdAccessibilityService.connected == null) {
            UssdLog.w("Accessibility is OFF — the ₦6.98 prompt and the '1' reply will NOT be automatic.")
        }

        val manager = getSystemService(TelephonyManager::class.java)
        if (manager == null) {
            UssdLog.w("USSD_UNSUPPORTED no TelephonyManager")
            return
        }

        UssdLog.i("USSD_SENT_OK code=$code")
        try {
            manager.sendUssdRequest(
                code,
                object : UssdResponseCallback() {
                    override fun onReceiveUssdResponse(
                        telephonyManager: TelephonyManager?,
                        requestUssd: String?,
                        response: CharSequence?,
                    ) {
                        val text = response?.toString().orEmpty()
                        if (UssdWindowFilter.isCarrierError(text)) {
                            // BUG 2: the carrier answered with a failure, not a menu.
                            UssdLog.w("USSD_CARRIER_ERROR: ${text.lineSequence().first().take(120)}")
                            UssdLog.raw(text)
                            UssdLog.i(
                                "Not a success. Check airtime balance and network, then retry.",
                            )
                            return
                        }
                        UssdLog.i("USSD_RESPONSE_RECEIVED")
                        UssdLog.raw(text)
                        handler.post { evaluate(text) }
                    }

                    override fun onReceiveUssdResponseFailed(
                        telephonyManager: TelephonyManager?,
                        requestUssd: String?,
                        failureCode: Int,
                    ) {
                        UssdLog.w("USSD_ERROR_NOT_ALLOWED failureCode=$failureCode")
                        UssdLog.i(
                            "The network rejected the request. Common causes: no airtime, " +
                                "no signal, or the SIM does not support this code.",
                        )
                    }
                },
                handler,
            )
        } catch (exception: SecurityException) {
            UssdLog.w("USSD_ERROR_NOT_ALLOWED ${exception.javaClass.simpleName}: ${exception.message}")
        } catch (exception: IllegalStateException) {
            // This is the common one: not the default dialer / not foreground.
            UssdLog.w("USSD_UNSUPPORTED ${exception.javaClass.simpleName}: ${exception.message}")
            UssdLog.i("Keep this screen in the foreground and try again.")
        } catch (exception: Exception) {
            UssdLog.w("USSD_UNSUPPORTED ${exception.javaClass.simpleName}: ${exception.message}")
        }
    }

    /** Applies the same safe decision to the callback text as the a11y service does. */
    private fun evaluate(text: String) {
        when (val decision = UssdParser.decide(text, UssdTestMode.allowSignUpReply)) {
            is UssdDecision.Handoff -> {
                UssdLog.w("USSD_PIN_REQUIRED ${decision.reason}")
            }
            is UssdDecision.Accept -> UssdLog.i("USSD_FEE_ACCEPT_PROMPT (waiting for the dialog to click)")
            is UssdDecision.Reply -> {
                if (decision.testModeOverride) {
                    UssdLog.w("TEST_MODE_AUTO_REPLY_1 the menu mentions Sign Up/Register and TEST MODE is ON")
                }
                UssdLog.i("USSD_MENU_ASKS_FOR_1 (waiting for the dialog to reply)")
            }
            UssdDecision.Wait -> UssdLog.i("USSD_WAIT")
        }
    }
}
