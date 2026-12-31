package droidmony

import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.zip.Inflater

/** An update package as HUAWEI's server offers it. */
class Offer(val id: String, val name: String, val version: String, val kind: String, val model: String, val url: String, val size: Long)

/** Where a package comes from: a file, or a server. Both can be read from any place. */
interface Source : Closeable { val size: Long; fun open(at: Long): InputStream; override fun close() {} }

class FileSource(private val channel: FileChannel, private val closer: Closeable? = null) : Source {
    override val size = channel.size()
    override fun open(at: Long) = object : InputStream() { var p = at
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, o: Int, n: Int): Int { if (n == 0) return 0; val k = channel.read(ByteBuffer.wrap(b, o, n), p); if (k > 0) p += k; return k } }
    override fun close() { try { closer?.close() ?: channel.close() } catch (_: IOException) {} }
}

/**
 * Only over https, only from HUAWEI's servers. The server gives each connection about 4 MB/s, however fast the line is; so a long read is made of many small parts
 * that are fetched side by side and handed over in order. A part that breaks is fetched again from where it was, for some minutes, as long as the file there is still the same.
 */
class NetSource(address: String, private val stop: () -> Boolean = { false }, private val waiting: (Boolean) -> Unit = {}, private val patience: Long = 300_000, private val lines: Int = LINES, private val dial: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }) : Source {
    private val url = URL(clean(address)); @Volatile private var tag = ""
    /** 服务端返回的 ETag，用于本地 .part 断点续传一致性校验。 */
    val etag: String get() = tag
    override val size: Long
    init { val c = connect(0, 0); try { val r = c.getHeaderField("Content-Range") ?: throw IOException("the server does not send parts of a file"); size = r.substringAfterLast('/').toLongOrNull() ?: throw IOException(r); tag = c.getHeaderField("ETag") ?: "" } finally { c.disconnect() } }
    private fun connect(from: Long, to: Long): HttpURLConnection { val c = dial(url); c.connectTimeout = 15000; c.readTimeout = 20000; c.instanceFollowRedirects = false; c.setRequestProperty("Range", "bytes=$from-$to"); c.setRequestProperty("Accept-Encoding", "identity")
        val k = c.responseCode; if (k != 206) { c.disconnect(); if (k in 400..499 && k != 408 && k != 429 || k in 300..399 || k == 200) throw Final("the server answered $k"); throw IOException("the server answered $k") }; if (tag.isNotEmpty() && (c.getHeaderField("ETag") ?: "") != tag) { c.disconnect(); throw Final("the file on the server has changed") }
        if (c.getHeaderField("Content-Range")?.startsWith("bytes $from-") != true) { c.disconnect(); throw IOException("the server sent another part") }; return c }
    private class Final(m: String) : IOException(m)
    private class Piece(val from: Long, val n: Int, val b: ByteArray) { var have = 0; var bad: IOException? = null }

    override fun open(at: Long): InputStream = Flow(at)
    /** The parts from `at` on. It begins with one small part alone, so that a look at a table does not start a flood; each further one is larger, and only then many run at once. */
    private inner class Flow(at: Long) : InputStream() {
        private val lock = Object(); private val order = ArrayDeque<Piece>(); private val todo = ArrayDeque<Piece>(); private val spare = ArrayDeque<ByteArray>(); private var ahead = at; private var given = 0; private var off = 0; private var closed = false; private var threads = 0; private var troubled = 0; private var told = false
        /** Under the lock: as many parts as may lie in memory. */
        private fun plan() { while (!closed && ahead < size && order.size < (if (given < 2) 1 else lines + SPARE)) { val n = minOf(size - ahead, if (given < 2) FIRST.toLong() else PART.toLong()).toInt(); val b = if (n > FIRST) spare.removeFirstOrNull() ?: ByteArray(PART) else ByteArray(n); val p = Piece(ahead, n, b); ahead += n; given++; order.add(p); todo.add(p); if (threads < lines && threads < order.size) { threads++; Thread({ work() }, "part").apply { isDaemon = true; start() } } }; lock.notifyAll() }
        private fun work() { while (true) { val p = synchronized(lock) { while (todo.isEmpty() && !closed) lock.wait(); if (closed) return; todo.removeFirst() }; fetch(p) } }
        private fun over() = stop() || synchronized(lock) { closed }
        private fun fetch(p: Piece) { var since = 0L; var rest = 1000L; try { while (p.have < p.n) { if (over()) return
            var c: HttpURLConnection? = null; try { c = connect(p.from + p.have, p.from + p.n - 1); val i = c.inputStream; while (p.have < p.n) { if (over()) { c.disconnect(); return }; val k = i.read(p.b, p.have, minOf(p.n - p.have, 1 shl 16)); if (k < 0) throw IOException("the connection ended early"); synchronized(lock) { p.have += k; if (since != 0L) { since = 0; rest = 1000; troubled-- }; if (order.firstOrNull() === p) lock.notifyAll() } }; if (i.read() < 0) i.close() else c.disconnect() }
            catch (e: IOException) { c?.disconnect(); if (e is Final) throw e; if (p.have >= p.n) return; val now = System.nanoTime() / 1_000_000; if (since == 0L) { since = now; synchronized(lock) { troubled++ } } else if (now - since > patience) throw e; var w = rest; while (w > 0 && !over()) { Thread.sleep(minOf(200, w)); w -= 200 }; rest = minOf(rest * 2, 15000) } } }
            catch (e: Throwable) { synchronized(lock) { p.bad = e as? IOException ?: IOException(e.toString()); lock.notifyAll() } } finally { if (since != 0L) synchronized(lock) { troubled-- } } }
        private fun tell(x: Boolean) { if (x != told) { told = x; waiting(x) } }
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, o: Int, n: Int): Int { if (n == 0) return 0; while (true) { var stuck = false
            synchronized(lock) { if (closed) throw IOException("closed"); if (order.isEmpty()) { if (ahead >= size) return -1; plan() }; val p = order.first(); if (p.have > off) { val k = minOf(n, p.have - off); System.arraycopy(p.b, off, b, o, k); off += k; if (off == p.n) { order.removeFirst(); off = 0; if (p.b.size == PART) spare.add(p.b); plan() }; stuck = false; return k.also { if (told) { told = false; waiting(false) } } }
                p.bad?.let { throw it }; if (stop()) throw InterruptedIOException("stopped"); lock.wait(200); stuck = p.have <= off && troubled > 0 }
            if (stuck) tell(true) } }
        override fun close() { synchronized(lock) { closed = true; todo.clear(); order.clear(); spare.clear(); lock.notifyAll() } }
    }

    companion object {
        /** Connections at once, parts that may wait beside them, and how large a part is: at most (LINES + SPARE) * PART in memory. */
        const val LINES = 16; private const val SPARE = 8; private const val PART = 2 shl 20; private const val FIRST = 256 shl 10
        init { if (System.getProperty("http.maxConnections") == null) System.setProperty("http.maxConnections", "$LINES") } // each connection is used again for the next part
        private val hosts = listOf("dbankcdn.com", "dbankcdn.cn", "hicloud.com", "huawei.com")
        /** The address as it will be used: always encrypted, or an error in words. */
        fun clean(a: String): String { val u = try { URL(a.trim()) } catch (e: Exception) { throw IOException("not an address") }; if (u.protocol != "http" && u.protocol != "https" || u.userInfo != null || u.port != -1 || hosts.none { u.host.equals(it, true) || u.host.endsWith(".$it", true) }) throw IOException("not one of HUAWEI's servers"); return "https://${u.host}${u.file}" }
        fun good(a: String) = try { clean(a); true } catch (e: IOException) { false }
    }
}

