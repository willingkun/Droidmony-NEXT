package moe.n4tsu.ash.ui

import androidx.compose.animation.core.*
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import moe.n4tsu.ash.R

val LocalLive = staticCompositionLocalOf<Live> { error("no Live") }
@Composable @ReadOnlyComposable fun t(@androidx.annotation.StringRes id: Int, vararg x: Any?) = LocalLive.current.say(id, *x)

private val HarmonyLight = lightColorScheme(
    primary = Color(0xFF0A59F7),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE5EEFF),
    onPrimaryContainer = Color(0xFF003DA5),
    secondary = Color(0xFF475569),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE8ECF2),
    onSecondaryContainer = Color(0xFF1E293B),
    tertiary = Color(0xFF00A870),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFDFF7EE),
    onTertiaryContainer = Color(0xFF005236),
    background = Color(0xFFF1F3F5),
    onBackground = Color(0xFF191919),
    surface = Color(0xFFF1F3F5),
    onSurface = Color(0xFF191919),
    surfaceVariant = Color(0xFFE8EAEE),
    onSurfaceVariant = Color(0xFF666666),
    surfaceTint = Color(0xFF0A59F7),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFE6E8EC),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF7F8FA),
    surfaceContainer = Color(0xFFF1F3F5),
    surfaceContainerHigh = Color(0xFFE9ECF0),
    surfaceContainerHighest = Color(0xFFE1E5EB),
    outline = Color(0xFFCBD2DC),
    outlineVariant = Color(0xFFE7E9EE),
    error = Color(0xFFE84026),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFEAE6),
    onErrorContainer = Color(0xFFB3261E),
)

private val HarmonyDark = darkColorScheme(
    primary = Color(0xFF317AF7),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF122645),
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = Color(0xFF94A3B8),
    onSecondary = Color(0xFF0F172A),
    secondaryContainer = Color(0xFF23262C),
    onSecondaryContainer = Color(0xFFE2E8F0),
    tertiary = Color(0xFF2AC769),
    onTertiary = Color(0xFF00210E),
    tertiaryContainer = Color(0xFF0C331D),
    onTertiaryContainer = Color(0xFFA7F3C4),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF2F2F7),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFF2F2F7),
    surfaceVariant = Color(0xFF242426),
    onSurfaceVariant = Color(0xFF9A9AA0),
    surfaceTint = Color(0xFF317AF7),
    surfaceBright = Color(0xFF1C1C1E),
    surfaceDim = Color(0xFF0C0C0E),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF141416),
    surfaceContainer = Color(0xFF000000),
    surfaceContainerHigh = Color(0xFF1C1C1E),
    surfaceContainerHighest = Color(0xFF2C2C2E),
    outline = Color(0xFF3A3A3C),
    outlineVariant = Color(0xFF2C2C2E),
    error = Color(0xFFFF5247),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFF3B1512),
    onErrorContainer = Color(0xFFFFB4AB),
)

@Composable fun Theme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialExpressiveTheme(colorScheme = if (dark) HarmonyDark else HarmonyLight, motionScheme = MotionScheme.expressive(), content = content)
}

@Composable fun Sign(id: Int, label: String? = null, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) = Icon(painterResource(id), label, modifier, tint)

