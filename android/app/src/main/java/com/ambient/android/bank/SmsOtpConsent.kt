package com.ambient.android.bank

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import com.google.android.gms.auth.api.phone.SmsRetriever
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Status
import io.flutter.plugin.common.MethodChannel
import com.ambient.android.MainActivity

/** Google Play's one-message approval, not SMS inbox access. No SMS text or code is logged or saved. */
class SmsOtpConsent(private val context: Context, private val activity: () -> Activity?,
    private val onCode: (String, String, Boolean) -> Unit, private val status: (String) -> Unit) {
    companion object { const val REQUEST = 8821; private const val NOTIFICATION = 8822; private const val CHANNEL = "ambient_otp" }
    private var token: String? = null
    private var consentIntent: Intent? = null
    private var registered = false
    private var paymentApproved = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(receiverContext: Context?, intent: Intent?) {
            try {
            if (intent?.action != SmsRetriever.SMS_RETRIEVED_ACTION || token == null) return
            val result = intent.getParcelableExtra(SmsRetriever.EXTRA_STATUS, Status::class.java)
            if (result?.statusCode == CommonStatusCodes.SUCCESS) {
                consentIntent = intent.getParcelableExtra(SmsRetriever.EXTRA_CONSENT_INTENT, Intent::class.java)
                if (consentIntent == null) { stop(); status("SMS_OTP_UNAVAILABLE"); return }
                val host = activity()
                if (host?.hasWindowFocus() == true) approve() else {
                    status("SMS_APPROVAL_REQUIRED")
                    val manager = context.getSystemService(NotificationManager::class.java)
                    manager.createNotificationChannel(NotificationChannel(CHANNEL, "Bank OTP approval", NotificationManager.IMPORTANCE_DEFAULT))
                    val open = PendingIntent.getActivity(context, REQUEST, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    manager.notify(NOTIFICATION, Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle("Ambient needs OTP approval").setContentText("Open Ambient to approve one bank OTP message.")
                        .setContentIntent(open).setAutoCancel(true).build())
                }
            } else { stop(); status("SMS_OTP_TIMEOUT") }
            } catch (error: Exception) { stop(); status("SMS_OTP_UNAVAILABLE:${error.javaClass.simpleName}") }
        }
    }
    fun start(challengeToken: String, approval: Boolean, result: MethodChannel.Result) {
        stop()
        token = challengeToken
        paymentApproved = approval
        context.registerReceiver(receiver, IntentFilter(SmsRetriever.SMS_RETRIEVED_ACTION),
            SmsRetriever.SEND_PERMISSION, null, Context.RECEIVER_EXPORTED)
        registered = true
        SmsRetriever.getClient(context).startSmsUserConsent(null)
            .addOnSuccessListener { if (token == challengeToken) { result.success(null); status("SMS_OTP_WAITING") } else result.error("SMS_OTP_CANCELLED", "OTP listener stopped", null) }
            .addOnFailureListener { error -> if (token == challengeToken) { stop(); status("SMS_OTP_UNAVAILABLE") }; result.error("SMS_OTP_UNAVAILABLE", error.javaClass.simpleName, null) }
    }
    fun approve() {
        val host = checkNotNull(activity()) { "Open Ambient to approve the OTP message" }
        check(host.hasWindowFocus()) { "Open Ambient to approve the OTP message" }
        host.startActivityForResult(checkNotNull(consentIntent) { "No OTP SMS approval is pending" }, REQUEST)
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
        consentIntent = null
    }
    fun result(requestCode: Int, resultCode: Int, data: Intent?): Boolean {
        if (requestCode != REQUEST) return false
        val challenge = token ?: return true
        val approval = paymentApproved
        stop()
        if (resultCode != Activity.RESULT_OK) { status("SMS_OTP_DECLINED"); return true }
        val message = data?.getStringExtra(SmsRetriever.EXTRA_SMS_MESSAGE).orEmpty()
        val code = SmsOtpParser.parse(message)
        if (code == null) status("SMS_OTP_AMBIGUOUS") else onCode(challenge, code, approval)
        return true
    }
    fun stop() {
        token = null; consentIntent = null
        paymentApproved = false
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
        if (registered) { context.unregisterReceiver(receiver); registered = false }
    }
}
