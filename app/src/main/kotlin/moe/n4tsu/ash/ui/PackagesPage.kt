package moe.n4tsu.ash.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import droidmony.*
import droidmony.Settings
import kotlinx.coroutines.*
import moe.n4tsu.ash.*
import moe.n4tsu.ash.R

/** 本地固件 zip 安装包管理页：自动扫描、共享缓存目录（Download/Droidmony）管理、迁移归集与断点续传清理。 */
@Composable fun PackagesPage(back: () -> Unit, open: (String) -> Unit, useForCreate: (LocalZip) -> Unit) {
    val c = LocalContext.current
    val l = LocalLive.current
    val scope = rememberCoroutineScope()
    val leave = rememberLeave()
    var appSettings by remember { mutableStateOf(Store.app(c)) }
    var scan by remember { mutableStateOf<ScanResult?>(null) }
    var scanning by remember { mutableStateOf(true) }
    var infoNotice by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<LocalZip?>(null) }
    var deletePartialTarget by remember { mutableStateOf<PartialZip?>(null) }

    fun rescan(allowAutoMigrate: Boolean = appSettings.on(Settings.AUTO_MIGRATE)) {
        scanning = true
        scope.launch {
            val res = withContext(Dispatchers.IO) { LocalPackages.scan(c, autoMigrate = allowAutoMigrate) }
            scan = res
            scanning = false
            if (res.migrated > 0) infoNotice = l.t(R.string.auto_migrated_count, res.migrated, LocalPackages.SHARED_LABEL)
        }
    }

    LaunchedEffect(leave.files) { rescan() }

    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u: Uri? ->
        if (u != null) {
            LocalPackages.rememberUri(c, u)
            rescan()
        }
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u: Uri? ->
        if (u != null) {
            LocalPackages.rememberUri(c, u)
            rescan()
        }
    }

    deleteTarget?.let { target ->
        Sure(
            t(R.string.delete_local_package_title),
            t(R.string.delete_local_package_body, target.name, Meter.size(target.size)),
            t(R.string.delete),
            danger = true,
            close = { deleteTarget = null },
        ) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { LocalPackages.deletePackage(c, target) }
                if (!ok) infoNotice = l.t(R.string.delete_local_package_failed)
                rescan(allowAutoMigrate = false)
            }
        }
    }

    deletePartialTarget?.let { target ->
        Sure(
            t(R.string.delete_partial_title),
            t(R.string.delete_partial_body, target.name, Meter.size(target.have)),
            t(R.string.delete),
            danger = true,
            close = { deletePartialTarget = null },
        ) {
            scope.launch {
                withContext(Dispatchers.IO) { LocalPackages.deletePartial(target) }
                rescan(allowAutoMigrate = false)
            }
        }
    }

    val packages = scan?.packages ?: emptyList()
    val partials = scan?.partials ?: emptyList()
    val outside = packages.filter { !it.inShared }

    Page(t(R.string.local_firmware_packages), back) { p ->
        Column(p) {
            Surface(Modifier.fillMaxWidth(), RoundedCornerShape(24.dp), MaterialTheme.colorScheme.primaryContainer) {
                Column(Modifier.padding(24.dp), Arrangement.spacedBy(16.dp)) {
                    val subtitle = when {
                        scanning -> t(R.string.scanning_local_packages)
                        packages.isEmpty() -> t(R.string.shared_cache_desc, LocalPackages.SHARED_LABEL)
                        else -> t(R.string.local_packages_summary, packages.size, Meter.size(packages.sumOf { it.size })) + "\n" + LocalPackages.SHARED_LABEL
                    }
                    Head(t(R.string.shared_cache_title), subtitle, { if (scanning) Busy(56.dp) else Art(R.drawable.ic_folder, 56.dp, true) })
                    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                        val h = ButtonDefaults.MinHeight
                        FilledTonalButton({ rescan() }, enabled = !scanning, modifier = Modifier.weight(1f).heightIn(h), shapes = ButtonDefaults.shapes()) {
                            Sign(R.drawable.ic_refresh); Spacer(Modifier.width(6.dp)); Text(t(R.string.rescan_packages))
                        }
                        FilledTonalButton({ pickFolder.launch(null) }, modifier = Modifier.weight(1f).heightIn(h), shapes = ButtonDefaults.shapes()) {
                            Sign(R.drawable.ic_folder); Spacer(Modifier.width(6.dp)); Text(t(R.string.add_scan_folder))
                        }
                    }
                }
            }

            infoNotice?.let { Notice(R.drawable.ic_check_circle, it) }

            if (!leave.files) {
                Surface(Modifier.fillMaxWidth(), RoundedCornerShape(22.dp), MaterialTheme.colorScheme.secondaryContainer) {
                    Column(Modifier.padding(20.dp), Arrangement.spacedBy(12.dp)) {
                        Head(t(R.string.all_files_access), t(R.string.all_files_access_banner), { Art(R.drawable.ic_search, 48.dp) })
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                            Button({ Limits.openAllFiles(c) }, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) {
                                Text(t(R.string.grant_all_files_access))
                            }
                            FilledTonalButton({ pickFile.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, shapes = ButtonDefaults.shapes()) {
                                Text(t(R.string.choose_zip_manually))
                            }
                        }
                    }
                }
            }

            if (outside.isNotEmpty()) {
                Notice(R.drawable.ic_info, t(R.string.external_packages_found_hint, outside.size, LocalPackages.SHARED_LABEL))
            }

            if (packages.isEmpty() && !scanning) {
                Nothing(R.drawable.ic_folder, t(R.string.no_local_packages_yet), t(R.string.no_local_packages_hint, LocalPackages.SHARED_LABEL)) {
                    FilledTonalButton({ pickFile.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }, shapes = ButtonDefaults.shapes()) {
                        Sign(R.drawable.ic_upload_file); Spacer(Modifier.width(8.dp)); Text(t(R.string.choose_zip_manually))
                    }
                }
            } else {
                for (item in packages) {
                    LocalZipCard(
                        item = item,
                        onCreate = { useForCreate(item) },
                        onMigrate = if (!item.inShared) {
                            {
                                val j = Installer.migrate(c, item, l.say) { rescan(allowAutoMigrate = false) }
                                open("job/${j.number}")
                            }
                        } else null,
                        onDelete = { deleteTarget = item },
                    )
                }
            }

            Group(t(R.string.cache_and_migration_settings), t(R.string.cache_and_migration_note, LocalPackages.SHARED_LABEL)) {
                switch(R.drawable.ic_save, l.t(R.string.keep_downloaded_zip), l.t(R.string.keep_downloaded_zip_note, LocalPackages.SHARED_LABEL), appSettings.on(Settings.KEEP_ZIP)) {
                    Store.app(c, Settings.KEEP_ZIP, if (it) "1" else "0"); appSettings = Store.app(c)
                }
                switch(R.drawable.ic_content_copy, l.t(R.string.auto_migrate_external_zips), l.t(R.string.auto_migrate_external_zips_note, LocalPackages.SHARED_LABEL), appSettings.on(Settings.AUTO_MIGRATE), enabled = leave.files) {
                    Store.app(c, Settings.AUTO_MIGRATE, if (it) "1" else "0"); appSettings = Store.app(c)
                    if (it) rescan(allowAutoMigrate = true)
                }
                tap(R.drawable.ic_folder, l.t(R.string.all_files_access), if (leave.files) l.t(R.string.allowed) else l.t(R.string.not_allowed)) {
                    Limits.openAllFiles(c)
                }
            }

            if (partials.isNotEmpty()) {
                Group(t(R.string.incomplete_downloads_title), t(R.string.incomplete_downloads_note)) {
                    for (pt in partials) {
                        val sub = if (pt.total > 0) "${Meter.size(pt.have)} / ${Meter.size(pt.total)}" else Meter.size(pt.have)
                        tap(R.drawable.ic_download, pt.name, sub, end = {
                            IconButton({ deletePartialTarget = pt }, shapes = IconButtonDefaults.shapes()) {
                                Sign(R.drawable.ic_delete, t(R.string.delete))
                            }
                        }) { deletePartialTarget = pt }
                    }
                }
            }
        }
    }
}

