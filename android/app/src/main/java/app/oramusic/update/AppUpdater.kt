package app.oramusic.update

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import app.oramusic.BuildConfig
import app.oramusic.OraApp
import app.oramusic.data.ApiException
import app.oramusic.data.AppRelease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * App-Updates ueber den eigenen Server: fragt GET /api/app/latest ab, laedt die APK
 * (GET /api/app/apk, mit Token), prueft Groesse und SHA-256 und installiert sie ueber
 * den PackageInstaller. Android fragt vor der Installation selbst nach (ein Tipp).
 *
 * Nur in der signierten Release-App aktiv – Debug-Builds haben eine andere Paket-ID.
 */
class AppUpdater(private val app: OraApp) {

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: AppRelease) : State
        data class Downloading(val release: AppRelease, val progress: Float) : State
        data class Installing(val release: AppRelease) : State
        data class Failed(val release: AppRelease?, val message: String) : State
    }

    val enabled: Boolean = !BuildConfig.DEBUG

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** Versionscode, den die Person mit "Spaeter" ausgeblendet hat (bis zum naechsten App-Start). */
    private val _dismissed = MutableStateFlow(0)
    val dismissed: StateFlow<Int> = _dismissed.asStateFlow()

    private var lastCheck = 0L
    private var job: Job? = null

    private val updateDir get() = File(app.cacheDir, "update")

    private val busy get() = _state.value.let { it is State.Downloading || it is State.Installing || it is State.Checking }

    /** Leise Pruefung im Hintergrund (nach Anmeldung/Abgleich), hoechstens alle 30 Minuten. */
    fun check() {
        if (!enabled || busy) return
        val now = SystemClock.elapsedRealtime()
        if (lastCheck != 0L && now - lastCheck < CHECK_INTERVAL_MS) return
        lastCheck = now
        scope.launch {
            val before = _state.value
            val result = checkNow()
            // Ein Fehler bei der stillen Pruefung soll keinen Hinweis erzeugen.
            if (result is State.Failed) _state.value = if (before is State.Available) before else State.Idle
        }
    }

    /** Sofortige Pruefung (Menue "Nach Updates suchen"). */
    suspend fun checkNow(): State {
        if (!enabled) return State.UpToDate.also { _state.value = it }
        if (busy) return _state.value
        _state.value = State.Checking
        lastCheck = SystemClock.elapsedRealtime()
        val next = try {
            val r = app.api.appLatest()
            if (r.versionCode > BuildConfig.VERSION_CODE) {
                State.Available(r)
            } else {
                withContext(Dispatchers.IO) { updateDir.deleteRecursively() }
                State.UpToDate
            }
        } catch (e: ApiException) {
            when {
                e.status == 404 && e.code == "NO_APP_RELEASE" -> State.Failed(null, NO_RELEASE)
                e.isNetwork -> State.Failed(null, "Server nicht erreichbar.")
                else -> State.Failed(null, e.message ?: "Update-Pruefung fehlgeschlagen.")
            }
        }
        _state.value = next
        return next
    }

    fun dismiss() {
        when (val s = _state.value) {
            is State.Available -> _dismissed.value = s.release.versionCode
            is State.Failed -> s.release?.let { _dismissed.value = it.versionCode }
            else -> Unit
        }
    }

    /**
     * Laedt die angebotene Version und startet die Installation. Fehlt die Erlaubnis
     * "Unbekannte Apps installieren", oeffnet sich zuerst diese Einstellung.
     * @return Hinweistext fuer die Oberflaeche oder null.
     */
    fun install(): String? {
        val release = when (val s = _state.value) {
            is State.Available -> s.release
            is State.Failed -> s.release ?: return null
            else -> return null
        }
        if (!app.packageManager.canRequestPackageInstalls()) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { app.startActivity(intent) }
            return "Bitte erlaube ORA Music, Apps zu installieren, und tippe dann erneut auf Installieren."
        }
        if (job?.isActive == true) return null
        job = scope.launch {
            _state.value = State.Downloading(release, 0f)
            try {
                val file = download(release)
                _state.value = State.Installing(release)
                withContext(Dispatchers.IO) { commit(file) }
            } catch (e: Exception) {
                _state.value = State.Failed(release, e.message ?: "Update fehlgeschlagen.")
            }
        }
        return null
    }

    /** Rueckmeldung des PackageInstallers (InstallReceiver). */
    fun onInstallResult(success: Boolean, message: String?) {
        val s = _state.value
        val release = when (s) {
            is State.Installing -> s.release
            is State.Downloading -> s.release
            is State.Available -> s.release
            is State.Failed -> s.release
            else -> null
        }
        if (success) {
            // Bei Erfolg wird die App ohnehin ersetzt und neu gestartet.
            _state.value = State.UpToDate
            return
        }
        _state.value = if (release != null && message.isNullOrBlank()) {
            State.Available(release) // abgebrochen: Hinweis bleibt, erneut versuchen moeglich
        } else {
            State.Failed(release, message?.takeIf { it.isNotBlank() } ?: "Installation abgebrochen.")
        }
    }

    private suspend fun download(release: AppRelease): File = withContext(Dispatchers.IO) {
        val base = app.sessions.session.value?.serverUrl ?: throw IOException("Nicht angemeldet.")
        val dir = updateDir.apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name != fileName(release)) it.delete() }
        val target = File(dir, fileName(release))
        val part = File(dir, fileName(release) + ".part")
        val request = Request.Builder().url(base.trimEnd('/') + "/api/app/apk").get().build()
        app.mediaHttp.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Download fehlgeschlagen (HTTP ${resp.code}).")
            val body = resp.body ?: throw IOException("Leere Antwort vom Server.")
            val total = body.contentLength().takeIf { it > 0 } ?: release.size
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var lastEmit = 0f
            body.byteStream().use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        val p = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                        if (p - lastEmit >= 0.01f || p >= 1f) {
                            lastEmit = p
                            _state.value = State.Downloading(release, p)
                        }
                    }
                    out.fd.sync()
                }
            }
            val hash = digest.digest().joinToString("") { "%02x".format(it) }
            if (done != release.size || !hash.equals(release.sha256, ignoreCase = true)) {
                part.delete()
                throw IOException("Die heruntergeladene Datei ist beschaedigt. Bitte erneut versuchen.")
            }
        }
        target.delete()
        if (!part.renameTo(target)) throw IOException("Update konnte nicht gespeichert werden.")
        target
    }

    private fun commit(file: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out, 64 * 1024) }
                session.fsync(out)
            }
            val intent = Intent(app, InstallReceiver::class.java).setPackage(app.packageName)
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
            val pending = PendingIntent.getBroadcast(app, sessionId, intent, flags)
            session.commit(pending.intentSender)
        }
    }

    private fun fileName(r: AppRelease) = "ora-music-${r.versionCode}.apk"

    companion object {
        const val NO_RELEASE = "Auf dem Server liegt keine App-Version."
        private const val CHECK_INTERVAL_MS = 30 * 60 * 1000L
    }
}
