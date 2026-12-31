package droidmony

/** HarmonyOS 启动时的绘制后端参数和 Mesa 驱动环境变量。 */
object Graphics {
    private const val DISABLE_DDGR = "persist.rosen.disableddgr.enabled"
    private const val GPU_API = "persist.sys.graphic.GpuApitype"

    /**
     * MateBook 的 hw_defaults.para 先设定 GpuApitype=2，msh.para 不能覆盖它。
     * 在更晚加载的 system/etc/param/graphic.para 之前使用固件的 DDGR 回退开关。
     * 仅改本次启动文件，用户设定和其他机型保持原样。
     */
    fun bootParameters(pc: Boolean, maliJm: Boolean, hardware: String, soc: String, custom: String): String {
        if (!pc || !maliJm) return custom
        // 此机的 SOC_MODEL 可能只有 "kirin"，HARDWARE 才提供完整型号。
        if (listOf(hardware, soc).none { it.trim().replace(" ", "").equals("kirin9000e", true) }) return custom
        if (Params.parse(custom).any { (k, _) -> k == DISABLE_DDGR || k == GPU_API }) return custom
        return "$DISABLE_DDGR=1\n$custom"
    }

    /**
     * 按 SoC 与驱动节点返回环境变量：
     * - Google Tensor G3 / G4（Mali-G715 kbase）：每条子队列独占队列组，规避多子队列超时（上游 #46 / Issue #3 缓解）。
     * - 天玑 9500 / 9600 / 9600M（MT6993，Mali-G1-Ultra v14）：PanVK 已对 arch v14 默认关闭 TILER_IR，无需额外注入；天玑 9600 Pro（MT6995，v15 Magni）待上游支持。
     * - 麒麟 8000 等 Mali CSF 设备如需实验性参数，可通过 extraEnv 透传。
     * - Adreno 740 等 Turnip 设备按 Android 驱动提示开关 UBWC flag hint。
     */
    fun environment(
        soc: String,
        mali: Boolean,
        extraEnv: Map<String, String> = emptyMap(),
        maliTilerCompat: Boolean = false,
        adrenoHint: () -> Int = { -1 },
    ): Map<String, String> {
        val env = LinkedHashMap<String, String>()
        val norm = soc.trim()
        when {
            mali && (maliTilerCompat || norm == "Tensor G4" || norm == "Tensor G3") -> env["PANVK_KBASE_TILER_IR"] = "0"
            !mali && adrenoHint() == 1 -> env["FD_DEV_FEATURES"] = "enable_tp_ubwc_flag_hint=1"
        }
        for ((k, v) in extraEnv) if (k.isNotBlank() && v.isNotBlank()) env[k.trim()] = v.trim()
        return env
    }
}
