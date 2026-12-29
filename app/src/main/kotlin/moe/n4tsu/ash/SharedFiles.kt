package moe.n4tsu.ash

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.os.FileObserver
import android.os.Handler
import android.os.HandlerThread
import android.os.StatFs
import android.util.Log
import droidmony.Device
import droidmony.Fleet
import droidmony.Settings
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * 容器下载/文档文件 <-> 真实手机「文件管理」实时双向映射桥接器。
 *
 * - 容器侧源目录：`<filesDir>/<id>/root/data/service/el2/100/hmdfs/account/files/Docs`
 *   （覆盖鸿蒙「文件管理 -> 我的手机」下的 Download、Documents、Desktop 及所有用户子目录，自动跳过隐藏/临时目录）。
 * - 真实手机目标目录：`/storage/emulated/0/Download/HarmonyOS/<安全容器名>/`
 *   （需授予「所有文件访问权限」；未授权时用户仍可通过 ContainerDocumentsProvider 在系统文件应用中零拷贝浏览）。
 * - 使用 Linux 原生 inotify（FileObserver）递归监听 + 350ms 防抖 + `(size, mtime)` 去重，零轮询、防循环、原子写入并自动触发 MediaScanner 刷新手机文件管理。
 */
object SharedFiles {
    private const val TAG = "msh.files"
    private const val RESERVE_BYTES = 512L shl 20 // 同步前至少保留 512 MiB 可用空间
    private const val BUF_SIZE = 256 * 1024
    private const val MTIME_EPSILON_MS = 2500L // Android FUSE 常见秒级时间戳精度容差

    private val IGNORED_DIR_NAMES = setOf(".Recent", ".Trash", ".thumbs", ".cache", ".backup", ".editData", "appdata")
    private val TEMP_SUFFIXES = listOf(".crdownload", ".part", ".tmp", ".download", ".downloading", ".msh-sync.tmp")

    data class SyncSummary(
        val toPhone: Int,
        val toContainer: Int,
        val totalFiles: Int,
        val phonePath: String,
        val permitted: Boolean,
        val error: String? = null,
    )

    /** 容器鸿蒙用户可见文档与下载目录根（包含 Download、Documents、Desktop）。 */
    fun containerDocsDir(c: Context, id: String): File {
        require(Fleet.valid(id)) { id }
        return File(Store.root(c, id), "data/service/el2/100/hmdfs/account/files/Docs")
    }

