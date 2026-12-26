package com.ouor.resetup

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract as DC
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class Doc(val uri: Uri, val name: String, val size: Long, val isDir: Boolean)

/** The few folder operations we need. Lists a folder in one query; DocumentFile makes one per file. */
class Tree(private val resolver: ContentResolver) {
    fun root(tree: Uri): Uri = DC.buildDocumentUriUsingTree(tree, DC.getTreeDocumentId(tree))

    fun list(dir: Uri): List<Doc> {
        val children = DC.buildChildDocumentsUriUsingTree(dir, DC.getDocumentId(dir))
        val columns = arrayOf(DC.Document.COLUMN_DOCUMENT_ID, DC.Document.COLUMN_DISPLAY_NAME, DC.Document.COLUMN_SIZE, DC.Document.COLUMN_MIME_TYPE)
        val cursor = try {
            resolver.query(children, columns, null, null, null)
        } catch (e: RuntimeException) { // providers throw anything from SecurityException to IllegalArgumentException
            throw IOException("폴더를 열 수 없습니다", e)
        } ?: throw IOException("폴더를 열 수 없습니다")
        return cursor.use {
            buildList {
                while (it.moveToNext()) add(
                    Doc(DC.buildDocumentUriUsingTree(dir, it.getString(0)), it.getString(1).orEmpty(), it.getLong(2), it.getString(3) == DC.Document.MIME_TYPE_DIR),
                )
            }
        }
    }

    fun mkdir(parent: Uri, name: String): Uri = make(parent, DC.Document.MIME_TYPE_DIR, name)

    fun create(parent: Uri, name: String): Uri = make(parent, "application/octet-stream", name)

    private fun make(parent: Uri, mime: String, name: String): Uri =
        runCatching { DC.createDocument(resolver, parent, mime, name) }.getOrNull() ?: throw IOException("파일을 만들 수 없습니다: $name")

    fun delete(uri: Uri) = runCatching { DC.deleteDocument(resolver, uri) }.getOrDefault(false)

    fun read(uri: Uri): InputStream = open(uri) { resolver.openInputStream(uri) }

    fun write(uri: Uri): OutputStream = open(uri) { resolver.openOutputStream(uri, "wt") }

    private fun <T : Any> open(uri: Uri, block: () -> T?): T = try {
        block()
    } catch (e: RuntimeException) {
        throw IOException("파일을 열 수 없습니다: ${uri.lastPathSegment}", e)
    } ?: throw IOException("파일을 열 수 없습니다: ${uri.lastPathSegment}")
}
