package droidmony

import kotlin.math.abs

/**
 * One brightness for two systems. HarmonyOS always takes over the one of Android (msh_follow sets it there). Its own slider changes only Droidmony's window, so that Android's setting stays as it is;
 * that lasts until Android's brightness changes again. HarmonyOS reports what its panel should have in many small steps, also while it follows Android: those steps must not be taken for the slider.
 */
class Glow {
    companion object { /** What HarmonyOS asks of the panel with its slider at the end. */ const val FULL = 57284; const val START = 60000L; const val STEP = 3000L; const val QUIET = 700L }
    private var want = -1; private var last = 0; private var base = -1; private var at = 0L; private var limit = -1L

    /** Android's brightness, 0 to 1. The value for HarmonyOS, 1 to 255. */
    fun android(level: Float, now: Long): Int {
        val n = (level * 255 + .5f).toInt().coerceIn(1, 255)
        if (n != want) { if (want >= 0 || limit < 0) limit = maxOf(limit, now + if (want < 0) START else STEP); want = n; base = -1; at = now }
        return n
    }

    /** What HarmonyOS asks of the panel, -1 when it has ended. For the window: 0 to 1, or -1 for as bright as Android has it. */
    fun harmony(value: Int, now: Long): Float {
        if (value < 0) { base = -1; last = 0; at = now; limit = now + START; return -1f }
        if (value == 0) return -1f // the screen is off
        if (base < 0 && last > 0 && now - at >= QUIET && (now >= limit || abs(last - want * FULL / 255) < FULL / 25)) base = last
        last = value; at = now
        return if (base < 0 || value == base) -1f else (value.toFloat() / FULL).coerceIn(.01f, 1f)
    }
}
