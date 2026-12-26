package com.ouor.resetup

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Shell.init(this)
    }
}

class Saved(val dir: Uri, val snapshot: Snapshot, val files: Map<String, Doc>)

enum class Status { Waiting, Running, Done, Failed }

class Choice(var wallpaper: Boolean, var sounds: Boolean, var tiles: Boolean, var settings: Boolean, var defaults: Boolean, var disabled: Boolean, var removed: Boolean)

class Step(val label: String, val icon: Uri?, val drawable: android.graphics.drawable.Drawable? = null, val run: suspend () -> String?) {
    var status by mutableStateOf(Status.Waiting)
    var note by mutableStateOf<String?>(null)
}

class PickedApk(val files: List<File>, val pkg: String, val label: String, val version: String, val targetSdk: Int, val installed: String?, val icon: android.graphics.drawable.Drawable?,
    val accessibility: List<String>, val listeners: List<String>, val battery: Boolean, val ops: List<String>,
)

sealed interface Screen {
    data object Home : Screen
    class Detail(val saved: Saved) : Screen
    data object Progress : Screen
    data object SystemApps : Screen
}

/** App-wide state. Lives in the process, so rotation or leaving the screen does not interrupt a restore. */
object Store {
    private lateinit var app: Application
    lateinit var engine: Engine private set
    private val prefs by lazy { app.getSharedPreferences("app", 0) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> error = e.toString() })

    var screen by mutableStateOf<Screen>(Screen.Home)
    var folder by mutableStateOf<Uri?>(null); private set
    var saves by mutableStateOf<List<Saved>?>(null); private set
    var saving by mutableStateOf<Pair<Float, String>?>(null); private set
    var apk by mutableStateOf<PickedApk?>(null)
    var installing by mutableStateOf(false); private set
    var installResult by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)
    val steps = mutableStateListOf<Step>()
    var running by mutableStateOf(false); private set
    private var job: Job? = null

    fun init(app: Application) {
        this.app = app
        engine = Engine(app)
        folder = prefs.getString("folder", null)?.toUri()
        reload()
        scope.launch { Shell.state.collect { if (it == Shell.State.Ready) runCatching { engine.grantWirelessTile() } } }
    }

    fun chooseFolder(uri: Uri) {
        runCatching { app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            .onFailure { error = "이 폴더에는 저장할 수 없습니다"; return }
        prefs.edit { putString("folder", uri.toString()) }
        folder = uri
        reload()
    }

    fun reload() {
        val root = folder ?: return
        scope.launch {
            saves = try {
                withContext(Dispatchers.IO) {
                    val tree = engine.tree
                    tree.list(tree.root(root)).filter { it.isDir }.mapNotNull { d ->
                        runCatching {
                            val files = tree.list(d.uri).associateBy { it.name }
                            files[INDEX]?.let { index -> Saved(d.uri, Snapshot.parse(tree.read(index.uri).use { it.reader().readText() }), files) }
                        }.getOrNull()
                    }.sortedByDescending { it.snapshot.time }
                }
            } catch (e: Exception) {
                error = "저장 폴더를 열 수 없습니다. SD카드나 USB가 연결되어 있는지 확인하세요"
                emptyList()
            }
        }
    }

    fun save() {
        val root = folder ?: return
        if (saving != null) return
        saving = 0f to ""
        job = scope.launch {
            try {
                val groups = saves?.firstOrNull()?.snapshot?.apps.orEmpty().associate { it.pkg to it.group }
                engine.save(engine.tree.root(root), groups) { p, label -> scope.launch { if (saving != null) saving = p to label } }
                reload()
            } catch (e: Exception) {
                error = e.userMessage()
            } finally {
                saving = null
            }
        }
    }

    fun delete(saved: Saved) {
        scope.launch {
            if (!withContext(Dispatchers.IO) { engine.tree.delete(saved.dir) }) error = "삭제하지 못했습니다"
            screen = Screen.Home
            reload()
        }
    }

    fun setGroups(saved: Saved, groups: Map<String, Group>) {
        val changed = saved.snapshot.copy(apps = saved.snapshot.apps.map { it.copy(group = groups[it.pkg] ?: it.group) })
        scope.launch {
            try {
                withContext(Dispatchers.IO) { engine.write(saved.dir, changed) }
                reload()
            } catch (e: Exception) {
                error = "묶음을 저장하지 못했습니다: ${e.userMessage()}"
            }
        }
    }

    fun restore(saved: Saved, apps: List<AppEntry>, choice: Choice) {
        val s = saved.snapshot
        steps.clear()
        // First, to free space for what follows.
        if (choice.removed) steps += Step("선탑재 앱 제거", null) { engine.systemApps.restoreRemoved(s.removed - apps.map { it.pkg }.toSet()) }
        apps.mapTo(steps) { a -> Step(a.label, saved.files["${a.pkg}.png"]?.uri) { engine.restoreApp(a, saved.files) } }
        // After the apps: tiles, keyboards and default apps may belong to them.
        if (choice.settings) steps += Step("설정", null) { engine.restoreSettings(s.settings) }
        if (choice.defaults) steps += Step("기본 실행 앱과 키보드", null) { engine.restoreDefaults(s) }
        // After the defaults, so an app that has just been replaced can be turned off.
        if (choice.disabled) steps += Step("기본 앱 끄기", null) { engine.systemApps.restoreDisabled(s.disabled) }
        if (choice.sounds) steps += Step("벨소리·알림음·알람음", null) { engine.sounds.restore(s.sounds, saved.files) }
        if (choice.tiles) steps += Step("상태 표시줄 타일", null) { engine.restoreTiles(s.tiles) }
        if (choice.wallpaper) steps += Step("배경화면", null) { engine.restoreWallpaper(s.wallpapers, saved.files) }
        screen = Screen.Progress
        runSteps()
    }

    fun cleanUp(apps: List<SystemApp>) {
        steps.clear()
        apps.mapTo(steps) { a -> Step(a.label, null, a.icon) {
            if (a.removable) { engine.systemApps.remove(a.pkg); "제거함" } else { engine.systemApps.setEnabled(a.pkg, false); "껐음" }
        } }
        screen = Screen.Progress
        runSteps()
    }

    fun runSteps() {
        if (running) return
        running = true
        steps.filter { it.status == Status.Failed }.forEach { it.status = Status.Waiting; it.note = null }
        job = scope.launch {
            try {
                for (step in steps.filter { it.status == Status.Waiting }) {
                    step.status = Status.Running
                    try {
                        step.note = step.run()
                        step.status = Status.Done
                    } catch (e: Exception) {
                        step.status = Status.Failed
                        step.note = if (e is kotlinx.coroutines.CancellationException) "중단함" else e.userMessage()
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        if (e is ShellLost) break // nothing after this can work either
                    }
                }
            } finally {
                steps.filter { it.status == Status.Waiting }.forEach { it.status = Status.Failed; it.note = "실행하지 않음" }
                running = false
            }
        }
    }

    fun stop() { job?.cancel() }

    fun openApks(uris: List<Uri>) {
        if (uris.isEmpty() || installing) return
        scope.launch {
            try {
                apk = withContext(Dispatchers.IO) { copyAndRead(uris) }
                installResult = null
            } catch (e: Exception) {
                error = e.userMessage()
            }
        }
    }

    private fun copyAndRead(uris: List<Uri>): PickedApk {
        val dir = File(app.cacheDir, "apk").apply { deleteRecursively(); mkdirs() }
        val files = uris.mapIndexed { i, uri -> File(dir, "$i.apk").also { f -> engine.tree.read(uri).use { input -> f.outputStream().use { input.copyTo(it) } } } }
        val pm = app.packageManager
        // Of a split set only the base APK can be read on its own.
        val info = files.firstNotNullOfOrNull { f -> pm.getPackageArchiveInfo(f.path, PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS)?.also { it.applicationInfo?.apply { sourceDir = f.path; publicSourceDir = f.path } } }
            ?: throw Failure("읽을 수 없는 APK입니다")
        val ai = info.applicationInfo!!
        fun services(permission: String) = info.services.orEmpty().filter { it.permission == permission }.map { "${info.packageName}/${it.name}" }
        return PickedApk(
            files, info.packageName, ai.loadLabel(pm).toString(), info.versionName.orEmpty(), ai.targetSdkVersion,
            runCatching { pm.getPackageInfo(info.packageName, 0).versionName.orEmpty() }.getOrNull(), runCatching { ai.loadIcon(pm) }.getOrNull(),
            services(Manifest.permission.BIND_ACCESSIBILITY_SERVICE), services(Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE),
            Manifest.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS in info.requestedPermissions.orEmpty(),
            requestedOps(info.requestedPermissions.orEmpty().toList()),
        )
    }

    fun installApk(grantAll: Boolean, special: Boolean, access: Boolean, battery: Boolean, skipScan: Boolean) {
        val a = apk ?: return
        if (installing) return
        installing = true
        installResult = null
        scope.launch {
            installResult = try {
                engine.withoutScan(skipScan) {
                    engine.install(a.files.map { f -> ApkSource(f.name, f.length()) { f.inputStream() } }, InstallOptions(a.targetSdk, grantAll))
                }
                if (a.targetSdk < 23) engine.skipReview(a.pkg)
                if (special) engine.allowOps(a.pkg, a.ops)
                if (battery && a.battery) engine.exemptFromBattery(a.pkg)
                if (access) engine.enableAccess(a.pkg, a.accessibility, a.listeners)
                ""
            } catch (e: Exception) {
                e.userMessage()
            } finally {
                installing = false
            }
        }
    }

    fun launchIntent(pkg: String): Intent? = app.packageManager.getLaunchIntentForPackage(pkg)
}
