package moe.n4tsu.ash

import android.os.Build
import droidmony.Graphics

/** 根据宿主 SoC 与驱动节点计算启动 HarmonyOS 时需注入给 Mesa/PanVK/Turnip 的环境变量。 */
object Gpu {
    @JvmStatic private external fun hint(): Int

    @JvmStatic fun environment(): Map<String, String> = environment(null)

    @JvmStatic fun environment(conf: droidmony.Settings?): Map<String, String> = try {
        val soc = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL else ""
        val tilerCompat = conf?.on(droidmony.Settings.MALI_TILER_COMPAT) == true
        Graphics.environment(soc, Limits.mali, maliTilerCompat = tilerCompat) {
            System.loadLibrary("gpu")
            val h = hint()
            if (h >= 0) android.util.Log.i("msh", "Adreno 740: Android's driver ${if (h == 1) "sets" else "does not set"} the hint for compressed pictures")
            h
        }
    } catch (e: Throwable) {
        android.util.Log.w("msh", "gpu", e)
        emptyMap()
    }
}
