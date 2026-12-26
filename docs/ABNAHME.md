# ORA Music – Abnahme (Stand 23.12.2026)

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
  1. NPM nach [ANLEITUNG §5](ANLEITUNG.md#5-nginx-proxy-manager-domain--tls) einrichten und `ORA_TRUSTED_PROXIES` in der Compose-Datei bzw. `.env` setzen.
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
- ⏳ **ZimaOS:** Schreibrechte für UID 1000 im Musikordner prüfen (Anleitung, Abschnitt 4), App aktualisieren, eine eigene Playlist nach `Remix1/YouTube` laden.

## Ablauf 9: Live-Erkennung der Bibliothek

- ✅ Server: `app/watcher.py` (inotify über ctypes, rekursiv, neue Unterordner werden nachüberwacht, Entprellung 2 s/max. 20 s, Musikordner fehlt → alle 15 s neu versuchen), `ORA_WATCH` (Standard an). 7 Tests in `tests/test_watcher.py` (Filter, Bündelung 5 Dateien → 1 Scan, `.part`/`.txt` ignoriert, Unterordner anlegen/umbenennen/löschen, Ordner fehlt, Ende-zu-Ende über die API). Server-Tests gesamt: 51 bestanden.
- ✅ Testserver: MP3 in neuen Ordner kopiert → nach ca. 2 s in `/api/folders`, Log „Live-Erkennung: 1 neu“; gelöscht → nach ca. 4 s weg („1 entfernt“).
- ✅ Web (Playwright): Ordneransicht offen, Ordner `LiveAlbum` angelegt → erscheint nach 4,3 s ohne Neuladen; gelöscht → verschwindet. Verwaltung zeigt „Live-Erkennung: aktiv“.
- ⏳ **ZimaOS:** Image neu ziehen, MP3 in den eingebundenen Musikordner kopieren und prüfen, dass es nach wenigen Sekunden in der App erscheint.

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

## Ablauf 12: Offline-Modus und App-Updates (Version 1.2.0)

- ✅ Server: `GET /api/app/latest` und `GET /api/app/apk` (nur mit Anmeldung, Cookie-Download aus der Web-Verwaltung, 404 `NO_APP_RELEASE` ohne APK, bei falscher Prüfsumme oder kaputter `release.json`, neue Version ohne Neustart erkannt). Tests in `tests/test_app_update.py`; Server-Tests gesamt: 76 bestanden.
- ✅ Nebenbei behoben: Ein Download-Auftrag meldet erst „fertig“, wenn die Bibliothek neu eingelesen ist. Vorher konnte ein neuer Titel kurz nach „fertig“ noch fehlen (zeigte sich als sporadischer Fehler in `test_download_flow`).
- ✅ Server-E2E (uvicorn mit echter Release-APK): `/api/app/latest` → `{"version_code":3,"version_name":"1.2.0","size":16232836,"sha256":"18b300c2…7602"}`; `/api/app/apk` → 200, SHA-256 der geladenen Datei identisch, Dateiname `ORA-Music-1.2.0.apk`; ohne Anmeldung 401.
- ✅ Web (Playwright): Verwaltung → *Android-App* zeigt Version 1.2.0 und Größe, „APK herunterladen“ liefert die identische Datei; ohne APK erscheint der Hinweis „Dieser Server bietet keine App-Version an“. Keine Konsolenfehler.
- ✅ CI: Schritt „App-APK vom Zweig app-release holen“ legt `ora-music.apk` ins Image und bricht ab, wenn die Prüfsumme nicht zu `server/apk/release.json` passt; fehlt der Zweig, nur Warnung und Image ohne APK. Image-Tag `1.2.0`.
- ✅ App, Offline-Modus: Herunterladen für Favoriten, Playlists, Alben und Ordner (Media3 `DownloadService`, eigener Offline-Speicher), Übersicht *Listen → Heruntergeladen*, „Nur im WLAN laden“ (Standard an), Abgleich lädt neue Titel nach und löscht entfernte, Abmelden löscht Downloads nach Rückfrage. Der Player spielt heruntergeladene Titel immer aus dem lokalen Speicher – auch auf dem Sperrbildschirm und in Android Auto; ohne Netz zeigt Android Auto Ordner, Alben, Favoriten, Playlists und *Heruntergeladen* aus dem Offline-Speicher.
- ✅ App, Updates: Prüfung beim Laden der Bibliothek, sobald der Server erreichbar ist, Banner „Update verfügbar“, ⋮ → „Nach Updates suchen“, Download mit Fortschritt, Prüfung von Größe und SHA-256, Installation über den Android-Paketinstaller.
- ✅ Release-Build: Paket `app.oramusic`, versionCode 3, versionName 1.2.0, signiert (CN=ORA Music, `apksigner verify` OK), 28 Unit-Tests, 0 Fehler (neu: Offline-Schlüssel), dex-Prüfung leer. Schlüssel nur in `~/.config/ora-music/` auf dem Projektserver, nicht im Repository.
- ⏳ **Handy und Android Auto (Marcel):**
  1. `ORA-Music-1.2.0.apk` installieren, neue App öffnen und anmelden, alte Debug-App (1.1.0) deinstallieren, in Android Auto unter „Launcher anpassen“ die neue ORA Music einblenden.
  2. Im WLAN die Favoriten und eine Playlist herunterladen → *Listen → Heruntergeladen* zeigt Fortschritt, danach das Häkchen.
  3. Flugmodus an → App zeigt „Kein Netz – du siehst deine heruntergeladene Musik“; ein heruntergeladener Titel spielt, auch über den Sperrbildschirm.
  4. Im Auto mit ausgeschalteten mobilen Daten: *Playlists → Favoriten* bzw. *Heruntergeladen* → Titel spielt ohne Netz, Skip per Lenkrad.
  5. Sobald es eine Version 1.2.1 auf dem Server gibt: Banner „Update verfügbar“ → Installieren → beim ersten Mal „Unbekannte Apps installieren“ erlauben → App startet in der neuen Version, Downloads und Anmeldung sind noch da.

## Ablauf 13: iPhone/Subsonic, Lautstärke-Ausgleich, Datensparmodus (Version 1.3.0)

- ✅ Server, Lautheit: `app/loudness.py` misst jeden Titel einmal im Hintergrund (ReplayGain-Tags, sonst ffmpeg EBU R128 mit `nice -n 19`), Ziel −14 LUFS, Spitze bleibt ≤ −1 dBFS, Ausgleich zwischen −20 und +12 dB. Titel-JSON hat `gain_db`, `library/status` zeigt den Fortschritt. Der Server-Lautsprecher gleicht an, wenn die Einstellung `normalize` an ist.
- ✅ Server, Datensparmodus: `/api/tracks/{id}/stream?bitrate=` (64–320 kbit/s) liefert eine MP3 mit fester Länge. Range/206 funktioniert, Vorspulen geht also. Kleine MP3s kommen im Original. Höchstens `ORA_TRANSCODE_JOBS` gleichzeitig, danach 503.
- ✅ Server, Subsonic (`app/subsonic.py`, OpenSubsonic 1.16.1 unter `/rest`):
  - Standardmäßig aus, eigenes Zufallspasswort.
  - Anmeldung über Token+Salt oder Passwort.
  - Dieselbe Sperre nach Fehlversuchen wie beim normalen Login.
  - `ORA_SUBSONIC=off` sperrt die Schnittstelle ganz.
  - Tests in `tests/test_subsonic.py`. Server-Tests gesamt: 86 bestanden, pyflakes ohne Befund.
- ✅ Server-E2E (uvicorn, ein leiser FLAC- und ein lauterer MP3-Titel):
  - Lautheit: Beide Titel sind nach wenigen Sekunden gemessen (`gain_db` +12,0 / +8,6).
  - `?bitrate=128`: Antwort 200 mit `X-Ora-Transcoded: mp3;128` und 640.000 Bytes für 40 s (ffprobe: MP3, 128 kbit/s). Range ab der Mitte liefert 206. Ohne `bitrate` kommt das FLAC-Original.
  - Subsonic: Ausgeschaltet kommt Fehler 50 mit Hinweis. Eingeschaltet:
    - `ping` gibt `ok`, falsches Passwort gibt Fehler 40.
    - `getAlbumList2`, `getAlbum` (mit `replayGain`) und `getIndexes` liefern Daten.
    - `stream&maxBitRate=96` liefert `mp3;96`.
    - `star` erscheint in `getStarred2` und unter den ORA-Favoriten.
  - Das Log enthält weder Passwort noch Token.
- ✅ Container-E2E (Image `ora-music-server:1.3.0`, Port 8780): Lautheit gemessen, `/rest/ping` ok, `stream&maxBitRate=128` liefert eine MP3 mit 128 kbit/s, `/api/app/latest` meldet 1.3.0. Im Log stehen keine Geheimnisse.
- ✅ Web (Playwright): Verwaltung → *Lautstärke-Ausgleich* (Schalter „Server-Lautsprecher“ und „Dieser Browser“, Fortschritt der Messung) und *iPhone & Subsonic* (Einschalten, Adresse/Benutzer/Passwort kopieren, neues Passwort). Der Web-Player senkt laute Titel nur ab und hebt nichts an. Keine Konsolenfehler.
- ✅ App 1.3.0: ⋮ → „Wiedergabe“ mit drei Einstellungen:
  - *Lautstärke angleichen*: leiser über die Player-Lautstärke, lauter über `LoudnessEnhancer`, höchstens +6 dB.
  - *Datensparmodus*: Aus, nur mobil oder immer.
  - *Qualität*: 96, 128 oder 192 kbit/s.

  Die Entscheidung gilt pro Titel, ein Titel wechselt also beim Netzwechsel nicht mittendrin. Heruntergeladene Titel spielen immer im Original aus dem Speicher.
- ✅ Release-Build: Paket `app.oramusic`, versionCode 4, versionName 1.3.0, signiert (CN=ORA Music, `apksigner verify` OK). 33 Unit-Tests, 0 Fehler (neu: `PlaybackTuningTest`). dex-Prüfung leer.
- ⏳ **iPhone, CarPlay und Handy (Marcel):**
  1. Server auf 1.3.0 aktualisieren. In der Verwaltung unter *iPhone & Subsonic* den Zugang einschalten.
  2. Auf dem iPhone Amperfy installieren und die Server-Adresse, den Benutzer und das Passwort aus der Verwaltung eintragen. Unterwegs braucht es die HTTPS-Adresse hinter dem Proxy.
  3. Ordner, Alben und Favoriten erscheinen in Amperfy. Ein Titel spielt, Vorspulen geht, ein Herz in Amperfy erscheint in ORA unter *Favoriten*.
  4. iPhone im Auto verbinden: Amperfy erscheint in CarPlay, Titel starten, Skip per Lenkrad.
  5. Auf dem Android-Handy das Update auf 1.3.0 über das Banner installieren. ⋮ → „Wiedergabe“ → Datensparmodus „Nur mobil“, dann mobile Daten an und WLAN aus. Ein neuer Titel kommt als kleine MP3, sichtbar am geringeren Verbrauch in den Android-Datennutzungs-Einstellungen.
  6. Lautheit prüfen: einen sehr leisen und einen sehr lauten Titel hintereinander spielen, auf dem Handy, im Browser und über den Server-Lautsprecher. Beide sollen ähnlich laut sein. Mit dem Schalter aus kommt der Unterschied zurück.

## Ausgeführte Build- und Testbefehle

```sh
# Server-Unit-Tests (86 passed) und pyflakes (leer)
# Web-Oberfläche: Syntaxprüfung
node --check server/app/web/app.js
cd server && PYTHONPATH=. .venv/bin/pytest -q && .venv/bin/python -m pyflakes app tests

# Image (EXIT=0)
sudo docker build -t ora-music-server:1.3.0 ./server

# Container-E2E
# Die damalige lokale compose.yaml heißt heute compose.local.yaml.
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

# Server-E2E 1.3.0 (Lautheit, ?bitrate=, Subsonic) – siehe Ablauf 13
curl -D - -H "Authorization: Bearer …" ".../api/tracks/<id>/stream?bitrate=128"             # 200, X-Ora-Transcoded: mp3;128
curl ".../rest/ping.view?u=admin&t=<md5(passwort+salt)>&s=<salt>&v=1.16.1&c=test&f=json"  # status ok
curl -D - ".../rest/stream?u=…&t=…&s=…&v=1.16.1&c=test&id=<id>&maxBitRate=96"             # mp3;96

# Android 1.3.0 Release (BUILD SUCCESSFUL, 33 Tests, 0 Fehler)
ANDROID_HOME=$HOME/android-sdk ./gradlew assembleRelease testReleaseUnitTest --no-daemon \
  -Dorg.gradle.jvmargs=-Xmx1536m -Dorg.gradle.workers.max=2
aapt2 dump badging app/build/outputs/apk/release/app-release.apk      # app.oramusic, versionCode 4, 1.3.0
apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk   # CN=ORA Music
unzip -p app/build/outputs/apk/release/app-release.apk 'classes*.dex' | strings | grep -iE 'client_secret|ORA_ADMIN|music\.example|spotify'   # leer
```

APK: `ORA-Music-1.3.0.apk` (= `app-release.apk`, Paket `app.oramusic`, versionCode 4), 16.249.220 Bytes, SHA-256 `e9cc84e91ccacf5ce55fb7180895b08390245a55ef45255055e546e12fe40806`.
Vorher: `ORA-Music-1.2.0.apk` (versionCode 3), 16.232.836 Bytes, SHA-256 `18b300c2a4e729752cef40b35d9df752e543576a5ea500a90d905072e3d07602`.
Davor: `ORA-Music-1.1.0.apk` (= `app-debug.apk`, versionCode 2), 22,5 MB, SHA-256 `73011d364c8546cde5b46bbe1c2acd786e34016cd64272cc57fa29ddddc43b76`.

## Version 1.4.0 vom 23.12.2026

- ✅ Server und Webplayer bestanden 116 Tests einschließlich 17 Chromium-Tests mit `pytest -W error`. JavaScript-Syntax, Pyflakes und Compose-Konfiguration geprüft.
- ✅ Android bestand in Debug und Release jeweils 102 Unit-Tests. Beide Varianten ließen sich bauen. Lint meldete in beiden Varianten keine Fehler oder Warnungen.
- Die Android-App erlaubt HTTP nur direkt im Heimnetz. Die dafür notwendige Android-Netzwerkkonfiguration und der für Android Auto exportierte Mediendienst haben jeweils eine lokale Lint-Ausnahme. Die App prüft die HTTP-Zieladresse und den Zugriff auf den Mediendienst zur Laufzeit. Für die bereits bereinigte AndroidX-Grafikbibliothek entfällt ein zweites Entfernen der Debug-Symbole. Alle vier ABI-Varianten wurden in der APK mit `readelf` geprüft. Für bestehende verschlüsselte Sitzungen bleibt der bisherige, als veraltet markierte Speicher vorerst erhalten.
- ✅ Paket `app.oramusic`, Versionscode 5, gleicher Signaturschlüssel wie 1.3.0. `apksigner`, `aapt2` und `zipalign` geprüft. Die signierte `ORA-Music-1.4.0.apk` hat 18566030 Bytes und SHA-256 `5a36ad9c5d4cf86835691eaf87fe5353b7b2d4190bae24832cf719287c666bf2`.
- ✅ Lokaler Container mit FLAC-Testdatei und `scripts/server-smoketest.sh`. Anmeldung, Bibliothek, mehrfach eingereihte Titel, Teilabruf des Streams und Abmeldung erfolgreich. Der Server lehnte den APK-Abruf ohne Anmeldung ab und lieferte nach Anmeldung die verifizierte APK in der erwarteten Größe aus.

### Noch am Gerät zu prüfen

1. Von 1.3.0 über das Update-Banner aktualisieren. Anmeldung, gespeicherte Downloads, Wiedergabeposition und Favoriten nach dem Update kontrollieren.
2. Unter Android 17 den Heimnetzzugriff zunächst ablehnen und einen Download offline abspielen. Zugriff dann über die Schaltfläche freigeben, die Bibliothek öffnen und direkt im Heimnetz streamen. Auch mit der öffentlichen HTTPS-Adresse testen.
3. Auf einem Gerät mit Android 8 sowie in Android Auto Bibliothek, Sprachsuche, Spulen und Wiederaufnahme mit und ohne Netz prüfen.

## Version 1.4.1 vom 23.12.2026

- Server und Webplayer bestanden 126 Tests mit `pytest -W error`, darunter Chromium-Tests für die Titelbilder bis 320 Pixel Breite. Pyflakes, JavaScript-Syntax und Compose-Konfigurationen wurden geprüft.
- Der Test für bestehende Bibliotheken prüft den Hintergrundscan mit unveränderten Opus-Dateien und den Erhalt der Favoriten. Lokal mit yt-dlp eingebettete Bilder wurden in Opus, Ogg, M4A und MP3 wiedererkannt.
- Android bestand in Debug und Release jeweils 119 Unit-Tests, darunter der Offline-Abruf von Covern nach einem Neustart. Beide Builds und Lint liefen ohne Warnungen.
- Die signierte `ORA-Music-1.4.1.apk` hat den Paketnamen `app.oramusic`, Versionscode 6 und dasselbe Signaturzertifikat wie 1.4.0. Größe 18582410 Bytes, SHA-256 `0737d8a6ae620c50682cfff93e05a3b326d2b61a43a08ec6c781683c8a5f7a76`. Der lokale Server lieferte nach Anmeldung die geprüfte APK aus und lehnte den Abruf ohne Anmeldung ab.

### Noch am Gerät zu prüfen

Von 1.4.0 über das Update-Banner aktualisieren, im WLAN die Bilder bestehender Downloads abgleichen und nach einem Neustart im Flugmodus die Bilder in den Titellisten, im Player und auf dem Sperrbildschirm prüfen. Android Auto separat testen.

## Version 1.4.2 vom 24.12.2026

### Automatisch geprüft

Server und Webplayer bestanden alle 137 Tests mit `pytest -W error`, darunter 27 Chromium-Tests. Kein Test wurde übersprungen.

- Der Webplayer übergibt einen pausierten Titel an den Server, ohne ihn zwischendurch zu starten. Der Test mit mpv verwendet eine stumme Ausgabe. „Stoppen“ erhält die Warteschlange, das Entfernen des letzten Titels leert sie auch nach erneutem Laden.
- Zwei Geräte können denselben Playlist-Stand sehen. Verschiebt oder entfernt das erste Gerät einen Titel, weist der Server Änderungen mit veralteten Positionen zurück. Der Webplayer lädt die Liste neu. Für Android prüfen Tests die Versionsübergabe, schnelle aufeinanderfolgende Änderungen, Lücken in der Liste und die Sperre lokaler Kopien.
- Chromium prüft schnelle Änderungen bei doppelten Einträgen und das Bearbeiten der Warteschlange nach einem Verbindungsabbruch. Ein älterer Tab darf die neuere Warteschlange weder beim Schließen noch beim automatischen Titelwechsel überschreiben. Eine Lautstärkeänderung in einem zweiten Tab soll das Speichern der Position weiter zulassen.
- Nach einem Scan zeigt der Albumfilter neue Treffer an und behält den Tastaturfokus.
- Beim lokalen Docker-Update von 1.4.1 auf 1.4.2 blieben Sitzung, Favorit und Playlist erhalten. Nach dem Verschieben eines Titels wies der Server einen Löschversuch mit dem alten Stand zurück (HTTP 409). Die neue Reihenfolge blieb erhalten.
- Der Testcontainer lieferte die geprüfte APK nach Anmeldung aus und lehnte den Abruf ohne Anmeldung ab. Bibliothek, Teilabruf eines Streams und Abmeldung wurden geprüft. Alle vier Compose-Varianten bestanden die Konfigurationsprüfung.
- Android bestand in Debug und Release jeweils 141 Unit-Tests. Lint meldete in beiden Varianten keine Befunde. Die signierte `ORA-Music-1.4.2.apk` hat den Paketnamen `app.oramusic`, Versionscode 7 und dasselbe Signaturzertifikat wie 1.4.1. Größe 18598798 Bytes, SHA-256 `86a380de89bcb2809010b82fd1378886b6c0e60253b2cc7f5a089668bd099f0f`.

### Noch am Gerät zu prüfen

1. Die App über das Update-Banner von 1.4.1 auf 1.4.2 aktualisieren und die vorhandenen Downloads prüfen. Dieselbe Playlist in App und Browser öffnen. Im Browser den ersten Titel entfernen, dann in der App einen Eintrag verschieben. Die App soll die Änderung melden und die aktuelle Liste laden. Die Auswahl anschließend erneut treffen.
2. Eine teilweise heruntergeladene Playlist im Flugmodus öffnen. Beim Wiederverbinden prüfen, ob alle Titel wieder erscheinen. Schnell zwei Herzen umschalten und mit dem Webplayer vergleichen.
3. Das Handy drehen und prüfen, ob der gewählte Tab erhalten bleibt. Nach einem Streamingfehler in Android Auto den nächsten Titel wählen und bei aktivierter Wiedergabe prüfen, ob er startet.
4. Eine pausierte Wiedergabe mit einem angeschlossenen Server-Lautsprecher übernehmen. Erst „Fortsetzen“ darf hörbare Musik ausgeben.

## Version 1.5.0 vom 26.12.2026

### Automatisch geprüft

Server und Webplayer bestanden alle 148 Tests mit `pytest -W error`, darunter 30 Chromium-Tests.

- Die Browser-Sitzung endet auch auf dem Server 90 Tage nach der Anmeldung. Die Tests unterscheiden Web- und App-Sitzungen und prüfen Passwortvorgaben, Größenlimits für Anmeldedaten und Cache-Vorgaben für sensible Antworten. Grundlage sind die [OWASP-Empfehlungen zur Sitzungsverwaltung](https://cheatsheetseries.owasp.org/cheatsheets/Session_Management_Cheat_Sheet.html).
- Der Webplayer behält die gewählte Albenansicht. Die Tests prüfen unter anderem den Filter, die Großansicht beim Titelwechsel und das Abmelden mit laufender Wiedergabe. Anmeldung und Albenansicht wurden zusätzlich in zehn Fensterbreiten von 320 bis 1280 Pixeln geprüft.
- Beim lokalen Docker-Update von 1.4.2 blieben Browser- und App-Sitzung, Favorit und Playlist einschließlich eines doppelten Eintrags erhalten. Die Testdateien blieben bytegleich. Streaming und APK-Download erforderten eine Anmeldung. Alle vier Compose-Varianten bestanden die Konfigurationsprüfung.
- Android bestand in Debug und Release jeweils 158 Unit-Tests. Beide Lint-Berichte waren ohne Befund. Die signierte `ORA-Music-1.5.0.apk` hat den Paketnamen `app.oramusic`, Versionscode 8 und dasselbe Signaturzertifikat wie 1.4.2. Größe 18631742 Bytes, SHA-256 `c11cd64a3773b467526e1bf0475310db3ffb5563b0b65276f795401001be5713`.

Die Android-Ansichten wurden mit Platzhalterbildern gerendert und auch mit großer Schrift, bei 360 × 640 und im Querformat geprüft. Die Android-Tests decken unter anderem die Update-Metadaten, beschädigte Sitzungen und die Titelauswahl in Android Auto ab.

### Noch am Gerät zu prüfen

1. Auf einem NAS den Datenordner sichern und den Server aktualisieren. In der App das Update von 1.4.2 installieren. Vorhandene Downloads und Cover im Flugmodus prüfen.
2. Lange Titel und große Systemschrift mit TalkBack prüfen. Zwischen Mini-Player, Warteschlange und laufendem Titel wechseln.
3. Wiedergabe in Android Auto nach einem Netzwechsel sowie die Übergabe an einen angeschlossenen Server-Lautsprecher prüfen.

Die Sicherheitsprüfung umfasste Quellcode, Konfiguration und Funktionstests mit isolierten Testdaten. Ein externer Penetrationstest und eine vollständige Prüfung der Barrierefreiheit stehen aus.

## Version 2.0.0 vom 26.12.2026

### Server und Webplayer

Der lokale Gesamtlauf mit `python -m pytest -q -W error` hat 163 Tests bestanden. Darin enthalten sind 37 Tests in Chromium. `pip check`, Pyflakes, der JavaScript-Syntaxcheck, Actionlint und die Konfigurationsprüfung der vier Compose-Varianten liefen ohne Befund.

- Der Wechsel von der alten Datenbank übernimmt Listen und Favoriten ins Admin-Konto. Die Tests trennen Konten bei Favoriten, Playlists, Mixen, Statistik, Sitzungen und dem Fortsetzen der Wiedergabe. Das Zurücksetzen eines Passworts widerruft die bisherigen Sitzungen dieses Kontos.
- Sicherungen wurden erstellt, zurückgespielt und auf den Stand vor der Wiederherstellung zurückgesetzt. Eine beschädigte Sicherung ließ den aktuellen Stand unverändert. Die Tests prüfen auch die Aufbewahrungsgrenze.
- Der Testkatalog enthält zwei identische Titel, eine nicht lesbare Audiodatei und fehlende Cover. Nach dem Ändern der Metadaten und einem weiteren Scan blieben die Musikdateien bytegleich. Das Zurücksetzen stellte die ursprünglichen Angaben wieder her.
- Chromium prüfte unter anderem die Übernahme einer Warteschlange mit mehrfach enthaltenem Titel, gleichzeitige Audiowiedergabe beim Überblenden, Ausblenden und Pausieren mit simulierter Uhr sowie Wischgesten bei 360 Pixel Breite. Die neuen Ansichten wurden bis 320 Pixel geprüft.

### Android und Update von 1.5.0

- Debug und Release bestanden jeweils 202 lokale Tests ohne übersprungene Fälle. Dazu gehören drei Oberflächentests unter Robolectric. Beide Lint-Berichte waren ohne Befund. Die fünf instrumentierten Tests laufen vor der Image-Veröffentlichung im Android-15-Emulator auf GitHub.
- Die signierte App hat das Paket `app.oramusic`, Versionscode 9 und dasselbe Zertifikat wie 1.5.0. Größe 18746430 Bytes, SHA-256 `a338823862e9797afcbe22952666176154c7a04d52bb6489bfac45cbd9ee83f4`.
- Beim lokalen Docker-Update von 1.5.0 blieben Browser- und App-Sitzung, Favorit und die Reihenfolge der Playlist mit doppeltem Eintrag erhalten. Der Test prüfte auch den geschützten APK-Download, Teilabrufe der Musik, die automatische Sicherung und den Datenbankzustand.

### Praxistests

1. Auf dem eigenen NAS den vollständigen Datenordner sichern, Server aktualisieren und die App über 1.5.0 installieren. Im Flugmodus die bisherigen Downloads und Cover prüfen. Beim Netzwechsel einen unterbrochenen Download beobachten.
2. Dieselbe Liste abwechselnd auf Android und im Browser fortsetzen. Position und Reihenfolge mit wiederholtem Titel vergleichen. Ein zweites Konto verwenden und die Trennung der beiden Verläufe prüfen.
3. Über Kopfhörer und in Android Auto den Übergang innerhalb eines Albums und zwischen zwei Alben hören. Den Sleep-Timer bis zum Titelende, eine Unterbrechung durch einen Anruf und die Ausgabe über einen am Server angeschlossenen Lautsprecher prüfen.
