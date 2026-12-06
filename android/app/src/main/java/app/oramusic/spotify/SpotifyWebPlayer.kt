package app.oramusic.spotify

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.oramusic.OraApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Zustand des eingebauten Spotify-Players (dieses Handy als Spotify-Connect-Geraet). */
data class SpotifyEngineState(
    val status: Status = Status.OFF,
    val deviceId: String? = null,
    val deviceName: String = "",
    val error: String? = null,
    val active: Boolean = false,
    val paused: Boolean = true,
    val title: String? = null,
    val artists: String? = null,
    val album: String? = null,
    val imageUrl: String? = null,
    val uri: String? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    /** elapsedRealtime der letzten Positionsmeldung (fuer die Fortschrittsanzeige). */
    val updatedAt: Long = 0,
) {
    enum class Status { OFF, LOADING, READY, ERROR }

    val isPlaying: Boolean get() = active && !paused

    /** Aktuelle Position, zwischen zwei Meldungen hochgerechnet. */
    fun positionAt(now: Long = SystemClock.elapsedRealtime()): Long {
        if (!isPlaying || updatedAt == 0L) return positionMs
        val p = positionMs + (now - updatedAt)
        return if (durationMs > 0) p.coerceAtMost(durationMs) else p
    }
}

/**
 * Spielt Spotify direkt in der App ab – ohne Spotify-App und ohne fremdes Connect-Geraet.
 *
 * Technik: eine unsichtbare WebView laedt die mitgelieferte Seite assets/spotify-player.html
 * (ueber WebViewAssetLoader, Ursprung https://appassets.androidplatform.net) und darin das
 * offizielle Spotify Web Playback SDK. Das Handy erscheint damit als eigenes Spotify-Connect-
 * Geraet; gestartet wird die Wiedergabe ueber die Web API des Servers (/api/spotify/play mit
 * unserer device_id). Das Zugriffstoken holt sich die Seite ueber die Bruecke beim Server –
 * das Refresh-Token verlaesst den Server nie.
 *
 * Voraussetzungen: Spotify Premium und eine WebView mit Widevine (bei aktuellen Geraeten ueblich).
 */
