import com.sun.net.httpserver.HttpServer
import droidmony.Firmware
import droidmony.NetSource
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.*
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.*

/** The download in parts, against a server that breaks connections, refuses and is slow. */
class NetTest {
    private val data = Random(7).nextBytes(41_234_567); private val asked = AtomicInteger(); private val now = AtomicInteger(); private val most = AtomicInteger(); @Volatile private var tag = "\"a\""; @Volatile private var bad = false; @Volatile private var down = false
    /** Large parts wait here for each other: how many come side by side must not depend on how quickly the computer answers itself. */
    @Volatile private var meet: CountDownLatch? = null
    private val pool = Executors.newCachedThreadPool(); private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply { executor = pool; createContext("/") { x -> val k = asked.incrementAndGet(); most.accumulateAndGet(now.incrementAndGet(), ::maxOf); try {
        val (a, b) = Regex("bytes=(\\d+)-(\\d*)").find(x.requestHeaders.getFirst("Range"))!!.destructured.let { (a, b) -> a.toInt() to (b.toIntOrNull() ?: (data.size - 1)) }
        if (down || bad && k % 7 == 3) { x.sendResponseHeaders(503, -1) } else { x.responseHeaders.add("ETag", tag); x.responseHeaders.add("Content-Range", "bytes $a-$b/${data.size}"); val n = b - a + 1; if (n > 1 shl 20) meet?.let { it.countDown(); it.await(5, TimeUnit.SECONDS) }; x.sendResponseHeaders(206, n.toLong()); if (bad) Thread.sleep(Random.nextLong(30)); x.responseBody.write(data, a, if (bad && k % 5 == 1) n / 3 else n) } } catch (e: IOException) { } finally { now.decrementAndGet(); try { x.close() } catch (e: Exception) { } } }; start() }
    private fun source(stop: () -> Boolean = { false }, wait: (Boolean) -> Unit = {}, patience: Long = 20_000) = NetSource("https://update.dbankcdn.com/x.zip", stop, wait, patience, dial = { URL("http://127.0.0.1:${server.address.port}${it.file}").openConnection() as HttpURLConnection })
    @AfterTest fun end() { server.stop(0); pool.shutdownNow() }

    @Test fun whole() { val s = source(); assertEquals(data.size.toLong(), s.size); meet = CountDownLatch(5); assertContentEquals(data, s.open(0).use { it.readBytes() }); assertTrue(most.get() > 4, "side by side: $most"); assertContentEquals(data.copyOfRange(12_345_678, data.size), s.open(12_345_678).use { it.readBytes() }) }
    @Test fun broken() { val s = source(); bad = true; assertContentEquals(data, s.open(0).use { it.readBytes() }) }
    @Test fun littleLook() { val s = source(); val k = asked.get(); val b = ByteArray(56); s.open(20_000_000).use { var n = 0; while (n < 56) n += it.read(b, n, 56 - n) }; Thread.sleep(300); assertEquals(1, asked.get() - k); assertContentEquals(data.copyOfRange(20_000_000, 20_000_056), b) }
    @Test fun changed() { val s = source(); s.open(0).use { it.read(ByteArray(300_000)); tag = "\"b\""; assertFailsWith<IOException> { it.readBytes() } } }
    @Test fun stopped() { var x = false; val s = source({ x }); s.open(0).use { it.read(ByteArray(1000)); x = true; assertFailsWith<InterruptedIOException> { it.readBytes() } }; Thread.sleep(700); assertEquals(0, Thread.getAllStackTraces().keys.count { it.name == "part" && it.isAlive }) }
    @Test fun outage() { val told = mutableListOf<Boolean>(); val s = source(wait = { told.add(it) }); s.open(0).use { i -> val n = i.read(ByteArray(1000)); down = true; Thread { Thread.sleep(2500); down = false }.start(); assertEquals(data.size - n, i.readBytes().size) }; assertEquals(listOf(true, false), told) }
    @Test fun gone() { val s = source(patience = 1500); s.open(0).use { it.read(ByteArray(1000)); down = true; assertFailsWith<IOException> { it.readBytes() } } }

