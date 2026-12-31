package droidmony

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.io.path.createTempDirectory
import kotlin.test.*

/** HDF devhost 列表对齐：权威列表优先，vendor 局部配置不误删 vibrator_host/sensor_host；全部纯 JVM 内存/临时目录构造，不依赖外部 tar/sh。 */
class HostsTest {
    private val d = createTempDirectory("hosts-test").toFile()
    @AfterTest fun end() { d.deleteRecursively() }

    private fun host(n: String, i: Int) = "{\"name\":\"$n\",\"path\":[\"/vendor/bin/hdf_devhost\",\"-i\",\"$i\",\"-n\",\"$n\"]}"
    private fun cfg(vararg h: String) = "{\"services\":[${h.joinToString(",")}]}"

    @Suppress("UNCHECKED_CAST")
    private fun serviceList(json: String): List<Map<String, Any?>> = ((Json.parse(json) as Map<String, Any?>)["services"] as List<Map<String, Any?>>)
    private fun byName(json: String) = serviceList(json).associateBy { it["name"] as String }
    private fun numOf(json: String, name: String): String? = (byName(json)[name]?.get("path") as? List<*>)?.getOrNull(2) as? String

    /** 生成最小可解析 ELF（与 UpgradeTest 相同布局：一个可执行 PT_LOAD 段与若干 mov x8/svc 指令），供 overlay 的 library/pristine 使用。 */
    private fun libc(): ByteArray {
        val b = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 0x464c457f); b.putLong(32, 64); b.putShort(56, 1); b.putInt(64, 1); b.putInt(68, 5); b.putLong(72, 0); b.putLong(80, 0); b.putLong(96, 4096); b.putLong(104, 5000)
        var o = 512; for (n in listOf(1, 2, 3)) { b.putInt(o, 0xd2800008.toInt() or (n shl 5)); b.putInt(o + 4, 0xd4000001.toInt()); b.putInt(o + 8, 0x14000001); o += 12 }
        return b.array()
    }

    /** 纯 Kotlin 写 ustar 归档（只含普通文件条目），避免 Windows 下调用 /bin/sh tar。 */
    private fun tarOf(files: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        val entries = listOf("numbers/entry" to "0x7000", "numbers/calls" to "X(1) X(2)") + files.entries.map { it.key to it.value }
        for ((name, text) in entries) {
            val data = text.toByteArray(Charsets.UTF_8); val h = ByteArray(512)
            name.toByteArray(Charsets.US_ASCII).copyInto(h, 0)
            fun oct(off: Int, len: Int, v: Long) { (v.toString(8).padStart(len - 1, '0') + " ").toByteArray(Charsets.US_ASCII).copyInto(h, off) }
            oct(100, 8, 420); oct(108, 8, 0); oct(116, 8, 0); oct(124, 12, data.size.toLong()); oct(136, 12, 0)
            h[156] = '0'.code.toByte(); for (i in 148..155) h[i] = ' '.code.toByte()
            (h.sumOf { it.toInt() and 255 }.toString(8).padStart(6, '0') + "\u0000 ").toByteArray(Charsets.US_ASCII).copyInto(h, 148)
            out.write(h); out.write(data); out.write(ByteArray((512 - data.size % 512) % 512))
        }
        out.write(ByteArray(1024)); return out.toByteArray()
    }

    private fun container(id: String): File {
        val c = File(d, id); val musl = File(c, "root/system/lib/ld-musl-aarch64.so.1"); musl.parentFile.mkdirs(); musl.writeBytes(libc()); return c
    }
    private fun File.putText(p: String, t: String): File { val f = File(this, p); f.parentFile.mkdirs(); f.writeText(t); return f }
    private fun File.mshCfg(): String = File(this, "root/vendor/etc/init.msh.cfg").readText()

    @Test fun hostsAuthoritativeAndVendorRules() {
        val ours = cfg(host("audio_host", 2), host("vibrator_host", 13), host("sensor_host", 12), host("usb_host", 1))
        val theirs = cfg(host("audio_host", 5), host("usb_host", 7))

        // 权威完整列表：删除缺失的 vibrator/sensor，对齐 audio/usb 编号；usb_host 不重复追加
        val auth = Firmware.hosts(theirs, ours, addUsb = true, authoritative = true)
        assertEquals(setOf("audio_host", "usb_host"), byName(auth).keys)
        assertEquals("5", numOf(auth, "audio_host")); assertEquals("7", numOf(auth, "usb_host"))
        assertEquals(1, serviceList(auth).count { it["name"] == "usb_host" })
        val noUsb = Firmware.hosts(theirs, cfg(host("audio_host", 2)), addUsb = false, authoritative = true)
        assertFalse("usb_host" in byName(noUsb))

        // vendor 局部配置（authoritative=false）：即使没列 vibrator_host/sensor_host 也保留原编号，已列出的宿主仍对齐编号
        val vendor = cfg(host("audio_host", 9))
        val part = Firmware.hosts(vendor, cfg(host("audio_host", 2), host("vibrator_host", 13), host("sensor_host", 12)), addUsb = false, authoritative = false)
        assertEquals("9", numOf(part, "audio_host")); assertEquals("13", numOf(part, "vibrator_host")); assertEquals("12", numOf(part, "sensor_host"))

        // 空列表、空壳配置或损坏 JSON 不能作为删除依据，原样保留 ours
        for (bad in listOf("{}", "{\"jobs\":[],\"services\":[]}", "{\"import\":[\"/a.cfg\"]}", "not json")) assertEquals(ours, Firmware.hosts(bad, ours))
    }

    @Test fun overlayMergesChipProdAndIgnoresVendorWhenAuthoritativeExists() {
        val c = container("merge")
        val ours = cfg(host("audio_host", 2), host("vibrator_host", 13), host("sensor_host", 12))
        // 两个权威来源分别提供 audio_host 与 sensor_host；vendor 里另有 vibrator_host 但优先级低于 chip_prod
        c.putText("original/chip_prod/etc/init/hdf_devhost.cfg", cfg(host("audio_host", 5)))
        c.putText("root/chip_prod/etc/init.hw/hdf_devhost.cfg", cfg(host("sensor_host", 31)))
        c.putText("root/vendor/etc/init.hw/hdf_devhost.cfg", cfg(host("vibrator_host", 99), host("audio_host", 99)))
        val tar = tarOf(mapOf("root/vendor/etc/init.msh.cfg" to ours))
        Firmware.overlay(c, "phone", null, true, mine = { ByteArrayInputStream(tar) })
        val t = c.mshCfg()
        assertEquals("5", numOf(t, "audio_host")); assertEquals("31", numOf(t, "sensor_host"))
        assertFalse("vibrator_host" in byName(t)); assertFalse("usb_host" in byName(t))
    }

    @Test fun overlayVendorPartialAndMaskedChipProdKeepVibratorAndSensor() {
        val ours = cfg(host("audio_host", 2), host("vibrator_host", 13), host("sensor_host", 12))
        // 权威 chip_prod 缺失，归档覆盖的又是空壳 empty.cfg（services=[]），vendor 为局部列表：绝不可误删 vibrator/sensor
        val c = container("vendor-partial")
        c.putText("root/vendor/etc/init.hw/hdf_devhost.cfg", cfg(host("audio_host", 8)))
        val tar = tarOf(mapOf("root/vendor/etc/init.msh.cfg" to ours, "root/chip_prod/etc/init/hdf_devhost.cfg" to "{\"jobs\":[],\"services\":[]}"))
        Firmware.overlay(c, "phone", null, true, mine = { ByteArrayInputStream(tar) })
        val t = c.mshCfg()
        assertEquals("8", numOf(t, "audio_host")); assertEquals("13", numOf(t, "vibrator_host")); assertEquals("12", numOf(t, "sensor_host"))

        // 权威与 vendor 列表都缺失、也没有上一轮 init.msh.cfg 时，保持原文件内容不动
        val bare = container("no-list")
        val tar2 = tarOf(mapOf("root/vendor/etc/init.msh.cfg" to ours, "root/chip_prod/etc/init/hdf_devhost.cfg" to "{}"))
        Firmware.overlay(bare, "phone", null, true, mine = { ByteArrayInputStream(tar2) })
        assertEquals(ours, bare.mshCfg())
    }

    @Test fun overlayResolvesImportedHostFiles() {
        val c = container("imported")
        c.putText("root/chip_prod/etc/init.hw/hdf_devhost.cfg", "{\"import\":[\"/chip_prod/etc/init/hosts/a.cfg\",\"/chip_prod/etc/init/hosts/b.cfg\"]}")
        c.putText("root/chip_prod/etc/init.hw/hosts/a.cfg", cfg(host("vibrator_host", 21)))
        c.putText("root/chip_prod/etc/init.hw/hosts/b.cfg", cfg(host("audio_host", 6)))
        val ours = cfg(host("audio_host", 2), host("vibrator_host", 13), host("sensor_host", 12))
        val tar = tarOf(mapOf("root/vendor/etc/init.msh.cfg" to ours))
        Firmware.overlay(c, "phone", null, true, mine = { ByteArrayInputStream(tar) })
        val t = c.mshCfg()
        assertEquals("6", numOf(t, "audio_host")); assertEquals("21", numOf(t, "vibrator_host")); assertFalse("sensor_host" in byName(t))
    }
}