class SpotifyWebPlayer(private val app: OraApp) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(SpotifyEngineState())
    val state: StateFlow<SpotifyEngineState> = _state.asStateFlow()

    private var webView: WebView? = null
    private var reply: JavaScriptReplyProxy? = null
    private var serviceStarted = false

    val deviceName: String = "ora-music (${Build.MODEL ?: "Android"})".take(60)

    /** Startet den Player (idempotent). Muss auf dem Main-Thread laufen. */
    @SuppressLint("SetJavaScriptEnabled")
    fun start() {
        if (webView != null) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            _state.value = SpotifyEngineState(
                status = SpotifyEngineState.Status.ERROR,
                error = "Die Android-WebView ist zu alt. Bitte „Android System WebView“ im Play Store aktualisieren.",
            )
            return
        }
        val view = try {
            WebView(app)
        } catch (e: Exception) {
            Log.w(TAG, "WebView nicht verfuegbar", e)
            _state.value = SpotifyEngineState(
                status = SpotifyEngineState.Status.ERROR,
                error = "Auf diesem Gerät ist keine WebView verfügbar.",
            )
            return
        }
        _state.value = SpotifyEngineState(status = SpotifyEngineState.Status.LOADING, deviceName = deviceName)

        val assets = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(app))
            .build()

        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        view.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(v: WebView, request: WebResourceRequest): WebResourceResponse? =
                assets.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean =
                request.url.host != ASSET_HOST

            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "WebView-Renderer beendet (crash=${detail.didCrash()})")
                release(destroyOnly = true)
                _state.value = SpotifyEngineState(
                    status = SpotifyEngineState.Status.ERROR,
                    error = "Der Spotify-Player wurde vom System beendet. Tippe auf „Neu starten“.",
                )
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                // Nur der DRM-Schutz (Widevine) wird fuer unsere eigene Seite freigegeben.
                val fromUs = request.origin?.host == ASSET_HOST
                val wanted = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
                if (fromUs && wanted.isNotEmpty()) request.grant(wanted.toTypedArray()) else request.deny()
            }

            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                Log.d(TAG, "JS: ${message.message()}")
                return true
            }
        }

        WebViewCompat.addWebMessageListener(view, BRIDGE, setOf("https://$ASSET_HOST")) { _, message, origin, isMainFrame, proxy ->
            if (!isMainFrame || origin.host != ASSET_HOST) return@addWebMessageListener
            reply = proxy
            onMessage(message)
        }
        webView = view
        view.loadUrl("https://$ASSET_HOST/assets/spotify-player.html#name=" + Uri.encode(deviceName))
    }

    /** Neu starten, z. B. nach einem Fehler. */
    fun restart() {
        release()
        scope.launch {
            delay(400)
            start()
        }
    }

    fun toggle() = command("toggle")
    fun pause() { if (_state.value.isPlaying) command("pause") }
    fun resume() = command("resume")
    fun next() = command("next")
    fun previous() = command("previous")
    fun seek(ms: Long) = command("seek", JsonPrimitive(ms))
    fun setVolume(v: Float) = command("volume", JsonPrimitive(v.coerceIn(0f, 1f)))

    /** Nach einem Fingertipp aufrufen: schaltet bei manchen Browsern die Audioausgabe frei. */
    fun activate() = command("activate")

    /** Beendet den Player (z. B. beim Abmelden oder Trennen von Spotify). */
    fun release(destroyOnly: Boolean = false) {
        val view = webView ?: run {
            if (!destroyOnly) _state.value = SpotifyEngineState()
            return
        }
        if (!destroyOnly) command("disconnect")
        webView = null
        reply = null
        scope.coroutineContext.cancelChildren()
        try {
            WebViewCompat.removeWebMessageListener(view, BRIDGE)
        } catch (_: Exception) {
        }
        scope.launch {
            delay(300)
            try {
                view.stopLoading()
                view.destroy()
            } catch (_: Exception) {
            }
        }
        stopService()
        if (!destroyOnly) _state.value = SpotifyEngineState()
    }

    // ------------------------------------------------------------------ intern

    private fun command(name: String, arg: JsonPrimitive? = null) {
        send(buildJsonObject {
            put("type", "cmd")
            put("name", name)
            if (arg != null) put("arg", arg)
        })
    }

    private fun send(obj: JsonObject) {
        val proxy = reply ?: return
        val text = obj.toString()
        scope.launch {
            try {
                proxy.postMessage(text)
            } catch (e: Exception) {
                Log.w(TAG, "Nachricht an den Player fehlgeschlagen", e)
            }
        }
    }

    private fun onMessage(message: WebMessageCompat) {
        val data = message.data ?: return
        val obj = try {
            json.parseToJsonElement(data).jsonObject
        } catch (_: Exception) {
            return
        }
        when (obj.str("type")) {
            "token" -> fetchToken()
            "ready" -> _state.update {
                it.copy(status = SpotifyEngineState.Status.READY, deviceId = obj.str("device_id"), error = null)
            }
            "not_ready" -> _state.update { it.copy(status = SpotifyEngineState.Status.LOADING, deviceId = null) }
            "state" -> onState(obj)
            "error" -> onError(obj.str("kind") ?: "", obj.str("message") ?: "")
        }
    }

    private fun fetchToken() {
        scope.launch {
            val token = try {
                app.api.spotifyToken().accessToken
            } catch (e: Exception) {
                Log.w(TAG, "Spotify-Token nicht erhalten", e)
                _state.update { it.copy(error = "Spotify-Zugang vom Server nicht erhalten: ${e.message}") }
                ""
            }
            send(buildJsonObject {
                put("type", "token")
                put("token", token)
            })
        }
    }

    private fun onState(obj: JsonObject) {
        val active = obj.bool("active") ?: false
        _state.update {
            if (!active) {
                it.copy(active = false, paused = true, updatedAt = SystemClock.elapsedRealtime())
            } else {
                it.copy(
                    active = true,
                    paused = obj.bool("paused") ?: true,
                    title = obj.str("name"),
                    artists = obj.str("artists"),
                    album = obj.str("album"),
                    imageUrl = obj.str("image"),
                    uri = obj.str("uri"),
                    positionMs = obj.long("position") ?: 0,
                    durationMs = obj.long("duration") ?: 0,
                    updatedAt = SystemClock.elapsedRealtime(),
                    error = null,
                )
            }
        }
        if (_state.value.isPlaying) startService()
    }

    private fun onError(kind: String, message: String) {
        Log.w(TAG, "Spotify-Player: $kind $message")
        val text = when (kind) {
            "account_error" -> "Für die Wiedergabe in der App ist Spotify Premium nötig."
            "authentication_error" -> "Spotify-Anmeldung abgelaufen – bitte Spotify neu verbinden."
            "initialization_error" ->
                "Der Spotify-Player läuft auf diesem Gerät nicht (WebView ohne Widevine/DRM). " +
                    "„Android System WebView“ aktualisieren oder die Spotify-App nutzen."
            "load" -> "Spotify-Player konnte nicht geladen werden – Internetverbindung prüfen."
            "playback_error" -> "Wiedergabefehler: $message"
            "autoplay_failed" -> "Bitte einmal auf Play tippen, damit die Wiedergabe startet."
            "command", "script" -> return // nur Log
            else -> message.ifBlank { "Unbekannter Fehler im Spotify-Player" }
        }
        val fatal = kind in setOf("account_error", "authentication_error", "initialization_error", "load", "connect")
        _state.update {
            it.copy(
                error = text,
                status = if (fatal) SpotifyEngineState.Status.ERROR else it.status,
            )
        }
    }

    private fun startService() {
        if (serviceStarted) return
        try {
            ContextCompat.startForegroundService(app, android.content.Intent(app, SpotifyPlaybackService::class.java))
            serviceStarted = true
        } catch (e: Exception) {
            // z. B. ForegroundServiceStartNotAllowedException, wenn die App gerade im Hintergrund ist
            Log.w(TAG, "Benachrichtigung fuer Spotify nicht gestartet", e)
        }
    }

    internal fun onServiceStopped() {
        serviceStarted = false
    }

    private fun stopService() {
        if (!serviceStarted) return
        serviceStarted = false
        app.stopService(android.content.Intent(app, SpotifyPlaybackService::class.java))
    }

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.let { it.longOrNull ?: it.contentOrNull?.toDoubleOrNull()?.toLong() }

    companion object {
        private const val TAG = "OraSpotify"
        private const val BRIDGE = "OraSpotify"
        const val ASSET_HOST = "appassets.androidplatform.net"
    }
}
