package com.ambient.android

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.ambient.android.display.DisplayAccessibility
import com.ambient.android.display.DisplayProbe
import com.ambient.android.display.ProbeLog
import com.ambient.android.display.VirtualDisplayManager
import com.ambient.android.shell.ShellSessionManager
import com.ambient.android.onboarding.ConsentActivity
import com.ambient.android.settings.AiSettingsActivity
import com.ambient.android.service.AmbientService
import com.ambient.android.handoff.UserConfirmActivity
import com.ambient.android.ui.ScreenUi

class MainActivity : Activity() {
    companion object {
        private const val CHANNEL_ID = "ambient_active"
        private const val NOTIFICATION_ID = 1
        private const val NOTIFICATION_PERMISSION = 1
        private const val ACTION_STOP = "com.ambient.android.STOP_SESSION"
    }

    private lateinit var probe: DisplayProbe
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var notifications: NotificationManager
    private lateinit var logSubscription: AutoCloseable
    private val controls = mutableListOf<Button>()
    private var busy = false
    private var consented = false
    private var resumed = false
    private var pendingAction: (() -> Unit)? = null
    private val revocationReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AmbientAccessibilityService.ACTION_ACCESS_REVOKED) {
                stopSession("ACCESSIBILITY_REVOKED")
            } else if (intent?.action == AmbientService.ACTION_HANDOFF && resumed) {
                val handoff = Intent(this@MainActivity, UserConfirmActivity::class.java)
                intent.extras?.let { handoff.putExtras(it) }
                startActivity(handoff)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notifications = checkNotNull(getSystemService(NotificationManager::class.java))
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
        probe = DisplayProbe(
            VirtualDisplayManager(applicationContext, DisplayAccessibility { AmbientAccessibilityService.connected }),
        )
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val padding = (16 * resources.displayMetrics.density).toInt()
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            view.setPadding(padding + bars.left, bars.top + padding, padding + bars.right, padding + bars.bottom)
            insets
        }
        fun button(label: Int, action: () -> Unit): Button = Button(this).also {
            it.setText(label)
            it.setOnClickListener { action() }
            root.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        controls += button(R.string.create_display) {
            begin { probe.createDisplay { finishOperation() } }
        }
        controls += button(R.string.launch_bank_app) {
            begin { probe.launchBankApp { finishOperation() } }
        }
        controls += button(R.string.run_probe) {
            begin {
                logView.text = ""
                probe.smokeDisplayLaunch { result ->
                    appendLog("LAUNCHED_PACKAGE=${result.packageName ?: "NONE"} DISPLAY_ID=${result.displayId ?: "NONE"}")
                    result.error?.let { appendLog("ERROR $it") }
                    finishOperation()
                }
            }
        }
        button(R.string.accessibility_settings) {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (exception: ActivityNotFoundException) {
                appendLog("Accessibility settings unavailable: ${exception.message}")
            }
        }
        controls += button(R.string.tap_center) {
            begin { probe.tapCenter { finishOperation() } }
        }
        button(R.string.release_display) { stopSession("SESSION_STOPPED") }
        ScreenUi.button(root, "Consent & Pair Wireless Debugging") { startActivity(Intent(this, ConsentActivity::class.java)) }
        ScreenUi.button(root, "Start Ambient Service") {
            if (AmbientAccessibilityService.connected == null) appendLog("Enable AmbientAccessibilityService first.")
            else begin { startForegroundService(Intent(this, AmbientService::class.java).setAction(AmbientService.ACTION_START)); finishOperation() }
        }
        ScreenUi.button(root, "Stop Ambient Service") {
            if (AmbientService.isRunning) startService(Intent(this, AmbientService::class.java).setAction(AmbientService.ACTION_STOP))
        }
        ScreenUi.button(root, "AI Settings") { startActivity(Intent(this, AiSettingsActivity::class.java)) }
        val agentTask = ScreenUi.input(root, "Agent task (never include PIN/password/OTP)")
        ScreenUi.button(root, "Run Agent Task") {
            val task = agentTask.text.toString().trim()
            if (task.isEmpty() || task.length > 2000) appendLog("Enter a task of 1–2000 characters.")
            else if (AmbientAccessibilityService.connected == null) appendLog("Enable AmbientAccessibilityService first.")
            else begin {
                val run = Intent(this, AmbientService::class.java).setAction(AmbientService.ACTION_RUN).putExtra(AmbientService.EXTRA_TASK, task)
                if (AmbientService.isRunning) startService(run) else startForegroundService(run)
                finishOperation()
            }
        }
        logView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setText(R.string.probe_instructions)
        }
        logScroll = ScrollView(this).apply { addView(logView) }
        root.addView(logScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (260 * resources.displayMetrics.density).toInt()))
        setContentView(ScrollView(this).apply { addView(root) })
        logSubscription = ProbeLog.subscribe { line -> runOnUiThread { appendLog(line) } }
        ProbeLog.info("ADB_BRIDGE_CONFIGURED=${ShellSessionManager().hasWorkingAdbBridge()}")
        registerReceiver(
            revocationReceiver, IntentFilter(AmbientAccessibilityService.ACTION_ACCESS_REVOKED).apply { addAction(AmbientService.ACTION_HANDOFF) }, RECEIVER_NOT_EXPORTED,
        )
        if (intent?.action == ACTION_STOP) stopSession("SESSION_STOPPED")
    }

    private fun begin(action: () -> Unit) {
        if (busy || pendingAction != null) return
        if (!consented) {
            AlertDialog.Builder(this)
                .setTitle(R.string.consent_title)
                .setMessage(R.string.consent_disclosure)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.consent_accept) { _, _ -> consented = true; begin(action) }
                .show()
            return
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            pendingAction = action
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION)
            return
        }
        if (!notifications.areNotificationsEnabled() ||
            notifications.getNotificationChannel(CHANNEL_ID)?.importance == NotificationManager.IMPORTANCE_NONE
        ) {
            consented = false
            appendLog("Enable Ambient notifications before starting a session.")
            return
        }
        showActiveNotification()
        setBusy(true)
        action()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != NOTIFICATION_PERMISSION) return
        val action = pendingAction
        pendingAction = null
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            action?.let(::begin)
        } else {
            consented = false
            appendLog("Notification permission denied; session not started.")
        }
    }

    private fun showActiveNotification() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).setAction(ACTION_STOP)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), flags,
        )
        notifications.notify(
            NOTIFICATION_ID,
            Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(R.string.ambient_active))
                .setContentText(getString(R.string.notification_description))
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(
                    Notification.Action.Builder(
                        Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                        getString(R.string.stop_session), stop,
                    ).build(),
                )
                .build(),
        )
    }

    private fun finishOperation() {
        setBusy(false)
        if (!probe.hasDisplay) {
            notifications.cancel(NOTIFICATION_ID)
            consented = false
        }
    }

    private fun stopSession(reason: String) {
        consented = false
        pendingAction = null
        setBusy(true)
        probe.stop {
            notifications.cancel(NOTIFICATION_ID)
            setBusy(false)
            appendLog(reason)
        }
    }

    private fun setBusy(value: Boolean) {
        busy = value
        controls.forEach { it.isEnabled = !value }
    }

    private fun appendLog(line: String) {
        if (isFinishing || isDestroyed) return
        logView.append("\n$line")
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.action == ACTION_STOP) stopSession("SESSION_STOPPED")
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (::probe.isInitialized && probe.hasDisplay && !notifications.areNotificationsEnabled()) {
            stopSession("NOTIFICATIONS_REVOKED")
        }
    }

    override fun onPause() { resumed = false; super.onPause() }

    override fun onDestroy() {
        unregisterReceiver(revocationReceiver)
        logSubscription.close()
        probe.close()
        notifications.cancel(NOTIFICATION_ID)
        pendingAction = null
        super.onDestroy()
    }
}
