package moe.n4tsu.ash.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.n4tsu.ash.*
import moe.n4tsu.ash.R
import moe.n4tsu.ash.Job
import droidmony.*
import droidmony.State
import kotlinx.coroutines.*

/** Starting, showing, stopping, with the question it takes when another one runs. */
class Power(private val l: Live, private val scope: CoroutineScope) { var ask by mutableStateOf<Pair<String, Boolean>?>(null)
    fun start(id: String, menu: Boolean = false) { if (l.other(id) != null) ask = id to menu else l.start(id, menu) }
    fun go() { val (id, m) = ask ?: return; ask = null; scope.launch { l.instead(id, m) } } }
@Composable fun rememberPower(): Power { val l = LocalLive.current; val s = rememberCoroutineScope(); val p = remember { Power(l, s) }
    p.ask?.let { (id, _) -> val o = l.other(id); Sure(t(R.string.switch_to, l.device(id)?.name), t(R.string.is_running_it_will_be, o?.name), t(R.string.switch_it), close = { p.ask = null }) { p.go() } }; return p }

/** The first tab: every container as a card, what is being made above them. */
@Composable fun ContainersPage(open: (String) -> Unit) {
    val l = LocalLive.current; val c = LocalContext.current; val power = rememberPower(); val state = rememberLazyGridState(); val n = l.devices.count { l.on(it.id) }; val jobs = Installer.jobs.filter { !it.done }
    var hidePhantom by remember { mutableStateOf(false) }
    // 与 rememberLeave 同样监听 ON_RESUME：从开发者选项返回前台时重读子进程限制；解除限制时顺带清除本次手动关闭标记
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    var processesOff by remember { mutableStateOf(Limits.processes(c)) }
    DisposableEffect(lifecycle, c) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) { val off = Limits.processes(c); processesOff = off; if (off) hidePhantom = false } }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }
    val showPhantom = !hidePhantom && l.devices.isNotEmpty() && !processesOff
    Page(t(R.string.containers), null, if (l.devices.isEmpty()) null else if (n > 0) t(R.string.of_running, n, l.devices.size) else LocalLive.current.say.count(R.plurals.containers_containers, l.devices.size), large = true,
        fab = { if (l.devices.isNotEmpty() || jobs.isNotEmpty()) SmallExtendedFloatingActionButton({ Text(t(R.string.create)) }, { Sign(R.drawable.ic_add, t(R.string.create)) } /* a screen reader hears the icon only */, { open("new") }, expanded = remember { derivedStateOf { state.firstVisibleItemIndex == 0 } }.value) }) { p ->
        LazyVerticalGrid(GridCells.Adaptive(340.dp), Modifier.fillMaxSize(), state, PaddingValues(16.dp, p.calculateTopPadding() + 8.dp, 16.dp, p.calculateBottomPadding() + 112.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (showPhantom) item(key = "phantom_warn", span = { GridItemSpan(maxLineSpan) }) { PhantomBanner({ hidePhantom = true }) }
            items(jobs, { "job${it.number}" }, { GridItemSpan(maxLineSpan) }) { j -> JobCard(j, Modifier.animateItem()) { open("job/${j.number}") } }
            if (l.known && l.devices.isEmpty() && jobs.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Nothing(R.drawable.ic_phone_android, t(R.string.no_container_yet), t(R.string.one_container_is_one_harmonyos)) { val h = ButtonDefaults.MediumContainerHeight; Button({ open("new") }, modifier = Modifier.padding(top = 12.dp).heightIn(h), shapes = ButtonDefaults.shapesFor(h), contentPadding = ButtonDefaults.contentPaddingFor(h)) { Sign(R.drawable.ic_add); Spacer(Modifier.width(8.dp)); Text(t(R.string.create_the_first_one)) } } }
            items(l.devices, { it.id }) { DeviceCard(it, power, Modifier.animateItem()) { open("device/${it.id}") } }
        }
    }
}

