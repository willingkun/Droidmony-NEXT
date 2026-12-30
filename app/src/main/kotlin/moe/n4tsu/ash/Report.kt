package moe.n4tsu.ash

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.*
import android.graphics.drawable.*
import android.view.*
import android.widget.*
import droidmony.Fault
import droidmony.Upgrade

/** Why a container does not start: a heading, what it means and what can be done, the cause in plain words, and as the system says it. */
class Refusal(val title: String, val body: String, val cause: String?, val detail: String?, val again: Boolean) {
    companion object {
        /** HarmonyOS' start has failed. `more`: what else is known about the program that ended. */
        @JvmStatic fun of(c: Context, f: Fault, more: List<String>): Refusal { val say = Store.say(c); val soc = "${android.os.Build.SOC_MANUFACTURER} ${android.os.Build.SOC_MODEL}"
            val (body, cause) = when (f.kind) {
                Fault.Kind.GPU -> say(R.string.the_gpu_cannot_be_used) to say(R.string.the_gpu_driver_does_not, soc)
                Fault.Kind.CRASH -> say(R.string.a_needed_program_keeps_ending) to say(R.string.ended_with, f.program, f.how)
                Fault.Kind.KILLED -> say(R.string.android_ends_harmonyos_programs) to say(R.string.was_ended_from_outside, f.program)
                Fault.Kind.RUNTIME -> say(R.string.the_first_program_did_not) to say(R.string.ended_with, f.program, f.how) }
            return Refusal(say(R.string.harmonyos_could_not_be_started), body, cause, ((if (f.kind == Fault.Kind.CRASH || f.kind == Fault.Kind.KILLED) emptyList() else f.lines) + more).distinct().joinToString("\n") { Installer.plain(c, it) }.ifEmpty { null }, true) }
        /** Something went wrong before HarmonyOS' first program was there. */
        @JvmStatic fun of(c: Context, m: String): Refusal { val say = Store.say(c); return Refusal(say(R.string.harmonyos_could_not_be_started), say(R.string.an_error_came_up_before), if ("ENOSPC" in m || "No space" in m) say(R.string.android_has_too_little_free) else say(R.string.error_of_the_preparation), Installer.plain(c, m), true) }
    }
}

/**
 * The page before HarmonyOS has a picture: a container is being upgraded, or it cannot be started. In the shapes and colours of the app's pages, but of plain views, as Compose would come into HarmonyOS' process with it.
 */
