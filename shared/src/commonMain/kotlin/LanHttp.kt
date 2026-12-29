package droidmony

/**
 * 局域网浏览器导入（LanDrop）的纯 HTTP 请求头解析与安全校验模块。
 *
 * 严格安全契约：
 * - 头部总大小上限 16 KiB；
 * - 固定时间比较 token；
 * - 拒绝任何 Transfer-Encoding（包括 chunked）；
 * - POST /upload 必须带合法正整数 Content-Length 且不超过 4 GiB；
 * - 文件名禁止包含 /、\、..（含 URL 编码绕过）且扩展名仅限 .hap / .hsp / .app。
 */
object LanHttp {
    const val MAX_HEADER_BYTES = 16 * 1024
    const val MAX_UPLOAD_BYTES = 4L * 1024 * 1024 * 1024
    const val MIN_FREE_RESERVE_BYTES = 256L * 1024 * 1024
    private val ALLOWED_EXTS = listOf(".hap", ".hsp", ".app")

    sealed class Request {
        data object GetPage : Request()
        data class PostUpload(
            val safeName: String,
            val displayName: String,
            val contentLength: Long,
        ) : Request()
        data class Reject(val status: Int, val reason: String) : Request()
    }

    /** 固定时间字符串比较（按 UTF-8 字节逐位异或），避免 token 时序侧信道泄露。 */
    fun constantTimeEquals(a: String, b: String): Boolean {
        val ab = a.encodeToByteArray()
        val bb = b.encodeToByteArray()
        var diff = ab.size xor bb.size
        val len = maxOf(ab.size, bb.size)
        for (i in 0 until len) {
            val x = if (i < ab.size) ab[i].toInt() and 0xff else 0
            val y = if (i < bb.size) bb[i].toInt() and 0xff else 0
            diff = diff or (x xor y)
        }
        return diff == 0 && ab.isNotEmpty()
    }

    /**
     * 在最多 MAX_HEADER_BYTES 字节的原始缓冲区中查找 HTTP 头部结束分隔符 `\r\n\r\n`。
     * 返回头部结束位置（包含 `\r\n\r\n` 之后的第一个 body 字节偏移），未找到返回 -1。
     */
    fun findHeaderEnd(buf: ByteArray, length: Int): Int {
        val limit = minOf(length, MAX_HEADER_BYTES)
        var i = 0
        while (i + 3 < limit) {
            if (buf[i] == 13.toByte() && buf[i + 1] == 10.toByte() && buf[i + 2] == 13.toByte() && buf[i + 3] == 10.toByte()) {
                return i + 4
            }
            i++
        }
        return -1
    }

    /** 解析单个 HTTP 请求头部文本（不含末尾空行）并完成全部路由与安全校验。 */
    fun parseHeader(rawHeader: String, expectedToken: String): Request {
        if (rawHeader.encodeToByteArray().size > MAX_HEADER_BYTES) {
            return Request.Reject(431, "request header too large")
        }
        val lines = rawHeader.split("\r\n")
        if (lines.isEmpty() || lines[0].isBlank()) return Request.Reject(400, "empty request")

        val reqLine = lines[0].split(' ')
        if (reqLine.size != 3) return Request.Reject(400, "malformed request line")
        val method = reqLine[0]
        val target = reqLine[1]
        val version = reqLine[2]
        if (version != "HTTP/1.1" && version != "HTTP/1.0") return Request.Reject(505, "unsupported http version")

        val headers = LinkedHashMap<String, MutableList<String>>()
        for (idx in 1 until lines.size) {
            val line = lines[idx]
            if (line.isEmpty()) continue
            val colon = line.indexOf(':')
            if (colon <= 0) return Request.Reject(400, "malformed header")
            val name = line.substring(0, colon).trim().lowercase()
            val value = line.substring(colon + 1).trim()
            headers.getOrPut(name) { ArrayList() }.add(value)
        }

        // 任何 Transfer-Encoding（含 chunked）一律拒绝
        if (headers.containsKey("transfer-encoding")) {
            return Request.Reject(400, "transfer-encoding not supported")
        }

        val qIdx = target.indexOf('?')
        val path = if (qIdx >= 0) target.substring(0, qIdx) else target
        val rawQuery = if (qIdx >= 0) target.substring(qIdx + 1) else ""
        val query = parseQuery(rawQuery) ?: return Request.Reject(400, "invalid query encoding")

        val token = query["token"] ?: ""
        if (!constantTimeEquals(token, expectedToken)) {
            return Request.Reject(403, "invalid token")
        }

        return when {
            method == "GET" && (path == "/" || path == "/index.html") -> Request.GetPage
            method == "POST" && path == "/upload" -> {
                val clList = headers["content-length"]
                if (clList.isNullOrEmpty()) return Request.Reject(411, "missing content-length")
                if (clList.size != 1) return Request.Reject(400, "duplicate content-length")
                val clRaw = clList[0]
                if (!Regex("^[0-9]{1,18}$").matches(clRaw)) return Request.Reject(400, "invalid content-length")
                val contentLength = clRaw.toLongOrNull() ?: return Request.Reject(400, "invalid content-length")
                if (contentLength <= 0L) return Request.Reject(400, "empty body")
                if (contentLength > MAX_UPLOAD_BYTES) return Request.Reject(413, "file exceeds 4 GB limit")

                val rawName = rawQueryParam(rawQuery, "name") ?: return Request.Reject(400, "missing file name")
                // 先在原始编码和解码后双重拦截路径分隔符与 ..
                val decodedName = query["name"] ?: return Request.Reject(400, "missing file name")
                val safeName = validateAndSanitizeName(rawName, decodedName)
                    ?: return Request.Reject(400, "invalid file name or extension")
                Request.PostUpload(safeName = safeName, displayName = decodedName, contentLength = contentLength)
            }
            method != "GET" && method != "POST" -> Request.Reject(405, "method not allowed")
            else -> Request.Reject(404, "not found")
        }
    }