@Composable private fun PhantomBanner(dismiss: () -> Unit) {
    val c = LocalContext.current; val cs = MaterialTheme.colorScheme
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(22.dp), colors = CardDefaults.cardColors(cs.errorContainer, cs.onErrorContainer)) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Sign(R.drawable.ic_warning, tint = cs.error)
                Column(Modifier.weight(1f)) {
                    Text(t(R.string.phantom_banner_title), style = MaterialTheme.typography.titleSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                    Text(t(R.string.phantom_banner_body), style = MaterialTheme.typography.bodySmall)
                }
                IconButton(dismiss, Modifier.size(32.dp)) { Sign(R.drawable.ic_close, t(R.string.close), Modifier.size(18.dp)) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ Limits.openDeveloper(c) }, shape = androidx.compose.foundation.shape.CircleShape, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp), colors = ButtonDefaults.buttonColors(cs.error, cs.onError)) { Text(t(R.string.phantom_banner_dev), style = MaterialTheme.typography.labelLarge) }
                FilledTonalButton({ c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", Limits.ADB)) }, shape = androidx.compose.foundation.shape.CircleShape, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)) { Sign(R.drawable.ic_content_copy, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp)); Text(t(R.string.phantom_banner_copy), style = MaterialTheme.typography.labelLarge) }
            }
        }
    }
}

