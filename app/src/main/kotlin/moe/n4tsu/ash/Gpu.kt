package moe.n4tsu.ash

import android.os.Build
import droidmony.Graphics

/** 根据宿主 SoC 与 GPU 节点计算启动 HarmonyOS 时需注入的图形驱动环境变量。 */
object Gpu {
    @JvmStatic fun environment(): Map<String, String> = try {
        val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else ""
        Graphics.environment(soc, Limits.mali)
    } catch (e: Throwable) {
        android.util.Log.w("msh", "gpu env", e)
        emptyMap()
    }
}