    /** 构造最小合法鸿蒙固件 zip（含 package_info 与 deflate 压缩的 update.bin），用于验证本地缓存下载与断点续传。 */
    private fun sampleZip(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            z.setLevel(1)
            z.putNextEntry(ZipEntry("package_info"))
            z.write("deviceModel=HBN-AL00;HBN-AL10;HBN-AL80\nversionCode=20700107\n".toByteArray())
            z.closeEntry()
            z.putNextEntry(ZipEntry("update.bin"))
            z.write(Random(99).nextBytes(2_500_000))
            z.closeEntry()
        }
        return out.toByteArray()
    }

    @Test fun downloadResumeAndEtagReset() {
        val zip = sampleZip()
        val zipAsked = AtomicInteger()
        var zipTag = "\"v1\""
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = pool
            createContext("/") { x ->
                zipAsked.incrementAndGet()
                val (a, b) = Regex("bytes=(\\d+)-(\\d*)").find(x.requestHeaders.getFirst("Range"))!!.destructured.let { (a, b) -> a.toInt() to (b.toIntOrNull() ?: (zip.size - 1)) }
                x.responseHeaders.add("ETag", zipTag)
                x.responseHeaders.add("Content-Range", "bytes $a-$b/${zip.size}")
                val n = b - a + 1
                x.sendResponseHeaders(206, n.toLong())
                x.responseBody.write(zip, a, n)
                x.close()
            }
            start()
        }
        val dir = Files.createTempDirectory("droidmony-dl-").toFile()
        try {
            val url = "https://update.dbankcdn.com/full/update_full_base.zip"
            fun makeSrc(stop: () -> Boolean) = NetSource(url, stop, dial = { URL("http://127.0.0.1:${srv.address.port}${it.file}").openConnection() as HttpURLConnection })
            val target = File(dir, Firmware.cacheName(url, Firmware.offers.first()))
            assertEquals("Droidmony_pura70-7.0.0.107_update_full_base.zip", target.name)

            // 1. 下载到中途主动停止，验证 .part 和 .meta 被保留
            var halt = false
            assertFailsWith<InterruptedIOException> {
                val s = makeSrc { halt }
                Firmware.download(s, target, url, s.etag, { halt }) { n -> if (n >= 600_000) halt = true }
            }
            val part = File(dir, target.name + ".part")
            val meta = File(dir, target.name + ".meta")
            assertTrue(part.isFile && part.length() >= 600_000 && part.length() < zip.size)
            assertTrue(meta.isFile)

            // 2. 相同 ETag 断点续传：验证首次 progress 大于等于上次进度且最终原子落盘
            val seen = mutableListOf<Long>()
            val s2 = makeSrc { false }
            val pack = Firmware.download(s2, target, url, s2.etag, { false }) { seen += it }
            assertEquals("7.0.0.107", pack.version)
            assertEquals("pura70-7.0.0.107", pack.offer?.id)
            assertTrue(seen.first() >= 600_000)
            assertTrue(target.isFile && !part.exists() && !meta.exists())
            assertContentEquals(zip, target.readBytes())

            // 3. 完整命中缓存：不再发起额外正文 Range 请求（仅 NetSource 构造探头 1 次，download 0 读取）
            val before = zipAsked.get()
            val s3 = makeSrc { false }
            val packHit = Firmware.download(s3, target, url, s3.etag)
            assertEquals(pack.code, packHit.code)
            assertEquals(1, zipAsked.get() - before)

            // 4. 服务端 ETag 变更时，旧 .part 自动作废并重头下载
            target.delete()
            part.writeBytes(ByteArray(300_000))
            meta.writeText("url=$url\nsize=${zip.size}\netag=\"v1\"\n")
            zipTag = "\"v2\""
            val s4 = makeSrc { false }
            val packReset = Firmware.download(s4, target, url, s4.etag)
            assertEquals("pura70-7.0.0.107", packReset.offer?.id)
            assertContentEquals(zip, target.readBytes())
        } finally {
            srv.stop(0); dir.deleteRecursively()
        }
    }
}