@Composable private fun DeviceCard(d: Device, power: Power, modifier: Modifier, open: () -> Unit) {
    val l = LocalLive.current; val c = LocalContext.current; val g = l.stage(d.id); val on = g != Stage.OFF; val m = l.states[d.id]?.meter; val version by produceState("", d.id, d.conf) { value = withContext(Dispatchers.IO) { Store.version(c, d) } }
    val cs = MaterialTheme.colorScheme
    val borderColor by animateColorAsState(if (on) cs.primary.copy(alpha = .45f) else Color.Transparent, MaterialTheme.motionScheme.slowEffectsSpec(), label = "cardBorder")
    val dotColor = when { g == Stage.READY -> cs.tertiary; on -> cs.primary; else -> cs.outline }
    Card(open, modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(cs.surfaceBright, cs.onSurface), border = if (on) androidx.compose.foundation.BorderStroke(1.25.dp, borderColor) else null) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = if (on) 18.dp else 16.dp), Arrangement.spacedBy(if (on) 14.dp else 12.dp)) {
            Head(d.name, listOf(if (g.busy) "${(part(g, l.states[d.id]) * 100).toInt()}% " + l.t(g.text) else l.t(g.text), version).filter { it.isNotEmpty() }.joinToString(" · "), { Shot(d, on) }) {
                Surface(shape = androidx.compose.foundation.shape.CircleShape, color = dotColor.copy(alpha = .14f)) {
                    Box(Modifier.padding(horizontal = 8.dp, vertical = 5.dp), Alignment.Center) {
                        Surface(Modifier.size(8.dp), androidx.compose.foundation.shape.CircleShape, dotColor) {}
                    }
                }
            }
            AnimatedVisibility(g.busy || g == Stage.STOPPING) { StageBar(g, l.states[d.id]) }
            AnimatedVisibility(g == Stage.READY && m != null) {
                Surface(Modifier.fillMaxWidth(), RoundedCornerShape(14.dp), cs.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), Arrangement.spacedBy(8.dp)) {
                        Measure(t(R.string.frame_rate), "${m?.fps?.toInt() ?: 0} FPS")
                        Measure("CPU", "${m?.cpu?.toInt() ?: 0}%")
                        Measure(t(R.string.memory), Meter.size(m?.memory ?: 0))
                        val temp = if ((m?.chip ?: 0f) > 0f) "${m!!.chip.toInt()}℃" else "${"%.0f".format(m?.heat ?: 0f)}℃"
                        Measure(t(R.string.temperature), temp)
                    }
                }
            }
            PowerButtons(d, power)
        }
    }
}
@Composable private fun RowScope.Measure(name: String, value: String) = Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) { Text(ltr(value), style = MaterialTheme.typography.titleSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
/** 0 to 1; the page may already know that a container starts before it says so itself. */
fun part(g: Stage, s: State?) = if (s != null && s.stage == g) s.part else if (g == Stage.PREPARE) 0f else g.part
@Composable fun StageBar(g: Stage, s: State?) { if (g == Stage.STOPPING) LinearProgressIndicator(Modifier.fillMaxWidth().height(5.dp)) else { val p by androidx.compose.animation.core.animateFloatAsState(part(g, s), WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "start"); LinearProgressIndicator({ p }, Modifier.fillMaxWidth().height(5.dp), trackColor = MaterialTheme.colorScheme.outlineVariant) } }

@Composable fun PowerButtons(d: Device, power: Power, recovery: Boolean = false) {
    val l = LocalLive.current; val g = l.stage(d.id); val scope = rememberCoroutineScope(); var force by remember { mutableStateOf(false) }; val h = 46.dp
    if (force) Sure(t(R.string.force_it_to_stop), t(R.string.what_has_not_been_saved), t(R.string.force_stop), true, { force = false }) { scope.launch { l.force(d.id) } }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (g == Stage.OFF) {
            Button({ power.start(d.id) }, shape = androidx.compose.foundation.shape.CircleShape, modifier = Modifier.weight(1f).heightIn(h)) { Sign(R.drawable.ic_play_arrow, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(t(R.string.start), fontWeight = androidx.compose.ui.text.font.FontWeight.Medium) }
            if (recovery) FilledTonalButton({ power.start(d.id, true) }, shape = androidx.compose.foundation.shape.CircleShape, modifier = Modifier.heightIn(h)) { Sign(R.drawable.ic_build, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(t(R.string.recovery)) }
        } else {
            Button({ l.show(d.id) }, shape = androidx.compose.foundation.shape.CircleShape, enabled = g != Stage.STOPPING, modifier = Modifier.weight(1f).heightIn(h)) { Sign(R.drawable.ic_open_in_full, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(t(R.string.show), fontWeight = androidx.compose.ui.text.font.FontWeight.Medium) }
            FilledTonalButton({ if (g == Stage.STOPPING) force = true else l.stop(d.id) }, shape = androidx.compose.foundation.shape.CircleShape, modifier = Modifier.heightIn(h), colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.error)) { Sign(R.drawable.ic_power_settings_new, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text(if (g == Stage.STOPPING) t(R.string.force) else t(R.string.off)) }
        }
    }
}

@Composable fun jobLine(j: Job): String = if (j.error == "stopped") t(R.string.stopped) else j.error ?: if (j.done) t(R.string.done_containers) else j.steps.getOrElse(j.step) { "" }
@Composable fun JobCard(j: Job, modifier: Modifier = Modifier, open: (() -> Unit)? = null) { val s = MaterialTheme.colorScheme; val back = if (j.error != null) s.errorContainer else s.surfaceBright; val fore = if (j.error != null) s.onErrorContainer else s.onSurface
    Card({ open?.invoke() }, modifier.fillMaxWidth(), enabled = open != null, shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(back, fore, back, fore), border = if (j.error == null) androidx.compose.foundation.BorderStroke(1.dp, s.primary.copy(alpha = .28f)) else null) { Column(Modifier.padding(20.dp), Arrangement.spacedBy(14.dp)) {
        Head(j.title, listOfNotNull(if (j.running && j.waiting) t(R.string.waiting_for_the_network) else jobLine(j), jobLeft(j)).joinToString(" · "), { if (j.running) Ring(j.whole, 56.dp) else Sign(if (j.error != null) R.drawable.ic_error else R.drawable.ic_check_circle, modifier = Modifier.size(44.dp), tint = if (j.error != null) s.error else s.primary) }) { if (!j.running) IconButton({ Installer.jobs.remove(j) }) { Sign(R.drawable.ic_close, t(R.string.close)) } }
    } } }
@Composable fun jobLeft(j: Job): String? = j.left?.takeIf { j.running && !j.waiting }?.let { if (it < 60) t(R.string.under_a_minute_left) else t(R.string.about_min_left, (it + 59) / 60) }
