package com.ouor.resetup

import org.json.JSONArray
import org.json.JSONObject

enum class Group(val label: String) { Base("기본"), Offline("오프라인"), Rest("나머지") }

data class ApkFile(val name: String, val size: Long)

data class AppEntry(
    val pkg: String,
    val label: String,
    val versionCode: Long,
    val versionName: String,
    val targetSdk: Int,
    val files: List<ApkFile>,
    val permissions: List<String>,
    val ops: List<String>,
    val accessibility: List<String>,
    val listeners: List<String>,
    val batteryExempt: Boolean,
    val group: Group,
) {
    val size get() = files.sumOf { it.size }
}

data class Snapshot(
    val device: String,
    val android: String,
    val time: Long,
    val apps: List<AppEntry>,
    val tiles: List<String>,
    val settings: Map<String, String>,
    val roles: Map<String, String>,
    val keyboards: List<String>,
    val keyboard: String,
    val wallpapers: List<String>,
    val sounds: List<Sound> = emptyList(),
    val disabled: List<String> = emptyList(),
    val removed: List<String> = emptyList(),
    /** What could not be saved, in words for the user. */
    val missing: List<String> = emptyList(),
) {
    fun toJson(): String = JSONObject().apply {
        put("format", 1)
        put("device", device); put("android", android); put("time", time)
        put("apps", JSONArray(apps.map { a ->
            JSONObject().apply {
                put("pkg", a.pkg); put("label", a.label); put("versionCode", a.versionCode); put("versionName", a.versionName)
                put("targetSdk", a.targetSdk); put("group", a.group.name); put("batteryExempt", a.batteryExempt)
                put("files", JSONArray(a.files.map { JSONObject().put("name", it.name).put("size", it.size) }))
                put("permissions", JSONArray(a.permissions)); put("ops", JSONArray(a.ops))
                put("accessibility", JSONArray(a.accessibility)); put("listeners", JSONArray(a.listeners))
            }
        }))
        put("tiles", JSONArray(tiles)); put("settings", JSONObject(settings)); put("roles", JSONObject(roles))
        put("keyboards", JSONArray(keyboards)); put("keyboard", keyboard); put("wallpapers", JSONArray(wallpapers))
        put("sounds", JSONArray(sounds.map { JSONObject().put("type", it.type).put("title", it.title).put("name", it.name) }))
        put("disabled", JSONArray(disabled)); put("removed", JSONArray(removed)); put("missing", JSONArray(missing))
    }.toString(1)

    companion object {
        fun parse(text: String): Snapshot = JSONObject(text).run {
            require(getInt("format") == 1) { "더 새로운 버전에서 저장한 파일입니다" }
            Snapshot(
                getString("device"), getString("android"), getLong("time"),
                getJSONArray("apps").objects().map { a ->
                    AppEntry(
                        a.getString("pkg"), a.getString("label"), a.getLong("versionCode"), a.optString("versionName"), a.getInt("targetSdk"),
                        a.getJSONArray("files").objects().map { ApkFile(it.getString("name"), it.getLong("size")) },
                        a.strings("permissions"), a.strings("ops"), a.strings("accessibility").filter { it.startsWith(a.getString("pkg") + "/") }, a.strings("listeners").filter { it.startsWith(a.getString("pkg") + "/") },
                        a.optBoolean("batteryExempt"), Group.entries.find { it.name == a.optString("group") } ?: Group.Rest,
                    )
                },
                strings("tiles"), map("settings"), map("roles"), strings("keyboards"), optString("keyboard"), strings("wallpapers"),
                optJSONArray("sounds")?.objects().orEmpty().map { Sound(it.getString("type"), it.getString("title"), it.getString("name")) }, strings("disabled"), strings("removed"), strings("missing"),
            )
        }

        private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
        private fun JSONObject.strings(key: String) = optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        private fun JSONObject.map(key: String) = optJSONObject(key)?.let { o -> o.keys().asSequence().associateWith { o.getString(it) } }.orEmpty()
    }
}

/** Group tags live in their own file, so changing one never touches the snapshot itself. */
fun groupsJson(groups: Map<String, Group>): String = JSONObject(groups.mapValues { it.value.name }).toString(1)

/** The snapshot with the tags of [json] applied; a missing or damaged file leaves the tags it was saved with. */
fun Snapshot.withGroups(json: String?): Snapshot {
    val tags = json?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return this
    return copy(apps = apps.map { a -> a.copy(group = Group.entries.find { it.name == tags.optString(a.pkg) } ?: a.group) })
}

const val INDEX = "snapshot.json"
const val GROUPS = "groups.json"
const val UNFINISHED = "resetup-unfinished"

/** True when a picked folder is inside the phone rather than on a card or stick. */
fun isPhoneStorage(authority: String, treeId: String) =
    authority == "com.android.providers.downloads.documents" || authority == "com.android.externalstorage.documents" && treeId.substringBefore(':') in setOf("primary", "home")

/** Only a folder carrying our own mark may be cleaned up. An empty listing can also mean a read error. */
fun isUnfinishedSave(names: Collection<String>) = UNFINISHED in names && INDEX !in names

