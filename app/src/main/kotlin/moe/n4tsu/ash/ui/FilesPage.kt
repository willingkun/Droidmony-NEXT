package moe.n4tsu.ash.ui

import androidx.activity.compose.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import moe.n4tsu.ash.*
import moe.n4tsu.ash.R
import droidmony.*
import droidmony.State
import kotlinx.coroutines.*
import java.io.IOException

@Composable fun FilesPage(d: Device, back: () -> Unit) { val l = LocalLive.current; val c = LocalContext.current; val scope = rememberCoroutineScope(); val tree = remember(d.id) { Tree(c, d.id) }; var path by rememberSaveable { mutableStateOf("") }; var file by rememberSaveable { mutableStateOf<String?>(null) }; var round by remember { mutableIntStateOf(0) }; val bar = remember { SnackbarHostState() }
    val leave = rememberLeave(); var syncing by remember { mutableStateOf(false) }; val shareOn = d.conf.on(Settings.SHARE_FILES)
    val phonePath = remember(d.id, d.name) { SharedFiles.displayPath(c, d.id, d.name) }
    val files by produceState<Result<List<Tree.Entry>>?>(null, path, round) { value = withContext(Dispatchers.IO) { runCatching { tree.list(path) } } }
    val up = { path = path.substringBeforeLast('/', "") }; BackHandler(path.isNotEmpty() && file == null) { up() }
    val put = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) scope.launch { val n = c.contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }?.substringAfterLast('/') ?: "file"
        val r = withContext(Dispatchers.IO) { runCatching { tree.write(if (path.isEmpty()) n else "$path/$n") { o -> (c.contentResolver.openInputStream(u) ?: throw IOException(n)).use { it.copyTo(o) } } } }; round++; bar.showSnackbar(r.exceptionOrNull()?.message ?: l.t(R.string.added_files, n)) } }
    file?.let { f -> Editor(d, tree, f, { file = null; round++ }); return }
    Page(t(R.string.files), back, "/$path", actions = { IconButton({ put.launch(arrayOf("*/*")) }, shapes = IconButtonDefaults.shapes()) { Sign(R.drawable.ic_upload_file, t(R.string.add_a_file_to_this)) } }, bottom = { SnackbarHost(bar, Modifier.navigationBarsPadding()) }) { p ->
        val r = files; LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, p.calculateTopPadding() + 8.dp, 16.dp, p.calculateBottomPadding() + 16.dp), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            if (path.isEmpty()) item("share-card") {
                Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), androidx.compose.foundation.shape.RoundedCornerShape(28.dp), MaterialTheme.colorScheme.surfaceBright) {
                    Column(Modifier.padding(18.dp), Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Sign(R.drawable.ic_folder, tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
                                Text(t(R.string.share_files_title), style = MaterialTheme.typography.titleMedium)
                                Text(t(R.string.share_files_path_note, phonePath), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Switch(checked = shareOn, onCheckedChange = { on ->
                                l.set(d.id, Settings.SHARE_FILES, if (on) "1" else "0")
                                if (on && leave.files && !syncing) {
                                    syncing = true
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) { SharedFiles.syncNow(c, d.id, d.name) }
                                        syncing = false
                                        bar.showSnackbar(res.error ?: l.t(R.string.share_files_synced, res.totalFiles, res.phonePath))
                                    }
                                }
                            })
                        }
                        if (!leave.files) {
                            Text(t(R.string.share_files_need_permission), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton({ Limits.openAllFiles(c) }, shapes = ButtonDefaults.shapes()) { Text(t(R.string.grant_all_files_access)) }
                            }
                        } else if (shareOn) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                FilledTonalButton(
                                    onClick = {
                                        if (!syncing) {
                                            syncing = true
                                            scope.launch {
                                                val res = withContext(Dispatchers.IO) { SharedFiles.syncNow(c, d.id, d.name) }
                                                syncing = false; round++
                                                bar.showSnackbar(res.error ?: l.t(R.string.share_files_synced, res.totalFiles, res.phonePath))
                                            }
                                        }
                                    },
                                    enabled = !syncing,
                                    shapes = ButtonDefaults.shapes(),
                                ) {
                                    if (syncing) Busy(16.dp) else Sign(R.drawable.ic_refresh)
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (syncing) t(R.string.share_files_syncing) else t(R.string.share_files_sync_now))
                                }
                            }
                        }
                    }
                }
            }
            val e = r?.getOrNull() ?: emptyList(); val n = e.size + 1; val off = if (path.isEmpty()) 0 else 1
            if (path.isNotEmpty()) item("..") { Entry("..", R.drawable.ic_arrow_upward, "/" + path.substringBeforeLast('/', ""), 0, n) { up() } }
            if (r == null) item { Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { Busy(36.dp) } } else r.exceptionOrNull()?.let { x -> item { Nothing(R.drawable.ic_lock, t(R.string.not_readable), x.message ?: "") } }
            items(e.size, { e[it].name }) { i -> val f = e[i]; Entry(f.name, if (f.folder) R.drawable.ic_folder else R.drawable.ic_draft, (if (f.folder) "" else Meter.size(f.size) + " · ") + (f.link?.let { "→ $it" } ?: java.text.DateFormat.getDateInstance().format(f.time)), i + off, e.size + off) { if (f.folder) path = f.path else file = f.path } } } } }
