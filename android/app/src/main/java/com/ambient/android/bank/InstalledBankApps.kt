package com.ambient.android.bank

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import java.security.MessageDigest

/** The user chooses their bank; no bank-name heuristic or fixed bank allowlist. */
class InstalledBankApps(private val context: Context) {
    private val manager = context.packageManager
    fun list(): List<Map<String, String>> = manager.queryIntentActivities(
        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
        PackageManager.ResolveInfoFlags.of(0),
    ).mapNotNull { result ->
        val info = result.activityInfo ?: return@mapNotNull null
        if (!info.exported || !info.enabled || !info.applicationInfo.enabled ||
            info.packageName == context.packageName || info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0) null
        else mapOf("package" to info.packageName, "name" to info.applicationInfo.loadLabel(manager).toString())
    }.distinctBy { it["package"] }.sortedBy { it["name"]?.lowercase() }

    fun signer(packageName: String): String {
        require(packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+"))) { "Invalid selected app" }
        val app = manager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
        require(app.enabled && app.flags and ApplicationInfo.FLAG_SYSTEM == 0 && packageName != context.packageName &&
            manager.getLaunchIntentForPackage(packageName) != null) { "Choose an installed app from the bank selector" }
        val info = manager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        val signers = checkNotNull(info.signingInfo) { "App signing identity unavailable" }.apkContentsSigners
        check(signers.isNotEmpty()) { "App signing identity unavailable" }
        return signers.map { signature -> MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
            .joinToString("") { "%02x".format(it) } }.sorted().joinToString(":")
    }
}

class BankTargetStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("ambient_bank_target", Context.MODE_PRIVATE)
    fun select(packageName: String) {
        val signer = InstalledBankApps(context).signer(packageName)
        check(prefs.edit().putString("package", packageName).putString("signer", signer).commit()) { "Could not save selected app" }
    }
    fun selected(): String? {
        val packageName = prefs.getString("package", null) ?: return null
        check(InstalledBankApps(context).signer(packageName) == prefs.getString("signer", null)) {
            "Selected app identity changed; select it again and save a new login profile"
        }
        return packageName
    }
    fun permits(packageName: String): Boolean = selected() == packageName
}
