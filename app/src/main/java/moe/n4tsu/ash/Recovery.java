package moe.n4tsu.ash;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;

/**
 * What a real device has in a partition of its own: the menu that works when HarmonyOS does not. HarmonyOS asks for it, or for a factory reset, by a note in /misc
 * (here the file dev/msh/misc, named in fstab.msh) before it restarts: "boot_updater", and behind it what to do, e.g. "--user_wipe_data".
 * Holding volume up while HarmonyOS starts, "hdc shell reboot updater" and Droidmony's own page lead here, too.
 */
class Recovery {
  final Main m; final File root; final Say say; final java.util.concurrent.SynchronousQueue<Integer> answer = new java.util.concurrent.SynchronousQueue<>(); LinearLayout view; volatile boolean open; int at; final List<TextView> rows = new ArrayList<>();
  Recovery(Main m, File root) { this.m = m; this.root = root; say = Store.say(m); }
  String t(int id, Object... x) { return say.invoke(id, x); }

  File misc() { return new File(root, "dev/msh/misc"); }
  /** The file has to be there before the start: HarmonyOS writes only into what exists. */
  void ready() throws IOException { File f = misc(); f.getParentFile().mkdirs(); if (f.length() < 65536) try (RandomAccessFile r = new RandomAccessFile(f, "rw")) { r.setLength(65536); } }
  /** Reads the note and takes it away: "" nothing, "wipe" a factory reset, "menu" this menu. */
  String note() { File f = misc(); byte[] b = new byte[65536]; int n; try (FileInputStream i = new FileInputStream(f)) { n = i.read(b); } catch (IOException e) { return ""; } if (n <= 0 || b[0] == 0) return "";
    // 仅解析有效命令区（第一个 NUL 前的命令头 + 64 字节之后的 recovery 参数区第一个 NUL 前），避免匹配 64KB 残留垃圾数据
    int cEnd = 0; while (cEnd < Math.min(n, 32) && b[cEnd] != 0) cEnd++;
    String cmd = new String(b, 0, cEnd, java.nio.charset.StandardCharsets.ISO_8859_1);
    int rStart = Math.min(n, 64), rEnd = rStart; while (rEnd < Math.min(n, 2048) && b[rEnd] != 0) rEnd++;
    String rec = rEnd > rStart ? new String(b, rStart, rEnd - rStart, java.nio.charset.StandardCharsets.ISO_8859_1) : "";
    String full = rec.isEmpty() ? cmd : cmd + "\n" + rec;
    android.util.Log.i("msh", "misc: " + full.replaceAll("[^ -~]+", " | "));
    return meaning(full); }
  static String meaning(String s) { int nul = s.indexOf('\0'); if (nul >= 0) s = s.substring(0, nul); String[] tok = s.trim().split("\\s+"); if (tok.length == 0) return ""; String head = tok[0]; if (!head.equals("boot_updater") && !head.equals("boot_recovery") && !head.equals("boot_erecovery")) return ""; for (int i = 1; i < tok.length; i++) if (tok[i].equals("--user_wipe_data") || tok[i].equals("--factory_wipe_data") || tok[i].equals("--wipe_data")) return "wipe"; return "menu"; }
  void taken() { File f = misc(); try (RandomAccessFile r = new RandomAccessFile(f, "rw")) { r.write(new byte[65536]); r.getFD().sync(); } catch (IOException e) { } }

  /** Everything the user and the apps have made: first out of the way in one step, so that a reset is never half done; then deleted. The security chip's secrets belong to the device and stay. */
  void wipe() throws IOException { File d = new File(root, "data"), old = new File(root, ".wipe"); if (old.exists()) { Main.wipe(old); old.delete(); } if (d.exists() && !d.renameTo(old)) throw new IOException("data"); d.mkdirs(); new File(root, ".fake/proc/dsmm/developer").delete(); rest(); }
  /** What an interrupted reset has left. */
  void rest() { File old = new File(root, ".wipe"); if (old.exists()) { Main.wipe(old); old.delete(); } }