/** Droidmony's own icon, round as on the home screen. */
@Composable fun Logo(size: Dp) = Box(Modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), Alignment.Center) { androidx.compose.foundation.Image(painterResource(R.drawable.front), null, Modifier.requiredSize(size * 1.5f)) }
/** The device's picture: a circle, in HarmonyOS Blue while it runs. */
@Composable fun Face(pc: Boolean, awake: Boolean, size: Dp = 64.dp, modifier: Modifier = Modifier, tablet: Boolean = false) {
    val back by animateColorAsState2(if (awake) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.primaryContainer); val fore by animateColorAsState2(if (awake) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary)
    val icon = when { pc -> R.drawable.ic_laptop_mac; tablet -> R.drawable.ic_tablet; else -> R.drawable.ic_phone_android }
    Box(modifier.size(size).background(back, CircleShape), Alignment.Center) { Sign(icon, null, Modifier.size(size * .46f), fore) }
}
/** The container as a device with its last picture on the screen; before there is one, the circle. */
@Composable fun Shot(d: droidmony.Device, awake: Boolean) { val c = LocalContext.current; val f = remember(d.id) { moe.n4tsu.ash.Store.picture(c, d.id) }; var at by remember(d.id) { mutableLongStateOf(0L) }
    LaunchedEffect(d.id) { while (true) { at = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { f.lastModified() }; kotlinx.coroutines.delay(1500) } }
    val picture by produceState<ImageBitmap?>(null, d.id, at) { if (at > 0) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { android.graphics.BitmapFactory.decodeFile(f.path)?.apply { setHasMipMap(true) }?.asImageBitmap() } }
    // always the same place, the device in its middle: so the words of all cards begin on one line, whatever shape the screen has
    val l = LocalLive.current; val s = l.states[d.id]; val g = l.stage(d.id); val shows = awake && s?.asleep != true && g != droidmony.Stage.STOPPING && g.ordinal >= droidmony.Stage.PICTURE.ordinal && g != droidmony.Stage.RECOVERY; val size = if (shows) screenSize() else null
    val p = picture; Box(if (p == null && size == null) Modifier.width(88.dp) else Modifier.size(88.dp), Alignment.Center) { if (p == null && size == null) Face(d.pc, awake, tablet = d.tablet) else DeviceFrame(p, d.pc, !awake || s?.asleep == true, size) } }
/** The head of a card: a circle, and right of it what it is and how it stands. */
@Composable fun Head(title: String, below: String, circle: @Composable () -> Unit, end: (@Composable () -> Unit)? = null) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) { circle(); Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) { Text(ltr(title), style = MaterialTheme.typography.titleLargeEmphasized, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis); if (below.isNotEmpty()) Text(ltr(below), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 8, overflow = TextOverflow.Ellipsis) }; end?.invoke() }
/** How far something is, around its percentage. */
@Composable fun Ring(whole: Float, size: Dp) { val p by animateFloatAsState(whole, WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "ring"); val d = androidx.compose.ui.platform.LocalDensity.current; val line = remember(d, size) { with(d) { androidx.compose.ui.graphics.drawscope.Stroke((size / 15).toPx(), cap = StrokeCap.Round) } }
    Box(Modifier.size(size), Alignment.Center) { CircularWavyProgressIndicator({ p }, Modifier.fillMaxSize(), MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary.copy(alpha = .16f), line, line, wavelength = size / 4); Text("${(whole * 100).toInt()}%", style = if (size > 80.dp) MaterialTheme.typography.headlineSmallEmphasized else MaterialTheme.typography.labelLargeEmphasized) } }
/** The steps of something longer: done, now, later; at the end of a line what there is to say about it. */
@Composable fun StepList(steps: List<String>, now: Int, end: (Int) -> String?) = Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) { steps.forEachIndexed { i, x -> Row(verticalAlignment = Alignment.CenterVertically) { val c = LocalContentColor.current
    Box(Modifier.size(24.dp), Alignment.Center) { if (i < now) Sign(R.drawable.ic_check_circle, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary) else if (i == now) Busy(18.dp, MaterialTheme.colorScheme.primary) else Box(Modifier.size(18.dp).border(1.5.dp, c.copy(alpha = .22f), CircleShape)) }
    Spacer(Modifier.width(14.dp)); Text(x, Modifier.weight(1f), c.copy(alpha = if (i > now) .45f else 1f), style = if (i == now) MaterialTheme.typography.bodyLargeEmphasized else MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis); end(i)?.let { Spacer(Modifier.width(8.dp)); Text(it, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) } } } }
