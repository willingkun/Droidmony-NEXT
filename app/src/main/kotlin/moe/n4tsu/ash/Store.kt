package moe.n4tsu.ash

import android.content.Context
import droidmony.*
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The devices as files: files/ID/root is a HarmonyOS, files/devices/ID.conf its settings. Used by the pages (process :home) and by the runtime's process. */
object Store {
    @JvmStatic fun read(f: File): String = try { f.readText() } catch (e: IOException) { "" }

    /** Whole or not at all: the other process may read at any moment. */
    @JvmStatic fun write(f: File, t: String) { f.parentFile?.mkdirs(); val n = File(f.path + ".new" + android.os.Process.myPid()); n.writeText(t); if (!n.renameTo(f)) throw IOException("$f") }

    fun folder(c: Context, id: String): File { require(Fleet.valid(id)) { id }; return File(c.filesDir, id) }
    fun root(c: Context, id: String) = File(folder(c, id), "root")
    fun installed(c: Context, id: String) = File(root(c, id), "system/bin/init").exists()
    @JvmStatic fun confFile(c: Context, id: String): File { require(Fleet.valid(id)) { id }; return File(c.filesDir, "devices/$id.conf") }
    @JvmStatic fun conf(c: Context, id: String) = Settings(read(confFile(c, id)))
    /** Lines "key=value" that the user wants among HarmonyOS' own parameters. */
    @JvmStatic fun parameters(c: Context, id: String) = File(c.filesDir, "devices/$id.para")

    private fun layer(root: File, m: String) = File(root, "sys_prod/variant/hw_oem/$m/etc/param/hw_defaults.para")
    /** Which of the firmware's models a container is ("HBN-AL10"); empty if the firmware has no such folders. */
    @JvmStatic fun variant(root: File, s: Settings): String = Identity.variant((File(root, "sys_prod/variant/hw_oem").list() ?: emptyArray()).filter { it != "factory" && layer(root, it).exists() }.associateWith { read(layer(root, it)) }, s)
    /** The firmware's parameters for this model, in the order HarmonyOS reads them. */
    @JvmStatic fun firmware(base: File, s: Settings): String { val r = File(base, "root"); val v = variant(r, s); return (if (v.isEmpty()) "" else "const.product.model=$v\n" + read(layer(r, v)) + "\n") + read(File(base, "hw_defaults.para")).ifEmpty { read(File(r, "sys_prod/etc/param/hw_defaults.para")) } }

    /** HarmonyOS' screen as it was when it was last seen (Main.java). */
    @JvmStatic fun picture(c: Context, id: String) = File(c.filesDir, "devices/$id.jpg")
    /** The firmware a container runs: "7.0.0.107 SP8". */
    fun version(c: Context, d: Device): String = d.conf[Fleet.VERSION].ifEmpty { versions.getOrPut(d.id) { Regex("const\\.ohos\\.fullname\\s*=\\s*OpenHarmony-([0-9.]+)").find(read(File(root(c, d.id), "system/etc/param/ohos.para")))?.groupValues?.get(1) ?: "" } }
    private val versions = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun appFile(c: Context) = File(c.filesDir, "devices/app")
    fun app(c: Context) = Settings(read(appFile(c)))
    fun app(c: Context, k: String, v: String) = write(appFile(c), app(c).also { it[k] = v }.toString())

    @Synchronized fun change(c: Context, id: String, k: String, v: String): Settings { val s = conf(c, id); s[k] = v; write(confFile(c, id), s.toString()); return s }

    /** All devices. The two folders of an older Droidmony get their settings here, once; nothing in them is touched, and the old file with the settings stays. */
    @Synchronized fun all(c: Context): List<Device> {
        for ((id, kind) in Fleet.old) if (installed(c, id) && !confFile(c, id).exists()) {
val o = Firmware.offers.first { it.kind == kind }; write(confFile(c, id), Fleet.adopt(read(File(c.filesDir, "droidmony.conf")), kind, o.name).also { it[Fleet.VERSION] = o.version; it[Fleet.MODEL] = o.name }.toString()) // these two were put there from exactly these packages
        }
        val ids = File(c.filesDir, "devices").list()?.filter { it.endsWith(".conf") }?.map { it.removeSuffix(".conf") }?.filter { Fleet.valid(it) } ?: emptyList()
        val order = Fleet.old.map { it.first }
        return ids.sortedWith(compareBy({ order.indexOf(it).let { i -> if (i < 0) 99 else i } }, { it.length }, { it })).map { Device(it, conf(c, it)) }
    }

    /** The language of what Droidmony says. */
    @JvmStatic fun say(c: Context) = Say(c)

    /** The device to start when nobody says which. */
    @JvmStatic fun last(c: Context): String { val l = app(c)[Settings.LAST]; val a = all(c); return a.firstOrNull { it.id == l }?.id ?: a.firstOrNull()?.id ?: "msh" }

