package moe.n4tsu.ash

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.view.*
import android.widget.FrameLayout
import kotlin.math.hypot

/**
 * The button that opens the menu, for phones where three fingers already mean something else. A finger moves it anywhere on the screen, and where it was left it stays, the next time too; at rest it is a little transparent.
 * A plain view, as Compose would come into HarmonyOS' process with it. Touches beside it go to what lies below.
 */
@SuppressLint("ViewConstructor")
class Knob(c: Context, private val tap: Runnable) : View(c) {
    private val d = resources.displayMetrics.density; private val size = (48 * d).toInt(); private val icon = c.getDrawable(R.drawable.ic_menu)!!.mutate(); private val fill = Paint(1).apply { color = 0xff0a59f7.toInt() }
    private val kept = c.getSharedPreferences("knob", 0); private var ax = kept.getFloat("x", 1f); private var ay = kept.getFloat("y", .7f) // how far across and down, so that it fits a turned screen as well
    private val again = OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) post { place() } }

    init { layoutParams = FrameLayout.LayoutParams(size, size); alpha = REST; elevation = 3 * d; outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setOval(0, 0, v.width, v.height) }
        icon.setTint(Color.WHITE); contentDescription = Store.say(c)(R.string.menu); isClickable = true }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); (parent as View).addOnLayoutChangeListener(again); post { place() } }
    override fun onDetachedFromWindow() { (parent as? View)?.removeOnLayoutChangeListener(again); super.onDetachedFromWindow() }

    /** Where it may be: not under the camera's hole, nor under Android's bars while they are seen. */
    private fun room(): RectF { val p = parent as View; val i = rootWindowInsets?.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()); val m = 8 * d
        val l = m + (i?.left ?: 0); val t = m + (i?.top ?: 0); return RectF(l, t, maxOf(l, p.width - m - (i?.right ?: 0) - size), maxOf(t, p.height - m - (i?.bottom ?: 0) - size)) }
    private fun place() { if (parent == null) return; val r = room(); x = r.left + r.width() * ax; y = r.top + r.height() * ay }

    override fun onDraw(c: Canvas) { c.drawOval(0f, 0f, width.toFloat(), height.toFloat(), fill); val m = (12 * d).toInt(); icon.setBounds(m, m, width - m, height - m); icon.draw(c) }
    override fun performClick(): Boolean { super.performClick(); performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK); tap.run(); return true }

    private var ox = 0f; private var oy = 0f; private var fx = 0f; private var fy = 0f; private var moved = false
    override fun onTouchEvent(e: MotionEvent): Boolean { when (e.actionMasked) {
        MotionEvent.ACTION_DOWN -> { animate().cancel(); alpha = 1f; ox = e.rawX - x; oy = e.rawY - y; fx = e.rawX; fy = e.rawY; moved = false }
        MotionEvent.ACTION_MOVE -> { if (hypot(e.rawX - fx, e.rawY - fy) > ViewConfiguration.get(context).scaledTouchSlop) moved = true; if (moved) { val r = room(); x = (e.rawX - ox).coerceIn(r.left, r.right); y = (e.rawY - oy).coerceIn(r.top, r.bottom) } }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { if (moved) { val r = room(); ax = if (r.width() > 0) (x - r.left) / r.width() else 0f; ay = if (r.height() > 0) (y - r.top) / r.height() else 0f; kept.edit().putFloat("x", ax).putFloat("y", ay).apply() }; animate().alpha(REST).setDuration(200).start(); if (!moved && e.actionMasked == MotionEvent.ACTION_UP) performClick() }
    }; return true }
    private companion object { const val REST = .75f }
}
