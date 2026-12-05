package app.oramusic

import app.oramusic.data.ServerUrl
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

    @Test fun resolveRelativeAndAbsolute() {
        assertEquals("https://h/api/covers/a?sig=x", ServerUrl.resolve("https://h/", "/api/covers/a?sig=x"))
        assertEquals("https://i.scdn.co/x", ServerUrl.resolve("https://h", "https://i.scdn.co/x"))
        assertNull(ServerUrl.resolve("https://h", null))
    }
}
