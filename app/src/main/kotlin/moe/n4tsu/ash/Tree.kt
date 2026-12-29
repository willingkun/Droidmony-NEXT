package moe.n4tsu.ash

import android.content.Context
import android.system.Os
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** The files of a device as HarmonyOS sees them, for looking and changing. Paths are words joined with '/', "" is the root. */
class Tree(private val c: Context, val id: String) {
    private val root = Store.root(c, id); private val kept = File(c.filesDir, "devices/$id.backup")
    class Entry(val name: String, val path: String, val folder: Boolean, val size: Long, val time: Long, val link: String?, val hidden: Boolean)

    /** The security chip's secrets are nobody's business, and changing them would make the data unreadable. */
    private fun secret(p: String) = p == "dev/msh_tee" || p.startsWith("dev/msh_tee/")
    /** Follows links as HarmonyOS does: one to /system/bin means the device's own /system/bin. */
    fun real(path: String): File { var at = root; var n = 0; val todo = ArrayDeque(path.split('/').filter { it.isNotEmpty() && it != "." }); val names = ArrayList<String>()
        while (todo.isNotEmpty()) { val w = todo.removeFirst(); if (w == "..") { if (names.isNotEmpty()) names.removeAt(names.size - 1); at = File(root, names.joinToString("/")); continue }; val f = File(at, w)
            if (Files.isSymbolicLink(f.toPath())) { val t = Os.readlink(f.path); if (t.startsWith(c.filesDir.path + "/") || t.startsWith("/data/data/")) { names += w; at = f; continue }; if (++n > 20) throw IOException("links"); if (t.startsWith("/")) { names.clear(); at = root }; todo.addAll(0, t.split('/').filter { it.isNotEmpty() && it != "." }); continue }
            names += w; at = File(root, names.joinToString("/")) }
        if (secret(names.joinToString("/"))) throw IOException("dev/msh_tee")
        // S-05：解析真实 canonical 路径二次校验，防止经由宿主绝对路径符号链接绕过 dev/msh_tee 保护或越出应用数据目录
        val canon = at.canonicalPath
        val rootCanon = root.canonicalPath
        val filesCanon = c.filesDir.canonicalPath
        if (canon != filesCanon && !canon.startsWith("$filesCanon/")) throw IOException("outside")
        if (canon == rootCanon || canon.startsWith("$rootCanon/")) {
            val rel = canon.removePrefix(rootCanon).trimStart('/')
            if (secret(rel)) throw IOException("dev/msh_tee")
        } else if ("/dev/msh_tee" in canon) {
            throw IOException("dev/msh_tee")
        }
        return at }
    private fun name(f: File) = f.path.removePrefix(root.path).trimStart('/')
    fun list(path: String): List<Entry> { val dir = real(path); val p = name(dir); return (dir.listFiles() ?: throw IOException(if (dir.exists()) "not readable" else "missing")).mapNotNull { f -> val q = if (p.isEmpty()) f.name else "$p/${f.name}"; if (secret(q)) return@mapNotNull null; val l = if (Files.isSymbolicLink(f.toPath())) Os.readlink(f.path).takeUnless { it.startsWith("/data/") } else null; val r = if (l == null) f else try { real(q) } catch (e: IOException) { f }; Entry(f.name, q, r.isDirectory, r.length(), r.lastModified(), l, f.name.startsWith(".")) }.sortedWith(compareBy({ !it.folder }, { it.name.lowercase() })) }

    /** Whether a file lies among the system files that belong to another device. */
    fun shared(path: String): Boolean { val f = real(path); return !f.canonicalPath.startsWith(root.canonicalPath + "/") }
    /** Gives this device a folder of its own in place of the link to the other's, down to the one with the file; what is beside the way stays shared. */
    private fun own(path: String) { val w = path.split('/'); var p = ""; for (i in 0 until w.size) { p = if (i == 0) w[0] else "$p/${w[i]}"; val f = File(root, p); if (!Files.isSymbolicLink(f.toPath())) continue; val t = Os.readlink(f.path); if (!t.startsWith("/data/")) continue; val from = File(t); val n = File(f.path + ".own"); if (n.exists()) n.deleteRecursively()
            if (from.isDirectory) { if (!n.mkdir()) throw IOException("$n"); for (x in from.listFiles() ?: throw IOException("$from")) Os.symlink(if (Files.isSymbolicLink(x.toPath())) Os.readlink(x.path) else x.path, File(n, x.name).path) } else copy(from, n); if (!f.delete() || !n.renameTo(f)) throw IOException("$f") } }
    private fun copy(a: File, b: File) { val p = ProcessBuilder("/system/bin/cp", "-a", a.path, b.path).redirectErrorStream(true).start(); val t = p.inputStream.bufferedReader().readText(); if (p.waitFor() != 0) throw IOException(t.trim().take(200)) }

    fun backup(path: String) = File(kept, name(real(path))).let { if (it.isFile) it else null }
    /** Changes a file; the first time, the firmware's version is put aside. */
    fun write(path: String, from: (java.io.OutputStream) -> Unit) { val q = name(real(path)); val was = real(q); if (was.isDirectory) throw IOException("folder"); val k = File(kept, q); if (was.exists() && !k.exists()) { k.parentFile!!.mkdirs(); copy(was, k) }; own(q); val f = File(root, q); val n = File(f.path + ".new"); if (f.exists()) copy(f, n); try { n.outputStream().use(from); if (!n.renameTo(f)) throw IOException("$f") } finally { n.delete() } }
    fun restore(path: String) { val k = backup(path) ?: return; val f = File(root, name(real(path))); val n = File(f.path + ".new"); copy(k, n); if (!n.renameTo(f)) throw IOException("$f"); k.delete() }
    fun delete(path: String) { val f = real(path); if (f == root || shared(name(f))) throw IOException("shared"); if (f.isDirectory && !(f.list()?.isEmpty() ?: false)) throw IOException("not empty"); if (f.isFile) { val k = File(kept, name(f)); if (!k.exists()) { k.parentFile!!.mkdirs(); copy(f, k) } }; if (!f.delete()) throw IOException("$f") }
    fun forget() { kept.deleteRecursively() }
}
