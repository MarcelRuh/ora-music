package app.oramusic

import app.oramusic.playback.ControllerPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerPolicyTest {
    private val own = "app.oramusic"
    private val auto = ControllerPolicy.ANDROID_AUTO
    private val installed = mapOf(
        OWN to setOf(own),
        AUTO to setOf(auto),
        LISTENER to setOf("com.example.watch"),
        EVIL to setOf("com.evil"),
    )

    private fun policy(genuineCar: Boolean = true) = ControllerPolicy(
        ownUid = OWN,
        ownPackage = own,
        packagesOf = { installed[it].orEmpty() },
        controlsMedia = { it == SYSTEM_UI || it == BLUETOOTH },
        isGenuineCarApp = { _, _ -> genuineCar },
    )

    @Test
    fun `eigene App und Medien-Benachrichtigung duerfen`() {
        assertTrue(policy().allows(own, OWN, trusted = false, car = false))
    }

    @Test
    fun `System-UI und Bluetooth duerfen auch ohne sichtbaren Paketnamen`() {
        assertTrue(policy().allows("com.android.systemui", SYSTEM_UI, trusted = true, car = false))
        assertTrue(policy().allows("com.android.bluetooth", BLUETOOTH, trusted = true, car = false))
    }

    @Test
    fun `App mit Benachrichtigungszugriff darf unter eigenem Namen`() {
        assertTrue(policy().allows("com.example.watch", LISTENER, trusted = true, car = false))
    }

    @Test
    fun `echtes Android Auto darf, nachgemachtes nicht`() {
        assertTrue(policy().allows(auto, AUTO, trusted = false, car = true))
        assertFalse(policy(genuineCar = false).allows(auto, AUTO, trusted = false, car = true))
    }

    @Test
    fun `fremde App wird abgelehnt`() {
        assertFalse(policy().allows("com.evil", EVIL, trusted = false, car = false))
    }

    @Test
    fun `geliehener Paketname wird abgelehnt`() {
        assertFalse(policy().allows(own, EVIL, trusted = false, car = false))
        assertFalse(policy().allows("com.example.watch", EVIL, trusted = true, car = false))
        assertFalse(policy().allows(auto, EVIL, trusted = false, car = true))
    }

    @Test
    fun `unbekannte UID wird trotz Vertrauens-Merkmal abgelehnt`() {
        assertFalse(policy().allows("com.example.watch", UNKNOWN, trusted = true, car = false))
    }

    @Test
    fun `Android 8 ohne UID entscheidet nach dem Namen vom System`() {
        assertTrue(policy().allows(own, NO_UID, trusted = false, car = false))
        assertTrue(policy().allows("com.android.systemui", NO_UID, trusted = true, car = false))
        assertTrue(policy().allows(auto, NO_UID, trusted = false, car = true))
        assertFalse(policy().allows("com.evil", NO_UID, trusted = false, car = false))
    }

    @Test
    fun `Zertifikate von Android Auto sind vollstaendige SHA-256-Werte`() {
        val certs = ControllerPolicy.androidAutoCertificates()
        assertEquals(2, certs.size)
        certs.forEach { assertEquals(32, it.size) }
        assertEquals(0xfd.toByte(), certs[0][0])
        assertEquals(0x95.toByte(), certs[1][31])
    }

    private companion object {
        const val NO_UID = -1
        const val BLUETOOTH = 1002
        const val SYSTEM_UI = 10_010
        const val AUTO = 10_100
        const val LISTENER = 10_101
        const val OWN = 10_200
        const val EVIL = 10_300
        const val UNKNOWN = 10_999
    }
}