    /** The camera bridge (native/camera.cc) reads the chosen colours from here; without the file HarmonyOS sees no camera. */
    @JvmStatic fun colours(c: Context, s: Settings) { val f = File(c.filesDir, "camera.look"); if (!s.on(Settings.CAMERA)) { f.delete(); return }; val n = File(f.path + ".new"); n.writeBytes(Look.of(s[Settings.LOOK]).table(s.number(Settings.STRENGTH, 100).coerceIn(0, 100) / 100.0)); n.renameTo(f) }

    fun state(c: Context, id: String) = State.parse(read(File(folder(c, id), "run/state")))
    /** Tells the runtime's process that somebody looks: it measures only then. */
    fun watch(c: Context, id: String) { val f = File(folder(c, id), "run/watch"); if (!f.setLastModified(System.currentTimeMillis())) try { f.writeText("") } catch (e: IOException) { } }

    /** The programs of HarmonyOS that run, by device: they belong to this app, call themselves "msh", and have their root folder as first word. */
    fun running(): Map<String, Int> {
        val n = HashMap<String, Int>()
        val buf = ByteArray(256)
        for (p in File("/proc").list() ?: return n) {
            if (p.isEmpty() || !p[0].isDigit()) continue
            val len = try { java.io.FileInputStream("/proc/$p/cmdline").use { it.read(buf) } } catch (_: IOException) { continue }
            if (len < 6 || buf[0] != 'm'.code.toByte() || buf[1] != 's'.code.toByte() || buf[2] != 'h'.code.toByte() || buf[3] != 0.toByte()) continue
            var end = 4; while (end < len && buf[end] != 0.toByte()) end++
            val id = String(buf, 4, end - 4, Charsets.ISO_8859_1).removeSuffix("/root").substringAfterLast('/')
            if (id.isNotEmpty()) n[id] = (n[id] ?: 0) + 1
        }
        return n
    }
    /** Ends what runs of one device, at once. */
    fun kill(id: String) {
        val buf = ByteArray(256); val suffix = "/$id/root"
        for (p in File("/proc").list() ?: return) {
            if (p.isEmpty() || !p[0].isDigit()) continue
            val len = try { java.io.FileInputStream("/proc/$p/cmdline").use { it.read(buf) } } catch (_: IOException) { continue }
            if (len < 6 || buf[0] != 'm'.code.toByte() || buf[1] != 's'.code.toByte() || buf[2] != 'h'.code.toByte() || buf[3] != 0.toByte()) continue
            var end = 4; while (end < len && buf[end] != 0.toByte()) end++
            if (String(buf, 4, end - 4, Charsets.ISO_8859_1).endsWith(suffix)) android.os.Process.killProcess(p.toInt())
        }
    }

    // ---- commands inside a running HarmonyOS ----
    fun runtime(c: Context) = c.applicationInfo.nativeLibraryDir + "/libmsh.so"
    private val tokens = HashMap<String, Long>()
    /** What to put before the program: the runtime, and the root folder with the access token of HarmonyOS' own developer shell, without which bm and aa refuse. */
    fun prefix(c: Context, id: String): List<String> {
        val t = tokens[id] ?: Params.token(read(File(root(c, id), "data/service/el0/access_token/nativetoken.json")))?.also { tokens[id] = it }
        return listOf(runtime(c), (if (t == null) "" else "T$t:") + root(c, id).path)
    }
    val environment = mapOf("PATH" to "/system/bin:/bin:/vendor/bin", "HOME" to "/data/local/tmp", "TERM" to "xterm-256color", "LANG" to "C.UTF-8")

    fun process(c: Context, id: String, command: String): java.lang.Process { val b = ProcessBuilder(prefix(c, id) + listOf("/system/bin/sh", "sh", "-c", command)).redirectErrorStream(true); b.environment().clear(); b.environment().putAll(environment); return b.start() }

    class Answer(val code: Int, val text: String)
    /** Runs a line of shell in HarmonyOS and waits for it, at most `seconds`. */
    fun shell(c: Context, id: String, command: String, seconds: Long = 20, most: Int = 1 shl 20): Answer {
        val p = try { process(c, id, command) } catch (e: IOException) { return Answer(-1, "$e") }
        p.outputStream.close(); val o = StringBuilder(); val t = Thread { try { p.inputStream.reader().use { r -> val b = CharArray(8192); while (true) { val n = r.read(b); if (n < 0) break; if (o.length < most) synchronized(o) { o.append(b, 0, n) } } } } catch (e: IOException) { } }; t.start()
        val done = p.waitFor(seconds, TimeUnit.SECONDS); if (!done) p.destroyForcibly(); t.join(500)
        return Answer(if (done) p.exitValue() else -2, synchronized(o) { o.toString() }.lineSequence().filterNot { it.startsWith("HiLogBase:") || it.startsWith("HiLogAdapter_init") }.joinToString("\n").trim())
    }
    /** A word for the shell. */
    fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
}
