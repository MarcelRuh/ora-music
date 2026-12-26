package app.oramusic.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Wiedergabeziel fuer lokale Musik. */
enum class Target { DEVICE, SERVER }

data class Session(val serverUrl: String, val username: String, val token: String)

/**
 * Oeffnet die verschluesselte Ablage. Der Keystore antwortet direkt nach dem Start gelegentlich kurz
 * nicht: deshalb zuerst erneut versuchen, erst dann die unlesbare Datei verwerfen und neu anlegen.
 * null = Keystore nicht nutzbar.
 */
internal fun <T : Any> openOrReset(reset: () -> Unit, open: () -> T): T? {
    fun attempt(): T? = runCatching(open).getOrNull()
    return attempt() ?: attempt() ?: run {
        reset()
        attempt()
    }
}

/**
 * Speichert Server-Adresse und Anmelde-Token verschluesselt (Android Keystore).
 * Es gibt keine Zugangsdaten im APK; das Passwort wird nie gespeichert.
 */
class SessionStore(private val context: Context) {
    /** Unlesbar (selten, z. B. nach Geraete-Wiederherstellung): verwerfen, danach einmal neu anmelden. */
    private fun discardFile() { context.deleteSharedPreferences(FILE) }

    /** null = Keystore nicht nutzbar; dann nur im Speicher (nie Klartext auf Disk). */
    // Bestehende verschlüsselte Sitzungen bis zur expliziten Datenmigration weiter lesen.
    @Suppress("DEPRECATION")
    @Volatile private var prefs: SharedPreferences? = openOrReset(reset = ::discardFile) {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, FILE, key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }
    private val memory = HashMap<String, String>()

    init {
        // Alte Klartext-Fallback-Datei frueherer Versionen immer entfernen
        context.deleteSharedPreferences("ora_session_fallback")
    }

    /** Ein nicht entschluesselbarer Wert zaehlt als "nicht gesetzt" (neu anmelden), statt die App zu beenden. */
    private fun getString(k: String): String? =
        runCatching { prefs?.getString(k, null) }.getOrNull() ?: synchronized(memory) { memory[k] }

    private fun put(vararg kv: Pair<String, String?>) {
        val p = prefs
        if (p != null) {
            val stored = runCatching { p.edit { kv.forEach { (k, v) -> if (v == null) remove(k) else putString(k, v) } } }
            if (stored.isSuccess) return
            // Keystore im Betrieb ausgefallen: nichts Altes (z. B. ein abgemeldetes Token) zuruecklassen
            val rest = ALL_KEYS.mapNotNull { k -> getString(k)?.let { k to it } }
            prefs = null
            discardFile()
            synchronized(memory) { memory.putAll(rest) }
        }
        synchronized(memory) {
            kv.forEach { (k, v) -> if (v == null) memory.remove(k) else memory[k] = v }
        }
    }

    /** false, wenn das Token nur bis zum App-Ende gemerkt werden kann. */
    val isPersistent: Boolean get() = prefs != null

    private val _session = MutableStateFlow(read())
    val session: StateFlow<Session?> = _session.asStateFlow()

    private val _target = MutableStateFlow(
        runCatching { Target.valueOf(getString(KEY_TARGET) ?: "DEVICE") }.getOrDefault(Target.DEVICE)
    )
    val target: StateFlow<Target> = _target.asStateFlow()

    /** Zuletzt verwendete Server-Adresse (auch nach Abmeldung vorausgefuellt). */
    val lastServerUrl: String get() = getString(KEY_URL) ?: ""
    val lastUsername: String get() = getString(KEY_USER) ?: ""

    private fun read(): Session? {
        val url = getString(KEY_URL) ?: return null
        val user = getString(KEY_USER) ?: return null
        val token = getString(KEY_TOKEN) ?: return null
        return Session(url, user, token)
    }

    fun save(session: Session) {
        put(KEY_URL to session.serverUrl, KEY_USER to session.username, KEY_TOKEN to session.token)
        _session.value = session
    }

    fun clearToken() {
        put(KEY_TOKEN to null)
        _session.value = null
    }

    fun setTarget(t: Target) {
        put(KEY_TARGET to t.name)
        _target.value = t
    }

    private companion object {
        const val FILE = "ora_session"
        const val KEY_URL = "server_url"
        const val KEY_USER = "username"
        const val KEY_TOKEN = "token"
        const val KEY_TARGET = "target"
        val ALL_KEYS = listOf(KEY_URL, KEY_USER, KEY_TOKEN, KEY_TARGET)
    }
}