/** What a package says about itself, and where its big file lies. */
class Pack(val model: String, val code: String, val at: Long, val packed: Long, val size: Long) {
    /** 20700107 is 7.0.0.107 */
    val version get() = Regex("^\\d(\\d\\d)(\\d)(\\d)(\\d{3})$").find(code.trim())?.let { m -> m.groupValues.drop(1).joinToString(".") { it.toInt().toString() } } ?: code
    val offer get() = Firmware.offers.firstOrNull { o -> o.model.split(';').any { it.isNotEmpty() && it in model.split(';') } }
}

object Firmware {
    private const val HOST = "https://update.dbankcdn.com/download/data/pub_13/HWHOTA_hota_900_9"
    val offers = listOf(
        Offer("pura70-7.0.0.107", "Pura 70 Pro+", "7.0.0.107 SP8", "phone", "HBN-AL00;HBN-AL10;HBN-AL80", "$HOST/6e/v3/v8JuxUb2TBejup8P2vgrrQ/full/update_full_base.zip", 7050120690),
        Offer("matebook-7.0.0.105", "MateBook Pro", "7.0.0.105 SP10", "pc", "HAD-W24", "$HOST/b3/v3/1T3Rl5lJSrmu4ysms3HOZw/full/update_full_base.zip", 11960779168),
    )
    /** Room it takes while it is made, and afterwards: measured with the two above (GB as Android counts). */
    fun room(kind: String): Pair<Long, Long> = if (kind == "pc") 21_500_000_000 to 12_500_000_000 else 13_000_000_000 to 11_500_000_000
    /** 本地固件扫描的最小文件体积阈值（512 MB），用于快速跳过普通小压缩包。 */
    const val MIN_PACKAGE_BYTES = 512L shl 20

    /** 生成共享固件目录中的标准文件名，便于跨版本/换包名自动识别复用。 */
    fun cacheName(url: String? = null, offer: Offer? = null, pack: Pack? = null, fallback: String = "update_full_base.zip"): String {
        fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_', '.')
        if (offer != null) return "Droidmony_${safe(offer.id)}_update_full_base.zip"
        if (pack != null) {
            pack.offer?.let { return "Droidmony_${safe(it.id)}_update_full_base.zip" }
            val m = safe(pack.model.substringBefore(';')).ifEmpty { "HarmonyOS" }
            val v = safe(pack.version).ifEmpty { "pkg" }
            return "Droidmony_${m}_${v}.zip"
        }
        if (!url.isNullOrBlank()) {
            val h = MessageDigest.getInstance("SHA-256").digest(url.trim().toByteArray()).take(4).joinToString("") { "%02x".format(it) }
            val base = safe(url.substringAfterLast('/').substringBefore('?')).let { if (it.endsWith(".zip", true)) it else "update_full_base.zip" }.takeLast(48)
            return "Droidmony_${h}_$base"
        }
        val clean = safe(fallback).ifEmpty { "update_full_base.zip" }
        return if (clean.endsWith(".zip", true)) clean else "$clean.zip"
    }

