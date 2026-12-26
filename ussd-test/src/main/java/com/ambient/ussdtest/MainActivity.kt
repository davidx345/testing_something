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
    private lateinit var simGroup: android.widget.RadioGroup
    private lateinit var simNoteView: TextView
    private var sims: List<SimOption> = emptyList()
    private var selectedSubscriptionId: Int = -1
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
        loadSims()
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

        // ---- SIM selection ----------------------------------------------------
        root.addView(TextView(this).apply {
            text = "SIM to send from"
            textSize = 13f
            setPadding(0, 20, 0, 4)
        })
        simGroup = android.widget.RadioGroup(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(simGroup)
        simNoteView = TextView(this).apply {
            textSize = 12f
            setTextColor(android.graphics.Color.parseColor("#B00020"))
            setPadding(0, 4, 0, 8)
        }
        root.addView(simNoteView)

        root.addView(Button(this).apply {
            text = "Refresh SIM list"
            setOnClickListener { loadSims() }
        })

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
        val phone = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
        val a11y = UssdAccessibilityService.connected != null
        statusView.text = buildString {
            append("CALL_PHONE=")
            append(if (call) "granted" else "NOT granted")
            append("  READ_PHONE_STATE=")
            append(if (phone) "granted" else "NOT granted")
            append("\nSIMs=")
            append(if (sims.isEmpty()) "none listed" else "${sims.size}")
            append("  selected=")
            append(if (selectedSubscriptionId > 0) "subscriptionId $selectedSubscriptionId" else "default")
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
        // Required to list the SIMs so USSD can be sent on a chosen one.
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            wanted.add(Manifest.permission.READ_PHONE_STATE)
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
        // The SIM list is only readable once READ_PHONE_STATE is granted.
        loadSims()
    }

    private fun startForegroundService() {
        val intent = Intent(this, UssdForegroundService::class.java)
        if (UssdForegroundService.isRunning) startService(intent) else startForegroundService(intent)
    }

    // ---------------------------------------------------------------- SIMs

    /** Android 10+ restricts sendUssdRequest to the default dialer / carrier apps. */
    private fun isDefaultDialer(): Boolean = try {
        val role = android.app.role.RoleManager.ROLE_DIALER
        val manager = getSystemService(android.app.role.RoleManager::class.java)
        manager?.isRoleHeld(role) == true
    } catch (exception: Exception) {
        false
    }

    /** Human-readable meaning of the two documented failure codes. */
    private fun describeFailure(code: Int): String = when (code) {
        -1 -> "USSD_RETURN_FAILURE - Android could not complete the request"
        -2 -> "USSD_ERROR_SERVICE_UNAVAIL - USSD service unavailable"
        else -> "unknown code"
    }

    /** Reads the active SIMs and rebuilds the selector. */
    private fun loadSims() {
        simGroup.removeAllViews()
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) ==
            PackageManager.PERMISSION_GRANTED

        val raw = if (!granted) null else try {
            val manager = getSystemService(android.telephony.SubscriptionManager::class.java)
            manager?.activeSubscriptionInfoList?.map {
                Triple(it.subscriptionId, it.simSlotIndex, it.carrierName?.toString().orEmpty())
            }
        } catch (exception: SecurityException) {
            UssdLog.w("USSD_SIM_LIST_UNAVAILABLE reason=${exception.javaClass.simpleName}")
            null
        }

        when (val result = SimSelection.from(raw, granted)) {
            is SimListResult.Unavailable -> {
                sims = emptyList()
                selectedSubscriptionId = -1
                UssdLog.w("USSD_SIM_LIST_UNAVAILABLE reason=${result.reason}")
                simNoteView.text =
                    "Could not read the SIM list (${result.reason}). USSD will use the phone's " +
                        "default SIM."
                simGroup.addView(TextView(this).apply {
                    text = "No SIM list available"
                    textSize = 13f
                })
            }

            is SimListResult.Available -> {
                sims = result.sims
                val persisted = getPreferences(MODE_PRIVATE).getInt("subscriptionId", -1)
                    .takeIf { it > 0 }
                val chosen = SimSelection.choose(sims, persisted)
                selectedSubscriptionId = chosen?.subscriptionId ?: -1

                sims.forEach { sim ->
                    val radio = android.widget.RadioButton(this).apply {
                        id = sim.subscriptionId
                        text = sim.label()
                        textSize = 13f
                        isChecked = sim.subscriptionId == selectedSubscriptionId
                        setOnClickListener {
                            selectedSubscriptionId = sim.subscriptionId
                            getPreferences(MODE_PRIVATE).edit()
                                .putInt("subscriptionId", sim.subscriptionId).apply()
                            UssdLog.i(
                                "USSD_SIM_SELECTED slot=${sim.slotIndex} " +
                                    "subscriptionId=${sim.subscriptionId} carrier=${sim.carrier}",
                            )
                        }
                    }
                    simGroup.addView(radio)
                }

                // The condition that caused failureCode=-1 in the field.
                val defaultVoice = try {
                    android.telephony.SubscriptionManager.getDefaultVoiceSubscriptionId()
                } catch (exception: Exception) {
                    -1
                }
                if (SimSelection.needsExplicitChoice(sims, defaultVoice)) {
                    simNoteView.text =
                        "Default SIM for calls is not set. Choose the SIM here — Ambient will " +
                            "send USSD on the SIM you select."
                } else {
                    simNoteView.text = ""
                }
                if (chosen != null) {
                    UssdLog.i(
                        "USSD_SIM_SELECTED slot=${chosen.slotIndex} " +
                            "subscriptionId=${chosen.subscriptionId} carrier=${chosen.carrier}",
                    )
                }
            }
        }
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

        // Send on the CHOSEN SIM. A plain sendUssdRequest fails with
        // failureCode=-1 on a dual-SIM phone whose "default for calls" is
        // "Ask every time" — the confirmed field failure.
        val sendOn: TelephonyManager
        val subscriptionId: Int
        if (selectedSubscriptionId > 0) {
            sendOn = manager.createForSubscriptionId(selectedSubscriptionId)
            subscriptionId = selectedSubscriptionId
        } else {
            UssdLog.w(
                "USSD_SIM_LIST_UNAVAILABLE reason=no SIM selected; falling back to the default " +
                    "TelephonyManager",
            )
            sendOn = manager
            subscriptionId = -1
        }

        val slot = sims.firstOrNull { it.subscriptionId == subscriptionId }?.slotIndex
        UssdLog.i(
            if (subscriptionId > 0) {
                "USSD_SENT_OK code=$code subscriptionId=$subscriptionId" +
                    (slot?.let { " slot=$it" } ?: "")
            } else {
                "USSD_SENT_OK code=$code subscriptionId=default"
            },
        )
        try {
            sendOn.sendUssdRequest(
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
                        // failureCode is one of exactly two constants:
                        //   USSD_RETURN_FAILURE (-1)      generic framework failure
                        //   USSD_ERROR_SERVICE_UNAVAIL (-2)
                        // -1 is NOT a network rejection: Android never got the
                        // request onto the network. The usual cause is that this
                        // app is not the default dialer, which Android 10+ requires
                        // for sendUssdRequest.
                        UssdLog.w("USSD_ERROR_NOT_ALLOWED failureCode=$failureCode (${describeFailure(failureCode)})")
                        if (!isDefaultDialer()) {
                            UssdLog.i(
                                "This app is not the phone's default dialer. Android 10+ lets only " +
                                    "the default dialer (or a carrier-privileged app) send USSD, " +
                                    "which is the most likely cause of failureCode=-1.",
                            )
                        }
                        UssdLog.i(
                            "To tell app-limitation from network: dial the same code by hand in the " +
                                "phone's own dialer. If that works, the SIM and airtime are fine.",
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
