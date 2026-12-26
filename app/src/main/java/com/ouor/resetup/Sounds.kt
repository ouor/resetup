package com.ouor.resetup

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.IOException

enum class SoundType(val key: String, val label: String, val manager: Int, val folder: String, val column: String) {
    Ringtone("ringtone", "벨소리", RingtoneManager.TYPE_RINGTONE, "Ringtones", MediaStore.Audio.Media.IS_RINGTONE),
    Notification("notification", "알림음", RingtoneManager.TYPE_NOTIFICATION, "Notifications", MediaStore.Audio.Media.IS_NOTIFICATION),
    Alarm("alarm", "알람음", RingtoneManager.TYPE_ALARM, "Alarms", MediaStore.Audio.Media.IS_ALARM);

    val file get() = "sound-$key"
}

/** [name] is the audio file's own name; empty means the sound is set to silent. */
data class Sound(val type: String, val title: String, val name: String)

/**
 * Android remembers a ringtone as a media database number, which is different after a reset.
 * So the audio itself is saved, and looked up or added again when restoring.
 */
class Sounds(private val context: Context, private val tree: Tree) {
    private val resolver = context.contentResolver

    suspend fun save(dir: Uri, missing: MutableList<String>): List<Sound> = withContext(Dispatchers.IO) {
        val permission = if (Build.VERSION.SDK_INT >= 33) "READ_MEDIA_AUDIO" else "READ_EXTERNAL_STORAGE"
        Shell.run("pm grant ${context.packageName} android.permission.$permission") // for sounds the user added
        SoundType.entries.mapNotNull { type ->
            val uri = RingtoneManager.getActualDefaultRingtoneUri(context, type.manager) ?: return@mapNotNull Sound(type.key, "", "")
            runCatching {
                val media = resolver.uncanonicalize(uri) ?: uri
                val sound = resolver.query(media, arrayOf(MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.DISPLAY_NAME), null, null, null)!!.use {
                    check(it.moveToFirst())
                    Sound(type.key, it.getString(0), it.getString(1))
                }
                tree.read(media).use { input -> tree.write(tree.create(dir, type.file)).use { input.copyTo(it) } }
                sound
            }.onFailure { missing += type.label }.getOrNull()
        }
    }

    suspend fun restore(saved: List<Sound>, files: Map<String, Doc>): String? = withContext(Dispatchers.IO) {
        val allowed = Shell.run("cmd appops set ${context.packageName} WRITE_SETTINGS allow")
        if (!allowed.ok) throw Failure(explain(allowed))
        val failed = ArrayList<String>()
        try {
            for (sound in saved) {
                val type = SoundType.entries.find { it.key == sound.type } ?: continue
                try {
                    val target = if (sound.name.isEmpty()) null else {
                        val doc = files[type.file] ?: throw IOException()
                        find(MediaStore.Audio.Media.INTERNAL_CONTENT_URI, sound.name, doc.size)
                            ?: find(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, sound.name, doc.size)
                            ?: add(type, sound, doc)
                    }
                    RingtoneManager.setActualDefaultRingtoneUri(context, type.manager, target)
                    val now = RingtoneManager.getActualDefaultRingtoneUri(context, type.manager)
                    if (now?.lastPathSegment != target?.lastPathSegment) failed += type.label
                } catch (e: Exception) {
                    failed += type.label
                }
            }
        } finally {
            withContext(NonCancellable) { Shell.run("cmd appops set ${context.packageName} WRITE_SETTINGS default") }
        }
        if (failed.isNotEmpty()) throw Failure("${failed.joinToString()}을 바꾸지 못했습니다")
        null
    }

    private fun find(volume: Uri, name: String, size: Long): Uri? = resolver.query(
        volume, arrayOf(MediaStore.Audio.Media._ID), "${MediaStore.Audio.Media.DISPLAY_NAME}=? AND ${MediaStore.Audio.Media.SIZE}=?", arrayOf(name, size.toString()), null,
    )?.use { if (it.moveToFirst()) ContentUris.withAppendedId(volume, it.getLong(0)) else null }

    private fun add(type: SoundType, sound: Sound, doc: Doc): Uri {
        if (Build.VERSION.SDK_INT < 29) throw IOException("Android 9 이하에서는 음원을 추가할 수 없습니다")
        val values = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, sound.name)
            put(MediaStore.Audio.Media.TITLE, sound.title)
            put(MediaStore.Audio.Media.MIME_TYPE, MimeTypeMap.getSingleton().getMimeTypeFromExtension(sound.name.substringAfterLast('.').lowercase()) ?: "audio/mpeg")
            put(MediaStore.Audio.Media.RELATIVE_PATH, type.folder)
            put(type.column, true)
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: throw IOException()
        try {
            tree.read(doc.uri).use { input -> tree.write(uri).use { input.copyTo(it) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
