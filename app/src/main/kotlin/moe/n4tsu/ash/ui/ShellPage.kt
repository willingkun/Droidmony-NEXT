package moe.n4tsu.ash.ui

import android.content.*
import android.graphics.*
import android.text.InputType
import android.view.*
import android.view.inputmethod.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import moe.n4tsu.ash.*
import moe.n4tsu.ash.R
import droidmony.*
import droidmony.State

/** Draws a terminal and takes keys for it. */
@android.annotation.SuppressLint("ViewConstructor")
class TermView(c: Context) : View(c) {
    var session: Session? = null; var ctrl = false; var alt = false; var used: () -> Unit = {}
    private val d = resources.displayMetrics.density; private val p = Paint(1).apply { typeface = Typeface.MONOSPACE; textSize = 13 * d }; private val b = Paint(); private var cw = p.measureText("M"); private var ch = p.fontSpacing; private var up = -p.ascent(); private var back = 0; private val pad = 10 * d
    init { isFocusable = true; isFocusableInTouchMode = true }
    fun size(sp: Float) { p.textSize = sp * d; cw = p.measureText("M"); ch = p.fontSpacing; up = -p.ascent(); fit(); invalidate() }
    private fun fit() { if (width > 0) session?.resize(((width - 2 * pad) / cw).toInt(), ((height - pad) / ch).toInt()) }
    fun use(s: Session) { if (session !== s) { session = s; back = 0; fit() }; invalidate() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = fit()

    override fun onDraw(c: Canvas) { c.drawColor(BACK); val s = session ?: return; synchronized(s.term) { val t = s.term; back = back.coerceIn(0, t.history.size); for (r in 0 until t.rows) { val i = r - back; val row = if (i >= 0) t.row(i) else t.history[t.history.size + i]; val y = pad / 2 + r * ch; var x = 0
        while (x < row.ch.size && x < t.cols) { val g = row.ch[x]; val k = row.look[x].toInt(); val wide = if (Term.width(g) == 2) 2 else 1; var f = if (row.fg[x] < 0) FORE else Term.rgb(row.fg[x]) or (255 shl 24); var h = if (row.bg[x] < 0) BACK else Term.rgb(row.bg[x]) or (255 shl 24); if (k and Term.SWAP != 0) { val z = f; f = h; h = z }; val here = back == 0 && t.shown && r == t.y && x == t.x; if (here) { h = MARK; f = BACK }
            if (h != BACK) { b.color = h; c.drawRect(pad + x * cw, y, pad + (x + wide) * cw + .5f, y + ch, b) }; if (g > 32) { p.color = f; p.alpha = if (k and Term.DIM != 0) 150 else 255; p.isFakeBoldText = k and Term.BOLD != 0; p.textSkewX = if (k and Term.ITALIC != 0) -.2f else 0f; p.isUnderlineText = k and Term.UNDER != 0; c.drawText(String(Character.toChars(g)), pad + x * cw, y + up, p) }; x += wide } } } }

    fun send(s: String) { back = 0; session?.write(s) }
    /** Letters from any keyboard, with the row's Ctrl and Alt. */
    fun typed(s: String) { if (s.isEmpty()) return; var o = s.replace("\n", "\r"); if (ctrl && o.length == 1) { val c = o[0].uppercaseChar(); if (c in '@'..'_') o = (c.code and 31).toChar().toString() else if (c == ' ') o = "\u0000" }; if (alt) o = "\u001b$o"; if (ctrl || alt) { ctrl = false; alt = false; used() }; send(o) }
    fun arrow(k: Char) = send((if (session?.term?.appKeys == true) "\u001bO" else "\u001b[") + k)
    fun keyboard() { requestFocus(); context.getSystemService(InputMethodManager::class.java).showSoftInput(this, 0) }

    override fun onCheckIsTextEditor() = true
    override fun onCreateInputConnection(o: EditorInfo): InputConnection { o.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS; o.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, true) { // the words a keyboard is still putting together are sent when it says they are done
            override fun commitText(t: CharSequence, n: Int): Boolean { typed(t.toString()); editable?.clear(); return true }
            override fun finishComposingText(): Boolean { editable?.let { typed(it.toString()); it.clear() }; return true }
            override fun deleteSurroundingText(a: Int, z: Int): Boolean { if (editable.isNullOrEmpty()) repeat(maxOf(1, a)) { send("\u007f") } else super.deleteSurroundingText(a, z); return true }
            override fun sendKeyEvent(e: KeyEvent): Boolean { if (e.action == KeyEvent.ACTION_DOWN) onKeyDown(e.keyCode, e); return true } } }
    override fun onKeyDown(k: Int, e: KeyEvent): Boolean { when (k) { KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> send("\r"); KeyEvent.KEYCODE_DEL -> send("\u007f"); KeyEvent.KEYCODE_FORWARD_DEL -> send("\u001b[3~"); KeyEvent.KEYCODE_TAB -> send("\t"); KeyEvent.KEYCODE_ESCAPE -> send("\u001b"); KeyEvent.KEYCODE_DPAD_UP -> arrow('A'); KeyEvent.KEYCODE_DPAD_DOWN -> arrow('B'); KeyEvent.KEYCODE_DPAD_RIGHT -> arrow('C'); KeyEvent.KEYCODE_DPAD_LEFT -> arrow('D'); KeyEvent.KEYCODE_MOVE_HOME -> arrow('H'); KeyEvent.KEYCODE_MOVE_END -> arrow('F'); KeyEvent.KEYCODE_PAGE_UP -> send("\u001b[5~"); KeyEvent.KEYCODE_PAGE_DOWN -> send("\u001b[6~")
        else -> { val u = e.getUnicodeChar(e.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON).inv()); if (u == 0 || u and KeyCharacterMap.COMBINING_ACCENT != 0) return super.onKeyDown(k, e); if (e.isCtrlPressed) ctrl = true; if (e.isAltPressed) alt = true; typed(String(Character.toChars(u))) } }; return true }

    private var hy = 0f; private var hr = 0f; private var moved = false
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean { when (e.actionMasked) { MotionEvent.ACTION_DOWN -> { hy = e.y; hr = 0f; moved = false; parent.requestDisallowInterceptTouchEvent(true) }; MotionEvent.ACTION_MOVE -> { hr += (e.y - hy) / ch; hy = e.y; val n = hr.toInt(); if (n != 0) { hr -= n; moved = true; back = maxOf(0, back + n); invalidate() } }; MotionEvent.ACTION_UP -> if (!moved) { performClick(); keyboard() } }; return true }
    companion object { const val BACK = 0xff141218.toInt(); const val FORE = 0xffe6e0e9.toInt(); const val MARK = 0xffd0bcff.toInt() }
}

