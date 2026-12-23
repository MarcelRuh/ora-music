package app.oramusic

import kotlinx.coroutines.CancellationException

/** Nur für optionale Folgeschritte, deren Ausfall die Hauptaktion nicht rückgängig macht. */
internal inline fun bestEffort(block: () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Beispielsweise bei Netzverlust bleibt der letzte Stand erhalten.
    }
}