@SuppressLint("ViewConstructor")
class Report(c: Context, private val say: Say, private val close: Runnable, private val again: Runnable) : ScrollView(c) {
    private val d = resources.displayMetrics.density; private fun dp(n: Int) = (n * d).toInt(); private fun tone(id: Int) = context.getColor(id)
    private val primary = tone(android.R.color.system_accent1_200); private val onPrimary = tone(android.R.color.system_accent1_800); private val tonal = tone(android.R.color.system_accent2_700); private val onTonal = tone(android.R.color.system_accent2_100)
    private val ink = tone(android.R.color.system_neutral1_100); private val soft = tone(android.R.color.system_neutral2_200); private val card = tone(android.R.color.system_neutral1_800)
    private fun round(colour: Int, r: Int) = GradientDrawable().apply { setColor(colour); cornerRadius = r * d }
    private fun words(sp: Float, colour: Int, weight: Int = 400) = TextView(context).apply { textSize = sp; setTextColor(colour); typeface = Typeface.create(Typeface.DEFAULT, weight, false); setLineSpacing(0f, 1.15f) }
    private val column = object : LinearLayout(c) { override fun onMeasure(w: Int, h: Int) = super.onMeasure(MeasureSpec.makeMeasureSpec(minOf(MeasureSpec.getSize(w), dp(if (orientation == HORIZONTAL) 960 else 560)), MeasureSpec.EXACTLY), h) }.apply { orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(32), dp(24), dp(32)) }
    /** What it is about, and what can be seen or done: below each other, or side by side on a wide screen. */
    private val about = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }; private val below = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    private fun add(v: View, above: Int, to: LinearLayout = about) = v.also { to.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(above) }) }

    private val sign = ImageView(c).apply { background = round(primary, 32); setPadding(dp(16), dp(16), dp(16), dp(16)); setColorFilter(onPrimary); about.addView(this, LinearLayout.LayoutParams(dp(64), dp(64))) }
    private val name = words(14f, primary, 500).also { add(it, 24) }; private val title = words(24f, ink, 500).also { add(it, 4) }; private val body = words(16f, soft).also { add(it, 16) }
    private val bar = Bar(c).also { add(it, 0, below) }; private val step = words(16f, ink, 500); private val part = words(16f, primary, 500).apply { fontFeatureSettings = "tnum" }; private val count = words(14f, soft).apply { fontFeatureSettings = "tnum" }
    private val line = LinearLayout(c).apply { addView(step, LinearLayout.LayoutParams(0, -2, 1f)); addView(part) }.also { add(it, 16, below) }.also { add(count, 2, below) }
    private val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL; background = round(card, 24); setPadding(dp(20), dp(16), dp(20), dp(16)) }.also { add(it, 0, below) }
    private val head = words(14f, primary, 500).also { add(it, 0, box) }; private val cause = words(16f, ink).also { add(it, 4, box) }; private val detail = words(12f, soft).also { it.setTextIsSelectable(true); add(it, 8, box) }
    private fun button(t: String, back: Int, front: Int, act: Runnable) = TextView(context).apply { text = t; textSize = 16f; setTextColor(front); typeface = Typeface.create(Typeface.DEFAULT, 500, false); gravity = Gravity.CENTER; minHeight = dp(56); background = RippleDrawable(android.content.res.ColorStateList.valueOf(front and 0xffffff or 0x33000000), round(back, 28), null); isClickable = true; isFocusable = true; setOnClickListener { act.run() }
        accessibilityDelegate = object : View.AccessibilityDelegate() { override fun onInitializeAccessibilityNodeInfo(h: View, i: android.view.accessibility.AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(h, i); i.className = "android.widget.Button" } } }
    private val shut = button(say(R.string.close), tonal, onTonal, close); private val retry = button(say(R.string.try_again_report), primary, onPrimary, again)
    private val row = LinearLayout(c).apply { addView(shut, LinearLayout.LayoutParams(0, -2, 1f)); addView(retry, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) }) }.also { add(it, 24, below) }

    private val page = FrameLayout(c)
    init { layoutDirection = LAYOUT_DIRECTION_LOCALE; setBackgroundColor(Color.BLACK); isFillViewport = true; visibility = GONE; isClickable = true; side(false); addView(page.apply { addView(column, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER)) })
        setOnApplyWindowInsetsListener { v, i -> val s = i.getInsets(WindowInsets.Type.displayCutout()); v.setPadding(s.left, s.top, s.right, s.bottom); i } }
    private fun side(wide: Boolean) { column.removeAllViews(); column.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; column.gravity = Gravity.CENTER_VERTICAL; column.addView(about, if (wide) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-1, -2)); column.addView(below, if (wide) LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(40) } else LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(28) }) }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); val wide = w > h && w >= dp(600); if (wide != (column.orientation == LinearLayout.HORIZONTAL)) post { side(wide) } }
    private fun put(v: TextView, t: String?) { v.text = t ?: ""; v.visibility = if (t.isNullOrEmpty()) GONE else VISIBLE }
    private fun kind(busy: Boolean) { for (v in listOf(bar, line, count)) v.visibility = if (busy) VISIBLE else GONE; row.visibility = if (busy) GONE else VISIBLE; visibility = VISIBLE }

    /** The upgrade, from 0 to 1. */
    fun progress(of: String, app: String, now: Upgrade.Part, done: Int, all: Int, whole: Float) { if (name.text != of || bar.visibility != VISIBLE || visibility != VISIBLE || title.text != say(R.string.upgrading_the_container)) { hush(); bar.jump(0f); sign.setImageResource(R.drawable.ic_refresh); put(name, of); put(title, say(R.string.upgrading_the_container)); box.visibility = GONE
            put(body, say(R.string.harmonyos_system_files_are_being, app)); kind(true) }
        step.text = say(now.text); part.text = "${(whole * 100).toInt()}%"; count.text = if (all > 0) (say.count(R.plurals.of_files, all, done)) else " "; bar.to(whole) }
    fun refuse(of: String, r: Refusal) { hush(); sign.setImageResource(if (r.again) R.drawable.ic_warning else R.drawable.ic_download); put(name, of); put(title, r.title); put(body, r.body); put(head, say(R.string.cause)); put(cause, r.cause); put(detail, r.detail); box.visibility = if (r.cause == null) GONE else VISIBLE; retry.visibility = if (r.again) VISIBLE else GONE; kind(false); scrollTo(0, 0) }
    fun hide() { hush(); visibility = GONE }

    /** Some seconds before the upgrade begins, in which a tap anywhere calls it off. `over`: they have passed (true), or it was called off. */
    fun soon(of: String, app: String, seconds: Int, over: (Boolean) -> Unit) { hush(); sign.setImageResource(R.drawable.ic_refresh); put(name, of); put(title, say(R.string.the_container_will_be_upgraded)); put(body, say(R.string.upgrade_begins_soon, app)); box.visibility = GONE; kind(true); bar.jump(0f); count.text = say(R.string.tap_the_screen_to_cancel); scrollTo(0, 0)
        fun end(yes: Boolean) { hush(); over(yes) }; val at = android.os.SystemClock.uptimeMillis(); cancel = { end(false) }; page.setOnClickListener { cancel?.invoke() }; page.contentDescription = say(R.string.tap_the_screen_to_cancel)
        clock = object : Runnable { override fun run() { val t = (android.os.SystemClock.uptimeMillis() - at) / 1000f; if (t >= seconds) return end(true); val left = kotlin.math.ceil(seconds - t).toInt(); step.text = say.count(R.plurals.begins_in_seconds, left); part.text = ""; bar.jump(t / seconds); postDelayed(this, 50) } }.also { it.run() } }
    /** Calls the upgrade off as a tap does; false if none is about to begin. */
    fun back(): Boolean { val c = cancel ?: return false; c(); return true }
    private var clock: Runnable? = null; private var cancel: (() -> Unit)? = null
    private fun hush() { clock?.let { removeCallbacks(it) }; clock = null; cancel = null; page.setOnClickListener(null); page.isClickable = false; page.contentDescription = null }

    /** The app's progress bar: a filled part, a gap, the rest. */
    private inner class Bar(c: Context) : View(c) { private val fill = Paint(1).apply { color = primary }; private val rest = Paint(1).apply { color = tone(android.R.color.system_accent2_700) }; private var at = 0f; private var aim = 0f
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), dp(8))
        fun jump(x: Float) { at = x; aim = x; invalidate() }
        fun to(x: Float) { if (x < aim) at = x; aim = x; invalidate() }
        override fun onDraw(c: Canvas) { val r = height / 2f; val x = maxOf(height.toFloat(), width * at); if (x + height < width) c.drawRoundRect(x + r, 0f, width.toFloat(), height.toFloat(), r, r, rest); c.drawRoundRect(0f, 0f, x, height.toFloat(), r, r, fill); if (aim - at > .002f) { at += (aim - at) * .3f; postInvalidateOnAnimation() } else at = aim } }
}
