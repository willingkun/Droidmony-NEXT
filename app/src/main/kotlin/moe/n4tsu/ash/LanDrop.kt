package moe.n4tsu.ash

import android.content.Context
import droidmony.LanHttp
import droidmony.Meter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 手机端临时局域网 HTTP 导入服务：
 * - 随机端口监听，最长存活 10 分钟（到时或离开界面/点击停止/开始安装时立即关闭）；
 * - 随机 16 字节 hex token 鉴权，全部头部与文件名校验复用 shared 层 LanHttp 纯函数；
 * - 浏览器通过 XMLHttpRequest POST /upload?token=...&name=... 直接以原始文件体上传（零 multipart），
 *   同一时刻仅允许 1 个上传，写入 <name>.part 读满 Content-Length 后原子改名，异常断开必删 .part。
 */
class LanDrop(
    private val context: Context,
    private val deviceId: String,
    private val onState: (State) -> Unit,
) {
    data class UploadedFile(val file: File, val displayName: String, val size: Long)

    data class State(
        val running: Boolean = false,
        val url: String = "",
        val port: Int = 0,
        val token: String = "",
        val expiresAtMs: Long = 0L,
        val activeUpload: String? = null,
        val activeProgress: Float = 0f,
        val uploaded: List<UploadedFile> = emptyList(),
        val error: String? = null,
    )

    companion object {
        const val MAX_LIFETIME_MS = 10 * 60_000L
        private const val SOCKET_TIMEOUT_MS = 30_000
    }

    private val closed = AtomicBoolean(false)
    private val uploading = AtomicBoolean(false)
    private val uploadedLock = Any()
    private val uploadedList = ArrayList<UploadedFile>()
    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val pool = Executors.newCachedThreadPool()
    private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()

    private val token: String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private var currentUrl = ""
    private var currentPort = 0
    private var expiresAt = 0L

    fun start() {
        if (closed.get()) return
        try {
            val dropDir = Installer.dropFolder(context, deviceId)
            if (!dropDir.isDirectory) throw IOException("cannot create drop folder")
            val ss = ServerSocket(0)
            server = ss
            currentPort = ss.localPort
            val ip = localIpv4()
            currentUrl = "http://$ip:$currentPort/?token=$token"
            expiresAt = System.currentTimeMillis() + MAX_LIFETIME_MS
            emit(running = true)

            timer.schedule({ stop() }, MAX_LIFETIME_MS, TimeUnit.MILLISECONDS)

            acceptThread = Thread({
                while (!closed.get()) {
                    val sock = try {
                        ss.accept()
                    } catch (_: IOException) {
                        break
                    }
                    if (closed.get()) {
                        try { sock.close() } catch (_: IOException) {}
                        break
                    }
                    pool.execute { handle(sock, dropDir) }
                }
            }, "lan-drop-accept").apply { isDaemon = true; start() }
        } catch (e: Exception) {
            emit(running = false, error = e.message ?: "$e")
            stop()
        }
    }

    fun stop() {
        if (!closed.compareAndSet(false, true)) return
        try { server?.close() } catch (_: IOException) {}
        server = null
        timer.shutdownNow()
        pool.shutdownNow()
        emit(running = false, activeUpload = null, activeProgress = 0f)
    }

    private fun emit(
        running: Boolean = !closed.get(),
        activeUpload: String? = null,
        activeProgress: Float = 0f,
        error: String? = null,
    ) {
        val snapshot = synchronized(uploadedLock) { uploadedList.toList() }
        onState(
            State(
                running = running,
                url = currentUrl,
                port = currentPort,
                token = token,
                expiresAtMs = expiresAt,
                activeUpload = activeUpload,
                activeProgress = activeProgress,
                uploaded = snapshot,
                error = error,
            )
        )
    }

    private fun handle(sock: Socket, dropDir: File) {
        sock.soTimeout = SOCKET_TIMEOUT_MS
        try {
            sock.use { s ->
                val input = s.getInputStream()
                val out = s.getOutputStream()

                // 1. 仅在 16 KiB 上限内读取 HTTP 请求头
                val headerBuf = ByteArray(LanHttp.MAX_HEADER_BYTES + 1)
                var have = 0
                var bodyStart = -1
                while (have <= LanHttp.MAX_HEADER_BYTES) {
                    val k = input.read(headerBuf, have, headerBuf.size - have)
                    if (k < 0) return
                    have += k
                    bodyStart = LanHttp.findHeaderEnd(headerBuf, have)
                    if (bodyStart >= 0) break
                }
                if (bodyStart < 0) {
                    writeResp(out, 431, "Request Header Fields Too Large", "text/plain; charset=utf-8", "request header exceeds 16 KB".toByteArray())
                    return
                }

                val headerText = String(headerBuf, 0, bodyStart - 4, Charsets.ISO_8859_1)
                when (val req = LanHttp.parseHeader(headerText, token)) {
                    is LanHttp.Request.Reject -> {
                        writeResp(out, req.status, reasonPhrase(req.status), "text/plain; charset=utf-8", req.reason.toByteArray())
                    }
                    is LanHttp.Request.GetPage -> {
                        val html = pageHtml(token).toByteArray(Charsets.UTF_8)
                        writeResp(out, 200, "OK", "text/html; charset=utf-8", html)
                    }
                    is LanHttp.Request.PostUpload -> {
                        handleUpload(req, dropDir, headerBuf, bodyStart, have - bodyStart, input, out)
                    }
                }
            }
        } catch (_: SocketTimeoutException) {
            // 超时直接断开
        } catch (_: IOException) {
        }
    }

    private fun handleUpload(
        req: LanHttp.Request.PostUpload,
        dropDir: File,
        headBuf: ByteArray,
        bodyOffset: Int,
        initialBytes: Int,
        input: java.io.InputStream,
        out: java.io.OutputStream,
    ) {
        if (!uploading.compareAndSet(false, true)) {
            writeResp(out, 409, "Conflict", "text/plain; charset=utf-8", "another upload is already in progress".toByteArray())
            return
        }
        val part = File(dropDir, req.safeName + ".part")
        var completed = false
        try {
            val needSpace = req.contentLength + LanHttp.MIN_FREE_RESERVE_BYTES
            if (Installer.free(context) < needSpace) {
                writeResp(out, 507, "Insufficient Storage", "text/plain; charset=utf-8", "not enough free space on phone (need ${Meter.size(needSpace)})".toByteArray())
                return
            }
            emit(activeUpload = req.displayName, activeProgress = 0f)

            var written = 0L
            var lastUi = System.nanoTime()
            FileOutputStream(part).use { fos ->
                if (initialBytes > 0) {
                    val take = minOf(initialBytes.toLong(), req.contentLength).toInt()
                    fos.write(headBuf, bodyOffset, take)
                    written += take
                }
                val buf = ByteArray(1 shl 16)
                while (written < req.contentLength) {
                    if (closed.get()) throw IOException("server stopped")
                    val want = minOf(buf.size.toLong(), req.contentLength - written).toInt()
                    val k = input.read(buf, 0, want)
                    if (k < 0) throw IOException("connection closed early")
                    fos.write(buf, 0, k)
                    written += k
                    val now = System.nanoTime()
                    if (now - lastUi > 200_000_000L || written == req.contentLength) {
                        lastUi = now
                        emit(activeUpload = req.displayName, activeProgress = written.toFloat() / req.contentLength)
                    }
                }
                fos.fd.sync()
            }

            if (written != req.contentLength) throw IOException("truncated upload")

            val finalFile = File(dropDir, req.safeName)
            try {
                Files.move(part.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: IOException) {
                try {
                    Files.move(part.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } catch (_: IOException) {
                    if (finalFile.exists()) finalFile.delete()
                    if (!part.renameTo(finalFile)) throw IOException("cannot finalize uploaded file")
                }
            }
            completed = true
            synchronized(uploadedLock) {
                uploadedList.removeAll { it.file.name == finalFile.name }
                uploadedList.add(UploadedFile(finalFile, req.displayName, finalFile.length()))
            }
            emit(activeUpload = null, activeProgress = 0f)
            val body = """{"ok":true,"name":"${finalFile.name}","size":${finalFile.length()}}""".toByteArray(Charsets.UTF_8)
            writeResp(out, 200, "OK", "application/json; charset=utf-8", body)
        } catch (e: Exception) {
            emit(activeUpload = null, activeProgress = 0f)
            try {
                writeResp(out, 500, "Internal Server Error", "text/plain; charset=utf-8", (e.message ?: "upload failed").toByteArray())
            } catch (_: IOException) {}
        } finally {
            if (!completed && part.exists()) part.delete()
            uploading.set(false)
        }
    }

    private fun writeResp(out: java.io.OutputStream, code: Int, phrase: String, contentType: String, body: ByteArray) {
        val header = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(phrase).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }

    private fun reasonPhrase(code: Int): String = when (code) {
        400 -> "Bad Request"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        409 -> "Conflict"
        411 -> "Length Required"
        413 -> "Payload Too Large"
        431 -> "Request Header Fields Too Large"
        505 -> "HTTP Version Not Supported"
        507 -> "Insufficient Storage"
        else -> "Error"
    }

    private fun localIpv4(): String {
        var fallback: String? = null
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val host = addr.hostAddress ?: continue
                        if (iface.name.startsWith("wlan") || iface.name.startsWith("ap")) return host
                        if (fallback == null && addr.isSiteLocalAddress) fallback = host
                    }
                }
            }
        } catch (_: Exception) {}
        return fallback ?: "127.0.0.1"
    }

    private fun pageHtml(tok: String): String = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Droidmony-NEXT LAN Import</title>
