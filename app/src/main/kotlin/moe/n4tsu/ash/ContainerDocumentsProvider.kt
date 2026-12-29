package moe.n4tsu.ash

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import droidmony.Fleet
import java.io.File
import java.io.FileNotFoundException

/**
 * 标准 Android Storage Access Framework (SAF) DocumentsProvider 兜底：
 * 即使用户未开启「所有文件访问权限」，也可在系统「文件（Files）」及所有支持 SAF 的文件管理器侧边栏中
 * 零拷贝浏览、读取、导出和写入每个鸿蒙容器的下载与文档目录（Docs/）。
 */
class ContainerDocumentsProvider : DocumentsProvider() {

    override fun onCreate(): Boolean = true

    private fun rootCols(p: Array<String>?): Array<String> = p ?: arrayOf(
        Root.COLUMN_ROOT_ID,
        Root.COLUMN_FLAGS,
        Root.COLUMN_ICON,
        Root.COLUMN_TITLE,
        Root.COLUMN_SUMMARY,
        Root.COLUMN_DOCUMENT_ID,
        Root.COLUMN_AVAILABLE_BYTES,
    )

    private fun docCols(p: Array<String>?): Array<String> = p ?: arrayOf(
        Document.COLUMN_DOCUMENT_ID,
        Document.COLUMN_MIME_TYPE,
        Document.COLUMN_DISPLAY_NAME,
        Document.COLUMN_LAST_MODIFIED,
        Document.COLUMN_FLAGS,
        Document.COLUMN_SIZE,
    )

    private fun docIdOf(deviceId: String, rel: String): String =
        if (rel.isEmpty()) deviceId else "$deviceId/$rel"

    private fun resolveDoc(docId: String): Pair<String, File> {
        val c = context ?: throw FileNotFoundException("no context")
        val slash = docId.indexOf('/')
        val deviceId = if (slash < 0) docId else docId.substring(0, slash)
        val rel = if (slash < 0) "" else docId.substring(slash + 1)
        if (!Fleet.valid(deviceId)) throw FileNotFoundException("invalid container: $deviceId")
        val base = SharedFiles.containerDocsDir(c, deviceId)
        val target = if (rel.isEmpty()) base else File(base, rel)
        val baseCanon = base.canonicalPath
        val targetCanon = target.canonicalPath
        if (targetCanon != baseCanon && !targetCanon.startsWith("$baseCanon/")) {
            throw FileNotFoundException("path escapes container docs: $docId")
        }
        return deviceId to target
    }

    private fun mimeOf(f: File): String {
        if (f.isDirectory) return Document.MIME_TYPE_DIR
        val ext = f.extension.lowercase()
        if (ext == "hap" || ext == "hsp" || ext == "app") return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    private fun addDocRow(cursor: MatrixCursor, docId: String, f: File, displayOverride: String? = null) {
        val row = cursor.newRow()
        val mime = mimeOf(f)
        var flags = 0
        if (f.isDirectory && f.canWrite()) {
            flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
        } else if (f.isFile && f.canWrite()) {
            flags = flags or Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE
        }
        row.add(Document.COLUMN_DOCUMENT_ID, docId)
        row.add(Document.COLUMN_DISPLAY_NAME, displayOverride ?: f.name)
        row.add(Document.COLUMN_SIZE, if (f.isFile) f.length() else 0L)
        row.add(Document.COLUMN_MIME_TYPE, mime)
        row.add(Document.COLUMN_LAST_MODIFIED, f.lastModified())
        row.add(Document.COLUMN_FLAGS, flags)
    }

    override fun queryRoots(projection: Array<String>?): Cursor {
        val c = context ?: return MatrixCursor(rootCols(projection))
        val cursor = MatrixCursor(rootCols(projection))
        for (d in Store.all(c)) {
            if (!Store.installed(c, d.id)) continue
            val docs = SharedFiles.containerDocsDir(c, d.id)
            if (!docs.exists()) docs.mkdirs()
            val row = cursor.newRow()
            row.add(Root.COLUMN_ROOT_ID, d.id)
            row.add(Root.COLUMN_DOCUMENT_ID, d.id)
            row.add(Root.COLUMN_TITLE, "Droidmony-NEXT")
            row.add(Root.COLUMN_SUMMARY, d.name)
            row.add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_LOCAL_ONLY)
            row.add(Root.COLUMN_ICON, R.mipmap.icon)
            row.add(Root.COLUMN_AVAILABLE_BYTES, Installer.free(c))
        }
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<String>?): Cursor {
        val c = context ?: throw FileNotFoundException("no context")
        val (deviceId, f) = resolveDoc(documentId)
        if (!f.exists()) throw FileNotFoundException(documentId)
        val cursor = MatrixCursor(docCols(projection))
        val override = if ('/' !in documentId) Store.conf(c, deviceId)[droidmony.Settings.NAME].ifEmpty { deviceId } else null
        addDocRow(cursor, documentId, f, override)
        return cursor
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<String>?, sortOrder: String?): Cursor {
        val (deviceId, dir) = resolveDoc(parentDocumentId)
        if (!dir.isDirectory) throw FileNotFoundException(parentDocumentId)
        val base = SharedFiles.containerDocsDir(context!!, deviceId).canonicalPath
        val cursor = MatrixCursor(docCols(projection))
        val children = dir.listFiles().orEmpty()
            .filter { !it.name.startsWith(".") && it.name != "appdata" }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
        for (f in children) {
            val canon = try { f.canonicalPath } catch (_: Exception) { continue }
            val rel = canon.removePrefix(base).removePrefix("/")
            addDocRow(cursor, docIdOf(deviceId, rel), f)
        }
        return cursor
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val (_, f) = resolveDoc(documentId)
        if (!f.exists() && 'w' !in mode) throw FileNotFoundException(documentId)
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
    }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val (deviceId, parent) = resolveDoc(parentDocumentId)
        if (!parent.isDirectory) throw FileNotFoundException(parentDocumentId)
        val safe = displayName.replace(Regex("[/\\\\\\p{Cntrl}]+"), "_").trim().ifEmpty { "file" }
        var target = File(parent, safe)
        var idx = 1
        while (target.exists()) {
            val dot = safe.lastIndexOf('.')
            val name = if (dot > 0) "${safe.substring(0, dot)} ($idx)${safe.substring(dot)}" else "$safe ($idx)"
            target = File(parent, name)
            idx++
        }
        if (mimeType == Document.MIME_TYPE_DIR) {
            if (!target.mkdirs()) throw FileNotFoundException("mkdir failed: $safe")
        } else {
            if (!target.createNewFile()) throw FileNotFoundException("create failed: $safe")
        }
        val base = SharedFiles.containerDocsDir(context!!, deviceId).canonicalPath
        val rel = target.canonicalPath.removePrefix(base).removePrefix("/")
        return docIdOf(deviceId, rel)
    }

    override fun deleteDocument(documentId: String) {
        if ('/' !in documentId) throw FileNotFoundException("cannot delete root")
        val (_, f) = resolveDoc(documentId)
        if (!f.deleteRecursively()) throw FileNotFoundException("delete failed: $documentId")
    }
}
