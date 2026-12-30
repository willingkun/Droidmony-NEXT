package moe.n4tsu.ash.ui

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.n4tsu.ash.*
import moe.n4tsu.ash.R
import moe.n4tsu.ash.Job
import droidmony.*
import droidmony.State
import kotlinx.coroutines.*

@Composable fun DevicePage(d: Device, back: () -> Unit, go: (String) -> Unit) {
    val open = { x: String -> go("device/${d.id}/$x") }
    val l = LocalLive.current; val c = LocalContext.current; val power = rememberPower(); val g = l.stage(d.id); val s = l.states[d.id]
    val version by produceState("", d.id, d.conf) { value = withContext(Dispatchers.IO) { Store.version(c, d) } }
    val due by produceState(false, d.id, g) { value = withContext(Dispatchers.IO) { Installer.due(c, d) } }
    var menu by remember { mutableStateOf(false) }; var name by remember { mutableStateOf(false) }; var gone by remember { mutableStateOf(false) }; val users = Fleet.users(d.id, l.devices)
    if (name) Ask(t(R.string.name), d.name, check = { if (it.isBlank() || it.length > 40) l.t(R.string.n_1_to_40_characters) else null }, close = { name = false }) { name = false; l.set(d.id, Settings.NAME, it) }
    if (gone) Sure(t(R.string.delete, d.name), t(R.string.all_its_apps_data_and), t(R.string.delete_device), true, { gone = false }) { Installer.remove(c, d, l.say); back() }
    Page(d.name, back, listOfNotNull(d.conf[Fleet.MODEL].takeIf { it.isNotEmpty() && it != d.name }, ("HarmonyOS " + version).trim()).joinToString(" · "), actions = {
        IconButton({ menu = true }, shapes = IconButtonDefaults.shapes()) { Sign(R.drawable.ic_more_vert, t(R.string.more)) }
        DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.large) {
            DropdownMenuItem({ Text(t(R.string.rename)) }, { menu = false; name = true }, leadingIcon = { Sign(R.drawable.ic_edit) })
            DropdownMenuItem({ Text(t(R.string.duplicate)) }, { menu = false; go("new/${d.id}") }, leadingIcon = { Sign(R.drawable.ic_content_copy) })
            DropdownMenuItem({ Text(t(R.string.delete_device)) }, { menu = false; gone = true }, leadingIcon = { Sign(R.drawable.ic_delete) }, enabled = users.isEmpty() && g == Stage.OFF) }
    }) { p -> Column(p) {
        val cs = MaterialTheme.colorScheme
        Surface(Modifier.fillMaxWidth(), RoundedCornerShape(24.dp), cs.surfaceBright, border = if (g != Stage.OFF) BorderStroke(1.25.dp, cs.primary.copy(alpha = .45f)) else null) { Column(Modifier.padding(20.dp), Arrangement.spacedBy(16.dp)) {
            val up = s?.took?.get(Stage.READY); Head(l.t(g.text), if (g == Stage.READY && up != null) t(R.string.started_in_s, up / 1000) else if (g == Stage.OFF) (if (d.base == null) t(R.string.has_its_own_system_files) else t(R.string.shares_the_system_of, l.device(d.base!!)?.name)) else listOfNotNull("${(part(g, s) * 100).toInt()}%", s?.load?.program?.takeIf { g.busy && it.isNotEmpty() }).joinToString(" · "), { Shot(d, g != Stage.OFF) })
            AnimatedVisibility(g.busy) { Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { StageBar(g, s); Steps(g, s) } }
            AnimatedVisibility(g == Stage.STOPPING) { StageBar(g, s) }
            PowerButtons(d, power, true) } }
        for (j in Installer.jobs.filter { it.device == d.id && !(it.big && it.done) }) key(j.number) { JobCard(j) { go("job/${j.number}") } }
        val m = s?.meter; val sim = d.conf["sim.0.type"]
        val perfLabel = when (d.conf[Settings.PERF]) { "performance" -> t(R.string.perf_performance); "saver" -> t(R.string.perf_saver); else -> t(R.string.perf_balanced) }
        val way = remember { moe.n4tsu.ash.Store.app(c)[Settings.MENU] }
        val speedSub = if (g == Stage.READY && m != null) "${m.fps.toInt()} FPS · ${m.cpu.toInt()}%" else perfLabel
        val filesSub = if (d.conf.on(Settings.SHARE_FILES)) SharedFiles.displayPath(c, d.id, d.name) else t(R.string.look_and_edit)
        // 高频 2x2 快捷宫格：应用 / 文件 / 性能 / 系统，一步直达
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                QuickTile(R.drawable.ic_apps, t(R.string.apps), t(R.string.install_hap), Modifier.weight(1f)) { open("apps") }
                QuickTile(R.drawable.ic_folder, t(R.string.files), filesSub, Modifier.weight(1f)) { open("files") }
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                QuickTile(R.drawable.ic_speed, t(R.string.performance), speedSub, Modifier.weight(1f)) { open("speed") }
                QuickTile(R.drawable.ic_tune, t(R.string.system_device), d.conf["device.name"].ifEmpty { t(R.string.identity_display) }, Modifier.weight(1f)) { open("system") }
            }
        }
        Group(t(R.string.more_tools_section), note = if (way == "button") t(R.string.on_harmonyos_screen_the_round) else if (d.pc) t(R.string.on_harmonyos_screen_swipe_with) else t(R.string.on_harmonyos_screen_swipe_with_device)) {
            page(R.drawable.ic_wifi, t(R.string.network), if (d.conf[Settings.NET] == "auto" && sim.isEmpty()) t(R.string.as_androids) else listOfNotNull(modeName(d.conf[Settings.NET]).takeIf { d.conf[Settings.NET] != "auto" }, Link.kinds.firstOrNull { it.first == sim }?.second).joinToString(" · ")) { open("net") }
            page(R.drawable.ic_terminal, t(R.string.root_shell), if (l.sessions[d.id] != null) t(R.string.open_device) else t(R.string.type_commands)) { open("shell") }
            page(R.drawable.ic_description, t(R.string.logs), "hilog · kernel · init · runtime") { open("logs") }
            page(R.drawable.ic_info, t(R.string.about_this_container), if (due) t(R.string.upgraded_at_the_next_start) else t(R.string.origin_versions_upgrades)) { open("about") }
        }
        Storage(d)
    } }
}
@Composable private fun QuickTile(icon: Int, title: String, subtitle: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, modifier = modifier, shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceBright) {
        Column(Modifier.padding(16.dp), Arrangement.spacedBy(10.dp)) {
            Art(icon, 40.dp)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
/** The way to the first picture, step by step, with the time each was reached. */
@Composable private fun Steps(g: Stage, s: State?) { val l = LocalLive.current; val x = listOf(Stage.PREPARE, Stage.INIT, Stage.SERVICES, Stage.GRAPHICS, Stage.PICTURE, Stage.READY); StepList(x.map { l.t(it.text) }, x.indexOf(g)) { i -> s?.took?.get(x[i])?.takeIf { x[i] <= g }?.let { "${it / 1000}.${it % 1000 / 100} s" } } }

@Composable private fun Storage(d: Device) { val c = LocalContext.current; val l = LocalLive.current; var n by remember { mutableStateOf<Pair<Long, Long>?>(null) }; LaunchedEffect(d.id) { n = withContext(Dispatchers.IO) { val r = Store.folder(c, d.id); Installer.size(c, r) to Installer.size(c, java.io.File(r, "root/data")) } }
    Group(t(R.string.storage)) { info(R.drawable.ic_storage, t(R.string.in_all), n?.let { Meter.size(it.first) } ?: "…"); info(R.drawable.ic_apps, t(R.string.apps_and_data), n?.let { Meter.size(it.second) } ?: "…"); info(R.drawable.ic_save, t(R.string.free_in_android), Meter.size(l.free)) } }

@Composable fun modeName(m: String) = when (m) { "wifi" -> "Wi-Fi"; "mobile" -> t(R.string.mobile); "cable" -> t(R.string.cable); "off" -> t(R.string.offline); else -> t(R.string.as_android) }

// ---- performance ----
@Composable fun SpeedPage(d: Device, back: () -> Unit) { val l = LocalLive.current; val past = l.past[d.id] ?: emptyList(); val m = past.lastOrNull(); val on = l.on(d.id)
    Page(t(R.string.performance), back, d.name) { p -> Column(p) {
        Group(t(R.string.performance_and_power), note = t(R.string.performance_mode_note)) {
            choice(R.drawable.ic_bolt, t(R.string.performance_mode), listOf("balanced" to l.t(R.string.perf_balanced), "performance" to l.t(R.string.perf_performance), "saver" to l.t(R.string.perf_saver)), d.conf[Settings.PERF]) { l.set(d.id, Settings.PERF, it) }
            choice(R.drawable.ic_speed, t(R.string.refresh_rate), listOf("auto" to l.t(R.string.auto), "60" to "60 Hz", "90" to "90 Hz", "120" to "120 Hz"), d.conf[Settings.REFRESH]) { l.set(d.id, Settings.REFRESH, it) }
            switch(R.drawable.ic_visibility, t(R.string.overlay_on_harmonyos), t(R.string.fps_cpu_memory_temperature_power), d.conf.on(Settings.OVERLAY)) { l.set(d.id, Settings.OVERLAY, if (it) "1" else "0") }
        }
        if (!on || m == null) Nothing(R.drawable.ic_speed, t(R.string.nothing_to_measure), t(R.string.the_curves_appear_while_harmonyos))
        else { val s = MaterialTheme.colorScheme
            Curve(t(R.string.frame_rate_device), "${m.fps.toInt()} FPS", past.map { it.fps }, 60f, s.primary); Curve("CPU", "${m.cpu.toInt()}%", past.map { it.cpu }, 100f, s.primary); Curve(t(R.string.memory), Meter.size(m.memory), past.map { it.memory / 1048576f }, 1024f, s.tertiary); Curve(t(R.string.network_device), "↓${Meter.size(m.down)}/s ↑${Meter.size(m.up)}/s", past.map { (it.down + it.up) / 1024f }, 100f, s.primary)
            Group(note = t(R.string.drag_it_with_a_finger)) { if (m.chip > 0) info(R.drawable.ic_thermostat, t(R.string.soc_temperature), "${m.chip.toInt()} ℃"); info(R.drawable.ic_thermostat, t(R.string.battery_temperature), "${"%.1f".format(m.heat)} ℃"); info(R.drawable.ic_bolt, t(R.string.power_android_included), if (m.fed) t(R.string.not_measurable_while_plugged_in) else if (m.watts > 0) "${"%.1f".format(m.watts)} W" else "…"); info(R.drawable.ic_memory, t(R.string.memory_left_for_android), Meter.size(m.free)); info(R.drawable.ic_apps, t(R.string.programs), "${m.programs}") } }
    } } }
@Composable private fun Curve(title: String, now: String, v: List<Float>, least: Float, colour: Color) = Surface(Modifier.fillMaxWidth(), RoundedCornerShape(22.dp), MaterialTheme.colorScheme.surfaceBright) { Column(Modifier.padding(18.dp)) {
    Row(verticalAlignment = Alignment.Bottom) { Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(now, style = MaterialTheme.typography.titleLargeEmphasized, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold) }
    val grid = MaterialTheme.colorScheme.outlineVariant; Canvas(Modifier.padding(top = 12.dp).fillMaxWidth().height(72.dp)) { val most = maxOf(least, (v.maxOrNull() ?: 0f) * 1.1f); val n = 89; for (k in 0..2) drawLine(grid, Offset(0f, size.height * k / 2), Offset(size.width, size.height * k / 2), 1f); if (v.size > 1) { val line = Path(); v.forEachIndexed { i, x -> val px = size.width * (n - (v.size - 1 - i)) / n; val py = size.height * (1 - x / most); if (i == 0) line.moveTo(px, py) else line.lineTo(px, py) }
        val area = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(size.width * (n - v.size + 1) / n, size.height); close() }; drawPath(area, Brush.verticalGradient(listOf(colour.copy(alpha = .24f), colour.copy(alpha = .0f)))); drawPath(line, colour, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)) } } } }
