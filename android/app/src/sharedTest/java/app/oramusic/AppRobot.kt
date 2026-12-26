package app.oramusic

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.oramusic.data.Target

/** Gemeinsame Handgriffe: App abgemeldet starten, anmelden, auf Inhalte warten. */
class AppRobot(private val compose: ComposeTestRule) {
    fun start(): ActivityScenario<MainActivity> {
        val app = ApplicationProvider.getApplicationContext<OraApp>()
        app.sessions.clearToken()
        app.sessions.setTarget(Target.DEVICE)
        app.forgetListening()
        prepareHost(app)
        return ActivityScenario.launch(MainActivity::class.java)
    }

    fun login(url: String) {
        waitFor(hasText("Server-Adresse"))
        field("Server-Adresse").performTextReplacement(url)
        field("Benutzername").performTextReplacement("mia")
        field("Passwort").performTextInput("geheim")
        compose.onNode(hasText("Anmelden")).performScrollTo().performClick()
        waitFor(hasText("Start"))
    }

    fun waitFor(m: SemanticsMatcher) =
        compose.waitUntil("sichtbar: ${m.description}", TIMEOUT) { compose.onAllNodes(m).fetchSemanticsNodes().isNotEmpty() }

    fun waitGone(m: SemanticsMatcher) =
        compose.waitUntil("weg: ${m.description}", TIMEOUT) { compose.onAllNodes(m).fetchSemanticsNodes().isEmpty() }

    fun has(description: String): Boolean = compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty()

    private fun field(label: String) = compose.onNode(hasText(label) and hasSetTextAction())

    companion object {
        const val TIMEOUT = 15_000L
        fun action(label: String) = SemanticsMatcher("Aktion \"$label\"") { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }
    }
}
