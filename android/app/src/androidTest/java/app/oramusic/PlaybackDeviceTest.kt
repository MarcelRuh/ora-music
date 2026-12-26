package app.oramusic

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oramusic.data.Session
import app.oramusic.data.SessionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Nur auf dem Gerät: echter Player-Dienst mit Audioausgabe und echter Keystore. */
@RunWith(AndroidJUnit4::class)
class PlaybackDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val robot = AppRobot(compose)

    @Test fun mixPlaysThroughAndReportsEachTrackOnce() {
        val server = FakeServer(role = "listener")
        server.use {
            robot.start().use {
                robot.login(server.url)
                robot.waitFor(hasText("Zufallsmix"))
                compose.onNode(hasText("Zufallsmix")).performClick()
                val mini = AppRobot.action("Player öffnen")
                robot.waitFor(mini and hasText("Erster Titel"))
                robot.waitFor(mini and hasText("Zweiter Titel"))
                compose.waitUntil("beide Titel gemeldet", 30_000) { server.calls.count { it == "POST /api/history" } >= 2 }

                compose.onNode(mini).performClick()
                robot.waitFor(hasContentDescription("Warteschlange"))
                compose.onNode(hasContentDescription("Warteschlange")).performClick()
                robot.waitFor(hasText("2 Titel"))
                assertEquals(2, server.calls.count { it == "POST /api/history" })
                assertTrue(server.calls.none { "/api/player" in it })
            }
        }
    }

    @Test fun sessionAndRoleSurviveARestart() {
        val app = ApplicationProvider.getApplicationContext<OraApp>()
        SessionStore(app).save(Session("https://musik.example.de", "mia", "test-token", listener = true))
        val again = SessionStore(app)
        assertTrue("Keystore nutzbar", again.isPersistent)
        assertEquals(Session("https://musik.example.de", "mia", "test-token", listener = true), again.session.value)
        again.clearToken()
        assertEquals(null, SessionStore(app).session.value)
        assertEquals("mia", SessionStore(app).lastUsername)
    }
}
