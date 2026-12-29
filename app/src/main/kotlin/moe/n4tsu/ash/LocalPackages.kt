package moe.n4tsu.ash

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import droidmony.*
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile

/** 已在本地发现并通过尾部结构校验的鸿蒙完整固件 zip 安装包。 */
data class LocalZip(
    val id: String,
    val name: String,
    val pack: Pack,
    val size: Long,
    val modified: Long,
    val file: File? = null,
    val uri: Uri? = null,
    val location: String,
    val inShared: Boolean,
    val fromLegacy: Boolean = false,
) {
    val title: String get() = pack.offer?.name ?: pack.model.substringBefore(';').ifEmpty { "HarmonyOS" }
    val version: String get() = pack.offer?.version ?: pack.version
    val pc: Boolean get() = pack.offer?.kind == "pc"
    val offerId: String? get() = pack.offer?.id
    fun toFirm(): Firm = Firm(name, uri = uri, file = file, pack = pack)
}

/** 共享目录中尚未下载完成的断点续传临时文件（.part）。 */
data class PartialZip(val file: File, val have: Long, val total: Long, val name: String)

/** 一次本地扫描的结果汇总。 */
data class ScanResult(
    val packages: List<LocalZip>,
    val partials: List<PartialZip>,
    val migrated: Int,
    val hasAllFiles: Boolean,
)

/**
 * 本地固件 zip 安装包的自动查询、共享缓存（Download/Droidmony）与自动迁移管理器。
 *
 * 设计目标：
 * 1. 将下载或迁移的固件保存在公共共享目录 Download/Droidmony，卸载重装或更换包名后依然保留；
 * 2. 自动扫描共享目录、常见下载/网盘/社交软件目录、MediaStore.Downloads 及已记住的 SAF 路径，
 *    仅读取 zip 末尾数 KB 即可毫秒级验证是否为合法鸿蒙完整更新包；
 * 3. 同存储卷优先原子 renameTo 秒级零拷贝迁移，跨存储卷或 SAF Uri 安全流式复制并校验完整性。
 */
object LocalPackages {
    const val SHARED_LABEL = "Download/Droidmony"
    private const val MAX_VISITED = 8000

    /** 公共共享固件目录：/storage/emulated/0/Download/Droidmony */
    val sharedDir: File
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Droidmony")

    private val externalRoot: File get() = Environment.getExternalStorageDirectory()

    /** 持久化记住用户通过系统文件/目录选择器授予的读权限，便于后续自动查询。 */
    fun rememberUri(c: Context, uri: Uri) {
        try {
            c.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // 部分第三方文件提供方不授予持久化权限，按普通临时 URI 继续使用
        } catch (_: IllegalArgumentException) {
        }
    }

    /** 扫描全部可用来源并发现合法鸿蒙固件 zip；可选自动将外部散落包（或旧应用私有目录包）零拷贝迁移至共享目录。 */
    fun scan(c: Context, autoMigrate: Boolean = false): ScanResult {
        val allFiles = Limits.allFiles()
        var migrated = 0
        val found = ArrayList<LocalZip>()
        val partials = ArrayList<PartialZip>()
        val visitedDirs = HashSet<String>()
        val seenPaths = HashSet<String>()
        var budget = MAX_VISITED

        val shared = sharedDir
        val sharedCanon = canon(shared)

        // 1. 若有全文件权限，先尝试把本应用外部私有目录与旧版兼容目录中的固件自动迁移到共享目录
        if (allFiles) {
            val legacyDirs = buildList {
                c.getExternalFilesDir(null)?.let { add(it) }
                add(File(c.cacheDir, "zips"))
                add(File(externalRoot, "Droidmony"))
                // 兼容尝试旧包名外部数据目录（系统沙盒禁止时 listFiles 返回 null，静默跳过）
                add(File(externalRoot, "Android/data/moe.n4tsu.ash/files"))
                add(File(externalRoot, "Android/data/moe.n4tsu.ash.mtk/files"))
            }
            for (dir in legacyDirs) {
                if (!dir.isDirectory || canon(dir) == sharedCanon) continue
                for (f in dir.listFiles().orEmpty()) {
                    if (!f.isFile || !f.name.endsWith(".zip", true)) continue
                    val pack = inspectFile(f) ?: continue
                    val moved = tryDirectMove(f, pack)
                    if (moved != null) migrated++
                }
            }
        }

        // 2. 扫描共享目录 Download/Droidmony（含所有 .zip 与未完成的 .part）
        if (shared.isDirectory && shared.canRead()) {
            visitedDirs.add(sharedCanon)
            for (f in shared.listFiles().orEmpty()) {
                if (!f.isFile) continue
                when {
                    f.name.endsWith(".zip", true) -> {
                        val pack = inspectFile(f) ?: continue
                        val cp = canon(f)
                        if (seenPaths.add(cp)) {
                            found += LocalZip(cp, f.name, pack, f.length(), f.lastModified(), file = f, location = SHARED_LABEL, inShared = true)
                        }
                    }
                    f.name.endsWith(".zip.part", true) -> {
                        val metaFile = File(shared, f.name.removeSuffix(".part") + ".meta")
                        val total = try { Settings(metaFile.readText())["size"].toLongOrNull() ?: 0L } catch (_: IOException) { 0L }
                        partials += PartialZip(f, f.length(), total, f.name.removeSuffix(".part"))
                    }
                }
            }
        }

        // 3. 若已授权所有文件访问权限，自动扫描手机常见下载、网盘、社交软件目录与外置卷
        if (allFiles) {
            data class Root(val dir: File, val depth: Int, val legacy: Boolean = false)
            val roots = ArrayList<Root>()
            val ext = externalRoot
            roots += Root(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), 4)
            roots += Root(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), 3)
            for (sub in listOf("BaiduNetdisk", "QuarkDownloads", "UCdownloads", "tencent/MicroMsg/Download")) {
                roots += Root(File(ext, sub), 3)
            }
            roots += Root(File(ext, "Droidmony"), 2, legacy = true)
            roots += Root(ext, 1)
            // 尝试发现其他挂载的外置存储卷的 Download 目录
            for (appExt in c.getExternalFilesDirs(null).orEmpty()) {
                val p = appExt?.path ?: continue
                val volRoot = p.substringBefore("/Android/data/", "")
                if (volRoot.isNotEmpty() && volRoot != ext.path) {
                    roots += Root(File(volRoot, "Download"), 3)
                }
            }

