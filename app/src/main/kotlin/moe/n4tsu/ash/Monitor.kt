package moe.n4tsu.ash

import android.content.Context
import android.os.BatteryManager
import android.os.SystemClock
import droidmony.*
import droidmony.State
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Runs beside HarmonyOS in its process: follows the start, measures, tells the pages through run/state and the overlay.
 * Measuring 130 processes costs something itself, so it is done only while the overlay is on or a page has asked in the last seconds (run/watch).
 */
class Monitor(private val c: Context, private val id: String, private val frames: () -> Long, private val recovery: () -> Boolean, private val show: (droidmony.State) -> Unit) : Thread("monitor") {
    private val run = File(Store.folder(c, id), "run"); private val root = Store.root(c, id)
    @Volatile var overlay = false
    /** Set by the runtime's side: files are being prepared, HarmonyOS runs, it is switching off. */
    @Volatile var phase = Stage.PREPARE
        set(v) { if (v == Stage.PREPARE || v == Stage.RECOVERY) { since = SystemClock.elapsedRealtime(); took.clear(); done = false; asked = 0; fresh() }; field = v }
    private var since = SystemClock.elapsedRealtime(); private val took = java.util.concurrent.ConcurrentHashMap<Stage, Long>()
    @Volatile private var done = false; private var asked = 0L; @Volatile private var over = false

    private val known = HashMap<String, String>()
    private val trackedPids = ArrayList<Int>()
    private var scanAt = 0L; private var sysAt = 0L; private var cachedAvail = 0L; private var cachedHeat = 0f; private var cachedWatts = -1f
    private var hintAt = 0L; private var thermAt = 0L; private var thermLvl = 0; private var rsPid = -1; private var compPid = -1
    private val ioBuf = ByteArray(512)
    private fun readHead(path: String): String = try {
        java.io.FileInputStream(path).use { input ->
            val n = input.read(ioBuf)
            if (n <= 0) "" else String(ioBuf, 0, n, Charsets.ISO_8859_1)
        }
    } catch (_: IOException) { "" }
    private var ticks = emptyMap<Int, Long>(); private var ticksAt = 0L; private var memory = 0L; private var memoryAt = 0L; private var last = Meter.Sample(); private var drawn = 0L; private var drawnAt = 0L; private var rx = 0L; private var tx = 0L; private var netAt = 0L; private var said = ""; private var slept = false

    private val power = Meter.Power(); private var chip = 0f; private var chipAt = 0L
    /** The processor's heat sensors, ten at most: each look at one asks the hardware. */
    private val sensors by lazy { (File("/sys/class/thermal").listFiles() ?: emptyArray()).map { Meter.sensor(Store.read(File(it, "type")).trim()) to File(it, "temp") }.filter { it.first > 0 && Store.read(it.second).isNotEmpty() }.groupBy { it.first }.flatMap { (_, l) -> l.sortedBy { it.second.path }.let { x -> x.filterIndexed { i, _ -> i % ((x.size + 4) / 5) == 0 } } } }