@Composable private fun LocalZipCard(
    item: LocalZip,
    onCreate: () -> Unit,
    onMigrate: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val badge = if (item.inShared) t(R.string.in_shared_cache_badge) else t(R.string.external_location_badge, item.location)
    Surface(Modifier.fillMaxWidth(), RoundedCornerShape(22.dp), MaterialTheme.colorScheme.surfaceBright) {
        Column(Modifier.padding(20.dp), Arrangement.spacedBy(14.dp)) {
            Head(
                item.title,
                "${item.version} · ${Meter.size(item.size)}\n$badge\n${item.name}",
                { Face(item.pc, item.inShared, 56.dp) },
                end = {
                    IconButton(onDelete, shapes = IconButtonDefaults.shapes()) {
                        Sign(R.drawable.ic_delete, t(R.string.delete), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                Button(onCreate, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) {
                    Sign(R.drawable.ic_add); Spacer(Modifier.width(6.dp)); Text(t(R.string.use_this_package))
                }
                if (onMigrate != null) {
                    FilledTonalButton(onMigrate, modifier = Modifier.weight(1f), shapes = ButtonDefaults.shapes()) {
                        Sign(R.drawable.ic_save); Spacer(Modifier.width(6.dp)); Text(t(R.string.migrate_to_shared_btn))
                    }
                }
            }
        }
    }
}
