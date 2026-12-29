package com.ambient.android.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Rect
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.ambient.android.AmbientAccessibilityService
import com.ambient.android.MainActivity
import com.ambient.android.AmbientApplication
import com.ambient.android.bank.BankTargetStore
import com.ambient.android.bank.BankCredentialStore
import com.ambient.android.contracts.CredentialRedaction
import com.ambient.android.agent.ActionExecutor
import com.ambient.android.agent.AgentDevice
import com.ambient.android.agent.AgentLoop
import com.ambient.android.agent.Planner
import com.ambient.android.agent.ScreenReader
import com.ambient.android.contracts.LaunchResult
import com.ambient.android.contracts.ScreenBounds
import com.ambient.android.display.AppLauncher
import com.ambient.android.display.DisplayAccessibility
import com.ambient.android.display.ProbeLog
import com.ambient.android.display.VirtualDisplayManager
import com.ambient.android.handoff.UserConfirmActivity
import com.ambient.android.settings.AiSettingsStore
import com.ambient.android.shell.ShellBridge
import com.ambient.android.trigger.AmbientTriggerActivity
import com.ambient.android.trigger.WakeWordController
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AmbientService : Service() {
    companion object {
        const val ACTION_START = "com.ambient.android.START_AMBIENT"
        const val ACTION_SETUP = "com.ambient.android.SETUP_AMBIENT"
        const val ACTION_STOP = "com.ambient.android.STOP_AMBIENT"
        const val ACTION_RUN = "com.ambient.android.RUN_AGENT"
        const val ACTION_RESUME = "com.ambient.android.RESUME_AGENT"
        const val ACTION_CANCEL = "com.ambient.android.CANCEL_HANDOFF"
        const val ACTION_HANDOFF = "com.ambient.android.HANDOFF"
        const val ACTION_SHELL_CHANGED = "com.ambient.android.SHELL_CHANGED"
        /** Explicit, user-initiated wake-word listening. Never sent automatically. */
        const val ACTION_WAKE_START = "com.ambient.android.WAKE_START"
        const val ACTION_WAKE_STOP = "com.ambient.android.WAKE_STOP"
        /** Emitted when a tile / notification / wake-word trigger produced a task. */
        const val ACTION_TRIGGER = "com.ambient.android.TRIGGER"
        /** Cancels the running task without ending the session (voice or UI). */
        const val ACTION_CANCEL_TASK = "com.ambient.android.CANCEL_TASK"
        /** Emitted when a voice barge-in ("stop"/"cancel") stopped the running task. */
        const val ACTION_TRIGGER_CANCELLED = "com.ambient.android.TRIGGER_CANCELLED"
        const val EXTRA_TASK = "task"
        const val EXTRA_DISPLAY_ID = "bank_display_id"
        const val EXTRA_SOURCE = "trigger_source"
        const val SOURCE_WAKE_WORD = "WAKE_WORD"
        const val SOURCE_QS_TILE = "QS_TILE"
        const val SOURCE_NOTIFICATION_ACTION = "NOTIFICATION_ACTION"
        const val EXTRA_TOKEN = "handoff_token"
        const val EXTRA_REASON = "handoff_reason"
        const val EXTRA_PACKAGE = "bank_package"
        private const val CHANNEL = "ambient_service"
        private const val NOTIFICATION = 7
        @Volatile var isRunning = false
            private set
    }
    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val generation = AtomicInteger()
    private val accessibility = DisplayAccessibility { AmbientAccessibilityService.connected }
    private lateinit var displays: VirtualDisplayManager
    private lateinit var bridge: ShellBridge
    @Volatile private var loop: AgentLoop? = null
    @Volatile private var destroyed = false
    @Volatile private var displayId = 0
    @Volatile private var bankPackage = ""
    @Volatile private var hadShell = false
    @Volatile private var setupMode = false
    private var wakeWord: WakeWordController? = null
    @Volatile private var wakeWordRequested = false
    private var handoffToken: String? = null
    private var handoffReason: String? = null
    private val revocation = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AmbientAccessibilityService.ACTION_ACCESS_REVOKED) {
                ProbeLog.warn("ACCESSIBILITY_REVOKED; stopping Ambient")
                stopSession()
            }
        }
    }

    inner class LocalBinder : Binder() {
        /** Only accepts a verified shell transport; pairing alone never marks it connected. */
        fun attachShellBridge(connected: ShellBridge) {
            if (!connected.isConnected() || destroyed) return
            generation.incrementAndGet(); loop?.close()
            worker.execute {
                if (destroyed) return@execute
                displays.close(); bridge.release()
                bridge = connected; hadShell = true; displayId = 0
                displays = VirtualDisplayManager(applicationContext, accessibility, bridge)
                handler.post { if (!destroyed) updateNotification() }
                ProbeLog.info("SHELL_CONNECTED=true")
            }
        }
    }
    override fun onBind(intent: Intent?): IBinder = LocalBinder()

    override fun onCreate() {
        super.onCreate()
        bridge = (application as AmbientApplication).shellBridge()
        displays = VirtualDisplayManager(applicationContext, accessibility, bridge)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Ambient session", NotificationManager.IMPORTANCE_LOW),
        )
        registerReceiver(revocation, IntentFilter(AmbientAccessibilityService.ACTION_ACCESS_REVOKED), RECEIVER_NOT_EXPORTED)
        worker.scheduleWithFixedDelay({
            if (hadShell && !bridge.isConnected() && !setupMode && !destroyed) handler.post {
                ProbeLog.warn("SHELL_DISCONNECTED; stopping Ambient")
                stopSession()
            }
        }, 1, 1, TimeUnit.SECONDS)
        worker.scheduleWithFixedDelay({
            if (destroyed) return@scheduleWithFixedDelay
            val connected = AmbientAccessibilityService.connected
            try {
                if (connected == null) {
                    ProbeLog.warn("ACCESSIBILITY_WATCHDOG=DISCONNECTED")
                    if (!setupMode) handler.post { if (!destroyed) stopSession() }
                } else {
                    connected.windows
                    ProbeLog.info("ACCESSIBILITY_WATCHDOG=BOUND")
                    if (!setupMode && bridge.isConnected()) {
                        check(bridge.exec("echo AMBIENT_HEARTBEAT").lineSequence().any { it.trim() == "AMBIENT_HEARTBEAT" }) {
                            "Shell heartbeat was not acknowledged"
                        }
                        ProbeLog.info("SHELL_HEARTBEAT_OK=true")
                    }
                }
            } catch (error: Exception) {
                ProbeLog.warn("ACCESSIBILITY_WATCHDOG=FAILED:" + error.javaClass.simpleName)
                handler.post { if (!destroyed) stopSession() }
            }
            // Never re-enable revoked access. A foreground service/watchdog cannot override OEM killing.
        }, 30, 30, TimeUnit.SECONDS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        if (action == ACTION_STOP) { stopSession(); return START_NOT_STICKY }
        if (action == ACTION_WAKE_STOP) { stopWakeWord(); return START_NOT_STICKY }
        if ((action == ACTION_RESUME || action == ACTION_CANCEL) && !isRunning) { stopSelf(); return START_NOT_STICKY }
        if (action == ACTION_SETUP) setupMode = true
        if (action == ACTION_SHELL_CHANGED || action == ACTION_RUN) setupMode = false
        if ((!setupMode && AmbientAccessibilityService.connected == null) || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ProbeLog.warn("ACCESSIBILITY_AND_NOTIFICATIONS_REQUIRED")
            stopSelf(); return START_NOT_STICKY
        }
        if (!isRunning) {
            val notification = notification()
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIFICATION, notification)
            isRunning = true
            ProbeLog.info("SERVICE_STARTED MODE=${if (bridge.isConnected()) "VIRTUAL_DISPLAY" else "MAIN_SCREEN_ONLY"}")
        }
        when (action) {
            ACTION_SHELL_CHANGED -> { hadShell = hadShell || bridge.isConnected(); updateNotification() }
            ACTION_WAKE_START -> startWakeWord()
            ACTION_CANCEL_TASK -> cancelRunningTask("user")
            ACTION_RUN -> {
                val task = intent?.getStringExtra(EXTRA_TASK).orEmpty().trim()
                if (task.isEmpty() || task.length > 2000) ProbeLog.warn("AGENT_TASK_INVALID")
                else worker.execute { startAgent(task, intent?.getIntExtra(EXTRA_DISPLAY_ID, 0) ?: 0) }
            }
            ACTION_RESUME, ACTION_CANCEL -> {
                val token = intent?.getStringExtra(EXTRA_TOKEN)
                if (token == null || token != handoffToken || loop?.isPaused != true) ProbeLog.warn("STALE_HANDOFF_REJECTED")
                else if (action == ACTION_CANCEL) { ProbeLog.info("HANDOFF_CANCELLED"); stopSession() }
                else {
                    handoffToken = null; handoffReason = null
                    if (bridge.isConnected() && displayId > 0 && bankPackage.isNotBlank()) {
                        val expected = generation.get()
                        worker.execute {
                            val returned = bridge.launchOnDisplay(bankPackage, displayId)
                            handler.post {
                                if (!destroyed && expected == generation.get()) {
                                    if (returned) { ProbeLog.info("HANDOFF_CONTINUED"); loop?.resume(); updateNotification() }
                                    else handoff("Could not return the bank to the virtual display. Stop and inspect the launch error.")
                                }
                            }
                        }
                    } else { ProbeLog.info("HANDOFF_CONTINUED"); loop?.resume(); updateNotification() }
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startAgent(task: String, preferredDisplayId: Int = 0) {
        if (destroyed) return
        if (com.ambient.android.bank.TransferExecutionState.active) { ProbeLog.warn("AGENT_BUSY_AUTHORIZED_TRANSFER"); return }
        val token = generation.incrementAndGet()
        loop?.close()
        try {
            if (preferredDisplayId > 0) {
                check(getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(preferredDisplayId) != null) { "Bank test display was released" }
                displayId = preferredDisplayId
            }
            if (bridge.isConnected()) {
                hadShell = true
                if (displayId == 0) displayId = displays.createVirtualDisplay(720, 1280, 320).displayId
            }
            if (destroyed || token != generation.get()) return
            val selected = BankTargetStore(applicationContext).selected()
            check(selected == null || bridge.isConnected()) { "Finish phone connection before running a bank task" }
            if (selected != null) BankCredentialStore(applicationContext).read(selected)
            val launcher = AppLauncher(applicationContext, bridge)
            val launch = if (selected != null) launcher.launchOnDisplay(selected, displayId) else launcher.launchFirstAvailable(displayId)
            bankPackage = (launch as? LaunchResult.Success)?.packageName.orEmpty()
            val reader = ScreenReader { accessibility.readTree(it) }
            fun active() = !destroyed && token == generation.get() && !com.ambient.android.bank.TransferExecutionState.active
            val device = object : AgentDevice {
                override fun tap(displayId: Int, bounds: ScreenBounds): Boolean = active() && accessibility.tapNode(displayId, Rect(bounds.left, bounds.top, bounds.right, bounds.bottom))
                override fun type(displayId: Int, viewId: String, text: String): Boolean = active() && accessibility.typeTextInto(displayId, viewId, text)
                override fun fallbackTap(displayId: Int, bounds: ScreenBounds): Boolean {
                    if (!active() || !bridge.isConnected()) return false
                    ProbeLog.warn("ADB_INPUT_FALLBACK")
                    return bridge.tap((bounds.left + bounds.right) / 2, (bounds.top + bounds.bottom) / 2, displayId)
                }
            }
            val planner = Planner(AiSettingsStore(applicationContext).load(), CredentialRedaction.redactAll(task), ProbeLog::info)
            val next = AgentLoop(displayId, reader, planner, ActionExecutor(reader, device, ProbeLog::info), if (selected != null) setOf(selected) else AppLauncher.TARGET_PACKAGES.toSet(), ProbeLog::info,
                { reason -> handler.post { if (active()) handoff(reason) } },
                { handler.post { if (active()) updateNotification() } })
            if (!active()) { next.close(); return }
            loop = next
            next.start()
            ProbeLog.info("AGENT_STARTED displayId=$displayId")
        } catch (exception: Exception) {
            Log.e("AmbientProbe", "Agent startup failed", exception)
            ProbeLog.warn("AGENT_START_FAILED ${exception.javaClass.simpleName}")
            ProbeLog.warn("AGENT_FAILED startup: ${CredentialRedaction.redactAll(exception.message.orEmpty())}")
        }
    }

    private fun handoff(reason: String) {
        handoffToken = UUID.randomUUID().toString()
        handoffReason = reason.take(512)
        updateNotification()
        sendBroadcast(Intent(ACTION_HANDOFF).setPackage(packageName).putExtra(EXTRA_TOKEN, handoffToken)
            .putExtra(EXTRA_REASON, handoffReason).putExtra(EXTRA_PACKAGE, bankPackage))
    }

    /**
     * Starts wake-word ("Ambient") listening. ONLY reached from ACTION_WAKE_START, which Dart sends
     * from an explicit user toggle — the microphone is never started automatically by this service.
     *
     * Listening is a continuous RE-ARMING listener, not an always-on hotword: it re-arms after each
     * captured task and backs off on error. It stops when the user stops it, when the session stops,
     * or when accessibility is revoked.
     */
    private fun startWakeWord() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ProbeLog.warn("WAKE_WORD_RECORD_AUDIO_NOT_GRANTED")
            return
        }
        if (destroyed) return
        val controller = wakeWord ?: WakeWordController(applicationContext, wakeCallbacks).also { wakeWord = it }
        if (!controller.start()) {
            ProbeLog.warn("WAKE_WORD_START_FAILED")
            return
        }
        wakeWordRequested = true
        updateNotification()
    }

    /** Re-arm/policy callbacks. Kept as a field so the controller can be recreated cheaply. */
    private val wakeCallbacks = object : WakeWordController.Callbacks {
        override fun onTask(task: String) {
            ProbeLog.info("WAKE_WORD_TASK")
            // Reported to Dart so the UI can show what was heard and its outcome.
            sendBroadcast(Intent(ACTION_TRIGGER).setPackage(packageName)
                .putExtra(EXTRA_TASK, task).putExtra(EXTRA_SOURCE, SOURCE_WAKE_WORD))
            worker.execute { if (!destroyed) startAgent(task) }
            updateNotification()
        }

        override fun onCancelRequested() {
            ProbeLog.info("WAKE_WORD_CANCEL")
            sendBroadcast(Intent(ACTION_TRIGGER_CANCELLED).setPackage(packageName))
            handler.post { if (!destroyed) cancelRunningTask("voice") }
        }

        override fun onListeningChanged(listening: Boolean) {
            ProbeLog.info("WAKE_WORD_LISTENING=$listening")
            handler.post { if (!destroyed) updateNotification() }
        }

        override fun onError(message: String) {
            ProbeLog.warn("WAKE_WORD_ERROR $message")
        }
    }

    /** Stops the currently running task without ending the session. */
    private fun cancelRunningTask(origin: String) {
        val running = loop
        if (running == null) {
            ProbeLog.info("CANCEL_NO_TASK")
            return
        }
        running.cancel("CANCELLED_BY_${origin.uppercase()}")
        loop = null
        updateNotification()
    }

    private fun stopWakeWord() {
        wakeWordRequested = false
        wakeWord?.stop()
        updateNotification()
    }

    /** True only while the user-requested recognizer is actually listening. */
    fun isWakeWordListening(): Boolean = wakeWord?.isListening == true

    private fun notification(): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val content = if (handoffToken == null) Intent(this, MainActivity::class.java) else
            Intent(this, UserConfirmActivity::class.java).putExtra(EXTRA_TOKEN, handoffToken)
                .putExtra(EXTRA_REASON, handoffReason).putExtra(EXTRA_PACKAGE, bankPackage)
        val stop = PendingIntent.getService(this, 7, Intent(this, AmbientService::class.java).setAction(ACTION_STOP), flags)
        val talk = PendingIntent.getActivity(this, 9, AmbientTriggerActivity.intentFor(this), flags)
        val wakeLabel = if (wakeWord?.isListening == true) "Wake word: on" else "Talk to Ambient"
        return Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Ambient is active")
            .setContentText(handoffReason ?: if (setupMode) "Setting up the phone connection. Tap to stop." else if (bridge.isConnected()) "Tap to stop" else "Main-screen-only: ADB bridge disconnected. Tap to stop.")
            .setContentIntent(if (handoffToken == null) stop else PendingIntent.getActivity(this, 8, content, flags)).setOngoing(true)
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Stop", stop).build())
            // "Talk to Ambient" opens the mic only when the user taps it. Never auto-started.
            .addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_btn_speak_now), wakeLabel, talk).build())
            .build()
    }
    private fun updateNotification() {
        if (!destroyed && isRunning && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())
        }
    }
    private fun stopSession() {
        generation.incrementAndGet()
        // Ending the session must end listening: the policy is marked stopped so
        // no pending re-arm can bring the microphone back after this point.
        wakeWordRequested = false
        wakeWord?.stop()
        loop?.close()
        loop = null
        stopSelf()
    }
    override fun onDestroy() {
        destroyed = true; isRunning = false; generation.incrementAndGet(); loop?.close()
        wakeWordRequested = false
        wakeWord?.destroy(); wakeWord = null
        unregisterReceiver(revocation)
        worker.execute {
            try { displays.close() } catch (exception: RuntimeException) { ProbeLog.error("Display cleanup failed", exception) }
            finally { try { bridge.release() } catch (exception: Exception) { Log.e("AmbientPair", "Shell cleanup failed", exception) } }
        }
        worker.shutdown()
        stopForeground(STOP_FOREGROUND_REMOVE)
        ProbeLog.info("SERVICE_STOPPED")
        super.onDestroy()
    }
}
