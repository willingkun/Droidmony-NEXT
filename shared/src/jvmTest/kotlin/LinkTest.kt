import droidmony.Link
import droidmony.Settings
import kotlin.test.*

/** 覆盖 Link 的安全类型映射、KV 解析、网络配置键判断、信号档位钳制及 Wi-Fi/SIM 生成逻辑。 */
class LinkTest {
    @Test fun securityKeys() {
        assertEquals("NONE", Link.securityKey(0))
        assertEquals("WEP", Link.securityKey(1))
        assertEquals("WPA-PSK", Link.securityKey(2))
        assertEquals("WPA-EAP", Link.securityKey(3))
        assertEquals("SAE", Link.securityKey(4))
        assertEquals("WPA3-EAP", Link.securityKey(5))
        assertEquals("OWE", Link.securityKey(6))
        assertEquals("WPA3-EAP-192", Link.securityKey(9))
        assertEquals("WPA-PSK", Link.securityKey(11))
        assertNull(Link.securityKey(99))
    }

    @Test fun helpers() {
        val kv = Link.parseKv("mtu=1480\ndns2=1.1.1.1\nempty=\nbadline\n")
        assertEquals("1480", kv["mtu"])
        assertEquals("1.1.1.1", kv["dns2"])
        assertEquals("", kv["empty"])
        assertNull(kv["badline"])

        assertTrue(Link.isLinkKey("net.mode"))
        assertTrue(Link.isLinkKey("sim.0.level"))
        assertFalse(Link.isLinkKey("perf.mode"))

        assertEquals(0, Link.clampLevel(-3))
        assertEquals(3, Link.clampLevel(3))
        assertEquals(5, Link.clampLevel(9))
    }

    @Test fun wifiAndSimOverrides() {
        val s = Settings("net.mode=wifi\nnet.wifi=Home-5G\nsim.0.name=TestNet\nsim.0.type=20\nsim.0.level=5\n")
        val w = Link.parseKv(Link.wifi(s, ""))
        assertEquals("Home-5G", w["ssid"])
        assertEquals("5180", w["freq"])

        val mobile = Settings("net.mode=mobile\n")
        assertEquals("", Link.wifi(mobile, "ssid=Real\nfreq=2412\n"))

        val sim = Link.parseKv(Link.sim(s, 0, "zone=28800\n"))
        assertEquals("5", sim["state"])
        assertEquals("TestNet", sim["netname"])
        assertEquals("20", sim["type"])
        assertEquals("5", sim["level"])
        assertEquals("28800", sim["zone"])
    }
}
