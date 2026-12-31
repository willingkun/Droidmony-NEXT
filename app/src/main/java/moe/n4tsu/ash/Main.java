package moe.n4tsu.ash;
import android.app.Activity;
import android.hardware.display.DisplayManager;
import android.os.*;
import android.system.*;
import android.view.*;
import android.widget.*;
import droidmony.Panel;
import java.io.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Starts HarmonyOS' init in the runtime (libmsh.so, an ordinary program in the app's library folder) and shows its screen (libscreen.so). */
public class Main extends Activity implements SurfaceHolder.Callback, View.OnTouchListener {
  static { System.loadLibrary("screen"); System.loadLibrary("cam"); }
  static native int listen(long magic); static native void surface(Object surface, int w, int h, int hz, int dpi, int panelW, int panelH, int rotation); static native void rate(int hz); static native void tune(int mode, int cap, int therm, int steady); static native void hintThreads(int[] tids); static native long frames(); static native int asleep(); static native int brightness(); static native void cameras(String look); static native void forget(); static native void lies(int degrees); static native long hold(boolean asleep); static native void shot(long held, int[] to, int w, int h); static native long pulse(); static native void unseen(boolean on); static native int vibNext(int[] out, int cap); static native void senCatalog(int[] types, float[] ranges, float[] res, float[] powers, int[] minUs, int[] maxUs, int count); static native int senNext(int[] out); static native void senEvent(int type, long ts, int acc, float v0, float v1, float v2, float v3, int count);
  static android.content.Context appCtx;
  static int torch(int cam, float level) {
    try {
      if (appCtx == null) return -1;
      android.hardware.camera2.CameraManager cm = appCtx.getSystemService(android.hardware.camera2.CameraManager.class);
      if (cm == null) return -2;
      String target = null, first = null;
      for (String cid : cm.getCameraIdList()) {
        android.hardware.camera2.CameraCharacteristics cc = cm.getCameraCharacteristics(cid);
        Boolean avail = cc.get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE);
        if (!Boolean.TRUE.equals(avail)) continue;
        if (first == null) first = cid;
        if (cam >= 0) { if (cid.equals(String.valueOf(cam))) { target = cid; break; } }
        else { Integer facing = cc.get(android.hardware.camera2.CameraCharacteristics.LENS_FACING); if (facing != null && facing == android.hardware.camera2.CameraCharacteristics.LENS_FACING_BACK) { target = cid; break; } }
      }
      if (target == null) target = first;
      if (target == null) return -4;
      if (level <= 0f) cm.setTorchMode(target, false);
      else if (android.os.Build.VERSION.SDK_INT >= 33) {
        Integer max = cm.getCameraCharacteristics(target).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL);
        if (max != null && max > 1) cm.turnOnTorchWithStrengthLevel(target, Math.max(1, Math.min(max, Math.round(level * max))));
        else cm.setTorchMode(target, true);
      } else cm.setTorchMode(target, true);
      android.util.Log.i("msh", "torch " + target + " level=" + level);
      return 0;
    } catch (Exception e) { android.util.Log.w("msh", "torch: " + e); return -5; }
  }
  static java.lang.Process helper, init; TextView text; final Handler h = new Handler(Looper.getMainLooper()); File base, root; String rt;
  boolean pc, tablet; int width, height; final java.util.concurrent.CountDownLatch sized = new java.util.concurrent.CountDownLatch(1); // the computer's HarmonyOS: lies on its side, and the size of its screen is known once the window has turned
  String id; volatile droidmony.Settings conf; long confAt; volatile int thermalLevel; int lastModeId = -1; float lastPrefHz = -1f; String lastOrient = ""; // which device this is, and what the user chose for it in Droidmony's pages
  Monitor monitor; Overlay overlay;
  void applyThermal(int lvl) { if (lvl == thermalLevel) return; thermalLevel = lvl; applyTuning(); }
  void applyTuning() {
    droidmony.Settings c = conf; if (c == null) return;
    int mode = c.perfCode(), cap = c.refreshCap();
    // ColorOS（OPPO/一加/真我）或用户开启“高刷稳帧”时禁止静止期归零，避免锁 60 Hz 与面板闪屏
    int steady = (c.on(droidmony.Settings.LTPO_STEADY) || Limits.INSTANCE.getOppo()) ? 1 : 0;
    tune(mode, cap, thermalLevel, steady);
    if (root != null) { File ve = new File(root, "vendor/etc"); if (ve.isDirectory()) { File gf = new File(ve, "gpu_floor"); String want = c.gpuFloor(); if (!Store.read(gf).equals(want)) try { put(gf, want); } catch (IOException e) { } } }
    h.post(this::applyDisplayRate);
  }
  void applyOrientation() {
    if (pc) { setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE); return; }
    if (!tablet) return;
    String o = conf.get(droidmony.Settings.ORIENT); if (o.equals(lastOrient)) return; lastOrient = o;
    int req = "landscape".equals(o) ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        : "portrait".equals(o) ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR;
    setRequestedOrientation(req);
  }
  void applyDisplayRate() {
    Display d0 = getDisplay(); droidmony.Settings c = conf; if (d0 == null || c == null) return;
    int mode = c.perfCode(), cap = c.refreshCap();
    int target = cap > 0 ? cap : (mode == 2 || thermalLevel >= 2 ? 60 : 0);
    Display.Mode cur = d0.getMode(), best = null;
    for (Display.Mode m : d0.getSupportedModes()) {
      if (m.getPhysicalWidth() != cur.getPhysicalWidth() || m.getPhysicalHeight() != cur.getPhysicalHeight()) continue;
      if (target <= 0) {
        if (best == null || m.getRefreshRate() > best.getRefreshRate()) best = m;
      } else {
        float mr = m.getRefreshRate();
        if (best == null) { best = m; continue; }
        float br = best.getRefreshRate();
        boolean mOk = mr + 1f >= target, bOk = br + 1f >= target;
        if (mOk && !bOk) best = m;
        else if (mOk && bOk && mr < br) best = m;
        else if (!mOk && !bOk && mr > br) best = m;
      }
    }
    int modeId = best != null ? best.getModeId() : 0;
    float prefHz = best != null ? best.getRefreshRate() : (target > 0 ? target : 120f);
    if (modeId == lastModeId && Math.abs(prefHz - lastPrefHz) < 0.5f) return;
    lastModeId = modeId; lastPrefHz = prefHz;
    Window w = getWindow(); WindowManager.LayoutParams p = w.getAttributes();
    p.preferredDisplayModeId = modeId; p.preferredRefreshRate = prefHz; w.setAttributes(p);
  }
  protected void onNewIntent(android.content.Intent i) { super.onNewIntent(i); if (i.getBooleanExtra("stop", false)) off(); if (i.getBooleanExtra("menu", false)) menu = true; int k = i.getIntExtra("key", 0); if (k > 0) key(k); if (i.getBooleanExtra("keys", false) && touch != null && frames() > 0) { soft.show(!soft.getShown()); devices(); } }
  /** Settings that count at once: the overlay, the volume keys, what HarmonyOS is told about the network, the time zone, performance tuning, PiP. */
  // 在 once() 的 boot 工作线程调用；与 net 的同步方法共用同一把锁，避免与网络回调并发写
  void changed() { long t = Store.confFile(this, id).lastModified(); if (t == confAt) return; confAt = t; droidmony.Settings old = conf; conf = Store.conf(this, id);
    if (net != null) synchronized (net) { net.conf = conf; // IMEI/MEID 取自 device.imei（空则回退 device.serial）；ril.cc 每次查询实时读 /dev/msh/modem 可热刷新，框架已缓存值重启后完全生效
      if (old == null || !old.get(droidmony.Identity.IMEI).equals(conf.get(droidmony.Identity.IMEI)) || !old.get(droidmony.Identity.SERIAL).equals(conf.get(droidmony.Identity.SERIAL))) net.modem();
      boolean linkChanged = old == null;
      if (!linkChanged) {
        java.util.Set<String> ks = new java.util.HashSet<>(old.getKeys()); ks.addAll(conf.getKeys());
        for (String k : ks) if (droidmony.Link.INSTANCE.isLinkKey(k) && !old.get(k).equals(conf.get(k))) { linkChanged = true; break; }
      }
      if (linkChanged) { net.save(); try { net.known(new File(root, "data/service/el1/public/wifi/device_config.conf")); } catch (IOException e) { } }
    } SharedFiles.update(this, id, conf.on("files.share"), name()); zone(); applyTuning(); h.post(() -> { plate(); pip(); applyOrientation(); if (conf.on("screen.awake")) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); }); }
  /** How the menu is opened is the same for all containers: looked up whenever this window comes to the front. The button is there as long as HarmonyOS has a picture. */
  volatile String way = "swipe"; Knob knob; void way() { way = Store.INSTANCE.app(this).get("menu"); knob(); }
  void knob() { h.post(() -> { if (knob != null) knob.setVisibility(!inPip && !way.equals("swipe") && frames() > 0 && (rec == null || !rec.official) ? View.VISIBLE : View.GONE); }); }
  void menu() { startActivity(new android.content.Intent(this, Menu.class).putExtra("device", id)); overridePendingTransition(0, 0); }
  void plate() { boolean on = !inPip && conf.on("overlay"); overlay.setVisibility(on ? View.VISIBLE : View.GONE); if (monitor != null) monitor.setOverlay(on); }
  volatile boolean inPip; boolean fixed;
  /** Where HarmonyOS may go on in a small window, its picture keeps the size it has: Android then makes it smaller by itself, and nothing flashes. Else the size is the window's, as always. */
  void fix(boolean on) { if (on == fixed || view == null) return; fixed = on; if (!on) view.getHolder().setSizeFromLayout(); else if (view.getWidth() > 0 && view.getHeight() > 0) view.getHolder().setFixedSize(view.getWidth(), view.getHeight()); }
  void pip() {
    if (inPip || isFinishing() || isDestroyed() || !getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) return;
    boolean want = Store.INSTANCE.app(this).on(droidmony.Settings.PIP) && frames() > 0 && (rec == null || !rec.official) && !refused; fix(want);
    int w = panelW, hh = panelH;
    if (panel != null && panel.getRotation() % 2 != 0) { w = panelH; hh = panelW; }
    if (w <= 0 || hh <= 0) { w = view != null ? view.getWidth() : 0; hh = view != null ? view.getHeight() : 0; }
    android.app.PictureInPictureParams.Builder b = new android.app.PictureInPictureParams.Builder().setAutoEnterEnabled(want).setSeamlessResizeEnabled(true);
    if (w > 0 && hh > 0) {
      double ratio = (double) w / hh;
      if (ratio < 100.0 / 239.0) b.setAspectRatio(new android.util.Rational(100, 239));
      else if (ratio > 239.0 / 100.0) b.setAspectRatio(new android.util.Rational(239, 100));
      else b.setAspectRatio(new android.util.Rational(w, hh));
    }
    if (view != null && view.getWidth() > 0 && view.getHeight() > 0) {
      android.graphics.Rect r = new android.graphics.Rect();
      view.getGlobalVisibleRect(r);
      if (!r.isEmpty()) b.setSourceRectHint(r);
    }
    try { setPictureInPictureParams(b.build()); } catch (IllegalStateException | IllegalArgumentException e) { android.util.Log.w("msh", "pip: " + e); }
  }
  @Override public void onPictureInPictureModeChanged(boolean on, android.content.res.Configuration c) {
    super.onPictureInPictureModeChanged(on, c);
    inPip = on;
    if (on) {
      if (soft != null && soft.getShown()) { soft.show(false); devices(); }
      if (overlay != null) overlay.setVisibility(View.GONE);
      if (knob != null) knob.setVisibility(View.GONE);
      if (wake != null) wake.setVisibility(View.GONE);
      if (text != null) text.setVisibility(View.GONE);
    } else {
      if (text != null) text.setVisibility(View.VISIBLE);
      plate();
      knob();
      WindowInsetsController ic = getWindow().getInsetsController();
      if (ic != null) { ic.hide(WindowInsets.Type.systemBars()); ic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); }
      pip(); if (view != null) view.requestLayout();
    }
  }
  /** Switches HarmonyOS off as its own power menu does, so that nothing is lost; after ten seconds without it. */
  void off() { if (asleep() == 0) keep(false); if (monitor != null) monitor.setPhase(droidmony.Stage.STOPPING); new Thread(() -> { orderly(); h.post(this::finishAndRemoveTask); }).start(); }
  volatile boolean logged; // HarmonyOS' log goes to a file
  void orderly() { java.lang.Process p = init; try { if (p != null && p.isAlive() && frames() > 0) { if (!logged) { java.lang.Process l = run(new File(base, "run/hilog.log"), rt, root.getPath(), "/system/bin/hilog", "hilog", "-x"); if (!l.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)) l.destroyForcibly(); } run(new File(base, "run/off.log"), rt, root.getPath(), "/system/bin/reboot", "reboot", "shutdown"); p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS); } } catch (Exception e) { } }
  public void onCreate(Bundle b) { super.onCreate(b); appCtx = getApplicationContext(); id = getIntent().getStringExtra("device"); if (id == null || !droidmony.Fleet.INSTANCE.valid(id)) id = Store.last(this); confAt = Store.confFile(this, id).lastModified(); conf = Store.conf(this, id); if (getIntent().getBooleanExtra("stop", false)) { left(true); finishAndRemoveTask(); return; } menu = getIntent().getBooleanExtra("menu", false);
    // Android's way back would end the app and HarmonyOS with it: it goes to HarmonyOS
    if (android.os.Build.VERSION.SDK_INT >= 33) getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, () -> { if (refused) finishAndRemoveTask(); else if (report.back()) { } else if (rec == null || !rec.back()) key(158); });
    pc = conf.getPc(); tablet = conf.getTablet(); applyOrientation(); FrameLayout f = new FrameLayout(this);
    if (pc) f.setBackgroundColor(0xff000000); if (pc && !conf.on("pc.full")) { f.setOnApplyWindowInsetsListener((x, i) -> { android.graphics.Insets c = i.getInsets(WindowInsets.Type.displayCutout()); x.setPadding(c.left, c.top, c.right, c.bottom); return i; }); } // the user wants nothing under the camera hole; else the whole screen is used
    SurfaceView v = view = new SurfaceView(this) {
      // before the picture goes small its size stays fixed (pip()), but it has to follow the window: turned, or beside another app
      @Override public void layout(int l, int t, int r, int b) { if (fixed && !inPip && !isInPictureInPictureMode() && r > l && b > t) getHolder().setFixedSize(r - l, b - t); super.layout(l, t, r, b); }
    }; v.getHolder().addCallback(this); v.setOnTouchListener(this); v.setPointerIcon(PointerIcon.getSystemIcon(this, PointerIcon.TYPE_NULL)); /* HarmonyOS draws its own */ v.setOnGenericMotionListener((x, e) -> touch != null && e.isFromSource(InputDevice.SOURCE_MOUSE) && mouse(e)); getSystemService(android.hardware.input.InputManager.class).registerInputDeviceListener(new android.hardware.input.InputManager.InputDeviceListener() { public void onInputDeviceAdded(int i) { devices(); } public void onInputDeviceRemoved(int i) { devices(); } public void onInputDeviceChanged(int i) { } }, h); v.addOnLayoutChangeListener((x, l, t, rr, bb, q, u, k, z) -> x.setSystemGestureExclusionRects(java.util.List.of(new android.graphics.Rect(0, 0, rr - l, bb - t)))); f.setLayoutDirection(View.LAYOUT_DIRECTION_LTR); /* places on HarmonyOS' screen are the same in every language */ f.addView(v); logo = new ImageView(this); logo.setBackgroundColor(0xff000000); logo.setScaleType(ImageView.ScaleType.FIT_CENTER); f.addView(logo, new FrameLayout.LayoutParams(-1, -1)); text = new TextView(this); text.setTextSize(9); text.setPadding(24, 100, 24, 24); f.addView(text); Say say = Store.say(this); wake = new Asleep(this, say, this::wake); overlay = new Overlay(this, say); overlay.setVisibility(View.GONE); FrameLayout.LayoutParams op = new FrameLayout.LayoutParams(-2, -2); overlay.setX(24 * getResources().getDisplayMetrics().density); overlay.setY(48 * getResources().getDisplayMetrics().density); f.addView(overlay, op); knob = new Knob(this, this::menu); knob.setVisibility(View.GONE); f.addView(knob); soft = new Keys(this, say, this::typed); f.addView(soft, new FrameLayout.LayoutParams(-1, -1)); f.addView(wake, new FrameLayout.LayoutParams(-1, -1)); report = new Report(this, say, this::finishAndRemoveTask, this::again); f.addView(report); setContentView(f);
    setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC); Window w = getWindow(); if (conf.on("screen.awake")) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); WindowManager.LayoutParams p = w.getAttributes(); p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
    w.setAttributes(p); applyDisplayRate(); w.setDecorFitsSystemWindows(false);
    WindowInsetsController c = w.getInsetsController(); if (c != null) { c.hide(WindowInsets.Type.systemBars()); c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE); }
    base = new File(getFilesDir(), id); root = new File(base, "root"); new File(base, "run").mkdirs(); applyTuning(); watch(); Running.begin(this, id); registerReceiver(zones, new android.content.IntentFilter(android.content.Intent.ACTION_TIMEZONE_CHANGED)); battery(registerReceiver(power, new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))); rt = getApplicationInfo().nativeLibraryDir + "/libmsh.so";
    if (!pc) {
      // The phone panel stays upright even if Android starts in landscape.
      android.graphics.Rect bounds = getWindowManager().getMaximumWindowMetrics().getBounds();
      if (panelW == 0) { panelW = Math.min(bounds.width(), bounds.height()); panelH = Math.max(bounds.width(), bounds.height()); }
      Display d = getDisplay();
      if (d != null) {
        Display.Mode mode = d.getMode(); natural = mode.getPhysicalWidth() > mode.getPhysicalHeight() ? 1 : 0;
        if (d.getDisplayId() == Display.DEFAULT_DISPLAY) orientation = new OrientationEventListener(this) {
          public void onOrientationChanged(int degrees) { int r = Panel.Companion.posture(degrees); if (r >= 0) posture((r + natural) % 4); }
        };
      }
      posture(rotation());
    }
    // the name of the Wi-Fi network is a location matter for Android: asked for once, and without it the network has a made-up name
    Store.colours(this, conf); cameras(new File(getFilesDir(), "camera.look").getPath()); ArrayList<String> want = new ArrayList<>(); // where one is refused, HarmonyOS does without it
    if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED && !getPreferences(0).getBoolean("asked", false)) { want.add(android.Manifest.permission.ACCESS_FINE_LOCATION); want.add(android.Manifest.permission.ACCESS_COARSE_LOCATION); }
    if (conf.on("camera.on") && checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED && !getPreferences(0).getBoolean("asked.camera", false)) want.add(android.Manifest.permission.CAMERA);
    if (conf.on("mic.on") && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED && !getPreferences(0).getBoolean("asked.mic", false)) want.add(android.Manifest.permission.RECORD_AUDIO);
    if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED && !getPreferences(0).getBoolean("asked.notes", false)) want.add(android.Manifest.permission.POST_NOTIFICATIONS);
    if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED && !getPreferences(0).getBoolean("asked.bt", false)) { want.add(android.Manifest.permission.BLUETOOTH_CONNECT); want.add(android.Manifest.permission.BLUETOOTH_SCAN); getPreferences(0).edit().putBoolean("asked.bt", true).apply(); }
    if (want.isEmpty()) answered.countDown(); else { getPreferences(0).edit().putBoolean("asked", true).putBoolean("asked.camera", true).putBoolean("asked.mic", true).putBoolean("asked.notes", true).apply(); requestPermissions(want.toArray(new String[0]), 1); }
    vibStart();
    sensorsInit();
    go(); }
  final java.util.concurrent.CountDownLatch answered = new java.util.concurrent.CountDownLatch(1); public void onRequestPermissionsResult(int c, String[] p, int[] r) { answered.countDown(); }
  /** The last picture, small, for the list of containers: made when HarmonyOS' screen is left, goes to sleep or is switched off, never in between. */
  SurfaceView view; protected void onResume() { super.onResume(); pip(); }
  protected void onPause() { super.onPause(); keep(false); }
  void keep(boolean asleep) { if (width == 0 || frames() == 0 || rec != null && rec.official) return; long q = hold(asleep); if (q == 0) return; int ww = panelW, hh = panelH; double k = Math.min(1, 720.0 / Math.max(ww, hh)); int w = (int) (ww * k), n = (int) (hh * k);
    new Thread(() -> { int[] p = new int[w * n]; shot(q, p, w, n); long sum = 0; for (int i = 0; i < p.length; i += 7) sum += (p[i] >> 16 & 255) + (p[i] >> 8 & 255) + (p[i] & 255); if (sum / (p.length / 7 + 1) < 6) return; /* black: the one before says more */
      if (asleep) { /* HarmonyOS darkens its screen before it goes off: made as light again as it was */ int[] c = new int[256]; for (int v : p) c[Math.max(v >> 16 & 255, Math.max(v >> 8 & 255, v & 255))]++; int top = 255, many = 0; while (top > 24 && (many += c[top]) < p.length / 100) top--; if (top < 200) for (int i = 0; i < p.length; i++) { int v = p[i]; p[i] = 0xff000000 | Math.min(255, (v >> 16 & 255) * 235 / top) << 16 | Math.min(255, (v >> 8 & 255) * 235 / top) << 8 | Math.min(255, (v & 255) * 235 / top); } }
      synchronized (Main.class) { File f = Store.picture(this, id), x = new File(f.getPath() + ".new"); try (OutputStream o = new FileOutputStream(x)) { android.graphics.Bitmap.createBitmap(p, w, n, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, o); } catch (IOException e) { return; } x.renameTo(f); } }).start(); }
  // HarmonyOS' screen in small in Droidmony's pages: HarmonyOS draws into the page's own surface while this one is not seen, so nothing is copied. While this one is seen there is no other.
  // One brightness for both (shared Glow): Android's goes to HarmonyOS through dev/msh/brightness, HarmonyOS' slider changes this window only.
  static final droidmony.Glow both = new droidmony.Glow(); static volatile float glow = -1; static boolean glows;
  final android.database.ContentObserver sky = new android.database.ContentObserver(h) { public void onChange(boolean self) { sky(); } };
  void sky() {
    try { int id = android.content.res.Resources.getSystem().getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android"), most = id == 0 ? 255 : Math.max(1, getResources().getInteger(id));
      int had = android.provider.Settings.System.getInt(getContentResolver(), "screen_brightness"), n; synchronized (both) { n = both.android(Math.min(1f, had / (float) most), SystemClock.elapsedRealtime()); if (had != level) { level = had; glow = -1; } }
      File d = new File(root, "dev/msh"), f = new File(d, "brightness"); d.mkdirs(); if (!Store.read(f).equals("" + n)) put(f, "" + n); glow(); }
    catch (Exception e) { android.util.Log.w("msh", "brightness", e); } }
  static int level = -1;
  void glow() { WindowManager.LayoutParams p = getWindow().getAttributes(); if (p.screenBrightness != glow) { p.screenBrightness = glow; getWindow().setAttributes(p); } }
  static synchronized void follow() { if (glows) return; glows = true; Thread t = new Thread(() -> { while (true) { int v = brightness(); synchronized (both) { glow = both.harmony(v, SystemClock.elapsedRealtime()); } Main m = now; if (m != null) m.h.post(m::glow); SystemClock.sleep(16); /* it comes in many small steps */ } }, "brightness"); t.setDaemon(true); t.start(); }
  static volatile Main now; static int panelW, panelH, dots; static int whose; /* 1: this window's, 2: the page's */ static boolean seen; static final Object turnOf = new Object();
  Panel panel; int natural, pose = -1; OrientationEventListener orientation;
  void posture(int r) {
    if (pose == r) return;
    File dir = new File(root, "dev/msh"); dir.mkdirs();
    try { put(new File(dir, "rotation"), Integer.toString(r)); pose = r; }
    catch (IOException e) { android.util.Log.w("msh", "rotation", e); }
  }
  int rotation() { if (pc) return 0; Display d = getDisplay(); return d != null ? (d.getRotation() + natural) % 4 : (pose >= 0 ? pose : 0); }
  // A half turn does not resize the surface.
  int lastHz;
  final DisplayManager.DisplayListener displays = new DisplayManager.DisplayListener() {
    public void onDisplayAdded(int id) { }
    public void onDisplayRemoved(int id) { }
    public void onDisplayChanged(int id) {
      Display d = getDisplay(); if (d == null || d.getDisplayId() != id) return;
      int hz = Math.round(d.getMode().getRefreshRate());
      if (hz >= 30 && hz != lastHz) { lastHz = hz; synchronized (turnOf) { if (whose == 1) rate(hz); } }
      if (panel == null) return;
      if (pc) lies(d.getRotation() * 90);
      else if (panel.getRotation() != rotation()) view.postOnAnimation(() -> view.post(() -> {
        // Give surfaceChanged first chance to supply the new size.
        if (now == Main.this && seen && whose == 1 && panel.getRotation() != rotation() && view.getHolder().getSurface().isValid()) surfaceChanged(view.getHolder(), 0, width, height);
      }));
    }
  };
  protected void onStart() { super.onStart(); way(); follow(); sky(); pip(); getContentResolver().registerContentObserver(android.provider.Settings.System.getUriFor("screen_brightness"), false, sky); synchronized (turnOf) { now = this; seen = true; }
    getSystemService(DisplayManager.class).registerDisplayListener(displays, h);
    if (orientation != null && orientation.canDetectOrientation()) orientation.enable();
  }
  protected void onStop() {
    getContentResolver().unregisterContentObserver(sky);
    if (orientation != null) orientation.disable();
    getSystemService(DisplayManager.class).unregisterDisplayListener(displays);
    super.onStop(); synchronized (turnOf) { seen = false; }
  }
  static boolean mini(Surface s) { synchronized (turnOf) { if (s == null) { if (whose == 2) { if (now != null && asleep() == 0) now.keep(false); surface(null, 0, 0, 0, 0, 0, 0, 0); whose = 0; } return false; } if (seen || whose == 1 || panelW == 0 || now == null || now.rec != null && now.rec.official) return false; surface(s, panelW, panelH, 30, dots, panelW, panelH, 0); whose = 2; return true; } }
  public void surfaceCreated(SurfaceHolder h) { }
  public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
    if (w <= 0 || h <= 0 || pc && w < h) return;
    boolean resized = width > 0 && (width != w || height != h);
    int r = rotation(); Display d = getDisplay();
    if (pc) { if (d != null) lies(d.getRotation() * 90); }
    else if (pose < 0 || panel != null && panel.getRotation() != r) posture(r);
    synchronized (turnOf) {
      if (pc && panelW == 0) { panelW = w; panelH = h; }
      width = w; height = h; panel = new Panel(panelW, panelH, w, h, r); mknown = false;
      // Panel 输出始终以物理面板 (panelW, panelH) 为坐标空间，input0/size 必须与其一致
      if (tablet && resized && touch != null && root != null && panelW > 0 && panelH > 0) try { put(new File(root, "sys/devices/virtual/input/input0/size"), panelW + " " + panelH); } catch (IOException e) { }
      android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
      dots = pc ? Panel.Companion.physicalPpi(dm.xdpi, dm.ydpi, dm.densityDpi) : dm.densityDpi; whose = 1;
      int hz = d != null ? Math.round(d.getMode().getRefreshRate()) : (lastHz > 0 ? lastHz : 60); lastHz = hz;
      surface(holder.getSurface(), w, h, hz, dots, panelW, panelH, r);
    }
    sized.countDown();
    this.h.post(this::pip);
  }
  public void surfaceDestroyed(SurfaceHolder h) { synchronized (turnOf) { if (whose == 1) { surface(null, 0, 0, 0, 0, 0, 0, 0); whose = 0; } } }
  volatile boolean refused; // the container could not be started and says why: back leaves
  Report report;
  /** The same start again, after one that was refused. */
  void again() { if (!refused) return; refused = false; report.hide(); watch(); Running.begin(this, id); go(); }
  /** What is to be told instead of HarmonyOS' picture; found while it starts, shown when all of it has ended. */
  volatile Refusal bad;
  void refuse(Refusal no) { h.post(() -> { if (isFinishing()) return; refused = true; text.setText(""); logo.setVisibility(View.GONE); logo.setImageDrawable(null); report.refuse(name(), no); monitor.end(); Running.end(this); }); }
  /** Droidmony's files in the container are of another version. Before they are replaced the user has five seconds to say no; without a yes nothing is touched and HarmonyOS is not started. */
  final Installer.Eye eye = new Installer.Eye() {
    public boolean may(String name) { java.util.concurrent.CompletableFuture<Boolean> f = new java.util.concurrent.CompletableFuture<>(); h.post(() -> { if (isFinishing()) f.complete(false); else report.soon(name, version(), 5, yes -> { f.complete(yes); return kotlin.Unit.INSTANCE; }); }); try { return f.get(); } catch (Exception e) { return false; } }
    public void see(String of, droidmony.Upgrade.Part p, int n, int all, float whole) { h.post(() -> report.progress(of, version(), p, n, all, whole)); } };
  String version() { return Installer.INSTANCE.version(this).split(" ")[0]; }
  void watch() { monitor = new Monitor(this, id, () -> frames(), () -> rec != null && rec.official, s -> { h.post(() -> overlay.show(s)); return kotlin.Unit.INSTANCE; }); plate(); monitor.start(); }
  void go() { bad = null; new Thread(() -> { try { boot(); } catch (Exception e) { android.util.Log.w("msh", "start", e); if (isFinishing()) return; if (init != null) init.destroyForcibly(); if (helper != null) helper.destroyForcibly(); left(true); init = helper = null; refuse(Refusal.of(this, e.getMessage() == null ? e.toString() : e.getMessage())); } }).start(); }
  void show(String t) { h.post(() -> text.setText(t)); }
  /** What a real device's boot loader shows until the system draws: the maker's logo out of the firmware's own oemlogo.mbn (a gzipped BMP behind a header, 16 bits a dot, rows sometimes longer than its header says); black if there is none. */
  /** 兼容 Android 12 (API 31) 且带上限的有界流读取，避免使用 API 33 的 readAllBytes() 以及畸形压缩包 OOM。 */
  static byte[] readBounded(InputStream i, int max) throws IOException { ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] b = new byte[8192]; int n; while ((n = i.read(b, 0, Math.min(b.length, max - o.size()))) > 0) { o.write(b, 0, n); if (o.size() >= max) break; } return o.toByteArray(); }
  ImageView logo; void logo(boolean on) { if (!on) { h.post(() -> { logo.setVisibility(View.GONE); logo.setImageDrawable(null); }); return; } android.graphics.Bitmap b = null; try { byte[] a = java.nio.file.Files.readAllBytes(new File(root, "sys_prod/resource/media/logo/oemlogo.mbn").toPath()); int o = 0; while (o < a.length - 3 && !(a[o] == 0x1f && a[o + 1] == (byte) 0x8b && a[o + 2] == 8)) o++; byte[] p; try (InputStream i = new java.util.zip.GZIPInputStream(new ByteArrayInputStream(a, o, a.length - o))) { p = readBounded(i, 16 << 20); }
      java.nio.ByteBuffer d = java.nio.ByteBuffer.wrap(p).order(java.nio.ByteOrder.LITTLE_ENDIAN); int from = d.getInt(10), w = d.getInt(18), hh = d.getInt(22), n = Math.abs(hh), row = (p.length - from) / n / 2; if (d.getShort(28) == 16 && w > 0 && row >= w) { boolean six = false; for (int i = from + 1; i < p.length; i += 2) if (p[i] < 0) { six = true; break; } int[] c = new int[w * n]; for (int y = 0; y < n; y++) for (int x = 0; x < w; x++) { int q = d.getShort(from + ((hh < 0 ? y : n - 1 - y) * row + x) * 2) & 0xffff, r = six ? q >> 11 : q >> 10 & 31, g = six ? (q >> 5 & 63) * 255 / 63 : (q >> 5 & 31) * 255 / 31; c[y * w + x] = 0xff000000 | r * 255 / 31 << 16 | g << 8 | (q & 31) * 255 / 31; } b = android.graphics.Bitmap.createBitmap(c, w, n, android.graphics.Bitmap.Config.ARGB_8888); } } catch (IOException | RuntimeException e) { }
    android.graphics.Bitmap z = b; h.post(() -> { logo.setImageBitmap(z); logo.setVisibility(View.VISIBLE); }); }
  final java.nio.ByteBuffer evBuf = java.nio.ByteBuffer.allocate(24 * 128).order(java.nio.ByteOrder.LITTLE_ENDIAN);
  java.lang.Process run(File out, String... a) throws IOException { return run(out, Collections.emptyMap(), a); }
  java.lang.Process run(File out, Map<String, String> env, String... a) throws IOException { ProcessBuilder p = new ProcessBuilder(a); p.environment().clear(); p.environment().put("PATH", "/system/bin:/bin"); if (env != null) p.environment().putAll(env); p.redirectErrorStream(true); out.delete(); p.redirectOutput(ProcessBuilder.Redirect.appendTo(out)); return p.start(); }
  void dirs() { for (String d : "log mnt/sandbox mnt/data updater eng_system eng_chipset module_update dev/unix/socket dev/memcg dev/cpuset dev/cpuctl dev/__parameters__ dev/shm data/cache/msh_shaders storage config cust data tmp sys".split(" ")) new File(root, d).mkdirs(); new File(base, "run").mkdirs(); }
  static void wipe(File f) { File[] l = f.listFiles(); if (l != null) for (File x : l) { if (!java.nio.file.Files.isSymbolicLink(x.toPath())) wipe(x); x.delete(); } }
  static FileDescriptor touch, keys; static int down;
  /** 仅平板模式向 HarmonyOS 暴露手写笔能力位并写入 pen 标记；普通手机保持纯净电容屏避免干扰多指识别。 */
  void touchscreen() throws Exception { File in = new File(root, "dev/input"), sys = new File(root, "sys"), cl = new File(sys, "class/input"), ch = new File(sys, "dev/char"); wipe(in); wipe(new File(sys, "dev")); wipe(new File(sys, "devices/virtual/input")); wipe(cl); for (File f : new File[]{in, ch, cl}) f.mkdirs(); down = 0; penState = 0; java.util.Arrays.fill(slotId, -1);
    String cap = tablet ? "PROP=2\nEV=b\nKEY=403 0 0 0 0 0\nABS=6e38000001000003\n" : "PROP=2\nEV=b\nKEY=400 0 0 0 0 0\nABS=260800000000003\n";
    touch = device(0, "msh touch screen", cap);
    if (tablet) put(new File(sys, "devices/virtual/input/input0/pen"), "1\n");
    put(new File(sys, "devices/virtual/input/input0/size"), panelW + " " + panelH); keys = device(1, "msh keys", "PROP=0\nEV=3\nKEY=40000000 1e000000000000 0\n"); board = mouse = null; devices(); }
  FileDescriptor device(int n, String name, String what) throws Exception { File dev = new File(root, "sys/devices/virtual/input/input" + n), ev = new File(dev, "event" + n); ev.mkdirs(); put(new File(dev, "name"), name + "\n"); put(new File(dev, "uevent"), "PRODUCT=6/1/1/1\nNAME=\"" + name + "\"\nPHYS=\"msh/input" + n + "\"\n" + what); put(new File(ev, "uevent"), "MAJOR=13\nMINOR=" + (64 + n) + "\nDEVNAME=input/event" + n + "\n"); put(new File(ev, "dev"), "13:" + (64 + n) + "\n");
    Os.symlink("../../../../../class/input", dev + "/subsystem"); Os.symlink("../../../../../../class/input", ev + "/subsystem"); Os.symlink("../../devices/virtual/input/input" + n, root + "/sys/class/input/input" + n); Os.symlink("../../devices/virtual/input/input" + n + "/event" + n, root + "/sys/class/input/event" + n); Os.symlink("../../devices/virtual/input/input" + n + "/event" + n, root + "/sys/dev/char/13:" + (64 + n));
    String p = root + "/dev/input/event" + n; Os.mkfifo(p, 0600); Os.chmod(p, 01660 | n); return Os.open(p, OsConstants.O_RDWR | OsConstants.O_NONBLOCK, 0); }
  /** HarmonyOS switched its screen off: the last picture would stay as if it had hung, so say so and offer a slider that presses the power button. */
  Asleep wake; void wake() { key(116); }
  /** A key of HarmonyOS' own: 116 is the power button, 158 the way back; the volume keys (113 to 115) come as they are pressed. */
  void key(int code) { new Thread(() -> { for (int v = 1; v >= 0; v--) { java.nio.ByteBuffer o = java.nio.ByteBuffer.allocate(48).order(java.nio.ByteOrder.LITTLE_ENDIAN); long t = System.nanoTime(); ev(o, t, 1, code, v); ev(o, t, 0, 0, 0); try { Os.write(keys, o.array(), 0, 48); Thread.sleep(80); } catch (Exception x) { } } }).start(); }
  // ---- a keyboard and a mouse ---- HarmonyOS gets them when Android has them, by cable, Bluetooth or from another program, and loses them with Android: with a keyboard there it keeps its own off the screen.
  static FileDescriptor board, mouse; static final java.util.TreeSet<Integer> held = new java.util.TreeSet<>(); static long ready; static int buttons, mx, my; // ready: HarmonyOS drops what a new device says before it has looked at it, so that waits
  static boolean mknown; static float wheel, wide;
  synchronized FileDescriptor have(boolean kb, boolean yes) { FileDescriptor d = kb ? board : mouse; if (yes == (d != null) || touch == null) return d; int n = kb ? 2 : 3; try {
      if (yes) d = device(n, kb ? "msh keyboard" : "msh mouse", kb ? "PROP=0\nEV=100003\nKEY=1ffffffffffffff ffffffffffffffff ffffffffffffffff fffffffffffffffe\n" : "PROP=0\nEV=7\nKEY=1f0000 0 0 0 0\nREL=1943\n");
      else { new File(root, "dev/input/event" + n).delete(); Os.close(d); d = null; for (String s : new String[]{"class/input/input" + n, "class/input/event" + n, "dev/char/13:" + (64 + n)}) new File(root, "sys/" + s).delete(); File s = new File(root, "sys/devices/virtual/input/input" + n); wipe(s); s.delete(); }
    } catch (Exception x) { android.util.Log.i("msh", "input device " + n + ": " + x); return null; } if (d != null) ready = SystemClock.uptimeMillis() + 1200; if (kb) { board = d; held.clear(); } else { mouse = d; mknown = false; buttons = 0; } return d; }
  /** Droidmony's keyboard on the screen: for HarmonyOS it is the same one as a keyboard by cable. 0: it was closed. */
  Keys soft; void typed(int c, boolean on) { if (c == 0) { devices(); return; } FileDescriptor b = have(true, true); if (on ? held.add(c) : held.remove(c)) send(b, 1, c, on ? 1 : 0); }
  void devices() { boolean k = soft != null && soft.getShown(), m = false; for (int i : InputDevice.getDeviceIds()) { InputDevice d = InputDevice.getDevice(i); if (d == null || d.isVirtual() || !d.isExternal()) continue; k |= d.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC; m |= d.supportsSource(InputDevice.SOURCE_MOUSE); } have(true, k); have(false, m); }
  void send(FileDescriptor d, int... e) { if (d == null) return; long now = SystemClock.uptimeMillis(); if (now < ready) h.postAtTime(() -> { if (d == board || d == mouse) tell(d, e); }, ready); else tell(d, e); }
  static void tell(FileDescriptor d, int... e) { java.nio.ByteBuffer o = java.nio.ByteBuffer.allocate(24 * (e.length / 3 + 1)).order(java.nio.ByteOrder.LITTLE_ENDIAN); long t = System.nanoTime(); for (int i = 0; i < e.length; i += 3) ev(o, t, e[i], e[i + 1], e[i + 2]); ev(o, t, 0, 0, 0); try { Os.write(d, o.array(), 0, o.position()); } catch (Exception x) { } }
  /** Android's names of the keys -> the kernel's, for keyboards that are a program and have no numbers of their own. From KEYCODE_0 on; 0: none. */
  static final short[] CODE = new short[173]; static { int[][] r = {{7, 11, 2, 3, 4, 5, 6, 7, 8, 9, 10}, {19, 103, 108, 105, 106, 28}, {29, 30, 48, 46, 32, 18, 33, 34, 35, 23, 36, 37, 38, 50, 49, 24, 25, 16, 19, 31, 20, 22, 47, 17, 45, 21, 44, 51, 52, 56, 100, 42, 54, 15, 57}, {66, 28, 14, 41, 12, 13, 26, 27, 43, 39, 40, 53}, {92, 104, 109}, {111, 1, 111, 29, 97, 58, 70, 125, 126}, {120, 99, 119, 102, 107, 110}, {131, 59, 60, 61, 62, 63, 64, 65, 66, 67, 68, 87, 88, 69, 82, 79, 80, 81, 75, 76, 77, 71, 72, 73, 98, 55, 74, 78, 83, 121, 96, 117}}; for (int[] q : r) for (int i = 1; i < q.length; i++) CODE[q[0] + i - 1] = (short) q[i]; }
  public boolean dispatchKeyEvent(KeyEvent e) { int k = e.getKeyCode(), a = e.getAction(); InputDevice d = e.getDevice(); if (rec != null && rec.key(k, a == KeyEvent.ACTION_DOWN)) return true; if (k == KeyEvent.KEYCODE_VOLUME_UP && a == KeyEvent.ACTION_UP) h.removeCallbacks(volumeHeld); if (k == KeyEvent.KEYCODE_VOLUME_UP && a == KeyEvent.ACTION_DOWN && rec != null && frames() == 0) { if (e.getRepeatCount() == 0) h.postDelayed(volumeHeld, 1000); return true; } int loud = k == KeyEvent.KEYCODE_VOLUME_UP ? 115 : k == KeyEvent.KEYCODE_VOLUME_DOWN ? 114 : k == KeyEvent.KEYCODE_VOLUME_MUTE ? 113 : 0; if (loud != 0 && keys != null && frames() > 0 && conf.on("volume.keys")) { if (a == KeyEvent.ACTION_DOWN ? e.getRepeatCount() == 0 && held.add(loud) : a == KeyEvent.ACTION_UP && held.remove(loud)) tell(keys, 1, loud, a == KeyEvent.ACTION_DOWN ? 1 : 0); return true; }
    if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_HOME || k == KeyEvent.KEYCODE_POWER || k >= KeyEvent.KEYCODE_VOLUME_UP && k <= KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE || touch == null) return super.dispatchKeyEvent(e);
    if (a == KeyEvent.ACTION_MULTIPLE) return super.dispatchKeyEvent(e); boolean real = d != null && !d.isVirtual(); int c = real && e.getScanCode() > 0 && e.getScanCode() < 249 ? e.getScanCode() : k < 0 || k >= CODE.length ? 0 : CODE[k]; int shifted = real ? 0 : k == 77 ? 3 : k == 17 ? 9 : k == 18 ? 4 : k == 81 ? 13 : 0; if (shifted != 0) { if (a == KeyEvent.ACTION_DOWN) { FileDescriptor b = have(true, true); send(b, 1, 42, 1); send(b, 1, shifted, 1); send(b, 1, shifted, 0); send(b, 1, 42, 0); } return true; }
    if (c == 0) return super.dispatchKeyEvent(e); boolean on = a == KeyEvent.ACTION_DOWN; FileDescriptor b = have(true, true); /* first: a new one forgets what was held */ if (on ? held.add(c) : held.remove(c)) send(b, 1, c, on ? 1 : 0); return true; }
  void release() { for (int c : held) if (c >= 113 && c <= 115) tell(keys, 1, c, 0); else send(board, 1, c, 0); held.clear(); for (int i = 0; i < 5; i++) if ((buttons >> i & 1) != 0) send(mouse, 1, 0x110 + i, 0); buttons = 0; }
  public void onWindowFocusChanged(boolean f) { super.onWindowFocusChanged(f); if (!f) { if (soft != null) soft.letGo(); release(); } else mknown = false; }
  /** The mouse as steps from where it was; HarmonyOS takes them one to one (overlay/multimodalinput). At first it is pushed into the corner, so that both know where it is. */
  boolean mouse(MotionEvent e) { if (panel == null) return false; FileDescriptor d = have(false, true); int a = e.getActionMasked(); int x = panel.column(e.getX()), y = panel.row(e.getY()); if (!mknown) { send(d, 2, 0, -30000, 2, 1, -30000); mx = my = 0; mknown = true; } if (x != mx || y != my) { send(d, 2, 0, droidmony.Mouse.INSTANCE.step(mx, x, panel.getLastColumn()), 2, 1, droidmony.Mouse.INSTANCE.step(my, y, panel.getLastRow())); mx = x; my = y; }
    if (a == MotionEvent.ACTION_SCROLL) { float dy = e.getAxisValue(MotionEvent.AXIS_VSCROLL) * 120 + wheel, dx = e.getAxisValue(MotionEvent.AXIS_HSCROLL) * 120 + wide; int v = (int) dy, w = (int) dx; wheel = dy - v; wide = dx - w; if (v != 0) send(d, 2, 8, v / 120, 2, 11, v); if (w != 0) send(d, 2, 6, w / 120, 2, 12, w); return true; }
    int b = e.getButtonState() & 31; if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) b = 0; else if (b == 0 && (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE && (buttons & 1) != 0)) b = 1; for (int i = 0; i < 5; i++) if (((b ^ buttons) >> i & 1) != 0) send(d, 1, 0x110 + i, b >> i & 1); buttons = b; return true; }
  static void put(File f, String s) throws IOException { java.nio.file.Files.write(f.toPath(), s.getBytes()); }
  /** The fingers as the kernel tells them (multitouch protocol B): a slot for each finger, its number, its place. */
  /** Three fingers from the top (lying on its side: from the left) open Droidmony's menu. This is decided here for the whole window, before any view or HarmonyOS has
      the touch (shared/.../Swipe.kt): fingers in that part of the screen are kept for a moment, and given as they came if they turn out to be something else. */
  droidmony.Swipe swipe; final ArrayList<MotionEvent> kept = new ArrayList<>(); MotionEvent laid; boolean judging; final Runnable still = () -> { if (swipe.still()) giveBack(); }, late = () -> { if (swipe.late()) giveBack(); };
  public boolean dispatchTouchEvent(MotionEvent e) { return three(e) || super.dispatchTouchEvent(e); }
  boolean three(MotionEvent e) { if (inPip) return false; int a = e.getActionMasked(), n = e.getPointerCount(), ai = e.getActionIndex(); if (swipe == null) swipe = new droidmony.Swipe(getResources().getDisplayMetrics().density);
    int tt = e.getToolType(ai); if (tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER) return false;
    if (a == MotionEvent.ACTION_DOWN) { drop(); judging = touch != null && frames() > 0 && !way.equals("button") && (rec == null || !rec.official) && !e.isFromSource(InputDevice.SOURCE_MOUSE) && wake.getVisibility() != View.VISIBLE && report.getVisibility() != View.VISIBLE; }
    if (judging && (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_POINTER_DOWN) && laid == null && !swipe.getTaken() && soft.over(e.getX(ai), e.getY(ai))) { judging = false; giveBack(); } /* typing: Ctrl, Alt and a third key are no gesture */ if (!judging) return false;
    float[] x = new float[n], y = new float[n]; for (int i = 0; i < n; i++) { x[i] = e.getX(i); y[i] = e.getY(i); } View v = getWindow().getDecorView(); boolean end = a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL;
    switch (swipe.see(x, y, v.getWidth(), v.getHeight(), a != MotionEvent.ACTION_MOVE, end)) {
      case PASS: return false;
      case WAIT: kept.add(MotionEvent.obtain(e)); if (a != MotionEvent.ACTION_MOVE) { h.removeCallbacks(late); h.postDelayed(late, droidmony.Swipe.PATIENCE); } return true;
      case GIVE: case BACK: if (a != MotionEvent.ACTION_CANCEL) giveBack(); drop(); return false;
      case TAKE: h.removeCallbacks(late); if (swipe.getGiven()) { callOff(e); laid = MotionEvent.obtain(e); } else kept.add(MotionEvent.obtain(e)); h.postDelayed(still, 300); return true;
      case OPEN: drop(); callOff(e); v.performHapticFeedback(HapticFeedbackConstants.GESTURE_START); menu(); return true;
      default: return true; } }
  void callOff(MotionEvent e) { MotionEvent c = MotionEvent.obtain(e); c.setAction(MotionEvent.ACTION_CANCEL); super.dispatchTouchEvent(c); c.recycle(); }
  void drop() { h.removeCallbacks(still); h.removeCallbacks(late); for (MotionEvent k : kept) k.recycle(); kept.clear(); if (laid != null) laid.recycle(); laid = null; }
  /** What was kept, as it came; or, if the first fingers had been called off, all of them anew. */
  void giveBack() { for (MotionEvent k : kept) super.dispatchTouchEvent(k); MotionEvent s = laid; if (s != null) { int n = s.getPointerCount(); long now = SystemClock.uptimeMillis(); MotionEvent.PointerProperties[] p = new MotionEvent.PointerProperties[n]; MotionEvent.PointerCoords[] c = new MotionEvent.PointerCoords[n]; for (int i = 0; i < n; i++) { s.getPointerProperties(i, p[i] = new MotionEvent.PointerProperties()); s.getPointerCoords(i, c[i] = new MotionEvent.PointerCoords()); }
      for (int i = 0; i < n; i++) { MotionEvent d = MotionEvent.obtain(now, now, i == 0 ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_POINTER_DOWN | i << MotionEvent.ACTION_POINTER_INDEX_SHIFT, i + 1, p, c, s.getMetaState(), s.getButtonState(), s.getXPrecision(), s.getYPrecision(), s.getDeviceId(), s.getEdgeFlags(), s.getSource(), s.getFlags()); super.dispatchTouchEvent(d); d.recycle(); } } drop(); }
  /** HarmonyOS' input service knows fingers that come, move and go, and drops the news of one that is called off. So those it already has leave in a way that means nothing: a step away, after which
      it is no tap and no long press any more, back to where they came down, which undoes what they scrolled, a rest, so that nothing flies on, and up. */
  static final float[] fromX = new float[10], fromY = new float[10], atX = new float[10], atY = new float[10]; static final int[] slotId = new int[10]; static int penState; int leaving; final Runnable leave = this::leave;
  static { java.util.Arrays.fill(slotId, -1); }
  static int slotOf(int pid, boolean alloc) {
    for (int s = 0; s < 10; s++) if ((down >> s & 1) != 0 && slotId[s] == pid) return s;
    if (!alloc) return -1;
    for (int s = 0; s < 10; s++) if ((down >> s & 1) == 0) { slotId[s] = pid; return s; }
    return -1;
  }
  static int pressOf(float p, boolean pen) { return !pen && p <= 0f ? 1024 : Math.max(1, Math.min(4095, Math.round(p * 4095f))); }
  static int sizeOf(float v) { return Math.max(1, Math.min(512, Math.round(v))); }
  void forgetFingers() { if (down != 0 && leaving == 0) { leaving = 1; leave(); } }
  void leave() { int k = leaving++; long t = SystemClock.uptimeMillis() * 1000000; java.nio.ByteBuffer o = evBuf; o.clear(); float step = 64 * getResources().getDisplayMetrics().density; boolean first = true, last = k > 10; if (last) leaving = 0;
    for (int s = 0; s < 10; s++) if ((down >> s & 1) != 0) { if (o.remaining() < 24 * 12) break; ev(o, t, 3, 0x2f, s); if (last) { ev(o, t, 3, 0x39, -1); slotId[s] = -1; continue; } if (k > 1) { atX[s] = fromX[s] + (k & 1); /* a finger that does not move at all is not heard of, and its speed not either */ atY[s] = fromY[s]; } else if (Math.hypot(atX[s] - fromX[s], atY[s] - fromY[s]) < step) atY[s] = fromY[s] + (fromY[s] < step * 2 ? step : -step); place(o, t, Math.round(atX[s]), Math.round(atY[s]), 1024, 16, 16, 0, first, tablet); first = false; }
    if (last) { down = 0; ev(o, t, 1, 0x14a, 0); if (tablet) { if ((penState & 1) != 0) ev(o, t, 1, 0x140, 0); if ((penState & 2) != 0) ev(o, t, 1, 0x141, 0); } penState = 0; } send(o, t); if (!last) h.postDelayed(leave, k == 1 ? 40 : 16); }
  static void place(java.nio.ByteBuffer o, long t, int x, int y, int pr, int maj, int min, int tool, boolean first, boolean usePen) { ev(o, t, 3, 0x35, x); ev(o, t, 3, 0x36, y); ev(o, t, 3, 0x3a, pr); ev(o, t, 3, 0x30, maj); ev(o, t, 3, 0x31, min); if (usePen) ev(o, t, 3, 0x37, tool); if (first) { ev(o, t, 3, 0, x); ev(o, t, 3, 1, y); if (usePen) ev(o, t, 3, 0x18, pr); } }
  static void send(java.nio.ByteBuffer o, long t) { ev(o, t, 0, 0, 0); try { Os.write(touch, o.array(), 0, o.position()); } catch (Exception x) { } }
  public boolean onTouch(View v, MotionEvent e) { if (touch == null || panel == null) return true; if (v == view && e.getActionMasked() == MotionEvent.ACTION_DOWN && !panel.contains(e.getX(), e.getY())) return false; if (e.isFromSource(InputDevice.SOURCE_MOUSE) && (rec == null || !rec.official)) return mouse(e); return fingers(v, e); }
  boolean fingers(View v, MotionEvent e) {
    if (e.getActionMasked() == MotionEvent.ACTION_CANCEL) { forgetFingers(); return true; } /* Android has taken them for a gesture of its own */
    if (leaving > 0) { h.removeCallbacks(leave); leaving = 11; leave(); }
    int a = e.getActionMasked(), n = e.getPointerCount(), ai = e.getActionIndex();
    if (a == MotionEvent.ACTION_DOWN) v.requestUnbufferedDispatch(e);
    if (a == MotionEvent.ACTION_MOVE) {
      int hs = e.getHistorySize();
      int from = Math.max(0, hs - 4); // 最多回放最近 4 个历史采样点，避免 FIFO 拥堵丢掉抬手事件
      for (int hi = from; hi < hs; hi++) {
        java.nio.ByteBuffer ho = evBuf; ho.clear();
        long ht = e.getHistoricalEventTime(hi) * 1000000L; boolean any = false, prim = true;
        for (int i = 0; i < n; i++) {
          if (ho.remaining() < 24 * 12) break;
          int s = slotOf(e.getPointerId(i), false); if (s < 0) continue;
          int tt = e.getToolType(i); boolean pen = tablet && (tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER);
          float px = e.getHistoricalX(i, hi), py = e.getHistoricalY(i, hi);
          int x = v == view ? panel.x(px, py) : Math.max(0, Math.round(px)), y = v == view ? panel.y(px, py) : Math.max(0, Math.round(py));
          ev(ho, ht, 3, 0x2f, s);
          place(ho, ht, x, y, pressOf(e.getHistoricalPressure(i, hi), pen), sizeOf(e.getHistoricalTouchMajor(i, hi)), sizeOf(e.getHistoricalTouchMinor(i, hi)), pen ? 1 : 0, prim, tablet);
          atX[s] = x; atY[s] = y; prim = false; any = true;
        }
        if (any) send(ho, ht);
      }
    }
    java.nio.ByteBuffer o = evBuf; o.clear();
    long t = Build.VERSION.SDK_INT >= 34 ? e.getEventTimeNanos() : e.getEventTime() * 1000000L;
    int before = down, wantPen = 0; boolean prim = true;
    for (int i = 0; i < n; i++) {
      if (o.remaining() < 24 * 12) break;
      boolean up = a == MotionEvent.ACTION_UP || (a == MotionEvent.ACTION_POINTER_UP && i == ai);
      int s = slotOf(e.getPointerId(i), !up); if (s < 0) continue;
      boolean first = (down >> s & 1) == 0; if (up && first) continue;
      ev(o, t, 3, 0x2f, s);
      if (up) { ev(o, t, 3, 0x39, -1); down &= ~(1 << s); slotId[s] = -1; continue; }
      if (first) { ev(o, t, 3, 0x39, ++track & 0xffff); down |= 1 << s; }
      int tt = e.getToolType(i); boolean pen = tablet && (tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER);
      if (tablet) { if (tt == MotionEvent.TOOL_TYPE_STYLUS) wantPen |= 1; else if (tt == MotionEvent.TOOL_TYPE_ERASER) wantPen |= 2; }
      float px = e.getX(i), py = e.getY(i);
      int x = v == view ? panel.x(px, py) : Math.max(0, Math.round(px)), y = v == view ? panel.y(px, py) : Math.max(0, Math.round(py));
      place(o, t, x, y, pressOf(e.getPressure(i), pen), sizeOf(e.getTouchMajor(i)), sizeOf(e.getTouchMinor(i)), pen ? 1 : 0, prim, tablet);
      if (first) { fromX[s] = x; fromY[s] = y; } atX[s] = x; atY[s] = y; prim = false;
    }
    if ((before == 0) != (down == 0)) ev(o, t, 1, 0x14a, down == 0 ? 0 : 1);
    if (tablet) {
      if (down == 0) wantPen = 0;
      if ((wantPen & 1) != (penState & 1)) ev(o, t, 1, 0x140, (wantPen & 1) != 0 ? 1 : 0);
      if ((wantPen & 2) != (penState & 2)) ev(o, t, 1, 0x141, (wantPen & 2) != 0 ? 1 : 0);
      penState = wantPen;
    }
    send(o, t); return true;
  }
  static int track; static void ev(java.nio.ByteBuffer o, long t, int type, int code, int v) { o.putLong(t / 1000000000).putLong(t % 1000000000 / 1000).putShort((short) type).putShort((short) code).putInt(v); }
  @SuppressWarnings("deprecation") @android.annotation.SuppressLint("GestureBackNavigation")
  public void onBackPressed() { key(158); }  // older Androids; the newer ones ask the callback set in onCreate
  /** HarmonyOS' own description of the screen belongs to the phone the ROM was made for: size of things (phone 360dp, tablet 640dp, PC configurable) and the place of the camera hole come from this one. */
  void screen() throws IOException { File f = new File(root, "sys_prod/etc/window/resources/display_manager_config.xml"), o = new File(base, "display_manager_config.xml"); if (!f.exists()) return; if (!o.exists()) java.nio.file.Files.copy(f.toPath(), o.toPath());
    android.graphics.Rect b = getWindowManager().getMaximumWindowMetrics().getBounds(), k = null; int w = Math.min(b.width(), b.height()); Display d = getDisplay(); DisplayCutout c = d != null ? d.getCutout() : null; if (!pc && !tablet && c != null && b.width() < b.height() && !c.getBoundingRectTop().isEmpty()) k = c.getBoundingRectTop();
    android.util.DisplayMetrics dm = getResources().getDisplayMetrics(); int ppi = Panel.Companion.physicalPpi(dm.xdpi, dm.ydpi, dm.densityDpi);
    int logicalW = conf.logicalWidth(); int basePx = (pc || tablet) && width > 0 && height > 0 ? Math.min(width, height) : w;
    int dpiVal = pc ? Panel.Companion.pcDpi(Math.min(width, height), ppi, conf.get("pc.size")) : Math.max(80, Math.min(640, Math.round(basePx * 160f / Math.max(280, logicalW))));
    String s = new String(java.nio.file.Files.readAllBytes(o.toPath())); s = s.replaceFirst("<dpi>\\d+</dpi>", "<dpi>" + dpiVal + "</dpi>");
    s = s.replaceFirst("<cutoutArea>[^<]*<", "<cutoutArea>" + (k == null ? "0 0 0 0" : k.left + " " + k.top + " " + k.width() + " " + k.height()) + "<"); s = s.replaceFirst("<defaultDisplayCutoutPath>[^<]*<", "<defaultDisplayCutoutPath>" + (k == null ? "" : "M" + k.left + " " + k.top + " L" + k.right + " " + k.top + " v " + k.height() + " h -" + k.width() + " Z") + "<"); java.nio.file.Files.write(f.toPath(), s.getBytes());
    applyTuning();
    // the mouse: HarmonyOS makes its steps longer on a finer and on a larger screen; with this number one step is one dot
    f = new File(root, "system/etc/multimodalinput/pointer_motion_acceleration_config.json"); if (f.exists()) put(f, Store.read(f).replaceAll("\"standard_ppi\": [0-9.]+", String.format(Locale.ROOT, "\"standard_ppi\": %.4f", droidmony.Mouse.INSTANCE.standard(panelW, panelH, pc ? ppi : dm.densityDpi))));
    hibernate();
    // no HDR: HarmonyOS then draws everything else darker and expects the panel to shine brighter in return, which an Android app cannot order that way
    // the sound of the boot picture: without these lines it is off, or played at 0 of 15. HarmonyOS reads no parameters from vendor, so they go where it does look
    String bs = "/sys_prod/variant/region_comm/china/resource/media/audio/animationsounds/bootSound.ogg"; int hdr = conf.on("hdr") && android.os.Build.VERSION.SDK_INT >= 34 ? 1 : 0; boolean wd = conf.on(droidmony.Settings.WIRELESS_DEBUG); String hdcTcp = wd ? "enable" : "disable";
    // 对齐 hdcd.cfg/hdc.para 真实参数键，修复新装机或重置后 persist.hdc.mode.tcp 仍为 disable 导致轻启商店无法直装
    String hdcParams = "const.msh.hdc_tcp=" + hdcTcp + "\npersist.hdc.mode.tcp=" + hdcTcp + "\npersist.hdc.control=" + (wd ? "true" : "false") + "\npersist.hdc.control.shell=" + (wd ? "true" : "false") + "\npersist.hdc.control.file=" + (wd ? "true" : "false") + "\npersist.hdc.control.fport=" + (wd ? "true" : "false") + "\n";
    if (new File(root, "sys_prod/etc/param").isDirectory()) put(new File(root, "sys_prod/etc/param/msh.para"), "const.bootanimation.bootsound=15\npersist.graphic.bootsound.enabled=1\n" + (pc ? "" : "const.sys.radio.vendorlib.path=/vendor/lib64/libmsh_ril.z.so\n") + "const.graphics.rgba_1010108_supported=false\npersist.sys.graphic.hdrimage.enabled=" + hdr + "\npersist.sys.graphic.hdrvideo.enabled=" + hdr + "\n" + hdcParams + Store.read(Store.parameters(this, id)));
    applyHilogTune();
    f = new File(root, "sys_prod/etc/bootanimation/bootanimation_custom_config.json"); if (f.exists() && new File(root + bs).exists()) java.nio.file.Files.write(f.toPath(), new String(java.nio.file.Files.readAllBytes(f.toPath())).replaceAll("(\"cust.bootanimation.sounds\"\\s*:\\s*\")\"", "$1" + bs + "\"").getBytes());
    // recordings without the treatment made for the microphones of Huawei's own machines: it makes the sound of a room ten to twenty times louder
    f = new File(root, "sys_prod/etc/audio/audio_effect_config.xml"); if (f.exists()) put(f, Store.read(f).replaceAll("\\s*<devicePort type=\"DEVICE_TYPE_MIC\" effectChain=\"EFFECTCHAIN_(RECORD|TRANS|VOICE_MESSAGE)\"/>", ""));
    // HarmonyOS keeps volumes of its own (music, calls, alarms...), below Android's: the volume keys change those. An earlier Droidmony started the music at full: back to the firmware's value
    f = new File(root, "sys_prod/etc/audio/audio_volume_config.xml"); if (f.exists()) { String was = Store.read(f), now = was.replaceAll("(type=\"MUSIC\" minidx=\"0\" maxidx=\"15\" defaultidx=\")15", "$1" + (pc ? 8 : 5)); if (!now.equals(was)) put(f, now); } }
  /** 按配置幂等切换 ArkWeb 渲染后端（Mali 自动启用原生 Vulkan，规避 EGL/Zink GL_GUILTY_CONTEXT_RESET_KHR 导致浏览器与内嵌网页卡死）。 */
  static final String VK_BEGIN = "<!--msh-vk-->", VK_END = "<!--/msh-vk-->";
  static final Pattern VK_TAG = Pattern.compile("<enableVulkan>[^<]*</enableVulkan>");
  static final Pattern INIT_END = Pattern.compile("([ \\t]*)</initConfig>");

  static String webVulkanText(String orig, String mode, boolean mali) {
    if (orig == null || orig.isEmpty()) return orig == null ? "" : orig;
    boolean on = "on".equals(mode) || ("auto".equals(mode) && mali), off = "off".equals(mode);
    if (!on && !off) return orig;
    String tag = "<enableVulkan>" + (on ? "true" : "false") + "</enableVulkan>";
    if (orig.contains("<enableVulkan>")) return VK_TAG.matcher(orig).replaceAll(Matcher.quoteReplacement(tag));
    if (orig.contains("<enableVulkanConfig>")) {
      String ins = "<enableVulkanConfig>\n            " + VK_BEGIN + tag + VK_END;
      return orig.replaceFirst(Pattern.quote("<enableVulkanConfig>"), Matcher.quoteReplacement(ins));
    }
    Matcher im = INIT_END.matcher(orig);
    if (im.find()) {
      String ind = im.group(1);
      String block = ind + VK_BEGIN + "\n" + ind + "<enableVulkanConfig>\n" + ind + "    " + tag + "\n" + ind + "</enableVulkanConfig>\n" + ind + VK_END + "\n" + ind + "</initConfig>";
      return im.replaceFirst(Matcher.quoteReplacement(block));
    }
    return orig;
  }
  /** 只剥离带本方法起止标记的整块/单行，固件自带 enableVulkanConfig（哪怕只有一个子标签）绝不误剥。 */
  static String stripInjectedVulkan(String s) {
    if (s == null || s.isEmpty()) return "";
    int from = 0;
    while (true) {
      int a = s.indexOf(VK_BEGIN, from); if (a < 0) return s;
      int b = s.indexOf(VK_END, a + VK_BEGIN.length());
      if (b < 0) return s; // 找不到配对结束标记时不盲删，避免误伤后续内容
      int ls = s.lastIndexOf('\n', a); ls = ls < 0 ? 0 : ls + 1;
      int e = b + VK_END.length();
      if (s.startsWith("\r\n", e)) e += 2; else if (s.startsWith("\n", e)) e += 1;
      s = s.substring(0, ls) + s.substring(e);
      from = ls;
    }
  }
  static String sha256Hex(String s) {
    try {
      byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
      StringBuilder b = new StringBuilder(64); for (byte x : d) b.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16)); return b.toString();
    } catch (java.security.GeneralSecurityException e) { return Integer.toHexString(s.hashCode()); }
  }
  static String readText(File f) { try { return new String(java.nio.file.Files.readAllBytes(f.toPath()), java.nio.charset.StandardCharsets.UTF_8); } catch (IOException e) { return ""; } }
  static void applyWebVulkanFile(File f, File bakDir, String rel, String stamp, String mode, boolean mali) throws IOException {
    File bak = new File(bakDir, rel), stampFile = new File(bakDir, rel + ".stamp"), hashFile = new File(bakDir, rel + ".hash");
    String cur = readText(f);
    if (!bak.isFile() || !stampFile.isFile() || !stamp.equals(readText(stampFile).trim())) {
      // f 若仍是上次写出的内容（哈希未变，未被固件升级替换）且已有 bak，旧 bak 才是干净原文，不能把改过的 f 再存成原文
      String lastHash = readText(hashFile).trim(), clean = stripInjectedVulkan(cur);
      boolean ourLastWrite = bak.isFile() && !lastHash.isEmpty() && lastHash.equals(sha256Hex(cur));
      if (!ourLastWrite && !clean.isEmpty()) { bakDir.mkdirs(); put(bak, clean); }
      if (bak.isFile()) put(stampFile, stamp + "\n");
    }
    String orig = readText(bak);
    if (orig.isEmpty()) return;
    String want = webVulkanText(orig, mode, mali);
    if (!want.equals(cur)) put(f, want);
    String wantHash = sha256Hex(want);
    if (!wantHash.equals(readText(hashFile).trim())) put(hashFile, wantHash + "\n");
  }
  void applyHilogTune() {
    File f = new File(root, "system/etc/param/hilog.para");
    if (!f.isFile()) return;
    File bak = new File(base, "hilog.para.orig");
    try {
      String cur = readText(f);
      if (!bak.isFile() && !cur.isEmpty() && !cur.contains("# msh-hilog-tuned")) put(bak, cur);
      String orig = bak.isFile() ? readText(bak) : cur;
      if (orig.isEmpty()) return;
      String want;
      if (conf.on(droidmony.Settings.JOURNAL)) {
        want = orig;
      } else {
        want = orig
            .replaceAll("(?m)^hilog\\.loggable\\.global=.*$", "hilog.loggable.global=W")
            .replaceAll("(?m)^hilog\\.flowctrl\\.proc\\.on=.*$", "hilog.flowctrl.proc.on=true")
            .replaceAll("(?m)^hilog\\.flowctrl\\.domain\\.on=.*$", "hilog.flowctrl.domain.on=true")
            .replaceAll("(?m)^persist\\.sys\\.hilog\\.kmsg\\.on=.*$", "persist.sys.hilog.kmsg.on=false")
            .replaceAll("(?m)^hilog\\.buffersize\\.global=.*$", "hilog.buffersize.global=131072")
            .replaceAll("(?m)^hilog\\.buffersize\\.app=.*$", "hilog.buffersize.app=131072")
            .replaceAll("(?m)^hilog\\.buffersize\\.core=.*$", "hilog.buffersize.core=131072");
        if (!want.contains("# msh-hilog-tuned")) want += "\n# msh-hilog-tuned\n";
      }
      if (!want.equals(cur)) put(f, want);
    } catch (IOException e) {
      android.util.Log.w("msh", "hilog.para: " + e);
    }
  }
  void applyWebVulkan() {
    String mode = conf.get(droidmony.Settings.WEB_VULKAN);
    boolean mali = Limits.INSTANCE.getMali();
    List<File> targets = new ArrayList<>();
    File defCfg = new File(root, "system/etc/web/web_config.xml");
    if (defCfg.isFile()) targets.add(defCfg);
    File varDir = new File(root, "system/variant");
    File[] vars = varDir.listFiles();
    if (vars != null) {
      for (File v : vars) {
        File vc = new File(v, "base/etc/web/web_config.xml");
        if (vc.isFile()) targets.add(vc);
      }
    }
    File bakDir = new File(base, "web_config_bak");
    String fw = Store.firmware(base, conf);
    if (fw.isEmpty()) fw = Store.read(new File(root, "sys_prod/etc/param/hw_defaults.para"));
    // 指纹只取固件自身参数/版本与目标相对路径（不含会被本方法改写的 f 内容，避免自改后备份反复刷新）
    for (File f : targets) {
      try {
        String rel = root.toPath().relativize(f.toPath()).toString().replace('/', '_').replace('\\', '_');
        String stamp = sha256Hex(rel + "\n" + version() + "\n" + fw + "\n" + Store.read(new File(root, "system/etc/param/ohos.para")));
        applyWebVulkanFile(f, bakDir, rel, stamp, mode, mali);
      } catch (IOException e) {
        android.util.Log.w("msh", "web_config: " + f, e);
      }
    }
  }
  /** No suspend to disk: "Power off" on the computer's HarmonyOS tries that first, and only when it has failed, ten seconds and a login page later, it really switches off. The setting is taken from the firmware's file when the data are new, later it is in the settings' database (and its copy). */
  void hibernate() throws IOException { File f = new File(root, "sys_prod/etc/settings_data/default_settings.json"); if (f.exists()) { String was = Store.read(f), now = was.replaceAll("(\"settings.power.(?:enable_hibernate|hibernate_flag)\",\\s*\"value\"\\s*:\\s*\")1", "$10"); if (!now.contains("hibernate_flag")) now = now.replaceFirst("\\{\\s*\"name\": \"settings.power.enable_hibernate\"", "{ \"name\": \"settings.power.hibernate_flag\", \"value\": \"0\" },\n    $0"); if (!now.equals(was)) put(f, now); }
    for (String n : new String[]{"settingsdata.db", "settingsdata_slave.db"}) { f = new File(root, "data/app/el1/0/database/com.ohos.settingsdata/entry/rdb/" + n); if (f.exists()) try (android.database.sqlite.SQLiteDatabase d = android.database.sqlite.SQLiteDatabase.openDatabase(f.getPath(), null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE | android.database.sqlite.SQLiteDatabase.NO_LOCALIZED_COLLATORS | android.database.sqlite.SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING, x -> { })) { boolean on; try (android.database.Cursor c = d.rawQuery("select 1 from SETTINGSDATA where KEYWORD in ('settings.power.enable_hibernate','settings.power.hibernate_flag') and VALUE='1'", null)) { on = c.moveToFirst(); } if (on) d.execSQL("update SETTINGSDATA set VALUE='0' where KEYWORD in ('settings.power.enable_hibernate','settings.power.hibernate_flag')"); } catch (RuntimeException e) { android.util.Log.w("msh", "settings: " + e); } } }
  /**
   * The machine HarmonyOS thinks it is. The model, the country and the serial number are told as a Huawei boot loader does it, on the kernel's command line; what the user has changed is in a file that init reads before
   * the firmware's own ones (/proc/dsmm/dsl). The firmware's file, which an older Droidmony wrote into, gets its own text back.
   */
  void identity() throws IOException { File f = new File(root, "sys_prod/etc/param/hw_defaults.para"), o = new File(base, "hw_defaults.para"); if (f.exists()) { String own = Store.read(o); if (own.isEmpty()) java.nio.file.Files.copy(f.toPath(), o.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING); else if (!own.equals(Store.read(f))) put(f, own); }
    // the build number has a part for each package that belongs to a phone; those for the country and the preinstalled apps are not in the firmware's file, and HarmonyOS writes an error in their place if it is told they are there
    f = new File(root, "sys_prod/etc/xml/compose_package_content.xml"); String x = Store.read(f); if (x.contains(">yes<") && !new File(root, "preload/etc/param/meta.para").exists()) put(f, x.replace(">yes<", ">no<"));
    f = new File(root, ".fake/proc/dsmm/dsl"); f.getParentFile().mkdirs(); put(f, droidmony.Identity.INSTANCE.first(Store.firmware(base, conf), conf, droidmony.Params.INSTANCE.parse(Store.read(Store.parameters(this, id)))));
    // 开启无线调试（商店直装）时确保开发者模式为 true，修复旧容器或误关导致轻启商店报错
    if (conf.on(droidmony.Settings.WIRELESS_DEBUG)) { File dev = new File(root, ".fake/proc/dsmm/developer"); String ds = Store.read(dev); if (!ds.contains("=true")) { dev.getParentFile().mkdirs(); put(dev, "const.security.developermode.state=true\n"); } }
    f = new File(root, ".fake/proc/cmdline"); if (f.exists()) put(f, droidmony.Identity.INSTANCE.cmdline(Store.read(f), conf, zoneName(), Store.variant(root, conf), new File(root, "cust/hw/cn").isDirectory() ? "hw/cn" : "")); zone(); }
  String name() { String n = conf.get(droidmony.Settings.NAME); return n.isEmpty() ? "HarmonyOS" : n; }
  String zoneName() { String z = conf.get("zone"); return z.isEmpty() ? java.util.TimeZone.getDefault().getID() : z; }
  /** Android's time zone (or the one the user has chosen for this device), for drivers/helpers/zone.c, which tells HarmonyOS while it runs (the clock itself is Android's anyway). */
  void zone() { try { File d = new File(root, "dev/msh"); d.mkdirs(); File z = new File(d, "zone"); String t = zoneName() + "\n"; if (!Store.read(z).equals(t)) put(z, t); } catch (IOException e) { } }
  /** Writes a file in its place: the battery driver keeps these open. */
  static void over(File d, String n, String t) { try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(new File(d, n), "rw")) { byte[] b = t.getBytes(); f.write(b); f.setLength(b.length); } catch (IOException e) { } }
  /** Android's battery, where HarmonyOS' battery driver looks for a kernel's: written before the start and at every change. */
  void battery(android.content.Intent i) { if (i == null) return; File d = new File(root, "sys/class/power_supply"), b = new File(d, "battery"), c = new File(d, "usb"); b.mkdirs(); c.mkdirs(); int full = i.getIntExtra("scale", 100), now = i.getIntExtra("level", 50) * 100 / Math.max(1, full), plug = i.getIntExtra("plugged", 0); android.os.BatteryManager m = getSystemService(android.os.BatteryManager.class);
    int uah = m.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER), ua = m.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CURRENT_NOW); if (uah <= 0) uah = now * 40000; if (ua == Integer.MIN_VALUE) ua = 0; String[] state = {"Unknown", "Unknown", "Charging", "Discharging", "Not charging", "Full"}, health = {"Unknown", "Unknown", "Good", "Overheat", "Dead", "Over voltage", "Unspecified failure", "Cold"}; int s = i.getIntExtra("status", 1), h = i.getIntExtra("health", 1);
    String[] v = {"type", "Battery", "present", i.getBooleanExtra("present", true) ? "1" : "0", "status", state[s > 0 && s < 6 ? s : 1], "health", health[h > 0 && h < 8 ? h : 1], "technology", i.getStringExtra("technology") == null ? "Li-ion" : i.getStringExtra("technology"), "temp", "" + i.getIntExtra("temperature", 250), "voltage_now", "" + i.getIntExtra("voltage", 4000) * 1000L, "current_now", "" + ua, "current_avg", "" + ua, "charge_counter", "" + uah, "charge_now", "" + uah, "charge_full", "" + (now > 0 ? uah * 100L / now : 4000000), "capacity", "" + now};
    for (int k = 0; k < v.length; k += 2) over(b, v[k], v[k + 1] + "\n"); over(c, "type", (plug == 4 ? "Wireless" : plug == 1 ? "Mains" : "USB") + "\n"); over(c, "online", (plug != 0 ? "1" : "0") + "\n");
    StringBuilder u = new StringBuilder("change@/devices/platform/msh_battery/power_supply/battery\nACTION=change\nDEVPATH=/devices/platform/msh_battery/power_supply/battery\nSUBSYSTEM=power_supply\nPOWER_SUPPLY_NAME=battery\n"); for (int k = 0; k < v.length; k += 2) u.append("POWER_SUPPLY_").append(v[k].toUpperCase(Locale.ROOT)).append('=').append(v[k + 1]).append('\n'); Net.write(new File(base, "run"), "uevent", u.toString()); }
  final android.content.BroadcastReceiver power = new android.content.BroadcastReceiver() { public void onReceive(android.content.Context c, android.content.Intent i) { battery(i); } };
  final android.content.BroadcastReceiver zones = new android.content.BroadcastReceiver() { public void onReceive(android.content.Context c, android.content.Intent i) { String z = i.getStringExtra("time-zone"); if (z != null) java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(z)); zone(); } };
  /** The interfaces HarmonyOS sees (runtime/net.cc): their folders in /sys, the cable's fixed address and the Wi-Fi network to join, from Android's connection of the moment. */
  Net net; BluetoothBridge bt; void cable() throws Exception { if (net == null) net = new Net(this, new File(base, "run"), new File(root, "dev/msh"), pc, conf); if (bt == null) bt = new BluetoothBridge(this, new File(root, "dev/msh")); else bt.save(); net.modem(); net.known(new File(root, "data/service/el1/public/wifi/device_config.conf")); int mtuNow = net.currentMtu(); for (String i : new String[]{"lo", "eth0", "wlan0", "rmnet0"}) { boolean e = !i.equals("lo"), wl = i.equals("wlan0"), rm = i.equals("rmnet0"); File d = new File(root, "sys/class/net/" + i); new File(d, "statistics").mkdirs(); String[] v = {"address", e ? "02:6d:73:68:00:0" + (rm ? 3 : wl ? 2 : 1) : "00:00:00:00:00:00", "mtu", e ? String.valueOf(mtuNow) : "65536", "carrier", e ? "0" : "1", "operstate", e ? "down" : "unknown", "type", e ? "1" : "772", "speed", "1000", "duplex", "full", "ifindex", rm ? "4" : wl ? "3" : e ? "2" : "1", "flags", e ? "0x1003" : "0x9"}; for (int k = 0; k < v.length; k += 2) put(new File(d, v[k]), v[k + 1] + "\n"); for (String s : "rx_bytes tx_bytes rx_packets tx_packets rx_errors tx_errors rx_dropped tx_dropped".split(" ")) put(new File(d, "statistics/" + s), "0\n"); } net.save(); net.refreshSysNet();
    int m = net.prefix == 0 ? 0 : -1 << (32 - net.prefix); String mask = (m >>> 24) + "." + (m >> 16 & 255) + "." + (m >> 8 & 255) + "." + (m & 255); File f = new File(root, "system/etc/communication/netmanager_ext/ethernet_interfaces.json"); if (f.getParentFile().isDirectory()) put(f, "{\n \"config_ethernet_interfaces\":[ { \"iface\":\"eth0\", \"caps\":[ 11, 12, 15 ], \"ip\":\"" + net.ip.getHostAddress() + "\", \"gateway\":\"" + net.gw.getHostAddress() + "\", \"dns\":\"" + net.dns.getHostAddress() + "\", \"netmask\":\"" + mask + "\", \"route\":\"0.0.0.0\", \"routemask\":\"0.0.0.0\" } ]\n}\n");
    // the setup guide without the pages of Huawei's anti-theft lock and recovery keys, at the owner's wish: they ask Huawei's own trusted apps, which this system does not have (README, "Setup guide")
    f = new File(root, "sys_prod/etc/oobe"); if (pc) f.mkdirs(); if (f.isDirectory()) put(new File(f, "oobe_page.json"), "[{\"key\":\"activation_lock\",\"action\":\"delete\"},{\"key\":\"activation_lock_fail\",\"action\":\"delete\"},{\"key\":\"recover_key\",\"action\":\"delete\"},{\"key\":\"recovery_key_cloud\",\"action\":\"delete\"}]\n"); }
  /** The runtime's helper, and the number it writes when it is ready; it says in its log why it ended if it does. */
  void helper() throws Exception { File said = new File(base, "run/d.log"), at = new File(base, "run/arena"); at.delete(); helper = run(said, rt, "-d", root.getPath()); Thread.sleep(400); long m = 0;
    while (true) { boolean up = helper.isAlive(); byte[] b = new byte[8]; if (at.length() >= 8) try (RandomAccessFile a = new RandomAccessFile(at, "r")) { a.readFully(b); } m = java.nio.ByteBuffer.wrap(b).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong(); if (up && m != 0) break; if (!up) throw new IOException((Store.read(said).trim() + "\nlibmsh.so: exit " + helper.exitValue()).trim()); Thread.sleep(50); }
    listen(m); }
  /** 仅在 debuggable 构建中启用 run/cmd 测试执行钩子，Release 包中彻底禁用（S-01）。 */
  void command() throws Exception { if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) == 0) return; File f = new File(base, "run/cmd"); if (!f.exists()) return; String c = new String(java.nio.file.Files.readAllBytes(f.toPath())); f.delete(); File o = new File(base, "run/cmd.tmp"); java.lang.Process p = run(o, rt, root.getPath(), "/system/bin/sh", "sh", "-c", c); if (!p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly(); o.renameTo(new File(base, "run/cmd.out")); }
  /** 轻量检查当前运行中的 msh 子进程数：复用 4 字节缓冲只读 cmdline 头部，达到 limit 立即提前退出，消除每轮全量扫描 /proc 与 GC 压力。 */
  static int countMsh(int limit, byte[] head) {
    int n = 0;
    String[] ps = new File("/proc").list();
    if (ps == null) return 0;
    for (String p : ps) {
      if (p.isEmpty() || p.charAt(0) < '0' || p.charAt(0) > '9') continue;
      try (FileInputStream in = new FileInputStream("/proc/" + p + "/cmdline")) {
        if (in.read(head, 0, 4) == 4 && head[0] == 'm' && head[1] == 's' && head[2] == 'h' && head[3] == 0) {
          if (++n >= limit) return n;
        }
      } catch (IOException e) { }
    }
    return n;
  }
  /** Everything of HarmonyOS that still runs: the programs of the runtime, which belong to this app and call themselves "msh". */
  static int left(boolean end) { int n = 0; byte[] head = new byte[4]; String[] ps = new File("/proc").list(); if (ps != null) for (String p : ps) { if (p.isEmpty() || p.charAt(0) < '0' || p.charAt(0) > '9') continue; try (FileInputStream in = new FileInputStream("/proc/" + p + "/cmdline")) { if (in.read(head, 0, 4) == 4 && head[0] == 'm' && head[1] == 's' && head[2] == 'h' && head[3] == 0) { n++; if (end) android.os.Process.killProcess(Integer.parseInt(p)); } } catch (IOException | NumberFormatException e) { } } return n; }
  static int turn; boolean mine(int t) { synchronized (Main.class) { return t == turn; } }
  /** Runs HarmonyOS until it switches itself off, and starts it again when it asks for that or has broken down. */
  final Runnable volumeHeld = () -> { if (frames() == 0) menu = true; };
  Recovery rec; volatile boolean menu; // the menu is wanted: volume up during the start, or Droidmony's own page
  volatile String endReason = ""; long lastKillAt; int killStreak;
  void boot() throws Exception { int me, quick = 0; synchronized (Main.class) { me = ++turn; } rec = new Recovery(this, root); while (mine(me)) { if (init == null || !init.isAlive()) { rec.rest(); String w = rec.note(); if (!w.isEmpty() || menu) { menu = false; monitor.setPhase(droidmony.Stage.RECOVERY); android.util.Log.i("msh", "recovery: " + (w.isEmpty() ? "wanted by the user" : w)); int r; boolean now = !w.isEmpty(); do { r = rec.official(() -> mine(me), now); now = false; } while (rec.again); rec.taken(); if (r == Recovery.FAILED) { if (w.equals("wipe") && !rec.wiped) { rec.busy(); try { rec.wipe(); } finally { rec.close(); } r = Recovery.START; } else r = rec.menu(() -> mine(me)); } if (r == Recovery.OFF) { if (mine(me)) h.post(this::finishAndRemoveTask); return; } } logo(true); rec.ready(); }
      long t = SystemClock.elapsedRealtime(); endReason = ""; boolean off = once(me); if (!mine(me)) return; if (init == null) { if (bad != null) refuse(bad); return; } String why = endReason.isEmpty() ? (off ? "shutdown" : "unknown") : endReason; android.util.Log.i("msh", "HarmonyOS has ended (" + why + ")" + (off ? ": switched off" : ", again"));
      boolean killedLikePhantom = !off && bad == null && !menu && (why.startsWith("init exit=137") || why.startsWith("few=")) && !Limits.INSTANCE.processes(this);
      if (killedLikePhantom) {
        long nowMs = SystemClock.elapsedRealtime();
        killStreak = (lastKillAt > 0 && nowMs - lastKillAt <= 180000L) ? killStreak + 1 : 1;
        lastKillAt = nowMs;
        if (killStreak >= 2) {
          android.util.Log.w("msh", "phantom process limit suspected (" + killStreak + " kills within 3m); stopping restart loop");
          bad = Refusal.of(this, new droidmony.Fault(droidmony.Fault.Kind.KILLED, "msh", why, java.util.Collections.singletonList(why)), java.util.List.of(why, Limits.ADB));
        }
      } else if (!off && SystemClock.elapsedRealtime() - t >= 180000L) {
        killStreak = 0;
      }
      init.destroyForcibly(); if (helper != null) helper.destroyForcibly(); for (int i = 0; i < 40 && left(true) > 0; i++) Thread.sleep(100); init = helper = null; logo(!off && bad == null); forget(); if (bad != null) { refuse(bad); return; } if (off) { h.post(this::finishAndRemoveTask); return; }
      quick = !menu && SystemClock.elapsedRealtime() - t < 60000 ? quick + 1 : 0; if (quick == 3) { quick = 0; menu = true; } } } // three starts in a row that ended within a minute: something is broken, the menu can help
  /** One run; true if HarmonyOS wanted to be switched off. */
  boolean once(int me) throws Exception { monitor.setPhase(droidmony.Stage.PREPARE); if (!new File(root, "system/bin/init").exists()) { bad = Refusal.of(this, new File(root, "system/bin/init") + ": no such file"); return false; }
    if (init == null || !init.isAlive()) { wipe(new File(root, "dev/unix")); wipe(new File(root, "dev/__parameters__")); dirs(); answered.await(2, java.util.concurrent.TimeUnit.MINUTES); if (pc) { sized.await(10, java.util.concurrent.TimeUnit.SECONDS); if (width == 0) { bad = Refusal.of(this, "The screen did not turn on its side."); return false; } } Refusal no = Installer.before(this, id, conf, eye); if (no == Installer.NOT_NOW) { h.post(this::finishAndRemoveTask); return false; } if (no != null) { bad = no; return false; } h.post(report::hide); screen(); applyWebVulkan(); identity(); touchscreen(); cable(); SharedFiles.update(this, id, conf.on("files.share"), name()); Journal.turn(base); logged = false; helper(); init = run(new File(base, "run/init.log"), Gpu.environment(conf), rt, "1" + root.getPath(), "/system/bin/init", "/bin/init", "--second-stage", "0"); }
    monitor.setPhase(droidmony.Stage.INIT);
    int few = 0, dark = 0; boolean drawn = false; byte[] mshHead = new byte[4]; for (int k = 0; mine(me); k++) { if (!drawn && frames() > 0) { drawn = true; logo(false); show(""); h.post(this::pip); } if (!init.isAlive()) { int e = init.exitValue(); endReason = "init exit=" + e; droidmony.Fault x = mine(me) && !menu ? monitor.over(e) : null; if (x != null) bad = Refusal.of(this, x, monitor.report(x.getProgram())); return e == 43; } droidmony.Fault x = monitor.fault(); if (x != null) { endReason = "fault=" + x.getKind() + ":" + x.getProgram(); bad = Refusal.of(this, x, monitor.report(x.getProgram())); return false; } if (menu) { endReason = "menu"; monitor.setPhase(droidmony.Stage.STOPPING); orderly(); return false; } command(); changed(); knob();
      boolean asleepNow = asleep() != 0 && frames() > 0;
      if (net != null) { if (!asleepNow || k % 4 == 0) net.traffic(); if (k % (asleepNow ? 16 : 8) == 0) net.radio(); }
      if (bt != null && k % (asleepNow ? 16 : 8) == 0) bt.save();
      Journal.trim(base); if (drawn && !logged && conf.on("log.all")) { logged = true; run(new File(base, "run/hilog.log"), rt, root.getPath(), "/system/bin/hilog", "hilog"); }
      int n = frames() > 0 ? ((drawn && few == 0 && k % 3 != 0) ? 8 : countMsh(8, mshHead)) : 8;
      dark = asleepNow ? dark + 1 : 0; boolean z = dark > 4 && !inPip; /* not while it switches off */ senSetPaused(z); h.post(() -> wake.show(z, name(), java.util.TimeZone.getTimeZone(zoneName()))); few = frames() > 0 && n < 8 ? few + 1 : 0; if (few == 8) { endReason = "few=" + n; return false; } for (int i = 0; i < (drawn ? 1 : 14) && (drawn || frames() == 0); i++) Thread.sleep(drawn ? (z ? 3000 : 1500) : 50); } endReason = "turn"; return false; }
  static volatile boolean vibOn;
  static volatile Vibrator vibDev;
  static void vibPlay(Vibrator v, VibrationEffect eff) {
    if (Build.VERSION.SDK_INT >= 33) v.vibrate(eff, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH));
    else v.vibrate(eff);
  }
  /** Forwards HarmonyOS vibrator requests (drivers/vibrator/vibrator.cc -> native/screen.cc) to Android's Vibrator. */
  void vibStart() {
    if (vibDev == null) {
      android.content.Context app = getApplicationContext();
      VibratorManager vm = app.getSystemService(VibratorManager.class);
      vibDev = vm != null ? vm.getDefaultVibrator() : app.getSystemService(Vibrator.class);
    }
    synchronized (Main.class) { if (vibOn) return; vibOn = true; }
    Thread t = new Thread(() -> {
      int[] b = new int[5 + 32 * 2];
      while (true) {
        int len = vibNext(b, b.length);
        if (len < 5) continue;
        Vibrator v = vibDev;
        if (v == null || !v.hasVibrator()) continue;
        int op = b[0], dur = b[1], amp = b[2], fx = b[3], cnt = b[4];
        boolean ampOk = v.hasAmplitudeControl();
        try {
          if (op == 0) {
            v.cancel();
          } else if (op == 1) {
            long ms = Math.max(1L, Math.min(60000L, dur & 0xffffffffL));
            int a = !ampOk || amp < 0 ? VibrationEffect.DEFAULT_AMPLITUDE : Math.max(1, Math.min(255, amp));
            vibPlay(v, VibrationEffect.createOneShot(ms, a));
          } else if (op == 2) {
            if (amp > 0 && ampOk) {
              int a = Math.max(1, Math.min(255, amp));
              if (fx == 3) vibPlay(v, VibrationEffect.createWaveform(new long[]{15, 45, 15}, new int[]{a, 0, a}, -1));
              else {
                long ms = fx == 2 ? 35 : fx == 4 ? 10 : fx == 1 ? 12 : 20;
                vibPlay(v, VibrationEffect.createOneShot(ms, a));
              }
            } else if (fx == 4 && ampOk) {
              vibPlay(v, VibrationEffect.createOneShot(10, 80));
            } else {
              int pre = fx == 1 ? VibrationEffect.EFFECT_TICK : fx == 2 ? VibrationEffect.EFFECT_HEAVY_CLICK : fx == 3 ? VibrationEffect.EFFECT_DOUBLE_CLICK : VibrationEffect.EFFECT_CLICK;
              vibPlay(v, VibrationEffect.createPredefined(pre));
            }
          } else if (op == 3 && cnt > 0 && cnt <= 32 && len >= 5 + cnt * 2) {
            long[] timings = new long[cnt];
            int[] amps = new int[cnt];
            boolean any = false;
            for (int i = 0; i < cnt; i++) {
              timings[i] = Math.max(1L, Math.min(60000L, b[5 + i] & 0xffffffffL));
              int a = b[5 + cnt + i];
              if (a <= 0) amps[i] = 0;
              else { amps[i] = ampOk ? Math.min(255, a) : VibrationEffect.DEFAULT_AMPLITUDE; any = true; }
            }
            if (any) vibPlay(v, VibrationEffect.createWaveform(timings, amps, -1));
            else v.cancel();
          }
        } catch (RuntimeException e) { android.util.Log.w("msh", "vibrator: " + e); }
      }
    }, "msh-vib");
    t.setDaemon(true);
    t.start();
  }
  // ---- sensors: bridges Android SensorManager to HarmonyOS sensor VDI (drivers/sensor/sensor.cc -> native/screen.cc) ----
  static final int[][] SEN_MAP = {
    { android.hardware.Sensor.TYPE_ACCELEROMETER, 1 },
    { android.hardware.Sensor.TYPE_GYROSCOPE, 2 },
    { android.hardware.Sensor.TYPE_LIGHT, 5 },
    { android.hardware.Sensor.TYPE_MAGNETIC_FIELD, 6 },
    { android.hardware.Sensor.TYPE_PRESSURE, 8 },
    { android.hardware.Sensor.TYPE_PROXIMITY, 12 },
    { 3, 256 },
    { android.hardware.Sensor.TYPE_GRAVITY, 257 },
    { android.hardware.Sensor.TYPE_LINEAR_ACCELERATION, 258 },
    { android.hardware.Sensor.TYPE_ROTATION_VECTOR, 259 },
    { android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR, 262 },
    { android.hardware.Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR, 277 },
  };
  static volatile boolean senOn;
  static volatile android.hardware.SensorManager senMgr;
  static HandlerThread senThread;
  static Handler senHandler;
  static final java.util.HashMap<Integer, android.hardware.Sensor> senMap = new java.util.HashMap<>();
  static final java.util.HashMap<Integer, android.hardware.SensorEventListener> senActive = new java.util.HashMap<>();
  static final java.util.HashMap<Integer, Integer> senPeriod = new java.util.HashMap<>();
  static final java.util.HashSet<Integer> senWanted = new java.util.HashSet<>();
  static volatile boolean senPaused;
  static void senRegister(int ohType, int reqUs) {
    android.hardware.SensorManager sm = senMgr;
    android.hardware.Sensor s = senMap.get(ohType);
    if (sm == null || s == null || senHandler == null) return;
    android.hardware.SensorEventListener old = senActive.remove(ohType);
    if (old != null) sm.unregisterListener(old);
    int us = reqUs > 0 ? reqUs : senPeriod.getOrDefault(ohType, 20000);
    int minUs = s.getMinDelay();
    if (minUs > 0 && us < minUs) us = minUs;
    // 亮屏限制最小采样周期（陀螺仪/旋转矢量 100 Hz，其余 50 Hz），抑制 200 Hz 跨进程高频唤醒耗电
    int floorUs = (ohType == 2 || ohType == 259 || ohType == 262) ? 10000 : 20000;
    if (us < floorUs) us = floorUs;
    senPeriod.put(ohType, us);
    if (senPaused) return;
    final int type = ohType;
    android.hardware.SensorEventListener li = new android.hardware.SensorEventListener() {
      public void onSensorChanged(android.hardware.SensorEvent e) {
        if (e == null || e.values == null || e.values.length == 0) return;
        float v0 = e.values[0], v1 = e.values.length > 1 ? e.values[1] : 0f, v2 = e.values.length > 2 ? e.values[2] : 0f, v3 = e.values.length > 3 ? e.values[3] : 0f;
        int cnt = 3;
        if (type == 8 || type == 12) cnt = 1;
        else if (type == 5) { v1 = 0f; v2 = 0f; cnt = 3; }
        else if (type == 259 || type == 262 || type == 277) {
          if (e.values.length < 4) v3 = (float) Math.sqrt(Math.max(0.0, 1.0 - v0 * v0 - v1 * v1 - v2 * v2));
          cnt = 4;
        }
        senEvent(type, e.timestamp, e.accuracy, v0, v1, v2, v3, cnt);
      }
      public void onAccuracyChanged(android.hardware.Sensor s, int a) { }
    };
    if (sm.registerListener(li, s, us, senHandler)) {
      senActive.put(ohType, li);
    }
  }
  static void senSetPaused(boolean pause) {
    if (senPaused == pause) return;
    synchronized (senActive) {
      if (senPaused == pause) return;
      senPaused = pause;
      android.hardware.SensorManager sm = senMgr;
      if (sm == null) return;
      if (pause) {
        for (android.hardware.SensorEventListener li : senActive.values()) sm.unregisterListener(li);
        senActive.clear();
      } else {
        for (int type : new java.util.ArrayList<>(senWanted)) {
          senRegister(type, senPeriod.getOrDefault(type, 20000));
        }
      }
    }
  }
  static void senStopAll() {
    android.hardware.SensorManager sm = senMgr;
    synchronized (senActive) {
      senWanted.clear();
      if (sm != null) for (android.hardware.SensorEventListener li : senActive.values()) sm.unregisterListener(li);
      senActive.clear();
    }
  }
  void sensorsInit() {
    android.hardware.SensorManager sm = getApplicationContext().getSystemService(android.hardware.SensorManager.class);
    if (sm == null) return;
    senMgr = sm;
    int max = SEN_MAP.length;
    int[] types = new int[max], minUs = new int[max], maxUs = new int[max];
    float[] ranges = new float[max], res = new float[max], powers = new float[max];
    int n = 0;
    synchronized (senActive) {
      senMap.clear();
      for (int[] m : SEN_MAP) {
        android.hardware.Sensor s = sm.getDefaultSensor(m[0]);
        if (s == null) continue;
        senMap.put(m[1], s);
        types[n] = m[1];
        ranges[n] = s.getMaximumRange();
        res[n] = s.getResolution();
        powers[n] = s.getPower();
        minUs[n] = s.getMinDelay() > 0 ? s.getMinDelay() : 10000;
        maxUs[n] = s.getMaxDelay() > 0 ? s.getMaxDelay() : 200000;
        n++;
      }
    }
    senCatalog(types, ranges, res, powers, minUs, maxUs, n);
    synchronized (Main.class) { if (senOn) return; senOn = true; }
    senThread = new HandlerThread("msh-sensor");
    senThread.start();
    senHandler = new Handler(senThread.getLooper());
    Thread t = new Thread(() -> {
      int[] cmd = new int[3];
      while (true) {
        if (senNext(cmd) < 3) continue;
        int op = cmd[0], type = cmd[1], us = cmd[2];
        synchronized (senActive) {
          if (op == 2) { senWanted.add(type); senRegister(type, senPeriod.getOrDefault(type, 20000)); }
          else if (op == 3) {
            senWanted.remove(type);
            android.hardware.SensorEventListener li = senActive.remove(type);
            if (li != null && senMgr != null) senMgr.unregisterListener(li);
          } else if (op == 4) {
            senPeriod.put(type, us);
            if (senWanted.contains(type)) senRegister(type, us);
          } else if (op == 5) {
            senWanted.clear();
            if (senMgr != null) for (android.hardware.SensorEventListener li : senActive.values()) senMgr.unregisterListener(li);
            senActive.clear();
          }
        }
      }
    }, "msh-sensor-cmd");
    t.setDaemon(true);
    t.start();
  }
  protected void onDestroy() { super.onDestroy(); SharedFiles.stop(); if (net != null) { net.close(); net = null; } if (bt != null) { bt.close(); bt = null; } if (isFinishing()) { senStopAll(); if (senThread != null) { senThread.quitSafely(); senThread = null; } if (vibDev != null) try { vibDev.cancel(); } catch (RuntimeException e) { } if (monitor != null) monitor.end(); Running.end(this); synchronized (Main.class) { turn++; } if (init != null) init.destroyForcibly(); if (helper != null) helper.destroyForcibly(); left(true); android.os.Process.killProcess(android.os.Process.myPid()); } }
}
