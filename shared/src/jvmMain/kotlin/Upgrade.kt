package droidmony

import java.io.*
import java.nio.file.*

/**
 * What a container was made from and what has been done to it since, as lines "key=value" in files/ID/container. Its settings, which the user changes, are elsewhere (devices/ID.conf).
 * Beside it lie `laid`, the list of Droidmony's own files in the container, and `original/`, the firmware's files that these cover or that were altered.
 */
object Record {
    const val FILE = "container"
    /** How the container is built: the number of the last step (Upgrade.steps) it has gone through. None: made before there was a record. */
    const val LEVEL = "level"
    /** The archive of Droidmony's files (msh.bin) that lies in it, and the app that brought it. */
    const val PARTS = "parts"; const val APP = "app"; const val AT = "at"
    const val MADE = "made"; const val MADE_APP = "made.app"; const val MADE_LEVEL = "made.level"; const val MADE_PARTS = "made.parts"; const val ANDROID = "made.android"; const val KERNEL = "made.kernel"
    /** "net", "file", "shared" (another's system files), "copy" (with its data too), and then the container it came from. */
    const val WAY = "made.way"; const val FROM = "made.from"; const val KIND = "kind"
    const val VERSION = "firmware.version"; const val MODEL = "firmware.model"; const val PACKAGE = "firmware.package"; const val CODES = "firmware.codes"; const val SOURCE = "firmware.source"; const val SIZE = "firmware.size"
    /** Why the last upgrade did not get through; gone after one that did. */
    const val FAILED = "failed"
    class Event(val at: Long, val from: String, val to: String, val old: Int, val new: Int)

    fun file(dir: File) = File(dir, FILE)
    fun read(dir: File) = Settings(try { file(dir).readText() } catch (e: IOException) { "" })
    fun write(dir: File, r: Settings) { val n = File(dir, "$FILE.new"); n.writeText(r.toString()); Files.move(n.toPath(), file(dir).toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
    fun level(r: Settings) = r.number(LEVEL, 0)
    fun events(r: Settings): List<Event> = generateSequence(1) { it + 1 }.map { r["log.$it"] }.takeWhile { it.isNotEmpty() }.mapNotNull { val w = it.split('|'); if (w.size < 5) null else Event(w[0].toLongOrNull() ?: 0, w[1], w[2], w[3].toIntOrNull() ?: 0, w[4].toIntOrNull() ?: 0) }.toList()
    fun note(r: Settings, e: Event) { r["log.${events(r).size + 1}"] = "${e.at}|${e.from}|${e.to}|${e.old}|${e.new}" }
    /** Which of Droidmony's files the upgrade number `n` (from 1) changed; null: that was not written down yet. */
    fun changes(dir: File, n: Int): List<Changed>? = try { Changed.read(File(dir, "changes/$n").readText()) } catch (e: IOException) { null }
}

/**
 * Brings a container up to what the app of today expects, before it starts. Two things can be behind:
 * the files Droidmony lays over the firmware's (every change of them is seen by the archive's hash, nothing has to be done for it here), and the way the container is built, for which there are the steps.
 * Every part can be broken off at any moment and is then done again from its beginning. The user's data and the security chip's secrets are not touched, unless a step says so.
 */
object Upgrade {
    /** A container as a step sees it: its folder, the system in it, and its settings. */
    class Box(val dir: File, val kind: String, val conf: File) { val root = File(dir, "root") }
    /** Brings a container from the level before to `to`. It has to stand being run again on what it has half done. Steps are only ever added at the end; never change one that was in a release. */
    class Step(val to: Int, val work: (Box) -> Unit)
    val steps = listOf(
        Step(1) { File(it.dir, "msh.version").delete() }, // the stamp that was there before the record
        Step(2) { b -> val p = "system/app/CeliaKeyboard/CeliaKeyboard.hap"; var f = b.root; if (b.kind == "pc" && p.split('/').none { x -> f = File(f, x); Files.isSymbolicLink(f.toPath()) } && f.isFile) Firmware.keyboard(f) }, // the computer's keyboard app as the firmware has it; a link leads to another container's, which is brought up to date itself
    )
    val LEVEL = steps.last().to
    /** The container was used with a newer Droidmony, which built it in a way this one does not know. */
    class Newer(val app: String) : IOException("made for a newer Droidmony: $app")

    /** What an upgrade is at, for the page that shows it; `share` of the time it takes. */
    enum class Part(val share: Float) { CONVERT(.05f), KEEP(.1f), FILES(.6f), LIBRARY(.15f), RECOVERY(.1f);
        fun whole(done: Int, of: Int) = entries.take(ordinal).sumOf { it.share.toDouble() }.toFloat() + share * (if (of > 0) done.toFloat() / of else 0f) }
    fun interface Ear { fun at(part: Part, done: Int, of: Int) }

    fun due(r: Settings, parts: String) = Record.level(r) != LEVEL || r[Record.PARTS] != parts

    /** `edited`: the originals of files the user has changed. True if there was something to do. */
    fun run(box: Box, edited: File?, app: String, parts: String, now: Long, steps: List<Step> = this.steps, ear: Ear = Ear { _, _, _ -> }, mine: () -> InputStream): Boolean {
        val r = Record.read(box.dir); val old = Record.level(r); val level = steps.last().to
        if (old > level) throw Newer(r[Record.APP]); if (old == level && r[Record.PARTS] == parts) return false
        // What lies there before, for the list of what has changed. It stays over an upgrade that is broken off, so that the next one still compares with the state before both
        val before = File(box.dir, "before"); val sums = r[Record.PARTS] != parts && File(box.dir, "laid").isFile
        try {
            if (sums && !before.isFile) { val n = File(box.dir, "before.new"); n.writeText(Firmware.sums(box.dir, edited).entries.joinToString("") { "${it.value} ${it.key}\n" }); Files.move(n.toPath(), before.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
            ear.at(Part.CONVERT, 0, 0); for (s in steps.sortedBy { it.to }) if (s.to > old) { s.work(box); r[Record.LEVEL] = "${s.to}"; Record.write(box.dir, r) }
            if (r[Record.PARTS] != parts) { Firmware.overlay(box.dir, box.kind, edited, false, ear, mine); ear.at(Part.RECOVERY, 0, 0); File(box.dir, "recovery").let { if (it.isDirectory) mine().use { i -> Firmware.lay(i, "recovery", it) } } }
            if (sums) { val f = File(box.dir, "changes/${Record.events(r).size + 1}"); f.parentFile.mkdirs(); f.writeText(Changed.write(Changed.between(before.readLines().filter { it.length > 65 }.associate { it.substring(65) to it.substring(0, 64) }, Firmware.sums(box.dir, edited)))) }
            Record.note(r, Record.Event(now, r[Record.APP], app, old, level)); r[Record.KIND] = box.kind; r[Record.PARTS] = parts; r[Record.APP] = app; r[Record.AT] = "$now"; r[Record.FAILED] = ""; Record.write(box.dir, r); before.delete(); return true
        } catch (e: Exception) { r[Record.FAILED] = "$now|$app|${e.message ?: e}"; try { Record.write(box.dir, r) } catch (x: IOException) { }; throw e }
    }
}
