package droidmony

import java.io.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.*
import kotlin.test.*

/** The signer against OpenSSL and, if DROIDMONY_SIGNER names OpenHarmony's hap-sign-tool.jar, against that; DROIDMONY_HAP can name a real package. */
class SignerTest {
    private fun sh(d: File, vararg c: String): Pair<Int, String> { val p = ProcessBuilder(*c).directory(d).redirectErrorStream(true).start(); val t = p.inputStream.bufferedReader().readText(); return p.waitFor() to t }
    private fun made(f: File) = ZipOutputStream(f.outputStream()).use { z -> fun put(n: String, b: ByteArray, plain: Boolean) { val e = ZipEntry(n); if (plain) { e.method = ZipEntry.STORED; e.size = b.size.toLong(); e.crc = CRC32().apply { update(b) }.value }; z.putNextEntry(e); z.write(b); z.closeEntry() }
        put("module.json", """{"app":{"bundleName":"dev.msh.test"},"module":{"name":"entry","requestPermissions":[{"name":"ohos.permission.INTERNET"}]}}""".toByteArray(), false); put("resources/base/media/a.png", ByteArray(3001) { it.toByte() }, true); put("libs/arm64-v8a/libx.so", ByteArray(2_500_000) { (it * 7).toByte() }, true); put("ets/modules.abc", ByteArray(5000) { 3 }, true) }
    private fun contents(f: File) = ZipFile(f).use { z -> z.entries().asSequence().associate { it.name to z.getInputStream(it).readBytes().contentHashCode() } }

    @Test fun signs() { val d = File(System.getProperty("java.io.tmpdir"), "sign-test-" + System.nanoTime()); d.mkdirs()
        try { val k = Signer.keys(File(d, "keys")); assertContentEquals(k.leaf, Signer.keys(File(d, "keys")).leaf); val a = File(d, "a.hap"); made(a); assertFalse(Signer.signed(a))
            for (from in listOfNotNull(a, System.getenv("DROIDMONY_HAP")?.let { File(it) })) { val b = File(d, "b.hap"); val x = Signer.hap(from, b, k, listOf("ohos.permission.CAMERA")); assertTrue(Signer.signed(b)); assertTrue("ohos.permission.CAMERA" in x.permissions); assertEquals(contents(from), contents(b))
                val again = File(d, "c.hap"); Signer.hap(b, again, k); assertEquals(contents(b), contents(again))
                RandomAccessFile(b, "r").use { r -> val t = ByteArray(r.length().toInt()); r.readFully(t); if (from === a) for (n in listOf("libs/arm64-v8a/libx.so", "ets/modules.abc")) { val i = String(t, Charsets.ISO_8859_1).indexOf(n); val extra = (t[i - 2].toInt() and 255) or (t[i - 1].toInt() and 255 shl 8); assertEquals(0, (i + n.length + extra) % 4096, n) } }
                System.getenv("DROIDMONY_SIGNER")?.let { val r = sh(d, "java", "-jar", it, "verify-app", "-inFile", b.path, "-outCertChain", "o.cer", "-outProfile", "o.p7b", "-inForm", "zip"); assertTrue(r.first == 0 && "verify-app success" in r.second.lowercase(), r.second); val v = sh(d, "/usr/bin/openssl", "smime", "-verify", "-inform", "DER", "-in", "o.p7b", "-noverify"); assertEquals(0, v.first, v.second); assertTrue(x.bundle in v.second, v.second) } }
            File(d, "keys/root.der").copyTo(File(d, "root.der")); val v = sh(d, "/bin/sh", "-c", "O=/usr/bin/openssl; \$O x509 -inform DER -in root.der -out r.pem && \$O x509 -inform DER -in keys/app.der -out l.pem && \$O verify -CAfile r.pem l.pem"); assertEquals(0, v.first, v.second)
            val bad = File(d, "bad.hap"); bad.writeBytes(ByteArray(100)); assertFailsWith<IOException> { Signer.hap(bad, File(d, "x.hap"), k) }
        } finally { d.deleteRecursively() } }

    @Test fun trusted() { val d = File(System.getProperty("java.io.tmpdir"), "trust-test-" + System.nanoTime()); d.mkdirs()
        try { val k = Signer.keys(File(d, "keys")); assertFalse(Signer.trusted(d, k)); assertFalse(File(d, "trusted_root_ca.json").exists()); File(d, "trusted_root_ca.json").writeText("{\"C=A\":\"x\"}"); File(d, "trusted_apps_sources.json").writeText("{\"version\":\"1\",\"trust-app-source\":[{\"name\":\"one\"}]}")
            assertFalse(Signer.trusted(d, k)); assertTrue(Signer.trust(d, k)); assertTrue(Signer.trusted(d, k)); assertFalse(Signer.trust(d, k)); val s = (Json.parse(File(d, "trusted_apps_sources.json").readText()) as Map<*, *>)["trust-app-source"] as List<*>; assertEquals(2, s.size); assertEquals("one", (s[0] as Map<*, *>)["name"]); assertEquals("x", (Json.parse(File(d, "trusted_root_ca.json").readText()) as Map<*, *>)["C=A"])
            assertTrue(Signer.trust(d, Signer.keys(File(d, "other")))); assertEquals(2, ((Json.parse(File(d, "trusted_apps_sources.json").readText()) as Map<*, *>)["trust-app-source"] as List<*>).size)
        } finally { d.deleteRecursively() } }

