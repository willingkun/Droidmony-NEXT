package droidmony

/** One HarmonyOS: a folder below the app's files with root/ (its file tree) and run/ (what the runtime makes), and its settings in devices/ID.conf. */
class Device(val id: String, val conf: Settings) {
    val name get() = conf[Settings.NAME].ifEmpty { id }
    val pc get() = conf.pc
    val tablet get() = conf.tablet
    /** The device whose system files this one borrows, or null. */
    val base get() = conf[Settings.BASE].ifEmpty { null }
}

object Fleet {
    /** The two folders that were there before Droidmony knew more than one device. They stay where they are. */
    const val VERSION = "firmware.version"; const val MODEL = "firmware.model"
    val old = listOf("msh" to "phone", "msh-pc" to "pc")
    private val rule = Regex("[a-z0-9][a-z0-9-]{0,30}")
    fun valid(id: String) = rule.matches(id)

    /** The next free folder. */
    fun fresh(taken: Collection<String>): String { var i = 1; while ("d$i" in taken) i++; return "d$i" }

    /** The settings of an older Droidmony, which knew one file for both, for one of the two folders. The serial number above all has to stay: HarmonyOS makes its device number from it. */
    fun adopt(text: String, kind: String, name: String): Settings {
        val from = Settings(text); val to = Settings(); val pc = kind == "pc"
        to[Settings.KIND] = kind; to[Settings.NAME] = name
        for (k in from.keys) when {
            k == "system" || k == Settings.AUTOSTART || k == Settings.SETUP || k == Settings.MENU || k == Settings.LAST -> {}
            k.startsWith("pc.device.") -> if (pc) to[k.substring(3)] = from[k]
            k.startsWith("device.") -> if (!pc) to[k] = from[k]
            else -> to[k] = from[k]
        }
        if (!to.has(Identity.SERIAL)) to[Identity.SERIAL] = Identity.serial()
        return to
    }

    /** A new device beside `from`: the same kind and habits, but a machine of its own. */
    fun beside(from: Device, name: String): Settings {
        val s = Settings(from.conf.toString())
        for (k in s.keys) if (k.startsWith("device.") || k.startsWith("net.") || k.startsWith("sim.") || k == Settings.ZONE) s[k] = ""
        s[Settings.NAME] = name; s[Settings.BASE] = from.base ?: from.id; s[Identity.SERIAL] = Identity.serial()
        return s
    }

    fun users(id: String, all: List<Device>) = all.filter { it.base == id }

    /**
     * How a new root is laid over the system files of another: `own` are folders that are made anew because something below them is changed for each device;
     * files in them are copied, folders beside them are only links to the other device's.
     */
    val own = setOf(
        "", "system", "system/etc", "system/etc/multimodalinput", "system/etc/communication", "system/etc/communication/netmanager_ext", "system/lib",
        "vendor", "vendor/etc", "sys_prod", "sys_prod/etc", "sys_prod/etc/param", "sys_prod/etc/window", "sys_prod/etc/window/resources", "sys_prod/etc/bootanimation",
        "sys_prod/etc/audio", "sys_prod/etc/settings_data", "sys_prod/etc/oobe",
    )
    /** What belongs to one device alone and is never taken over: data, the security chip's secrets, what the runtime makes at each start. */
    val never = setOf("data", "dev", "log", "mnt", "storage", "config", "tmp", ".wipe", "updater", "eng_system", "eng_chipset", "module_update")
    /** Small, and written to by both. */
    val copied = setOf(".fake", "sys")

    enum class How { LINK, COPY, DESCEND, SKIP }
    fun how(path: String, folder: Boolean): How = when {
        '/' !in path && path in never -> How.SKIP
        path in copied -> How.COPY
        !folder -> How.COPY
        path in own -> How.DESCEND
        else -> How.LINK
    }
}