@Composable private fun Entry(name: String, icon: Int, below: String, i: Int, n: Int, open: () -> Unit) = SegmentedListItem(open, ListItemDefaults.segmentedShapes(i, maxOf(n, i + 1)), colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright), leadingContent = { Sign(icon, tint = MaterialTheme.colorScheme.primary) }, supportingContent = { Text(below, maxLines = 1) }) { Text(name) }

@Composable private fun Editor(d: Device, tree: Tree, path: String, close: () -> Unit) { val l = LocalLive.current; val c = LocalContext.current; val scope = rememberCoroutineScope(); val most = 400000; val bar = remember { SnackbarHostState() }; var again by remember { mutableIntStateOf(0) }; var gone by remember { mutableStateOf(false) }; var leave by remember { mutableStateOf(false) }; var menu by remember { mutableStateOf(false) }
    val was by produceState<Result<String?>?>(null, path, again) { value = withContext(Dispatchers.IO) { runCatching { val f = tree.real(path); if (f.length() > most) null else { val b = f.readBytes(); if (b.any { it == 0.toByte() }) null else { val s = String(b); if (s.toByteArray().contentEquals(b)) s else null } } } } }
    var text by remember { mutableStateOf<String?>(null) }; LaunchedEffect(was) { text = was?.getOrNull() }; val changed = text != null && text != was?.getOrNull(); val kept = remember(again) { runCatching { tree.backup(path) != null }.getOrDefault(false) }; val shared = remember(again) { runCatching { tree.shared(path) }.getOrDefault(false) }; val users = Fleet.users(d.id, l.devices).size
    val out = { if (changed) leave = true else close() }; BackHandler { out() }
    if (leave) Sure(t(R.string.discard_the_changes), "/$path", t(R.string.discard), true, { leave = false }) { close() }
    if (gone) Sure(t(R.string.delete_files, path.substringAfterLast('/')), "/$path", t(R.string.delete_device), true, { gone = false }) { scope.launch { val r = withContext(Dispatchers.IO) { runCatching { tree.delete(path) } }; r.exceptionOrNull()?.let { bar.showSnackbar(it.message ?: "$it") } ?: close() } }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u -> if (u != null) scope.launch { val r = withContext(Dispatchers.IO) { runCatching { c.contentResolver.openOutputStream(u, "wt")!!.use { o -> tree.real(path).inputStream().use { it.copyTo(o) } } } }; bar.showSnackbar(r.exceptionOrNull()?.message ?: l.t(R.string.saved)) } }
    Page(path.substringAfterLast('/'), out, "/$path", actions = { if (changed) FilledIconButton({ scope.launch { val t = text!!; val r = withContext(Dispatchers.IO) { runCatching { tree.write(path) { it.write(t.toByteArray()) } } }; if (r.isSuccess) again++; bar.showSnackbar(r.exceptionOrNull()?.message ?: l.t(R.string.saved_most_files_are_read)) } }, shapes = IconButtonDefaults.shapes()) { Sign(R.drawable.ic_save, t(R.string.save)) }
        IconButton({ menu = true }, shapes = IconButtonDefaults.shapes()) { Sign(R.drawable.ic_more_vert, t(R.string.more)) }
        DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.large) { DropdownMenuItem({ Text(t(R.string.save_to_android)) }, { menu = false; save.launch(path.substringAfterLast('/')) }, leadingIcon = { Sign(R.drawable.ic_download) }); DropdownMenuItem({ Text(t(R.string.back_to_the_original)) }, { menu = false; scope.launch { val r = withContext(Dispatchers.IO) { runCatching { tree.restore(path) } }; again++; bar.showSnackbar(r.exceptionOrNull()?.message ?: l.t(R.string.restored)) } }, leadingIcon = { Sign(R.drawable.ic_restart_alt) }, enabled = kept); DropdownMenuItem({ Text(t(R.string.delete_device)) }, { menu = false; gone = true }, leadingIcon = { Sign(R.drawable.ic_delete) }, enabled = !shared) } }, bottom = { SnackbarHost(bar, Modifier.navigationBarsPadding().imePadding()) }) { p ->
        Column(Modifier.fillMaxSize().padding(top = p.calculateTopPadding()).imePadding().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            val note = if (shared) t(R.string.shared_with_another_container_saving, d.name) else if (users > 0 && !path.startsWith("data/")) LocalLive.current.say.count(R.plurals.other_containers_use_the_system, users, d.name) else null
            if (note != null) Surface(Modifier.fillMaxWidth(), MaterialTheme.shapes.large, MaterialTheme.colorScheme.secondaryContainer) { Row(Modifier.padding(16.dp, 12.dp), Arrangement.spacedBy(12.dp)) { Sign(R.drawable.ic_info); Text(note, style = MaterialTheme.typography.bodyMedium) } }
            val x = text; if (was == null) Busy(36.dp) else if (x == null) Nothing(R.drawable.ic_draft, t(R.string.not_a_text_to_edit), was?.exceptionOrNull()?.message ?: t(R.string.it_can_be_taken_out))
            else Surface(Modifier.weight(1f).fillMaxWidth(), MaterialTheme.shapes.extraLarge, MaterialTheme.colorScheme.surfaceContainerLowest) { BasicTextField(x, { text = it }, Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), textStyle = TextStyle(MaterialTheme.colorScheme.onSurface, 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 17.sp), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary)) }
            Spacer(Modifier.height(p.calculateBottomPadding())) } } }
