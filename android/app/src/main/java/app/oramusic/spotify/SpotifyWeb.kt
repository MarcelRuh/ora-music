package app.oramusic.spotify

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.os.Build
import android.util.Log
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.oramusic.OraApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * Der normale Spotify-Webplayer (https://open.spotify.com) direkt in der App –
 * ohne Spotify-App, ohne Web API, ohne Client-ID. Anmeldung, Suche, Playlists usw.
 * passieren auf der Spotify-Seite selbst.
 *
 * Eine einzige WebView fuer die ganze App-Laufzeit: Tabwechsel oder das Verlassen der App
 * unterbrechen die Wiedergabe nicht. Ein kleines Skript meldet nur "spielt / pausiert" und
 * den Titel (aus navigator.mediaSession), damit eigene Musik und Spotify sich gegenseitig
 * anhalten und die Benachrichtigung stimmt.
 */
class SpotifyWeb(private val app: OraApp) {

    data class State(
        val playing: Boolean = false,
        val title: String? = null,
        val artist: String? = null,
        val loading: Boolean = false,
        val canGoBack: Boolean = false,
        val error: String? = null,
        /** Wird bei jeder neu erzeugten WebView hochgezaehlt (Compose bindet dann neu). */
        val generation: Int = 0,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val context = MutableContextWrapper(app)
    private var webView: WebView? = null
    private var reply: JavaScriptReplyProxy? = null

    /** Liefert die (einzige) WebView; legt sie beim ersten Aufruf an. Nur auf dem Main-Thread. */
    fun obtain(activity: Context): WebView? {
        context.baseContext = activity
        webView?.let { return it }
        return create()
    }

    /** Beim Zerstoeren der Activity: keine Referenz auf sie behalten. */
    fun releaseActivity(activity: Context) {
        if (context.baseContext === activity) context.baseContext = app
        CookieManager.getInstance().flush()
    }

    fun reload() = webView?.reload() ?: Unit
    fun home() {
        val v = webView
        if (v != null) v.loadUrl(HOME)
        // Noch keine WebView (z. B. fehlte sie beim ersten Versuch): neu anlegen lassen.
        else _state.value = _state.value.copy(generation = _state.value.generation + 1, error = null)
    }
    fun goBack() { webView?.takeIf { it.canGoBack() }?.goBack() }

    fun toggle() = command("toggle")
    fun next() = command("next")
    fun previous() = command("previous")
    fun pause() { if (_state.value.playing) command("pause") }

    private fun command(name: String) {
        val r = reply ?: return
        try {
            r.postMessage(name)
        } catch (e: Exception) {
            Log.w(TAG, "Befehl $name nicht zugestellt", e)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun create(): WebView? {
        val view = try {
            WebView(context)
        } catch (e: Exception) {
            Log.w(TAG, "WebView nicht verfuegbar", e)
            _state.value = _state.value.copy(error = "Auf diesem Gerät ist keine WebView verfügbar.")
            return null
        }
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            // Spotify zeigt Handy-Browsern nur "App oeffnen" – als Desktop-Browser gibt es den vollen Player.
            userAgentString = desktopUserAgent(WebSettings.getDefaultUserAgent(app))
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(view, true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }

        view.webViewClient = object : WebViewClientCompat() {
            override fun shouldOverrideUrlLoading(v: WebView, request: WebResourceRequest): Boolean {
                // Alles Web bleibt in der App. spotify:/intent:-Links (wuerden die Spotify-App starten) werden ignoriert.
                val scheme = request.url.scheme?.lowercase()
                return scheme != "https" && scheme != "http"
            }

            override fun onPageStarted(v: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                _state.value = _state.value.copy(loading = true, error = null)
            }

            override fun onPageFinished(v: WebView, url: String?) {
                _state.value = _state.value.copy(loading = false, canGoBack = v.canGoBack())
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    v.evaluateJavascript(BRIDGE_JS, null)
                }
            }

            override fun doUpdateVisitedHistory(v: WebView, url: String?, isReload: Boolean) {
                _state.value = _state.value.copy(canGoBack = v.canGoBack())
            }

            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                Log.w(TAG, "WebView-Renderer beendet (crash=${detail.didCrash()})")
                if (webView === v) {
                    webView = null
                    reply = null
                }
                (v.parent as? android.view.ViewGroup)?.removeView(v)
                v.destroy()
                _state.value = State(
                    generation = _state.value.generation + 1,
                    error = "Der Spotify-Player wurde vom System beendet und wird neu geladen.",
                )
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                // Nur der Kopierschutz (Widevine) – und nur fuer Spotify selbst.
                val host = request.origin?.host.orEmpty()
                val fromSpotify = host == "spotify.com" || host.endsWith(".spotify.com")
                val wanted = request.resources.filter { it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID }
                if (fromSpotify && wanted.isNotEmpty()) request.grant(wanted.toTypedArray()) else request.deny()
            }
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(view, BRIDGE, setOf(ORIGIN)) { _, message, origin, isMainFrame, proxy ->
                if (!isMainFrame || origin.host != "open.spotify.com") return@addWebMessageListener
                reply = proxy
                onMessage(message.data ?: return@addWebMessageListener)
            }
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                WebViewCompat.addDocumentStartJavaScript(view, BRIDGE_JS, setOf(ORIGIN))
            }
        }

        webView = view
        _state.value = _state.value.copy(loading = true, error = null)
        view.loadUrl(HOME)
        return view
    }

    private fun onMessage(raw: String) {
        val o = try { JSONObject(raw) } catch (_: Exception) { return }
        if (o.optString("type") != "state") return
        val playing = o.optBoolean("playing")
        val before = _state.value
        _state.value = before.copy(
            playing = playing,
            title = o.optString("title").takeIf { it.isNotBlank() } ?: before.title,
            artist = o.optString("artist").takeIf { it.isNotBlank() } ?: before.artist,
        )
        if (playing && !before.playing) {
            // Haelt die App im Hintergrund am Leben und zeigt die Benachrichtigung.
            try {
                ContextCompat.startForegroundService(app, Intent(app, SpotifyService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "Spotify-Dienst nicht startbar", e)
            }
        }
    }

    companion object {
        private const val TAG = "OraSpotify"
        const val HOME = "https://open.spotify.com/intl-de/"
        private const val ORIGIN = "https://open.spotify.com"
        private const val BRIDGE = "OraBridge"

        /** Chrome-Version des Geraets behalten, aber als Linux-Desktop auftreten. */
        fun desktopUserAgent(default: String): String {
            val chrome = Regex("Chrome/([\\d.]+)").find(default)?.groupValues?.get(1) ?: "131.0.0.0"
            return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome Safari/537.36"
        }

        /**
         * Laeuft nur auf open.spotify.com. Beobachtet die Medien-Elemente der Seite (spielt/pausiert,
         * Titel aus navigator.mediaSession) und fuehrt Pause/Weiter/Zurueck ueber die Knoepfe der Seite aus.
         */
        private val BRIDGE_JS = """
            (function () {
              if (window.__oraBridge || typeof OraBridge === 'undefined') return;
              window.__oraBridge = true;
              var media = new Set(), last = '';
              function playing() { var p = false; media.forEach(function (m) { if (!m.paused && !m.ended) p = true; }); return p; }
              function meta() {
                try { var m = navigator.mediaSession && navigator.mediaSession.metadata; if (m) return [m.title || '', m.artist || '']; } catch (e) {}
                return ['', ''];
              }
              function report() {
                var md = meta();
                var s = JSON.stringify({ type: 'state', playing: playing(), title: md[0], artist: md[1] });
                if (s !== last) { last = s; try { OraBridge.postMessage(s); } catch (e) {} }
              }
              function track(m) {
                if (media.has(m)) return;
                media.add(m);
                ['play', 'playing', 'pause', 'ended', 'emptied'].forEach(function (ev) { m.addEventListener(ev, report); });
              }
              var origPlay = HTMLMediaElement.prototype.play;
              HTMLMediaElement.prototype.play = function () {
                track(this);
                var r = origPlay.apply(this, arguments);
                setTimeout(report, 0);
                return r;
              };
              document.addEventListener('play', function (e) { if (e.target instanceof HTMLMediaElement) { track(e.target); report(); } }, true);
              setInterval(report, 2000);
              function btn(id) { return document.querySelector('[data-testid="' + id + '"]'); }
              OraBridge.onmessage = function (ev) {
                var c = ev.data, b;
                if (c === 'pause' || c === 'toggle') {
                  if (c === 'pause' && !playing()) return;
                  b = btn('control-button-playpause');
                  if (b) { b.click(); }
                  else if (playing()) { media.forEach(function (m) { m.pause(); }); }
                  else { media.forEach(function (m) { m.play(); }); }
                  if (c === 'pause') setTimeout(function () { if (playing()) media.forEach(function (m) { m.pause(); }); }, 1000);
                } else if (c === 'next') { b = btn('control-button-skip-forward'); if (b) b.click(); }
                else if (c === 'previous') { b = btn('control-button-skip-back'); if (b) b.click(); }
                setTimeout(report, 300);
              };
            })();
        """.trimIndent()
    }
}
