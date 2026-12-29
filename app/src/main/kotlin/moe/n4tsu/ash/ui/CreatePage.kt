package moe.n4tsu.ash.ui

import android.Manifest
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.unit.*
import moe.n4tsu.ash.*
import moe.n4tsu.ash.R
import moe.n4tsu.ash.Job
import droidmony.*
import droidmony.Settings
import kotlinx.coroutines.*

/** A new container, on pages of its own, one question on each: where its system comes from, which one, what it is called, and at last whether all is right. `from`: a container to copy; `preselected`: a local firmware zip chosen beforehand. */
@Composable fun CreatePage(from: Device?, preselected: LocalZip? = null, back: () -> Unit, made: (Job) -> Unit) {
    val l = LocalLive.current; val c = LocalContext.current; val home = androidx.activity.compose.LocalActivity.current as? Home; val scope = rememberCoroutineScope()
    val leave = rememberLeave()
    var way by rememberSaveable { mutableStateOf(when { preselected != null -> "file"; from != null -> "share"; else -> "net" }) }
    var offer by rememberSaveable { mutableStateOf(Firmware.offers.first().id) }
    var url by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    var src by rememberSaveable { mutableStateOf(from?.id ?: l.devices.firstOrNull()?.id ?: "") }
    var data by rememberSaveable { mutableStateOf(from != null) }
    var keepZip by rememberSaveable { mutableStateOf(Store.app(c).on(Settings.KEEP_ZIP)) }
    var file by remember { mutableStateOf(preselected?.toFirm()) }
    var pickedLocal by remember { mutableStateOf(preselected) }
    var wrong by remember { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    var mobile by remember { mutableStateOf(false) }

    // 自动扫描本地固件 zip（并在权限变化或用户手动刷新时重新扫描）
    var scan by remember { mutableStateOf<ScanResult?>(null) }
    var scanning by remember { mutableStateOf(true) }
    fun rescan() {
        scanning = true
        scope.launch {
            val res = withContext(Dispatchers.IO) { LocalPackages.scan(c, autoMigrate = Store.app(c).on(Settings.AUTO_MIGRATE)) }
            scan = res
            scanning = false
            // 若当前已选文件刚被自动迁移，同步刷新其引用路径
            pickedLocal?.let { cur ->
                val fresh = res.packages.firstOrNull { it.size == cur.size && it.pack.model == cur.pack.model && it.pack.code == cur.pack.code }
                if (fresh != null) { pickedLocal = fresh; file = fresh.toFirm() }
            }
        }
    }
    LaunchedEffect(leave.files) { rescan() }

    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? ->
        if (u != null) {
            LocalPackages.rememberUri(c, u)
            reading = true; wrong = null; file = null; pickedLocal = null
            scope.launch {
                try {
                    val parsed = withContext(Dispatchers.IO) {
                        val f = Firm(Installer.name(c, u), uri = u)
                        val pack = f.source(c, { false }) {}.use { Firmware.look(it) }
                        Firm(f.name, uri = u, pack = pack)
                    }
                    file = parsed
                    pickedLocal = LocalZip(u.toString(), parsed.name, parsed.pack!!, parsed.pack.packed, System.currentTimeMillis(), uri = u, location = "SAF", inShared = false)
                    rescan()
                } catch (e: Exception) {
                    wrong = e.message ?: "$e"
                }
                reading = false
            }
        }
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u: Uri? ->
        if (u != null) { LocalPackages.rememberUri(c, u); rescan() }
    }

    val net = Firmware.offers.firstOrNull { it.id == offer }; val source = l.device(src)
    val localPackages = scan?.packages ?: emptyList()
    val netHit = remember(localPackages, net, url) { LocalPackages.findMatch(localPackages, net, url.ifBlank { null }) }
    val partialHave by produceState(0L, net, url, scan) {
        value = withContext(Dispatchers.IO) { LocalPackages.partialBytes(net?.url ?: url.ifBlank { null }, net) }
    }

    // what the choice comes to: the kind, a name to offer, the room it takes while it is made and afterwards; null: something is still missing
    val pc = when (way) { "net" -> net?.kind == "pc"; "file" -> file?.pack?.offer?.kind == "pc"; else -> source?.pc == true }
    val hint = when (way) { "net" -> net?.name ?: "HarmonyOS"; "file" -> file?.pack?.let { it.offer?.name ?: it.model.substringBefore(';') }?.ifEmpty { null } ?: "HarmonyOS"; else -> if (data) l.t(R.string.copy_of, source?.name) else source?.conf?.get(Fleet.MODEL)?.ifEmpty { null } ?: "HarmonyOS" }.let { h -> var n = h; var i = 2; while (l.devices.any { it.name == n }) n = "$h ${i++}"; n }
    val size by produceState(0L, way, src, data) { value = if (way == "share" && data) withContext(Dispatchers.IO) { Installer.size(c, java.io.File(Store.root(c, src), "data")) } else 0L }
    val baseRoom = if (way == "share") (size + (400L shl 20)) to (size + (100L shl 20)) else if (way == "net" && net == null) Firmware.room("pc") else if (way == "file" && file == null) null else Firmware.room(if (pc) "pc" else "phone")
    val zipExtra = if (way == "net" && keepZip && netHit == null) ((net?.size ?: 12_000_000_000L) - partialHave).coerceAtLeast(0L) else 0L
    val zipKept = if (way == "net" && keepZip && netHit == null) (net?.size ?: 12_000_000_000L) else 0L
    val room = baseRoom?.let { (it.first + zipExtra) to (it.second + zipKept) }
    val enough = room == null || l.free == 0L || l.free > room.first
    val enoughWithoutKeep = baseRoom == null || l.free == 0L || l.free > baseRoom.first
    val ready = enough && when (way) { "net" -> net != null || NetSource.good(url); "file" -> file != null; else -> source != null && !(data && l.on(src)) }
    fun go() {
        val n = name.trim().ifEmpty { hint }
        if (way != "share") home?.ask(Manifest.permission.POST_NOTIFICATIONS)
        made(when {
            way == "net" && netHit != null -> Installer.install(c, netHit.toFirm(), n, netHit.pack.offer?.kind ?: (net?.kind ?: "phone"), l.say)
            way == "net" -> Installer.install(c, Firm(n, url = net?.url ?: url), n, net?.kind ?: "phone", l.say, keepZip = keepZip)
            way == "file" -> Installer.install(c, file!!, n, file!!.pack?.offer?.kind ?: "phone", l.say)
            else -> Installer.create(c, source!!, n, data, l.say)
        })
    }
    if (mobile) Sure(t(R.string.download_over_mobile_data), t(R.string.about_will_be_used_wi, net?.let { Meter.size(it.size) } ?: "7–12 GB"), t(R.string.download), close = { mobile = false }) { go() }

    // one question at a time
    val steps = if (way == "share") listOf("way", "source", "contents", "name", "check") else listOf("way", way, "name", "check")
    var step by rememberSaveable { mutableIntStateOf(when { preselected != null -> 2; from != null -> 2; else -> 0 }) }
    val at = steps[step.coerceIn(steps.indices)]
    val before = { if (step > 0) step-- else back() }; BackHandler(step > 0) { step-- }; val keyboard = LocalSoftwareKeyboardController.current
    val next = when (at) { "net" -> net != null || NetSource.good(url); "file" -> file != null; "source" -> source != null; "contents" -> !(data && l.on(src)); "check" -> ready; else -> true }
    fun forward() { keyboard?.hide(); if (at != "check") step++ else { val m = c.getSystemService(android.net.ConnectivityManager::class.java); if (way == "net" && netHit == null && m.isActiveNetworkMetered) mobile = true else go() } }

    fun useLocalDirectly(item: LocalZip, jumpToName: Boolean = false) {
        pickedLocal = item; file = item.toFirm(); wrong = null; way = "file"
        step = if (jumpToName) 2 else 1
    }

    Steps(step, steps.size, { back() }, if (step > 0) ({ before() }) else null, next = { h -> Onward(if (at != "check") t(R.string.next) else if (!enough) t(R.string.not_enough_space) else t(R.string.create), h, if (at == "check" && enough) (if (way == "net" && netHit == null) R.drawable.ic_download else R.drawable.ic_add) else null, next) { forward() } }) { i ->
        when (steps[i.coerceIn(steps.indices)]) {
            "way" -> Question(R.drawable.ic_layers, t(R.string.where_does_the_system_come), t(R.string.a_container_is_one_harmonyos)) {
                if (localPackages.isNotEmpty()) {
                    val first = localPackages.first()
                    val summary = localPackages.take(2).joinToString(" · ") { "${it.title} (${it.version})" }
                    val extra = if ((scan?.migrated ?: 0) > 0) "\n" + t(R.string.auto_migrated_count, scan!!.migrated, LocalPackages.SHARED_LABEL) else ""
                    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(32.dp), MaterialTheme.colorScheme.primaryContainer) {
                        Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
                            Head(t(R.string.local_packages_detected_title, localPackages.size), summary + extra, { Art(R.drawable.ic_check_circle, 48.dp, true) })
                            Button({ if (localPackages.size == 1) useLocalDirectly(first, jumpToName = true) else { way = "file"; step = 1 } }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                                Sign(R.drawable.ic_folder); Spacer(Modifier.width(8.dp)); Text(if (localPackages.size == 1) t(R.string.use_local_package_skip_dl) else t(R.string.view_found_local_packages))
                            }
                        }
                    }
                }
                Group {
                    pick(R.drawable.ic_download, l.t(R.string.download_from_huawei), l.t(R.string.the_official_package_from_huaweis), way == "net") { way = "net" }
                    val fileSub = when {
                        localPackages.isNotEmpty() -> l.t(R.string.local_packages_detected_sub, localPackages.size)
                        scanning -> l.t(R.string.scanning_local_packages)
                        else -> l.t(R.string.choose_its_zip_file)
                    }
                    pick(R.drawable.ic_upload_file, l.t(R.string.a_saved_firmware), fileSub, way == "file") { way = "file" }
                    if (l.devices.isNotEmpty()) pick(R.drawable.ic_content_copy, l.t(R.string.from_a_container), l.t(R.string.shares_its_system_or_copies), way == "share") { way = "share" }
                }
            }
            "net" -> Question(R.drawable.ic_download, t(R.string.which_harmonyos), t(R.string.a_phones_fits_this_screen)) {
                Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(12.dp)) { for (o in Firmware.offers) OfferCard(o, o.id == offer, Modifier.weight(1f).fillMaxHeight()) { offer = o.id } }
                if (netHit != null) {
                    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(32.dp), MaterialTheme.colorScheme.primaryContainer) {
                        Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
                            Head(t(R.string.local_match_found_title), "${netHit.location}/${netHit.name} · ${Meter.size(netHit.size)}", { Art(R.drawable.ic_check_circle, 48.dp, true) })
                            Button({ useLocalDirectly(netHit, jumpToName = true) }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                                Sign(R.drawable.ic_folder); Spacer(Modifier.width(8.dp)); Text(t(R.string.use_local_package_skip_dl))
                            }
                        }
                    }
                }
                Group { pick(R.drawable.ic_lan, l.t(R.string.another_address), l.t(R.string.a_full_package_on_a), net == null) { offer = "" } }
                if (net == null) { val bad = url.isNotEmpty() && !NetSource.good(url); OutlinedTextField(url, { url = it.trim() }, Modifier.fillMaxWidth(), label = { Text("URL") }, placeholder = { Text("https://…/update_full_base.zip") }, isError = bad, supportingText = if (bad) { { Text(t(R.string.only_addresses_of_huaweis_servers)) } } else null, shape = MaterialTheme.shapes.large, maxLines = 4) }
                if (netHit == null) {
                    val resumeHint = if (partialHave > 0L) "\n" + l.t(R.string.resume_from_cached_part, Meter.size(partialHave)) else ""
                    Group {
                        switch(R.drawable.ic_save, l.t(R.string.keep_downloaded_zip), l.t(R.string.keep_downloaded_zip_note, LocalPackages.SHARED_LABEL) + resumeHint, keepZip) {
                            keepZip = it
                            Store.app(c, Settings.KEEP_ZIP, if (it) "1" else "0")
                        }
                    }
                }
            }
            "file" -> Question(R.drawable.ic_upload_file, t(R.string.choose_the_zip), t(R.string.the_full_package_update_full)) {
                val f = file
                if (scanning) {
                    Notice(R.drawable.ic_search, t(R.string.scanning_local_packages))
                }
                if (localPackages.isNotEmpty()) {
                    Group(t(R.string.auto_found_packages_heading, localPackages.size)) {
                        for (item in localPackages) {
                            val selected = pickedLocal?.id == item.id || (f?.file != null && f.file == item.file) || (f?.uri != null && f.uri == item.uri)
                            val loc = if (item.inShared) l.t(R.string.in_shared_cache_badge) else l.t(R.string.external_location_badge, item.location)
                            pick(if (item.pc) R.drawable.ic_laptop_mac else R.drawable.ic_phone_android, item.title, "${item.version} · ${Meter.size(item.size)} · $loc", selected) {
                                pickedLocal = item; file = item.toFirm(); wrong = null
                            }
                        }
                    }
                    val cur = pickedLocal
                    if (cur != null && !cur.inShared) {
                        FilledTonalButton({
                            val j = Installer.migrate(c, cur, l.say) { moved -> pickedLocal = moved; file = moved.toFirm(); rescan() }
                            made(j)
                        }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                            Sign(R.drawable.ic_save); Spacer(Modifier.width(8.dp)); Text(t(R.string.migrate_selected_to_shared, LocalPackages.SHARED_LABEL))
                        }
                    }
                }
                if (!leave.files) {
                    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(28.dp), MaterialTheme.colorScheme.secondaryContainer) {
                        Column(Modifier.padding(18.dp), Arrangement.spacedBy(10.dp)) {
                            Head(t(R.string.all_files_access), t(R.string.all_files_access_banner), { Art(R.drawable.ic_search, 44.dp) })
                            Button({ Limits.openAllFiles(c) }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                                Text(t(R.string.grant_all_files_access))
                            }
                        }
                    }
                }
                Card({ if (!reading) choose.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(36.dp), colors = if (f != null) CardDefaults.cardColors(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer) else CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceBright)) {
                    Box(Modifier.padding(24.dp)) {
                        Head(if (reading) t(R.string.reading) else if (f != null) hint0(f.pack!!) else t(R.string.tap_to_choose), if (f != null) "${f.pack!!.offer?.version ?: f.pack.version} · ${Meter.size(f.pack.packed)}\n${f.name}" else t(R.string.choose_zip_manually), { if (reading) Busy(64.dp) else if (f != null) Face(pc, true) else Art(R.drawable.ic_folder, 64.dp) })
                    }
                }
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ rescan() }, enabled = !scanning, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) {
                        Sign(R.drawable.ic_refresh); Spacer(Modifier.width(6.dp)); Text(t(R.string.rescan_packages))
                    }
                    FilledTonalButton({ pickFolder.launch(null) }, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) {
                        Sign(R.drawable.ic_folder); Spacer(Modifier.width(6.dp)); Text(t(R.string.add_scan_folder))
                    }
                }
                wrong?.let { Notice(R.drawable.ic_error, it, true) }
            }
            "source" -> Question(R.drawable.ic_layers, t(R.string.which_container), t(R.string.the_new_one_uses_its)) { Group { for (d in l.devices) { pick(if (d.pc) R.drawable.ic_laptop_mac else R.drawable.ic_phone_android, d.name, ("HarmonyOS " + d.conf[Fleet.VERSION]).trim(), d.id == src) { src = d.id } } } }
            "contents" -> Question(R.drawable.ic_content_copy, t(R.string.what_to_copy), t(R.string.from, source?.name)) { Group { pick(R.drawable.ic_add, l.t(R.string.system_only), l.t(R.string.starts_with_the_setup_guide), !data) { data = false }; pick(R.drawable.ic_content_copy, l.t(R.string.with_apps_and_data), l.t(R.string.as_it_is_now_with), data) { data = true } }
                if (data && l.on(src)) Notice(R.drawable.ic_warning, t(R.string.switch_off_first, source?.name), true) }
            "name" -> Question(if (pc) R.drawable.ic_laptop_mac else R.drawable.ic_phone_android, t(R.string.what_is_it_called), t(R.string.can_be_changed_at_any)) { OutlinedTextField(name, { name = it.take(40) }, Modifier.fillMaxWidth(), placeholder = { Text(hint, style = MaterialTheme.typography.titleLarge) }, textStyle = MaterialTheme.typography.titleLarge, singleLine = true, shape = MaterialTheme.shapes.large, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Next), keyboardActions = androidx.compose.foundation.text.KeyboardActions { forward() }) }
            else -> Question(R.drawable.ic_check_circle, t(R.string.create_it_like_this), if (way == "net" && netHit == null) t(R.string.the_download_goes_on_with) else t(R.string.a_moment_and_it_is)) {
                Group {
                    info(R.drawable.ic_sell, l.t(R.string.name), name.trim().ifEmpty { hint })
                    info(R.drawable.ic_layers, l.t(R.string.system), when (way) { "net" -> net?.let { "${it.name}\n${it.version}" } ?: l.t(R.string.from_an_address); "file" -> file?.pack?.let { hint0(it) + "\n" + (it.offer?.version ?: it.version) } ?: ""; else -> source?.name ?: "" })
                    if (way == "net") {
                        info(R.drawable.ic_download, l.t(R.string.download), if (netHit != null) l.t(R.string.reusing_local_short) else net?.let { Meter.size(it.size) } ?: "—")
                        if (keepZip && netHit == null) info(R.drawable.ic_save, l.t(R.string.save_zip_to), LocalPackages.SHARED_LABEL)
                    }
                    if (way == "file" && pickedLocal != null) info(R.drawable.ic_folder, l.t(R.string.package_location), pickedLocal!!.location)
                    if (way == "share") info(R.drawable.ic_content_copy, l.t(R.string.copied), if (data) l.t(R.string.with_apps_and_data) else l.t(R.string.system_only))
                }
                if (room != null) Room(room, l.free, enough)
                if (!enough && way == "net" && keepZip && enoughWithoutKeep) {
                    FilledTonalButton({ keepZip = false; Store.app(c, Settings.KEEP_ZIP, "0") }, modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                        Text(t(R.string.turn_off_keep_zip_for_space))
                    }
                }
            }
        }
    }
}
private fun hint0(p: Pack) = p.offer?.name ?: p.model.substringBefore(';').ifEmpty { "HarmonyOS" }
@Composable fun Notice(icon: Int, text: String, bad: Boolean = false) = Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, if (bad) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer) { Row(Modifier.padding(16.dp, 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Sign(icon); Text(text, style = MaterialTheme.typography.bodyMedium) } }

@Composable private fun OfferCard(o: Offer, on: Boolean, modifier: Modifier, pick: () -> Unit) { val m = MaterialTheme.motionScheme; val s = MaterialTheme.colorScheme
    val back by animateColorAsState(if (on) s.primaryContainer else s.surfaceBright, m.defaultEffectsSpec(), label = "offer"); val round by androidx.compose.animation.core.animateDpAsState(if (on) 40.dp else 24.dp, m.fastSpatialSpec(), label = "offer")
    Card(pick, modifier, shape = RoundedCornerShape(round.coerceAtLeast(0.dp)), colors = CardDefaults.cardColors(back, if (on) s.onPrimaryContainer else s.onSurface)) { Column(Modifier.padding(20.dp), Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) { Face(o.kind == "pc", on, 64.dp); RadioButton(on, null) }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { Text(o.name, style = MaterialTheme.typography.titleLargeEmphasized); Text(o.version, style = MaterialTheme.typography.bodyMedium); Text(Meter.size(o.size), style = MaterialTheme.typography.bodyMedium) } } } }

