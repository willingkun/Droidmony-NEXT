package moe.n4tsu.ash.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import moe.n4tsu.ash.*
import moe.n4tsu.ash.R
import droidmony.*
import droidmony.State
import kotlinx.coroutines.*
import java.net.*

private class Result(val name: String, val value: String?, val ok: Boolean)

@Composable fun NetPage(d: Device, back: () -> Unit) {
    val l = LocalLive.current; val c = LocalContext.current; val on = l.on(d.id)
    val home = androidx.activity.compose.LocalActivity.current as? Home
    val told by produceState<Map<String, String>>(emptyMap(), d.id, on) { while (true) { value = withContext(Dispatchers.IO) { told(c, d.id) }; delay(2000) } }
    val hasLoc = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val hasBt = c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    Page(t(R.string.network), back, d.name) { p -> Column(p) {
        Group(t(R.string.what_harmonyos_sees), if (on) null else t(R.string.from_the_last_start_it)) {
            info(R.drawable.ic_lan, t(R.string.connection), listOf(t(R.string.none_net), t(R.string.cable), "Wi-Fi", t(R.string.mobile)).getOrElse(told["kind"]?.toIntOrNull() ?: 0) { "?" })
            told["ssid"]?.let { info(R.drawable.ic_wifi, "Wi-Fi", it) }
            for (k in 0..1) told["sim$k"]?.let { info(R.drawable.ic_signal_cellular_alt, "SIM ${k + 1}", it) }
            told["data_slot"]?.let { info(R.drawable.ic_network_check, t(R.string.net_default_data), it) }
            told["address"]?.let { info(R.drawable.ic_dns, t(R.string.address), it) }
            told["ip6"]?.let { info(R.drawable.ic_dns, "IPv6", it) }
            told["dns"]?.let { info(R.drawable.ic_dns, "DNS", it) }
            told["mtu"]?.let { info(R.drawable.ic_tune, "MTU", it) }
            told["bw"]?.let { info(R.drawable.ic_speed, t(R.string.net_bandwidth), it) }
            if (told["airplane"] == "1") info(R.drawable.ic_error, t(R.string.net_airplane), t(R.string.net_on))
        }
        Group(t(R.string.bt_bridge_title), t(R.string.bt_bridge_note)) {
            val btState = when {
                !hasBt -> t(R.string.bt_perm_missing)
                told["bt_on"] == "1" -> t(R.string.bt_on_summary, told["bt_bonded"] ?: "0")
                else -> t(R.string.bt_off)
            }
            info(R.drawable.ic_settings, t(R.string.bt_host_state), btState)
            told["bt_audio"]?.let { if (it.isNotEmpty()) info(R.drawable.ic_volume_up, t(R.string.bt_audio_route), it) }
            if (!hasBt) tap(R.drawable.ic_key, t(R.string.bt_grant_permission)) { home?.ask(Manifest.permission.BLUETOOTH_CONNECT) }
        }
        if (!hasLoc) Group(t(R.string.net_location_title), t(R.string.net_location_note)) {
            tap(R.drawable.ic_wifi, t(R.string.net_grant_location)) { home?.ask(Manifest.permission.ACCESS_FINE_LOCATION) }
        }
        val note = t(R.string.these_change_what_harmonyos_displays)
        Group(t(R.string.connection_net), note) {
            choice(R.drawable.ic_lan, t(R.string.show_as), (if (d.pc) Link.modes - "mobile" else Link.modes).map { it to if (it == "auto") l.t(R.string.auto) else modeName(it) }, d.conf[Settings.NET]) { l.set(d.id, Settings.NET, it) }
            edit(R.drawable.ic_wifi, t(R.string.wi_fi_name), d.conf[Settings.WIFI], l.t(R.string.as_androids), check = { if (Link.fits(it, true)) null else l.t(R.string.n_32_bytes_at_most) }) { l.set(d.id, Settings.WIFI, it) }
        }
        Text(t(R.string.a_new_wi_fi_name), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!d.pc) for (k in 0..1) Group("SIM ${k + 1}") {
            edit(R.drawable.ic_sell, t(R.string.network_name), d.conf["sim.$k.name"], l.t(R.string.as_androids), check = { if (Link.fits(it, false)) null else l.t(R.string.too_long) }) { l.set(d.id, "sim.$k.name", it) }
            choice(R.drawable.ic_network_check, t(R.string.kind), listOf("" to l.t(R.string.auto)) + Link.kinds.map { it.first to it.second.substringBefore(" (") }, d.conf["sim.$k.type"]) { l.set(d.id, "sim.$k.type", it) }
            choice(R.drawable.ic_signal_cellular_alt, t(R.string.signal), listOf("" to l.t(R.string.auto)) + (0..5).map { "$it" to "$it" }, d.conf["sim.$k.level"]) { l.set(d.id, "sim.$k.level", it) }
        }
        val changed = d.conf.keys.filter { Link.isLinkKey(it) }
        if (changed.isNotEmpty()) FilledTonalButton({ changed.forEach { l.set(d.id, it, "") }; if (Settings.NET in changed) l.set(d.id, Settings.NET, "auto") }, shapes = ButtonDefaults.shapes()) { Sign(R.drawable.ic_restart_alt); Spacer(Modifier.width(8.dp)); Text(t(R.string.back_to_androids_values)) }
        Tests(d, told["ip6"])
    } }
}