@Composable fun ShellPage(d: Device, back: () -> Unit) { val l = LocalLive.current; val c = LocalContext.current; val up = l.answers(d.id); var view by remember { mutableStateOf<TermView?>(null) }; var wrong by remember { mutableStateOf<String?>(null) }; var ctrl by remember { mutableStateOf(false) }; var alt by remember { mutableStateOf(false) }; var alive by remember { mutableStateOf(true) }; var size by remember { mutableIntStateOf(13) }
    val hand = remember { android.os.Handler(android.os.Looper.getMainLooper()) }; val s = l.sessions[d.id]
    fun start() { wrong = null; try { var n: Session? = null; n = Session(Store.prefix(c, d.id) + listOf("/system/bin/sh", "-sh"), Store.environment, 80, 24) { hand.post { view?.invalidate(); if (n?.alive == false && l.sessions[d.id] === n) alive = false } }; l.sessions[d.id] = n; alive = true } catch (e: java.io.IOException) { wrong = e.message } }
    LaunchedEffect(up) { if (up && l.sessions[d.id] == null) start() }
    Page(t(R.string.root_shell), back, d.name, actions = { if (s != null) { IconButton({ size = if (size >= 17) 9 else size + 2; view?.size(size.toFloat()) }, shapes = IconButtonDefaults.shapes()) { Text("Aa", style = MaterialTheme.typography.titleMedium) }; IconButton({ copy(c, synchronized(s.term) { s.term.text() }) }, shapes = IconButtonDefaults.shapes()) { Sign(R.drawable.ic_content_copy, t(R.string.copy_all)) }; IconButton({ l.sessions.remove(d.id)?.close(); start() }, shapes = IconButtonDefaults.shapes()) { Sign(R.drawable.ic_restart_alt, t(R.string.new_shell)) } } }) { p -> Column(Modifier.fillMaxSize().padding(p).consumeWindowInsets(p).imePadding()) {
        if (!up || wrong != null) Nothing(R.drawable.ic_terminal, wrong ?: t(R.string.harmonyos_is_not_running), if (wrong != null) "" else t(R.string.the_shell_runs_inside_it)) { val power = rememberPower(); if (!up) Button({ power.start(d.id) }, shapes = ButtonDefaults.shapes()) { Text(t(R.string.start)) } }
        else if (s != null) { Surface(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp), MaterialTheme.shapes.extraLarge, androidx.compose.ui.graphics.Color(TermView.BACK)) { AndroidView({ TermView(it).also { v -> view = v; v.used = { ctrl = false; alt = false } } }, Modifier.fillMaxSize(), update = { it.ctrl = ctrl; it.alt = alt; it.use(s) }) }
            if (!alive) Button({ l.sessions.remove(d.id); start() }, modifier = Modifier.align(Alignment.CenterHorizontally).padding(8.dp), shapes = ButtonDefaults.shapes()) { Text(t(R.string.the_shell_has_ended_open)) }
            CompositionLocalProvider(androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Ltr) { Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp), Arrangement.spacedBy(4.dp)) {
                @Composable fun key(n: String, on: Boolean = false, f: (TermView) -> Unit) = ToggleButton(on, { view?.let(f) }, contentPadding = PaddingValues(14.dp, 8.dp)) { Text(n) }
                key("Esc") { it.send("\u001b") }; key("Tab") { it.send("\t") }; key("Ctrl", ctrl) { ctrl = !ctrl; it.ctrl = ctrl; it.keyboard() }; key("Alt", alt) { alt = !alt; it.alt = alt; it.keyboard() }; key("↑") { it.arrow('A') }; key("↓") { it.arrow('B') }; key("←") { it.arrow('D') }; key("→") { it.arrow('C') }; key("^C") { it.send("\u0003") }; key("|") { it.send("|") }; key("/") { it.send("/") }; key("-") { it.send("-") }; key("~") { it.send("~") }
                key(t(R.string.paste)) { v -> c.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(c)?.let { v.send(it.toString().replace("\n", "\r")) } } } } }
    } } }