    // ---- the start, out of the logs it writes ----
    private val kmsg = File(run, "kmsg"); private val mesa = File(root, "data/log/mesa.log"); private var start = Startup(); private var read = 0L; private var mesaFrom = 0L; private var mesaTail = ""; private val mesaErrs = ArrayList<String>(); private var looked = 0L; private val began = System.currentTimeMillis()
    @Synchronized private fun fresh() { start = Startup(); read = 0; mesaFrom = mesa.length(); mesaTail = ""; mesaErrs.clear() } // the driver's log goes on over the starts, the kernel's begins anew
    private fun more(f: File, from: Long): String = try { RandomAccessFile(f, "r").use { r -> val n = r.length(); if (n <= from) "" else { r.seek(from); ByteArray(minOf(n - from, 1L shl 20).toInt()).also { r.readFully(it) }.toString(Charsets.ISO_8859_1) } } } catch (e: IOException) { "" }
    /** 增量读取 mesa.log 并推进 mesaFrom 游标，拼接跨块残行并记录最近致命错误行，避免反复重读旧日志或漏掉 1 MB 之后的新行。 */
    @Synchronized private fun pumpMesa(flush: Boolean = false): String {
        val out = StringBuilder()
        while (true) {
            val chunk = more(mesa, mesaFrom); if (chunk.isEmpty()) break
            mesaFrom += chunk.length
            val text = mesaTail + chunk
            val cut = text.lastIndexOf('\n')
            val complete = if (cut >= 0) { mesaTail = text.substring(cut + 1); text.substring(0, cut + 1) } else { mesaTail = text.takeLast(4096); "" }
            if (complete.isNotEmpty()) {
                out.append(complete)
                for (line in complete.lines()) if ("error:" in line && line !in mesaErrs) { mesaErrs += line; if (mesaErrs.size > 16) mesaErrs.removeAt(0) }
            }
            if (chunk.length < (1 shl 20)) break
        }
        if (flush && mesaTail.isNotEmpty()) {
            val tail = mesaTail; mesaTail = ""; out.append(tail)
            if ("error:" in tail && tail !in mesaErrs) { mesaErrs += tail; if (mesaErrs.size > 16) mesaErrs.removeAt(0) }
        }
        return out.toString()
    }
    /** Why this start cannot succeed, as soon as the system says so; null as long as it can. */
    @Synchronized fun fault(): Fault? { val now = SystemClock.elapsedRealtime(); if (phase != Stage.INIT || start.up || start.fault != null || now - looked < 400) return start.fault; looked = now
        val t = more(kmsg, read); read += t.length; start.feed(t); val m = pumpMesa(); if (m.isNotEmpty()) start.driver(m); if (!Limits.gpu) start.without("/dev/kgsl-3d0, /dev/mali0: no such device (${Limits.chip.ifEmpty { "${android.os.Build.SOC_MANUFACTURER} ${android.os.Build.SOC_MODEL}" }})"); return start.fault }
    /** The same after init has ended by itself; `code`: 42 and 43 are HarmonyOS' own wish to restart and to switch off. */
    @Synchronized fun over(code: Int): Fault? { while (true) { val t = more(kmsg, read); if (t.isEmpty()) break; read += t.length; start.feed(t) }; val m = pumpMesa(true); if (m.isNotEmpty()) start.driver(m); start.over(code, code == 42 || code == 43, listOf("init.log", "rt.log").flatMap { n -> Store.read(File(run, n)).lines().filter { it.isNotBlank() }.takeLast(4) }); return start.fault }
    @Synchronized private fun load() = start.load
    /** What was written about the end of this program since the start: the GPU driver's errors if it draws, the reason and the innermost calls. */
    @Synchronized fun report(program: String): List<String> { if (program in listOf("render_service", "composer_host", "allocator_host")) pumpMesa(true); return (if (program in listOf("render_service", "composer_host", "allocator_host")) mesaErrs.takeLast(3) else emptyList()) + crash(program) }
    private fun crash(program: String): List<String> = Journal.crashes(File(run.parent!!)).firstOrNull { program in it.name && it.lastModified() >= began }?.let { f -> try { f.useLines { l -> l.take(200).filter { it.startsWith("Reason:") || Regex("#0[0-5] .*").matches(it) }.map { it.replace(Regex(" /\\S*/"), " ").replace(Regex("\\([0-9a-f]{32}\\)"), "").take(160) }.take(7).toList() } } catch (e: IOException) { null } } ?: emptyList()

    init { isDaemon = true; priority = MIN_PRIORITY }
    fun end() { over = true; interrupt(); try { join(300) } catch (e: InterruptedException) { }; File(run, "state").delete() }

    override fun run() {
        while (!over) try { val nap = round(); sleep(nap) } catch (e: InterruptedException) { } catch (e: Exception) { android.util.Log.w("msh", "monitor", e); try { sleep(2000) } catch (x: InterruptedException) { } }
    }