            fun walk(dir: File, depth: Int, legacy: Boolean) {
                if (depth <= 0 || budget <= 0 || !dir.isDirectory || !dir.canRead()) return
                val dc = canon(dir)
                if (!visitedDirs.add(dc)) return
                val entries = dir.listFiles() ?: return
                for (f in entries) {
                    if (budget-- <= 0) return
                    val name = f.name
                    if (name.startsWith(".")) continue
                    if (f.isDirectory) {
                        if (depth > 1 && name != "Android") walk(f, depth - 1, legacy)
                        continue
                    }
                    if (!f.isFile || !name.endsWith(".zip", true)) continue
                    // 第三方目录快速过滤：体积 >= 512 MB 或文件名带标准前缀/固件关键字
                    val len = f.length()
                    val likelyName = name.startsWith("Droidmony_", true) || name.contains("update_full", true)
                    if (len < Firmware.MIN_PACKAGE_BYTES && !likelyName) continue
                    val pack = inspectFile(f) ?: continue
                    val cp = canon(f)
                    val movedFile = if (autoMigrate) tryDirectMove(f, pack) else null
                    if (movedFile != null) {
                        migrated++
                        val mcp = canon(movedFile)
                        if (movedFile.isFile && seenPaths.add(mcp)) {
                            found += LocalZip(mcp, movedFile.name, pack, movedFile.length(), movedFile.lastModified(), file = movedFile, location = SHARED_LABEL, inShared = true)
                        }
                        continue
                    }
                    if (seenPaths.add(cp)) {
                        found += LocalZip(cp, name, pack, len, f.lastModified(), file = f, location = prettyLocation(f), inShared = false, fromLegacy = legacy)
                    }
                }
            }