/** Free space, and what of it goes. */
@Composable private fun Room(room: Pair<Long, Long>, free: Long, enough: Boolean) = Surface(Modifier.fillMaxWidth(), RoundedCornerShape(28.dp), if (enough) MaterialTheme.colorScheme.surfaceBright else MaterialTheme.colorScheme.errorContainer) { Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) { Sign(R.drawable.ic_storage); Spacer(Modifier.width(12.dp)); Text(if (enough) t(R.string.space) else t(R.string.not_enough_space), Modifier.weight(1f), style = MaterialTheme.typography.titleMediumEmphasized); Text(t(R.string.free, Meter.size(free)), style = MaterialTheme.typography.bodyMedium) }
    LinearProgressIndicator({ if (free <= 0) 0f else (room.first.toFloat() / free).coerceIn(0f, 1f) }, Modifier.fillMaxWidth().height(8.dp), if (enough) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
    Text(t(R.string.while_it_is_made_about, Meter.size(room.first), Meter.size(room.second)), style = MaterialTheme.typography.bodyMedium) } }

/** A container on its way: how far, how fast, which step. */
@Composable fun JobPage(j: Job, back: () -> Unit, open: (String) -> Unit) { val l = LocalLive.current; val power = rememberPower(); var stop by remember { mutableStateOf(false) }; val s = MaterialTheme.colorScheme; val bad = j.error != null; val h = ButtonDefaults.MediumContainerHeight; val scope = rememberCoroutineScope()
    if (stop) Sure(t(R.string.stop), t(R.string.what_has_been_made_so), t(R.string.stop_create), true, { stop = false }) { j.stop = true }
    LaunchedEffect(j.done) { if (j.done) l.look() }
    Page(j.title, back, if (j.big) (if (j.device != null) t(R.string.creating_the_container) else t(R.string.migrate_to_shared_step)) else null) { p -> Column(p) {
        val fore = if (bad) s.onErrorContainer else s.onPrimaryContainer
        Surface(Modifier.fillMaxWidth(), RoundedCornerShape(36.dp), if (bad) s.errorContainer else s.primaryContainer) { Column(Modifier.padding(24.dp).fillMaxWidth(), Arrangement.spacedBy(20.dp)) {
            if (j.running) Row(verticalAlignment = Alignment.CenterVertically) { Ring(j.whole, 112.dp); Spacer(Modifier.width(24.dp)); Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) { Text(if (j.waiting) t(R.string.waiting_for_the_network) else jobLeft(j) ?: jobLine(j), style = MaterialTheme.typography.headlineSmallEmphasized); if (j.speed > 0) Text("${Meter.size(j.speed)}/s", style = MaterialTheme.typography.bodyLarge) } }
            else Head(if (j.done) t(R.string.ready) else if (j.error == "stopped") t(R.string.stopped) else t(R.string.could_not_be_created), if (j.error == "stopped") "" else j.error ?: if (j.device != null) t(R.string.can_be_started_now) else j.detail, { if (bad) Sign(R.drawable.ic_error, modifier = Modifier.size(48.dp)) else Face(j.pc, true) })
            if (j.running) StepList(j.steps, j.step) { if (it == j.step) j.detail.ifEmpty { null } else null }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { val d = j.device?.let { l.device(it) }
                if (j.running) FilledTonalButton({ stop = true }, modifier = Modifier.weight(1f).heightIn(h), enabled = !j.stop, shapes = ButtonDefaults.shapesFor(h)) { Sign(R.drawable.ic_close); Spacer(Modifier.width(8.dp)); Text(if (j.stop) t(R.string.stopping) else t(R.string.stop_2)) }
                else if (j.done && d != null) { Button({ power.start(d.id) }, modifier = Modifier.weight(1f).heightIn(h), shapes = ButtonDefaults.shapesFor(h)) { Sign(R.drawable.ic_play_arrow); Spacer(Modifier.width(8.dp)); Text(t(R.string.start)) }; FilledTonalButton({ open("device/${d.id}") }, modifier = Modifier.heightIn(h), shapes = ButtonDefaults.shapesFor(h)) { Text(t(R.string.open)) } }
                else { j.again?.takeIf { bad }?.let { a -> Button({ Installer.jobs.remove(j); val n = a(); open("job/${n.number}") }, modifier = Modifier.weight(1f).heightIn(h), shapes = ButtonDefaults.shapesFor(h)) { Sign(R.drawable.ic_refresh); Spacer(Modifier.width(8.dp)); Text(t(R.string.try_again)) } }; FilledTonalButton({ Installer.jobs.remove(j); back() }, modifier = Modifier.heightIn(h), shapes = ButtonDefaults.shapesFor(h)) { Text(t(R.string.close)) } } }
        } }
        if (j.running && j.big) Notice(R.drawable.ic_info, t(R.string.goes_on_with_the_screen))
        if (j.log.isNotEmpty()) Group(t(R.string.log)) { for (x in j.log.takeLast(20)) info(null, x, "") }
    } } }
