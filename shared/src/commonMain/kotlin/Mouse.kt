package droidmony

import kotlin.math.hypot

/** How far HarmonyOS' pointer goes for a step of the mouse: its dots per inch / "standard_ppi" of pointer_motion_acceleration_config.json * a factor for the size of the screen
    (OpenHarmony: mouse_transform_processor.cpp, pointer_motion_acceleration.cpp). Droidmony hands over Android's pointer as steps, so one step has to be one dot. */
object Mouse {
    /** The "standard_ppi" with which that is so. */
    fun standard(width: Int, height: Int, dots: Int): Double {
        val mm = hypot(mm(width, dots), mm(height, dots)); val inches = mm / 25.4
        return hypot(width.toDouble(), height.toDouble()) / inches * factor(inches.toInt())
    }
    /** The size that drivers/display/composer.cc tells HarmonyOS: whole millimetres. */
    private fun mm(n: Int, dots: Int) = (n * 254 / (dots * 10)).toDouble()
    private fun factor(inches: Int) = when { inches <= 0 -> 1.0; inches < 8 -> .7; inches < 18 -> 1.0; inches < 27 -> 1.2; inches < 55 -> 1.6; else -> 2.4 }

    /** The step from one place to another. On reaching an edge it goes far beyond: HarmonyOS stops its pointer there, and both are at the same place again, whatever was between them. */
    fun step(from: Int, to: Int, last: Int) = to - from + if (from == to) 0 else if (to <= 0) -last else if (to >= last) last else 0
}