@Composable private fun animateColorAsState2(c: Color) = androidx.compose.animation.animateColorAsState(c, MaterialTheme.motionScheme.slowEffectsSpec(), label = "colour")

/** 阿拉伯语等 RTL 界面下保持机型名、版本号与数值为从左到右显示。 */
@Composable fun ltr(s: String): String = if (LocalLayoutDirection.current == LayoutDirection.Rtl) android.text.BidiFormatter.getInstance(true).unicodeWrap(s, android.text.TextDirectionHeuristics.ANYRTL_LTR) else s

/** A page: an airy HarmonyOS top bar, clean back arrow, and the content below it. */
@Composable fun Page(title: String, back: (() -> Unit)?, subtitle: String? = null, large: Boolean = false, actions: @Composable RowScope.() -> Unit = {}, fab: @Composable () -> Unit = {}, bottom: @Composable () -> Unit = {}, content: @Composable (PaddingValues) -> Unit) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(); val colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer, scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer)
    val head: @Composable () -> Unit = { Text(ltr(title), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }; val sub: (@Composable () -> Unit)? = subtitle?.let { { Text(ltr(it), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
    val nav: @Composable () -> Unit = { if (back != null) IconButton(back, modifier = Modifier.padding(horizontal = 4.dp)) { Sign(R.drawable.ic_arrow_back, t(R.string.back)) } }
    Scaffold(Modifier.nestedScroll(scroll.nestedScrollConnection), containerColor = MaterialTheme.colorScheme.surfaceContainer, floatingActionButton = fab, bottomBar = bottom, topBar = {
        if (large) LargeFlexibleTopAppBar(head, subtitle = sub, navigationIcon = nav, actions = actions, scrollBehavior = scroll, colors = colors) else MediumFlexibleTopAppBar(head, subtitle = sub, navigationIcon = nav, actions = actions, scrollBehavior = scroll, colors = colors)
    }, content = content)
}
/** The usual scrolling column of a page, not wider than reads well. */
@Composable fun Column(p: PaddingValues, content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) { Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(p).consumeWindowInsets(p).imePadding().padding(horizontal = 16.dp).padding(top = 6.dp), Arrangement.spacedBy(16.dp)) { content(); Spacer(Modifier.height(12.dp)) } }

/** Pages with one question each: how far it is, the question, and at the foot the ways on. Step -1 is a page before the first, which does not count. */
@Composable fun Steps(step: Int, count: Int, close: (() -> Unit)?, back: (() -> Unit)?, skip: (() -> Unit)? = null, next: @Composable RowScope.(Dp) -> Unit, content: @Composable (Int) -> Unit) {
    val m = MaterialTheme.motionScheme; val slide = m.defaultSpatialSpec<IntOffset>(); val fade = m.defaultEffectsSpec<Float>(); val part by animateFloatAsState((step + 1f) / count, WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "step")
    Column(Modifier.fillMaxSize().systemBarsPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (step >= 0) Row(Modifier.fillMaxWidth().padding(12.dp, 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) { if (close != null) IconButton(close) { Sign(R.drawable.ic_close, t(R.string.close)) } else Spacer(Modifier.width(4.dp)); LinearProgressIndicator({ part }, Modifier.weight(1f).height(5.dp).clip(CircleShape), trackColor = MaterialTheme.colorScheme.outlineVariant); Text("${step + 1} / $count", Modifier.padding(end = if (skip == null) 8.dp else 0.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant); if (skip != null) TextButton(skip) { Text(t(R.string.later)) } }
        androidx.compose.animation.AnimatedContent(step, Modifier.weight(1f).fillMaxWidth(), transitionSpec = { val d = if (targetState >= initialState) 1 else -1; (androidx.compose.animation.slideInHorizontally(slide) { d * it / 3 } + androidx.compose.animation.fadeIn(fade)).togetherWith(androidx.compose.animation.slideOutHorizontally(slide) { -d * it / 3 } + androidx.compose.animation.fadeOut(fade)) }, label = "step") { content(it) }
        val h = ButtonDefaults.MediumContainerHeight; Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(20.dp, 12.dp), Arrangement.spacedBy(10.dp)) {
            if (back != null) FilledTonalButton(back, shape = CircleShape, modifier = Modifier.heightIn(h), contentPadding = ButtonDefaults.contentPaddingFor(h)) { Text(t(R.string.back), style = MaterialTheme.typography.titleMedium) }; next(h) } }
}
/** The button at the foot that leads on. */
@Composable fun RowScope.Onward(text: String, h: Dp, icon: Int? = null, enabled: Boolean = true, onClick: () -> Unit) = Button(onClick, shape = CircleShape, modifier = Modifier.weight(1f).heightIn(h), enabled = enabled) { if (icon != null) { Sign(icon); Spacer(Modifier.width(10.dp)) }; Text(text, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis) }
@Composable fun Question(icon: Int, title: String, below: String, content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), Alignment.TopCenter) { Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 20.dp).padding(top = 16.dp, bottom = 24.dp), Arrangement.spacedBy(16.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) { Art(icon, 56.dp); Spacer(Modifier.width(16.dp)); Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) { Text(title, style = MaterialTheme.typography.headlineSmallEmphasized, fontWeight = FontWeight.SemiBold); if (below.isNotEmpty()) Text(below, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) } }; Spacer(Modifier.height(4.dp)); content() } }

