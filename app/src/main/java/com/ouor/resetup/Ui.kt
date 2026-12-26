package com.ouor.resetup

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Light = lightColorScheme(
    primary = Color(0xFF0B5C46), onPrimary = Color.White, primaryContainer = Color(0xFFCFE6DB), onPrimaryContainer = Color(0xFF06382A),
    secondary = Color(0xFF8A5A00), secondaryContainer = Color(0xFFF7E0B2), onSecondaryContainer = Color(0xFF4A3000),
    background = Color(0xFFF5F3EC), onBackground = Color(0xFF1B1E1B), surface = Color(0xFFF5F3EC), onSurface = Color(0xFF1B1E1B),
    surfaceContainer = Color(0xFFFFFEFA), surfaceContainerHigh = Color(0xFFFFFEFA), surfaceContainerHighest = Color(0xFFE8E5DB), surfaceContainerLow = Color(0xFFFFFEFA),
    surfaceVariant = Color(0xFFE8E5DB), onSurfaceVariant = Color(0xFF5B5F58), outline = Color(0xFF8B8E85), outlineVariant = Color(0xFFDAD7CB),
    error = Color(0xFFB3352B), errorContainer = Color(0xFFF8DAD5), onErrorContainer = Color(0xFF601410),
)
private val Dark = darkColorScheme(
    primary = Color(0xFF84D3B3), onPrimary = Color(0xFF00382A), primaryContainer = Color(0xFF1B4D3D), onPrimaryContainer = Color(0xFFCFE6DB),
    secondary = Color(0xFFF2B84B), secondaryContainer = Color(0xFF503A0C), onSecondaryContainer = Color(0xFFF7E0B2),
    background = Color(0xFF121512), onBackground = Color(0xFFE4E4DC), surface = Color(0xFF121512), onSurface = Color(0xFFE4E4DC),
    surfaceContainer = Color(0xFF1C201D), surfaceContainerHigh = Color(0xFF232824), surfaceContainerHighest = Color(0xFF2D332E), surfaceContainerLow = Color(0xFF1C201D),
    surfaceVariant = Color(0xFF2D332E), onSurfaceVariant = Color(0xFFA9ADA4), outline = Color(0xFF7D8279), outlineVariant = Color(0xFF323832),
    error = Color(0xFFF2A49B), errorContainer = Color(0xFF5C221D), onErrorContainer = Color(0xFFF8DAD5),
)

@Composable
fun Theme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) Dark else Light,
    shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(18.dp)),
    content = content,
)

private val Edge = 20.dp

@Composable
fun Root() {
    val shell by Shell.state.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    Store.error?.let { message ->
        LaunchedEffect(message) {
            snackbar.showSnackbar(message, withDismissAction = true, duration = SnackbarDuration.Long)
            Store.error = null
        }
    }
    val view = LocalView.current
    val busy = Store.running || Store.saving != null
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (val screen = Store.screen) {
            Screen.Home -> Home(shell)
            is Screen.Detail -> key(screen.saved.dir) { Detail(screen.saved, shell) }
            Screen.Progress -> Progress()
            Screen.SystemApps -> SystemAppsScreen(shell)
        }
        Box(contentAlignment = Alignment.BottomCenter) { SnackbarHost(snackbar, Modifier.navigationBarsPadding().padding(bottom = 88.dp)) }
    }
    Store.apk?.let { ApkSheet(it, shell) }
}

@Composable
private fun Page(title: String, back: (() -> Unit)?, actions: @Composable RowScope.() -> Unit = {}, bottom: @Composable RowScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (back != null) BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(start = if (back != null) 8.dp else Edge, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) IconButton(back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "뒤로") }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
        Column(Modifier.weight(1f), content = content)
        Row(Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), content = bottom)
    }
}

