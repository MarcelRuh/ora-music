package app.oramusic

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.oramusic.data.Session
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Die echte App gegen einen kleinen Testserver. Läuft als Unit-Test (Robolectric) und unverändert auf dem Gerät. */
@RunWith(AndroidJUnit4::class)
class AppScreensTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val robot = AppRobot(compose)
    private val list get() = compose.onAllNodes(hasScrollToNodeAction()).onFirst()

    private fun run(server: FakeServer, check: (ActivityScenario<MainActivity>) -> Unit) = server.use {
        robot.start().use {
            robot.login(server.url)
            check(it)
        }
    }

    @Test fun listenerGetsHomeAndStatsButNoAdministration() {
        val server = FakeServer(role = "listener")
        run(server) {
            robot.waitFor(hasText("Erster Titel"))
            compose.onNode(hasText("Zufallsmix")).assertExists()
            robot.waitFor(hasScrollToNodeAction())
            list.performScrollToNode(hasText("3 Std. 20 Min."))
            list.performScrollToNode(hasText("Am meisten gehört"))
            assertFalse(robot.has("Wiedergabe auf: Dieses Gerät. Ändern"))
            compose.onNode(hasText("Ordner")).performClick()
            robot.waitFor(hasText("Erster Titel"))
            assertFalse(robot.has("Bibliothek neu einlesen"))
            assertTrue("Hörer fragen den Serverplayer nie ab", server.calls.none { "/api/player" in it })
        }
    }

    @Test fun olderServerStillWorksForAdmins() {
        // Nach einer Abmeldung sind Adresse und Benutzername vorausgefüllt.
        ApplicationProvider.getApplicationContext<OraApp>().sessions
            .save(Session("http://127.0.0.1:1234", "vorher", "test-token"))
        run(FakeServer(modern = false)) {
            robot.waitFor(hasText("Erstes Album"))
            compose.onNode(hasText("Zufallsmix")).assertDoesNotExist()
            compose.onNode(hasText("Deine Statistik")).assertDoesNotExist()
            assertTrue(robot.has("Wiedergabe auf: Dieses Gerät. Ändern"))
        }
    }

    @Test fun playerOpensFromMiniPlayerAndClosesAgain() {
        run(FakeServer(role = "admin")) { app ->
            compose.onNode(hasContentDescription("Wiedergabe auf: Dieses Gerät. Ändern")).performClick()
            robot.waitFor(hasText("Server-Lautsprecher"))
            compose.onNode(hasText("Server-Lautsprecher")).performClick()
            val mini = AppRobot.action("Player öffnen")
            val close = hasContentDescription("Player schließen")
            robot.waitFor(mini and hasText("Erster Titel"))

            compose.onNode(mini).performClick()
            robot.waitFor(close)
            compose.onNode(mini).assertDoesNotExist() // für TalkBack verdeckt
            compose.onNode(close).performClick()
            robot.waitGone(close)

            compose.onNode(mini).performTouchInput { swipeUp(startY = centerY, endY = centerY - 900f) }
            robot.waitFor(close)
            app.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            robot.waitGone(close)

            compose.onNode(mini).performClick()
            robot.waitFor(close)
            compose.waitForIdle()
            compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Player")).performTouchInput { swipeDown() }
            robot.waitGone(close)
            robot.waitFor(mini)
        }
    }
}
