package moe.n4tsu.ash

import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.view.*
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.*

/**
 * What is over HarmonyOS' picture while its screen is off: the time, whose device it is, and a slider that wakes it. Material 3 Expressive, in the colours of the phone's wallpaper.
 * Drawn by hand, as Compose would come into HarmonyOS' process with it. It moves only when it appears and under a finger; else it draws once a minute, a little further on every time so that nothing burns in.
 */
class Asleep(c: Context, private val say: Say, private val wake: Runnable) : View(c) {
    private val d = resources.displayMetrics.density
    private val primary = 0xff317af7.toInt(); private val onPrimary = Color.WHITE; private val track = 0xff1c1c1e.toInt(); private val filled = 0xff122645.toInt()
    private val soft = 0xffe5e7eb.toInt(); private val quiet = 0xff8e8e93.toInt()
    private fun ink(colour: Int, sp: Float, weight: Int) = Paint(1).apply { color = colour; textSize = sp * resources.displayMetrics.scaledDensity; textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, weight, false); fontFeatureSettings = "tnum" }
    private val clock = ink(Color.WHITE, 104f, 600); private val day = ink(soft, 20f, 500); private val said = ink(quiet, 14f, 500); private val hint = ink(soft, 16f, 500)
    private val fill = Paint(1); private val mark = Paint(1).apply { style = Paint.Style.STROKE; strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path(); private val bar = RectF(); private var name = ""; private var zone = TimeZone.getDefault()

    private var at = 0f; private var speed = 0f; private var aim = 0f                  // the slider: 0 left, 1 right
    private var grown = 0f; private var growing = 0f; private var press = 0f          // the thumb under the finger
    private var held = false; private var from = 0f; private var done = false; private var last = 0L; private var beat = 0
    private var tracker: VelocityTracker? = null
    private val minute = object : Runnable { override fun run() { beat++; invalidate(); postDelayed(this, 60_000 - System.currentTimeMillis() % 60_000 + 20) } }

    init { visibility = GONE; setBackgroundColor(Color.BLACK); isClickable = true; isFocusable = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES }

    fun show(on: Boolean, name: String, zone: TimeZone) {
        this.name = name; this.zone = zone; if (on == (tag == true)) return; tag = on; animate().cancel()
        if (on) { done = false; at = 0f; aim = 0f; speed = 0f; grown = 0f; growing = 0f; press = 0f; contentDescription = say(R.string.is_asleep_double_tap_to, name); alpha = 0f; visibility = VISIBLE; animate().alpha(1f).setDuration(350).withEndAction(null).start(); removeCallbacks(minute); minute.run(); nudge() }
        else { removeCallbacks(minute); animate().alpha(0f).setDuration(250).withEndAction { visibility = GONE }.start() }
    }
    /** A short push that shows where it goes. */
    private fun nudge() { speed = 2.2f; go() }
    private fun go() { last = 0L; postInvalidateOnAnimation() }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { val wide = min(w - 48 * d, 380 * d); val high = 80 * d; val cx = if (w > h) w * .74f else w / 2f; val y = if (w > h) h / 2f else h - 132 * d; val half = if (w > h) min(wide, w * .42f) / 2 else wide / 2; bar.set(cx - half, y - high / 2, cx + half, y + high / 2) }
    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(minute) }

    /** One step of the springs; true while something still moves. */
    private fun step(): Boolean {
        val now = System.nanoTime(); val t = if (last == 0L) 1 / 120f else min(.032f, (now - last) / 1e9f); last = now; var on = false
        if (!held) { val n = 4; repeat(n) { speed += ((aim - at) * 380f - speed * 24f) * t / n; at += speed * t / n }; if (abs(aim - at) > .001f || abs(speed) > .01f) on = true else { at = aim; speed = 0f } }
        val p = if (held) 1f else 0f; repeat(4) { growing += ((p - press) * 700f - growing * 32f) * t / 4; press += growing * t / 4 }; if (abs(p - press) > .002f || abs(growing) > .02f) on = true else { press = p; growing = 0f }
        if (done && grown < 1f) { grown = min(1f, grown + t / .28f); on = true }
        return on
    }

    /** The thumb: a circle at rest that becomes a turning flower with nine petals on its way (Material's "cookie"). */
    private fun flower(x: Float, y: Float, r: Float, wave: Float, turn: Float) { path.rewind(); val n = 108; for (i in 0 until n) { val a = 2 * PI.toFloat() * i / n; val q = r * (1 - wave + wave * cos(9 * a)); val px = x + q * cos(a + turn); val py = y + q * sin(a + turn); if (i == 0) path.moveTo(px, py) else path.lineTo(px, py) }; path.close() }

    override fun onDraw(c: Canvas) {
        if (step()) postInvalidateOnAnimation(); val w = width.toFloat(); val h = height.toFloat(); val lies = w > h; val now = Date(); val drift = (beat % 9 - 4) * 1.5f * d; val x = (if (lies) w * .28f else w / 2) + drift
        val time = SimpleDateFormat(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h:mm", Locale.getDefault()).also { it.timeZone = zone }.format(now); val date = SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMMdEEEE"), Locale.getDefault()).also { it.timeZone = zone }.format(now)
        val room = if (lies) w * .44f else w - 48 * d; clock.textSize = 104 * resources.displayMetrics.scaledDensity; clock.measureText(time).let { if (it > room) clock.textSize *= room / it }
        val y = (if (lies) h / 2 + clock.textSize * .2f else h * .30f) + drift; c.drawText(time, x, y, clock); c.drawText(date, x, y + 40 * d, day); c.drawText(say(R.string.is_asleep, name), x, y + 68 * d, said)

        val r = bar.height() / 2; val p = at.coerceIn(0f, 1f); val tx = bar.left + r + (bar.width() - 2 * r) * at.coerceIn(-.04f, 1.03f)
        fill.color = track; c.drawRoundRect(bar, r, r, fill)
        if (p > .001f) { fill.color = filled; fill.alpha = (255 * min(1f, p * 3)).toInt(); c.drawRoundRect(bar.left, bar.top, tx + r, bar.bottom, r, r, fill) }
        hint.alpha = (255 * (1 - p * 1.8f).coerceIn(0f, 1f)).toInt(); c.drawText(say(R.string.slide_to_wake), bar.centerX() + r * .7f, bar.centerY() - (hint.ascent() + hint.descent()) / 2, hint)
        val size = r - 8 * d + 5 * d * press; fill.color = primary; flower(tx, bar.centerY(), size, .065f * max(p.pow(.5f), press).coerceIn(0f, 1f), p * PI.toFloat()); c.drawPath(path, fill)
        mark.color = onPrimary; val a = 7 * d; val s = a * .5f; path.rewind(); path.moveTo(tx - s, bar.centerY() - a); path.lineTo(tx + s, bar.centerY()); path.lineTo(tx - s, bar.centerY() + a); c.drawPath(path, mark)
        if (grown > 0f) { fill.color = primary; fill.alpha = (255 * (1 - grown)).toInt(); c.drawCircle(tx, bar.centerY(), size + grown * w * .5f, fill) }
    }

    private fun finish() { if (done) return; done = true; held = false; aim = 1f; go(); performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS); wake.run(); postDelayed({ if (tag == true && visibility == VISIBLE && done) { done = false; grown = 0f; aim = 0f; go() } }, 4000) } // it did not wake: once more
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean { if (done) return true; val run = bar.width() - bar.height(); when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> if (e.x in bar.left - 16 * d..bar.right + 16 * d && e.y in bar.top - 24 * d..bar.bottom + 24 * d) { val tx = bar.left + bar.height() / 2 + run * at; if (abs(e.x - tx) < bar.height()) { held = true; from = e.x - run * at; tracker = VelocityTracker.obtain().also { it.addMovement(e) }; performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK); go() } else nudge() } else nudge()
        MotionEvent.ACTION_MOVE -> if (held) { tracker?.addMovement(e); at = ((e.x - from) / run).coerceIn(0f, 1f); invalidate(); if (at >= .995f) finish() }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (held) { held = false; tracker?.apply { addMovement(e); computeCurrentVelocity(1000); speed = xVelocity / run; recycle() }; tracker = null; if (e.actionMasked == MotionEvent.ACTION_UP && (at > .75f || at > .3f && speed > 2.5f)) finish() else { aim = 0f; go() } }
    }; return true }
    override fun performClick(): Boolean { super.performClick(); finish(); return true }
    override fun onKeyUp(k: Int, e: KeyEvent): Boolean = if (k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_SPACE) performClick() else super.onKeyUp(k, e)
    override fun performAccessibilityAction(a: Int, b: Bundle?): Boolean = if (a == AccessibilityNodeInfo.ACTION_CLICK) performClick() else super.performAccessibilityAction(a, b)
}
