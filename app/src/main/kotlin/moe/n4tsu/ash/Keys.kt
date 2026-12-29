package moe.n4tsu.ash

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.view.*
import droidmony.Board
import droidmony.Key
import droidmony.Pane
import kotlin.math.*

/**
 * The keyboard over HarmonyOS' picture, called from the three-finger menu (droidmony.Board says what the keys do). Material 3 Expressive in the colours of the phone's wallpaper; drawn by hand like the sleep
 * screen, as Compose would come into HarmonyOS' process with it. Its bar moves it, its frame and corners make it larger and smaller (droidmony.Pane); both stay as they were left, for the upright screen and
 * for the one on its side. Beside it all touches go to HarmonyOS as always.
 */
@SuppressLint("ViewConstructor")
class Keys(c: Context, say: Say, private val tell: Tell) : View(c) {
    fun interface Tell { fun key(code: Int, down: Boolean) }
    private val d = resources.displayMetrics.density; private val board = Board { k, on -> tell.key(k, on) }
    private val primary = 0xff317af7.toInt(); private val onPrimary = Color.WHITE
    private val ground = 0xff14161a.toInt(); private val plain = 0xff262930.toInt(); private val other = 0xff1d2430.toInt(); private val ink = 0xfff2f2f7.toInt(); private val quiet = 0xff9a9aa0.toInt()
    private val fill = Paint(1); private val text = Paint(1).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.DEFAULT, 500, false) }
    private val mark = Paint(1).apply { style = Paint.Style.STROKE; strokeWidth = 2.5f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path(); private val area = RectF(); private val box = RectF()
    private val rim = 10 * d; private val edge = 8 * d; private var bar = 30 * d; private var gap = 2.5f * d   // rim: around the keyboard, unseen, so that fingers find its frame
    private val kept = c.getSharedPreferences("keyboard", 0); private var pane = Pane(); private var room = 0 to 0; private val frame = RectF()
    private var rows: List<List<Key>> = Board.wide(false); private var wide = true
    private val under = HashMap<Int, Key>(); private val glow = HashMap<Int, Float>(); private var last = 0L   // fingers on keys; keys that still shine
    private var mover = -1; private var sizer = -1; private var side = 0; private var fromX = 0f; private var fromY = 0f; private var before = Pane(); private var hiding = -1

    /** On the screen, or on its way there. */
    var shown = false; private set

    init { visibility = GONE; contentDescription = say(R.string.on_screen_keyboard); elevation = 6 * d; outlineProvider = object : ViewOutlineProvider() { override fun getOutline(v: View, o: Outline) = o.setRoundRect(rim.toInt(), rim.toInt(), v.width - rim.toInt(), v.height - rim.toInt(), 28 * d) } }

    fun show(on: Boolean) {
        if (on == shown) return; shown = on; animate().cancel()
        if (on) { val first = visibility != VISIBLE; visibility = VISIBLE; if (first) { alpha = 0f; post { place(); translationY += away(); settle() } } else settle() }
        else { letGo(); animate().alpha(0f).translationY(at().second + away()).setDuration(180).withEndAction { if (!shown) visibility = GONE }.start() }
    }
    private fun settle() { val (x, y) = at(); animate().alpha(1f).translationX(x).translationY(y).setDuration(320).setInterpolator(android.view.animation.PathInterpolator(.2f, 0f, 0f, 1f)).start() }
    /** It comes from the edge it is nearer to, and goes there. */
    private fun away() = (if (pane.top + pane.height / 2 < room.second / d / 2) -1 else 1) * height * .4f
    private fun at() = pane.left * d - rim to pane.top * d - rim
    private fun place() { val (x, y) = at(); translationX = x; translationY = y }
    /** All keys up: the window is left, or the keyboard goes. */
    fun letGo() { board.reset(); under.clear(); mover = -1; sizer = -1; hiding = -1; invalidate() }

    override fun onMeasure(w: Int, h: Int) {
        val now = MeasureSpec.getSize(w) to MeasureSpec.getSize(h)
        if (now != room) { room = now; wide = now.first > now.second && now.first >= 560 * d; arrange(); val hole = rootWindowInsets?.getInsets(WindowInsets.Type.displayCutout())
            pane = Pane.read(kept.getString(name(), "") ?: "", now.first / d, now.second / d, wide, max(hole?.left ?: 0, hole?.right ?: 0) / d); if (visibility == VISIBLE) post { letGo(); animate().cancel(); if (shown) alpha = 1f; place() } }
        setMeasuredDimension((pane.width * d + 2 * rim).toInt(), (pane.height * d + 2 * rim).toInt())
    }
    private fun name() = if (wide) "wide" else "narrow"
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { frame.set(rim, rim, w - rim, h - rim); bar = min(30 * d, frame.height() * .15f).coerceAtLeast(20 * d); gap = min(2.5f * d, frame.width() / 200); area.set(frame.left + edge, frame.top + bar, frame.right - edge, frame.bottom - edge); invalidateOutline() }
    private fun arrange() { rows = if (wide) Board.wide(board.fn) else Board.narrow(board.signs) }

    override fun onDraw(c: Canvas) {
        val now = System.nanoTime(); val t = if (last == 0L) 0f else (now - last) / 1e9f; last = now
        fill.color = ground; fill.alpha = 244; c.drawRoundRect(frame, 28 * d, 28 * d, fill)
        mark.color = if (sizer >= 0) primary else quiet; mark.alpha = if (sizer >= 0) 255 else 130; val arc = 48 * d // the lower corners show that they can be pulled
        box.set(frame.left + 4 * d, frame.bottom - arc - 4 * d, frame.left + 4 * d + arc, frame.bottom - 4 * d); c.drawArc(box, 112f, 46f, false, mark); box.set(frame.right - 4 * d - arc, frame.bottom - arc - 4 * d, frame.right - 4 * d, frame.bottom - 4 * d); c.drawArc(box, 22f, 46f, false, mark)
        fill.color = quiet; fill.alpha = if (mover >= 0) 255 else 130; val m = (if (mover >= 0) 28 else 20) * d; val by = frame.top + bar / 2; c.drawRoundRect(width / 2f - m, by - 2 * d, width / 2f + m, by + 2 * d, 2 * d, 2 * d, fill)
        mark.color = if (hiding >= 0) primary else quiet; val hx = frame.right - 34 * d; path.rewind(); path.moveTo(hx - 6 * d, by - 2 * d); path.lineTo(hx, by + 4 * d); path.lineTo(hx + 6 * d, by - 2 * d); c.drawPath(path, mark)

        val high = area.height() / rows.size; val unit = area.width() / rows.maxOf { Board.total(it) }; val size = min(high * .42f, 19 * d); val upper = board.upper
        rows.forEachIndexed { n, r -> var x = area.centerX() - Board.total(r) * unit / 2; for (k in r) {
            box.set(x + gap, area.top + n * high + gap, x + k.width * unit - gap, area.top + (n + 1) * high - gap); x += k.width * unit
            val on = board.on(k.code); val s = if (on) 1f else glow[k.code] ?: 0f; val low = min(10 * d, box.height() * .3f); val round = low + (box.height() / 2 - low) * s; val special = k.low.length != 1 || k.low[0].code > 126
            fill.color = mix(if (special && k.low.isNotEmpty()) other else plain, primary, s); c.drawRoundRect(box, round, round, fill)
            text.color = mix(ink, onPrimary, s); val said = if (k.letter || k.low.length == 1 && !special) (if (upper) k.high else k.low) else k.low
            text.textSize = if (k.low.length > 1) size * .72f else size; text.measureText(said).let { val fits = box.width() - 6 * d; if (it > fits) text.textSize *= fits / it }
            c.drawText(said, box.centerX(), box.centerY() - (text.ascent() + text.descent()) / 2, text)
            if (!k.letter && k.high != k.low && !upper && box.width() > 26 * d) { text.textSize = size * .55f; text.color = mix(quiet, onPrimary, s); c.drawText(k.high, box.right - 8 * d, box.top + 5 * d - text.ascent() * .8f, text) } // what Shift gives
            if (k.code == Board.SHIFT && board.locked) { mark.color = onPrimary; c.drawLine(box.centerX() - 7 * d, box.bottom - 6 * d, box.centerX() + 7 * d, box.bottom - 6 * d, mark) }
        } }
        val down = under.values.map { it.code }; var more = false; for (k in glow.keys.toList()) if (k !in down) { val v = glow.getValue(k) - t / .16f; if (v <= 0) glow.remove(k) else { glow[k] = v; more = true } }
        if (more) postInvalidateOnAnimation() else last = 0L
    }
    private fun mix(a: Int, b: Int, t: Float): Int {
        fun p(s: Int) = ((a shr s and 255) + ((b shr s and 255) - (a shr s and 255)) * t).toInt()
        return Color.rgb(p(16), p(8), p(0)) }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex; val id = e.getPointerId(i)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> if (shown) { val x = e.getX(i); val y = e.getY(i); when {
                sizer >= 0 || mover >= 0 -> { }
                grip(x, y) != 0 -> if (under.isEmpty()) { sizer = id; side = grip(x, y); grab(e, i) }
                y < area.top && x > frame.right - 68 * d -> hiding = id
                y < area.top -> { mover = id; grab(e, i) }
                else -> { val k = Board.at(rows, (x - area.left) / area.width(), (y - area.top) / area.height()); under[id] = k; glow[k.code] = 1f; performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); board.press(id, k); if (k.code == Board.FN || k.code == Board.SIGNS) arrange() } } }
            MotionEvent.ACTION_MOVE -> if (sizer >= 0 || mover >= 0) e.findPointerIndex(max(sizer, mover)).let { if (it >= 0) { val x = (e.getRawX(it) - fromX) / d; val y = (e.getRawY(it) - fromY) / d
                pane = if (sizer >= 0) before.pull(side, x, y, room.first / d, room.second / d, wide) else before.move(x, y, room.first / d, room.second / d); place(); if (sizer >= 0) requestLayout() } }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> { lift(id); if (id == hiding) { hiding = -1; if (e.getY(i) < frame.top + bar * 1.5f) { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP); show(false); tell.key(0, false) } }; if (id == mover || id == sizer) { mover = -1; sizer = -1; kept.edit().putString(name(), pane.toString()).apply() } }
            MotionEvent.ACTION_CANCEL -> { letGo(); if (shown) settle() }
        }
        invalidate(); return true
    }
    /** This place of the screen belongs to the keyboard. */
    fun over(px: Float, py: Float) = shown && px >= translationX && px < translationX + width && py >= translationY && py < translationY + height
    private fun lift(id: Int) { if (under.remove(id) != null) board.lift(id) }
    private fun grab(e: MotionEvent, i: Int) { fromX = e.getRawX(i); fromY = e.getRawY(i); before = pane; animate().cancel(); alpha = 1f; place() }
    /** The sides of the frame a finger is on, a corner being two of them; 0: inside. */
    private fun grip(x: Float, y: Float): Int { val l = x - frame.left; val r = frame.right - x; val t = y - frame.top; val b = frame.bottom - y; val n = 8 * d; if (min(min(l, r), min(t, b)) >= n) return 0; val c = 28 * d // near a corner both sides count
        return (if (l < n || l < c && min(t, b) < n) Pane.LEFT else if (r < n || r < c && min(t, b) < n) Pane.RIGHT else 0) or (if (t < n || t < c && min(l, r) < n) Pane.TOP else if (b < n || b < c && min(l, r) < n) Pane.BOTTOM else 0) }
}
