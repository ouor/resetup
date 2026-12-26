package com.ouor.resetup

import android.app.WallpaperManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext

class Failure(message: String) : Exception(message)

class ApkSource(val name: String, val size: Long, val open: () -> InputStream)

class InstallOptions(val targetSdk: Int, val grantAll: Boolean = false)

class Engine(private val context: Context) {
    private val pm: PackageManager = context.packageManager
    val tree = Tree(context.contentResolver)
    private val prefs = context.getSharedPreferences("app", 0)
    val sounds = Sounds(context, tree)
    val systemApps = SystemApps(context)

    // ---- Installing ----

    suspend fun install(apks: List<ApkSource>, options: InstallOptions) {
        val flags = buildString {
            append("-r -t")
            if (options.grantAll) append(" -g")
            if (Build.VERSION.SDK_INT >= 34 && options.targetSdk < 24) append(" --bypass-low-target-sdk-block")
        }
        val created = Shell.run("pm install-create $flags --user current -S ${apks.sumOf { it.size }}")
        val session = Regex("""\[(\d+)]""").find(created.text)?.groupValues?.get(1) ?: throw Failure(explain(created))
        var committed = false
        try {
            apks.forEachIndexed { i, apk ->
                coroutineContext.ensureActive()
                val written = apk.open().use { Shell.feed("pm install-write -S ${apk.size} $session $i.apk -", it) }
                if (!written.ok || "Success" !in written.text) throw Failure(explain(written))
            }
            coroutineContext.ensureActive()
            // Past this point the system finishes on its own, so wait for the answer even if cancelled.
            val done = withContext(NonCancellable) { Shell.run("pm install-commit $session", 300) }
            if (!done.ok || "Success" !in done.text) throw Failure(explain(done))
            committed = true
        } finally {
            if (!committed) withContext(NonCancellable) { runCatching { Shell.run("pm install-abandon $session") } }
        }
    }