    private fun rawQueryParam(rawQuery: String, key: String): String? {
        if (rawQuery.isEmpty()) return null
        for (part in rawQuery.split('&')) {
            val eq = part.indexOf('=')
            val k = if (eq >= 0) part.substring(0, eq) else part
            if (k == key) return if (eq >= 0) part.substring(eq + 1) else ""
        }
        return null
    }

    private fun parseQuery(rawQuery: String): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        if (rawQuery.isEmpty()) return out
        for (part in rawQuery.split('&')) {
            if (part.isEmpty()) continue
            val eq = part.indexOf('=')
            val rk = if (eq >= 0) part.substring(0, eq) else part
            val rv = if (eq >= 0) part.substring(eq + 1) else ""
            val k = urlDecode(rk) ?: return null
            val v = urlDecode(rv) ?: return null
            out[k] = v
        }
        return out
    }

    private fun urlDecode(s: String): String? {
        val out = ByteArray(s.length * 3)
        var n = 0
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            when {
                ch == '%' -> {
                    if (i + 2 >= s.length) return null
                    val hi = hexDigit(s[i + 1])
                    val lo = hexDigit(s[i + 2])
                    if (hi < 0 || lo < 0) return null
                    out[n++] = ((hi shl 4) or lo).toByte()
                    i += 3
                }
                ch == '+' -> {
                    out[n++] = ' '.code.toByte()
                    i++
                }
                ch.code < 0x80 -> {
                    out[n++] = ch.code.toByte()
                    i++
                }
                else -> {
                    val bytes = ch.toString().encodeToByteArray()
                    for (b in bytes) out[n++] = b
                    i++
                }
            }
        }
        return out.copyOf(n).decodeToString()
    }

    private fun hexDigit(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    /** 严格校验上传文件名并转换为可安全落盘的 ASCII 文件名；违规返回 null。 */
    fun validateAndSanitizeName(rawEncoded: String, decoded: String): String? {
        if (decoded.isBlank() || decoded.length > 240) return null
        if (decoded.any { it.code < 32 || it.code == 127 }) return null
        if ('/' in decoded || '\\' in decoded || ".." in decoded) return null
        val lowerRaw = rawEncoded.lowercase()
        if ("%2f" in lowerRaw || "%5c" in lowerRaw || ".." in lowerRaw || "%2e%2e" in lowerRaw) return null

        val lower = decoded.lowercase()
        val ext = ALLOWED_EXTS.firstOrNull { lower.endsWith(it) } ?: return null
        val stem = decoded.substring(0, decoded.length - ext.length)
        if (stem.isBlank()) return null

        val cleaned = stem.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('.', '_', '-')
        val safeStem = if (cleaned.isNotEmpty() && ".." !in cleaned) {
            cleaned.take(100).trimEnd('.', '_', '-').ifEmpty { fallbackTag(decoded) }
        } else {
            fallbackTag(decoded)
        }
        val candidate = "$safeStem$ext"
        if (".." in candidate || !Regex("^[A-Za-z0-9._-]{1,120}$").matches(candidate)) return null
        return candidate
    }

    private fun fallbackTag(s: String): String {
        var h = 2166136261u
        for (b in s.encodeToByteArray()) {
            h = (h xor (b.toUInt() and 0xffu)) * 16777619u
        }
        return "pkg_" + h.toString(16).padStart(8, '0')
    }
}