    private fun round(): Long {
        val now = SystemClock.elapsedRealtime(); val seen = overlay || now0() - File(run, "watch").lastModified() < 5000
        val pids = ArrayList<Int>(); var stage = phase; val starting = stage == Stage.INIT && !done; val names = ArrayList<String>()
        if (seen || starting) {
            // 就绪后每 4 秒才全量扫描一次 /proc 目录发现新进程，其余轮次直接复用 trackedPids 降低目录遍历与 GC 开销
            if (starting || now - scanAt >= 4000 || trackedPids.isEmpty()) {
                scanAt = now
                val there = (File("/proc").list() ?: emptyArray()).filter { it.isNotEmpty() && it[0].isDigit() }
                if (starting) known.clear() else known.keys.retainAll(there.toHashSet())
                trackedPids.clear()
                for (p in there) {
                    val w = known.getOrPut(p) {
                        readHead("/proc/$p/cmdline").let {
                            if (it.startsWith("msh\u0000")) it.split('\u0000').getOrNull(2)?.substringAfterLast('/') ?: "" else NONE
                        }
                    }
                    if (w == NONE) continue
                    val pid = p.toInt()
                    trackedPids += pid
                    if (starting && w.isNotEmpty()) names += w
                }
            }
            pids.addAll(trackedPids)
        }
        if (stage == Stage.INIT) { // phase INIT stands for "HarmonyOS has been started": how far it is, its programs tell
            stage = if (recovery()) Stage.RECOVERY else Stage.of(names, frames() > 0, done)
            if (!done && frames() > 0 && now - asked > 2500) { asked = now; Thread { if (Store.shell(c, id, "param get bootevent.boot.completed", 5).text.trim() == "true") done = true }.start() }
        }
        Main.unseen(stage.busy); took.putIfAbsent(stage, now - since); if (stage.busy) fault(); val load = if (stage.busy) load() else null; if (!over) Running.tell(c, stage, load)
        val sleeps = Main.asleep() != 0
        if ((stage == Stage.READY || stage == Stage.PICTURE) && !sleeps) {
            // 就绪或首帧阶段每 3 秒动态跟随前台活跃进程，避免第三方软件切换后 ADPF 长期滞后或仅绑 1 线程
            val gap = if (rsPid > 0 && compPid > 0) 3000L else 1000L
            if (hintAt == 0L || now - hintAt >= gap) { hintAt = now; updateAdpfThreads() }
            if (now - thermAt >= 5000) { thermAt = now; updateThermal(seen) }
        }
        if (seen) measure(now, pids)
        if (sleeps && !slept) Main.now?.keep(true); slept = sleeps
        val s = droidmony.State(stage, since, took.toMap(), last, sleeps, load); val t = s.toString()
        if (!over && t != said) { said = t; try { Store.write(File(run, "state"), t) } catch (e: IOException) { } }
        if (overlay) show(s)
        return if (!seen && stage == Stage.READY) (if (sleeps) 4000L else 2000L) else 1000L
    }
    private fun now0() = System.currentTimeMillis()
    /** 周期监测电池与 SoC 温度并带滞回区间通知 native/screen.cc 温和降频/降刷，抑制长时间使用过热。 */
    private fun updateThermal(alreadyRead: Boolean) {
        try {
            if (!alreadyRead) {
                val b = c.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
                cachedHeat = (b?.getIntExtra("temperature", 0) ?: 0) / 10f
                chip = Meter.chip(sensors.map { (k, file) -> k to (readHead(file.path).trim().toLongOrNull() ?: 0) })
            }
            val next = when (thermLvl) {
                0 -> if (cachedHeat >= 44.5f || chip >= 70f) 2 else if (cachedHeat >= 41.5f || chip >= 62f) 1 else 0
                1 -> if (cachedHeat >= 44.5f || chip >= 70f) 2 else if (cachedHeat < 39.5f && (chip <= 0f || chip < 58f)) 0 else 1
                else -> if (cachedHeat < 42.0f && (chip <= 0f || chip < 64f)) 1 else 2
            }
            if (next != thermLvl) {
                thermLvl = next
                Main.now?.applyThermal(next)
            }
        } catch (_: Exception) {
        }
    }
    private var prevAppTicks = HashMap<Int, Long>()
    private fun isBgService(cmd: String): Boolean =
        cmd.contains(":form") || cmd.contains(":staticSubscriber") || cmd.contains("settingsdata") ||
            cmd.contains(".location") || cmd.contains(".calendar") || cmd.contains(".contacts") ||
            cmd.contains(".mms") || cmd.contains("intelligentUI") || cmd.contains("clouddrive") ||
            cmd.contains("pafservice") || cmd.contains("telephony") || cmd.contains("hianalytics") ||
            cmd.contains("push") || cmd.contains("autoReg") || cmd.contains("authcredmgr")
    /** 发现同 UID 容器内核心渲染线程与按 CPU 活跃度排序的第三方应用 UI/GPU 线程（ArkUI/ArkWeb/GPUProcess 等），提交给 Android ADPF 提频会话。 */
    private fun updateAdpfThreads() {
        try {
            val all = File("/proc").list() ?: emptyArray()
            val candidates = ArrayList<Pair<Int, Long>>(16)
            val newTicks = HashMap<Int, Long>(16)
            if (rsPid <= 0 || !readHead("/proc/$rsPid/cmdline").contains("render_service")) {
                rsPid = -1; compPid = -1
            }
            for (p in all) {
                if (p.isEmpty() || !p[0].isDigit()) continue
                val cmd = readHead("/proc/$p/cmdline")
                if (!cmd.startsWith("msh\u0000")) continue
                val pid = p.toInt()
                when {
                    cmd.contains("/render_service") -> rsPid = pid
                    cmd.contains("composer_host") -> compPid = pid
                    cmd.contains("nweb") || cmd.contains("web_render") || cmd.contains("sceneboard") ||
                        (cmd.contains("com.") && !isBgService(cmd)) -> {
                        val st = readHead("/proc/$p/stat")
                        val cur = if (st.isNotEmpty()) Meter.ticks(st) else 0L
                        val delta = if (prevAppTicks.containsKey(pid)) (cur - (prevAppTicks[pid] ?: 0L)).coerceAtLeast(0L) else 0L
                        // 按真实 CPU 增量优先排序，避免未活跃的后台第三方应用固定高加权挤掉正在使用的华为系统应用
                        val isThirdParty = !cmd.contains("com.huawei.") && !cmd.contains("com.ohos.")
                        val isKeySystem = cmd.contains("com.huawei.") && (
                            cmd.contains("browser") || cmd.contains("appmarket") || cmd.contains("settings") ||
                                cmd.contains("camera") || cmd.contains("photos") || cmd.contains("gallery")
                            )
                        val bonus = when {
                            cmd.contains("web_render") || cmd.contains("nweb") -> if (delta > 0L) 4L else 1L
                            cmd.contains("sceneboard") -> 2L
                            isKeySystem -> if (delta > 0L) 3L else 1L
                            isThirdParty -> if (delta > 0L) 4L else 0L
                            else -> 0L
                        }
                        newTicks[pid] = cur
                        candidates += pid to (delta + bonus)
                    }
                }
            }
            prevAppTicks = newTicks
            candidates.sortByDescending { it.second }
            val appPids = candidates.take(6).map { it.first }
            val tids = ArrayList<Int>(15)
            if (rsPid > 0) {
                tids += rsPid
                for (t in File("/proc/$rsPid/task").list() ?: emptyArray()) {
                    val tid = t.toIntOrNull() ?: continue
                    if (tid == rsPid) continue
                    val nm = readHead("/proc/$rsPid/task/$t/comm").trim()
                    if (nm.startsWith("RSUniRender") || nm.startsWith("CompThread") || nm.startsWith("RSHardware") || nm.startsWith("VSyncGen")) {
                        tids += tid
                        if (tids.size >= 7) break
                    }
                }
            }
            if (compPid > 0 && tids.size < 8) tids += compPid
            // 优先纳入活跃第三方应用与 ArkWeb 的主/UI/渲染/GPU 线程（上限 15，对齐 screen.cc tids[16]）
            for (apid in appPids) {
                if (tids.size >= 15) break
                // 主线程（tid==apid）常以包名截断作为 comm，必须直接加入以加速 ArkUI/JS 帧响应
                if (apid !in tids) tids += apid
                if (tids.size >= 15) break
                for (t in File("/proc/$apid/task").list() ?: emptyArray()) {
                    val tid = t.toIntOrNull() ?: continue
                    if (tid == apid) continue
                    val nm = readHead("/proc/$apid/task/$t/comm").trim()
                    if (nm.startsWith("RSClient") || nm.startsWith("RenderThread") || nm.startsWith("CrRendererMain") ||
                        nm.startsWith("VizCompositor") || nm.startsWith("CrGpuMain") || nm.startsWith("Chrome_InProc") ||
                        nm.startsWith("mali-cmar") || nm.startsWith("ArkWeb") || nm.startsWith("Raster")) {
                        if (tid !in tids) tids += tid
                        if (tids.size >= 15) break
                    }
                }
            }
            if (tids.isNotEmpty()) Main.hintThreads(tids.toIntArray())
        } catch (_: Exception) {
        }
    }
    private companion object { const val NONE = "-" }

