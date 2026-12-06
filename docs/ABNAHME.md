# ora-music – Abnahme (Stand 05.12.2026)

Testumgebung: Projektserver Debian 13 ohne Soundkarte, ohne öffentliche Domain, ohne Handy und ohne Spotify-Konto.

Containertest:
- Echtes Image `ora-music-server:1.0.0` als Compose-Projekt `ora-music-e2e`, Port 18780.
- `ORA_TRUSTED_PROXIES=10.99.0.1`, `ORA_PUBLIC_URL=https://music.example.org`.
- Testdateien mit ffmpeg erzeugt.

Serverdetails von Marcel-ChatGPT1: [`server/tests/ABNAHME.md`](../server/tests/ABNAHME.md).

Legende: ✅ beobachtet · ⏳ offen (Hardware/Konto/Proxy fehlt), mit Schritten für Marcel

## Ablauf 1: Neue Datei, Mobilfunk hinter dem Proxy, Vorspulen zur Mitte, Stream ohne Anmeldung

- ✅ Eine neue Datei `03.mp3` lag nach ca. 12 s in der Bibliothek und wurde per `/api/search` gefunden.
- ✅ Tags gelesen: „Erster Ton | Testband | Testalbum“. Datei ohne Tags: „Ohne Tags | Testband | Testband - Album“ (aus Ordner/Dateiname).
- ✅ `Range: bytes=360323-` liefert **206**, 360 324 Bytes von 720 647, mit `Content-Range`.
- ✅ Stream ohne Token bzw. mit falschem Token: **401**.
- ✅ Über einen vorgeschalteten Nginx (Port 8781, Test von GPT): HEAD 200, Range 206, ohne Anmeldung 401.
- ✅ Header-Fälschung: `X-Forwarded-For` von einer nicht freigegebenen Quelle wird ignoriert. Versuche 1–5 ergaben 401, Versuch 6 ergab 429, obwohl jedes Mal eine andere IP vorgetäuscht wurde.
- ⏳ **Mobilfunk + NPM + Handy.**
  1. NPM nach [ANLEITUNG §5](ANLEITUNG.md#5-nginx-proxy-manager-domain--tls) einrichten und in `.env` `ORA_PUBLIC_URL` und `ORA_TRUSTED_PROXIES` setzen.
  2. Am Handy das WLAN ausschalten und sich mit `https://<domain>` anmelden.
  3. Eine neue Datei in den Musikordner kopieren, in der App aktualisieren und den Titel suchen.
  4. Auf „Dieses Gerät“ abspielen und den Seek-Balken zur Mitte ziehen: Der Ton springt sofort.
  5. Kontrolle: Am Laptop `https://<domain>/api/tracks/<id>/stream` ohne Anmeldung öffnen. Das muss 401 ergeben.

## Ablauf 2: Server-Lautsprecher, App schließen und neu öffnen

- ✅ Ohne Soundkarte meldet `/api/info` „nicht verfügbar – Keine Soundkarte im Container (/dev/snd nicht freigegeben)“. Die App deaktiviert dann das Ziel und zeigt diesen Grund.
- ✅ Test von GPT im Image: Ein echter mpv mit Null-Ausgabe spielt die Queue ohne Client weiter, pausiert, springt und wechselt selbstständig zum nächsten Titel. `GET /api/player` liefert den aktuellen Titel und die Position.
- ⏳ **Hörprobe.**
  1. Die Soundkarte nach [ANLEITUNG §3](ANLEITUNG.md#3-server-lautsprecher-optional-audio-hardware) freigeben.
  2. In der App das Ziel „Server-Lautsprecher“ wählen und ein Album starten.
  3. Die App per Taskwechsler schließen. Es muss weiter Ton kommen.
  4. Die App öffnen: Der Mini-Player zeigt „Spielt auf: Server-Lautsprecher“ mit demselben Titel. Pause tippen: Der Ton stoppt.

## Ablauf 3: Android Auto (DHU): Album, Titel, Skip; Handy zeigt denselben Titel

- ✅ Implementiert:
  - `MediaLibraryService` mit Wurzel *Alben*/*Alle Titel*.
  - Ein Titel aus einem Album startet die ganze Album-Queue, deshalb funktioniert Skip.
  - Handy und Auto teilen dieselbe Media-Session, deshalb zeigt das Handy denselben Titel.
  - Ohne Anmeldung kommt der Hinweis „Bitte zuerst ora-music auf dem Handy anmelden“.
  - Nur Android Auto, Systemoberfläche und die eigene App dürfen sich verbinden.
- ✅ Unit-Tests für Queue-Logik, ID-Prüfung, URL-Prüfung und ApiClient: 14/14 bestanden.
- ⏳ **DHU-Test** (kein Handy am Server):
  1. Am Handy in der Android-Auto-App die Entwickleroptionen aktivieren, „Unbekannte Quellen“ einschalten und dann „Head Unit Server starten“.
  2. Am PC mit Android SDK:
     ```sh
     adb forward tcp:5277 tcp:5277
     $ANDROID_HOME/extras/google/auto/desktop-head-unit
     ```
     Die DHU wird über den SDK-Manager installiert: *Android Auto Desktop Head Unit Emulator*.
  3. In der DHU ora-music öffnen, *Alben* → Album → Titel starten und dann ⏭ drücken.
  4. Prüfen: Am Handy zeigen Benachrichtigung und App denselben (nächsten) Titel.

## Ablauf 4: Spotify zeigt das hörbare Gerät bzw. den nächsten Schritt

- ✅ Ohne Client-ID meldet `/api/spotify/status` `configured:false`, einen `next_step` (Client-ID eintragen) und `redirect_uri: https://music.example.org/api/spotify/callback`.
  - Die App zeigt dann den Hinweis auf die offizielle Spotify-App und den Button „Wechsel zur Spotify-App“.
- ✅ Tests von GPT mit simuliertem Spotify: PKCE mit Einmal-State, Token-Refresh, Geräteliste, Transfer, 403/404/429. Ist Spotify nicht verbunden, kommt **409** `SPOTIFY_NOT_CONNECTED`.
- ⏳ **Echtes Konto** (Premium nötig):
  1. Die Einrichtung nach [ANLEITUNG §7](ANLEITUNG.md#7-spotify-offizieller-weg) durchführen.
  2. In der App verbinden und Spotify am Handy öffnen.
  3. Im Tab *Spotify* erscheint das Handy als Gerät mit dem aktuellen Titel. „Hier abspielen“ → der Ton kommt aus diesem Gerät.
  4. Server als Ziel: nur nach Installation des offiziellen Spotify-Clients am Server. Erscheint er nicht in der Liste, zeigt die App den nächsten Schritt.

## Ablauf 5: Daten und Einstellungen nach Container-Neustart

- ✅ `PUT /api/settings {"server_volume":42,"scan_interval":5}` gesetzt, danach `sudo docker restart ora-music-e2e-ora-music-1`.
  - Der Container war wieder **healthy** und die Einstellungen waren unverändert.
  - Das alte Token lieferte weiter 200, die Bibliothek hatte weiter 3 Titel und 2 Alben.
- ✅ GPT: gleicher Test mit dem ZimaOS-YAML (Player-Lautstärke 37 nach dem Neustart erhalten).
- ✅ Logs nach allen Tests: kein Passwort, kein Token, kein `sig=`.

## Ablauf 6: Web-Oberfläche (Web-Player und Verwaltung)

Getestet mit dem Server aus `server/.venv` (Port 8780, ffmpeg-Testmusik) und Chromium über Playwright, Desktop 1440×900 und Handy 390×844.

- ✅ `/` ohne Sitzung zeigt die Anmeldung, `/admin` leitet mit 307 auf `/#/verwaltung` weiter.
- ✅ Anmeldung setzt das HttpOnly-Cookie `ora_session`. Danach erscheinen Alben, Interpreten, Titel, Suche und Spotify-Seite.
- ✅ Einzelklick auf eine Titelzeile spielt im Browser; Pause, Weiter, Vorspulen (5 s) und Warteschlange funktionieren.
- ✅ Nach dem Neuladen steht der Player am selben Titel und derselben Stelle. Schnelle Klicks auf mehrere Titel spielen immer den zuletzt gewählten.
- ✅ Verwaltung: Server- und Bibliotheksstatus, „Bibliothek neu einlesen“ (Zähler aktualisiert), angemeldete Geräte mit Kennzeichnung der eigenen Sitzung.
- ✅ Browser-Konsole ohne Fehler und ohne CSP-Verstöße.
- ✅ Handy-Ansicht: Navigation als waagerechte Leiste, der aktive Punkt scrollt ins Bild, Player und Ziel-Umschalter passen auf 390 px.
- ✅ Per Unit-Test: Cookie-Login, CSRF-Schutz (403 ohne `X-Ora-Web`), Bearer vor Cookie, Passwort ändern (andere Sitzungen abgemeldet, 403 bei falschem Passwort, 422 bei zu kurzem), Sitzungen auflisten/abmelden, Passwort-Reset nur bei geändertem `ORA_ADMIN_PASSWORD`.
- ⏳ **Server-Lautsprecher aus dem Browser** (keine Soundkarte im Testserver):
  1. Image in ZimaOS aktualisieren, `http://<LAN-IP>:8780/` öffnen und anmelden.
  2. Unten rechts „Server-Lautsprecher“ wählen und einen Titel anklicken: Der Ton kommt aus den Lautsprechern am Server.
  3. Browser schließen: Die Wiedergabe läuft weiter.

## Ablauf 7: Spotify direkt im Browser und neues Design

Getestet mit Playwright/Chromium (Desktop 1440×900, Tablet 900×1000, Handy 390×844). Die Spotify-Antworten waren simuliert, das SDK war absichtlich blockiert.

- ✅ Neues Design „Nachtprogramm“: Schrift Atkinson Hyperlegible (OFL, lokal ausgeliefert), Fortschrittsbalken als Senderskala. Unter 980 px schmale Seitenleiste mit Symbolen, unter 760 px Tab-Leiste unten. Auf keiner Größe gibt es waagerechtes Scrollen.
- ✅ Spotify-Seite:
  - Hinweise für Einrichtung und „Neu verbinden“, Status des Browser-Players.
  - Suche mit Verzögerung, Treffer für Titel, Alben und Playlists.
  - Eigene Playlists, Geräteliste mit Übertragen, Konto.
  - Kann das SDK nicht laden, steht der Grund im Klartext da. Keine Seitenfehler.
- ✅ Unit-Tests: Scopes mit `streaming`, `needs_reconnect` bei alten Verbindungen, `/token` mit Refresh und 409 ohne Scope, Suche/Playlists-Mapping, `/play` mit URI-Prüfung (422), alle 32 Tests grün.
- ⏳ **Echtes Konto** (Premium, Desktop-Browser, https):
  1. Image aktualisieren, `https://<domain>/` öffnen und unter *Spotify* einmal **neu verbinden**.
  2. Der Status zeigt „Bereit“. In der Spotify-App am Handy erscheint „ora-music (…)“ als Gerät.
  3. Einen Titel suchen und anklicken: Der Ton kommt aus dem Browser. Pause, Weiter, Vorspulen und Lautstärke laufen über den Player unten.
  4. Unter *Geräte* das Handy wählen: Die Wiedergabe wechselt dorthin.

## Ablauf 8: Spotify direkt in der Android-App

- ✅ Android-Build (`assembleDebug`) BUILD SUCCESSFUL, 14 Unit-Tests, 0 Fehler. APK 21,8 MB, SHA-256 `e0e1bedcda1c861b6f52423e23f58b3ce99da239a7c719d50ce9731475d6de0c`. Keine Geheimnisse in den dex-Dateien (grep leer).
- ✅ Umsetzung: Web Playback SDK in einer unsichtbaren WebView (`assets/spotify-player.html`, ausgeliefert über WebViewAssetLoader von `https://appassets.androidplatform.net`). Die Bridge `OraSpotify` nimmt nur Nachrichten aus dem Hauptframe dieser Adresse an. Das Token holt die App über `/api/spotify/token`; es wird nicht gespeichert und nicht geloggt.
- ✅ Gegenseitiges Pausieren: Startet ExoPlayer, pausiert Spotify; startet Spotify, pausiert ExoPlayer.
- ⏳ **Echtes Gerät + Premium:**
  1. Neue APK installieren, Tab *Spotify* öffnen, ggf. „Spotify neu verbinden“.
  2. Der Status wechselt auf „Bereit“; in Spotify auf dem PC erscheint „ora-music (<Handyname>)“.
  3. Suchen, Titel antippen → Ton aus dem Handy. Pause, Weiter, Zurück, Vorspulen.
  4. *Neu*, *Playlists*, *Lieblingssongs* durchblättern, „Mehr laden“.
  5. Bildschirm aus: Wiedergabe läuft weiter, Benachrichtigung mit Pause/Weiter.
  6. Lokales Album starten → Spotify pausiert; Spotify-Titel starten → lokales Album pausiert.

## Ablauf 9: Lokale Musik nach Ordnern

- ✅ Server: `GET /api/folders?path=` mit Test `test_folders` (Wurzel, Unterordner mit Titelzahl, Titel direkt im Ordner, verschachtelte Ordner, 404 für unbekannte, 422 für ungültige Pfade, 401 ohne Anmeldung).
- ✅ Web: Navigationspunkt *Ordner*, Ordnerkacheln mit Cover und Titelzahl, Pfadleiste, „Ordner abspielen“ (Playwright-Screenshot geprüft).
- ✅ App: Umschalter *Alben | Ordner* im Tab *Bibliothek*, Pfadleiste, Zurück-Pfeil/-Geste, Unit-Test `FolderIdsTest`. Build: 18 Unit-Tests, 0 Fehler; APK SHA-256 `ab3f7877d347d38494a66e13e1c580de792372043c8744e86df332ef9697fcf6`, dex-Prüfung leer.
- ✅ Android Auto: Eintrag *Ordner* (Listenansicht) → Unterordner und Titel; ein angetippter Titel reiht den ganzen Ordner ab dieser Stelle ein.
- ⏳ **Echtes Gerät:** Ordner *Remix1* in den Musikordner legen, „Bibliothek neu einlesen“, in der App *Ordner* → *Remix1* → Titel antippen; im Auto *Ordner* → *Remix1* → Titel, dann per Lenkrad zum nächsten Lied.

## Ausgeführte Build- und Testbefehle

```sh
# Server-Unit-Tests (34 passed)
# Web-Oberfläche: Syntaxprüfung
node --check server/app/web/app.js
cd server && PYTHONPATH=. .venv/bin/pytest -q

# Image (EXIT=0)
sudo docker build -t ora-music-server:1.0.0 ./server

# Container-E2E
mkdir -p /tmp/ora-e2e/{music,data,run} && sudo chown 1000:1000 /tmp/ora-e2e/data
ffmpeg -f lavfi -i sine=d=30 -metadata title="Erster Ton" -metadata artist=Testband -metadata album=Testalbum …/01.mp3
sudo docker compose -p ora-music-e2e -f /tmp/ora-e2e/run/compose.yaml up -d   # .env mit Port 18780
ORA_ADMIN_PASSWORD=… BASE_URL=http://127.0.0.1:18780 sh scripts/server-smoketest.sh   # alle Schritte OK
curl -H "Authorization: Bearer …" -H "Range: bytes=360323-" …/api/tracks/<id>/stream   # 206
curl …/api/tracks/<id>/stream                                                          # 401
sudo docker restart ora-music-e2e-ora-music-1                                          # Ablauf 5
sudo docker logs ora-music-e2e-ora-music-1 | grep -E "<passwort>|<token>|sig="         # leer
sudo docker compose -p ora-music-e2e down                                              # ohne -v

# Android (BUILD SUCCESSFUL, 14 Tests, 0 Fehler)
cd android && ANDROID_HOME=$HOME/android-sdk ./gradlew assembleDebug testDebugUnitTest --no-daemon \
  -Dorg.gradle.jvmargs=-Xmx1536m -Dorg.gradle.workers.max=2
unzip -p app/build/outputs/apk/debug/app-debug.apk 'classes*.dex' | strings | grep -iE 'client_secret|ORA_ADMIN|music\.example'   # leer
```

APK: `app-debug.apk`, 21,7 MB, SHA-256 `ca4b9439f17f5badd8dba5669c4c83d7601cb17422121bfe0efe2ecb8492783b`.

## Spotify im Browser stöbern (Web-Oberfläche)
- ✅ 33 Server-Tests, darunter alle neuen Routen (Suche mit Typ und Seiten, Neuerscheinungen, Album, Künstler, Playlist lesbar/fremd, Bibliothek, Speichern/Entfernen, Warteschlange, Top, zuletzt gehört, 422 bei ungültigen IDs/URIs).
- ✅ Oberfläche gegen eine simulierte Spotify-API geprüft (Playwright, 1440 px und 390 px): Entdecken, Suche (alle/Titel, „Mehr laden“), Bibliothek (Playlists, Lieblingssongs), Album, Künstler, eigene und fremde Playlist. Keine Konsolenfehler außer dem im Test gesperrten SDK.
- ⏳ Mit echtem Konto: einmal neu verbinden, dann suchen, ein Album ab Titel 3 abspielen, Herz setzen und in der Spotify-App prüfen.

