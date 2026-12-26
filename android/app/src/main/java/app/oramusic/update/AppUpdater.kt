package app.oramusic.update

import app.oramusic.bestEffort
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.net.toUri
import app.oramusic.BuildConfig
import app.oramusic.OraApp
import app.oramusic.data.ApiException
import app.oramusic.data.AppRelease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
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

    /** Laufende Sitzung des PackageInstallers und ob Android gerade auf die Bestaetigung wartet. */
    @Volatile private var sessionId = NO_SESSION
    private var awaitingConfirmation = false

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
            val result = query()
            _state.value = afterSilentCheck(before, result)
            // Server nicht erreicht: beim naechsten Abgleich gleich wieder pruefen, nicht erst in 30 Minuten
            if (result is State.Failed && result.message != NO_RELEASE) lastCheck = 0L
        }
    }

    /** Sofortige Pruefung (Menue "Nach Updates suchen"). */
    suspend fun checkNow(): State {
        if (!enabled) return State.UpToDate.also { _state.value = it }
        if (busy) return _state.value
        return query()
    }

    private suspend fun query(): State {
        _state.value = State.Checking
        lastCheck = SystemClock.elapsedRealtime()
        val next = try {
            val r = app.api.appLatest()
            if (r.versionCode > BuildConfig.VERSION_CODE) {
                if (ReleaseCheck.isPlausible(r)) State.Available(r) else State.Failed(null, BAD_RELEASE)
            } else {
                withContext(Dispatchers.IO) { updateDir.deleteRecursively() }
                State.UpToDate
            }
        } catch (e: ApiException) {
            when {
                e.status == 404 && e.code == "NO_APP_RELEASE" -> State.Failed(null, NO_RELEASE)
                e.isNetwork -> State.Failed(null, "Server nicht erreichbar.")
                else -> State.Failed(null, e.message ?: "Update-Prüfung fehlgeschlagen.")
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
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${app.packageName}".toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                app.startActivity(intent)
            } catch (_: android.content.ActivityNotFoundException) {
                return "Bitte öffne die Einstellungen und erlaube ORA Music, Apps zu installieren."
            } catch (_: SecurityException) {
                return "Android erlaubt auf diesem Gerät keine Installation durch ORA Music."
            }
            return "Bitte erlaube ORA Music, Apps zu installieren, und tippe dann erneut auf Installieren."
        }
        if (job?.isActive == true) return null
        job = scope.launch {
            _state.value = State.Downloading(release, 0f)
            try {
                val file = download(release)
                awaitingConfirmation = false
                _state.value = State.Installing(release)
                withContext(Dispatchers.IO) {
                    verify(file, release)
                    commit(file)
                }
            } catch (e: Exception) {
                _state.value = State.Failed(release, failureText(e))
            }
        }
        return null
    }

    /** Gehoert eine Rueckmeldung von Android zu einer aelteren, schon ersetzten Installation? */
    fun isOutdated(receivedSession: Int): Boolean = isOutdated(sessionId, receivedSession)

    /** Android fragt jetzt "Diese App aktualisieren?" (InstallReceiver). */
    fun onConfirmationRequested() { awaitingConfirmation = true }

    /**
     * App wieder im Vordergrund. War die Rueckfrage von Android nicht zu sehen (App lag im
     * Hintergrund) oder wurde sie verlassen, kommt nie eine Rueckmeldung – dann das Update wieder
     * anbieten, statt fuer immer "wird installiert" zu zeigen.
     */
    fun onForeground() {
        val waiting = _state.value as? State.Installing ?: return
        scope.launch {
            delay(CONFIRM_GRACE_MS) // eine gerade eintreffende Rueckmeldung hat Vorrang
            if (_state.value !== waiting || job?.isActive == true) return@launch
            val gone = runCatching { app.packageManager.packageInstaller.getSessionInfo(sessionId) }.getOrNull() == null
            if (awaitingConfirmation || gone) _state.value = State.Available(waiting.release)
        }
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
        val base = app.sessions.session.value?.serverUrl ?: throw UpdateException("Nicht angemeldet.")
        val dir = updateDir.apply { mkdirs() }
        dir.listFiles()?.forEach { if (it.name != fileName(release)) it.delete() }
        val target = File(dir, fileName(release))
        // Schon vollstaendig geladen (z. B. Installation abgebrochen): nicht noch einmal laden
        if (ApkFile.matches(target, release.size, release.sha256)) return@withContext target
        val part = File(dir, fileName(release) + ".part")
        try {
            fetch(base, release, part)
            target.delete()
            if (!part.renameTo(target)) throw UpdateException("Update konnte nicht gespeichert werden.")
        } finally {
            part.delete() // abgebrochene Downloads belegen keinen Speicher
        }
        target
    }

    /** Laedt die APK nach [part]; sie muss genau der Ankuendigung (Groesse und SHA-256) entsprechen. */
    private fun fetch(base: String, release: AppRelease, part: File) {
        val request = Request.Builder().url(base.trimEnd('/') + "/api/app/apk").get().build()
        app.mediaHttp.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) throw UpdateException("Download fehlgeschlagen (HTTP ${resp.code}).")
            val body = resp.body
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
                        if (done > release.size) break // passt nicht zur angekuendigten Datei
                        val p = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
                        if (p - lastEmit >= 0.01f || p >= 1f) {
                            lastEmit = p
                            _state.value = State.Downloading(release, p)
                        }
                    }
                    out.fd.sync()
                }
            }
            val hash = ApkFile.hex(digest.digest())
            if (done != release.size || !hash.equals(release.sha256, ignoreCase = true)) {
                throw UpdateException("Die heruntergeladene Datei ist beschädigt. Bitte erneut versuchen.")
            }
        }
    }

    /** Die APK selbst muss ORA Music in der angekuendigten Version sein, bevor Android sie bekommt. */
    private fun verify(file: File, release: AppRelease) {
        val pm = app.packageManager
        val apk = pm.archiveInfo(file.path)
        val problem = ReleaseCheck.apkProblem(
            packageName = apk?.packageName,
            versionCode = apk?.let(PackageInfoCompat::getLongVersionCode) ?: 0,
            certificates = apk?.certificates(history = true).orEmpty(),
            ownPackage = app.packageName,
            announcedVersion = release.versionCode,
            ownCertificates = runCatching { pm.ownInfo(app.packageName).certificates(history = false) }.getOrDefault(emptySet()),
        ) ?: return
        file.delete() // beim naechsten Versuch neu laden
        throw UpdateException(problem)
    }

    private fun PackageManager.archiveInfo(path: String): PackageInfo? = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
            getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES)
        else -> getPackageArchiveInfo(path, 0)
    }

    private fun PackageManager.ownInfo(name: String): PackageInfo = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
            getPackageInfo(name, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P -> getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
        else -> getPackageInfo(name, 0)
    }

    /** SHA-256 der Signaturzertifikate; leer, wenn Android sie nicht nennt (vor Android 9). */
    private fun PackageInfo.certificates(history: Boolean): Set<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return emptySet()
        val info = signingInfo ?: return emptySet()
        val signers = if (history && !info.hasMultipleSigners()) info.signingCertificateHistory else info.apkContentsSigners
        return signers.orEmpty().mapTo(HashSet()) {
            ApkFile.hex(MessageDigest.getInstance("SHA-256").digest(it.toByteArray()))
        }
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
        val id = installer.createSession(params)
        sessionId = id
        // Liegengebliebene eigene Sitzungen belegen Speicher und zaehlen gegen das Limit von Android.
        // Erst jetzt aufraeumen: ihre "abgebrochen"-Meldung gehoert nicht zu dieser Installation.
        installer.mySessions.filter { it.sessionId != id }.forEach { bestEffort { installer.abandonSession(it.sessionId) } }
        try {
            writeAndCommit(installer, id, file)
        } catch (e: Exception) {
            bestEffort { installer.abandonSession(id) }
            throw if (e is IOException) UpdateException("Installation konnte nicht vorbereitet werden. Bitte Speicherplatz prüfen.") else e
        }
    }

    private fun writeAndCommit(installer: PackageInstaller, id: Int, file: File) {
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out, 64 * 1024) }
                session.fsync(out)
            }
            val intent = Intent(app, InstallReceiver::class.java).setPackage(app.packageName)
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
            val pending = PendingIntent.getBroadcast(app, id, intent, flags)
            session.commit(pending.intentSender)
        }
    }

    private fun fileName(r: AppRelease) = "ora-music-${r.versionCode}.apk"

    companion object {
        const val NO_RELEASE = "Auf dem Server liegt keine App-Version."
        private const val BAD_RELEASE = "Die Angaben zum Update auf dem Server sind ungültig."
        private const val CHECK_INTERVAL_MS = 30 * 60 * 1000L
        private const val CONFIRM_GRACE_MS = 2_000L
        const val NO_SESSION = -1

        /** Nach einem Neustart der App ist die eigene Sitzung unbekannt – dann jede Meldung annehmen. */
        internal fun isOutdated(current: Int, received: Int): Boolean =
            current != NO_SESSION && received != NO_SESSION && received != current

        /**
         * Ein Fehler bei der stillen Pruefung erzeugt keinen Hinweis und nimmt auch keinen weg:
         * ein schon gefundenes Update (oder dessen Fehlermeldung) bleibt stehen.
         */
        internal fun afterSilentCheck(before: State, result: State): State = when {
            result !is State.Failed -> result
            before is State.Available || (before is State.Failed && before.release != null) -> before
            else -> State.Idle
        }

        /** Verstaendlicher Text statt der rohen (englischen) Systemmeldung. */
        internal fun failureText(e: Exception): String = when {
            e is UpdateException -> e.message.orEmpty()
            e is IOException && generateSequence<Throwable>(e) { it.cause }.take(5)
                .any { it.message?.contains("ENOSPC") == true || it.message?.contains("No space left") == true } ->
                "Zu wenig Speicherplatz auf dem Handy."
            e is IOException -> "Download abgebrochen. Verbindung zum Server prüfen."
            else -> "Update fehlgeschlagen."
        }
    }
}

