package com.ouor.resetup

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Process
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.webkit.WebView
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SystemApp(val pkg: String, val label: String, val icon: Drawable, val enabled: Boolean, val removable: Boolean)

/**
 * The apps now serving as home, phone, messages and browser. Uses public calls because
 * `cmd role get-role-holders` only exists from Android 14. A role nobody was chosen for is left out.
 */
fun currentHandlers(context: Context): Map<String, String> {
    fun default(intent: Intent) = context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        ?.takeIf { it != "android" } // the chooser: nothing is set
    return listOfNotNull(
        default(HOME)?.let { "HOME" to it },
        default(Intent(Intent.ACTION_VIEW, Uri.parse("http://example.com")).addCategory(Intent.CATEGORY_BROWSABLE))?.let { "BROWSER" to it },
        context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage?.let { "DIALER" to it },
        Telephony.Sms.getDefaultSmsPackage(context)?.let { "SMS" to it },
    ).toMap()
}

private val HOME = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)

/** Apps that came with the phone: some can be uninstalled, the rest can only be turned off. */
class SystemApps(private val context: Context) {
    private val pm = context.packageManager
    private val prefs = context.getSharedPreferences("app", 0)
    private val user = Process.myUid() / 100_000

    /**
     * Removable apps are all listed, even those without an icon. For the others this follows the rule of
     * Android's own app info page (nothing signed as part of the system itself). Both leave out whatever currently serves as home, phone, messages, keyboard or WebView.
     */
    suspend fun list(): List<SystemApp> = withContext(Dispatchers.IO) {
        val needed = inUse()
        val launchable = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_DISABLED_COMPONENTS)
            .mapTo(HashSet()) { it.activityInfo.packageName }
        pm.getInstalledApplications(0).filter { it.packageName !in needed }
            .filter { it.removable || it.packageName in launchable && pm.checkSignatures("android", it.packageName) != PackageManager.SIGNATURE_MATCH }
            .map { SystemApp(it.packageName, it.loadLabel(pm).toString(), it.loadIcon(pm), it.enabled, it.removable) }
            .sortedBy { it.label.lowercase() }
    }

    suspend fun setEnabled(pkg: String, enabled: Boolean) {
        val r = Shell.run(if (enabled) "pm enable --user $user ${q(pkg)}" else "pm disable-user --user $user ${q(pkg)}")
        val now = runCatching { pm.getApplicationInfo(pkg, 0).enabled }.getOrDefault(false)
        if (now != enabled) throw Failure(if (r.ok && "Exception" !in r.text) "시스템이 거부했습니다" else explain(r))
    }

    suspend fun remove(pkg: String) {
        val r = Shell.run("pm uninstall --user $user ${q(pkg)}", 60)
        if (isInstalled(pkg)) throw Failure(if ("DEVICE_POLICY" in r.text || "DELETE_FAILED" in r.text) "시스템이 제거를 거부했습니다" else explain(r))
        prefs.edit { putStringSet(REMOVED, removed().toSet() + pkg) }
    }

    /** Apps removed here before and not installed again since. */
    fun removed(): List<String> = prefs.getStringSet(REMOVED, null).orEmpty().filterNot(::isInstalled).sorted()

    fun isRemovable(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0).removable }.getOrDefault(false)

    private fun isInstalled(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0) }.isSuccess

    private val ApplicationInfo.removable get() = flags and ApplicationInfo.FLAG_SYSTEM == 0

    suspend fun disabled(): List<String> = list().filter { !it.enabled && !it.removable }.map { it.pkg }

    suspend fun restoreRemoved(saved: List<String>): String? {
        val here = list().filter { it.removable }.associateBy { it.pkg }
        val failed = saved.filter { pkg -> pkg in here && runCatching { remove(pkg) }.onFailure { if (it is ShellLost) throw it }.isFailure }
        if (failed.isNotEmpty()) throw Failure("제거하지 못함: ${failed.joinToString { here.getValue(it).label }}")
        return null
    }

    suspend fun restoreDisabled(saved: List<String>): String? {
        val here = list().associateBy { it.pkg }
        val failed = saved.filter { pkg -> here[pkg]?.enabled == true && runCatching { setEnabled(pkg, false) }.onFailure { if (it is ShellLost) throw it }.isFailure }
        if (failed.isNotEmpty()) throw Failure("끄지 못함: ${failed.joinToString { here.getValue(it).label }}")
        val absent = saved.count { it !in here }
        return if (absent > 0) "이 기기에 없거나 사용 중인 앱 ${absent}개 제외" else null
    }

    private fun inUse(): Set<String> = buildSet {
        val current = currentHandlers(context) - "BROWSER"
        addAll(current.values)
        // Without a chosen home app any of them may be the only one that works.
        if ("HOME" !in current) pm.queryIntentActivities(HOME, 0).mapTo(this) { it.activityInfo.packageName }
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.let { add(it.substringBefore('/')) }
        WebView.getCurrentWebViewPackage()?.let { add(it.packageName) }
        add(Shell.PACKAGE)
        add(context.packageName)
        addAll(pm.getInstalledApplications(0).map { it.packageName }.filter { "cellbroadcast" in it }) // emergency alerts
    }

    private companion object { const val REMOVED = "removed" }
}
