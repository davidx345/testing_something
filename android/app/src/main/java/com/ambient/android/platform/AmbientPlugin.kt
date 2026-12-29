package com.ambient.android.platform

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.ambient.android.AmbientAccessibilityService
import com.ambient.android.contracts.ScreenBounds
import com.ambient.android.contracts.AgentAction
import com.ambient.android.contracts.CredentialRedaction
import com.ambient.android.agent.ScreenReader
import com.ambient.android.agent.HandoffPolicy
import com.ambient.android.bank.BankCredentialStore
import com.ambient.android.bank.BankSession
import com.ambient.android.bank.BankTargetStore
import com.ambient.android.bank.InstalledBankApps
import com.ambient.android.bank.SmsOtpConsent
import com.ambient.android.bank.AuthorizedTransferRunner
import com.ambient.android.bank.TransferTaskParser
import com.ambient.android.bank.TransferGrants
import com.ambient.android.bank.TransferDeviceAuth
import com.ambient.android.display.AppLauncher
import com.ambient.android.display.DeviceOwnerProvisioning
import com.ambient.android.display.DisplayAccessibility
import com.ambient.android.display.DisplayProbe
import com.ambient.android.display.ProbeLog
import com.ambient.android.display.VirtualDisplayManager
import com.ambient.android.pairing.AutoPairCoordinator
import com.ambient.android.service.AmbientService
import com.ambient.android.settings.AiSettingsStore
import com.ambient.android.shell.ShellBridge
import com.ambient.android.trigger.AmbientWakeWord
import io.flutter.embedding.engine.plugins.FlutterPlugin
import io.flutter.embedding.engine.plugins.activity.ActivityAware
import io.flutter.embedding.engine.plugins.activity.ActivityPluginBinding
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.PluginRegistry
import java.util.concurrent.Executors

private const val PREFS = "ambient_prefs"
private const val KEY_TRIGGER_MODE = "trigger_mode"
/** Distinct request codes: the permission result handler must know which grant it is answering. */
private const val REQUEST_NOTIFICATIONS = 7714
private const val REQUEST_AUDIO = 7715

