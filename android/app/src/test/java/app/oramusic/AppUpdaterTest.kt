package app.oramusic

import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import app.oramusic.update.ReleaseCheck
import app.oramusic.update.InstallReceiver
import android.content.pm.PackageInstaller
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

    @Test fun onlyPlausibleReleasesAreOffered() {
        val good = AppRelease(9, "1.5.1", 20_000_000, ABC)
        assertTrue(ReleaseCheck.isPlausible(good))
        assertTrue(ReleaseCheck.isPlausible(good.copy(sha256 = ABC.uppercase())))
        assertFalse(ReleaseCheck.isPlausible(good.copy(sha256 = "")))
        assertFalse(ReleaseCheck.isPlausible(good.copy(sha256 = ABC.dropLast(1))))
        assertFalse(ReleaseCheck.isPlausible(good.copy(sha256 = "z" + ABC.drop(1))))
        assertFalse(ReleaseCheck.isPlausible(good.copy(size = 0)))
        assertFalse(ReleaseCheck.isPlausible(good.copy(size = -1)))
        assertFalse(ReleaseCheck.isPlausible(good.copy(size = ReleaseCheck.MAX_SIZE + 1)))
    }

    @Test fun apkMustBeTheAnnouncedVersionOfThisApp() {
        val own = setOf("cert-a")
        fun problem(pkg: String? = "app.oramusic", code: Long = 9, certs: Set<String> = own, installed: Set<String> = own) =
            ReleaseCheck.apkProblem(pkg, code, certs, "app.oramusic", 9, installed)
        assertNull(problem())
        assertNull(problem(certs = setOf("cert-a", "cert-b"))) // Schluesselwechsel mit Nachweis
        assertNull(problem(certs = emptySet())) // nicht lesbar: Android prueft die Signatur selbst
        assertNull(problem(installed = emptySet()))
        assertNotNull(problem(pkg = null)) // keine lesbare APK
        assertNotNull(problem(pkg = "app.anders"))
        assertNotNull(problem(code = 7))
        assertNotNull(problem(certs = setOf("cert-b")))
    }

    @Test fun installFailuresAreExplainedInGerman() {
        assertEquals("Zu wenig Speicherplatz auf dem Handy.", InstallReceiver.failureText(PackageInstaller.STATUS_FAILURE_STORAGE))
        assertEquals("Das Handy hat die Installation blockiert.", InstallReceiver.failureText(PackageInstaller.STATUS_FAILURE_BLOCKED))
        assertEquals("Die Installationsdatei ist ungültig. Bitte erneut versuchen.", InstallReceiver.failureText(PackageInstaller.STATUS_FAILURE_INVALID))
        assertEquals("Installation fehlgeschlagen. Bitte erneut versuchen.", InstallReceiver.failureText(PackageInstaller.STATUS_FAILURE))
        assertEquals("Installation fehlgeschlagen. Bitte erneut versuchen.", InstallReceiver.failureText(9999))
    }

    private companion object {
        /** SHA-256 von "abc" */
        const val ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    }
}