    /** 手机侧「文件管理 -> 下载 -> HarmonyOS」映射根目录。 */
    fun hostRoot(): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        "HarmonyOS",
    )

    /** 清洗容器名称作为手机文件夹名，防止非法路径字符或同名碰撞。 */
    fun safeFolderName(c: Context, id: String, rawName: String? = null): String {
        val name = (rawName ?: Store.conf(c, id)[Settings.NAME]).trim()
        val cleaned = name
            .replace(Regex("[/\\\\:*?\"<>|\\p{Cntrl}]+"), "_")
            .trim('.', ' ')
            .take(48)
            .ifEmpty { id }
        // 若存在其他容器使用相同显示名，自动追加容器 ID 后缀防互相覆盖
        val dup = try {
            Store.all(c).any { it.id != id && it.name.trim().equals(name, ignoreCase = true) }
        } catch (_: Exception) {
            false
        }
        return if (dup) "${cleaned}_$id" else cleaned
    }

    /** 目标手机映射目录，如 `/storage/emulated/0/Download/HarmonyOS/Pura 70 Pro+`。 */
    fun hostDir(c: Context, id: String, rawName: String? = null): File =
        File(hostRoot(), safeFolderName(c, id, rawName))

    /** 面向用户展示的简洁手机相对路径，如 `Download/HarmonyOS/Pura 70 Pro+`。 */
    fun displayPath(c: Context, id: String, rawName: String? = null): String =
        "Download/HarmonyOS/${safeFolderName(c, id, rawName)}"

    fun isEnabled(c: Context, id: String): Boolean = Store.conf(c, id).on(Settings.SHARE_FILES)

    fun hasStorageAccess(): Boolean = Limits.allFiles()

    private fun isIgnoredName(name: String): Boolean {
        if (name.isEmpty() || name.startsWith(".")) return true
        if (name in IGNORED_DIR_NAMES) return true
        val lower = name.lowercase()
        return TEMP_SUFFIXES.any { lower.endsWith(it) }
    }

    private fun isValidRelativePath(rel: String): Boolean {
        if (rel.isEmpty() || rel.startsWith("/") || rel.contains('\\')) return false
        return rel.split('/').none { it.isEmpty() || it == "." || it == ".." || isIgnoredName(it) }
    }

    /** 列出根目录下所有非隐藏/非临时普通文件（相对路径 -> File）。 */
    private fun scanFiles(root: File): Map<String, File> {
        val out = LinkedHashMap<String, File>()
        if (!root.isDirectory) return out
        fun walk(dir: File, prefix: String) {
            val list = dir.listFiles() ?: return
            for (f in list) {
                val n = f.name
                if (isIgnoredName(n)) continue
                if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
                val rel = if (prefix.isEmpty()) n else "$prefix/$n"
                if (f.isDirectory) walk(f, rel) else if (f.isFile) out[rel] = f
            }
        }
        walk(root, "")
        return out
    }

    private fun sameFile(a: File, b: File): Boolean {
        if (!a.isFile || !b.isFile) return false
        if (a.length() != b.length()) return false
        return abs(a.lastModified() - b.lastModified()) <= MTIME_EPSILON_MS
    }

    private fun ensureSpace(targetDir: File, needBytes: Long): Boolean {
        val probe = if (targetDir.exists()) targetDir else targetDir.parentFile ?: targetDir
        return try {
            val avail = StatFs(probe.path).availableBytes
            avail - needBytes >= RESERVE_BYTES
        } catch (_: Exception) {
            true
        }
    }

    /** 原子流式拷贝，保留 mtime 并按需触发 Android 媒体库扫描。 */
    private fun copyAtomic(c: Context, src: File, dst: File, notifyMedia: Boolean): Boolean {
        if (!src.isFile || isIgnoredName(src.name)) return false
        if (sameFile(src, dst)) return false
        val parent = dst.parentFile ?: return false
        if (!parent.exists() && !parent.mkdirs()) return false
        val len = src.length()
        if (!ensureSpace(parent, len)) {
            Log.w(TAG, "skip copy due to low space: ${src.name} ($len B)")
            return false
        }
        val tmp = File(parent, ".${dst.name}.msh-sync.tmp")
        try {
            val buf = ByteArray(BUF_SIZE)
            FileInputStream(src).use { input ->
                FileOutputStream(tmp).use { output ->
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                    }
                    output.fd.sync()
                }
            }
            val mtime = src.lastModified()
            if (mtime > 0L) tmp.setLastModified(mtime)
            if (dst.exists() && !dst.delete()) {
                // 部分 Android FUSE 上 renameTo 覆盖已存在文件可能失败，先删除再改名
                Log.w(TAG, "failed to replace existing ${dst.path}")
            }
            if (!tmp.renameTo(dst)) {
                tmp.delete()
                return false
            }
            if (mtime > 0L) dst.setLastModified(mtime)
            if (notifyMedia) {
                try {
                    MediaScannerConnection.scanFile(c.applicationContext, arrayOf(dst.path), null, null)
                } catch (_: Exception) {
                }
            }
            return true
        } catch (e: IOException) {
            tmp.delete()
            Log.w(TAG, "copyAtomic failed ${src.path} -> ${dst.path}: ${e.message}")
            return false
        }
    }

    /**
     * 对指定容器执行一次完整的双向增量同步：
     * - 容器侧新增/较新文件 -> 同步到真实手机 `Download/HarmonyOS/<容器名>/` 并通知媒体库刷新；
     * - 手机侧新增/较新文件 -> 同步回容器 `Docs/` 目录。
     */
    @JvmStatic
    fun syncNow(c: Context, id: String, name: String? = null): SyncSummary {
        val display = displayPath(c, id, name)
        if (!hasStorageAccess()) {
            val localCount = scanFiles(containerDocsDir(c, id)).size
            return SyncSummary(0, 0, localCount, display, permitted = false)
        }
        val srcRoot = containerDocsDir(c, id)
        val dstRoot = hostDir(c, id, name)
        try {
            srcRoot.mkdirs()
            File(srcRoot, "Download").mkdirs()
            File(srcRoot, "Documents").mkdirs()
            if (!dstRoot.exists() && !dstRoot.mkdirs()) {
                return SyncSummary(0, 0, 0, display, permitted = true, error = "cannot mkdir ${dstRoot.path}")
            }
            val cFiles = scanFiles(srcRoot)
            val hFiles = scanFiles(dstRoot)
            val allKeys = LinkedHashSet<String>(cFiles.size + hFiles.size).apply {
                addAll(cFiles.keys)
                addAll(hFiles.keys)
            }
            var toPhone = 0
            var toContainer = 0
            for (rel in allKeys) {
                if (!isValidRelativePath(rel)) continue
                val cf = cFiles[rel]
                val hf = hFiles[rel]
                when {
                    cf != null && hf == null -> {
                        if (copyAtomic(c, cf, File(dstRoot, rel), notifyMedia = true)) toPhone++
                    }
                    cf == null && hf != null -> {
                        if (copyAtomic(c, hf, File(srcRoot, rel), notifyMedia = false)) toContainer++
                    }
                    cf != null && hf != null -> {
                        if (!sameFile(cf, hf)) {
                            if (cf.lastModified() >= hf.lastModified()) {
                                if (copyAtomic(c, cf, hf, notifyMedia = true)) toPhone++
                            } else {
                                if (copyAtomic(c, hf, cf, notifyMedia = false)) toContainer++
                            }
                        }
                    }
                }
            }
            val total = scanFiles(dstRoot).size
            if (toPhone > 0 || toContainer > 0) {
                Log.i(TAG, "sync [$id] done: ->phone=$toPhone ->container=$toContainer total=$total ($display)")
            }
            return SyncSummary(toPhone, toContainer, total, display, permitted = true)
        } catch (e: Exception) {
            Log.w(TAG, "sync [$id] error", e)
            return SyncSummary(0, 0, 0, display, permitted = true, error = e.message ?: e.toString())
        }
    }

    /** 递归目录 FileObserver 管理器：实时监听新建子目录与文件落盘/移入，零定时轮询开销。 */
    private class TreeWatcher(
        private val root: File,
        private val onFileReady: (relPath: String) -> Unit,
    ) {
        private val observers = ConcurrentHashMap<String, FileObserver>()
        private val stopped = AtomicBoolean(false)

        fun start() {
            if (stopped.get() || !root.isDirectory) return
            attachDir(root, "")
        }

        private fun attachDir(dir: File, relPrefix: String) {
            if (stopped.get() || !dir.isDirectory) return
            val key = dir.absolutePath
            if (observers.containsKey(key)) return
            val mask = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO or FileObserver.CREATE
            val obs = object : FileObserver(dir, mask) {
                override fun onEvent(event: Int, path: String?) {
                    if (stopped.get() || path.isNullOrEmpty() || isIgnoredName(path)) return
                    val f = File(dir, path)
                    val rel = if (relPrefix.isEmpty()) path else "$relPrefix/$path"
                    if (f.isDirectory) {
                        if (!java.nio.file.Files.isSymbolicLink(f.toPath())) {
                            attachDir(f, rel)
                            // 子目录刚移入/创建时可能已有文件
                            f.listFiles()?.forEach { child ->
                                if (child.isFile && !isIgnoredName(child.name)) {
                                    onFileReady("$rel/${child.name}")
                                }
                            }
                        }
                    } else if (f.isFile && (event and (FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO)) != 0) {
                        onFileReady(rel)
                    }
                }
            }
            try {
                obs.startWatching()
                observers[key] = obs
            } catch (e: Exception) {
                Log.w(TAG, "watch failed on $key: ${e.message}")
            }
            dir.listFiles()?.forEach { child ->
                if (child.isDirectory && !isIgnoredName(child.name) && !java.nio.file.Files.isSymbolicLink(child.toPath())) {
                    val sub = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
                    attachDir(child, sub)
                }
            }
        }

        fun stop() {
            stopped.set(true)
            for (o in observers.values) {
                try { o.stopWatching() } catch (_: Exception) {}
            }
            observers.clear()
        }
    }

    /** 单个运行中容器的双向实时映射会话，由 Main.java 生命周期托管。 */
    class Session(private val c: Context, val id: String, private val name: String) {
        private val worker = Executors.newSingleThreadExecutor { r ->
            Thread(r, "msh-file-bridge-$id").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
        private val debounceThread = HandlerThread("msh-file-debounce-$id").apply { start() }
        private val debounce = Handler(debounceThread.looper)
        private val pending = ConcurrentHashMap<String, Runnable>()
        private val closed = AtomicBoolean(false)
        private var containerWatcher: TreeWatcher? = null
        private var hostWatcher: TreeWatcher? = null

        fun start() {
            if (closed.get() || !hasStorageAccess()) return
            worker.execute {
                if (closed.get()) return@execute
                syncNow(c, id, name)
                if (closed.get()) return@execute
                val srcRoot = containerDocsDir(c, id)
                val dstRoot = hostDir(c, id, name)
                containerWatcher = TreeWatcher(srcRoot) { rel -> schedule(rel, toPhone = true) }.also { it.start() }
                hostWatcher = TreeWatcher(dstRoot) { rel -> schedule(rel, toPhone = false) }.also { it.start() }
                Log.i(TAG, "bridge started [$id]: ${srcRoot.path} <-> ${dstRoot.path}")
            }
        }

        private fun schedule(rel: String, toPhone: Boolean) {
            if (closed.get() || !isValidRelativePath(rel)) return
            val key = (if (toPhone) "P:" else "C:") + rel
            pending.remove(key)?.let { debounce.removeCallbacks(it) }
            val task = Runnable {
                pending.remove(key)
                if (closed.get()) return@Runnable
                worker.execute {
                    if (closed.get() || !hasStorageAccess()) return@execute
                    val srcRoot = containerDocsDir(c, id)
                    val dstRoot = hostDir(c, id, name)
                    if (toPhone) {
                        copyAtomic(c, File(srcRoot, rel), File(dstRoot, rel), notifyMedia = true)
                    } else {
                        copyAtomic(c, File(dstRoot, rel), File(srcRoot, rel), notifyMedia = false)
                    }
                }
            }
            pending[key] = task
            debounce.postDelayed(task, 350L)
        }

        fun stop() {
            if (!closed.compareAndSet(false, true)) return
            pending.values.forEach { debounce.removeCallbacks(it) }
            pending.clear()
            containerWatcher?.stop(); containerWatcher = null
            hostWatcher?.stop(); hostWatcher = null
            debounceThread.quitSafely()
            worker.shutdownNow()
        }
    }

    @Volatile private var active: Session? = null

    /** 由 Main.java 在容器启动或设置变更时调用：按当前配置自动启停实时映射。 */
    @JvmStatic
    @Synchronized
    fun update(c: Context, id: String, enabled: Boolean, name: String) {
        if (!enabled || !hasStorageAccess()) {
            stop()
            return
        }
        val cur = active
        if (cur != null && cur.id == id) return
        stop()
        active = Session(c.applicationContext, id, name).also { it.start() }
    }

    @JvmStatic
    @Synchronized
    fun stop() {
        active?.stop()
        active = null
    }
}
