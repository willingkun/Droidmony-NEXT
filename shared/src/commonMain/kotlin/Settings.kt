package droidmony

/** The settings of one device (or of the app) as lines "key=value", in a file that Droidmony writes and the runtime's process reads. Unknown keys are kept. */
class Settings(text: String = "") {
    private val map = LinkedHashMap<String, String>()

    init {
        for (l in text.lines()) {
            val i = l.indexOf('=')
            if (i > 0 && !l.startsWith("#")) map[l.substring(0, i).trim()] = l.substring(i + 1).trim()
        }
    }

    operator fun get(k: String): String = map[k] ?: DEFAULTS[k] ?: ""
    operator fun set(k: String, v: String) {
        val c = v.filter { it >= ' ' }.trim()
        if (c == (DEFAULTS[k] ?: "")) map.remove(k) else map[k] = c
    }

    fun has(k: String) = map.containsKey(k)
    fun on(k: String) = get(k) == "1"
    fun number(k: String, or: Int) = get(k).toIntOrNull() ?: or
    val keys: Set<String> get() = map.keys.toSet()

    /** The computer's HarmonyOS lies on its side and has a desktop with windows. */
    val pc get() = get(KIND) == "pc"
    /** Tablet firmware (const.product.devicetype=tablet): wider logical DPI, sensor rotation and stylus/handwriting layout. */
    val tablet get() = get(KIND) == "tablet"
    /** 0 = balanced, 1 = performance, 2 = power saver. */
    fun perfCode(): Int = when (get(PERF)) { "performance" -> 1; "saver" -> 2; else -> 0 }
    /** 0 = auto (panel native), or explicit cap in Hz (60 / 90 / 120). */
    fun refreshCap(): Int = get(REFRESH).toIntOrNull()?.takeIf { it in 30..240 } ?: 0
    /** Dual Adreno KGSL GPU clock floor percentages: "<render_service_floor> <app_floor>". */
    fun gpuFloor(): String = when (get(PERF)) { "performance" -> "45 35\n"; "saver" -> "20 10\n"; else -> "35 18\n" }
    /** Target short-edge logical dp width for display_manager_config.xml DPI calculation. */
    fun logicalWidth(): Int = when {
        pc -> number(SIZE, 600).coerceIn(300, 1200)
        tablet -> when (get(SCALE)) { "compact" -> 760; "large" -> 520; else -> 640 }
        else -> when (get(SCALE)) { "compact" -> 411; "large" -> 330; else -> 360 }
    }
    override fun toString() = map.entries.joinToString("") { "${it.key}=${it.value}\n" }

    companion object {
        const val NAME = "name"; const val KIND = "kind"
        /** The folder whose system files this device uses; empty: its own. */
        const val BASE = "base"
        const val AWAKE = "screen.awake"; const val CAMERA = "camera.on"; const val MIC = "mic.on"; const val LOOK = "camera.look"; const val STRENGTH = "camera.strength"
        const val SIZE = "pc.size"; const val FULL = "pc.full"; const val VOLUME = "volume.keys"; const val OVERLAY = "overlay"; const val ZONE = "zone"
        /** How rich HarmonyOS draws glass: 0 all of it, 1 less, 2 the least, "firmware" what this model has of itself. */
        const val GLASS = "glass"
        const val HDR = "hdr"
        /** 性能与功耗策略："balanced"（均衡，默认）、"performance"（高性能）、"saver"（省电降温）。 */
        const val PERF = "perf.mode"
        /** 刷新率上限："auto"（自适应高刷与 LTPO 静态降刷）、"60"、"90"、"120"。 */
        const val REFRESH = "refresh.cap"
        /** 手机/平板显示缩放："auto"（默认，手机 360dp / 平板 640dp）、"compact"（更精细/宽视野）、"large"（更大字体）。 */
        const val SCALE = "display.scale"
        /** 平板横竖屏方向："auto"（随重力感应旋转）、"landscape"（锁定横屏）、"portrait"（锁定竖屏）。 */
        const val ORIENT = "display.orient"
        /** HarmonyOS' own log is written to a file all the time (Journal.kt). */
        const val JOURNAL = "log.all"
        /** Keep the original signature of signed HAP packages when installation fails instead of re-signing. */
        const val KEEP_SIG = "hap.keep_sig"
        const val NET = "net.mode"; const val WIFI = "net.wifi"
        // of the app itself
        const val LAST = "last"; const val AUTOSTART = "start.auto"; const val SETUP = "setup"; const val PIP = "pip"
        /** What opens the menu over HarmonyOS: "swipe" (three fingers), "button" (on the screen), "both". */
        const val MENU = "menu"
        /** Whether GitHub is asked for a new Droidmony at the start; the version the user has put off, and the last one a notification told of. */
        const val CHECK = "update.check"; const val LATER = "update.later"; const val TOLD = "update.told"
        /** 在线下载固件时是否同步保留到共享目录 Download/Droidmony，以及发现外部本地安装包时是否自动归集迁移。 */
        const val KEEP_ZIP = "zip.keep"; const val AUTO_MIGRATE = "zip.migrate"
        /** 是否自动将容器内的下载/文档目录实时双向映射到真实手机文件管理（Download/HarmonyOS/<容器>/）。 */
        const val SHARE_FILES = "files.share"
        /** ArkWeb 网页引擎渲染后端："auto"（Mali 自动启用 Vulkan，规避 EGL Context lost）、"on"（强制 Vulkan）、"off"（保持原生 EGL）。 */
        const val WEB_VULKAN = "web.vulkan"
        /** 是否自动启用开发者模式与无线调试（TCP），以便轻启/HAP STORE 等商店直装；首次连接仍需用户授权。 */
        const val WIRELESS_DEBUG = "hdc.tcp"
        /** Mali 兼容开关：开启后注入 PANVK_KBASE_TILER_IR=0（供 OPPO Find X9、麒麟 8000、Pixel 等机型排查卡顿/超时）。 */
        const val MALI_TILER_COMPAT = "mali.tiler_compat"
        /** 高刷稳帧：开启后禁用静止期 LTPO 0 Hz 归零降刷，规避部分面板闪屏与 ColorOS 锁 60 Hz。 */
        const val LTPO_STEADY = "display.steady"

        val DEFAULTS = mapOf(
            KIND to "phone", AWAKE to "1", CAMERA to "1", MIC to "1", LOOK to "natural", STRENGTH to "100", SIZE to "auto", FULL to "1", VOLUME to "1",
            OVERLAY to "0", PIP to "0", GLASS to "0", HDR to "0", PERF to "balanced", REFRESH to "auto", SCALE to "auto", ORIENT to "auto",
            JOURNAL to "0", KEEP_SIG to "0", NET to "auto", AUTOSTART to "0", MENU to "swipe", CHECK to "1", KEEP_ZIP to "1", AUTO_MIGRATE to "0", SHARE_FILES to "1",
            WEB_VULKAN to "auto", WIRELESS_DEBUG to "1", MALI_TILER_COMPAT to "0", LTPO_STEADY to "0",
        )
    }
}
