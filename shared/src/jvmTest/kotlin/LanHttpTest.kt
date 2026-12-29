package droidmony

import kotlin.test.*

class LanHttpTest {
    private val token = "0123456789abcdef0123456789abcdef"

    @Test fun getPageAuth() {
        val ok = LanHttp.parseHeader("GET /?token=$token HTTP/1.1\r\nHost: 192.168.1.10:8080", token)
        assertEquals(LanHttp.Request.GetPage, ok)

        val badLen = LanHttp.parseHeader("GET /?token=short HTTP/1.1\r\nHost: x", token)
        assertEquals(403, (badLen as LanHttp.Request.Reject).status)

        val badSameLen = LanHttp.parseHeader("GET /?token=0123456789abcdef0123456789abcde0 HTTP/1.1\r\nHost: x", token)
        assertEquals(403, (badSameLen as LanHttp.Request.Reject).status)

        val missingTok = LanHttp.parseHeader("GET / HTTP/1.1\r\nHost: x", token)
        assertEquals(403, (missingTok as LanHttp.Request.Reject).status)

        val wrongPath = LanHttp.parseHeader("GET /secret?token=$token HTTP/1.1\r\nHost: x", token)
        assertEquals(404, (wrongPath as LanHttp.Request.Reject).status)
    }

    @Test fun validUploads() {
        val h1 = "POST /upload?token=$token&name=MyApp-1.0.hap HTTP/1.1\r\nHost: x\r\nContent-Length: 1024"
        val r1 = LanHttp.parseHeader(h1, token) as LanHttp.Request.PostUpload
        assertEquals("MyApp-1.0.hap", r1.safeName)
        assertEquals("MyApp-1.0.hap", r1.displayName)
        assertEquals(1024L, r1.contentLength)

        // 中文 UTF-8 URL 编码文件名
        val h2 = "POST /upload?token=$token&name=%E6%B5%8B%E8%AF%95%20%E5%BA%94%E7%94%A8.app HTTP/1.1\r\nHost: x\r\nContent-Length: 4096"
        val r2 = LanHttp.parseHeader(h2, token) as LanHttp.Request.PostUpload
        assertTrue(r2.safeName.endsWith(".app"))
        assertTrue(Regex("^[A-Za-z0-9._-]+$").matches(r2.safeName))
        assertEquals("测试 应用.app", r2.displayName)
        assertEquals(4096L, r2.contentLength)

        val h3 = "POST /upload?token=$token&name=mod.HSP HTTP/1.1\r\nHost: x\r\nContent-Length: ${LanHttp.MAX_UPLOAD_BYTES}"
        val r3 = LanHttp.parseHeader(h3, token) as LanHttp.Request.PostUpload
        assertEquals("mod.hsp", r3.safeName)
        assertEquals(LanHttp.MAX_UPLOAD_BYTES, r3.contentLength)
    }

    @Test fun rejectHeaderSizeAndFraming() {
        // 超过 16 KiB 头部被拒
        val huge = "GET /?token=$token HTTP/1.1\r\nX-Pad: " + "a".repeat(LanHttp.MAX_HEADER_BYTES + 10)
        assertEquals(431, (LanHttp.parseHeader(huge, token) as LanHttp.Request.Reject).status)

        // findHeaderEnd 超过 16 KiB 边界返回 -1
        val raw = ("GET / HTTP/1.1\r\nX: " + "a".repeat(LanHttp.MAX_HEADER_BYTES) + "\r\n\r\n").encodeToByteArray()
        assertEquals(-1, LanHttp.findHeaderEnd(raw, raw.size))

        // 拒绝任何 Transfer-Encoding（包括 chunked）
        val chunked = "POST /upload?token=$token&name=a.hap HTTP/1.1\r\nTransfer-Encoding: chunked\r\nContent-Length: 100"
        assertEquals(400, (LanHttp.parseHeader(chunked, token) as LanHttp.Request.Reject).status)

        val teIdentity = "POST /upload?token=$token&name=a.hap HTTP/1.1\r\nTransfer-Encoding: identity\r\nContent-Length: 100"
        assertEquals(400, (LanHttp.parseHeader(teIdentity, token) as LanHttp.Request.Reject).status)

        // 缺失、非法、负数、零、重复和超 4GB 的 Content-Length
        assertEquals(411, (LanHttp.parseHeader("POST /upload?token=$token&name=a.hap HTTP/1.1\r\nHost: x", token) as LanHttp.Request.Reject).status)
        assertEquals(400, (LanHttp.parseHeader("POST /upload?token=$token&name=a.hap HTTP/1.1\r\nContent-Length: abc", token) as LanHttp.Request.Reject).status)
        assertEquals(400, (LanHttp.parseHeader("POST /upload?token=$token&name=a.hap HTTP/1.1\r\nContent-Length: -5", token) as LanHttp.Request.Reject).status)
        assertEquals(400, (LanHttp.parseHeader("POST /upload?token=$token&name=a.hap HTTP/1.1\r\nContent-Length: 0", token) as LanHttp.Request.Reject).status)
        assertEquals(400, (LanHttp.parseHeader("POST /upload?token=$token&name=a.hap HTTP/1.1\r\nContent-Length: 10\r\nContent-Length: 10", token) as LanHttp.Request.Reject).status)
        assertEquals(413, (LanHttp.parseHeader("POST /upload?token=$token&name=a.hap HTTP/1.1\r\nContent-Length: ${LanHttp.MAX_UPLOAD_BYTES + 1}", token) as LanHttp.Request.Reject).status)
    }

    @Test fun rejectUnsafeNamesAndExtensions() {
        val badNames = listOf(
            "evil.apk",
            "archive.zip",
            "script.sh",
            "../evil.hap",
            "..%2fevil.hap",
            "%2e%2e%2fevil.hap",
            "sub/app.hap",
            "sub%2Fapp.hap",
            "sub\\app.hap",
            "sub%5Capp.hap",
            "a..b.hap",
            ".hap",
            "",
        )
        for (n in badNames) {
            val r = LanHttp.parseHeader("POST /upload?token=$token&name=$n HTTP/1.1\r\nContent-Length: 128", token)
            assertTrue(r is LanHttp.Request.Reject && r.status == 400, "expected 400 for name='$n', got $r")
        }
    }
}