            for (r in roots) walk(r.dir, r.depth, r.legacy)
        }

        // 4. 查询 MediaStore.Downloads（无需 MANAGE_EXTERNAL_STORAGE 也能查到本应用保存至 Download/Droidmony 的安装包）
        scanMediaStore(c, found, seenPaths)

        // 5. 扫描用户曾通过 SAF 授权的单个文件 URI 与目录树 URI
        scanPersistedSaf(c, found, seenPaths)

        // 去重（优先保留共享目录和直接 File 路径的条目）并按共享优先 + 修改时间倒序排序
        val dedup = LinkedHashMap<String, LocalZip>()
        for (item in found.sortedWith(compareByDescending<LocalZip> { it.inShared }.thenByDescending { it.file != null }.thenByDescending { it.modified })) {
            val key = if (item.file != null) canon(item.file) else "${item.size}|${item.pack.model}|${item.pack.code}|${item.name}"
            val sigKey = "${item.size}|${item.pack.model}|${item.pack.code}"
            val existing = dedup[key] ?: dedup.values.firstOrNull { "${it.size}|${it.pack.model}|${it.pack.code}" == sigKey && it.name.equals(item.name, true) }
            if (existing == null) dedup[key] = item
        }
        return ScanResult(
            packages = dedup.values.sortedWith(compareByDescending<LocalZip> { it.inShared }.thenByDescending { it.modified }),
            partials = partials.sortedByDescending { it.file.lastModified() },
            migrated = migrated,
            hasAllFiles = allFiles,
        )
    }

    /** 在已扫描到的本地安装包中，查找与指定官方 Offer 或自定义 URL 精确匹配的现成安装包。 */
    fun findMatch(packages: List<LocalZip>, offer: Offer?, url: String?): LocalZip? {
        if (offer != null) {
            return packages.firstOrNull { it.offerId == offer.id && it.size == offer.size }
                ?: packages.firstOrNull { it.offerId == offer.id }
        }
        if (!url.isNullOrBlank()) {
            val wantName = Firmware.cacheName(url = url)
            return packages.firstOrNull { it.name.equals(wantName, true) }
        }
        return null
    }

    /** 快捷查找共享目录中是否已存在对应的完整安装包（供 Installer 开始下载前直接命中复用）。 */
    fun findCached(c: Context, url: String?, offer: Offer?): LocalZip? {
        val targetName = Firmware.cacheName(url = url, offer = offer)
        val f = File(sharedDir, targetName)
        if (f.isFile && f.canRead()) {
            inspectFile(f)?.let { pack ->
                return LocalZip(canon(f), f.name, pack, f.length(), f.lastModified(), file = f, location = SHARED_LABEL, inShared = true)
            }
        }
        val res = scan(c, autoMigrate = false)
        return findMatch(res.packages, offer, url)
    }

    /** 查询指定官方 Offer 或自定义 URL 在共享目录中的断点续传已下载字节数（若无则返回 0）。 */
    fun partialBytes(url: String?, offer: Offer?): Long {
        val targetName = Firmware.cacheName(url = url, offer = offer)
        val part = File(sharedDir, "$targetName.part")
        return if (part.isFile) part.length() else 0L
    }

    /**
     * 将远端 NetSource 固件完整下载保存到共享目录 Download/Droidmony，返回可直接解压安装的 LocalZip。
     * - 已授全文件权限（或目录直接可写）时走 Firmware.download 完整断点续传；
     * - 未授全文件权限时通过 MediaStore.Downloads（IS_PENDING=1 -> 0）直接落盘到公共 Download/Droidmony，卸载/换包名不丢失。
     */
    fun downloadToShared(
        c: Context,
        src: NetSource,
        url: String,
        offer: Offer?,
        stop: () -> Boolean,
        progress: (Long) -> Unit,
    ): LocalZip {
        val fileName = Firmware.cacheName(url = url, offer = offer)
        val dir = sharedDir
        if (Limits.allFiles() || (dir.mkdirs() || dir.isDirectory) && dir.canWrite()) {
            val target = File(dir, fileName)
            val pack = Firmware.download(src, target, url, src.etag, stop, progress)
            return LocalZip(canon(target), target.name, pack, target.length(), target.lastModified(), file = target, location = SHARED_LABEL, inShared = true)
        }
        return writeViaMediaStore(c, src, fileName, stop, progress)
    }

    /**
     * 将扫描到或用户选择的外部固件 zip 迁移至共享目录 Download/Droidmony。
     * - 同存储卷且有全文件权限时，采用原子 renameTo 零拷贝瞬间完成；
     * - 跨存储卷或 SAF content:// URI 时，安全流式复制到共享目录并校验 ZIP 完整性，不破坏源文件。
     */
    fun migrateToShared(
        c: Context,
        item: LocalZip,
        stop: () -> Boolean = { false },
        progress: (Long) -> Unit = {},
    ): LocalZip {
        if (item.inShared) return item
        val fileName = Firmware.cacheName(pack = item.pack, fallback = item.name)
        val dir = sharedDir
        val directWritable = Limits.allFiles() || ((dir.mkdirs() || dir.isDirectory) && dir.canWrite())

        // 1. 尝试同存储卷零拷贝原子移动
        if (directWritable && item.file != null) {
            val moved = tryDirectMove(item.file, item.pack)
            if (moved != null) {
                progress(moved.length())
                return LocalZip(canon(moved), moved.name, item.pack, moved.length(), moved.lastModified(), file = moved, location = SHARED_LABEL, inShared = true)
            }
        }

        // 2. 跨存储卷或 SAF Uri：安全复制到共享目录并做完整 ZIP 结构校验
        val firm = item.toFirm()
        firm.source(c, stop) {}.use { src ->
            if (directWritable) {
                val target = File(dir, fileName)
                if (target.isFile && target.length() == src.size) {
                    inspectFile(target)?.let { existing ->
                        progress(target.length())
                        return LocalZip(canon(target), target.name, existing, target.length(), target.lastModified(), file = target, location = SHARED_LABEL, inShared = true)
                    }
                }
                val pack = Firmware.copyTo(src, target, stop, progress)
                return LocalZip(canon(target), target.name, pack, target.length(), target.lastModified(), file = target, location = SHARED_LABEL, inShared = true)
            }
            return writeViaMediaStore(c, src, fileName, stop, progress)
        }
    }

    /** 删除一个本地固件 zip。 */
    fun deletePackage(c: Context, item: LocalZip): Boolean {
        if (item.file != null && item.file.exists()) {
            if (item.file.delete()) return true
        }
        if (item.uri != null) {
            return try {
                c.contentResolver.delete(item.uri, null, null) > 0
            } catch (_: Exception) {
                try { DocumentsContract.deleteDocument(c.contentResolver, item.uri) } catch (_: Exception) { false }
            }
        }
        return false
    }

    /** 删除一个未完成的 .part 断点续传缓存及其 .meta。 */
    fun deletePartial(p: PartialZip) {
        p.file.delete()
        File(p.file.parentFile, p.name + ".meta").delete()
    }

    private fun tryDirectMove(srcFile: File, pack: Pack): File? {
        val dir = sharedDir
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val target = File(dir, Firmware.cacheName(pack = pack, fallback = srcFile.name))
        if (canon(srcFile) == canon(target)) return target
        // 若共享目录中已存在完整有效的同名固件包，不覆盖它
        if (target.isFile && inspectFile(target) != null) return null
        return if (srcFile.renameTo(target)) target else null
    }

    private fun writeViaMediaStore(c: Context, src: Source, fileName: String, stop: () -> Boolean, progress: (Long) -> Unit): LocalZip {
        val resolver = c.contentResolver
        val rel = Environment.DIRECTORY_DOWNLOADS + "/Droidmony/"
        // 若 MediaStore 中已存在同名同尺寸有效条目，直接复用
        findMediaStoreExisting(c, fileName, src.size)?.let {
            progress(src.size)
            return it
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "application/zip")
            put(MediaStore.Downloads.RELATIVE_PATH, rel)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("cannot create $SHARED_LABEL/$fileName")
        try {
            resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                FileOutputStream(pfd.fileDescriptor).use { out ->
                    val buf = ByteArray(1 shl 18)
                    var written = 0L
                    src.open(0).use { input ->
                        while (written < src.size) {
                            if (stop()) throw InterruptedIOException("stopped")
                            val n = input.read(buf, 0, minOf(buf.size.toLong(), src.size - written).toInt())
                            if (n < 0) throw IOException("the package is cut off")
                            out.write(buf, 0, n); written += n; progress(written)
                        }
                    }
                    out.fd.sync()
                }
            } ?: throw IOException("cannot write $fileName")
            val pack = inspectUri(c, uri) ?: throw IOException("the package is damaged")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return LocalZip(uri.toString(), fileName, pack, src.size, System.currentTimeMillis(), uri = uri, location = SHARED_LABEL, inShared = true)
        } catch (e: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            throw e
        }
    }

    private fun findMediaStoreExisting(c: Context, fileName: String, expectSize: Long): LocalZip? {
        val proj = arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE, MediaStore.Downloads.DATE_MODIFIED, MediaStore.Downloads.RELATIVE_PATH)
        val sel = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.IS_PENDING} = 0"
        return try {
            c.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, arrayOf(fileName), "${MediaStore.Downloads.DATE_MODIFIED} DESC")?.use { cur ->
                while (cur.moveToNext()) {
                    val size = cur.getLong(2)
                    val rel = cur.getString(4) ?: ""
                    if (size != expectSize || !rel.contains("Droidmony", true)) continue
                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cur.getLong(0))
                    val pack = inspectUri(c, uri) ?: continue
                    return LocalZip(uri.toString(), fileName, pack, size, cur.getLong(3) * 1000L, uri = uri, location = SHARED_LABEL, inShared = true)
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun scanMediaStore(c: Context, out: MutableList<LocalZip>, seenPaths: HashSet<String>) {
        val proj = arrayOf(
            MediaStore.Downloads._ID,
            MediaStore.Downloads.DISPLAY_NAME,
            MediaStore.Downloads.SIZE,
            MediaStore.Downloads.DATE_MODIFIED,
            MediaStore.Downloads.RELATIVE_PATH,
        )
        val sel = "${MediaStore.Downloads.IS_PENDING} = 0 AND ${MediaStore.Downloads.DISPLAY_NAME} LIKE ?"
        try {
            c.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, arrayOf("%.zip"), "${MediaStore.Downloads.DATE_MODIFIED} DESC")?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    val name = cur.getString(1) ?: continue
                    val size = cur.getLong(2)
                    val mtime = cur.getLong(3) * 1000L
                    val rel = (cur.getString(4) ?: "").trimEnd('/')
                    val inShared = rel.equals(SHARED_LABEL, true) || rel.endsWith("/Droidmony", true)
                    if (!inShared && size < Firmware.MIN_PACKAGE_BYTES && !name.startsWith("Droidmony_", true) && !name.contains("update_full", true)) continue
                    val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id)
                    val key = uri.toString()
                    if (!seenPaths.add(key)) continue
                    val pack = inspectUri(c, uri) ?: continue
                    out += LocalZip(key, name, pack, size, mtime, uri = uri, location = rel.ifEmpty { "Download" }, inShared = inShared)
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun scanPersistedSaf(c: Context, out: MutableList<LocalZip>, seenPaths: HashSet<String>) {
        val perms = try { c.contentResolver.persistedUriPermissions } catch (_: Exception) { emptyList() }
        for (p in perms) {
            if (!p.isReadPermission) continue
            val uri = p.uri
            if (DocumentsContract.isTreeUri(uri)) {
                val rootDoc = try { DocumentsContract.getTreeDocumentId(uri) } catch (_: Exception) { continue }
                val label = rootDoc.substringAfter(':').ifEmpty { "Folder" }
                walkSafTree(c, uri, rootDoc, label, 3, out, seenPaths)
            } else {
                val key = uri.toString()
                if (!seenPaths.add(key)) continue
                val name = Installer.name(c, uri)
                if (!name.endsWith(".zip", true)) continue
                val info = inspectUriWithSize(c, uri) ?: continue
                out += LocalZip(key, name, info.first, info.second, 0L, uri = uri, location = "SAF", inShared = false)
            }
        }
    }

    private fun walkSafTree(c: Context, tree: Uri, docId: String, label: String, depth: Int, out: MutableList<LocalZip>, seenPaths: HashSet<String>) {
        if (depth <= 0) return
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val proj = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
        )
        try {
            c.contentResolver.query(children, proj, null, null, null)?.use { cur ->
                while (cur.moveToNext()) {
                    val childId = cur.getString(0) ?: continue
                    val name = cur.getString(1) ?: continue
                    if (name.startsWith(".")) continue
                    val mime = cur.getString(2) ?: ""
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth > 1) walkSafTree(c, tree, childId, "$label/$name", depth - 1, out, seenPaths)
                        continue
                    }
                    if (!name.endsWith(".zip", true)) continue
                    val size = cur.getLong(3)
                    val mtime = cur.getLong(4)
                    val inShared = label.equals(SHARED_LABEL, true) || label.endsWith("/Droidmony", true)
                    if (!inShared && size > 0 && size < Firmware.MIN_PACKAGE_BYTES && !name.startsWith("Droidmony_", true) && !name.contains("update_full", true)) continue
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, childId)
                    val key = docUri.toString()
                    if (!seenPaths.add(key)) continue
                    val pack = inspectUri(c, docUri) ?: continue
                    out += LocalZip(key, name, pack, size, mtime, uri = docUri, location = label, inShared = inShared)
                }
            }
        } catch (_: Exception) {
        }
    }

    fun inspectFile(f: File): Pack? {
        if (!f.isFile || !f.canRead() || f.length() < 64) return null
        return try {
            RandomAccessFile(f, "r").use { raf -> Firmware.look(FileSource(raf.channel, raf)) }
        } catch (_: Exception) {
            null
        }
    }

    fun inspectUri(c: Context, uri: Uri): Pack? = inspectUriWithSize(c, uri)?.first

    private fun inspectUriWithSize(c: Context, uri: Uri): Pair<Pack, Long>? {
        return try {
            c.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { stream ->
                    val src = FileSource(stream.channel, stream)
                    Firmware.look(src) to src.size
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun prettyLocation(f: File): String {
        val parent = f.parentFile?.path ?: return ""
        val root = externalRoot.path
        return if (parent == root) "/" else parent.removePrefix("$root/").ifEmpty { parent }
    }

    private fun canon(f: File): String = try { f.canonicalPath } catch (_: IOException) { f.absolutePath }
}
