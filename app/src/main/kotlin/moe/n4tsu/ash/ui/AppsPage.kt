package moe.n4tsu.ash.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import moe.n4tsu.ash.*
import moe.n4tsu.ash.R
import droidmony.*
import kotlinx.coroutines.*
import java.io.File

/** 待确认安装的包批次来源（SAF Uri 列表或私有目录 File 列表）。 */
private sealed class PendingImport {
    data class FromUris(val uris: List<Uri>) : PendingImport()
    data class FromFiles(val files: List<File>) : PendingImport()
}

@Composable fun AppsPage(d: Device, back: () -> Unit) {
    val l = LocalLive.current; val c = LocalContext.current; val scope = rememberCoroutineScope(); val up = l.answers(d.id)
    var apps by remember { mutableStateOf<List<Installer.App>?>(null) }; var wrong by remember { mutableStateOf("") }; var again by remember { mutableIntStateOf(0) }; var find by remember { mutableStateOf("") }; var all by remember { mutableStateOf(false) }
    val done = Installer.jobs.count { it.device == d.id && it.done }; var say by remember { mutableStateOf<String?>(null) }; var gone by remember { mutableStateOf<String?>(null) }; val bar = remember { SnackbarHostState() }

    // 外部包导入菜单、导入目录选择对话框、局域网导入对话框与安装前确认预览状态
    var menuOpen by remember { mutableStateOf(false) }
    var dropOpen by remember { mutableStateOf(false) }
    var lanOpen by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingImport?>(null) }
    var previews by remember { mutableStateOf<List<Installer.PkgPreview>?>(null) }
    var grantAcls by remember { mutableStateOf(true) }

    LaunchedEffect(up, again, done) { if (up) { val r = withContext(Dispatchers.IO) { Installer.apps(c, d.id) }; apps = r.first; wrong = r.second } else apps = null }
    LaunchedEffect(say) { say?.let { bar.showSnackbar(it); say = null } }

    // 每当选中一批待装文件时，在 IO 线程流式解析预览信息
    LaunchedEffect(pending) {
        val target = pending ?: run { previews = null; return@LaunchedEffect }
        previews = null
        grantAcls = true
        previews = withContext(Dispatchers.IO) {
            when (target) {
                is PendingImport.FromUris -> Installer.previewUris(c, target.uris, l.say)
                is PendingImport.FromFiles -> Installer.previewFiles(c, target.files, l.say)
            }
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) pending = PendingImport.FromUris(uris)
    }
    val pickCa = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) scope.launch { say = try { val dn = withContext(Dispatchers.IO) { Installer.importCa(c, uri) }; l.t(R.string.ca_imported_restart, dn.take(80)) } catch (e: Exception) { e.message ?: "$e" } } }

    gone?.let { b ->
        Sure(t(R.string.uninstall), b, t(R.string.uninstall_apps), true, { gone = null }) {
            scope.launch { say = withContext(Dispatchers.IO) { Installer.uninstall(c, d.id, b) }.lines().lastOrNull(); again++ }
        }
    }

    if (dropOpen) {
        DropFolderDialog(
            deviceId = d.id,
            close = { dropOpen = false },
            proceed = { selected ->
                dropOpen = false
                if (selected.isNotEmpty()) pending = PendingImport.FromFiles(selected)
            },
        )
    }

    if (lanOpen) {
        LanImportDialog(
            deviceId = d.id,
            onCopied = { say = l.t(R.string.lan_import_copied) },
            close = { lanOpen = false },
            proceed = { selected ->
                lanOpen = false
                if (selected.isNotEmpty()) pending = PendingImport.FromFiles(selected)
            },
        )
    }

    pending?.let { target ->
        ConfirmInstallDialog(
            previews = previews,
            grantAcls = grantAcls,
            onGrantAclsChange = { grantAcls = it },
            keepSig = d.conf.on(Settings.KEEP_SIG),
            close = { pending = null },
            confirm = {
                val chosenAcls = grantAcls
                pending = null
                when (target) {
                    is PendingImport.FromUris -> Installer.hap(c, d.id, target.uris, l.say, grantAcls = chosenAcls, resign = !d.conf.on(Settings.KEEP_SIG))
                    is PendingImport.FromFiles -> Installer.hapFiles(c, d.id, target.files, l.say, grantAcls = chosenAcls, resign = !d.conf.on(Settings.KEEP_SIG))
                }
            },
        )
    }

    Page(
        t(R.string.apps), back, d.name,
        actions = { if (up) IconButton({ apps = null; again++ }, shapes = IconButtonDefaults.shapes()) { Sign(R.drawable.ic_refresh, t(R.string.refresh)) } },
        bottom = { SnackbarHost(bar, Modifier.navigationBarsPadding()) },
        fab = {
            if (up) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExtendedFloatingActionButton(
                        { Text(t(R.string.install_hap_apps)) },
                        { Sign(R.drawable.ic_upload_file, t(R.string.install_hap_apps)) },
                        { pick.launch(arrayOf("*/*")) },
                    )
                    Box {
                        SmallFloatingActionButton(
                            onClick = { menuOpen = true },
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Sign(R.drawable.ic_more_vert, t(R.string.more_import_options))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            DropdownMenuItem(
                                text = { Text(t(R.string.choose_package_files)) },
                                leadingIcon = { Sign(R.drawable.ic_upload_file) },
                                onClick = { menuOpen = false; pick.launch(arrayOf("*/*")) },
                            )
                            DropdownMenuItem(
                                text = { Text(t(R.string.install_from_drop_folder)) },
                                leadingIcon = { Sign(R.drawable.ic_folder) },
                                onClick = { menuOpen = false; dropOpen = true },
                            )
                            DropdownMenuItem(
                                text = { Text(t(R.string.import_from_computer_browser)) },
                                leadingIcon = { Sign(R.drawable.ic_lan) },
                                onClick = { menuOpen = false; lanOpen = true },
                            )
                        }
                    }
                }
            }
        },
    ) { p ->
        Column(p) {
            for (j in Installer.jobs.filter { it.device == d.id }) key(System.identityHashCode(j)) { JobCard(j) }
            Group {
                switch(R.drawable.ic_key, t(R.string.keep_original_signature), t(R.string.keep_original_signature_note), d.conf.on(Settings.KEEP_SIG)) { l.set(d.id, Settings.KEEP_SIG, if (it) "1" else "0") }
                tap(R.drawable.ic_lock, t(R.string.import_trusted_ca), t(R.string.import_trusted_ca_note)) { pickCa.launch(arrayOf("*/*")) }
            }
            val a = apps
            if (!up) Nothing(R.drawable.ic_apps, t(R.string.harmonyos_is_not_running), t(R.string.its_own_bundle_manager_installs)) { val power = rememberPower(); Button({ power.start(d.id) }, shapes = ButtonDefaults.shapes()) { Text(t(R.string.start)) } }
            else if (a == null) Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { Busy(36.dp) }
            else if (a.isEmpty()) Nothing(R.drawable.ic_error, t(R.string.no_list), wrong)
            else {
                OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), placeholder = { Text(t(R.string.search)) }, leadingIcon = { Sign(R.drawable.ic_search) }, singleLine = true, shape = MaterialTheme.shapes.extraLarge)
                val system = { b: String -> b.startsWith("com.ohos.") || b.startsWith("com.huawei.") || b.startsWith("ohos.") }
                Choice(listOf(false to t(R.string.added), true to t(R.string.all)), all) { all = it }
                val s = a.filter { (all || !system(it.bundle)) && it.bundle.contains(find.trim(), true) }
                if (s.isEmpty()) Text(t(R.string.none), Modifier.padding(8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Group {
                    for (x in s) row { sh ->
                        SegmentedListItem(
                            { scope.launch { val r = withContext(Dispatchers.IO) { Installer.open(c, d.id, x.bundle) }; if ("successfully" in r) l.show(d.id) else say = r.take(200) } },
                            sh,
                            colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
                            leadingContent = { Sign(R.drawable.ic_apps) },
                            trailingContent = { IconButton({ gone = x.bundle }, shapes = IconButtonDefaults.shapes()) { Sign(R.drawable.ic_delete, t(R.string.uninstall_apps)) } },
                        ) { Text(x.bundle) }
                    }
                }
            }
            Text(t(R.string.packages_without_a_signature_work), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(72.dp))
        }
    }
}

