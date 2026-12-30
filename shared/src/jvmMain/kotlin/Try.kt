package droidmony

import java.io.File

/** For the computer only: zip, image program (native/image.cc with a main), msh's archive, target folder. */
fun main(a: Array<String>) { val s = if (a[0].startsWith("http")) NetSource(a[0]) else FileSource(java.io.RandomAccessFile(a[0], "r").channel); val p = Firmware.look(s); println("${p.model} ${p.version} ${p.packed} ${p.size}"); if (a.size < 4) return
    val out = File(a[3]); val root = File(out, "root"); root.mkdirs(); val t = System.nanoTime(); fun at() = "%.1f s".format((System.nanoTime() - t) / 1e9)
    Firmware.unpack(s, p, out, {}) { n, f -> println("${at()} $n ${f.length()}"); if (n.startsWith("updater")) Firmware.ramdisk(f, File(out, "recovery").also { it.mkdirs() }) else { val r = ProcessBuilder(a[1], f.path, if (n == "system") "system" else "", if (n == "system") "" else "/$n", root.path, "/sys_prod/variant/region_comm/china/ai_model/llm").inheritIO().start().waitFor(); check(r == 0) }; f.delete() }
    println("${at()} ${Firmware.kind(root)}"); Firmware.adjust(out, Firmware.kind(root)) { java.util.zip.GZIPInputStream(File(a[2]).inputStream().buffered()) }; println(at()) }

/** For the computer only: container folder, kind, msh's archive: the upgrade a phone does before a start. */
object TryUpgrade { @JvmStatic fun main(a: Array<String>) { val d = File(a[0]); val f = File(a[2]); val t = System.nanoTime(); val did = Upgrade.run(Upgrade.Box(d, a[1], File(d, "conf")), null, "try", f.length().toString() + "-" + f.name, System.currentTimeMillis()) { java.util.zip.GZIPInputStream(f.inputStream().buffered()) }; println("upgraded: $did, %.1f s".format((System.nanoTime() - t) / 1e9)) } }
