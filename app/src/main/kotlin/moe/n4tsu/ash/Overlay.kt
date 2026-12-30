package moe.n4tsu.ash

import android.content.Context
import android.graphics.*
import android.view.MotionEvent
import android.view.View
import droidmony.*
import droidmony.State

/** The numbers over HarmonyOS' picture: a small plate that can be moved with a finger; a tap makes it small or large. Everything beside it goes to HarmonyOS. */
class Overlay(c: Context, private val say: Say) : View(c) {
    private val d = resources.displayMetrics.density; private var s = State(); private var large = true
    private val plate = Paint(1).apply { color = 0xd214171f.toInt() }; private val rim = Paint(1).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d; color = 0x28ffffff }
    private val line = Paint(1).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f * d; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND; color = 0xff317af7.toInt() }
    private val big = Paint(1).apply { color = -1; textSize = 20 * d; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); fontFeatureSettings = "tnum" }
    private val small = Paint(1).apply { color = 0xffc7ccd6.toInt(); textSize = 11 * d; fontFeatureSettings = "tnum" }
    private val full = Paint(1).apply { color = 0xff317af7.toInt() }; private val rest = Paint(1).apply { color = 0x44317af7 }
    private val past = FloatArray(48); private val path = Path()

    /** Once a second, with everything that takes time to measure. */
    fun show(n: State) { s = n; System.arraycopy(past, 1, past, 0, past.size - 1); past[past.size - 1] = rate.fps.toFloat(); requestLayoutIfNeeded(); invalidate() }
    /** The frame rate by itself, ten times a second: one number is read, and nothing is drawn unless it has changed. Only while the plate can be seen. */
    private val rate = Rate(); private var seen = false; private val tick = object : Runnable { override fun run() { if (!seen) return; if (s.stage == Stage.READY && rate.ask(Main.pulse(), System.nanoTime() / 1000)) { past[past.size - 1] = maxOf(past[past.size - 1], rate.fps.toFloat()); invalidate() }; postDelayed(this, 100) } }
    override fun onVisibilityAggregated(on: Boolean) { super.onVisibilityAggregated(on); if (on == seen) return; seen = on; removeCallbacks(tick); if (on) post(tick) }
    private var shape = 0
    private fun rows(): List<String> { val m = s.meter; val l = s.load; if (s.stage.busy) return if (!large) emptyList() else listOfNotNull(say(s.stage.text), l?.program?.ifEmpty { null }, l?.let { say(R.string.programs_and_steps, it.programs, it.steps, it.of) }, say(R.string.seconds_cpu_memory, (android.os.SystemClock.elapsedRealtime() - s.since) / 1000, m.cpu.toInt(), Meter.size(m.memory)))
        if (s.stage != Stage.READY) return listOf(say(s.stage.text)); if (!large) return emptyList()
        return listOf("CPU ${m.cpu.toInt()}%   ${Meter.size(m.memory)}", (if (m.chip > 0) "SoC ${m.chip.toInt()}℃" else say(R.string.battery, "${"%.1f".format(m.heat)}℃")) + "   " + (if (m.fed) (say(R.string.plugged_in)) else if (m.watts > 0) "${"%.1f".format(m.watts)} W" else "– W"), "↓${Meter.size(m.down)}/s  ↑${Meter.size(m.up)}/s") }
    private fun requestLayoutIfNeeded() { val k = rows().size * 4 + (if (large) 1 else 0) + if (s.stage.busy) 2 else 0; if (k != shape) { shape = k; requestLayout() } }
    override fun onMeasure(w: Int, h: Int) { val r = rows().size; setMeasuredDimension(((if (r == 0) 84 else if (s.stage.busy) 208 else 172) * d).toInt(), ((34 + (if (large) 26 else 0) + r * 15 + 6) * d).toInt()) }

    override fun onDraw(c: Canvas) {
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 16 * d, 16 * d, plate); c.drawRoundRect(.5f * d, .5f * d, width - .5f * d, height - .5f * d, 16 * d, 16 * d, rim); val start = s.stage.busy; val f = if (start) "${(s.part * 100).toInt()}" else "${rate.fps}"; var y = 25 * d; c.drawText(f, 12 * d, y, big); c.drawText(if (start) "%" else "FPS", 16 * d + big.measureText(f), y, small)
        if (large && start) { val x = 12 * d; val w = width - 24 * d; val m = y + 16 * d; val h = 3 * d; c.drawRoundRect(x, m - h, x + w, m + h, h, h, rest); c.drawRoundRect(x, m - h, x + maxOf(2 * h, w * s.part), m + h, h, h, full); y += 26 * d }
        else if (large) { val most = maxOf(60f, past.max()); val h = 20 * d; val w = width - 24 * d; path.rewind(); for (i in past.indices) { val px = 12 * d + w * i / (past.size - 1); val py = y + 6 * d + h * (1 - past[i] / most); if (i == 0) path.moveTo(px, py) else path.lineTo(px, py) }; c.drawPath(path, line); y += 26 * d }
        for (t in rows()) { y += 15 * d; c.drawText(android.text.TextUtils.ellipsize(t, android.text.TextPaint(small), width - 24 * d, android.text.TextUtils.TruncateAt.END).toString(), 12 * d, y, small) }
    }

    private var ox = 0f; private var oy = 0f; private var moved = false
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean { val p = parent as View; when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { ox = e.rawX - x; oy = e.rawY - y; moved = false }
        MotionEvent.ACTION_MOVE -> { val nx = (e.rawX - ox).coerceIn(0f, maxOf(0f, (p.width - width).toFloat())); val ny = (e.rawY - oy).coerceIn(0f, maxOf(0f, (p.height - height).toFloat())); if (kotlin.math.hypot(nx - x, ny - y) > 6 * d || moved) { moved = true; x = nx; y = ny } }
        MotionEvent.ACTION_UP -> if (!moved) { large = !large; requestLayout(); invalidate() }
    }; return true }
}