/** 扫描容器私有 sideload-drop 目录下的 .hap/.hsp/.app 文件，供用户多选后进入安装确认对话框。 */
@Composable private fun DropFolderDialog(deviceId: String, close: () -> Unit, proceed: (List<File>) -> Unit) {
    val c = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    var files by remember { mutableStateOf<List<File>?>(null) }
    val selected = remember { mutableStateMapOf<String, Boolean>() }

    LaunchedEffect(deviceId, tick) {
        files = withContext(Dispatchers.IO) {
            val dir = Installer.dropFolder(c, deviceId)
            dir.listFiles().orEmpty()
                .filter { it.isFile && (it.name.endsWith(".hap", true) || it.name.endsWith(".hsp", true) || it.name.endsWith(".app", true)) }
                .sortedBy { it.name.lowercase() }
        }
        val validPaths = files.orEmpty().map { it.path }.toSet()
        selected.keys.retainAll(validPaths)
        if (selected.isEmpty() && !files.isNullOrEmpty()) {
            files!!.forEach { selected[it.path] = true }
        }
    }

    val list = files
    val chosen = list.orEmpty().filter { selected[it.path] == true }

    AlertDialog(
        onDismissRequest = close,
        title = { Text(t(R.string.drop_folder_title)) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    t(R.string.drop_folder_hint, "files/sideload-drop/$deviceId/"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ tick++ }) {
                        Sign(R.drawable.ic_refresh); Spacer(Modifier.width(4.dp)); Text(t(R.string.refresh))
                    }
                    if (!list.isNullOrEmpty()) {
                        val allOn = chosen.size == list.size
                        TextButton({ list.forEach { selected[it.path] = !allOn } }) {
                            Text(if (allOn) t(R.string.deselect_all) else t(R.string.select_all))
                        }
                    }
                }
                if (list == null) {
                    Box(Modifier.fillMaxWidth().padding(24.dp), Alignment.Center) { Busy(28.dp) }
                } else if (list.isEmpty()) {
                    Text(t(R.string.drop_folder_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (f in list) {
                            val checked = selected[f.path] == true
                            Row(
                                Modifier.fillMaxWidth().clickable { selected[f.path] = !checked }.padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(checked = checked, onCheckedChange = { selected[f.path] = it })
                                Column(Modifier.weight(1f)) {
                                    Text(f.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(Meter.size(f.length()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { proceed(chosen) }, enabled = chosen.isNotEmpty(), shapes = ButtonDefaults.shapes()) {
                Text(t(R.string.next))
            }
        },
        dismissButton = {
            TextButton(onClick = close, shapes = ButtonDefaults.shapes()) { Text(t(R.string.cancel)) }
        },
    )
}

/** 安装前权限与签名确认对话框：逐包展示 bundleName、签名状态、可展开权限列表及 ACL 授予策略。 */
@Composable private fun ConfirmInstallDialog(
    previews: List<Installer.PkgPreview>?,
    grantAcls: Boolean,
    onGrantAclsChange: (Boolean) -> Unit,
    keepSig: Boolean,
    close: () -> Unit,
    confirm: () -> Unit,
) {
    val expanded = remember { mutableStateMapOf<Int, Boolean>() }
    val validCount = previews?.count { it.error == null } ?: 0

    AlertDialog(
        onDismissRequest = close,
        title = { Text(t(R.string.confirm_install_title)) },
        text = {
            if (previews == null) {
                Row(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Busy(24.dp)
                    Text(t(R.string.reading_package_info), style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                            Sign(R.drawable.ic_info, modifier = Modifier.size(18.dp))
                            Text(t(if (keepSig) R.string.keep_signature_notice else R.string.resign_identity_notice), style = MaterialTheme.typography.bodySmall)
                        }
                    }

                    previews.forEachIndexed { idx, p ->
                        Surface(
                            Modifier.fillMaxWidth(),
                            shape = MaterialTheme.shapes.medium,
                            color = if (p.error != null) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (p.error != null) {
                                    Text(p.error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onErrorContainer)
                                } else {
                                    val signText = if (p.signed) t(R.string.package_signed_label) else t(R.string.package_unsigned_label)
                                    val meta = buildList {
                                        add(Meter.size(p.sizeBytes))
                                        add(signText)
                                        if (p.entryCount > 1) add(t(R.string.package_entries_count, p.entryCount))
                                    }.joinToString(" · ")
                                    Text(p.bundle, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                    Text(meta, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (p.permissions.isEmpty()) {
                                        Text(t(R.string.package_no_permissions), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    } else {
                                        val isOpen = expanded[idx] == true
                                        Row(
                                            Modifier.fillMaxWidth().clickable { expanded[idx] = !isOpen }.padding(top = 2.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text(t(R.string.package_permissions_count, p.permissions.size), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                            Text(if (isOpen) t(R.string.hide_permissions) else t(R.string.show_permissions), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                        }
                                        if (isOpen) {
                                            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                for (perm in p.permissions) {
                                                    Text("• $perm", style = MaterialTheme.typography.labelSmall, fontFamily = FontFamily.Monospace)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider()
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(t(R.string.acl_grant_mode), style = MaterialTheme.typography.titleSmall)
                        Choice(
                            listOf(true to t(R.string.acl_grant_include), false to t(R.string.acl_grant_normal_only)),
                            grantAcls,
                        ) { onGrantAclsChange(it) }
                        Text(t(R.string.acl_grant_caution), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = confirm, enabled = previews != null && validCount > 0, shapes = ButtonDefaults.shapes()) {
                Text(t(R.string.install_action))
            }
        },
        dismissButton = {
            TextButton(onClick = close, shapes = ButtonDefaults.shapes()) { Text(t(R.string.cancel)) }
        },
    )
}

/** 临时局域网浏览器导入对话框：展示一次性 token 链接与 10 分钟倒计时，离开或开始安装时立即停服释放端口。 */
@Composable private fun LanImportDialog(
    deviceId: String,
    onCopied: () -> Unit,
    close: () -> Unit,
    proceed: (List<File>) -> Unit,
) {
    val c = LocalContext.current
    var state by remember { mutableStateOf(LanDrop.State()) }
    val selected = remember { mutableStateMapOf<String, Boolean>() }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    val server = remember(deviceId) {
        LanDrop(c.applicationContext, deviceId) { next ->
            android.os.Handler(android.os.Looper.getMainLooper()).post { state = next }
        }
    }

    DisposableEffect(server) {
        server.start()
        onDispose { server.stop() }
    }

    LaunchedEffect(state.running) {
        while (state.running) {
            nowMs = System.currentTimeMillis()
            delay(1000)
        }
    }

    LaunchedEffect(state.uploaded) {
        for (item in state.uploaded) {
            if (item.file.path !in selected) selected[item.file.path] = true
        }
    }

    val chosen = state.uploaded.filter { selected[it.file.path] == true && it.file.isFile }.map { it.file }
    val remainSec = ((state.expiresAtMs - nowMs) / 1000L).coerceAtLeast(0L)
    val remainFmt = "%02d:%02d".format(remainSec / 60, remainSec % 60)

    AlertDialog(
        onDismissRequest = { server.stop(); close() },
        title = { Text(t(R.string.lan_import_title)) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(t(R.string.lan_import_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

                state.error?.let { err ->
                    Notice(R.drawable.ic_error, err, true)
                }

                if (state.url.isNotEmpty()) {
                    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.primaryContainer) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(state.url, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                Text(
                                    if (state.running) t(R.string.lan_import_expires_in, remainFmt) else t(R.string.lan_import_stopped),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                                )
                            }
                            IconButton(
                                onClick = {
                                    c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("url", state.url))
                                    onCopied()
                                },
                                shapes = IconButtonDefaults.shapes(),
                            ) {
                                Sign(R.drawable.ic_content_copy, t(R.string.copy))
                            }
                        }
                    }
                }

                state.activeUpload?.let { upName ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(t(R.string.lan_import_uploading, upName, (state.activeProgress * 100).toInt()), style = MaterialTheme.typography.labelMedium)
                        LinearProgressIndicator({ state.activeProgress.coerceIn(0f, 1f) }, Modifier.fillMaxWidth())
                    }
                }

                if (state.uploaded.isEmpty()) {
                    Text(t(R.string.lan_import_waiting), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    for (item in state.uploaded) {
                        val checked = selected[item.file.path] == true
                        Row(
                            Modifier.fillMaxWidth().clickable { selected[item.file.path] = !checked }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Checkbox(checked = checked, onCheckedChange = { selected[item.file.path] = it })
                            Column(Modifier.weight(1f)) {
                                Text(item.displayName, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text("${item.file.name} · ${Meter.size(item.size)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { server.stop(); proceed(chosen) },
                enabled = chosen.isNotEmpty() && state.activeUpload == null,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(t(R.string.next))
            }
        },
        dismissButton = {
            TextButton(onClick = { server.stop(); close() }, shapes = ButtonDefaults.shapes()) {
                Text(t(R.string.stop_2))
            }
        },
    )
}
