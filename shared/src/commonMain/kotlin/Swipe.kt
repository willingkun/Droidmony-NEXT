package droidmony

/**
 * Three fingers that call Droidmony's menu over HarmonyOS: on an upright screen from the upper part downwards, on one that lies on its side from the left part to the right.
 * Fingers that come down there are kept for a moment: HarmonyOS cannot be told that a touch did not count, so it is better that it never hears of it. Anywhere else three fingers are HarmonyOS' own (it takes screenshots that way).
 */
class Swipe(private val density: Float) {
    /**
     * What becomes of the fingers. PASS: HarmonyOS gets them as always. WAIT: kept, more fingers may follow. GIVE: they are no gesture, HarmonyOS gets what was kept and goes on from there.
     * TAKE: three; HarmonyOS loses those it has, if it has any (`given`). HOLD: still nothing for it. OPEN: the menu. BACK: it gets the three after all, from where they came down.
     */
    enum class Turn { PASS, WAIT, GIVE, TAKE, HOLD, OPEN, BACK }
    private var x = FloatArray(0); private var y = FloatArray(0); private var waiting = false; private var watching = false; private var held = false; private var way = 0f; private var count = 0
    /** The fingers belong to the menu until the last one is lifted. */
    var taken = false; private set
    /** HarmonyOS knows of the fingers. */
    var given = true; private set

    /** After each change of the fingers; `lifted`: this was the last one, `fresh`: a finger came or went. OPEN comes once. */
    fun see(px: FloatArray, py: FloatArray, width: Int, height: Int, fresh: Boolean, lifted: Boolean): Turn {
        val first = fresh && !lifted && px.size == 1; val came = first || px.size > count; count = if (lifted) 0 else if (fresh && !came) px.size - 1 else px.size
        if (first) { taken = false; held = false; waiting = false }
        if (taken) { if (lifted) { taken = false; watching = false }; return Turn.HOLD }
        val wide = width > height; val there = if (wide) px.all { it < width * .4f } else py.all { it < height * .4f }
        if (fresh || lifted) {
            if (held) { held = false; watching = false; given = true; return Turn.BACK }
            if (first) { watching = false; waiting = there; given = !there; x = px.copyOf(); y = py.copyOf(); return if (there) Turn.WAIT else Turn.PASS }
            if (waiting && (!came || lifted || !there)) return give()
            x = px.copyOf(); y = py.copyOf(); if (waiting && px.size == 2) return Turn.WAIT
            waiting = false; watching = came && !lifted && px.size == 3 && there; way = 0f; held = watching
            return if (held) Turn.TAKE else Turn.PASS
        }
        if (waiting) { val far = (if (px.size == 1) 8 else 24) * density; return if (px.indices.any { i -> val a = px[i] - x[i]; val b = py[i] - y[i]; a * a + b * b > far * far }) give() else Turn.WAIT }
        if (!watching || px.size != 3) return Turn.PASS
        var most = 0f; var least = Float.MAX_VALUE; var aside = 0f; var back = 0f
        for (i in 0..2) { val along = if (wide) px[i] - x[i] else py[i] - y[i]; val across = if (wide) py[i] - y[i] else px[i] - x[i]; most = maxOf(most, along); least = minOf(least, along); back = maxOf(back, -along); aside = maxOf(aside, if (across < 0) -across else across) }
        way = most
        if (least >= 28 * density && most >= 40 * density && aside <= most * .7f) { taken = true; watching = false; held = false; return Turn.OPEN }
        if (!held) return Turn.PASS
        if (back > 16 * density || aside > 24 * density && aside > most * .7f || most > 120 * density) { held = false; watching = false; given = true; return Turn.BACK } // the other way, sideways, or one finger alone
        return Turn.HOLD
    }
    private fun give(): Turn { waiting = false; given = true; return Turn.GIVE }
    /** `PATIENCE` milliseconds after the last WAIT for a finger that came. True: no further one came, and what was kept is to be given. */
    fun late() = waiting && give() == Turn.GIVE
    /** A while after TAKE: three fingers that only lie there are HarmonyOS' own. True: they are to be given back; a swipe may still follow. */
    fun still(): Boolean { if (!held || way > 6 * density) return false; held = false; given = true; return true }
    companion object { /** Three fingers of one hand land within ~45 ms; keeping the wait short avoids tap delay on the Browser bar and Notes toolbar. */ const val PATIENCE = 55L }
}
