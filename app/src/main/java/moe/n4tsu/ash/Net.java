package moe.n4tsu.ash;
import android.content.*; import android.content.pm.PackageManager; import android.net.*; import android.net.wifi.*; import android.telephony.*; import java.io.*; import java.net.*; import java.util.*;
/** What Android knows about the connection, for HarmonyOS: run/net (addresses and kind of connection, read by runtime/net.cc), /dev/msh/net_ext (IPv6/DNS2/MTU/带宽/飞行模式), /dev/msh/wifi (+ wifi_scan) and /dev/msh/sim. */
class Net {
  final File run, out; final Context c; final ConnectivityManager cm; final ConnectivityManager.NetworkCallback cb, wifiCb;
  volatile android.net.Network activeNet; volatile LinkProperties lp; volatile NetworkCapabilities nc, wifiNc;
  String wifi = ""; final boolean pc; volatile droidmony.Settings conf;
  Net(Context c, File run, File out, boolean pc, droidmony.Settings conf) {
    this.pc = pc; this.conf = conf; this.c = c; this.run = run; this.out = out; out.mkdirs();
    cm = c.getSystemService(ConnectivityManager.class);
    try {
      activeNet = cm.getActiveNetwork();
      lp = activeNet != null ? cm.getLinkProperties(activeNet) : null;
      nc = activeNet != null ? cm.getNetworkCapabilities(activeNet) : null;
      save();
    } catch (Exception e) { android.util.Log.w("msh", "network", e); }
    cb = Build() ? new CB(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) : new CB(0);
    // 兼容上游 PR #278：VPN 启用时默认网络可能带 VpnTransportInfo 而非 WifiInfo，通过专用 Wi-Fi 回调保留真实 Wi-Fi 信息
    wifiCb = Build() ? new WifiCB(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) : new WifiCB(0);
    try { cm.registerDefaultNetworkCallback(cb); } catch (Exception e) { android.util.Log.w("msh", "network cb", e); }
    try { cm.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiCb); } catch (Exception e) { android.util.Log.w("msh", "wifi cb", e); }
    try { first.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (InterruptedException e) { }
  }
  void close() {
    try { cm.unregisterNetworkCallback(cb); } catch (Exception e) { }
    try { cm.unregisterNetworkCallback(wifiCb); } catch (Exception e) { }
  }
  static final String UNKNOWN = "Android Wi-Fi"; final java.util.concurrent.CountDownLatch first = new java.util.concurrent.CountDownLatch(1);
  static boolean Build() { return android.os.Build.VERSION.SDK_INT >= 31; }
  class CB extends ConnectivityManager.NetworkCallback {
    CB(int f) { super(f); }
    public void onAvailable(android.net.Network n) { activeNet = n; }
    public void onLinkPropertiesChanged(android.net.Network n, LinkProperties p) {
      android.net.Network cur = activeNet;
      if (cur != null && !cur.equals(n)) {
        android.net.Network now = cm.getActiveNetwork();
        if (now != null && !now.equals(n)) return;
        activeNet = n;
      } else activeNet = n;
      lp = p; save();
    }
    public void onCapabilitiesChanged(android.net.Network n, NetworkCapabilities p) {
      android.net.Network cur = activeNet;
      if (cur != null && !cur.equals(n)) {
        android.net.Network now = cm.getActiveNetwork();
        if (now != null && !now.equals(n)) return;
        activeNet = n;
      } else activeNet = n;
      nc = p; save(); first.countDown();
    }
    public void onLost(android.net.Network n) {
      android.net.Network now = null;
      try { now = cm.getActiveNetwork(); } catch (Exception e) { }
      if (now != null && !now.equals(n)) {
        // 已无缝切到另一默认网络，直接读取新网络而不是清空为断网
        activeNet = now;
        try { lp = cm.getLinkProperties(now); nc = cm.getNetworkCapabilities(now); } catch (Exception e) { lp = null; nc = null; }
      } else {
        activeNet = null; lp = null; nc = null;
      }
      save();
    }
  }
  class WifiCB extends ConnectivityManager.NetworkCallback {
    WifiCB(int f) { super(f); }
    public void onCapabilitiesChanged(android.net.Network n, NetworkCapabilities p) { wifiNc = p; save(); }
    public void onLost(android.net.Network n) { wifiNc = null; save(); }
  }
  private NetworkCapabilities wifiCapabilities() {
    NetworkCapabilities active = nc, observed = wifiNc;
    if (active == null || !active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return observed;
    return observed != null && !(active.getTransportInfo() instanceof WifiInfo) ? observed : active;
  }
  static long num(InetAddress a) { byte[] b = a.getAddress(); return (b[0] & 255L) | (b[1] & 255L) << 8 | (b[2] & 255L) << 16 | (b[3] & 255L) << 24; }
  static void write(File d, String n, String s) { try { File t = new File(d, n + ".new"); Main.put(t, s); t.renameTo(new File(d, n)); } catch (IOException e) { } }
  InetAddress ip, gw, dns, dns2; int prefix, mtu = 1500, downKbps, upKbps;
  String ip6 = "", ip6Gw = "", ip6Dns = ""; int ip6Prefix = 64;
  String last = "", lastExt = "", lastResolv = "", lastScan = "", ssid = "", bssid = ""; int lastKind = -1, lastSysMtu = -1; int lock; long lastScanAt;
  final long[][] sum = new long[3][4]; long[] was;
  int currentMtu() { return mtu; }
  private File rootDir() { File p = out.getParentFile(); return p != null ? p.getParentFile() : null; }
  private void writeResolv(InetAddress d1, InetAddress d2, String d6) {
    File r = rootDir(); if (r == null) return;
    File target = new File(r, "etc/resolv.conf");
    try {
      java.nio.file.Path p = target.toPath();
      if (java.nio.file.Files.isSymbolicLink(p)) {
        java.nio.file.Path real = p.toRealPath();
        target = real.toFile();
      }
    } catch (Exception e) { }
    File parent = target.getParentFile();
    if (parent != null && !parent.isDirectory()) return;
    ArrayList<String> servers = new ArrayList<>(4);
    if (d1 != null && !d1.isAnyLocalAddress()) servers.add(d1.getHostAddress());
    if (d2 != null && !d2.isAnyLocalAddress()) {
      String s = d2.getHostAddress();
      if (!servers.contains(s)) servers.add(s);
    }
    if (d6 != null && !d6.isEmpty() && !servers.contains(d6)) servers.add(d6);
    // 宿主完全未返回 DNS 时才兜底公共节点，避免硬编码 114/8.8.8.8 在蜂窝/校园网/VPN 下被拦截
    if (servers.isEmpty()) { servers.add("223.5.5.5"); servers.add("114.114.114.114"); }
    StringBuilder sb = new StringBuilder("# Generated by Droidmony from Android active network DNS\n");
    for (String s : servers) sb.append("nameserver ").append(s).append('\n');
    String content = sb.toString();
    if (content.equals(lastResolv) && target.exists()) return;
    try {
      File tmp = new File(parent, target.getName() + ".new");
      Main.put(tmp, content);
      tmp.setReadable(true, false);
      if (tmp.renameTo(target)) lastResolv = content;
    } catch (IOException e) { }
  }
  private void syncSysNet(int kind, int curMtu, boolean force) {
    File r = rootDir(); if (r == null) return;
    if (!force && kind == lastKind && curMtu == lastSysMtu) return;
    lastKind = kind; lastSysMtu = curMtu;
    String[] ifs = {"eth0", "wlan0", "rmnet0"};
    for (int i = 0; i < ifs.length; i++) {
      File d = new File(r, "sys/class/net/" + ifs[i]);
      if (!d.isDirectory()) continue;
      boolean up = (kind == 1 && i == 0) || (kind == 2 && i == 1) || (kind == 3 && i == 2);
      Main.over(d, "mtu", curMtu + "\n");
      Main.over(d, "carrier", (up ? "1" : "0") + "\n");
      Main.over(d, "operstate", (up ? "up" : "down") + "\n");
      // 0x1043 含 IFF_RUNNING(0x40)，对齐 runtime/net.cc 有载波时的 flags
      Main.over(d, "flags", (up ? "0x1043" : "0x1003") + "\n");
    }
  }
  synchronized void refreshSysNet() {
    NetworkCapabilities curNc = nc;
    int kind = curNc == null && wifiNc == null ? 0 : droidmony.Link.INSTANCE.mode(conf, !wifi.isEmpty() ? 2 : !pc && curNc != null && curNc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? 3 : 1);
    syncSysNet(kind, mtu, true);
  }
  synchronized void modem() { String b = android.os.Build.getRadioVersion(); write(out, "modem", droidmony.Identity.INSTANCE.modem(conf, b == null || b.isEmpty() ? "unknown" : b)); }
  private boolean airplaneOn() {
    try { return android.provider.Settings.Global.getInt(c.getContentResolver(), android.provider.Settings.Global.AIRPLANE_MODE_ON, 0) == 1; } catch (Exception e) { return false; }
  }
  synchronized void save() {
    ip = gw = dns = dns2 = null; prefix = 24; mtu = 1500; downKbps = 0; upKbps = 0;
    ip6 = ""; ip6Gw = ""; ip6Dns = ""; ip6Prefix = 64;
    LinkProperties curLp = lp; NetworkCapabilities curNc = nc;
    try {
      if (curLp != null) {
        if (curLp.getMtu() >= 576 && curLp.getMtu() <= 9000) mtu = curLp.getMtu();
        for (LinkAddress a : curLp.getLinkAddresses()) {
          if (a.getAddress() instanceof Inet4Address && ip == null) { ip = a.getAddress(); prefix = a.getPrefixLength(); }
          else if (a.getAddress() instanceof Inet6Address a6 && ip6.isEmpty() && !a6.isLinkLocalAddress() && !a6.isLoopbackAddress()) {
            ip6 = a6.getHostAddress(); int z = ip6.indexOf('%'); if (z >= 0) ip6 = ip6.substring(0, z); ip6Prefix = a.getPrefixLength();
          }
        }
        for (RouteInfo r : curLp.getRoutes()) {
          if (!r.isDefaultRoute()) continue;
          InetAddress g = r.getGateway();
          if (g instanceof Inet4Address && !g.isAnyLocalAddress() && gw == null) gw = g;
          else if (g instanceof Inet6Address g6 && !g6.isAnyLocalAddress() && ip6Gw.isEmpty()) {
            ip6Gw = g6.getHostAddress(); int z = ip6Gw.indexOf('%'); if (z >= 0) ip6Gw = ip6Gw.substring(0, z);
          }
        }
        for (InetAddress d : curLp.getDnsServers()) {
          if (d instanceof Inet4Address) { if (dns == null) dns = d; else if (dns2 == null) dns2 = d; }
          else if (d instanceof Inet6Address d6 && ip6Dns.isEmpty()) {
            ip6Dns = d6.getHostAddress(); int z = ip6Dns.indexOf('%'); if (z >= 0) ip6Dns = ip6Dns.substring(0, z);
          }
        }
      }
      if (curNc != null) {
        int dn = curNc.getLinkDownstreamBandwidthKbps(), up = curNc.getLinkUpstreamBandwidthKbps();
        if (dn > 0) downKbps = dn;
        if (up > 0) upKbps = up;
      }
      // 移动网络仅 IPv6 或缺省网关时提供占位 IPv4，真实数据仍走 Android 宿主 socket
      if (ip == null) ip = InetAddress.getByAddress(new byte[]{(byte) 192, 0, 0, 2});
      if (gw == null) gw = InetAddress.getByAddress(new byte[]{(byte) 192, 0, 0, 1});
      if (dns == null) dns = InetAddress.getByAddress(new byte[]{8, 8, 8, 8});
    } catch (UnknownHostException e) { return; }
    radio();
    boolean p2p4 = (ip != null && gw != null && (ip.equals(gw) || prefix == 32));
    int kind = curNc == null && wifiNc == null ? 0 : droidmony.Link.INSTANCE.mode(conf, !wifi.isEmpty() ? 2 : !pc && curNc != null && curNc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? 3 : 1);
    // 兼容旧 5 列格式（ip prefix gw dns kind）供 runtime/net.cc 与 ril.cc 读取
    String t = num(ip) + " " + prefix + " " + num(gw) + " " + num(dns) + " " + kind + "\n";
    if (!t.equals(last)) { last = t; write(run, "net", t); write(out, "net", t); }
    boolean cellOn = curNc != null && curNc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
    boolean air = airplaneOn();
    String ext = "mtu=" + mtu + "\ndns2=" + (dns2 != null ? dns2.getHostAddress() : "") + "\ndown_kbps=" + downKbps + "\nup_kbps=" + upKbps
        + "\nip6=" + ip6 + "\nip6_prefix=" + ip6Prefix + "\nip6_gw=" + ip6Gw + "\nip6_dns=" + ip6Dns
        + "\nv4_p2p=" + (p2p4 ? 1 : 0) + "\nairplane=" + (air ? 1 : 0) + "\ndata_on=" + (cellOn ? 1 : 0) + "\n";
    if (!ext.equals(lastExt) || !new File(out, "net_ext").exists()) { lastExt = ext; write(out, "net_ext", ext); }
    if (curNc != null || wifiNc != null) writeResolv(dns, dns2, ip6Dns);
    syncSysNet(kind, mtu, false);
  }
  /** What this app, so all of HarmonyOS, has sent and received, on the interface HarmonyOS sees (2 cable, 3 Wi-Fi, 4 mobile: Main.cable): for runtime/net.cc and /sys. */
  void traffic() {
    int me = android.os.Process.myUid();
    long[] now = {TrafficStats.getUidRxPackets(me), TrafficStats.getUidRxBytes(me), TrafficStats.getUidTxPackets(me), TrafficStats.getUidTxBytes(me)};
    int i = last.endsWith(" 2\n") ? 1 : last.endsWith(" 3\n") ? 2 : 0;
    boolean moved = was == null;
    if (was != null) for (int k = 0; k < 4; k++) if (now[k] > was[k]) { sum[i][k] += now[k] - was[k]; moved = true; }
    was = now;
    if (!moved) return;
    StringBuilder t = new StringBuilder();
    for (int k = 0; k < 3; k++) t.append(k + 2).append(' ').append(sum[k][0]).append(' ').append(sum[k][1]).append(' ').append(sum[k][2]).append(' ').append(sum[k][3]).append('\n');
    Main.over(out, "traffic", t.toString());
    File d = new File(out.getParentFile().getParentFile(), "sys/class/net/" + new String[]{"eth0", "wlan0", "rmnet0"}[i] + "/statistics");
    String[] n = {"rx_packets", "rx_bytes", "tx_packets", "tx_bytes"};
    for (int k = 0; k < 4; k++) Main.over(d, n[k], sum[i][k] + "\n");
  }
  private static int inferWidthMhz(int std, int freq) {
    if (std >= 8) return freq >= 5925 ? 320 : 160;
    if (std >= 6) return freq >= 5000 ? 160 : 40;
    if (std >= 5) return 80;
    if (std >= 4) return freq >= 5000 ? 40 : 20;
    return 20;
  }
  /** 仅在已授精确定位权限且超过 15 秒冷却时间时读取宿主缓存的周边 AP 扫描结果（最多 32 条），无权限安静跳过。 */
  @android.annotation.SuppressLint("MissingPermission")
  private void updateScan(WifiInfo cur) {
    long now = android.os.SystemClock.elapsedRealtime();
    if (lastScanAt != 0 && now - lastScanAt < 15000L) return;
    lastScanAt = now;
    if (c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
      if (!lastScan.isEmpty()) { lastScan = ""; write(out, "wifi_scan", ""); }
      return;
    }
    try {
      WifiManager wm = c.getApplicationContext().getSystemService(WifiManager.class);
      if (wm == null) return;
      List<android.net.wifi.ScanResult> raw = wm.getScanResults();
      if (raw == null || raw.isEmpty()) return;
      String curSsid = cur != null ? ssid : "";
      LinkedHashMap<String, android.net.wifi.ScanResult> dedup = new LinkedHashMap<>();
      raw.stream().sorted((a, b) -> Integer.compare(b.level, a.level)).forEach(sr -> {
        String s = sr.SSID == null ? "" : sr.SSID.replace('\n', ' ').replace('\t', ' ').trim();
        if (s.isEmpty() || s.equals(curSsid)) return;
        dedup.putIfAbsent(s, sr);
      });
      StringBuilder sb = new StringBuilder();
      int count = 0;
      for (Map.Entry<String, android.net.wifi.ScanResult> e : dedup.entrySet()) {
        if (count++ >= 32) break;
        android.net.wifi.ScanResult sr = e.getValue();
        int sec = 0;
        String caps = sr.capabilities == null ? "" : sr.capabilities;
        if (caps.contains("EAP_SUITE_B")) sec = 9;
        else if (caps.contains("EAP")) sec = caps.contains("RSN") ? 5 : 3;
        else if (caps.contains("SAE")) sec = 4;
        else if (caps.contains("PSK")) sec = 2;
        else if (caps.contains("OWE")) sec = 6;
        else if (caps.contains("WEP")) sec = 1;
        int std = android.os.Build.VERSION.SDK_INT >= 30 ? sr.getWifiStandard() : 4;
        String b = sr.BSSID == null ? "02:00:00:00:00:00" : sr.BSSID;
        sb.append(e.getKey()).append('\t').append(b).append('\t').append(sr.level).append('\t').append(sr.frequency).append('\t').append(sec).append('\t').append(std).append('\n');
      }
      String txt = sb.toString();
      if (!txt.equals(lastScan)) { lastScan = txt; write(out, "wifi_scan", txt); }
    } catch (Exception e) { }
  }
  /** Called now and then: strength changes without a call. */
  synchronized void radio() {
    StringBuilder w = new StringBuilder();
    NetworkCapabilities curNc = wifiCapabilities();
    WifiInfo i = curNc != null && curNc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && curNc.getTransportInfo() instanceof WifiInfo x ? x : null;
    if (i != null) {
      String s = i.getSSID();
      boolean known = s != null && s.startsWith("\"") && s.length() > 2;
      ssid = known ? s.substring(1, s.length() - 1).replace('\n', ' ') : UNKNOWN;
      bssid = i.getBSSID() == null ? "02:00:00:00:00:00" : i.getBSSID();
      lock = i.getCurrentSecurityType();
      int l = curNc.getSignalStrength();
      int std = i.getWifiStandard();
      int freq = i.getFrequency();
      if (key() != null) {
        w.append("ssid=").append(ssid)
            .append("\nbssid=").append(bssid)
            .append("\nrssi=").append(l == NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED ? i.getRssi() : l)
            .append("\nfreq=").append(freq)
            .append("\nspeed=").append(i.getLinkSpeed())
            .append("\nsecurity=").append(lock)
            .append("\nstandard=").append(std)
            .append("\nwidth=").append(inferWidthMhz(std, freq))
            .append('\n');
      }
    }
    String told = droidmony.Link.INSTANCE.wifi(conf, w.toString());
    for (String l : told.split("\n")) {
      if (l.startsWith("ssid=")) ssid = l.substring(5);
      else if (l.startsWith("bssid=")) bssid = l.substring(6);
      else if (l.startsWith("security=")) try { lock = Integer.parseInt(l.substring(9)); } catch (NumberFormatException e) { }
    }
    if (!told.equals(wifi) || !new File(out, "wifi").exists()) { wifi = told; write(out, "wifi", wifi); }
    updateScan(i);
    for (int k = 0; k < 2; k++) {
      String m = droidmony.Link.INSTANCE.sim(conf, k, card(k));
      if (!m.equals(sims[k])) { sims[k] = m; write(out, k == 0 ? "sim" : "sim1", m); }
    }
  }
  final String[] sims = new String[2];
  private static String nz(String s) { return s == null ? "" : s.trim(); }
  private static final java.lang.reflect.Method SYS_PROP_GET = sysPropMethod();
  private static java.lang.reflect.Method sysPropMethod() {
    try { return Class.forName("android.os.SystemProperties").getMethod("get", String.class); } catch (Throwable e) { return null; }
  }
  private static String propAt(String key, int slot) {
    try {
      if (SYS_PROP_GET == null || key == null || slot < 0) return "";
      Object v = SYS_PROP_GET.invoke(null, key);
      String all = v instanceof String ? (String) v : "";
      if (all.isEmpty()) return "";
      String[] parts = all.split(",", -1);
      return slot < parts.length ? nz(parts[slot]) : "";
    } catch (Throwable e) { return ""; }
  }
  private static String carrierGroup(String plmn) {
    return switch (plmn) {
      case "46000", "46002", "46004", "46007", "46008" -> "cmcc";
      case "46001", "46006", "46009", "46010" -> "unicom";
      case "46003", "46005", "46011", "46012" -> "telecom";
      case "46015" -> "cbn";
      default -> "";
    };
  }
  private static String cnCarrier(String plmn) {
    String g = carrierGroup(plmn); if (g.isEmpty()) return "";
    if ("zh".equals(java.util.Locale.getDefault().getLanguage())) {
      return switch (g) { case "cmcc" -> "中国移动"; case "unicom" -> "中国联通"; case "telecom" -> "中国电信"; case "cbn" -> "中国广电"; default -> ""; };
    }
    return switch (g) { case "cmcc" -> "China Mobile"; case "unicom" -> "China Unicom"; case "telecom" -> "China Telecom"; case "cbn" -> "China Broadnet"; default -> ""; };
  }
  private static boolean sameOperatorGroup(String a, String b) {
    if (a.isEmpty() || b.isEmpty()) return false;
    if (a.equals(b)) return true;
    String ga = carrierGroup(a);
    return !ga.isEmpty() && ga.equals(carrierGroup(b));
  }
  @android.annotation.SuppressLint("MissingPermission")
  private String simOperatorOf(int slot) {
    try {
      TelephonyManager tm = c.getSystemService(TelephonyManager.class); if (tm == null) return "";
      int id = -1;
      if (android.os.Build.VERSION.SDK_INT >= 34) id = SubscriptionManager.getSubscriptionId(slot);
      else { SubscriptionManager sm = c.getSystemService(SubscriptionManager.class); int[] a = sm != null ? sm.getSubscriptionIds(slot) : null; if (a != null && a.length > 0) id = a[0]; }
      if (id >= 0) { String s = nz(tm.createForSubscriptionId(id).getSimOperator()); if (s.length() >= 5) return s; }
    } catch (Exception e) { }
    return propAt("gsm.sim.operator.numeric", slot);
  }
  @android.annotation.SuppressLint("MissingPermission")
  String card(int slot) {
    StringBuilder m = new StringBuilder();
    try {
      TelephonyManager t = c.getSystemService(TelephonyManager.class); if (t == null) return "";
      int state = t.getSimState(slot), id = -1;
      if (android.os.Build.VERSION.SDK_INT >= 34) id = SubscriptionManager.getSubscriptionId(slot);
      else { SubscriptionManager sm = c.getSystemService(SubscriptionManager.class); int[] a = sm != null ? sm.getSubscriptionIds(slot) : null; if (a != null && a.length > 0) id = a[0]; }
      if (id < 0) return "state=" + (state == TelephonyManager.SIM_STATE_READY ? 1 : state) + "\n";
      t = t.createForSubscriptionId(id);
      boolean airplane = airplaneOn();
      boolean noService = airplane, inService = false;
      try { ServiceState ss = t.getServiceState(); if (ss != null) { int st = ss.getState(); inService = st == ServiceState.STATE_IN_SERVICE; noService = noService || st == ServiceState.STATE_POWER_OFF || st == ServiceState.STATE_OUT_OF_SERVICE || st == ServiceState.STATE_EMERGENCY_ONLY; } } catch (Exception e) { }
      String simOp = nz(t.getSimOperator()); if (simOp.length() < 5) simOp = propAt("gsm.sim.operator.numeric", slot);
      String simName = nz(t.getSimOperatorName()); if (simName.isEmpty()) simName = propAt("gsm.sim.operator.alpha", slot); if (simName.isEmpty()) simName = cnCarrier(simOp);
      boolean roaming = t.isNetworkRoaming();
      String netOp = "", netName = "";
      if (!airplane && !noService) {
        netOp = nz(t.getNetworkOperator());
        String propNetOp = propAt("gsm.operator.numeric", slot), propNetName = propAt("gsm.operator.alpha", slot);
        boolean fixedNet = false;
        if (propNetOp.length() >= 5 && (netOp.length() < 5 || (!roaming && !sameOperatorGroup(netOp, simOp) && sameOperatorGroup(propNetOp, simOp)))) {
          fixedNet = !propNetOp.equals(netOp); netOp = propNetOp;
        } else if (!roaming && netOp.length() >= 5 && simOp.length() >= 5 && propNetOp.length() < 5 && !sameOperatorGroup(netOp, simOp)) {
          String otherSim = simOperatorOf(1 - slot);
          if (otherSim.length() >= 5 && !sameOperatorGroup(otherSim, simOp) && sameOperatorGroup(netOp, otherSim)) { netOp = simOp; fixedNet = true; }
        }
        if (netOp.length() < 5 && inService && simOp.length() >= 5) { netOp = simOp; fixedNet = true; }
        netName = fixedNet ? "" : nz(t.getNetworkOperatorName());
        if (netName.isEmpty()) netName = propNetName;
        if (netName.isEmpty()) netName = cnCarrier(netOp);
        if (netName.isEmpty() && sameOperatorGroup(netOp, simOp)) netName = simName;
      }
      int dataType = 0;
      try { dataType = t.getDataNetworkType(); } catch (SecurityException e) { }
      m.append("state=").append(state)
          .append("\nsim=").append(simOp)
          .append("\nsimname=").append(simName)
          .append("\ncountry=").append(nz(t.getSimCountryIso()))
          .append("\nnet=").append(netOp)
          .append("\nnetname=").append(netName)
          .append("\nroaming=").append(roaming)
          .append('\n');
      SignalStrength s = t.getSignalStrength();
      if (s != null) m.append("level=").append(s.getLevel()).append('\n');
      m.append("data=").append(id == SubscriptionManager.getDefaultDataSubscriptionId() ? 1 : 0)
          .append("\ntype=").append(dataType)
          .append("\nzone=").append(java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000)
          .append('\n');
    } catch (Exception e) { android.util.Log.w("msh", "card " + slot, e); }
    return m.toString();
  }
  String key() { return droidmony.Link.INSTANCE.securityKey(lock); }
  static String hex(String s) { StringBuilder h = new StringBuilder(); for (byte b : s.getBytes(java.nio.charset.StandardCharsets.UTF_8)) h.append(String.format("%02x", b)); return h.toString(); }
  synchronized void known(File f) throws IOException {
    if (wifi.isEmpty()) return;
    f.getParentFile().mkdirs();
    String h = hex(ssid);
    String old = f.exists() ? new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8) : "";
    if (old.toLowerCase().contains("hexssid=" + h + "\n")) return;
    if (!ssid.equals(UNKNOWN)) old = old.replaceAll("(?s)\\[WifiDeviceConfig_\\d+\\] \\{(?:(?!\\n\\}).)*?HexSsid=" + hex(UNKNOWN) + "\\n.*?\\n\\}\\n", "");
    int n = old.split("\\[WifiDeviceConfig_", -1).length;
    String k = key(); if (k == null) return;
    String e = "    "; boolean open = k.equals("NONE") || k.equals("OWE");
    // HexSsid 保留原始字节供鸿蒙准确匹配，文本 ssid 字段避开换行符即可
    String safeSsid = ssid.replace('\n', ' ').replace('\r', ' ');
    Main.put(f, old + "[WifiDeviceConfig_" + n + "] {\n" + e + "<WifiDeviceConfig>\n" + e + "version=-1\n" + e + "instanceId=0\n" + e + "uid=1000\n" + e + "bssid=" + bssid + "\n" + e + "userSelectBssid=\n" + e + "ssid=" + safeSsid + "\n" + e + "HexSsid=" + h + "\n" + e + "hiddenSSID=0\n" + e + "keyMgmt=" + k + "\n" + e + "isAllowAutoConnect=1\n" + e + "preSharedKey=" + (open ? "" : "msh-no-password") + "\n" + e + "wepTxKeyIndex=0\n" + e + "</WifiDeviceConfig>\n\n}\n");
  }
}