/** 回读 Net.java 与 BluetoothBridge.kt 写入的共享状态文件。 */
private fun told(c: Context, id: String): Map<String, String> {
    val m = HashMap<String, String>()
    val r = Store.folder(c, id)
    val n = Store.read(java.io.File(r, "run/net")).trim().split(' ')
    var dns1 = ""
    if (n.size >= 5) {
        m["kind"] = n[4]
        if (n[4] != "0") {
            n[0].toLongOrNull()?.let { a -> m["address"] = (0..3).joinToString(".") { "${(a shr (8 * it)) and 255}" } + "/${n[1]}" }
            n[3].toLongOrNull()?.let { a -> dns1 = (0..3).joinToString(".") { "${(a shr (8 * it)) and 255}" } }
        }
    }
    val lines = { f: String -> Link.parseKv(Store.read(java.io.File(r, "root/dev/msh/$f"))) }
    val ext = lines("net_ext")
    ext["ip6"]?.takeIf { it.isNotEmpty() }?.let { m["ip6"] = "$it/${ext["ip6_prefix"].orEmpty().ifEmpty { "64" }}" }
    val dns2 = ext["dns2"].orEmpty()
    if (dns1.isNotEmpty() || dns2.isNotEmpty()) m["dns"] = listOf(dns1, dns2).filter { it.isNotEmpty() }.joinToString(" / ")
    ext["mtu"]?.takeIf { it.isNotEmpty() }?.let { m["mtu"] = it }
    val dn = ext["down_kbps"]?.toIntOrNull() ?: 0
    val up = ext["up_kbps"]?.toIntOrNull() ?: 0
    if (dn > 0 || up > 0) m["bw"] = "↓ ${dn / 1000} / ↑ ${up / 1000} Mbps"
    if (ext["airplane"] == "1") m["airplane"] = "1"
    val w = lines("wifi")
    w["ssid"]?.takeIf { it.isNotEmpty() }?.let { s ->
        val freq = w["freq"]?.toIntOrNull() ?: 0
        val band = if (freq >= 5925) "6 GHz" else if (freq >= 5000) "5 GHz" else if (freq > 0) "2.4 GHz" else ""
        m["ssid"] = listOf(s, band).filter { it.isNotEmpty() }.joinToString(" · ")
    }
    for (k in 0..1) {
        val s = lines(if (k == 0) "sim" else "sim1")
        if (!s["sim"].isNullOrEmpty()) {
            m["sim$k"] = listOf(s["netname"].orEmpty().ifEmpty { s["simname"].orEmpty() }, Link.kinds.firstOrNull { it.first == s["type"] }?.second ?: "").filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "SIM" }
            if (s["data"] == "1") m["data_slot"] = "SIM ${k + 1}"
        }
    }
    val bt = lines("bt")
    bt["on"]?.let { m["bt_on"] = it }
    bt["bonded_count"]?.let { m["bt_bonded"] = it }
    bt["audio"]?.let { m["bt_audio"] = it }
    return m
}

