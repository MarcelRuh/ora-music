package app.oramusic

import app.oramusic.ui.OfflineView
import app.oramusic.ui.OfflineViews
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineViewsTest {
    private val views = OfflineViews()

    @Test fun openFolderShownFromDownloadsIsReloadedWithTheRest() {
        views.failed(OfflineView.LIBRARY)
        views.failed(OfflineView.FOLDER)
        views.succeeded(OfflineView.LIBRARY)
        assertEquals(setOf(OfflineView.FOLDER), views.takeStale())
        assertEquals(emptySet<OfflineView>(), views.takeStale())
    }

    /** Sonst bleiben Alben und Listen auf den Downloads stehen, obwohl der Server wieder antwortet. */
    @Test fun firstAnswerAfterAnOutageRefreshesTheRest() {
        views.failed(OfflineView.LIBRARY)
        views.failed(OfflineView.LISTS)
        assertTrue(views.succeeded(OfflineView.FOLDER))
    }

    @Test fun failedActionAlsoCountsAsOutage() {
        views.failed(null)
        assertTrue(views.succeeded(null))
        assertFalse(views.succeeded(null))
    }

    /** Ein dauerhaft fehlerhafter Abruf (z. B. 500) darf nicht bei jeder Aktion alles neu laden. */
    @Test fun staleViewIsOfferedOnlyOnce() {
        views.failed(OfflineView.ALBUM)
        assertTrue(views.succeeded(OfflineView.LIBRARY))
        views.takeStale()
        assertFalse(views.succeeded(null))
    }

    @Test fun nothingToDoWhileOnline() {
        assertFalse(views.succeeded(OfflineView.LIBRARY))
        assertFalse(views.succeeded(null))
    }
}