/** Settings worth carrying over. Restoring accepts only these keys, whatever the file says. */
val SETTINGS = listOf(
    "system/screen_off_timeout", "system/font_scale", "system/accelerometer_rotation", "system/screen_brightness_mode",
    "system/time_12_24", "system/haptic_feedback_enabled", "system/sound_effects_enabled", "system/show_touches",
    "secure/navigation_mode", "secure/doze_always_on", "secure/long_press_timeout", "secure/lock_screen_show_notifications",
    "secure/show_ime_with_hard_keyboard",
    "global/window_animation_scale", "global/transition_animation_scale", "global/animator_duration_scale",
    "global/stay_on_while_plugged_in", "global/private_dns_mode", "global/private_dns_specifier", "global/heads_up_notifications_enabled",
)
const val NIGHT = "night"

/** Prints every setting under its own "=key" line, so one odd value cannot shift the others. */
val READ_SETTINGS = SETTINGS.joinToString("; ") { "echo '=$it'; settings get ${it.replace('/', ' ')}" }

/** Reads [READ_SETTINGS] output into the values that are set and the keys that could not be read. */
fun parseSettings(text: String): Pair<Map<String, String>, List<String>> {
    val found = LinkedHashMap<String, MutableList<String>>()
    var lines: MutableList<String>? = null
    for (line in text.lines()) {
        if (line.startsWith("=") && line.drop(1) in SETTINGS) lines = found.getOrPut(line.drop(1)) { ArrayList() } else lines?.add(line)
    }
    val good = found.filterValues { it.size == 1 && "Exception" !in it[0] }.mapValues { it.value[0] }
    return good.filterValues { it != "null" } to SETTINGS.filter { it !in good }
}

/** Reads the output of grants that each print FAILED when refused. The command as a whole only fails when it was cut short. */
fun refusedGrants(output: Output): Int {
    if (!output.ok) throw Failure(explain(output))
    return output.text.lines().count { it == "FAILED" }
}

val ROLES = listOf("HOME", "BROWSER", "DIALER", "SMS", "ASSISTANT")

/** Special access kept in app ops. PROJECT_MEDIA is what skips the screen-share prompt where Android still honours it. */
val OP_LABELS = mapOf(
    "MANAGE_EXTERNAL_STORAGE" to "모든 파일", "SYSTEM_ALERT_WINDOW" to "다른 앱 위에 표시", "WRITE_SETTINGS" to "시스템 설정 변경",
    "GET_USAGE_STATS" to "사용 기록", "SCHEDULE_EXACT_ALARM" to "정확한 알람", "REQUEST_INSTALL_PACKAGES" to "앱 설치", "PROJECT_MEDIA" to "화면 캡처",
)
val OPS = OP_LABELS.keys

/** The special access an app asks for in its manifest, as app op names. */
fun requestedOps(permissions: List<String>): List<String> = permissions.map { it.removePrefix("android.permission.") }
    .map { if (it == "PACKAGE_USAGE_STATS") "GET_USAGE_STATS" else it }.filter { it in OPS }.distinct()

/** Reads `cmd appops get` output: "Uid mode: COARSE_LOCATION: ignore" or "CAMERA: allow; time=+1h". */
fun parseOps(text: String): List<String> =
    Regex("""(?m)^\s*(?:Uid mode: )?([A-Z_]+): allow""").findAll(text).map { it.groupValues[1] }.filter { it in OPS }.distinct().toList()

/** "custom(pkg/.Service)" -> pkg; null for built-in tiles. */
fun tilePackage(tile: String): String? = Regex("""^custom\(([^/]+)/.+\)$""").find(tile)?.groupValues?.get(1)

/** Turns the package manager's failure text into something a person can act on. */
fun explain(output: Output): String {
    val t = output.text
    return when {
        output.code == ShellService.TIMEOUT -> "시간이 너무 오래 걸려 중단했습니다"
        "UPDATE_INCOMPATIBLE" in t || "SHARED_USER_INCOMPATIBLE" in t -> "서명이 다른 같은 앱이 이미 있습니다. 기존 앱을 지워야 합니다"
        "VERSION_DOWNGRADE" in t -> "더 새 버전이 이미 설치되어 있습니다"
        "DEPRECATED_SDK_VERSION" in t -> "너무 오래된 안드로이드용 앱이라 이 기기가 거부했습니다"
        "OLDER_SDK" in t -> "이 앱에는 더 새로운 안드로이드가 필요합니다"
        "NO_MATCHING_ABIS" in t -> "이 기기의 프로세서(32/64비트)를 지원하지 않는 앱입니다"
        "VERIFICATION_FAILURE" in t || "VERIFICATION_TIMEOUT" in t -> "Play 프로텍트가 설치를 막았습니다"
        "USER_RESTRICTED" in t -> "제조사 설정이 막았습니다. 개발자 옵션의 'USB를 통해 설치'를 켜세요"
        "INSUFFICIENT_STORAGE" in t || "not enough space" in t -> "저장 공간이 부족합니다"
        "MISSING_SPLIT" in t -> "함께 설치할 분할 APK가 빠졌습니다"
        "NO_CERTIFICATES" in t -> "서명되지 않은 APK입니다"
        "INVALID_APK" in t || "PARSE_FAILED" in t || "NOT_APK" in t -> "APK 파일이 손상되었습니다"
        "WRITE_SECURE_SETTINGS" in t || "SecurityException" in t -> "권한이 없습니다. 샤오미라면 'USB 디버깅(보안 설정)'을 켜세요"
        else -> Regex("""INSTALL_\w+""").find(t)?.value ?: t.lineSequence().firstOrNull { it.isNotBlank() }?.take(160) ?: "알 수 없는 오류 (${output.code})"
    }
}