<style>
  :root{color-scheme:light dark}
  body{font-family:system-ui,-apple-system,sans-serif;max-width:640px;margin:32px auto;padding:0 16px;line-height:1.5}
  .box{border:2px dashed #6750a4;border-radius:16px;padding:28px;text-align:center;cursor:pointer;margin:16px 0}
  .box.over{background:rgba(103,80,164,.12)}
  button{background:#6750a4;color:#fff;border:0;border-radius:999px;padding:10px 22px;font-size:15px;cursor:pointer}
  button:disabled{opacity:.5;cursor:not-allowed}
  .item{border:1px solid rgba(128,128,128,.3);border-radius:12px;padding:12px;margin:10px 0}
  .bar{height:8px;border-radius:4px;background:rgba(128,128,128,.25);overflow:hidden;margin-top:8px}
  .fill{height:100%;width:0%;background:#6750a4;transition:width .1s}
  .meta{font-size:13px;opacity:.8}
</style>
</head>
<body>
<h2>Droidmony-NEXT 局域网安装包导入</h2>
<p class="meta">仅支持 .hap / .hsp / .app 文件（单文件上限 4 GB）。上传完成后请在手机端确认权限并安装。</p>
<div class="box" id="drop">
  <p>拖拽 .hap / .hsp / .app 到此处，或点击下方按钮选择文件</p>
  <input id="pick" type="file" accept=".hap,.hsp,.app" multiple style="display:none">
  <button id="btn" type="button">选择安装包文件</button>
</div>
<div id="list"></div>
<script>
const TOKEN = "$tok";
const pick = document.getElementById("pick");
const btn = document.getElementById("btn");
const drop = document.getElementById("drop");
const list = document.getElementById("list");
let busy = false;

btn.onclick = () => pick.click();
drop.ondragover = e => { e.preventDefault(); drop.classList.add("over"); };
drop.ondragleave = () => drop.classList.remove("over");
drop.ondrop = e => { e.preventDefault(); drop.classList.remove("over"); enqueue(e.dataTransfer.files); };
pick.onchange = () => { enqueue(pick.files); pick.value = ""; };

async function enqueue(fileList) {
  if (busy || !fileList || !fileList.length) return;
  busy = true; btn.disabled = true;
  for (const f of Array.from(fileList)) {
    const row = document.createElement("div");
    row.className = "item";
    row.innerHTML = "<div><b></b></div><div class='meta'>等待上传…</div><div class='bar'><div class='fill'></div></div>";
    row.querySelector("b").textContent = f.name + " (" + fmt(f.size) + ")";
    list.prepend(row);
    const meta = row.querySelector(".meta");
    const fill = row.querySelector(".fill");
    if (!/\.(hap|hsp|app)$/i.test(f.name)) {
      meta.textContent = "已跳过：仅支持 .hap / .hsp / .app";
      continue;
    }
    try {
      await uploadOne(f, p => {
        const pct = Math.round(p * 100);
        fill.style.width = pct + "%";
        meta.textContent = "上传中 " + pct + "%";
      });
      fill.style.width = "100%";
      meta.textContent = "上传完成，请在手机端勾选安装";
    } catch (err) {
      meta.textContent = "上传失败：" + err.message;
    }
  }
  busy = false; btn.disabled = false;
}

function uploadOne(file, onProg) {
  return new Promise((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open("POST", "/upload?token=" + encodeURIComponent(TOKEN) + "&name=" + encodeURIComponent(file.name), true);
    xhr.upload.onprogress = e => { if (e.lengthComputable && e.total > 0) onProg(e.loaded / e.total); };
    xhr.onload = () => xhr.status >= 200 && xhr.status < 300 ? resolve() : reject(new Error("HTTP " + xhr.status + " " + xhr.responseText));
    xhr.onerror = () => reject(new Error("网络断开或服务已停止"));
    xhr.send(file);
  });
}

function fmt(n) {
  if (n >= 1048576) return (n / 1048576).toFixed(2) + " MB";
  if (n >= 1024) return (n / 1024).toFixed(1) + " KB";
  return n + " B";
}
</script>
</body>
</html>"""
}