@Composable private fun Tests(d: Device, hostIp6: String?) {
    val l = LocalLive.current; val c = LocalContext.current; val scope = rememberCoroutineScope()
    val out = remember { mutableStateListOf<Result>() }; var now by remember { mutableStateOf<String?>(null) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }; val inside = l.answers(d.id)
    Group(t(R.string.test), t(R.string.the_speed_test_loads_about)) {
        for (r in out) row { s ->
            val v = r.value.orEmpty()
            val isLong = v.length > 18 || '\n' in v
            SegmentedListItem(
                s,
                colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright),
                leadingContent = { Sign(if (r.ok) R.drawable.ic_check_circle else R.drawable.ic_error, tint = if (r.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) },
                supportingContent = if (isLong) { { Text(v, color = if (r.ok) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error) } } else null,
                trailingContent = if (isLong) null else { { Text(v, style = MaterialTheme.typography.bodyMediumEmphasized) } }
            ) { Text(r.name) }
        }
        now?.let { x -> row { s -> SegmentedListItem(s, colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright), leadingContent = { Busy(28.dp, LocalContentColor.current) }) { Text(x) } } }
        row { s -> SegmentedListItem(s, colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright)) { FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            fun go(work: suspend () -> Unit) { job?.cancel(); out.clear(); job = scope.launch { try { work() } finally { now = null } } }
            suspend fun step(name: String, f: () -> String) { now = name; val r = withContext(Dispatchers.IO) { try { Result(name, f(), true) } catch (e: Exception) { Result(name, (e.message ?: "$e").take(120), false) } }; out += r }
            Button({ go {
                step(l.t(R.string.name_lookup)) { time { InetAddress.getAllByName("www.huawei.com") } }
                step(l.t(R.string.delay)) {
                    val host = listOf("www.huawei.com", "223.5.5.5", "one.one.one.one").firstOrNull { h ->
                        try { Socket().use { it.connect(InetSocketAddress(h, if (h == "223.5.5.5") 53 else 443), 2500) }; true } catch (_: Exception) { false }
                    } ?: throw java.io.IOException("TCP timeout")
                    val port = if (host == "223.5.5.5") 53 else 443
                    val ms = (1..3).map { val n = System.nanoTime(); Socket().use { it.connect(InetSocketAddress(host, port), 3000) }; (System.nanoTime() - n) / 1e6 }
                    "${"%.0f".format(ms.min())} ms"
                }
                step(l.t(R.string.internet)) {
                    val urls = listOf("https://connectivitycheck.platform.hicloud.com/generate_204", "https://connect.rom.miui.com/generate_204", "https://connectivitycheck.gstatic.com/generate_204")
                    var err: Exception? = null
                    var ok = false
                    for (raw in urls) {
                        val u = URL(raw).openConnection() as HttpURLConnection
                        u.connectTimeout = 3500; u.readTimeout = 3500
                        try {
                            val code = u.responseCode
                            if (code == 204 || code == 200) { ok = true; break }
                            err = java.io.IOException("HTTP $code")
                        } catch (e: Exception) { err = e } finally { u.disconnect() }
                    }
                    if (ok) "OK" else throw (err ?: java.io.IOException("unreachable"))
                }
                step("IPv6") {
                    if (hostIp6.isNullOrEmpty()) l.t(R.string.net_ip6_none)
                    else {
                        val a6 = try { InetAddress.getAllByName("www.huawei.com").firstOrNull { it is Inet6Address } } catch (_: Exception) { null }
                            ?: try { InetAddress.getAllByName("ipv6.test-ipv6.com").firstOrNull { it is Inet6Address } } catch (_: Exception) { null }
                            ?: Inet6Address.getByName("2400:3200::1")
                        val t0 = System.nanoTime()
                        val port = if (a6.hostAddress == "2400:3200::1") 53 else 443
                        Socket().use { it.connect(InetSocketAddress(a6, port), 3500) }
                        "${(System.nanoTime() - t0) / 1_000_000} ms"
                    }
                }
                if (inside) { step(l.t(R.string.from_inside_harmonyos)) { val a = Store.shell(c, d.id, "ping -c 3 -W 4 223.5.5.5", 20); Regex("= [\\d.]+/([\\d.]+)/").find(a.text)?.let { "${it.groupValues[1]} ms" } ?: throw java.io.IOException(a.text.lines().lastOrNull { it.isNotBlank() } ?: "?") } }
            } }, shapes = ButtonDefaults.shapes(), enabled = now == null) { Text(t(R.string.connection_2)) }
            FilledTonalButton({ go { step(l.t(R.string.download)) { load(false) }; step(l.t(R.string.upload)) { load(true) } } }, shapes = ButtonDefaults.shapes(), enabled = now == null) { Text(t(R.string.speed)) }
        } } }
    }
}
private fun time(f: () -> Unit): String { val n = System.nanoTime(); f(); return "${(System.nanoTime() - n) / 1000000} ms" }
/** Megabits a second, over at most ten seconds. */
private fun load(up: Boolean): String { val u = URL(if (up) "https://speed.cloudflare.com/__up" else "https://speed.cloudflare.com/__down?bytes=25000000").openConnection() as HttpURLConnection; u.connectTimeout = 6000; u.readTimeout = 10000; val b = ByteArray(1 shl 16); var n = 0L
    try { val t0: Long; if (up) { u.requestMethod = "POST"; u.doOutput = true; u.setFixedLengthStreamingMode(5000000); val o = u.outputStream; t0 = System.nanoTime(); while (n < 5000000) { val k = minOf(b.size.toLong(), 5000000 - n).toInt(); o.write(b, 0, k); n += k }; o.close(); if (u.responseCode != 200) throw java.io.IOException("HTTP ${u.responseCode}") } else { if (u.responseCode != 200) throw java.io.IOException("HTTP ${u.responseCode}"); val i = u.inputStream; t0 = System.nanoTime(); while (true) { val k = i.read(b); if (k < 0 || System.nanoTime() - t0 > 10_000_000_000) break; n += k } }
        return "${"%.0f".format(n * 8e3 / (System.nanoTime() - t0))} Mbps" } finally { u.disconnect() } }