    /** Apps older than Android 6 otherwise open with a page asking to review permissions. */
    suspend fun skipReview(pkg: String) {
        val asked = runCatching { pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS).requestedPermissions }.getOrNull().orEmpty()
        if (asked.isNotEmpty()) Shell.run(asked.joinToString("; ") { "pm clear-permission-flags ${q(pkg)} ${q(it)} review-required >/dev/null 2>&1" })
    }

    /** Lifts Android's "restricted setting" lock on accessibility and notification access for one app. */
    suspend fun allowRestricted(pkg: String) {
        if (Build.VERSION.SDK_INT < 33) return
        val r = Shell.run("cmd appops set ${q(pkg)} ACCESS_RESTRICTED_SETTINGS allow")
        if (!r.ok || r.text.startsWith("Error")) throw Failure(explain(r))
    }

    /** Turns accessibility and notification access on, which Settings would otherwise make the user do by hand. */
    suspend fun enableAccess(pkg: String, accessibility: List<String>, listeners: List<String>) {
        if (accessibility.isEmpty() && listeners.isEmpty()) return
        runCatching { allowRestricted(pkg) } // absent on some systems; what matters is whether the access sticks below
        for (id in listeners) check(Shell.run("cmd notification allow_listener ${q(id)}"))
        if (accessibility.isNotEmpty()) {
            val merged = (components("enabled_accessibility_services") + accessibility).distinct().joinToString(":")
            check(Shell.run("settings put secure enabled_accessibility_services ${q(merged)} && settings put secure accessibility_enabled 1"))
        }
        delay(500)
        if (!components("enabled_accessibility_services").containsAll(accessibility)) throw Failure("접근성은 시스템이 거부했습니다")
        if (!components("enabled_notification_listeners").containsAll(listeners)) throw Failure("알림 접근은 시스템이 거부했습니다")
    }

    suspend fun allowOps(pkg: String, ops: List<String>) {
        for (op in ops) check(Shell.run("cmd appops set ${q(pkg)} $op allow"))
    }

    suspend fun exemptFromBattery(pkg: String) { Shell.run("cmd deviceidle whitelist ${q("+$pkg")}") }

    /** Skips the scan of shell installs for the duration of [block] only, then puts the old value back. */
    suspend fun <T> withoutScan(skip: Boolean, block: suspend () -> T): T {
        if (!skip) return block()
        val key = "verifier_verify_adb_installs"
        restoreScan() // a value left over from an interrupted install would otherwise be taken for the original
        val before = Shell.run("settings get global $key").also(::check).text
        prefs.edit(commit = true) { putString(SCAN, before) }
        try {
            check(Shell.run("settings put global $key 0"))
            return block()
        } finally {
            // On failure the value stays stored, and the next connection puts it back.
            withContext(NonCancellable) { runCatching { restoreScan() } }
        }
    }

    val scanStillOff get() = prefs.contains(SCAN)

    /** Puts the scan setting back if an install that skipped it could not. */
    suspend fun restoreScan() {
        val before = prefs.getString(SCAN, null) ?: return
        val key = "verifier_verify_adb_installs"
        check(Shell.run(if (before == "null" || before.isEmpty()) "settings delete global $key" else "settings put global $key ${q(before)}"))
        prefs.edit { remove(SCAN) }
    }

    fun installedVersion(pkg: String): Long? = runCatching { pm.getPackageInfo(pkg, 0).code }.getOrNull()

    private fun check(r: Output) { if (!r.ok || r.text.contains("Exception")) throw Failure(explain(r)) }

    suspend fun grantWirelessTile() {
        if (!WirelessTile.granted(context)) Shell.run("pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS")
    }

    // ---- Saving ----

    suspend fun save(root: Uri, groups: Map<String, Group>, progress: (Float, String) -> Unit) = withContext(Dispatchers.IO) {
        progress(0f, "기기 정보")
        val packages = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS)
            .filter { it.applicationInfo!!.flags and ApplicationInfo.FLAG_SYSTEM == 0 && it.packageName != context.packageName && it.packageName != Shell.PACKAGE }
            .sortedBy { it.applicationInfo!!.loadLabel(pm).toString().lowercase() }

        val missing = ArrayList<String>()
        suspend fun read(what: String, command: String): String {
            val r = Shell.run(command)
            if (r.ok && "Exception" !in r.text) return r.text
            missing += what
            return ""
        }
        val (values, unread) = parseSettings(Shell.run(READ_SETTINGS).text)
        val settings = LinkedHashMap(values)
        if (unread.isNotEmpty()) missing += "설정 ${unread.size}개"
        read("어두운 테마", "cmd uimode night").substringAfter("Night mode: ", "").takeIf { it in setOf("yes", "no", "auto") }?.let { settings[NIGHT] = it }

        val tiles = read("상태 표시줄 타일", "settings get secure sysui_qs_tiles").split(',').filter { it.isNotBlank() && it != "null" }
        val assistant = read("기본 도우미 앱", "settings get secure assistant").substringBefore('/', "")
        val roles = currentHandlers(context) + listOfNotNull(("ASSISTANT" to assistant).takeIf { assistant.isNotEmpty() })
        val keyboards = read("키보드 목록", "ime list -s").lines().filter { "/" in it }
        val keyboard = read("기본 키보드", "settings get secure default_input_method").takeIf { "/" in it }.orEmpty()
        val accessibility = read("접근성", "settings get secure enabled_accessibility_services").split(':').filter { "/" in it }
        val listeners = read("알림 접근", "settings get secure enabled_notification_listeners").split(':').filter { "/" in it }
        val exempt = read("배터리 최적화 제외", "cmd deviceidle whitelist").lines().filter { it.startsWith("user,") }.map { it.split(',')[1] }.toSet()

        // Left behind if the app was killed in the middle of an earlier save.
        tree.list(root).filter { it.isDir && isUnfinishedSave(tree.list(it.uri).map(Doc::name)) }.forEach { tree.delete(it.uri) }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        val dir = tree.mkdir(root, "${Build.MODEL.replace(Regex("[^A-Za-z0-9_-]"), "_")}-$stamp")
        try {
            val mark = tree.create(dir, UNFINISHED)
            val wallpapers = saveWallpapers(dir, missing)
            val savedSounds = sounds.save(dir, missing)
            val disabled = systemApps.disabled()
            val total = packages.sumOf { p -> p.apks().sumOf { it.length() } }.coerceAtLeast(1)
            var copied = 0L
            val apps = packages.map { p ->
                val info = p.applicationInfo!!
                val label = info.loadLabel(pm).toString()
                val files = p.apks().mapIndexed { i, apk ->
                    val name = "${p.packageName}__$i.apk"
                    apk.inputStream().use { input ->
                        tree.write(tree.create(dir, name)).use { out ->
                            val buffer = ByteArray(1 shl 18)
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                copied += n
                                progress(copied.toFloat() / total, label)
                            }
                        }
                    }
                    ApkFile(name, apk.length())
                }
                runCatching {
                    tree.write(tree.create(dir, "${p.packageName}.png")).use { info.loadIcon(pm).toBitmap(144, 144).compress(Bitmap.CompressFormat.PNG, 100, it) }
                }
                AppEntry(
                    p.packageName, label, p.code, p.versionName.orEmpty(), info.targetSdkVersion, files, p.grantedPermissions(),
                    parseOps(read("$label 특별 권한", "cmd appops get ${q(p.packageName)}")),
                    accessibility.filter { it.startsWith(p.packageName + "/") }, listeners.filter { it.startsWith(p.packageName + "/") },
                    p.packageName in exempt, groups[p.packageName] ?: Group.Rest,
                )
            }
            val snapshot = Snapshot("${Build.MANUFACTURER} ${Build.MODEL}", Build.VERSION.RELEASE, System.currentTimeMillis(), apps, tiles, settings, roles, keyboards, keyboard, wallpapers, savedSounds, disabled, systemApps.removed(), missing)
            tree.write(tree.create(dir, INDEX)).use { it.write(snapshot.toJson().toByteArray()) }
            tree.delete(mark)
        } catch (e: Throwable) {
            tree.delete(dir) // half a snapshot is worse than none
            throw e
        }
        // The snapshot is complete by now, so a failure here must not take it away.
        try { saveStarters(root) } catch (e: IOException) { throw Failure("상태는 저장했지만 1-resetup.apk와 2-shizuku.apk를 넣지 못했습니다: ${e.message}") }
    }

    /** This app and Shizuku next to the snapshots, so a wiped phone can start from the same USB stick. */
    private fun saveStarters(root: Uri) {
        val existing = tree.list(root).associateBy { it.name }
        listOf(context.packageName to "1-resetup.apk", Shell.PACKAGE to "2-shizuku.apk").forEach { (pkg, name) ->
            val source = runCatching { File(pm.getApplicationInfo(pkg, 0).sourceDir) }.getOrNull() ?: return@forEach
            if (existing[name]?.size == source.length()) return@forEach
            source.inputStream().use { input -> tree.write(existing[name]?.uri ?: tree.create(root, name)).use { input.copyTo(it) } }
        }
    }

    private suspend fun components(key: String) = Shell.run("settings get secure $key").text.split(':').filter { "/" in it }

    private suspend fun saveWallpapers(dir: Uri, missing: MutableList<String>): List<String> = WALLPAPERS.filter { (name, which) ->
        val image = try { Shell.wallpaper(which) } catch (e: ShellLost) { throw e } catch (_: Exception) { missing += if (which == WallpaperManager.FLAG_LOCK) "잠금 화면 배경" else "배경화면"; null }
        image?.use { input -> tree.write(tree.create(dir, name)).use { input.copyTo(it) } } != null
    }.keys.toList()

    fun saveGroups(dir: Uri, groups: Map<String, Group>) {
        val file = tree.list(dir).find { it.name == GROUPS }?.uri ?: tree.create(dir, GROUPS)
        tree.write(file).use { it.write(groupsJson(groups).toByteArray()) }
    }

    // ---- Restoring. Each returns a note for the user, or null when there is nothing to add. ----

    suspend fun restoreApp(app: AppEntry, files: Map<String, Doc>): String? {
        val notes = ArrayList<String>()
        val current = installedVersion(app.pkg)
        if (current != null && current >= app.versionCode) {
            notes += "이미 설치됨"
        } else {
            val apks = app.files.map { f ->
                val doc = files[f.name] ?: throw Failure("저장된 APK가 없습니다")
                if (doc.size != f.size) throw Failure("저장된 APK가 손상되었습니다")
                ApkSource(f.name, f.size) { tree.read(doc.uri) }
            }
            install(apks, InstallOptions(app.targetSdk))
            if (installedVersion(app.pkg) == null) throw Failure("저장된 정보와 다른 앱이 설치되었습니다")
        }
        if (app.targetSdk < 23) skipReview(app.pkg)
        val pkg = q(app.pkg)
        val commands = app.permissions.map { "pm grant $pkg ${q(it)}" } +
            app.ops.filter { it in OPS }.map { "cmd appops set $pkg $it allow" } +
            listOfNotNull("cmd deviceidle whitelist ${q("+" + app.pkg)}".takeIf { app.batteryExempt })
        if (commands.isNotEmpty()) {
            val r = Shell.run(commands.joinToString("; ") { "$it >/dev/null 2>&1 || echo FAILED" }, 30 + commands.size * 3)
            val failed = refusedGrants(r)
            if (failed > 0) notes += "권한 ${failed}개는 허용되지 않음"
        }
        enableAccess(app.pkg, app.accessibility, app.listeners)
        return notes.joinToString(", ").ifEmpty { null }
    }

    suspend fun restoreTiles(saved: List<String>): String? {
        val own = WirelessTile.spec(context)
        val tiles = (if (own in saved) saved else listOf(own) + saved).filter { t -> tilePackage(t)?.let { installedVersion(it) != null } ?: true }
        if (tiles.isEmpty()) throw Failure("넣을 수 있는 타일이 없습니다")
        val value = tiles.joinToString(",")
        // Android 15 undoes direct edits of the setting, older versions lack set-tiles, so try both and look at the result.
        for (command in listOf("cmd statusbar set-tiles ${q(value)}", "settings put secure sysui_qs_tiles ${q(value)}")) {
            Shell.run(command)
            repeat(6) {
                delay(500)
                if (Shell.run("settings get secure sysui_qs_tiles").text == value) {
                    delay(700) // make sure the system does not put its own list back
                    if (Shell.run("settings get secure sysui_qs_tiles").text == value) {
                        val dropped = saved.count { it !in tiles }
                        return if (dropped > 0) "설치되지 않은 앱의 타일 ${dropped}개 제외" else null
                    }
                }
            }
        }
        throw Failure(if (tiles.size < 6) "타일이 너무 적어 시스템이 거부했습니다" else "시스템이 타일 변경을 되돌렸습니다")
    }

    suspend fun restoreSettings(saved: Map<String, String>): String? {
        var failed = 0
        var reason: String? = null
        for ((key, value) in saved) {
            val command = when (key) {
                NIGHT -> "cmd uimode night ${q(value)}"
                "secure/navigation_mode" -> {
                    val overlay = mapOf("0" to "threebutton", "1" to "twobutton", "2" to "gestural")[value] ?: continue
                    "cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.$overlay"
                }
                in SETTINGS -> "settings put ${key.replace('/', ' ')} ${q(value)}"
                else -> continue
            }
            val r = Shell.run(command)
            if (!r.ok || "Exception" in r.text) { failed++; reason = explain(r) }
        }
        if (failed > 0) throw Failure("${failed}개 실패: $reason")
        return null
    }

    suspend fun restoreDefaults(snapshot: Snapshot): String? {
        val missing = ArrayList<String>()
        for ((role, pkg) in snapshot.roles) {
            if (role !in ROLES) continue
            if (installedVersion(pkg) == null || !Shell.run("cmd role add-role-holder android.app.role.$role ${q(pkg)}").ok) missing += pkg
        }
        for (id in snapshot.keyboards) if (installedVersion(id.substringBefore('/')) != null) Shell.run("ime enable ${q(id)}")
        if (snapshot.keyboard.isNotEmpty()) {
            if (installedVersion(snapshot.keyboard.substringBefore('/')) == null) missing += snapshot.keyboard.substringBefore('/')
            else check(Shell.run("ime set ${q(snapshot.keyboard)}"))
        }
        return if (missing.isEmpty()) null else "지정하지 못함: ${missing.joinToString()}"
    }

    suspend fun restoreWallpaper(saved: List<String>, files: Map<String, Doc>): String? = withContext(Dispatchers.IO) {
        val manager = WallpaperManager.getInstance(context)
        for (name in saved) {
            var which = WALLPAPERS[name] ?: continue
            if (saved.size == 1) which = WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
            val doc = files[name] ?: throw Failure("저장된 배경화면이 없습니다")
            tree.read(doc.uri).use { if (manager.setStream(it, null, true, which) == 0) throw IOException("배경화면을 바꿀 수 없습니다") }
        }
        null
    }

    private fun PackageInfo.apks() = listOf(File(applicationInfo!!.sourceDir)) + applicationInfo!!.splitSourceDirs.orEmpty().map(::File)

    private fun PackageInfo.grantedPermissions() = requestedPermissions.orEmpty().filterIndexed { i, name ->
        requestedPermissionsFlags!![i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 && runCatching {
            @Suppress("DEPRECATION")
            pm.getPermissionInfo(name, 0).let { it.protectionLevel and PermissionInfo.PROTECTION_MASK_BASE == PermissionInfo.PROTECTION_DANGEROUS || it.protectionLevel and PermissionInfo.PROTECTION_FLAG_DEVELOPMENT != 0 }
        }.getOrDefault(false)
    }

    companion object {
        private const val SCAN = "scan_before"
        val WALLPAPERS = linkedMapOf("wallpaper-home" to WallpaperManager.FLAG_SYSTEM, "wallpaper-lock" to WallpaperManager.FLAG_LOCK)
    }
}

@Suppress("DEPRECATION")
val PackageInfo.code: Long get() = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

fun Throwable.userMessage(): String {
    if (this is CancellationException) throw this
    return message?.takeIf { this is Failure || this is IOException || this is IllegalArgumentException } ?: "예상하지 못한 오류: $this"
}
