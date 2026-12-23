package app.oramusic

import app.oramusic.data.ServerUrl
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlTest {
    @Test fun normalizeAddsHttpsAndTrimsSlash() {
        assertEquals("https://musik.example.de", ServerUrl.normalize(" musik.example.de/ "))
        assertEquals("http://192.168.1.20:8780", ServerUrl.normalize("http://192.168.1.20:8780/"))
        assertNull(ServerUrl.normalize(""))
        assertNull(ServerUrl.normalize("http://"))
    }

    @Test fun insecurePublicOnlyForHttpOutsideLan() {
        assertTrue(ServerUrl.isInsecurePublic("http://musik.example.de"))
        assertFalse(ServerUrl.isInsecurePublic("https://musik.example.de"))
        assertFalse(ServerUrl.isInsecurePublic("http://192.168.1.20:8780"))
        assertFalse(ServerUrl.isInsecurePublic("http://172.20.0.5:8780"))
        assertTrue(ServerUrl.isInsecurePublic("http://172.40.0.5:8780"))
        assertFalse(ServerUrl.isInsecurePublic("http://zimaos.local:8780"))
    }

    @Test fun insecurePublicIpv6() {
        assertFalse(ServerUrl.isInsecurePublic("http://[::1]:8780"))
        assertFalse(ServerUrl.isInsecurePublic("http://[fd12:3456::5]:8780"))
        assertFalse(ServerUrl.isInsecurePublic("http://[fe80::1]:8780"))
        assertTrue(ServerUrl.isInsecurePublic("http://[2001:db8::5]:8780"))
        assertFalse(ServerUrl.isInsecurePublic("https://[2001:db8::5]"))
    }

    @Test fun localServerHintIsIndependentOfTransport() {
        assertTrue(ServerUrl.isLocalServer("https://zimaos.local"))
        assertTrue(ServerUrl.isLocalServer("https://[fd12::a]"))
        assertTrue(ServerUrl.isLocalServer("http://10.2.3.4:8780"))
        assertFalse(ServerUrl.isLocalServer("https://musik.example.org"))
        assertFalse(ServerUrl.isLocalServer("http://"))
    }

    @Test fun localNamesUsePrivateRouteWhenAvailable() {
        val privateIp = InetAddress.getByName("192.168.3.8")
        val global = InetAddress.getByName("2001:db8::1")
        val mixed = listOf(global, privateIp)
        for (host in listOf("nas.fritz.box", "fritz.box", "server.home", "zima.internal", "ora.local")) {
            assertFalse(ServerUrl.isInsecurePublic("http://$host"))
            assertEquals(listOf(privateIp), ServerUrl.routes(host, mixed))
            assertEquals(listOf(global), ServerUrl.routes(host, listOf(global)))
        }
        assertTrue(ServerUrl.isInsecurePublic("http://notfritz.box"))
        assertTrue(ServerUrl.isInsecurePublic("http://100.64.1.1"))
        assertEquals(mixed, ServerUrl.routes("music.example.org", mixed))
    }

    @Test fun onlyPrivatePeersForHttp() {
        listOf("127.0.0.1", "10.1.1.1", "172.16.0.1", "192.168.10.8", "169.254.1.2",
            "::1", "fc00::23", "fd80::20", "fe80::2").forEach {
            assertTrue(it, ServerUrl.isLanAddress(InetAddress.getByName(it)))
        }
        listOf("0.0.0.0", "172.32.0.1", "203.0.113.1", "::", "2001:db8::1", "ff02::1", "fc0::1").forEach {
            assertFalse(it, ServerUrl.isLanAddress(InetAddress.getByName(it)))
        }
    }

    @Test fun resolveRelativeAndAbsolute() {
        assertEquals("https://h/api/covers/a?sig=x", ServerUrl.resolve("https://h/", "/api/covers/a?sig=x"))
        assertEquals("https://i.scdn.co/x", ServerUrl.resolve("https://h", "https://i.scdn.co/x"))
        assertNull(ServerUrl.resolve("https://h", null))
    }
}
