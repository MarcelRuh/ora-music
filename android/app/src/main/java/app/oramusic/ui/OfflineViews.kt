package app.oramusic.ui

import java.util.EnumSet

enum class OfflineView { LIBRARY, LISTS, ALBUM, FOLDER, PLAYLIST, SEARCH }

/**
 * Merkt sich, welche Ansichten seit einem Netzausfall noch die heruntergeladene Kopie zeigen,
 * damit sie alle neu geladen werden, sobald der Server wieder antwortet. Nur im Main-Thread benutzen.
 */
class OfflineViews {
    private val stale = EnumSet.noneOf(OfflineView::class.java)
    private var lost = false

    /** Kein Netz bei einer Anfrage; [view] ist die Ansicht, die sie laden sollte (null = andere Aktion). */
    fun failed(view: OfflineView?) {
        lost = true
        if (view != null) stale += view
    }

    /** Der Server hat geantwortet. @return true, wenn er vorher weg war oder noch Ansichten veraltet sind */
    fun succeeded(view: OfflineView?): Boolean {
        val refresh = lost || stale.any { it != view }
        lost = false
        if (view != null) stale -= view
        return refresh
    }

    /** Ansichten, die jetzt neu zu laden sind. Scheitert das wieder am Netz, meldet [failed] sie erneut. */
    fun takeStale(): Set<OfflineView> = EnumSet.copyOf(stale).also { stale.clear() }

    fun clear() {
        lost = false
        stale.clear()
    }
}