    /**
     * 将远端固件完整下载到本地文件 target（先写入 .part 并记录 .meta，支持断点续传与 ETag 校验），
     * 下载完成后执行 ZIP 尾部与 update.bin 结构校验并原子就位。若中途停止则保留 .part 供下次续传。
     */
    fun download(s: Source, target: File, url: String = "", etag: String = "", stop: () -> Boolean = { false }, progress: (Long) -> Unit = {}): Pack {
        target.parentFile?.mkdirs()
        if (target.isFile && target.length() == s.size) {
            try {
                val existing = RandomAccessFile(target, "r").use { look(FileSource(it.channel)) }
                progress(s.size); return existing
            } catch (_: IOException) { /* 既有文件损坏则重新下载覆盖 */ }
        }
        val part = File(target.parentFile, target.name + ".part")
        val meta = File(target.parentFile, target.name + ".meta")
        var offset = 0L
        if (part.isFile && meta.isFile) {
            val m = try { Settings(meta.readText()) } catch (_: IOException) { Settings() }
            val sameSize = m["size"].toLongOrNull() == s.size
            val sameUrl = url.isEmpty() || m["url"] == url
            val sameTag = etag.isEmpty() || m["etag"].isEmpty() || m["etag"] == etag
            val have = part.length()
            if (sameSize && sameUrl && sameTag && have in 1L..s.size) offset = have
        }
        if (offset < s.size) {
            val m = Settings().apply { this["url"] = url; this["size"] = "${s.size}"; if (etag.isNotEmpty()) this["etag"] = etag }
            try { meta.writeText(m.toString()) } catch (_: IOException) {}
            RandomAccessFile(part, "rw").use { out ->
                out.setLength(offset); out.seek(offset)
                if (offset > 0) progress(offset)
                val buf = ByteArray(1 shl 18)
                var written = offset
                s.open(offset).use { input ->
                    while (written < s.size) {
                        if (stop()) throw InterruptedIOException("stopped")
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), s.size - written).toInt())
                        if (n < 0) throw EOFException("the package is cut off")
                        out.write(buf, 0, n); written += n; progress(written)
                    }
                }
                out.fd.sync()
            }
        } else {
            progress(s.size)
        }
        val pack = try {
            RandomAccessFile(part, "r").use { look(FileSource(it.channel)) }
        } catch (e: IOException) {
            part.delete(); meta.delete(); throw e
        }
        moveAtomically(part, target); meta.delete()
        return pack
    }

    /** 将任意 Source（例如 SAF Uri 或跨卷文件）安全复制到目标缓存文件，校验通过后原子就位；中断时清理临时文件。 */
    fun copyTo(src: Source, target: File, stop: () -> Boolean = { false }, progress: (Long) -> Unit = {}): Pack {
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, target.name + ".copy." + System.nanoTime())
        try {
            RandomAccessFile(part, "rw").use { out ->
                val buf = ByteArray(1 shl 18)
                var written = 0L
                src.open(0).use { input ->
                    while (written < src.size) {
                        if (stop()) throw InterruptedIOException("stopped")
                        val n = input.read(buf, 0, minOf(buf.size.toLong(), src.size - written).toInt())
                        if (n < 0) throw EOFException("the package is cut off")
                        out.write(buf, 0, n); written += n; progress(written)
                    }
                }
                out.fd.sync()
            }
            val pack = RandomAccessFile(part, "r").use { look(FileSource(it.channel)) }
            moveAtomically(part, target)
            return pack
        } catch (e: Throwable) {
            part.delete(); throw e
        }
    }

    private fun moveAtomically(from: File, to: File) {
        try {
            java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            try {
                java.nio.file.Files.move(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            } catch (_: IOException) {
                if (to.exists()) to.delete()
                if (!from.renameTo(to)) throw IOException("cannot move ${from.name} to ${to.name}")
            }
        }
    }

    private fun InputStream.full(n: Int): ByteArray { val b = ByteArray(n); var k = 0; while (k < n) { val r = read(b, k, n - k); if (r < 0) throw EOFException("the package is cut off"); k += r }; return b }
    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

    /** Reads the table at the end of the zip. */
    fun look(s: Source): Pack {
        val n = minOf(s.size, 70000L).toInt(); val from = s.size - n; val t = s.open(from).use { it.full(n) }; val b = le(t)
        val e = (n - 22 downTo 0).firstOrNull { b.getInt(it) == 0x06054b50 && it + 22 + (b.getShort(it + 20).toInt() and 0xffff) == n } ?: throw IOException("not an update package (no zip)")
        var count = b.getShort(e + 10).toLong() and 0xffff; var size = b.getInt(e + 12).toLong() and 0xffffffff; var at = b.getInt(e + 16).toLong() and 0xffffffff
        if (count == 0xffffL || size == 0xffffffff || at == 0xffffffff) { if (e < 20 || b.getInt(e - 20) != 0x07064b50) throw IOException("not an update package"); val z = le(s.open(b.getLong(e - 12)).use { it.full(56) }); if (z.getInt(0) != 0x06064b50) throw IOException("not an update package"); count = z.getLong(32); size = z.getLong(40); at = z.getLong(48) }
        if (size > 1 shl 20 || count > 1000 || at < 0 || at > s.size - size) throw IOException("not an update package"); val d = le(s.open(at).use { it.full(size.toInt()) }); var p = 0; var info = ""; var big: LongArray? = null
        repeat(count.toInt()) { if (p + 46 > size || d.getInt(p) != 0x02014b50) throw IOException("a damaged zip"); val how = d.getShort(p + 10).toInt(); var packed = d.getInt(p + 20).toLong() and 0xffffffff; var plain = d.getInt(p + 24).toLong() and 0xffffffff; val nl = d.getShort(p + 28).toInt() and 0xffff; val xl = d.getShort(p + 30).toInt() and 0xffff; val cl = d.getShort(p + 32).toInt() and 0xffff; var where = d.getInt(p + 42).toLong() and 0xffffffff
            val name = String(d.array(), p + 46, nl); var x = p + 46 + nl; val end = x + xl; while (x + 4 <= end) { val id = d.getShort(x).toInt() and 0xffff; val l = d.getShort(x + 2).toInt() and 0xffff; if (id == 1) { var q = x + 4; if (plain == 0xffffffff) { plain = d.getLong(q); q += 8 }; if (packed == 0xffffffff) { packed = d.getLong(q); q += 8 }; if (where == 0xffffffff) where = d.getLong(q) }; x += 4 + l }; p = end + cl
            if (name == "update.bin" || name == "package_info" || name == "packageinfo.mbn") { val h = le(s.open(where).use { it.full(30) }); if (h.getInt(0) != 0x04034b50) throw IOException("a damaged zip"); val body = where + 30 + (h.getShort(26).toInt() and 0xffff) + (h.getShort(28).toInt() and 0xffff); if (body + packed > s.size) throw IOException("the package is cut off")
                if (name == "update.bin") { if (how != 8) throw IOException("update.bin is packed in a way not known here ($how)"); big = longArrayOf(body, packed, plain) } else if (info.isEmpty() && packed < 65536) { val raw = s.open(body).use { it.full(packed.toInt()) }; info = if (how == 0) String(raw) else { val i = Inflater(true); i.setInput(raw + 0); val o = ByteArray(65536); String(o, 0, i.inflate(o)).also { i.end() } } } } }
        val u = big ?: throw IOException("no update.bin: not a full update package"); val i = Settings(info); return Pack(i["deviceModel"], i["versionCode"], u[0], u[1], u[2])
    }

    class Part(val name: String, val at: Long, val size: Long, val sha: String)
    /** The list at the head of update.bin. The files follow it without a gap, at the very end of update.bin. */
    fun parts(head: ByteArray, whole: Long): List<Part> { val b = le(head); var p = 0; while (p + 4 <= head.size) { val t = b.getShort(p).toInt() and 0xffff; val l = b.getShort(p + 2).toInt() and 0xffff
        if (t == 5) { if (l % 87 != 0 || p + 4 + l > head.size) break; val r = (0 until l / 87).map { k -> val o = p + 4 + k * 87; Triple(String(head, o, 32).substringBefore('\u0000').trimStart('/'), b.getLong(o + 47), head.copyOfRange(o + 55, o + 87).joinToString("") { "%02x".format(it) }) }
            var at = whole - r.sumOf { it.second }; if (r.any { it.second < 0 } || at < p + 4 + l || at > head.size + 65536) break; return r.map { (n, s, h) -> Part(n, at, s, h).also { at += s } } }; p += 4 + l }; throw IOException("update.bin has a form not known here") }

    /** The image files that make a HarmonyOS, by the name in the package. Machines with two sets of the recovery's system name the first one ..._a. */
    val wanted = listOf("system", "chip_prod", "sys_prod", "vendor", "cust", "updater_ramdisk", "updater_ramdisk_a")

    /**
     * Goes through the package once from front to back and hands over each wanted image as a file, checked against the sum in the package; what is not needed is not even written.
     * `take` gets the file and has to delete it. Places full of zeros take no room.
     */
    fun unpack(s: Source, p: Pack, dir: File, progress: (Long) -> Unit, take: (String, File) -> Unit) {
        val z = Inflater(true); val inb = ByteArray(1 shl 18); val out = ByteArray(1 shl 20); var pos = 0L; var used = 0L; var head = ByteArrayOutputStream(); var plan: MutableList<Part>? = null; val sum = MessageDigest.getInstance("SHA-256"); var f: RandomAccessFile? = null; var file: File? = null
        fun give(b: ByteArray, o: Int, n: Int, from: Long) { val l = plan!!; val end = from + n
            while (l.isNotEmpty() && l[0].at < end) { val w = l[0]; if (f == null) { file = File(dir, w.name + ".image").also { it.delete() }; f = RandomAccessFile(file!!, "rw"); f!!.setLength(w.size); sum.reset() }
                val a = maxOf(0L, w.at - from).toInt(); val e = minOf(n.toLong(), w.at + w.size - from).toInt(); sum.update(b, o + a, e - a); var q = a; val done = from - w.at
                while (q < e) { val k = minOf(65536 - ((done + q) and 65535).toInt(), e - q); if (!empty(b, o + q, k)) { f!!.seek(done + q); f!!.write(b, o + q, k) }; q += k }
                if (w.at + w.size > end) return; f!!.close(); f = null; if (sum.digest().joinToString("") { "%02x".format(it) } != w.sha) { file!!.delete(); throw IOException("${w.name}: damaged (its sum is wrong)") }; l.removeAt(0); take(w.name, file!!) } }
        try { s.open(p.at).use { i -> while (plan == null || plan!!.isNotEmpty()) { if (z.needsInput()) { val k = i.read(inb, 0, minOf(inb.size.toLong(), p.packed - used).toInt()); if (k <= 0) throw EOFException("the package is cut off"); used += k; z.setInput(inb, 0, k); progress(used) }
            val n = z.inflate(out); if (n == 0) { if (z.finished()) throw EOFException("the package is cut off"); continue }
            if (plan == null) { head.write(out, 0, n); if (head.size() < 65536) { pos += n; continue }; val h = head.toByteArray(); head = ByteArrayOutputStream(); val all = parts(h, p.size); plan = all.filter { it.name in wanted }.toMutableList(); if (listOf("system", "vendor", "sys_prod", "chip_prod").any { x -> all.none { it.name == x } }) throw IOException("not a full package of HarmonyOS"); give(h, 0, h.size, 0) } else give(out, 0, n, pos)
            pos += n } } } catch (e: java.util.zip.DataFormatException) { throw IOException("the package is damaged") } finally { z.end(); try { f?.close() } catch (e: IOException) { } }
    }
    private fun empty(b: ByteArray, o: Int, n: Int): Boolean { if (b[o].toInt() != 0 || b[o + n - 1].toInt() != 0 || b[o + n / 2].toInt() != 0) return false; for (i in o until o + n) if (b[i].toInt() != 0) return false; return true }

    // ---- archives ----
    /** A path below a folder; what would lead out of it is refused. */
    private fun below(root: File, name: String): File? { val w = name.split('/').filter { it.isNotEmpty() && it != "." }; if (".." in w) throw IOException("a bad path: $name"); if (w.isEmpty()) return null; var f = root; for (x in w.dropLast(1)) { f = File(f, x); if (java.nio.file.Files.isSymbolicLink(f.toPath())) throw IOException("a link on the way: $name"); f.mkdirs() }; return File(f, w.last()) }
    private fun place(f: File) { val p = f.toPath(); if (java.nio.file.Files.isSymbolicLink(p) || f.isFile) java.nio.file.Files.delete(p) }
    private fun link(f: File, to: String) { place(f); java.nio.file.Files.createSymbolicLink(f.toPath(), java.nio.file.Paths.get(to)) }

    // ---- Droidmony's own files, which come as an archive (tools/pack.sh) ----
    /** Check the whole gzip stream, including its trailer, before downloading or extracting a firmware. */
    fun checkArchive(source: InputStream) {
        source.use { raw ->
            java.util.zip.GZIPInputStream(raw, 65536).use { gzip ->
                val buffer = ByteArray(65536)
                var size = 0L
                while (true) {
                    val n = gzip.read(buffer)
                    if (n < 0) break
                    size += n
                }
                if (size < 512) throw EOFException("msh.bin: missing tar header")
            }
        }
    }

    /** Goes through a tar archive (ustar): name, kind, mode, link and content of each entry. */
    private class Entry(val name: String, val kind: Char, val run: Boolean, val link: String, val size: Long)
    private fun walk(i: InputStream, each: (Entry, InputStream) -> Unit) { while (true) { val h = try { i.full(512) } catch (e: EOFException) { return }; if (h[0].toInt() == 0) return; fun s(o: Int, n: Int) = String(h, o, n).substringBefore('\u0000')
        val size = s(124, 12).trim().ifEmpty { "0" }.toLong(8); var left = size; val b = ByteArray(65536)
        val body = object : InputStream() { override fun read(): Int { val o = ByteArray(1); return if (read(o, 0, 1) < 0) -1 else o[0].toInt() and 255 }; override fun read(x: ByteArray, o: Int, n: Int): Int { if (left == 0L) return -1; val k = i.read(x, o, minOf(n.toLong(), left).toInt()); if (k < 0) throw EOFException("the archive is cut off"); left -= k; return k } }
        each(Entry((s(345, 155).let { if (it.isEmpty()) "" else "$it/" } + s(0, 100)).removePrefix("./"), h[156].toInt().toChar(), s(100, 8).trim().toIntOrNull(8)?.and(64) ?: 0 != 0, s(157, 100), size), body)
        while (body.read(b) > 0) { }; left = (512 - size % 512) % 512; while (left > 0) body.read(b, 0, left.toInt()) } }

    /** Lays what the archive has below `top` over a folder. Each file is finished before it takes the place of the old one, which a running program may still use. `where`: other places for some of them, or none. */
    fun lay(i: InputStream, top: String, root: File, where: (String) -> File? = { below(root, it) }) = walk(i) { e, body -> val f = if (e.name.startsWith("$top/") && e.name.length > top.length + 1) where(e.name.substring(top.length + 1).trimEnd('/')) else null
        if (f != null) when (e.kind) { '5' -> f.mkdirs(); '2' -> link(f, e.link); '0', '\u0000' -> put(f, e.run) { body.copyTo(it) } } }
    private fun put(f: File, run: Boolean, from: (OutputStream) -> Unit) { val n = File(f.path + ".msh-new"); try { n.outputStream().use(from); if (run) n.setExecutable(true, false); java.nio.file.Files.move(n.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE) } finally { n.delete() } }
    private fun there(f: File) = f.isFile || java.nio.file.Files.isSymbolicLink(f.toPath())

    /**
     * Puts Droidmony's files into a container, and changes those of the firmware that need it: when it is made (`first`) and again whenever the app brings others. `laid` lists them. What they cover, and what is changed, is put aside in `original` before,
     * so that a file a later version no longer brings gives its place back, and changes are always made to the firmware's own text. A file the user has changed stays as it is; the new one becomes its original (`edited`).
     * Folders that are links to another container's are left to that one.
     */
    fun overlay(dir: File, kind: String, edited: File?, first: Boolean, ear: Upgrade.Ear = Upgrade.Ear { _, _, _ -> }, mine: () -> InputStream) {
        val root = File(dir, "root"); val rootPath = root.toPath().normalize(); val list = File(dir, "laid"); val aside = File(dir, "original"); val tops = listOf("root", if (kind == "pc") "pc" else "phone"); val was = if (list.isFile) list.readLines().filter { it.isNotEmpty() }.toSet() else emptySet(); val sure = first || list.isFile // else it is not known which files are the firmware's
        fun inRoot(f: File) = f.toPath().normalize().startsWith(rootPath)
        fun way(p: String): File? { val w = p.split('/'); var f = root; for (x in w.dropLast(1)) { f = File(f, x); if (java.nio.file.Files.isSymbolicLink(f.toPath())) return null }; val e = edited?.let { File(it, p) }; return if (e != null && e.isFile) e else below(root, p) }
        fun away(p: String, copy: Boolean) { val o = File(aside, p); val f = way(p) ?: return; if (there(o) || !there(f)) return; o.parentFile.mkdirs(); if (copy || !inRoot(f)) put(o, f.canExecute()) { x -> f.inputStream().use { it.copyTo(x) } } else java.nio.file.Files.move(f.toPath(), o.toPath()) }
        fun save(l: Set<String>) { put(list, false) { o -> o.write(l.sorted().joinToString("") { "$it\n" }.toByteArray()) } }
        val now = LinkedHashSet<String>(); val numbers = HashMap<String, String>()
        mine().use { walk(it) { e, body -> val top = e.name.substringBefore('/'); val p = e.name.substringAfter('/', ""); if (p.isNotEmpty() && e.kind != '5') { if (top in tops) now += p; if (top == "numbers") numbers[p] = String(body.readBytes()) } } }
        val hosts = "vendor/etc/init.msh.cfg"; val before = if (sure) null else way(hosts)?.let { if (it.isFile) it.readText() else null }
        ear.at(Upgrade.Part.KEEP, 0, 0); if (sure) for (p in now) if (p !in was) away(p, false)
        save(was + now); var n = 0; for (t in tops) mine().use { lay(it, t, root) { p -> if (p in now) ear.at(Upgrade.Part.FILES, minOf(++n, now.size), now.size); way(p) } }; ear.at(Upgrade.Part.LIBRARY, 0, 0)
        // 仅替换窗口管理器的 motion 插件（其他客户端仍用固件的 motion agent）。平板与手机一样由 Android Activity 方向
        // 旋转（Main.applyOrientation 按 Settings.ORIENT 调 setRequestedOrientation），触摸与画面经 Panel/rotation() 映射回
        // 物理面板坐标并写 /dev/msh/rotation，窗口管理器需同步该旋转值；PC（kind == "pc"）固定横屏逻辑桌面，不打此补丁。
        val sdk = "system/lib64/platformsdk"; val rotation = "$sdk/libmsh_rotation.z.so"
        if (kind != "pc" && rotation in now) {
            val from = "/$sdk/libmotion_agent.z.so\u0000"; val to = "/$rotation\u0000".toByteArray()
            check(from.length == to.size)
            for (p in listOf("$sdk/libscreen_session_manager.z.so", "$sdk/libscene_session_manager.z.so", "system/lib64/libdms.z.so")) {
                val f = way(p)?.takeIf { it.isFile } ?: continue
                val o = File(aside, p); val b = (if (o.isFile) o else f).readBytes()
                val at = String(b, Charsets.ISO_8859_1).indexOf(from); if (at < 0) continue
                away(p, true); now += p; if (p !in was) save(now + was)
                to.copyInto(b, at); put(f, f.canExecute()) { it.write(b) }
            }
        }
        for (p in was - now) { val o = File(aside, p); val f = way(p) ?: continue; if (there(o)) java.nio.file.Files.move(o.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) else if (there(File(root, p)) && inRoot(f)) f.delete() }

        /** Changes a file of the firmware, from its own text. */
        fun amend(p: String, change: (ByteArray) -> ByteArray) { val f = way(p) ?: return; if (!f.isFile) return; if (sure) away(p, true); val o = File(aside, p); val b = change((if (o.isFile) o else f).readBytes()); put(f, f.canExecute()) { it.write(b) } }
        val musl = "system/lib/ld-musl-aarch64.so.1"; File(aside, musl).let { o -> if (!o.isFile) { val f = File(root, musl); o.parentFile.mkdirs(); val b = pristine(f.readBytes()); put(o, true) { it.write(b) } } }
        val (l, s) = library(File(aside, musl).readBytes(), numbers["entry"]!!.trim().removePrefix("0x").toLong(16), Regex("X\\((\\d+)\\)").findAll(numbers["calls"]!!).map { it.groupValues[1].toInt() }.toSet()); put(File(root, "$musl.stubs"), false) { it.write(s) }; put(File(root, musl), true) { it.write(l) }
        amend("vendor/etc/audio/audio_policy_config.xml") { sound(String(it)).toByteArray() }
        amend("system/etc/init/resource_schedule_service.cfg") { bare(String(it)).toByteArray() }
        // 对齐固件中真实的 HDF devhost 编号：优先 chip_prod 的完整宿主列表；缺失时才谨慎回退 vendor 配置
        val hostsFile = way(hosts)
        if (hostsFile != null && hostsFile.isFile) {
            val auth = LinkedHashMap<String, Map<String, Any?>>()
            for (f in listOf(
                File(aside, "chip_prod/etc/init/hdf_devhost.cfg"),
                File(root, "chip_prod/etc/init.hw/hdf_devhost.cfg"),
                File(aside, "chip_prod/etc/init.hw/hdf_devhost.cfg"),
                File(root, "chip_prod/etc/init/hdf_devhost.cfg"), // 可能已被我们的空壳覆盖，空 services 不计入
            )) for ((k, v) in hostServices(f, root)) if (k !in auth) auth[k] = v
            // 仅当权威完整宿主列表非空时才据其移除 vibrator_host/sensor_host；只有 vendor 局部配置时只按其列出的条目对齐编号，未列出的保守保留；
            // 两者皆无且是缺失 laid 记录的旧容器时，沿用上一轮已对齐过的 init.msh.cfg（before）。
            val choice: Pair<String, Boolean>? = when {
                auth.isNotEmpty() -> Json.write(mapOf("services" to auth.values.toList())) to true
                else -> {
                    val vendor = LinkedHashMap<String, Map<String, Any?>>()
                    for (f in listOf(
                        File(root, "vendor/etc/init.hw/hdf_devhost.cfg"),
                        File(root, "vendor/etc/init/hdf_devhost.cfg"),
                        File(aside, "vendor/etc/init/hdf_devhost.cfg"),
                    )) for ((k, v) in hostServices(f, root)) if (k !in vendor) vendor[k] = v
                    when {
                        vendor.isNotEmpty() -> Json.write(mapOf("services" to vendor.values.toList())) to false
                        before != null -> before to true
                        else -> null
                    }
                }
            }
            if (choice != null) {
                try {
                    val b = hosts(choice.first, hostsFile.readText(), addUsb = kind == "pc", authoritative = choice.second).toByteArray()
                    put(hostsFile, false) { it.write(b) }
                } catch (_: Exception) { /* 保留默认 init.msh.cfg */ }
            }
        }
        save(now)
    }

    /** The sums of what Droidmony has laid into a container or changed in it, by path. Where the user has a version of their own, Droidmony's is meant (`edited`); what belongs to another container is left out. */
    fun sums(dir: File, edited: File?): Map<String, String> { val root = File(dir, "root"); val r = java.util.TreeMap<String, String>()
        fun sum(f: File): String? { val m = MessageDigest.getInstance("SHA-256"); if (java.nio.file.Files.isSymbolicLink(f.toPath())) m.update(java.nio.file.Files.readSymbolicLink(f.toPath()).toString().toByteArray()) else if (f.isFile) f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val k = i.read(b); if (k < 0) break; m.update(b, 0, k) } } else return null; return m.digest().joinToString("") { "%02x".format(it) } }
        for (p in File(dir, "laid").readLines().filter { it.isNotEmpty() } + altered) { var f = root; if (p.split('/').dropLast(1).any { x -> f = File(f, x); java.nio.file.Files.isSymbolicLink(f.toPath()) }) continue; sum(edited?.let { File(it, p) }?.takeIf { it.isFile } ?: File(root, p))?.let { r[p] = it } }
        File(dir, "recovery").walk().filter { it.isFile && it.name.startsWith("libmsh") }.forEach { f -> sum(f)?.let { r["recovery/" + f.relativeTo(File(dir, "recovery")).path] = it } }; return r }
    /** The firmware's files that overlay() changes. */
    private val altered = listOf("system/lib/ld-musl-aarch64.so.1", "vendor/etc/audio/audio_policy_config.xml", "system/etc/init/resource_schedule_service.cfg")

    /** The C library as the firmware has it, out of one that was changed: only our jumps lead behind its end. */
    fun pristine(d: ByteArray): ByteArray { val b = le(d); if (b.getInt(0) != 0x464c457f) throw IOException("the C library is not one"); val off = b.getLong(32).toInt(); val ph = (0 until b.getShort(56)).map { off + 56 * it }.filter { b.getInt(it) == 1 }; val end = (ph.maxOf { b.getLong(it + 16) + b.getLong(it + 40) } + 4095) and 4095L.inv()
        for (p in ph) if (b.getInt(p + 4) and 1 != 0) { val o = b.getLong(p + 8).toInt(); val va = b.getLong(p + 16); for (i in 0 until (b.getLong(p + 32) / 4).toInt()) { val x = b.getInt(o + 4 * i); if (x and 0xfc000000.toInt() == 0x14000000 && va + 4L * i + ((x shl 6 shr 6) * 4L) >= end) b.putInt(o + 4 * i, 0xd4000001.toInt()) } }; return d }

    /** The recovery's own small system: a head of 2 KB, then a packed cpio archive. Links from the top are told from where they are. */
    fun ramdisk(image: File, root: File) { val raw = image.readBytes(); var g = 0; while (g + 3 < raw.size && !(raw[g] == 0x1f.toByte() && raw[g + 1] == 0x8b.toByte() && raw[g + 2] == 8.toByte())) g++; val i = DataInputStream(BufferedInputStream(java.util.zip.GZIPInputStream(ByteArrayInputStream(raw, g, raw.size - g)))); var at = 0L
        fun skip() { while (at % 4 != 0L) { i.readByte(); at++ } }
        while (true) { val h = String(i.full(110)); at += 110; if (!h.startsWith("07070")) throw IOException("the recovery's archive is damaged"); fun x(k: Int) = h.substring(6 + 8 * k, 14 + 8 * k).toLong(16)
            val mode = x(1).toInt(); val size = x(6); val nl = x(11).toInt(); if (size > 1L shl 28 || nl > 4096) throw IOException("the recovery's archive is damaged"); val name = String(i.full(nl), 0, nl - 1); at += nl; skip(); if (name == "TRAILER!!!") return; val body = i.full(size.toInt()); at += size; skip()
            val f = below(root, name) ?: continue; when (mode and 61440) { 16384 -> f.mkdirs(); 40960 -> { val t = String(body); link(f, if (t.startsWith("/")) "../".repeat(name.split('/').count { it.isNotEmpty() && it != "." } - 1) + t.trimStart('/') else t) }; 32768 -> { place(f); f.writeBytes(body); if (mode and 73 != 0) f.setExecutable(true, false) } } } }

    // ---- what the firmware's own files need to run as an app's processes ----
    /** Every system call of the C library whose answer has to be msh's becomes a jump to a stub; the runtime maps the stubs behind the library. Gives library and stubs. */
    fun library(d: ByteArray, entry: Long, ours: Set<Int>): Pair<ByteArray, ByteArray> {
        val b = le(d); if (b.getInt(0) != 0x464c457f) throw IOException("the C library is not one"); val off = b.getLong(32).toInt(); val n = b.getShort(56).toInt(); class Seg(val type: Int, val flags: Int, val o: Long, val va: Long, val fs: Long, val ms: Long); val ph = (0 until n).map { val p = off + 56 * it; Seg(b.getInt(p), b.getInt(p + 4), b.getLong(p + 8), b.getLong(p + 16), b.getLong(p + 32), b.getLong(p + 40)) }
        val end = (ph.filter { it.type == 1 }.maxOf { it.va + it.ms } + 4095) and 4095L.inv(); val s = ByteArrayOutputStream(); fun w(vararg x: Int) { val q = le(ByteArray(4 * x.size)); x.forEach { q.putInt(it) }; s.write(q.array()) }
        s.write(le(ByteArray(8)).putLong(entry).array()); w(0xa9bf47f0.toInt(), 0x58000010 or ((-3 and 0x7ffff) shl 5), 0xd61f0200.toInt(), 0xd503201f.toInt()); fun jump(op: Int, d: Long) = op or ((d shr 2).toInt() and 0x3ffffff)
        for (p in ph) { if (p.type != 1 || p.flags and 1 == 0) continue; val o = p.o.toInt(); for (i in 0 until (p.fs / 4).toInt()) { if (b.getInt(o + 4 * i) != 0xd4000001.toInt()) continue; var nr = -1; for (k in 1..23) { if (i < k) break; val y = b.getInt(o + 4 * (i - k)); val m = y and 0xffe0001f.toInt(); if (m == 0xd2800008.toInt() || m == 0x52800008) { nr = (y shr 5) and 0xffff; break }; if (y and 31 == 8 && ((y ushr 24) and 0x7f).let { it == 0x2a || it == 0x11 || it == 0x0b }) break }
            val a = s.size(); val site = p.va + 4L * i; val st = end + a
            if (nr == 220 && i >= 5 && b.getInt(o + 4 * (i - 5)) == 0xd3407c40.toInt()) { w(0x52800000 or 16, 0x72a00000 or (0x7e02 shl 5) or 16, 0x8a300000.toInt(), 0xd4000001.toInt(), jump(0x14000000, site + 4 - (st + 16)), 0xd503201f.toInt()); b.putInt(o + 4 * i, jump(0x14000000, st - site)); continue }
            if (nr >= 0 && nr !in ours) continue; w(0xa9bf7bfd.toInt(), jump(0x94000000.toInt(), 8L - (a + 4)), 0xa8c17bfd.toInt(), jump(0x14000000, site + 4 - (st + 12))); b.putInt(o + 4 * i, jump(0x14000000, st - site)) } }
        return d to s.toByteArray() }

    /** Takes out the kinds of sound stream that msh's sound driver does not make. */
    fun sound(s: String): String { val dot = RegexOption.DOT_MATCHES_ALL; val m = Regex("<adapter name=\"primary\".*?</adapter>", dot).find(s) ?: return s; var p = m.value; val gone = Regex("<pipe name=\"(\\w+)\".*?</pipe>", dot).findAll(p).filter { Regex("FLAG_(FAST|LOWPOWER|VOIP)").containsMatchIn(it.value) }.map { it.groupValues[1] }.toList()
        for (n in gone) p = p.replace(Regex("\\s*<pipe name=\"$n\".*?</pipe>", dot), ""); p = Regex("supportPipes=\"([^\"]*)\"").replace(p) { "supportPipes=\"" + it.groupValues[1].split(',').filter { x -> x.trim() !in gone }.joinToString(",") + "\"" }; return s.substring(0, m.range.first) + p + s.substring(m.range.last + 1) }

    /**
     * One of the system's lists names the PIN's host again, with its program but without number and name. In the firmware the full entry is read after it; ours (init.msh.cfg) is read before,
     * so the host was started without arguments and ended at once: no password could be set. Such entries go. Anything else stays as it is.
     */
    @Suppress("UNCHECKED_CAST") fun bare(s: String): String { val d = try { Json.parse(s) as Map<String, Any?> } catch (e: Exception) { return s }; val all = d["services"] as? List<Map<String, Any?>> ?: return s
        val left = all.filterNot { x -> (x["path"] as? List<*>)?.let { it.size == 1 && (it[0] as? String)?.endsWith("/hdf_devhost") == true } == true }; return if (left.size == all.size) s else Json.write(LinkedHashMap(d).also { it["services"] = left }) }

    /** 读取 hdf_devhost.cfg 及其 import 子文件的宿主服务（name -> 条目）；文件缺失、JSON 损坏或无条目时返回空表（空表不作为删除依据）。 */
    private fun hostServices(file: File, root: File): Map<String, Map<String, Any?>> {
        val out = LinkedHashMap<String, Map<String, Any?>>(); val seen = HashSet<String>()
        fun read(f: File, depth: Int) {
            val key = try { f.canonicalPath } catch (_: IOException) { f.absolutePath }
            if (depth > 4 || !f.isFile || !seen.add(key)) return
            val d = try { Json.parse(f.readText()) as? Map<String, Any?> } catch (_: Exception) { null } ?: return
            (d["services"] as? List<*>)?.let { list -> for (x in list) if (x is Map<*, *>) { val n = x["name"] as? String; if (!n.isNullOrEmpty() && n !in out) out[n] = x as Map<String, Any?> } }
            (d["import"] as? List<*>)?.let { list -> for (p0 in list) {
                val p = p0 as? String ?: continue; if (".." in p.split('/')) continue
                val rel = p.removePrefix("/"); val alt = rel.replaceFirst("/etc/init/", "/etc/init.hw/")
                val target = listOf(File(root, rel), File(root, alt)).firstOrNull { it.isFile } ?: continue
                read(target, depth + 1)
            } }
        }
        read(file, 0); return out
    }

    /**
     * 按目标固件的宿主列表对齐各 HDF 宿主进程的 -i 编号；仅 PC 模式（addUsb）追加 usb_host（不重复追加）。
     * authoritative = true（权威完整列表）：列表不含 vibrator_host/sensor_host 时移除；
     * authoritative = false（vendor 局部配置）：仅对齐其中列出的宿主，未列出的 vibrator_host/sensor_host 保守保留不删。
     * 列表为空或 JSON 不兼容时原样返回 ours。
     */
    @Suppress("UNCHECKED_CAST") fun hosts(theirs: String, ours: String, addUsb: Boolean = true, authoritative: Boolean = true): String {
        return try {
            val fwList = (Json.parse(theirs) as? Map<String, Any?>)?.get("services") as? List<*> ?: return ours
            val fw = LinkedHashMap<String, Map<String, Any?>>()
            for (x in fwList) if (x is Map<*, *>) { val n = x["name"] as? String; if (!n.isNullOrEmpty()) fw[n] = x as Map<String, Any?> }
            if (fw.isEmpty()) return ours
            val d = LinkedHashMap(Json.parse(ours) as Map<String, Any?>)
            val cur = d["services"] as? List<*> ?: return ours
            val updated = ArrayList<Map<String, Any?>>()
            for (item in cur) {
                val s = item as? Map<String, Any?> ?: continue
                val nm = s["name"] as? String
                val f = fw[nm]
                val path = s["path"] as? List<*>
                val fp = f?.get("path") as? List<*>
                if ((nm == "vibrator_host" || nm == "sensor_host") && f == null && authoritative) continue
                if (f != null && fp != null && path != null && (path.firstOrNull() as? String)?.endsWith("/hdf_devhost") == true) {
                    updated += LinkedHashMap(s).also { it["path"] = fp }
                } else updated += s
            }
            if (addUsb && updated.none { it["name"] == "usb_host" }) fw["usb_host"]?.let { updated += it }
            d["services"] = updated
            Json.write(d)
        } catch (_: Exception) { ours }
    }

    /**
     * Droidmony 0.1 and 0.2 changed one instruction in the computer's keyboard app, which should show a keyboard on the screen. HarmonyOS then refused the app for its signature and did not install it.
     * Gives the app the firmware's bytes back; HarmonyOS installs at its next start what it could not install before. One of the three bytes (the instruction's slot) has to be found by trying: the sum in the app's own signature tells which it was.
     * false: it is changed, but not in a way that is known here. Nothing is written then.
     */
    fun keyboard(hap: File): Boolean { RandomAccessFile(hap, "rw").use { f -> val n = f.length(); if (n < 100) return true
        fun read(at: Long, k: Int): ByteArray { val b = ByteArray(k); f.seek(at); f.readFully(b); return b }
        val tl = minOf(n, 66000L).toInt(); val tail = le(read(n - tl, tl)); val e = (tl - 22 downTo 0).firstOrNull { tail.getInt(it) == 0x06054b50 } ?: return true; val table = tail.getInt(e + 16).toLong(); val size = tail.getInt(e + 12); if (size !in 0..(1 shl 24) || table < 32 || table + size > n) return true
        val cd = read(table, size); val c = le(cd); var p = 0; while (p + 46 <= size && c.getInt(p) == 0x02014b50) { val nl = c.getShort(p + 28).toInt(); if (String(cd, p + 46, nl) == "ets/modules.abc") break; p += 46 + nl + c.getShort(p + 30) + c.getShort(p + 32) }; if (p + 46 > size || c.getInt(p) != 0x02014b50 || c.getShort(p + 10).toInt() != 0) return true
        val at = c.getInt(p + 42).toLong(); val len = c.getInt(p + 24); val h = le(read(at, 30)); val body = at + 30 + h.getShort(26) + h.getShort(28); val b = read(body, len); val s = String(b, Charsets.ISO_8859_1); if (!s.startsWith("PANDA")) return true
        // the names "phone", "tablet" and "2in1" are set one after the other; behind that the app asks for the kind of device. Droidmony wrote "tablet" over the call
        val dot = RegexOption.DOT_MATCHES_ALL; val m = Regex("\\x3e..\\x7c\\x04\\x3e(..)\\x7c\\x09\\x3e..\\x7c\\x03", dot).findAll(s).toList().singleOrNull() ?: return true
        val q = Regex("\\x60(.)\\x42.(..)(\\x3e" + Regex.escape(m.groupValues[1]) + ")\\x8b\\x00\\x12", dot).findAll(s.substring(m.range.first, minOf(len, m.range.first + 1000))).toList().singleOrNull() ?: return true; val o = m.range.first + q.groups[3]!!.range.first
        // the signature lies before the table: its parts, and last their number and size
        val foot = le(read(table - 32, 32)); val block = table - foot.getLong(4); val parts = foot.getInt(0); if (parts !in 1..16 || block < 0 || foot.getLong(4) !in 32L..(1L shl 26)) return false; val sig = read(block, (table - block).toInt()); val g = le(sig)
        val beside = ArrayList<ByteArray>(); var want: ByteArray? = null
        for (i in 0 until parts) { val k = g.getInt(i * 12 + 4); val from = g.getInt(i * 12 + 8); if (k < 0 || from < 0 || from + k > sig.size) return false; val x = sig.copyOfRange(from, from + k)
            if (g.getInt(i * 12) != 0x20000000) beside += x else want = Regex("\\x02\\x00\\x00\\x00\\x01\\x00\\x00\\x00\\x28\\x00\\x00\\x00..\\x00\\x00\\x20\\x00\\x00\\x00(.{32})", dot).find(String(x, Charsets.ISO_8859_1))?.let { it.groupValues[1].toByteArray(Charsets.ISO_8859_1) } }
        if (want == null) return false; val sha = MessageDigest.getInstance("SHA-256"); fun four(v: Int) = le(ByteArray(4)).putInt(v).array()
        // the sums of all pieces of 1 MB; those with a changed place are kept, to be summed up again for every try
        val places = longArrayOf(at + 14, body + 8, body + o, table + p + 16); val end = tail.array().copyOfRange(e, tl); le(end).putInt(16, block.toInt()); class Piece(val at: Long, val bytes: ByteArray); val sums = ArrayList<ByteArray>(); val kept = HashMap<Int, Piece>()
        fun sum(x: ByteArray): ByteArray { sha.update(0xa5.toByte()); sha.update(four(x.size)); return sha.digest(x) }
        for ((from, to) in listOf(0L to block, table to table + size)) { var x = from; while (x < to) { val k = minOf(1L shl 20, to - x).toInt(); val y = read(x, k); if (places.any { it + 4 > x && it < x + k }) kept[sums.size] = Piece(x, y); sums += sum(y); x += k } }; sums += sum(end)
        for (slot in 0..255) { b[o] = 0x2d; b[o + 1] = slot.toByte(); b[o + 2] = q.groupValues[1][0].code.toByte(); val a = java.util.zip.Adler32(); a.update(b, 12, len - 12); le(b).putInt(8, a.value.toInt()); val crc = java.util.zip.CRC32(); crc.update(b); val k = four(crc.value.toInt())
            val put = listOf(places[0] to k, places[3] to k, places[1] to b.copyOfRange(8, 12), places[2] to b.copyOfRange(o, o + 3))
            for ((i, x) in kept) { for ((w, y) in put) for (j in y.indices) { val z = w + j - x.at; if (z >= 0 && z < x.bytes.size) x.bytes[z.toInt()] = y[j] }; sums[i] = sum(x.bytes) }
            sha.update(0x5a); sha.update(four(sums.size)); sums.forEach { sha.update(it) }; beside.forEach { sha.update(it) }; if (!sha.digest().contentEquals(want)) continue
            for ((w, y) in put) { f.seek(w); f.write(y) }; return true } /* the instruction last: broken off before, it is found again */ }; return false }

    /** "pc" for a computer (2in1), "tablet" for a tablet, "phone" otherwise, by HarmonyOS's own words. */
    fun kind(root: File): String { for (d in listOf("sys_prod/etc/param", "system/etc/param", "vendor/etc/param", "chip_prod/etc/param")) for (f in File(root, d).listFiles()?.filter { it.name.endsWith(".para") }?.sorted() ?: continue) for (l in f.readLines()) if (l.substringBefore('=').trim() == "const.product.devicetype") l.substringAfter('=').trim().trim('"').let { if (it == "2in1") return "pc"; if (it == "tablet") return "tablet"; if (it == "phone") return "phone" }; return "phone" }

    /** Everything after the images are laid out below dir/root, once: `mine` opens msh's archive (build.sh), which also has the numbers of the runtime. */
    fun adjust(dir: File, kind: String, mine: () -> InputStream) { val root = File(dir, "root")
        for ((n, t) in listOf("bin" to "system/bin", "lib" to "system/lib", "etc" to "system/etc", "usr" to "system/usr", "init" to "system/bin/init", "chipset" to "vendor")) link(File(root, n), t)
        // the drivers' services of the real machine stay aside; init reads msh's own list
        for (d in listOf("vendor/etc/init") + if (kind == "pc") emptyList() else listOf("chip_prod/etc/init")) { val f = File(root, d); val to = File(root, "$d.hw"); if (f.isDirectory && !to.exists() && !f.renameTo(to)) throw IOException(d); if (d.startsWith("vendor")) f.mkdirs() }
        overlay(dir, kind, null, true, mine = mine)
        for (d in listOf("data", "dev", "log", "mnt", "storage", "config", "tmp", "updater", "eng_system", "eng_chipset", "module_update")) File(root, d).mkdirs() }
}
