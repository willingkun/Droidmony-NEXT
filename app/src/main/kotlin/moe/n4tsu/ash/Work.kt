package moe.n4tsu.ash

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.*

/** Keeps the app at work while a container is made, also with the screen off, and says in a notification how far it is. */
class Work : Service() {
    private val h = Handler(Looper.getMainLooper()); private var lock: PowerManager.WakeLock? = null; private var wifi: android.net.wifi.WifiManager.WifiLock? = null; private var ticking = false
    private val notes by lazy { getSystemService(NotificationManager::class.java) }
    override fun onBind(i: Intent?) = null
    override fun onCreate() { super.onCreate(); notes.createNotificationChannel(NotificationChannel("work", Store.say(this)(R.string.making_containers), NotificationManager.IMPORTANCE_LOW)) }
    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val j = now(); val n = note(j); if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(1, n)
        if (i?.action == "stop") Installer.jobs.filter { it.running && it.big }.forEach { it.stop = true }
        if (lock == null) {
            val cpu = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "msh:work")
            cpu.acquire(6 * 3600_000L)
            try {
                @Suppress("DEPRECATION")
                val wl = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java).createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "msh:work")
                wl.acquire()
                lock = cpu; wifi = wl
            } catch (e: RuntimeException) {
                if (cpu.isHeld) cpu.release()
                android.util.Log.w("msh", "work wifilock", e)
            }
        }
        if (!ticking) { ticking = true; h.post(tick) }
        return START_NOT_STICKY
    }
    private fun now() = Installer.jobs.firstOrNull { it.big && it.running }
    private var last: Job? = null
    private val tick = object : Runnable { override fun run() { val j = now(); if (j != null) { last = j; notes.notify(1, note(j)); h.postDelayed(this, 1000) } else { ticking = false; stopForeground(STOP_FOREGROUND_REMOVE); last?.let { if (it.error != "stopped") notes.notify(2, end(it)) }; stopSelf() } } }
    private fun open() = PendingIntent.getActivity(this, 0, Intent(this, Home::class.java).putExtra("page", "jobs"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    private fun note(j: Job?): Notification { val say = Store.say(this); val b = Notification.Builder(this, "work").setSmallIcon(R.drawable.ic_download).setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open()).setCategory(Notification.CATEGORY_PROGRESS)
        if (j == null) return b.setContentTitle("Droidmony").build(); val p = j.whole; return b.setContentTitle(j.title).setContentText("${(p * 100).toInt()}%  " + j.steps.getOrElse(j.step) { "" }).setSubText(if (j.speed > 0) droidmony.Meter.size(j.speed) + "/s" else null).setProgress(1000, (p * 1000).toInt(), false)
            .addAction(Notification.Action.Builder(null, say(R.string.stop_2), PendingIntent.getService(this, 1, Intent(this, Work::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)).build()).build() }
    private fun end(j: Job): Notification { val say = Store.say(this); return Notification.Builder(this, "work").setSmallIcon(if (j.error == null) R.drawable.ic_check_circle else R.drawable.ic_error).setAutoCancel(true).setContentIntent(open()).setContentTitle(j.title).setContentText(j.error ?: say(R.string.ready)).build() }
    /** Android gives such work a limited time a day; the work itself goes on as long as the app is in front. */
    override fun onTimeout(id: Int, type: Int) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    override fun onDestroy() { h.removeCallbacks(tick); lock?.let { if (it.isHeld) it.release() }; wifi?.let { if (it.isHeld) it.release() }; super.onDestroy() }
    companion object { fun begin(c: Context) { try { c.startForegroundService(Intent(c, Work::class.java)) } catch (e: Exception) { android.util.Log.w("msh", "work", e) } } }
}
