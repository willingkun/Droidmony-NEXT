package droidmony

/** HarmonyOS 启动前需注入给 Mesa/PanVK/Turnip 的环境变量配置。 */
object Graphics {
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
