package moe.n4tsu.ash

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * 蓝牙基础状态桥接（Level A）：监听宿主 BluetoothAdapter 开关、名称、已配对设备与蓝牙音频路由，
 * 并原子写入容器 `/dev/msh/bt` 供虚拟 `libbt_vendor.z.so` 与 Droidmony 状态页面读取。
 * 未授 `BLUETOOTH_CONNECT` 权限时仅输出 `perm=0` 与音频路由提示，不抛异常。
 */
class BluetoothBridge(private val c: Context, private val out: File) {
    private val h = Handler(Looper.getMainLooper())
    private val bm = c.getSystemService(BluetoothManager::class.java)
    private val am = c.getSystemService(AudioManager::class.java)
    private var last = ""
    @Volatile private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            save()
        }
    }

    private val audioCb = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) { save() }
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) { save() }
    }

    init {
        out.mkdirs()
        save()
        try {
            val filter = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothAdapter.ACTION_LOCAL_NAME_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            c.registerReceiver(receiver, filter)
            am?.registerAudioDeviceCallback(audioCb, h)
            registered = true
        } catch (e: Exception) {
            android.util.Log.w("msh", "bt register", e)
        }
    }

    @SuppressLint("MissingPermission")
    fun save() {
        val granted = c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        var on = false
        var name = ""
        val bonded = ArrayList<String>()
        if (granted) {
            try {
                val adapter = bm?.adapter
                if (adapter != null) {
                    on = adapter.isEnabled
                    name = (adapter.name ?: "").replace('\n', ' ').replace('\r', ' ').trim()
                    if (on) {
                        adapter.bondedDevices?.take(16)?.forEach { dev ->
                            val dn = (dev.name ?: dev.address ?: "").replace('\n', ' ').replace('|', ' ').trim()
                            if (dn.isNotEmpty()) bonded += dn
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("msh", "bt read", e)
            }
        }
        val audioRoute = detectBtAudio()
        val text = buildString {
            append("perm=").append(if (granted) 1 else 0).append('\n')
            append("on=").append(if (on) 1 else 0).append('\n')
            append("name=").append(name).append('\n')
            append("bonded_count=").append(bonded.size).append('\n')
            append("bonded=").append(bonded.joinToString("|")).append('\n')
            append("audio=").append(audioRoute).append('\n')
        }
        if (text != last || !File(out, "bt").exists()) {
            last = text
            Net.write(out, "bt", text)
        }
    }

    private fun detectBtAudio(): String {
        val mgr = am ?: return ""
        return try {
            val outs = mgr.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val bt = outs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                    it.type == AudioDeviceInfo.TYPE_BLE_BROADCAST
            }
            bt?.productName?.toString()?.replace('\n', ' ')?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun close() {
        if (!registered) return
        registered = false
        try { c.unregisterReceiver(receiver) } catch (_: Exception) {}
        try { am?.unregisterAudioDeviceCallback(audioCb) } catch (_: Exception) {}
    }
}