  /**
   * The firmware's own recovery program, if its files are here (next to HarmonyOS' root): the same screens as on the real device. It is an ordinary program for the runtime, too;
   * drivers/recovery/shim.cc gives it a picture to draw into and the fingers. The answer is START, OFF, or FAILED if it did not come up.
   */
  static final int FAILED = -1; volatile boolean official, wiped, again; /* back to its first page: some pages of the program have no way back */ Process program;
  int official(java.util.function.BooleanSupplier mine, boolean wanted) throws Exception { File r = new File(m.base, "recovery"), d = new File(r, "dev"), fb = new File(d, "graphics/fb0"), ask = new File(d, "msh/wipe"); wiped = again = false; if (!new File(r, "bin/updater").exists() || !new File(r, "lib64/libmsh_recovery.so").exists()) return FAILED; m.sized.await(10, java.util.concurrent.TimeUnit.SECONDS); if (m.width == 0) return FAILED; int w = m.pc ? 2560 : 1440, h = m.pc ? 1440 : Math.max(2560, Math.round(1440f * m.height / m.width)) & ~7; float size = Math.min((float) m.width / w, (float) m.height / h); // the size the pages were made for; shown as large as the screen allows
    for (String x : "sys/devices/platform/huawei_thp0 dev/graphics dev/input dev/msh dev/oeminfo/oinv dev/oeminfo/kept dev/block/by-name log/updater tmp proc sys data/updater/log .fake/proc".split(" ")) new File(r, x).mkdirs(); ask.delete(); Main.wipe(new File(r, "log/updater")); Main.put(new File(r, ".fake/proc/cmdline"), "enter_recovery=1\n"); Main.put(new File(d, "graphics/size"), w + " " + h); try (FileInputStream i = new FileInputStream(misc()); FileOutputStream o = new FileOutputStream(new File(d, "block/by-name/misc"))) { byte[] b = new byte[65536]; int n = Math.max(0, i.read(b)); o.write(b, 0, n); if (!wanted) { o.getChannel().position(0); o.write(new byte[2048]); } o.getChannel().position((1 << 20) - 1); o.write(0); } catch (IOException e) { }
    long at = ((long) w * h * 4 + 16383) & ~16383L; fb.delete(); java.nio.MappedByteBuffer pic; try (RandomAccessFile f = new RandomAccessFile(fb, "rw")) { f.setLength(at + 16384); pic = f.getChannel().map(java.nio.channels.FileChannel.MapMode.READ_WRITE, 0, at + 16384); } pic.order(java.nio.ByteOrder.LITTLE_ENDIAN);
    File e0 = new File(d, "input/event0"); e0.delete(); android.system.Os.mkfifo(e0.getPath(), 0600); FileDescriptor pipe = android.system.Os.open(e0.getPath(), android.system.OsConstants.O_RDWR | android.system.OsConstants.O_NONBLOCK, 0); android.graphics.Bitmap[] b = new android.graphics.Bitmap[2]; for (int i = 0; i < 2; i++) b[i] = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888); ImageView[] v = new ImageView[1]; FrameLayout[] back = new FrameLayout[1];
    m.h.post(() -> { v[0] = new ImageView(m); v[0].setScaleType(ImageView.ScaleType.FIT_XY); v[0].setOnTouchListener((x, e) -> { android.graphics.Matrix t = new android.graphics.Matrix(); t.setScale(1 / size, 1 / size); e.transform(t); return m.onTouch(x, e); }); back[0] = new FrameLayout(m); back[0].setBackgroundColor(0xff000000); back[0].setClickable(true); back[0].addView(v[0], new FrameLayout.LayoutParams(Math.round(w * size), Math.round(h * size), Gravity.CENTER)); m.addContentView(back[0], new ViewGroup.LayoutParams(-1, -1)); }); Main.down = 0; Main.touch = pipe; official = true; int seen = 0, k = 0; long t0 = android.os.SystemClock.elapsedRealtime();
    try { program = m.run(new File(m.base, "run/recovery.log"), m.rt, r.getPath(), "/bin/sh", "sh", "-c", "export PATH=/bin HOME=/ LD_LIBRARY_PATH=/lib64/ndk LD_PRELOAD=/lib64/libmsh_recovery.so; exec /bin/updater"); java.nio.IntBuffer px = pic.asIntBuffer(); int[] all = new int[w * h];
      while (mine.getAsBoolean() && program.isAlive() && !again) { int n = pic.getInt((int) at); if (n != seen) { seen = n; px.position(0); px.get(all); for (int i = 0; i < all.length; i++) all[i] |= 0xff000000; android.graphics.Bitmap now = b[k ^= 1]; now.setPixels(all, 0, w, 0, 0, w, h); m.h.post(() -> { if (v[0] != null) { v[0].setImageBitmap(now); back[0].setBackgroundColor(all[0]); } }); } else Thread.sleep(8);
        if (ask.length() == 6) { String a; try { wipe(); wiped = true; a = "done"; } catch (IOException e) { a = "failed"; } Main.put(ask, a); } if (seen == 0 && android.os.SystemClock.elapsedRealtime() - t0 > 20000) break; }
      if (!mine.getAsBoolean()) return OFF; if (again) return START; if (program.isAlive()) return FAILED; int x = program.exitValue(); android.util.Log.i("msh", "recovery has ended: " + x + ", pictures " + seen); return seen == 0 ? FAILED : x == 43 ? OFF : START;
    } finally { official = false; Main.touch = null; try { android.system.Os.close(pipe); } catch (Exception e) { } if (program != null) program.destroyForcibly(); for (int i = 0; i < 40 && Main.left(true) > 0; i++) Thread.sleep(50); fb.delete(); m.h.post(() -> { if (back[0] != null && back[0].getParent() != null) ((ViewGroup) back[0].getParent()).removeView(back[0]); }); } }

  static final int START = 0, WIPE = 1, DEVELOPER = 2, OFF = 3;
  /** Shows the menu and waits. The answer is START or OFF; everything else is done here. */
  int menu(java.util.function.BooleanSupplier mine) throws InterruptedException { String said = ""; try { for (;;) { boolean dev = new File(root, ".fake/proc/dsmm/developer").exists(); String below = said; List<Integer> ids = new ArrayList<>(List.of(START, WIPE)); if (dev) ids.add(DEVELOPER); ids.add(OFF); Integer a = ask(mine, below, ids, i -> i == START ? t(R.string.restart_harmonyos) : i == WIPE ? t(R.string.factory_reset) : i == DEVELOPER ? t(R.string.turn_developer_options_off) : t(R.string.switch_off_recovery));
        if (a == null) return OFF; if (a == START || a == OFF) return a; if (a == DEVELOPER) { new File(root, ".fake/proc/dsmm/developer").delete(); said = t(R.string.developer_options_are_off); continue; }
        Integer sure = ask(mine, t(R.string.all_apps_accounts_photos_and), List.of(0, 1), i -> i == 0 ? t(R.string.cancel) : t(R.string.delete_everything)); if (sure == null) return OFF; if (sure != 1) { said = ""; continue; }
        busy(); try { wipe(); said = t(R.string.done_harmonyos_starts_like_a); } catch (IOException e) { said = t(R.string.that_did_not_work, e.getMessage()); } } } finally { close(); } }
  void busy() { show(t(R.string.deleting_recovery), List.of(), i -> ""); }
  private Integer ask(java.util.function.BooleanSupplier mine, String below, List<Integer> ids, java.util.function.IntFunction<String> name) throws InterruptedException { show(below, ids, name); for (;;) { Integer a = answer.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS); if (a != null) return a; if (!mine.getAsBoolean()) return null; } }

  int px(float dp) { return Math.round(dp * m.getResources().getDisplayMetrics().density); }
  private void show(String below, List<Integer> ids, java.util.function.IntFunction<String> name) { open = true; m.h.post(() -> { gone(); rows.clear(); at = 0; LinearLayout l = new LinearLayout(m); l.setOrientation(LinearLayout.VERTICAL); l.setGravity(Gravity.CENTER); l.setBackgroundColor(0xff000000); l.setClickable(true); l.setPadding(px(32), px(24), px(32), px(24));
      TextView h = new TextView(m); h.setText(t(R.string.droidmony_recovery)); h.setTextColor(-1); h.setTextSize(24); h.setGravity(Gravity.CENTER); l.addView(h); TextView s = new TextView(m); s.setText(below.isEmpty() ? m.conf.get("name") : below); s.setTextColor(0xffb0b0b0); s.setTextSize(14); s.setGravity(Gravity.CENTER); s.setPadding(0, px(10), 0, px(22)); LinearLayout.LayoutParams w = new LinearLayout.LayoutParams(-2, -2); l.addView(s, w); s.setMaxWidth(px(420));
      for (int i : ids) { TextView b = new TextView(m); b.setText(name.apply(i)); b.setTextColor(-1); b.setTextSize(17); b.setGravity(Gravity.CENTER); b.setPadding(px(16), px(12), px(16), px(12)); b.setOnClickListener(x -> pick(i)); LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(px(300), -2); p.topMargin = px(10); l.addView(b, p); b.setTag(i); rows.add(b); } look(); view = l; m.addContentView(l, new ViewGroup.LayoutParams(-1, -1)); }); }
  private void look() { for (int i = 0; i < rows.size(); i++) { GradientDrawable g = new GradientDrawable(); g.setCornerRadius(px(24)); g.setColor(i == at ? 0xff0a59f7 : 0xff2a2a2c); rows.get(i).setBackground(g); } }
  private void pick(int i) { new Thread(() -> { try { answer.offer(i, 1, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException e) { } }).start(); }
  /** As on a real device the menu also works without the screen: volume keys (or the arrows of a keyboard) choose, the return key takes. */
  boolean back() { if (!official) return false; if (!wiped) again = true; return true; }
  boolean key(int k, boolean down) { if (official) { if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_ESCAPE) { if (down) back(); return true; } int c = k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_DPAD_UP ? 115 : k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_DPAD_DOWN ? 114 : k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER || k == KeyEvent.KEYCODE_POWER ? 116 : 0; if (c == 0) return false; java.nio.ByteBuffer o = java.nio.ByteBuffer.allocate(48).order(java.nio.ByteOrder.LITTLE_ENDIAN); long t = System.nanoTime(); Main.ev(o, t, 1, c, down ? 1 : 0); Main.ev(o, t, 0, 0, 0); FileDescriptor to = Main.touch; if (to != null) try { android.system.Os.write(to, o.array(), 0, 48); } catch (Exception x) { } return true; } if (!open) return false; int n = rows.size(); boolean up = k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_DPAD_UP, dn = k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_DPAD_DOWN, ok = k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_NUMPAD_ENTER; if (!up && !dn && !ok) return false; if (down && n > 0) { if (ok) pick((Integer) rows.get(at).getTag()); else { at = (at + (up ? n - 1 : 1)) % n; look(); } } return true; }
  private void gone() { if (view != null && view.getParent() != null) ((ViewGroup) view.getParent()).removeView(view); view = null; }
  void close() { open = false; m.h.post(this::gone); }
}