class Rows { internal val l = ArrayList<@Composable (ListItemShapes) -> Unit>(); fun row(r: @Composable (ListItemShapes) -> Unit) { l += r } }
/** A HarmonyOS unified rounded card holding grouped rows separated by hairline inset dividers. */
// inline: what the rows read belongs to the page around them, so that a changed value makes them anew
@Composable inline fun Group(title: String? = null, note: String? = null, rows: @Composable Rows.() -> Unit) { val r = Rows(); r.rows(); Joined(title, note, r) }
@Composable fun Joined(title: String?, note: String?, r: Rows) { if (r.l.isEmpty()) return
    Column {
        if (title != null) Text(title, Modifier.padding(start = 14.dp, bottom = 8.dp).semantics { heading() }, MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium)
        Surface(Modifier.fillMaxWidth(), RoundedCornerShape(22.dp), MaterialTheme.colorScheme.surfaceBright) {
            val s = ListItemDefaults.segmentedShapes(0, 1).copy(shape = RectangleShape, selectedShape = RectangleShape)
            Column {
                r.l.forEachIndexed { i, x ->
                    x(s)
                    if (i < r.l.lastIndex) HorizontalDivider(Modifier.padding(start = 54.dp, end = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
        if (note != null) Text(note, Modifier.padding(start = 14.dp, end = 14.dp, top = 8.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
}
@Composable private fun rowColors() = ListItemDefaults.segmentedColors(containerColor = Color.Transparent)

fun Rows.tap(icon: Int?, title: String, below: String? = null, enabled: Boolean = true, danger: Boolean = false, end: (@Composable () -> Unit)? = null, onClick: () -> Unit) = row { s ->
    val tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    SegmentedListItem(onClick, s, enabled = enabled, colors = rowColors(), leadingContent = icon?.let { { Sign(it, tint = if (enabled) tint else LocalContentColor.current) } }, supportingContent = below?.let { { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) } }, trailingContent = end) { Text(title, fontWeight = FontWeight.Medium, color = if (danger && enabled) tint else Color.Unspecified) } }
/** A clean HarmonyOS icon badge. */
@Composable fun Art(icon: Int, size: Dp = 40.dp, on: Boolean = false) { val s = MaterialTheme.colorScheme; Box(Modifier.size(size).background(if (on) s.primary else s.primaryContainer, RoundedCornerShape(size * .32f)), Alignment.Center) { Sign(icon, null, Modifier.size(size * .52f), if (on) s.onPrimary else s.primary) } }
/** Something is going on: the one sign for it. */
@Composable fun Busy(size: Dp = 24.dp, colour: Color = MaterialTheme.colorScheme.primary) = CircularProgressIndicator(Modifier.size(size), colour, strokeWidth = (size / 9).coerceAtLeast(2.dp), trackColor = colour.copy(alpha = .16f))
/** A row that leads to a page. */
fun Rows.page(icon: Int, title: String, below: String, onClick: () -> Unit) = row { s -> SegmentedListItem(onClick, s, colors = rowColors(), verticalAlignment = Alignment.CenterVertically, contentPadding = PaddingValues(16.dp, 13.dp), leadingContent = { Art(icon) }, supportingContent = { Text(ltr(below), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }, trailingContent = { Sign(R.drawable.ic_expand_more, null, Modifier.turned(), MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .65f)) }) { Text(ltr(title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium) } }
/** One of several, each with a line about it. */
fun Rows.pick(icon: Int, title: String, below: String, on: Boolean, enabled: Boolean = true, onClick: () -> Unit) = row { s -> SegmentedListItem(selected = on, onClick = onClick, shapes = s, enabled = enabled, colors = ListItemDefaults.segmentedColors(containerColor = Color.Transparent, selectedContainerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = .55f), selectedContentColor = MaterialTheme.colorScheme.onSurface, selectedSupportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant), verticalAlignment = Alignment.CenterVertically, contentPadding = PaddingValues(16.dp, 14.dp), leadingContent = { Art(icon, on = on) }, supportingContent = { Text(ltr(below)) }, trailingContent = { RadioButton(on, null, enabled = enabled) }) { Text(ltr(title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium) } }
/** Something to read that is longer than a value. */
fun Rows.line(icon: Int?, title: String, below: String?) = row { s -> SegmentedListItem(s, colors = rowColors(), leadingContent = icon?.let { { Sign(it, tint = MaterialTheme.colorScheme.primary) } }, supportingContent = below?.let { { Text(ltr(it), color = MaterialTheme.colorScheme.onSurfaceVariant) } }) { Text(ltr(title), fontWeight = FontWeight.Medium) } }
/** A long value stands under its title: beside it, it would leave the title one letter of width. */
fun Rows.info(icon: Int?, title: String, value: String) = row { s -> val long = value.sumOf { (if (it.code > 0x2e80) 2 else 1).toInt() } > 24
    SegmentedListItem(s, colors = rowColors(), leadingContent = icon?.let { { Sign(it, tint = MaterialTheme.colorScheme.onSurfaceVariant) } }, supportingContent = if (long) { { Text(ltr(value), color = MaterialTheme.colorScheme.onSurfaceVariant) } } else null,
        trailingContent = if (long) null else { { Text(ltr(value), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.End) } }) { Text(title, fontWeight = FontWeight.Medium) } }
fun Rows.switch(icon: Int?, title: String, below: String? = null, on: Boolean, enabled: Boolean = true, set: (Boolean) -> Unit) = row { s ->
    SegmentedListItem(on, set, s.copy(selectedShape = s.shape), enabled = enabled, colors = ListItemDefaults.segmentedColors(containerColor = Color.Transparent, selectedContainerColor = Color.Transparent, selectedContentColor = MaterialTheme.colorScheme.onSurface, selectedSupportingContentColor = MaterialTheme.colorScheme.onSurfaceVariant, selectedLeadingContentColor = MaterialTheme.colorScheme.primary),
        leadingContent = icon?.let { { Sign(it, tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) } }, supportingContent = below?.let { { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) } }, trailingContent = { Switch(on, null, enabled = enabled) }) { Text(title, fontWeight = FontWeight.Medium) } }
/** One of a few, as HarmonyOS segmented pills below the title. */
fun <T> Rows.choice(icon: Int?, title: String, options: List<Pair<T, String>>, now: T, enabled: Boolean = true, set: (T) -> Unit) = row { s ->
    SegmentedListItem(s, colors = rowColors(), leadingContent = icon?.let { { Sign(it, tint = MaterialTheme.colorScheme.primary) } }, verticalAlignment = Alignment.Top, supportingContent = { Choice(options, now, enabled, Modifier.padding(top = 10.dp), set) }) { Text(title, fontWeight = FontWeight.Medium) } }
/** HarmonyOS segmented pill control for short choices, or tidy rounded chips when wider. */
@Composable fun <T> Choice(options: List<Pair<T, String>>, now: T, enabled: Boolean = true, modifier: Modifier = Modifier, set: (T) -> Unit) {
    val joined = options.sumOf { it.second.sumOf { c -> (if (c.code > 0x2e80) 2 else 1).toInt() } + 3 } <= 34
    val cs = MaterialTheme.colorScheme
    if (joined) {
        Surface(modifier.fillMaxWidth(), RoundedCornerShape(14.dp), cs.surfaceContainerHigh) {
            Row(Modifier.padding(3.dp).selectableGroup(), Arrangement.spacedBy(3.dp)) {
                options.forEach { (k, n) ->
                    val sel = k == now
                    val bg by animateColorAsState2(if (sel) cs.primary else Color.Transparent)
                    val fg by animateColorAsState2(if (sel) cs.onPrimary else cs.onSurfaceVariant)
                    Surface(
                        onClick = { if (enabled && !sel) set(k) },
                        modifier = Modifier.weight(1f + n.sumOf { c -> (if (c.code > 0x2e80) 2 else 1).toInt() } * .18f).semantics { role = Role.RadioButton; selected = sel },
                        enabled = enabled,
                        shape = RoundedCornerShape(11.dp),
                        color = bg,
                        contentColor = fg
                    ) {
                        Box(Modifier.padding(horizontal = 6.dp, vertical = 9.dp), Alignment.Center) {
                            Text(n, style = MaterialTheme.typography.labelLarge, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    } else {
        FlowRow(modifier.selectableGroup(), Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((k, n) in options) {
                val sel = k == now
                Surface(
                    onClick = { if (enabled && !sel) set(k) },
                    modifier = Modifier.semantics { role = Role.RadioButton; selected = sel },
                    enabled = enabled,
                    shape = RoundedCornerShape(12.dp),
                    color = if (sel) cs.primary else cs.surfaceContainerHigh,
                    contentColor = if (sel) cs.onPrimary else cs.onSurfaceVariant
                ) {
                    Text(n, Modifier.padding(horizontal = 14.dp, vertical = 9.dp), style = MaterialTheme.typography.labelLarge, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
                }
            }
        }
    }
}
/** A value that is typed: the row shows it, a dialog changes it. `check` says what is wrong, or null. */
fun Rows.edit(icon: Int?, title: String, value: String, hint: String = "", number: Boolean = false, enabled: Boolean = true, check: (String) -> String? = { null }, set: (String) -> Unit) = row { s ->
    var open by remember { mutableStateOf(false) }; if (open) Ask(title, value, hint, number, check, { open = false }) { open = false; set(it) }
    SegmentedListItem({ open = true }, s, enabled = enabled, colors = rowColors(), leadingContent = icon?.let { { Sign(it, tint = MaterialTheme.colorScheme.onSurfaceVariant) } }, supportingContent = { Text(value.ifEmpty { hint.ifEmpty { "—" } }, color = MaterialTheme.colorScheme.onSurfaceVariant) }, trailingContent = { Sign(R.drawable.ic_edit, t(R.string.change), tint = MaterialTheme.colorScheme.onSurfaceVariant) }) { Text(title, fontWeight = FontWeight.Medium) } }

@Composable fun Ask(title: String, value: String, hint: String = "", number: Boolean = false, check: (String) -> String? = { null }, close: () -> Unit, done: (String) -> Unit) {
    var v by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(value, androidx.compose.ui.text.TextRange(0, value.length))) }; val wrong = check(v.text); val f = remember { FocusRequester() }; LaunchedEffect(Unit) { f.requestFocus() }
    AlertDialog(close, { Button({ done(v.text.trim()) }, shape = CircleShape, enabled = wrong == null) { Text("OK") } }, dismissButton = { TextButton(close) { Text(t(R.string.cancel)) } }, shape = RoundedCornerShape(24.dp), containerColor = MaterialTheme.colorScheme.surfaceBright, title = { Text(title, fontWeight = FontWeight.SemiBold) },
        text = { OutlinedTextField(v, { v = it }, Modifier.fillMaxWidth().focusRequester(f), singleLine = true, placeholder = { Text(hint) }, isError = wrong != null, supportingText = wrong?.let { { Text(it) } }, shape = RoundedCornerShape(14.dp), keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Number else KeyboardType.Text, imeAction = ImeAction.Done), keyboardActions = KeyboardActions { if (wrong == null) done(v.text.trim()) }) })
}
@Composable fun Sure(title: String, text: String, yes: String, danger: Boolean = false, close: () -> Unit, done: () -> Unit) = AlertDialog(close, { Button({ close(); done() }, shape = CircleShape, colors = if (danger) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()) { Text(yes) } }, dismissButton = { TextButton(close) { Text(t(R.string.cancel)) } }, shape = RoundedCornerShape(24.dp), containerColor = MaterialTheme.colorScheme.surfaceBright, title = { Text(title, fontWeight = FontWeight.SemiBold) }, text = { Text(text) }, icon = if (danger) { { Sign(R.drawable.ic_warning, tint = MaterialTheme.colorScheme.error) } } else null)

/** Something is not there, or not possible right now. */
@Composable fun Nothing(icon: Int, title: String, below: String, action: (@Composable () -> Unit)? = null) = Surface(Modifier.fillMaxWidth(), RoundedCornerShape(24.dp), MaterialTheme.colorScheme.surfaceBright) { Column(Modifier.padding(24.dp), Arrangement.spacedBy(18.dp)) { Head(title, below, { Art(icon, 56.dp) }); action?.invoke() } }
/** The page gives way a little while the back gesture is held. */
fun Modifier.graphicsLayerPulled(p: () -> Float) = graphicsLayer { val k = p(); val s = 1f - .08f * k; scaleX = s; scaleY = s; if (k > 0f) { shape = RoundedCornerShape((28 * k).dp); clip = true } }
/** The arrow of a list, turned to where the page comes from. */
@Composable fun Modifier.turned() = rotate(if (LocalLayoutDirection.current == LayoutDirection.Rtl) 90f else -90f)
/** 华为控制中心风格圆形快捷磁贴，支持可调尺寸与外部宽度约束以适配 6 磁贴行（含画中画）。 */
@Composable fun Quick(icon: Int, name: String, on: Boolean = false, size: Dp = 54.dp, modifier: Modifier = Modifier, tap: (() -> Unit)? = null) = Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) { val s = MaterialTheme.colorScheme; val m = Modifier.size(size); val back by animateColorAsState2(if (on) s.primary else s.surfaceBright); val fore by animateColorAsState2(if (on) s.onPrimary else s.onSurface); val face = @Composable { Box(contentAlignment = Alignment.Center) { Sign(icon, name, Modifier.size(size * .46f)) } }
    if (tap != null) Surface(tap, m, shape = CircleShape, color = back, contentColor = fore, content = face) else Surface(m, CircleShape, back, fore, content = face); Text(name, Modifier.widthIn(max = size * 1.6f), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis) }