@Composable
private fun RowScope.BigButton(text: String, enabled: Boolean = true, primary: Boolean = true, onClick: () -> Unit) {
    val modifier = Modifier.weight(1f).height(54.dp)
    val shape = MaterialTheme.shapes.medium
    if (primary) Button(onClick, modifier, enabled, shape) { Text(text, style = MaterialTheme.typography.titleMedium) }
    else FilledTonalButton(onClick, modifier, enabled, shape, ButtonDefaults.filledTonalButtonColors(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface)) {
        Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

// ---- Home ----

@Composable
private fun Home(shell: Shell.State) {
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(Store::chooseFolder) }
    val pickApk = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { Store.openApks(it) }
    val saving = Store.saving
    Page(
        "리셋업", null,
        actions = {
            TextButton({ Store.screen = Screen.SystemApps }, enabled = saving == null && shell == Shell.State.Ready) { Text("기본 앱 정리") }
            if (Store.folder != null) TextButton({ pickFolder.launch(Store.folder) }, enabled = saving == null) { Text("폴더 변경") }
        },
        bottom = {
            BigButton("APK 설치", saving == null, primary = false) { pickApk.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }
            if (saving == null) BigButton("지금 상태 저장", Store.folder != null && shell == Shell.State.Ready) { Store.save() }
            else BigButton("중단") { Store.stop() }
        },
    ) {
        if (shell != Shell.State.Ready) ShellCard(shell)
        if (saving != null) SavingCard(saving)
        val saves = Store.saves
        when {
            Store.folder == null -> Center {
                Button({ pickFolder.launch(null) }, shape = MaterialTheme.shapes.medium) { Text("저장 폴더 선택") }
                Text("SD카드나 USB 메모리", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            saves == null -> Center { CircularProgressIndicator() }
            saves.isEmpty() && saving == null -> Center { Text("저장된 상태 없음", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else -> LazyColumn(contentPadding = PaddingValues(Edge, 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(saves, { it.dir.toString() }) { SaveCard(it, saving == null) }
            }
        }
    }
}

@Composable
private fun ColumnScope.Center(content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxWidth().weight(1f), Arrangement.spacedBy(8.dp, Alignment.CenterVertically), Alignment.CenterHorizontally, content)

@Composable
private fun ShellCard(state: Shell.State) {
    val context = LocalContext.current
    fun open(intent: Intent?) { runCatching { context.startActivity(intent!!) }.onFailure { Store.error = "열 수 없습니다" } }
    val openShizuku = { open(context.packageManager.getLaunchIntentForPackage(Shell.PACKAGE)) }
    val (text, action, onClick) = when (state) {
        Shell.State.NotInstalled -> Triple("Shizuku가 설치되어 있지 않습니다", "받기") { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/RikkaApps/Shizuku/releases/latest"))) }
        Shell.State.NotRunning -> Triple("Shizuku가 꺼져 있습니다", "열기", openShizuku)
        Shell.State.NoPermission -> Triple("Shizuku 사용 권한이 필요합니다", "허용") { if (!Shell.requestPermission()) openShizuku() }
        else -> Triple("Shizuku에 연결하는 중", null) {}
    }
    Row(
        Modifier.padding(Edge, 4.dp).fillMaxWidth().clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.secondaryContainer).padding(start = 16.dp, end = 8.dp).heightIn(min = 60.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSecondaryContainer)
        if (action != null) TextButton(onClick) { Text(action, color = MaterialTheme.colorScheme.onSecondaryContainer, fontWeight = FontWeight.Bold) }
    }
}

@Composable
private fun SavingCard(progress: Pair<Float, String>) = Column(
    Modifier.padding(Edge, 8.dp).fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.primaryContainer).padding(18.dp),
    Arrangement.spacedBy(12.dp),
) {
    Row {
        Text(progress.second, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onPrimaryContainer)
        Text("${(progress.first * 100).toInt()}%", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
    }
    LinearProgressIndicator({ progress.first }, Modifier.fillMaxWidth(), trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {})
}

@Composable
private fun SaveCard(saved: Saved, enabled: Boolean) {
    val s = saved.snapshot
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainer).clickable(enabled) { Store.screen = Screen.Detail(saved) }.padding(18.dp),
        Arrangement.spacedBy(4.dp),
    ) {
        Text(DateUtils.formatDateTime(context, s.time, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text("${s.device} · Android ${s.android}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            s.apps.take(6).forEach { AppIcon(saved.files["${it.pkg}.png"]?.uri, 32.dp) }
            Spacer(Modifier.weight(1f))
            Text("앱 ${s.apps.size}개 · ${Formatter.formatShortFileSize(context, s.apps.sumOf { it.size })}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// ---- Snapshot ----

private enum class Preset(val label: String, val groups: Set<Group>) {
    Minimum("기본", setOf(Group.Base)), Offline("+ 오프라인", setOf(Group.Base, Group.Offline)), Full("전체", Group.entries.toSet())
}

@Composable
private fun Detail(saved: Saved, shell: Shell.State) {
    val s = saved.snapshot
    val groups = remember { mutableStateMapOf<String, Group>().apply { s.apps.forEach { put(it.pkg, it.group) } } }
    val checked = remember { mutableStateMapOf<String, Boolean>() }
    // Two presets can pick the same apps, so remember which one was pressed.
    var chosen by remember { mutableStateOf(if (s.apps.any { it.group == Group.Base }) Preset.Minimum else Preset.Full) }
    fun apply(preset: Preset) {
        chosen = preset
        s.apps.forEach { checked[it.pkg] = groups[it.pkg] in preset.groups }
    }
    val ordered = remember { s.apps.sortedBy { it.group } }
    fun matches(preset: Preset) = s.apps.all { (checked[it.pkg] == true) == (groups[it.pkg] in preset.groups) }
    remember { apply(chosen) }
    var wallpaper by remember { mutableStateOf(s.wallpapers.isNotEmpty()) }
    var tiles by remember { mutableStateOf(s.tiles.isNotEmpty()) }
    var settings by remember { mutableStateOf(s.settings.isNotEmpty()) }
    var defaults by remember { mutableStateOf(true) }
    var sounds by remember { mutableStateOf(s.sounds.isNotEmpty()) }
    var disabled by remember { mutableStateOf(s.disabled.isNotEmpty()) }
    // Only what this phone still has; on another phone there may be nothing to remove.
    val unwanted = remember { s.removed.filter(Store.engine.systemApps::isRemovable) }
    var removed by remember { mutableStateOf(unwanted.isNotEmpty()) }
    var confirming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val leave = {
        if (s.apps.any { groups[it.pkg] != it.group }) Store.setGroups(saved, groups.toMap())
        Store.screen = Screen.Home
    }
    val selected = s.apps.filter { checked[it.pkg] == true }
    fun start() {
        if (s.apps.any { groups[it.pkg] != it.group }) Store.setGroups(saved, groups.toMap())
        Store.restore(saved, selected, Choice(wallpaper, sounds, tiles, settings, defaults, disabled, removed))
    }
    val context = LocalContext.current
    Page(
        s.device, leave,
        actions = { IconButton({ deleting = true }) { Icon(Icons.Default.Delete, "삭제") } },
        bottom = {
            BigButton("복원", shell == Shell.State.Ready && (selected.isNotEmpty() || wallpaper || sounds || tiles || settings || defaults || disabled || removed)) {
                if (removed) confirming = true else start()
            }
        },
    ) {
        if (shell != Shell.State.Ready) ShellCard(shell)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(Edge, 4.dp)) {
            Preset.entries.forEachIndexed { i, p ->
                SegmentedButton(
                    p == chosen && matches(p), { apply(p) }, SegmentedButtonDefaults.itemShape(i, Preset.entries.size, MaterialTheme.shapes.medium), icon = {},
                    colors = SegmentedButtonDefaults.colors(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer),
                ) { Text(p.label) }
            }
        }
        LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            if (s.wallpapers.isNotEmpty()) item { ToggleRow("배경화면", null, wallpaper) { wallpaper = it } }
            if (s.sounds.isNotEmpty()) item { ToggleRow("벨소리·알림음·알람음", null, sounds) { sounds = it } }
            if (s.tiles.isNotEmpty()) item { ToggleRow("상태 표시줄 타일", "${s.tiles.size}개", tiles) { tiles = it } }
            if (s.settings.isNotEmpty()) item { ToggleRow("설정", "${s.settings.size}개", settings) { settings = it } }
            item { ToggleRow("기본 실행 앱과 키보드", null, defaults) { defaults = it } }
            if (s.disabled.isNotEmpty()) item { ToggleRow("기본 앱 끄기", "${s.disabled.size}개", disabled) { disabled = it } }
            if (unwanted.isNotEmpty()) item { ToggleRow("선탑재 앱 제거", "${unwanted.size}개", removed) { removed = it } }
            item {
                Row(Modifier.fillMaxWidth().padding(Edge, 20.dp, Edge, 6.dp)) {
                    Text("앱 ${selected.size} / ${s.apps.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(Formatter.formatShortFileSize(context, selected.sumOf { it.size }), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(ordered, { it.pkg }) { app ->
                Row(
                    Modifier.fillMaxWidth().toggleable(checked[app.pkg] == true, role = Role.Checkbox) { checked[app.pkg] = it }.padding(start = Edge, end = 12.dp).height(64.dp),
                    Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                ) {
                    AppIcon(saved.files["${app.pkg}.png"]?.uri, 40.dp)
                    Column(Modifier.weight(1f)) {
                        Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Formatter.formatShortFileSize(context, app.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    GroupTag(groups.getValue(app.pkg)) { g ->
                        val was = chosen.takeIf(::matches)
                        groups[app.pkg] = g
                        was?.let(::apply) // keep the chosen preset meaning what it says
                    }
                    Checkbox(checked[app.pkg] == true, null)
                }
            }
        }
    }
    if (confirming) RemoveDialog(unwanted - selected.map { it.pkg }.toSet(), { confirming = false }) { confirming = false; start() }
    if (deleting) AlertDialog(
        { deleting = false },
        confirmButton = { TextButton({ deleting = false; Store.delete(saved) }) { Text("삭제", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ deleting = false }) { Text("취소") } },
        title = { Text("저장된 상태를 삭제할까요?") },
        text = { Text("APK ${s.apps.size}개도 함께 지워집니다.") },
    )
}

@Composable
private fun GroupTag(group: Group, onPick: (Group) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val (back, front) = when (group) {
        Group.Base -> scheme.primaryContainer to scheme.onPrimaryContainer
        Group.Offline -> scheme.secondaryContainer to scheme.onSecondaryContainer
        Group.Rest -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    Box(Modifier.heightIn(min = 48.dp).clickable(onClickLabel = "묶음 변경") { open = true }, Alignment.Center) {
        Text(group.label, Modifier.clip(MaterialTheme.shapes.small).background(back).padding(10.dp, 5.dp), front, style = MaterialTheme.typography.labelMedium)
        DropdownMenu(open, { open = false }) {
            Group.entries.forEach { g -> DropdownMenuItem({ Text(g.label) }, { open = false; onPick(g) }, trailingIcon = { if (g == group) Icon(Icons.Default.Check, null) }) }
        }
    }
}

@Composable
private fun ToggleRow(label: String, detail: String?, value: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(value, enabled, Role.Switch, onValueChange = onChange).padding(horizontal = Edge).height(56.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) {
    Text(label, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (detail != null) Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    Switch(value, null, enabled = enabled)
}

// ---- Built-in apps ----

@Composable
private fun SystemAppsScreen(shell: Shell.State) {
    val source = Store.engine.systemApps
    val scope = rememberCoroutineScope()
    var apps by remember { mutableStateOf<List<SystemApp>?>(null) }
    val picked = remember { mutableStateMapOf<String, Boolean>() }
    var confirming by remember { mutableStateOf(false) }
    suspend fun load() { apps = try { source.list() } catch (e: Exception) { Store.error = e.userMessage(); emptyList() } }
    LaunchedEffect(shell == Shell.State.Ready) { if (shell == Shell.State.Ready) load() }
    val removable = apps.orEmpty().filter { it.removable }
    val on = apps.orEmpty().filter { !it.removable && it.enabled }
    val off = apps.orEmpty().filter { !it.removable && !it.enabled }
    val removing = removable.filter { picked[it.pkg] == true }
    val turningOff = on.filter { picked[it.pkg] == true }
    val label = listOfNotNull("${removing.size}개 제거".takeIf { removing.isNotEmpty() }, "${turningOff.size}개 끄기".takeIf { turningOff.isNotEmpty() }).joinToString(", ")
    Page(
        "기본 앱 정리", { Store.screen = Screen.Home },
        bottom = {
            BigButton(label.ifEmpty { "정리" }, label.isNotEmpty() && shell == Shell.State.Ready) {
                if (removing.isEmpty()) Store.cleanUp(turningOff) else confirming = true
            }
        },
    ) {
        if (shell != Shell.State.Ready) ShellCard(shell)
        if (apps == null) Center { CircularProgressIndicator() }
        else LazyColumn(contentPadding = PaddingValues(vertical = 8.dp)) {
            for ((title, group) in listOf("제거 가능" to removable, "끄기만 가능" to on)) {
                if (group.isEmpty()) continue
                item(title) {
                    val all = group.all { picked[it.pkg] == true }
                    Row(Modifier.fillMaxWidth().padding(start = Edge, end = 8.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("$title ${group.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton({ group.forEach { picked[it.pkg] = !all } }) { Text(if (all) "선택 해제" else "모두 선택") }
                    }
                }
                items(group, { it.pkg }) { app ->
                    SystemAppRow(app, Modifier.toggleable(picked[app.pkg] == true, role = Role.Checkbox) { picked[app.pkg] = it }) { Checkbox(picked[app.pkg] == true, null, Modifier.padding(horizontal = 12.dp)) }
                }
            }
            if (off.isNotEmpty()) item("off") {
                Text("꺼진 앱 ${off.size}", Modifier.padding(Edge, 20.dp, Edge, 6.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(off, { it.pkg }) { app ->
                SystemAppRow(app, Modifier) {
                    TextButton({ scope.launch { try { source.setEnabled(app.pkg, true); load() } catch (e: Exception) { Store.error = e.userMessage() } } }) { Text("켜기") }
                }
            }
        }
    }
    if (confirming) RemoveDialog(removing.map { it.label }, { confirming = false }) { confirming = false; Store.cleanUp(removing + turningOff) }
}

@Composable
private fun RemoveDialog(names: List<String>, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismiss,
    confirmButton = { TextButton(onConfirm) { Text("제거", color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton(onDismiss) { Text("취소") } },
    title = { Text("앱 ${names.size}개를 제거할까요?") },
    text = { Text(names.joinToString() + "\n\n앱 데이터도 지워지며, 다시 쓰려면 새로 설치해야 합니다.", Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) },
)

@Composable
private fun SystemAppRow(app: SystemApp, modifier: Modifier, end: @Composable () -> Unit) =
    Row(modifier.fillMaxWidth().padding(start = Edge, end = 8.dp).height(64.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        DrawableIcon(app.icon, 40.dp)
        Column(Modifier.weight(1f)) {
            Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(app.pkg, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        end()
    }

// ---- Progress ----

@Composable
private fun Progress() {
    val steps = Store.steps
    val failed = steps.count { it.status == Status.Failed }
    val finished = steps.count { it.status == Status.Done || it.status == Status.Failed }
    val list = rememberLazyListState()
    LaunchedEffect(finished) { if (Store.running) list.animateScrollToItem((finished - 2).coerceAtLeast(0)) }
    // Failures first once it is over; during the run the order must not jump.
    val shown = if (Store.running) steps.toList() else steps.sortedBy { it.status != Status.Failed }
    LaunchedEffect(Store.running) { if (!Store.running) list.scrollToItem(0) }
    BackHandler(Store.running) {}
    Page(
        if (Store.running) "$finished / ${steps.size}" else if (failed == 0) "완료" else "실패 ${failed}개",
        if (Store.running) null else ({ Store.screen = Screen.Home }),
        bottom = {
            if (Store.running) BigButton("중단", primary = false) { Store.stop() }
            else if (failed > 0) BigButton("실패한 항목 다시 시도") { Store.runSteps() }
            else BigButton("닫기") { Store.screen = Screen.Home }
        },
    ) {
        LinearProgressIndicator({ if (steps.isEmpty()) 0f else finished.toFloat() / steps.size }, Modifier.fillMaxWidth().padding(horizontal = Edge), trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {})
        LazyColumn(state = list, contentPadding = PaddingValues(vertical = 8.dp)) {
            items(shown) { step ->
                Row(Modifier.fillMaxWidth().padding(Edge, 8.dp).heightIn(min = 44.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    if (step.icon != null) AppIcon(step.icon, 36.dp)
                    else if (step.drawable != null) DrawableIcon(step.drawable, 36.dp)
                    else Box(Modifier.size(36.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant), Alignment.Center) { Icon(Icons.Default.Settings, null, Modifier.size(20.dp)) }
                    Column(Modifier.weight(1f)) {
                        Text(step.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        step.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (step.status == Status.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    Box(Modifier.size(24.dp), Alignment.Center) {
                        when (step.status) {
                            Status.Waiting -> {}
                            Status.Running -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Status.Done -> Icon(Icons.Default.Check, "완료", tint = MaterialTheme.colorScheme.primary)
                            Status.Failed -> Icon(Icons.Default.Close, "실패", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
}

// ---- Single APK ----

private val OP_LABELS = mapOf(
    "MANAGE_EXTERNAL_STORAGE" to "모든 파일", "SYSTEM_ALERT_WINDOW" to "다른 앱 위에 표시", "WRITE_SETTINGS" to "시스템 설정 변경",
    "GET_USAGE_STATS" to "사용 기록", "SCHEDULE_EXACT_ALARM" to "정확한 알람", "REQUEST_INSTALL_PACKAGES" to "앱 설치",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ApkSheet(apk: PickedApk, shell: Shell.State) {
    val installing = Store.installing
    val result = Store.installResult
    var grant by remember(apk) { mutableStateOf(true) }
    var special by remember(apk) { mutableStateOf(false) }
    var access by remember(apk) { mutableStateOf(false) }
    var battery by remember(apk) { mutableStateOf(false) }
    var skipScan by remember(apk) { mutableStateOf(false) }
    val activity = LocalActivity.current
    val busy by rememberUpdatedState(installing)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !busy || it != SheetValue.Hidden })
    ModalBottomSheet({ if (!installing) Store.apk = null }, sheetState = sheet, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(horizontal = Edge), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
            DrawableIcon(apk.icon, 56.dp)
            Column {
                Text(apk.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(if (apk.installed == null) apk.version else "${apk.installed} → ${apk.version}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("${apk.pkg} · SDK ${apk.targetSdk}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(12.dp))
        if (shell != Shell.State.Ready) ShellCard(shell)
        ToggleRow("모든 권한 허용", null, grant, !installing) { grant = it }
        if (apk.ops.isNotEmpty()) ToggleRow(apk.ops.mapNotNull(OP_LABELS::get).joinToString(", "), null, special, !installing) { special = it }
        val accessLabel = listOfNotNull("접근성".takeIf { apk.accessibility.isNotEmpty() }, "알림 접근".takeIf { apk.listeners.isNotEmpty() }).joinToString("·")
        if (accessLabel.isNotEmpty()) ToggleRow("$accessLabel 켜기", null, access, !installing) { access = it }
        if (apk.battery) ToggleRow("배터리 최적화 제외", null, battery, !installing) { battery = it }
        ToggleRow("이번만 Play 프로텍트 검사 생략", null, skipScan, !installing) { skipScan = it }
        // Always present so the button below never moves.
        Box(Modifier.fillMaxWidth().padding(horizontal = Edge).height(52.dp), Alignment.CenterStart) {
            if (installing) LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
            else if (!result.isNullOrEmpty()) Text(result, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Row(Modifier.padding(Edge, 0.dp, Edge, 16.dp)) {
            if (result == "") {
                val launch = remember(result) { Store.launchIntent(apk.pkg) }
                BigButton(if (launch != null) "열기" else "닫기") {
                    launch?.let { runCatching { activity?.startActivity(it) } }
                    Store.apk = null
                }
            } else BigButton("설치", !installing && shell == Shell.State.Ready) { Store.installApk(grant, special, access, battery, skipScan) }
        }
    }
}

// ---- Icons ----

@Composable
private fun DrawableIcon(drawable: Drawable?, size: Dp) =
    Picture(remember(drawable) { runCatching { drawable?.toBitmap(144, 144)?.asImageBitmap() }.getOrNull() }, size)

@Composable
private fun AppIcon(uri: Uri?, size: Dp) {
    val resolver = LocalContext.current.contentResolver
    val image by produceState<ImageBitmap?>(null, uri) {
        value = uri?.let { withContext(Dispatchers.IO) { runCatching { resolver.openInputStream(it)?.use(BitmapFactory::decodeStream)?.asImageBitmap() }.getOrNull() } }
    }
    Picture(image, size)
}

@Composable
private fun Picture(image: ImageBitmap?, size: Dp) {
    if (image != null) Image(image, null, Modifier.size(size))
    else Box(Modifier.size(size).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant))
}
