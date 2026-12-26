package app.oramusic

import android.content.ComponentName
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory
import app.oramusic.playback.PlaybackService
import org.robolectric.Shadows.shadowOf

/**
 * Robolectric hat keine Audioausgabe: Der Player-Dienst bleibt hier aus, die Oberfläche läuft trotzdem ganz.
 * Außerdem startet es je Test eine neue App in derselben JVM. AndroidX merkt sich aber die erste und gäbe
 * dem ViewModel deren Anmeldung – auf dem Gerät gibt es nur eine App je Prozess.
 */
fun prepareHost(app: OraApp) {
    shadowOf(app).declareComponentUnbindable(ComponentName(app, PlaybackService::class.java))
    AndroidViewModelFactory::class.java.declaredFields.single { it.type == AndroidViewModelFactory::class.java }
        .apply { isAccessible = true }.set(null, null)
}