/** Fehler mit fertigem Hinweistext fuer die Oberflaeche. */
internal class UpdateException(message: String) : IOException(message)

/** Angaben des Servers und Inhalt der APK pruefen, bevor etwas geladen oder installiert wird. */
internal object ReleaseCheck {
    /** Weit ueber der echten Groesse; schuetzt nur vor einem vollgeschriebenen Handy. */
    const val MAX_SIZE = 512L * 1024 * 1024
    private val SHA256 = Regex("[0-9a-fA-F]{64}")

    fun isPlausible(r: AppRelease): Boolean = r.size in 1..MAX_SIZE && SHA256.matches(r.sha256)

    /**
     * Hinweistext, wenn die APK nicht zu dieser App gehoert, sonst null. Die Signatur prueft Android bei
     * der Installation selbst verbindlich; hier geht es um eine fruehe, verstaendliche Meldung.
     */
    fun apkProblem(
        packageName: String?,
        versionCode: Long,
        certificates: Set<String>,
        ownPackage: String,
        announcedVersion: Int,
        ownCertificates: Set<String>,
    ): String? = when {
        packageName == null -> "Die Installationsdatei ist nicht lesbar. Bitte erneut versuchen."
        packageName != ownPackage -> "Auf dem Server liegt eine andere App als ORA Music."
        versionCode != announcedVersion.toLong() -> "Die Installationsdatei hat eine andere Version als angekündigt."
        certificates.isNotEmpty() && ownCertificates.isNotEmpty() && certificates.none(ownCertificates::contains) ->
            "Die neue Version ist anders signiert als die installierte App."
        else -> null
    }
}

/** Pruefung der geladenen APK gegen Groesse und SHA-256 vom Server. */
internal object ApkFile {
    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    fun matches(file: File, size: Long, sha256: String): Boolean {
        if (!file.isFile || file.length() != size) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return hex(digest.digest()).equals(sha256, ignoreCase = true)
    }
}
