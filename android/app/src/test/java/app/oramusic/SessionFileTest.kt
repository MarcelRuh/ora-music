package app.oramusic

import app.oramusic.data.openOrReset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Verschluesselte Sitzung: voruebergehende Fehler duerfen niemanden abmelden, eine defekte Datei wird ersetzt. */
class SessionFileTest {
    private var resets = 0

    private fun open(vararg works: Boolean): String? {
        var attempt = 0
        return openOrReset(reset = { resets++ }) {
            if (works[attempt++]) "ok" else throw java.security.GeneralSecurityException("defekt")
        }
    }

    @Test fun healthyFileIsNeverReset() {
        assertEquals("ok", open(true))
        assertEquals(0, resets)
    }

    @Test fun shortKeystoreFailureKeepsTheLogin() {
        assertEquals("ok", open(false, true))
        assertEquals(0, resets)
    }

    @Test fun brokenFileIsReplacedSoTheNextLoginPersists() {
        assertEquals("ok", open(false, false, true))
        assertEquals(1, resets)
    }

    @Test fun unusableKeystoreFallsBackToMemory() {
        assertNull(open(false, false, false))
        assertEquals(1, resets)
    }
}