    /** 从已签名的 HAP 文件中直接解析出签名块内的 Profile JSON（纯 JVM，跨平台验证）。 */
    @Suppress("UNCHECKED_CAST")
    private fun extractProfile(hap: File): Map<String, Any?> = RandomAccessFile(hap, "r").use { r ->
        val size = r.length()
        val tailLen = minOf(size, 65557L).toInt()
        val tail = ByteArray(tailLen); r.seek(size - tailLen); r.readFully(tail)
        val tb = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        val eocd = (tailLen - 22 downTo 0).first { tb.getInt(it) == 0x06054b50 && (tb.getShort(it + 20).toInt() and 0xffff) == tailLen - 22 - it }
        val cdOff = tb.getInt(eocd + 16).toLong() and 0xffffffffL
        val footer = ByteArray(32); r.seek(cdOff - 32); r.readFully(footer)
        val fb = ByteBuffer.wrap(footer).order(ByteOrder.LITTLE_ENDIAN)
        val blockCount = fb.getInt(0)
        val blockSize = fb.getLong(4)
        val blockStart = cdOff - blockSize
        val headers = ByteArray(blockCount * 12); r.seek(blockStart); r.readFully(headers)
        val hb = ByteBuffer.wrap(headers).order(ByteOrder.LITTLE_ENDIAN)
        var profOff = -1L; var profLen = 0
        for (i in 0 until blockCount) {
            val type = hb.getInt(i * 12)
            val len = hb.getInt(i * 12 + 4)
            val off = hb.getInt(i * 12 + 8).toLong() and 0xffffffffL
            if (type == 0x20000002) { profOff = blockStart + off; profLen = len; break }
        }
        assertTrue(profOff >= 0 && profLen > 0, "profile block missing")
        val p7 = ByteArray(profLen); r.seek(profOff); r.readFully(p7)
        val key = "\"version-name\"".toByteArray(Charsets.UTF_8)
        val keyPos = (0..p7.size - key.size).first { idx -> key.indices.all { j -> p7[idx + j] == key[j] } }
        val start = (keyPos downTo 0).first { p7[it].toInt().toChar() == '{' }
        var depth = 0; var end = -1
        for (idx in start until p7.size) {
            when (p7[idx].toInt().toChar()) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) { end = idx + 1; break } }
            }
        }
        assertTrue(end > start, "profile json truncated")
        Json.parse(String(p7, start, end - start, Charsets.UTF_8)) as Map<String, Any?>
    }

    @Test fun aclsOption() {
        val d = File(System.getProperty("java.io.tmpdir"), "acl-test-" + System.nanoTime())
        d.mkdirs()
        try {
            val k = Signer.keys(File(d, "keys"))
            val src = File(d, "in.hap"); made(src)

            // 1. 默认 acls = null：与旧行为完全一致，包含所有声明权限
            val defOut = File(d, "default.hap")
            var lastP = 0f
            val aboutDef = Signer.hap(src, defOut, k, listOf("ohos.permission.CAMERA")) { lastP = it }
            assertTrue(Signer.signed(defOut))
            assertTrue(lastP > 0f)
            assertEquals(contents(src), contents(defOut))
            assertEquals("dev.msh.test", aboutDef.bundle)
            val defProf = extractProfile(defOut)
            val defAcls = (defProf["acls"] as Map<*, *>)["allowed-acls"] as List<*>
            assertEquals(listOf("ohos.permission.INTERNET", "ohos.permission.CAMERA"), defAcls)

            // 2. 显式 acls = emptyList()：仅普通权限，allowed-acls 为空且包结构与签名仍合法
            val noAclOut = File(d, "noacl.hap")
            var noAclP = 0f
            val aboutNoAcl = Signer.hap(src, noAclOut, k, listOf("ohos.permission.CAMERA"), emptyList()) { noAclP = it }
            assertTrue(Signer.signed(noAclOut))
            assertTrue(noAclP > 0f)
            assertEquals(contents(src), contents(noAclOut))
            assertEquals("dev.msh.test", aboutNoAcl.bundle)
            val noAclProf = extractProfile(noAclOut)
            val noAclList = (noAclProf["acls"] as Map<*, *>)["allowed-acls"] as List<*>
            assertTrue(noAclList.isEmpty(), "expected empty allowed-acls, got $noAclList")
            assertEquals("dev.msh.test", (noAclProf["bundle-info"] as Map<*, *>)["bundle-name"])
        } finally {
            d.deleteRecursively()
        }
    }

    @Test fun trustRootsAddsWithoutOverwriting() { val d = File(System.getProperty("java.io.tmpdir"), "roots-test-" + System.nanoTime()); d.mkdirs()
        try { val k = Signer.keys(File(d, "keys")); val f = File(d, "trusted_root_ca.json"); f.writeText("{\"C=A\":\"keep\"}")
            val pem = "-----BEGIN CERTIFICATE-----\n" + java.util.Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(k.root) + "\n-----END CERTIFICATE-----\n"
            assertTrue(Signer.trustRoots(d, listOf(pem.toByteArray())))
            assertFalse(Signer.trustRoots(d, listOf(pem.toByteArray())))
            val m = Json.parse(f.readText()) as Map<*, *>
            assertEquals("keep", m["C=A"])
            assertTrue(m.containsKey("C=ZZ, O=msh, OU=Droidmony, CN=Droidmony Sideload Root"))
        } finally { d.deleteRecursively() } }
}
