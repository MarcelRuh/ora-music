package app.oramusic

import app.oramusic.data.AppRelease
import app.oramusic.update.ApkFile
import app.oramusic.update.AppUpdater
import app.oramusic.update.AppUpdater.State
import app.oramusic.update.UpdateException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class AppUpdaterTest {
    @get:Rule val tmp = TemporaryFolder()

    private val release = AppRelease(5, "1.4.0", 3, ABC)
    private val offline = State.Failed(null, "Server nicht erreichbar.")

    @Test fun failedSilentCheckKeepsKnownUpdate() {
        assertEquals(State.Available(release), AppUpdater.afterSilentCheck(State.Available(release), offline))
        val failedInstall = State.Failed(release, "Zu wenig Speicherplatz auf dem Handy.")
        assertEquals(failedInstall, AppUpdater.afterSilentCheck(failedInstall, offline))
    }

    @Test fun failedSilentCheckStaysSilent() {
        assertEquals(State.Idle, AppUpdater.afterSilentCheck(State.Idle, offline))
        assertEquals(State.Idle, AppUpdater.afterSilentCheck(offline, offline))
    }

    @Test fun successfulSilentCheckReplacesOldState() {
        val newer = State.Available(release.copy(versionCode = 6))
        assertEquals(newer, AppUpdater.afterSilentCheck(State.Available(release), newer))
        assertEquals(State.UpToDate, AppUpdater.afterSilentCheck(State.Failed(release, "x"), State.UpToDate))
    }

    @Test fun resultOfReplacedInstallationIsIgnored() {
        assertTrue(AppUpdater.isOutdated(current = 12, received = 11))
        assertFalse(AppUpdater.isOutdated(current = 12, received = 12))
        assertFalse(AppUpdater.isOutdated(AppUpdater.NO_SESSION, received = 11)) // App neu gestartet
        assertFalse(AppUpdater.isOutdated(current = 12, AppUpdater.NO_SESSION))
    }

    @Test fun rawSystemMessagesAreNotShown() {
        assertEquals("Nicht angemeldet.", AppUpdater.failureText(UpdateException("Nicht angemeldet.")))
        assertEquals(
            "Download abgebrochen. Verbindung zum Server prüfen.",
            AppUpdater.failureText(IOException("unexpected end of stream on http://10.0.0.1/...")),
        )
        assertEquals(
            "Zu wenig Speicherplatz auf dem Handy.",
            AppUpdater.failureText(IOException("write failed", IOException("ENOSPC (No space left on device)"))),
        )
        assertEquals("Update fehlgeschlagen.", AppUpdater.failureText(IllegalStateException("intern")))
    }

    @Test fun onlyCompleteUnchangedApkIsReused() {
        val apk = File(tmp.root, "update.apk")
        assertFalse(ApkFile.matches(apk, 3, ABC)) // noch nicht geladen
        apk.writeText("abc")
        assertTrue(ApkFile.matches(apk, 3, ABC))
        assertTrue(ApkFile.matches(apk, 3, ABC.uppercase()))
        assertFalse(ApkFile.matches(apk, 4, ABC)) // unvollstaendig
        apk.writeText("abd")
        assertFalse(ApkFile.matches(apk, 3, ABC)) // veraendert
    }

    private companion object {
        /** SHA-256 von "abc" */
        const val ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
