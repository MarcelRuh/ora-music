# ORA Music – Abnahme (Stand 10.12.2026)

Testumgebung: Projektserver Debian 13 ohne Soundkarte, ohne öffentliche Domain, ohne Handy.

Containertest:
- Echtes Image `ora-music-server:1.0.0` als Compose-Projekt `ora-music-e2e`, Port 18780.
- `ORA_TRUSTED_PROXIES=10.99.0.1`.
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
  1. NPM nach [ANLEITUNG §5](ANLEITUNG.md#5-nginx-proxy-manager-domain--tls) einrichten und in `.env` `ORA_TRUSTED_PROXIES` setzen.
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
  - `MediaLibraryService` mit Wurzel *Ordner*/*Alben*/*Alle Titel*.
  - Ein Titel aus einem Album startet die ganze Album-Queue, deshalb funktioniert Skip.
  - Handy und Auto teilen dieselbe Media-Session, deshalb zeigt das Handy denselben Titel.
  - Ohne Anmeldung kommt der Hinweis „Bitte zuerst ORA Music auf dem Handy anmelden“.
  - Nur Android Auto, Systemoberfläche und die eigene App dürfen sich verbinden.
- ✅ Unit-Tests für Queue-Logik, ID-Prüfung, URL-Prüfung und ApiClient: 18/18 bestanden.
- ⏳ **DHU-Test** (kein Handy am Server):
  1. Am Handy in der Android-Auto-App die Entwickleroptionen aktivieren, „Unbekannte Quellen“ einschalten und dann „Head Unit Server starten“.
  2. Am PC mit Android SDK:
     ```sh
     adb forward tcp:5277 tcp:5277
     $ANDROID_HOME/extras/google/auto/desktop-head-unit
     ```
     Die DHU wird über den SDK-Manager installiert: *Android Auto Desktop Head Unit Emulator*.
  3. In der DHU ORA Music öffnen, *Ordner* → *Remix1* → Titel starten und dann ⏭ drücken.
  4. Prüfen: Am Handy zeigen Benachrichtigung und App denselben (nächsten) Titel.

## Ablauf 4: Daten und Einstellungen nach Container-Neustart

- ✅ `PUT /api/settings {"server_volume":42,"scan_interval":5}` gesetzt, danach `sudo docker restart ora-music-e2e-ora-music-1`.
  - Der Container war wieder **healthy** und die Einstellungen waren unverändert.
  - Das alte Token lieferte weiter 200, die Bibliothek hatte weiter 3 Titel und 2 Alben.
- ✅ GPT: gleicher Test mit dem ZimaOS-YAML (Player-Lautstärke 37 nach dem Neustart erhalten).
- ✅ Logs nach allen Tests: kein Passwort, kein Token, kein `sig=`.

## Ablauf 5: Web-Oberfläche (Web-Player und Verwaltung)

Getestet mit dem Server aus `server/.venv` (Port 8780, ffmpeg-Testmusik) und Chromium über Playwright, Desktop 1440×900 und Handy 390×844.

- ✅ `/` ohne Sitzung zeigt die Anmeldung, `/admin` leitet mit 307 auf `/#/verwaltung` weiter.
- ✅ Anmeldung setzt das HttpOnly-Cookie `ora_session`. Danach erscheinen Alben, Interpreten, Titel und Suche.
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

## Ablauf 6: Lokale Musik nach Ordnern

- ✅ Server: `GET /api/folders?path=` mit Test `test_folders` (Wurzel, Unterordner mit Titelzahl, Titel direkt im Ordner, verschachtelte Ordner, 404 für unbekannte, 422 für ungültige Pfade, 401 ohne Anmeldung).
- ✅ Web: Navigationspunkt *Ordner*, Ordnerkacheln mit Cover und Titelzahl, Pfadleiste, „Ordner abspielen“ (Playwright-Screenshot geprüft).
- ✅ App: Tab *Ordner* ist die Startansicht (daneben *Alben*, *Suche*, *Player*), Pfadleiste, Zurück-Pfeil/-Geste, Unit-Test `FolderIdsTest`. Build: 18 Unit-Tests, 0 Fehler; APK SHA-256 `07e1ac081bf8002d56cef75a07cc73424d815debf70d1045b875473ccc04f23e`, dex-Prüfung leer.
- ✅ Android Auto: Eintrag *Ordner* (Listenansicht) → Unterordner und Titel; ein angetippter Titel reiht den ganzen Ordner ab dieser Stelle ein.
- ⏳ **Echtes Gerät:** Ordner *Remix1* in den Musikordner legen, „Bibliothek neu einlesen“, in der App (Start-Tab) *Ordner* → *Remix1* → Titel antippen; im Auto *Ordner* → *Remix1* → Titel, dann per Lenkrad zum nächsten Lied.

## Ablauf 7: Ora-Design, Ordner als Startansicht, Spotify entfernt

- ✅ Spotify vollständig entfernt: Server (`spotify.py`, Routen, Einstellungen `ORA_SPOTIFY_CLIENT_ID`/`ORA_PUBLIC_URL`), Web-Oberfläche, Android-App, Compose/ZimaOS-YAML und Doku. Die CSP erlaubt nur noch eigene Quellen (`'self'`).
- ✅ Logo „ORA MUSIC“ (`branding/ora-music-logo.png`) als App-Icon (adaptiv, alle mipmap-Größen), Favicon, Apple-Touch-Icon und Logo in Anmeldung und Kopfzeile.
- ✅ Web im Ora-Design (Farben/Verläufe von proxora: Hintergrund `#0a0a0f`, Pink `#ff006e`, Violett `#8338ec`, Blau `#00b4d8`, Verlaufsstreifen über den Panels). Startseite ist *Ordner*; Alben, Interpreten und Titel bleiben als weitere Ansichten.
- ✅ Android-App im Ora-Design: immer dunkles Farbschema (Pink/Violett/Blau, Radius 4 px), Logo im Anmeldebildschirm, Tabs *Ordner* (Start) · *Alben* · *Suche* · *Player*; Spotify-Tab, eingebauter Spotify-Player und Deep-Link entfernt.
- ✅ Server-Tests: 26 bestanden. Android: BUILD SUCCESSFUL, 18 Unit-Tests, 0 Fehler, dex-Prüfung leer (auch kein „spotify“).

## Ablauf 8: Downloads von YouTube (Videos und Playlists in Ordner)

- ✅ Server: `app/downloads.py` + `GET/POST/DELETE /api/downloads`, 18 Tests in `tests/test_downloads.py` (URL-Prüfung inkl. `youtube.com.evil.com`/`file://`, Ordnerprüfung, Ablauf mit Fake-yt-dlp, Rechte 644/755, Fehler „Video ist privat.“, Abbrechen, 503/409/422/401). Server-Tests gesamt: 44 bestanden.
- ✅ Image 1.1.0 (amd64 lokal gebaut): yt-dlp 2026.12.06, ffmpeg, deno. Container mit `ORA_MUSIC_CHOWN=true`: Einzelvideo als MP3 → `YouTube/Me at the zoo.mp3`; Playlist (4 Titel) nach `Remix1` mit Unterordner → `Remix1/JODA15/01…04`, alle 4 in der Bibliothek. Ohne Schreibrechte: Warnung im Log, Downloads gesperrt (409), Abspielen geht weiter.
- ✅ Web (Playwright): Seite *Downloads*, Auswahl „Nur dieses Lied / Ganze Playlist“ (reiner Video-Link → nur Lied, `/playlist?list=` → nur Playlist, `watch?v=…&list=…` → frei wählbar), Ordner-Auswahl aus vorhandenen Ordnern plus „Neuer Ordner“ (Ziel `Remix1/YouTube Mix` korrekt gesendet), untere Handy-Navigation ohne Überlauf bei 360/390 px, MP3-Download nach `Remix1/YouTube` → „fertig · 1 Datei gespeichert“, „Öffnen“ führt in die Ordneransicht; Handy-Ansicht geprüft.
- ✅ GitHub Actions: zusätzlich jeden Montag 04:00 UTC neu bauen (`YTDLP_REFRESH`), damit yt-dlp aktuell bleibt.
- ⏳ **ZimaOS:** `:ro` beim Musik-Volume entfernen, `ORA_MUSIC_CHOWN: "true"` setzen (oder Rechte selbst vergeben), App aktualisieren, eine eigene Playlist nach `Remix1/YouTube` laden.

## Ablauf 9: Live-Erkennung der Bibliothek

- ✅ Server: `app/watcher.py` (inotify über ctypes, rekursiv, neue Unterordner werden nachüberwacht, Entprellung 2 s/max. 20 s, Musikordner fehlt → alle 15 s neu versuchen), `ORA_WATCH` (Standard an). 7 Tests in `tests/test_watcher.py` (Filter, Bündelung 5 Dateien → 1 Scan, `.part`/`.txt` ignoriert, Unterordner anlegen/umbenennen/löschen, Ordner fehlt, Ende-zu-Ende über die API). Server-Tests gesamt: 51 bestanden.
- ✅ Testserver: MP3 in neuen Ordner kopiert → nach ca. 2 s in `/api/folders`, Log „Live-Erkennung: 1 neu“; gelöscht → nach ca. 4 s weg („1 entfernt“).
- ✅ Web (Playwright): Ordneransicht offen, Ordner `LiveAlbum` angelegt → erscheint nach 4,3 s ohne Neuladen; gelöscht → verschwindet. Verwaltung zeigt „Live-Erkennung: aktiv“.
- ⏳ **ZimaOS:** Image neu ziehen, MP3 in `/media/RAID5/music/…` kopieren und prüfen, dass es nach wenigen Sekunden in der App erscheint.

## Ablauf 10: Übersichtlichere Auftragsliste (Downloads)

- ✅ Web: Aufträge getrennt in *Läuft* und *Verlauf*, Zusammenfassung im Kopf („1 lädt · 1 wartet · 2 fertig …“), farbiges Status-Symbol je Zeile, Chips für Format und Zielordner (anklickbar, sobald Dateien da sind), Zeitangabe („gerade eben“, „vor 5 Min.“, „gestern 21:04“, genaue Zeit als Tooltip), große Fortschrittsleiste mit Prozent und „Titel x von y · aktueller Titel“, Zähler gespeichert/schon da, Fehler als rote, Hinweise als gelbe Box, Warteschlangenplatz, Link statt roher URL, solange der Titel unbekannt ist; „Entfernen“ im Verlauf als kompakter ×-Knopf mit Beschriftung für Screenreader.
- ✅ Playwright mit 6 Beispielaufträgen (läuft, wartet, fertig, fertig mit Hinweis, fehlgeschlagen, abgebrochen) bei 1280 px und 390 px geprüft – keine Überläufe.

## Ablauf 11: Favoriten, Playlists, Zufall/Wiederholen (Version 1.1.0)

- ✅ Server: Favoriten (`PUT/DELETE /api/favorites/{id}`, Feld `favorite` an jedem Titel), Playlists (anlegen, umbenennen, löschen, Titel hinzufügen/entfernen/verschieben, Positionen bleiben lückenlos), Server-Player mit `shuffle` und `repeat` (`off`/`all`/`one`) über `POST /api/player/mode`. Tests in `tests/test_playlists.py` und `tests/test_player.py`; Server-Tests gesamt: 63 bestanden.
- ✅ Web (Playwright, 22/22): Herz in Listen und Player, Ansicht *Favoriten*, *Playlists* mit Anlegen/Umbenennen/Löschen/Verschieben/Entfernen, „Zur Playlist“ aus der Warteschlange, Zufall und Wiederholen (aus → alle → Titel) im Browser und gegen den Server-Player, Handy-Breite 390 px ohne Überlauf, keine Konsolenfehler.
- ✅ App: Herz bei jedem Titel und im Player, ⋮ → „Zur Playlist hinzufügen“, Tab *Listen* (Favoriten, Playlists, Neue Playlist; in der Playlist Abspielen, Umbenennen, Löschen mit Rückfrage, Nach oben/unten, Entfernen), Zufall/Wiederholen im Player. BUILD SUCCESSFUL, 23 Unit-Tests, 0 Fehler (neu: Favoriten/Playlist/Modus-JSON aus echten Server-Antworten, Playlist-IDs).
- ✅ Android Auto (Code): Tab *Playlists* mit *Favoriten* an erster Stelle, Titel startet die Liste ab dieser Stelle, eigene Befehle `app.oramusic.SHUFFLE`/`app.oramusic.REPEAT` als Knöpfe in der Wiedergabe-Ansicht.
- ✅ APK `ORA-Music-1.1.0.apk`: Paket `app.oramusic.debug`, versionCode 2, versionName 1.1.0, dex-Prüfung leer.
- ⏳ **Handy und Android Auto (Marcel):**
  1. APK über die alte installieren, App öffnen → bleibt angemeldet.
  2. Bei zwei Titeln das Herz antippen → Tab *Listen* → *Favoriten* zeigt beide; im Web-Player unter *Favoriten* ebenfalls.
  3. Playlist anlegen, drei Titel über ⋮ hinzufügen, einen nach oben schieben, Playlist abspielen.
  4. Im Player Zufall an, Wiederholen auf „Titel“ → am Ende startet derselbe Titel neu.
  5. Im Auto: *Playlists* → *Favoriten* → Titel antippen; Zufall/Wiederholen-Knöpfe ausprobieren (ggf. im ⋯-Menü).

## Ausgeführte Build- und Testbefehle

```sh
# Server-Unit-Tests (63 passed)
# Web-Oberfläche: Syntaxprüfung
node --check server/app/web/app.js
cd server && PYTHONPATH=. .venv/bin/pytest -q

# Image (EXIT=0)
sudo docker build -t ora-music-server:1.1.0 ./server

# Container-E2E
mkdir -p /tmp/ora-e2e/{music,data,run} && sudo chown 1000:1000 /tmp/ora-e2e/data
ffmpeg -f lavfi -i sine=d=30 -metadata title="Erster Ton" -metadata artist=Testband -metadata album=Testalbum …/01.mp3
sudo docker compose -p ora-music-e2e -f /tmp/ora-e2e/run/compose.yaml up -d   # .env mit Port 18780
ORA_ADMIN_PASSWORD=… BASE_URL=http://127.0.0.1:18780 sh scripts/server-smoketest.sh   # alle Schritte OK
curl -H "Authorization: Bearer …" -H "Range: bytes=360323-" …/api/tracks/<id>/stream   # 206
curl …/api/tracks/<id>/stream                                                          # 401
sudo docker restart ora-music-e2e-ora-music-1                                          # Ablauf 4
sudo docker logs ora-music-e2e-ora-music-1 | grep -E "<passwort>|<token>|sig="         # leer
sudo docker compose -p ora-music-e2e down                                              # ohne -v

# Android (BUILD SUCCESSFUL, 23 Tests, 0 Fehler)
cd android && ANDROID_HOME=$HOME/android-sdk ./gradlew assembleDebug testDebugUnitTest --no-daemon \
  -Dorg.gradle.jvmargs=-Xmx1536m -Dorg.gradle.workers.max=2
unzip -p app/build/outputs/apk/debug/app-debug.apk 'classes*.dex' | strings | grep -iE 'client_secret|ORA_ADMIN|music\.example|spotify'   # leer
```

APK: `ORA-Music-1.1.0.apk` (= `app-debug.apk`, versionCode 2), 22,5 MB, SHA-256 `73011d364c8546cde5b46bbe1c2acd786e34016cd64272cc57fa29ddddc43b76`.