class AmbientPlugin : FlutterPlugin, ActivityAware, PluginRegistry.RequestPermissionsResultListener, PluginRegistry.ActivityResultListener, EventChannel.StreamHandler {
    private lateinit var context: Context
    private lateinit var channel: MethodChannel
    lateinit var transport: DartAdbTransport
        private set
    private lateinit var probe: DisplayProbe
    private lateinit var accessibility: DisplayAccessibility
    private lateinit var bank: BankSession
    private lateinit var sms: SmsOtpConsent
    private lateinit var transfers: AuthorizedTransferRunner
    private val transferGrants = TransferGrants { android.os.SystemClock.elapsedRealtime() }
    private val transferAuth = TransferDeviceAuth()
    private val paymentVersion = java.util.concurrent.atomic.AtomicInteger()
    private fun cancelPayments() {
        paymentVersion.incrementAndGet(); transferAuth.cancel()
        if (::transfers.isInitialized) transfers.cancel()
        transferGrants.clear()
    }
    @Volatile private var setupRequested = false
    private lateinit var subscription: AutoCloseable
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var activity: Activity? = null
    private var activityBinding: ActivityPluginBinding? = null
    private var sink: EventChannel.EventSink? = null
    /**
     * `ambient/autopair` sink. Payload shapes (never contains the raw pairing code except in the
     * single `credentials` event, which Dart consumes and does not log):
     *   {type:"step", step:"DEV_OPTIONS_ENABLING"|"WIRELESS_DEBUGGING"|"READING_CODE"|
     *          "WAITING_FOR_DART"|"CONNECTION_PORT"|"DONE"}
     *   {type:"credentials", host:String, pairingPort:Int, code:String}
     *   {type:"connectionPort", host:String, port:Int}
     *   {type:"requiresUserAction", instruction:String}
     *   {type:"error", error:String, treeDump:String?}   // treeDump is 6-digit redacted
     */
    private var autoPairSink: EventChannel.EventSink? = null
    private var autoPair: AutoPairCoordinator? = null
    /** Mirrors the last user-requested wake-word state so `trigger.status` is honest. */
    @Volatile private var wakeRequested = false
    private var permissionResult: MethodChannel.Result? = null
    private var probeResult: MethodChannel.Result? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AmbientService.ACTION_HANDOFF) emit(mapOf("type" to "handoff", "token" to intent.getStringExtra(AmbientService.EXTRA_TOKEN),
                "reason" to intent.getStringExtra(AmbientService.EXTRA_REASON), "package" to intent.getStringExtra(AmbientService.EXTRA_PACKAGE)))
            // A tile tap, the notification action, or the wake word produced a task.
            else if (intent?.action == AmbientService.ACTION_TRIGGER) {
                val task = intent.getStringExtra(AmbientService.EXTRA_TASK).orEmpty()
                val source = intent.getStringExtra(AmbientService.EXTRA_SOURCE).orEmpty()
                emit(mapOf("type" to "trigger", "task" to task, "source" to source))
            }
            // A voice barge-in ("stop"/"cancel") stopped the running task.
            else if (intent?.action == AmbientService.ACTION_TRIGGER_CANCELLED) emit(mapOf("type" to "triggerCancelled"))
            else if (intent?.action == AmbientAccessibilityService.ACTION_ACCESS_REVOKED) {
                setupRequested = false
                autoPair?.abort(true)
                cancelPayments()
                bank.invalidate(); sms.stop(); worker.execute { bank.stop() }
                probeResult?.error("ACCESSIBILITY_REVOKED", "Accessibility access revoked", null); probeResult = null
                probe.stop(); transport.close(); ProbeLog.warn("ACCESSIBILITY_REVOKED")
            }
        }
    }
    override fun onAttachedToEngine(binding: FlutterPlugin.FlutterPluginBinding) {
        context = binding.applicationContext
        channel = MethodChannel(binding.binaryMessenger, "ambient/platform")
        transport = DartAdbTransport(MethodChannel(binding.binaryMessenger, "ambient/shell"))
        accessibility = DisplayAccessibility { AmbientAccessibilityService.connected }
        bank = BankSession(context, accessibility, ShellBridge(context, transport))
        transfers = AuthorizedTransferRunner(context, bank, accessibility, worker, transferGrants) {
            if (it["status"] != "OTP_REQUIRED" && !transfers.running) main.post { sms.stop() }
            emit(mapOf("type" to "payment") + it)
        }
        sms = SmsOtpConsent(context, { activity }, { token, code, approved -> worker.execute {
            try {
                if (transfers.restrictedOtp(token)) check(transfers.approveOtp(token)) { "Transfer OTP authorization expired" }
                val response = bank.submitOtp(token, code, approved)
                if (response["entered"] == true) transfers.otpEntered(token)
                emit(mapOf("type" to "otp", "status" to if (response["entered"] == true) "OTP_ENTERED" else "OTP_INPUT_UNVERIFIED"))
            }
            catch (error: Exception) { emit(mapOf("type" to "otp", "status" to "OTP_FAILED", "reason" to CredentialRedaction.redactAll(error.message.orEmpty()))) }
        } }, { status -> emit(mapOf("type" to "otp", "status" to status)) })
        probe = DisplayProbe(VirtualDisplayManager(context, accessibility, ShellBridge(context, transport)))
        subscription = ProbeLog.subscribe {
            if (it == "SERVICE_STOPPED") {
                setupRequested = false
                autoPair?.abort(true)
                cancelPayments()
                bank.invalidate()
                main.post { sms.stop() }
                if (!worker.isShutdown) worker.execute { bank.stop() }
            }
            emit(mapOf("type" to "log", "line" to it))
        }
        EventChannel(binding.binaryMessenger, "ambient/events").setStreamHandler(this)
        EventChannel(binding.binaryMessenger, "ambient/autopair").setStreamHandler(autoPairHandler)
        autoPair = AutoPairCoordinator(context).apply { setListener(::emitAutoPair) }
        channel.setMethodCallHandler(::handle)
        context.registerReceiver(receiver, IntentFilter(AmbientService.ACTION_HANDOFF).apply {
            addAction(AmbientAccessibilityService.ACTION_ACCESS_REVOKED)
            addAction(AmbientService.ACTION_TRIGGER)
            addAction(AmbientService.ACTION_TRIGGER_CANCELLED)
        }, Context.RECEIVER_NOT_EXPORTED)
    }
    private fun emit(event: Map<String, Any?>) { main.post { sink?.success(event) } }
    override fun onListen(arguments: Any?, events: EventChannel.EventSink) { sink = events }
    override fun onCancel(arguments: Any?) { sink = null }

    private val autoPairHandler = object : EventChannel.StreamHandler {
        override fun onListen(arguments: Any?, events: EventChannel.EventSink) { autoPairSink = events }
        override fun onCancel(arguments: Any?) { autoPairSink = null }
    }

    /** Translates coordinator events into the Dart contract. Never logs the pairing code. */
    private fun emitAutoPair(event: AutoPairCoordinator.Event) {
        val payload: Map<String, Any?> = when (event) {
            is AutoPairCoordinator.Event.StepEvent -> mapOf("type" to "step", "step" to AutoPairCoordinator.wireStep(event.step))
            is AutoPairCoordinator.Event.Credentials -> mapOf("type" to "credentials", "host" to event.host, "pairingPort" to event.pairingPort, "code" to event.code)
            is AutoPairCoordinator.Event.ConnectionPort -> mapOf("type" to "connectionPort", "host" to event.host, "port" to event.port)
            is AutoPairCoordinator.Event.RequiresUserAction -> mapOf("type" to "requiresUserAction", "instruction" to event.instruction)
            is AutoPairCoordinator.Event.Error -> mapOf("type" to "error", "error" to event.error, "treeDump" to event.treeDump)
        }
        main.post { autoPairSink?.success(payload) }
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        try {
            when (call.method) {
                "accessibility.status" -> result.success(AmbientAccessibilityService.connected != null)
                "network.wifiAssociated" -> {
                    val network = context.getSystemService(android.net.ConnectivityManager::class.java)
                    result.success(network.allNetworks.any { network.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) == true })
                }
                "setup.status" -> result.success(mapOf(
                    "developerEnabled" to (Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1),
                    "wirelessEnabled" to (Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) == 1)))
                "setup.start" -> {
                    check(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
                        context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) { "Allow setup notifications first" }
                    setupRequested = true
                    val intent = Intent(context, AmbientService::class.java).setAction(AmbientService.ACTION_SETUP)
                    if (AmbientService.isRunning) context.startService(intent) else context.startForegroundService(intent)
                    result.success(null)
                }
                "bank.apps" -> async(result) { InstalledBankApps(context).list() }
                "bank.select" -> {
                    val pkg = requireNotNull(call.argument<String>("package"))
                    cancelPayments()
                    bank.invalidate()
                    sms.stop()
                    async(result) { bank.stop(); BankTargetStore(context).select(pkg); BankCredentialStore(context).metadata(pkg) }
                }
                "bank.save" -> {
                    cancelPayments()
                    val pkg = requireNotNull(call.argument<String>("package"))
                    val login = requireNotNull(call.argument<String>("login"))
                    val password = requireNotNull(call.argument<String>("password"))
                    val consent = call.argument<Boolean>("consent") == true
                    val smsConsent = call.argument<Boolean>("smsConsent") == true
                    val transactionPin = call.argument<String>("transactionPin").orEmpty()
                    async(result) {
                        check(BankTargetStore(context).selected() == pkg) { "Select this bank app first" }
                        BankCredentialStore(context).save(pkg, login, password, consent, smsConsent, transactionPin)
                        BankCredentialStore(context).metadata(pkg)
                    }
                }
                "bank.delete" -> {
                    val pkg = requireNotNull(call.argument<String>("package"))
                    cancelPayments()
                    bank.invalidate()
                    sms.stop()
                    setupRequested = false
                    context.stopService(Intent(context, AmbientService::class.java))
                    transport.close()
                    async(result) { bank.stop(); BankCredentialStore(context).delete(pkg); null }
                }
                "bank.start" -> {
                    check(!transfers.running) { "An authorized transfer is running" }
                    check(transport.connected && AmbientAccessibilityService.connected != null) { "Complete phone pairing and enable Accessibility first" }
                    check(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED && context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) { "Allow Ambient notifications first" }
                    if (!AmbientService.isRunning) context.startForegroundService(Intent(context, AmbientService::class.java).setAction(AmbientService.ACTION_START))
                    async(result) { bank.start() }
                }
                "bank.inspect" -> async(result) { bank.inspect() }
                "payment.prepare" -> {
                    check(!transfers.running) { "A transfer is already running" }
                    val task = requireNotNull(call.argument<String>("task"))
                    val expected = paymentVersion.get()
                    async(result) {
                        val request = TransferTaskParser(context).prepare(task)
                        check(expected == paymentVersion.get()) { "Transfer preparation cancelled" }
                        transferGrants.prepare(request); request.review()
                    }
                }
                "payment.authorize" -> {
                    val id = requireNotNull(call.argument<String>("id"))
                    val request = transferGrants.request(id)
                    transferAuth.authenticate(checkNotNull(activity), request, result) {
                        check(BankTargetStore(context).selected() == request.packageName) { "Selected bank changed" }
                        transferGrants.approve(id)
                    }
                }
                "payment.run" -> {
                    check(transport.connected && AmbientAccessibilityService.connected != null) { "Finish automatic phone setup first" }
                    check(context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) { "Allow Ambient notifications" }
                    if (AmbientService.isRunning) {
                        context.startService(Intent(context, AmbientService::class.java).setAction(AmbientService.ACTION_CANCEL_TASK))
                        context.startService(Intent(context, AmbientService::class.java).setAction(AmbientService.ACTION_WAKE_STOP))
                    } else context.startForegroundService(Intent(context, AmbientService::class.java).setAction(AmbientService.ACTION_START))
                    transfers.start(requireNotNull(call.argument<String>("token"))); result.success(null)
                }
                "payment.cancel" -> { cancelPayments(); sms.stop(); result.success(null) }
                "otp.listen" -> {
                    val token = requireNotNull(call.argument<String>("token"))
                    val approved = call.argument<Boolean>("confirmed") == true
                    val expected = bank.sessionVersion
                    worker.execute {
                        try {
                            val permitted = if (transfers.restrictedOtp(token)) transfers.approveOtp(token) else approved
                            check(!transfers.restrictedOtp(token) || permitted) { "Transfer OTP authorization expired" }
                            val pkg = bank.verifyOtpChallenge(token, permitted)
                            check(BankCredentialStore(context).read(pkg)?.smsConsent == true) { "Enable SMS OTP consent in your saved login profile" }
                            main.post {
                                if (bank.sessionVersion != expected || bank.activeDisplayId == null ||
                                    transfers.restrictedOtp(token) && !transfers.authorizationActive()) result.error("SMS_OTP_CANCELLED", "Bank session stopped", null)
                                else try { sms.start(token, permitted, result) } catch (error: Exception) { result.error("SMS_OTP_UNAVAILABLE", error.javaClass.simpleName, null) }
                            }
                        } catch (error: Exception) { main.post { result.error("OTP_UNAVAILABLE", error.message, null) } }
                    }
                }
                "otp.approveSms" -> { sms.approve(); result.success(null) }
                "otp.submit" -> {
                    val token = requireNotNull(call.argument<String>("token"))
                    val code = requireNotNull(call.argument<String>("code"))
                    val approved = call.argument<Boolean>("confirmed") == true
                    async(result) {
                        if (transfers.restrictedOtp(token)) check(transfers.approveOtp(token)) { "Transfer OTP authorization expired" }
                        val response = bank.submitOtp(token, code, approved)
                        if (response["entered"] == true) transfers.otpEntered(token)
                        response
                    }
                }
                "bank.return" -> async(result) { bank.returnToDisplay(); null }
                "bank.fillLogin" -> {
                    check(activity?.hasWindowFocus() == true) { "Open Ambient to confirm login autofill" }
                    val token = requireNotNull(call.argument<String>("token"))
                    val confirmed = call.argument<Boolean>("confirmed") == true
                    async(result) { bank.fill(token, confirmed) }
                }
                "bank.stop" -> { cancelPayments(); bank.invalidate(); sms.stop(); async(result) { bank.stop(); null } }
                "bank.open" -> {
                    val pkg = checkNotNull(BankTargetStore(context).selected()) { "Choose your bank app first" }
                    val intent = checkNotNull(context.packageManager.getLaunchIntentForPackage(pkg)) { "Bank app is unavailable" }
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle())
                    result.success(null)
                }
                "identity.read" -> async(result) { AdbIdentityStore(context).read() }
                "identity.write" -> { val value = requireNotNull(call.argument<String>("value")); async(result) { AdbIdentityStore(context).write(value); null } }
                "log" -> { val line = requireNotNull(call.argument<String>("line")).take(2000); Log.i("AmbientPair", line); emit(mapOf("type" to "log", "line" to line)); result.success(null) }
                "shell.state" -> {
                    transport.connected = call.argument<Boolean>("connected") == true
                    if (transport.connected) {
                        setupRequested = false
                        // Return from Settings so the existing Flutter bank session can continue automatically.
                        try { AmbientAccessibilityService.connected?.startActivity(
                            Intent(context, com.ambient.android.MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                            ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle())
                        } catch (error: RuntimeException) { ProbeLog.warn("SETUP_UI_RETURN_FAILED:" + error.javaClass.simpleName) }
                    }
                    if (!transport.connected) {
                        cancelPayments()
                        bank.invalidate(); sms.stop(); worker.execute { bank.stop() }
                        probeResult?.error("SHELL_DISCONNECTED", "ADB shell disconnected", null); probeResult = null
                        probe.stop()
                    }
                    if (AmbientService.isRunning && (!setupRequested || transport.connected)) context.startService(Intent(context, AmbientService::class.java)
                        .setAction(if (transport.connected) AmbientService.ACTION_SHELL_CHANGED else AmbientService.ACTION_STOP))
                    result.success(null)
                }
                "accessibility.open" -> { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); result.success(null) }
                "developer.open" -> { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); result.success(null) }
                /**
                 * Runtime RECORD_AUDIO request. Without this the wake-word toggle would fail
                 * silently on a fresh install, so Dart asks first and shows a real dialog.
                 */
                "permissions.audio" -> {
                    if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) result.success(true)
                    else {
                        check(permissionResult == null) { "Permission request already pending" }
                        val host = checkNotNull(activity) { "Foreground Flutter Activity required" }
                        permissionResult = result
                        host.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_AUDIO)
                    }
                }
                /** Stops the running task without ending the session. */
                "agent.cancelTask" -> {
                    sms.stop(); bank.invalidate(); worker.execute { bank.stop() }
                    if (AmbientService.isRunning) context.startService(Intent(context, AmbientService::class.java).setAction(AmbientService.ACTION_CANCEL_TASK))
                    result.success(null)
                }
                "permissions" -> {
                    if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) result.success(true)
                    else {
                        check(permissionResult == null) { "Permission request already pending" }
                        val host = checkNotNull(activity) { "Foreground Flutter Activity required" }
                        permissionResult = result
                        host.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
                    }
                }
                "resolveComponent" -> { val pkg = requireNotNull(call.argument<String>("package")); require(allowedPackage(pkg)); async(result) {
                    val intent = context.packageManager.getLaunchIntentForPackage(pkg)
                    intent?.component?.flattenToString() ?: intent?.let { context.packageManager.resolveActivity(it, 0)?.activityInfo }?.let { "${it.packageName}/${it.name}" }
                } }
                "probe.create" -> probe.createDisplay { result.success(it) }
                "probe.launch" -> probe.launchBankApp { result.success(it) }
                "probe.tap" -> probe.tapCenter { result.success(it) }
                "probe.run" -> {
                    check(probeResult == null) { "Probe already running" }; probeResult = result
                    probe.smokeDisplayLaunch { if (probeResult === result) { probeResult = null; result.success(mapOf("displayId" to it.displayId, "package" to it.packageName, "lines" to it.lines, "error" to it.error)) } }
                }
                "probe.release" -> { probeResult?.error("PROBE_CANCELLED", "Probe stopped by user", null); probeResult = null; probe.stop { result.success(null) } }
                "tree.read" -> { val id = requireNotNull(call.argument<Int>("displayId")); async(result) { val root = accessibility.readTree(id); mapOf("readable" to (root != null), "nodes" to DisplayAccessibility.countNodes(root)) } }
                "gesture.tap" -> { val id = requireNotNull(call.argument<Int>("displayId")); val x = requireNotNull(call.argument<Int>("x")); val y = requireNotNull(call.argument<Int>("y")); async(result) { accessibility.tapNode(id, Rect(x, y, x + 1, y + 1)) } }
                "text.type" -> { val id = requireNotNull(call.argument<Int>("displayId")); val view = requireNotNull(call.argument<String>("viewId")); val text = requireNotNull(call.argument<String>("text")); async(result) { accessibility.typeTextInto(id, view, text) } }
                "text.inspect" -> { val id = requireNotNull(call.argument<Int>("displayId")); val view = requireNotNull(call.argument<String>("viewId")); val text = requireNotNull(call.argument<String>("text")); async(result) {
                    val state = ScreenReader { accessibility.readTree(it) }.read(id)
                    val target = state.nodes.firstOrNull { it.viewId == view && it.editable && it.enabled }
                    val reason = if (!allowedPackage(state.packageName)) "Unsupported active app" else HandoffPolicy.actionReason(state, AgentAction.TypeInto(view, text), target)
                    val focused = accessibility.readTree(id)?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.viewIdResourceName == view
                    mapOf("allowed" to (reason == null && target != null), "reason" to reason, "focused" to focused)
                } }
                "ai.read" -> async(result) { val cfg = AiSettingsStore(context).load(); mapOf("endpoint" to cfg.endpoint, "model" to cfg.model, "key" to cfg.apiKey) }
                "ai.status" -> async(result) { val cfg = AiSettingsStore(context).load(); mapOf("configured" to cfg.apiKey.isNotBlank(), "model" to cfg.model) }
                // Only the key is user-supplied. Endpoint and model are app constants.
                "ai.save" -> { val key = requireNotNull(call.argument<String>("key")); async(result) { AiSettingsStore(context).saveKey(key); null } }
                "service.start", "agent.run" -> {
                    check(!transfers.running) { "An authorized transfer is running" }
                    check(AmbientAccessibilityService.connected != null) { "Enable AmbientAccessibilityService first" }
                    check(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED && context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) { "Allow Ambient notifications first" }
                    val intent = Intent(context, AmbientService::class.java).setAction(if (call.method == "agent.run") AmbientService.ACTION_RUN else AmbientService.ACTION_START)
                    if (call.method == "agent.run") { val task = requireNotNull(call.argument<String>("task")); require(task.isNotBlank() && task.length <= 2000); intent.putExtra(AmbientService.EXTRA_TASK, task) }
                    bank.activeDisplayId?.let { intent.putExtra(AmbientService.EXTRA_DISPLAY_ID, it) }
                    if (AmbientService.isRunning) context.startService(intent) else context.startForegroundService(intent)
                    result.success(null)
                }
                "service.stop" -> { setupRequested = false; autoPair?.abort(true); cancelPayments(); bank.invalidate(); sms.stop(); worker.execute { bank.stop() }; context.stopService(Intent(context, AmbientService::class.java)); transport.close(); result.success(null) }
                "agent.resume", "agent.cancel" -> { require(AmbientService.isRunning) { "Session has ended" }; val token = requireNotNull(call.argument<String>("token")); context.startService(Intent(context, AmbientService::class.java).setAction(if (call.method == "agent.resume") AmbientService.ACTION_RESUME else AmbientService.ACTION_CANCEL).putExtra(AmbientService.EXTRA_TOKEN, token)); result.success(null) }
                "handoff.openBank" -> { val pkg = requireNotNull(call.argument<String>("package")); require(allowedPackage(pkg)); context.packageManager.getLaunchIntentForPackage(pkg)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), ActivityOptions.makeBasic().setLaunchDisplayId(0).toBundle()) }; result.success(null) }
                // ------------------------------------------------------------------ auto-pair
                "autopair.start" -> {
                    check(AmbientAccessibilityService.connected != null) { "Enable AmbientAccessibilityService first" }
                    val coordinator = autoPair ?: AutoPairCoordinator(context).also { autoPair = it; it.setListener(::emitAutoPair) }
                    coordinator.start()
                    result.success(null)
                }
                "autopair.confirmPaired" -> { autoPair?.confirmPaired(); result.success(null) }
                "autopair.readConnectionPort" -> async(result) {
                    val (port, host) = autoPair?.readConnectionPort() ?: (null to null)
                    mapOf("host" to host, "port" to port)
                }
                "autopair.abort" -> { autoPair?.abort(); result.success(null) }
                "autopair.dumpTree" -> async(result) { autoPair?.dumpTree() ?: "" }
                // Reports the ONE genuine automation path for the two gated toggles.
                // Without device-owner provisioning this returns honest false/needs-user
                // values instead of claiming Developer options were enabled by a click.
                "provisioning.status" -> async(result) {
                    val provisioning = DeviceOwnerProvisioning(context)
                    mapOf(
                        "deviceOwner" to provisioning.isDeviceOwner,
                        "developmentSettingsEnabled" to provisioning.developmentSettingsEnabled(),
                        "adbEnabled" to provisioning.adbEnabled(),
                        "instructions" to provisioning.provisioningInstructions(),
                    )
                }
                "provisioning.enableDevelopmentSettings" -> async(result) {
                    val outcome = DeviceOwnerProvisioning(context).enableDevelopmentSettings()
                    ProbeLog.info("PROVISION_DEV_OPTIONS status=${outcome.status} detail=${outcome.detail}")
                    mapOf("status" to outcome.status.name, "ok" to outcome.ok, "detail" to outcome.detail)
                }
                "provisioning.enableAdb" -> async(result) {
                    val outcome = DeviceOwnerProvisioning(context).enableAdb()
                    ProbeLog.info("PROVISION_ADB status=${outcome.status} detail=${outcome.detail}")
                    mapOf("status" to outcome.status.name, "ok" to outcome.ok, "detail" to outcome.detail)
                }
                // ------------------------------------------------------------------ trigger
                "trigger.configure" -> result.success(mapOf(
                    "speechAvailable" to AmbientWakeWord.available(context),
                    "wakeWord" to AmbientWakeWord.DEFAULT_WAKE_WORD,
                ))
                "trigger.setMode" -> {
                    val mode = requireNotNull(call.argument<String>("mode"))
                    require(mode in setOf("tile", "wake")) { "Unsupported trigger mode: $mode" }
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TRIGGER_MODE, mode).apply()
                    result.success(null)
                }
                "trigger.status" -> result.success(mapOf(
                    "mode" to context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TRIGGER_MODE, "tile"),
                    "serviceRunning" to AmbientService.isRunning,
                    "wakeWordConfigured" to wakeRequested,
                    "speechAvailable" to AmbientWakeWord.available(context),
                    "micPermission" to (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED),
                ))
                // Wake-word listening is only ever started by this explicit user-driven call.
                "wake.start", "wake.stop" -> {
                    check(AmbientAccessibilityService.connected != null) { "Enable AmbientAccessibilityService first" }
                    check(context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) { "Allow Ambient notifications first" }
                    val start = call.method == "wake.start"
                    if (start) {
                        check(context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) { "Allow microphone access first" }
                        wakeRequested = true
                    } else wakeRequested = false
                    val intent = Intent(context, AmbientService::class.java)
                        .setAction(if (start) AmbientService.ACTION_WAKE_START else AmbientService.ACTION_WAKE_STOP)
                    if (AmbientService.isRunning) context.startService(intent) else context.startForegroundService(intent)
                    result.success(null)
                }
                else -> result.notImplemented()
            }
        } catch (exception: Exception) { result.error(exception.javaClass.simpleName, CredentialRedaction.redactAll(exception.message.orEmpty()), null) }
    }
    private fun allowedPackage(packageName: String): Boolean = BankTargetStore(context).permits(packageName) || packageName in AppLauncher.TARGET_PACKAGES
    private fun async(result: MethodChannel.Result, action: () -> Any?) {
        worker.execute { try { val value = action(); main.post { result.success(value) } } catch (exception: Exception) { main.post { result.error(exception.javaClass.simpleName, CredentialRedaction.redactAll(exception.message.orEmpty()), null) } } }
    }
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray): Boolean {
        if (requestCode != REQUEST_NOTIFICATIONS && requestCode != REQUEST_AUDIO) return false
        permissionResult?.success(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED); permissionResult = null; return true
    }
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?): Boolean = sms.result(requestCode, resultCode, data)
    override fun onAttachedToActivity(binding: ActivityPluginBinding) { activity = binding.activity; activityBinding = binding; binding.addRequestPermissionsResultListener(this); binding.addActivityResultListener(this) }
    override fun onDetachedFromActivityForConfigChanges() = onDetachedFromActivity()
    override fun onReattachedToActivityForConfigChanges(binding: ActivityPluginBinding) = onAttachedToActivity(binding)
    override fun onDetachedFromActivity() { activityBinding?.removeRequestPermissionsResultListener(this); activityBinding?.removeActivityResultListener(this); activityBinding = null; activity = null; permissionResult?.error("CANCELLED", "Activity detached", null); permissionResult = null }
    override fun onDetachedFromEngine(binding: FlutterPlugin.FlutterPluginBinding) { context.unregisterReceiver(receiver); subscription.close(); probe.close(); cancelPayments(); bank.invalidate(); sms.stop(); worker.execute { bank.stop() }; transport.close(); autoPair?.close(); channel.setMethodCallHandler(null); worker.shutdown() }
}
