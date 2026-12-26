package app.oramusic.offline

/**
 * Begrenzt automatische Wiederholungen fehlgeschlagener Downloads: ein dauerhaft defekter Titel soll weder
 * Akku noch Datenvolumen verbrauchen. „Erneut versuchen“ von Hand beginnt wieder bei null.
 */
internal class RetryBudget(private val max: Int = MAX_TRIES) {
    private val used = HashMap<String, Int>()

    /** true und ein Versuch weniger, solange für [id] noch einer übrig ist. */
    fun take(id: String): Boolean {
        val n = used[id] ?: 0
        if (n >= max) return false
        used[id] = n + 1
        return true
    }

    /** Fertig geladen oder nicht mehr gewünscht. */
    fun forget(id: String) { used.remove(id) }

    fun reset() = used.clear()

    /** Wartezeit vor dem nächsten Versuch von [failed], je Versuch länger; null = alle Versuche verbraucht. */
    fun delayMs(failed: Collection<String>): Long? =
        failed.map { used[it] ?: 0 }.filter { it < max }.minOrNull()?.let { FIRST_DELAY_MS shl (2 * it) }

    companion object {
        const val MAX_TRIES = 3
        const val FIRST_DELAY_MS = 30_000L
    }
}