    private fun measure(now: Long, pids: List<Int>) {
        val f = frames(); val fps = if (drawnAt == 0L || f < drawn || now - drawnAt > 5000) 0f else (f - drawn) * 1000f / (now - drawnAt).coerceAtLeast(1); drawn = f; drawnAt = now
        val was = ticks; val wasAt = ticksAt
        val curTicks = HashMap<Int, Long>(pids.size + 1)
        for (it in pids) { val t = readHead("/proc/$it/stat"); if (t.isNotEmpty()) curTicks[it] = Meter.ticks(t) }
        curTicks[android.os.Process.myPid()] = Meter.ticks(readHead("/proc/self/stat"))
        ticks = curTicks; ticksAt = now
        val cpu = if (wasAt == 0L || now - wasAt > 5000) 0f else Meter.load(was, ticks, now - wasAt, Runtime.getRuntime().availableProcessors())
        if (now - memoryAt > 5000) { memoryAt = now; memory = pids.sumOf { Meter.own(Store.read(File("/proc/$it/status"))) } }
        if (now - sysAt >= 2000) {
            sysAt = now
            val m = android.app.ActivityManager.MemoryInfo(); c.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(m); cachedAvail = m.availMem
            val b = c.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val ua = c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            val mv = b?.getIntExtra("voltage", 0) ?: 0
            cachedWatts = power.watts(ua, mv, (b?.getIntExtra("plugged", 0) ?: 0) != 0)
            cachedHeat = (b?.getIntExtra("temperature", 0) ?: 0) / 10f
            chip = Meter.chip(sensors.map { (k, file) -> k to (readHead(file.path).trim().toLongOrNull() ?: 0) })
        }
        val me = android.os.Process.myUid(); val r = android.net.TrafficStats.getUidRxBytes(me); val t = android.net.TrafficStats.getUidTxBytes(me); val dt = (now - netAt).coerceAtLeast(1); val first = netAt == 0L || dt > 5000
        last = Meter.Sample(fps, cpu, memory, cachedAvail, pids.size, cachedHeat, cachedWatts, if (first) 0 else (r - rx) * 1000 / dt, if (first) 0 else (t - tx) * 1000 / dt, chip); rx = r; tx = t; netAt = now
    }
}
