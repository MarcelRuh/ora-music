# ORA Music – Server-API (Vertrag zwischen Server und Android-App)

Basis: `http://<host>:8780` (intern, Container-Port 8780) bzw. `https://<domain>` hinter Nginx Proxy Manager.
Alle JSON-Antworten UTF-8, Feldnamen snake_case. Zeiten immer in Millisekunden (`*_ms`).
Fehler: HTTP-Status + `{"detail": "<deutscher Klartext>", "code": "<MASCHINEN_CODE>"}`.

## Authentifizierung
- `Authorization: Bearer <token>` für alle `/api/*`-Routen außer `/api/info`, `/api/auth/login`, `/api/auth/session`,
  `/api/covers/*` (nur mit gültiger `sig`, s. u.).
- Ohne/mit ungültigem Token → `401 {"detail":"Anmeldung erforderlich","code":"UNAUTHORIZED"}` + `WWW-Authenticate: Bearer`.
- App-Tokens enthalten 32 zufällige Bytes (URL-sicher) und liegen nur als SHA-256-Hash in der Datenbank. Sie gelten bis zur Abmeldung oder zum Widerruf.
- Anmeldung und Passwortwechsel akzeptieren bis zu 96 KiB JSON pro Anfrage. Bei Überschreitung antwortet ORA mit `413 REQUEST_TOO_LARGE`. Für neue Passwörter gelten 8 bis 4096 Zeichen, reine Leerzeichen sind ungültig.
- API- und Subsonic-Antworten erhalten standardmäßig `Cache-Control: no-store`. Explizite Cache-Regeln etwa für signierte Cover bleiben erhalten.
- Admin-Konto: Benutzername `ORA_ADMIN_USER` (Default `admin`); Passwort beim ersten Start aus `ORA_ADMIN_PASSWORD`
  (oder `ORA_ADMIN_PASSWORD_FILE`) als scrypt-Hash in die DB übernommen. Später reicht die DB; ist die Variable
  gesetzt und weicht ab, wird der Hash aktualisiert. Passwörter/Tokens NIE loggen. Uvicorn-Access-Log darf keine Query-`sig` loggen
  (Access-Log aus oder eigener Filter).
- Login-Bremse: nach 5 Fehlversuchen pro Client-IP 60 s Sperre → 429.
- **Browser-Sitzung (Web-Oberfläche):** `POST /api/auth/session` setzt das Cookie `ora_session` (HttpOnly, SameSite=Lax,
  90 Tage ab Anmeldung, auch serverseitig durchgesetzt, `Secure` bei HTTPS). Mit Cookie authentifizierte Anfragen außer GET/HEAD brauchen zusätzlich den Header
  `X-Ora-Web: 1`, sonst `403 CSRF_CHECK_FAILED`. Ein mitgeschickter Bearer-Token hat immer Vorrang vor dem Cookie.
- Passwort zurücksetzen: neuen Wert in `ORA_ADMIN_PASSWORD` setzen und Container neu erstellen. Nur ein *geänderter*
  Umgebungswert überschreibt das in der Oberfläche gesetzte Passwort und meldet alle Geräte ab.

| Methode | Pfad | Body | Antwort |
|---|---|---|---|
| GET | `/healthz` | – | `{"status":"ok"}` (ohne Auth, für Docker-Healthcheck) |
| GET | `/api/info` | – | `{"name":"ora-music","version":"2.0.0","server_speaker":{"available":bool,"reason":str\|null}}` |
| POST | `/api/auth/login` | `{"username","password","device_name"?}` | `{"token","username"}` · falsch → 401 `BAD_CREDENTIALS` |
| POST | `/api/auth/logout` | – | `204` (Token widerrufen) |
| GET | `/api/auth/me` | – | `{"username","role"}` |
| POST | `/api/auth/session` | `{"username","password","device_name"?}` | `{"username"}` + Cookie `ora_session` · falsch → 401 `BAD_CREDENTIALS` |
| POST | `/api/auth/password` | `{"current_password","new_password"}` (≥ 8 Zeichen) | `204`; aktuelle Sitzung bleibt, alle anderen werden abgemeldet · falsches Passwort → 403 `BAD_PASSWORD`, zu kurz → 422 |
| GET | `/api/auth/sessions` | – | `{"items":[{"id","kind":"app"\|"web","device_name","created_at","last_used","current":bool}]}` |
| DELETE | `/api/auth/sessions` | – | `204` (alle anderen Sitzungen abmelden) |
| DELETE | `/api/auth/sessions/{id}` | – | `204` · unbekannt → 404 (eigene Sitzung: Cookie wird gelöscht) |

### Konten und persönliche Wiedergabe ab 2.0.0

`GET /api/auth/me` liefert die Rolle `admin` oder `listener`. Ohne Rolleneintrag handelt es sich bei älteren Servern um das bisherige Einzelkonto. Die Berechtigung ergibt sich serverseitig aus der Sitzung. Die Weboberfläche sendet optional den URL-kodierten Kontonamen in `X-Ora-User`. Passt er nach einem Kontowechsel nicht zum Cookie, folgt 401. Favoriten, Playlists und Sitzungen sind kontogebunden. Track-Objekte enthalten zusätzlich `genre` und `added_at`.

| Methode | Pfad | Eingabe und Ergebnis |
|---|---|---|
| GET | `/api/home` | `{recent:Track[],newest:Track[],favorites:Track[],albums:Album[]}`, je bis zu 12 |
| POST | `/api/history` | `{track_id}` bei einem Wiedergabestart, Ergebnis `{ok:true}` |
| GET | `/api/stats?period=YYYY-MM` | Auch `YYYY`. `{period,plays,tracks,minutes,top:Track[]}` in UTC, Minuten aus den Titellängen |
| GET | `/api/mix` | `mode` aus `random`, `frequent`, `recent` oder `unplayed`, optional `year` und `genre`. Bis zu 100 Titel in `items` |
| GET / POST | `/api/mixes` | Eigene Regeln in `items`. Anlegen mit `{name,mode,year?,genre?}` liefert 201 und `{id}` |
| DELETE | `/api/mixes/{id}` | Eigene Regel entfernen |
| GET / PUT | `/api/handoff` | PUT nimmt `{track_ids,index,position_ms,device}` an. 1 bis 10.000 bekannte IDs, Index ab 0. GET liefert `{state:null}` oder dieses Objekt mit `updated_at` unter `state` |

### Nur für die Verwaltung

Hörerkonten erhalten 403 für diese Endpunkte sowie Server-Downloads, Scan-Auslösung, Server-Player, Einstellungen und Subsonic-Verwaltung. Bibliothek lesen, streamen, App-Update und eigene Kontofunktionen bleiben möglich.

| Methode | Pfad | Eingabe und Ergebnis |
|---|---|---|
| GET / POST | `/api/admin/users` | Hörerkonten mit `username,enabled` in `items`. Anlegen mit `{username,password}` |
| PATCH | `/api/admin/users/{name}` | `{enabled?,password?}`. Sperre oder Passwortwechsel widerruft bestehende Tokens |
| GET / POST | `/api/admin/backups` | Liste in `items` mit `id,bytes`. POST erstellt eine manuelle Kopie und liefert ihre ID |
| POST | `/api/admin/backups/{id}/restore` | `{"confirm":true}` erforderlich. Ergebnis enthält die ID der vorab erzeugten Sicherung |
| GET | `/api/admin/diagnostics` | `database,storage,errors,missing_covers,missing,duplicates` mit relativen Pfaden |
| PUT / DELETE | `/api/admin/tracks/{id}` | `{title,artist,album,genre?,year?,cover?}` mit optionalem Base64-Bild ohne URL-Präfix. DELETE stellt die Dateimetadaten wieder her. Ergebnis ist der Track |

### Web-Oberfläche
| Pfad | Inhalt |
|---|---|
| `/` | Web-Player und Verwaltung (Single-Page-App, Hash-Routen `#/alben`, `#/titel`, `#/suche/…`, `#/verwaltung` …) |
| `/admin` | `307` → `/#/verwaltung` |
| `/web/{datei}` | statische Dateien der Oberfläche (`app.js`, `app.css`, Icons) |

Alle Seiten werden mit strikter CSP ausgeliefert (`script-src 'self'`, keine Inline-Skripte/-Styles), dazu
`Referrer-Policy: no-referrer` und `X-Content-Type-Options: nosniff`.

## Bibliothek
Track-Objekt:
```json
{"id":"t_<hex>","title":"…","artist":"…","album":"…","album_id":"a_<hex>","album_artist":"…",
 "track_no":1,"disc_no":1,"year":2020,"duration_ms":215000,"format":"mp3|flac|ogg|m4a|opus|wav",
 "cover_url":"/api/covers/c_<hex>?sig=…" | null, "stream_url":"/api/tracks/t_<hex>/stream","favorite":false,
 "gain_db":-3.2 | null}
```
`favorite` = Titel ist als Favorit markiert (Herz).
`gain_db` = Verstärkung in dB für den Lautstärke-Ausgleich (Ziel `ORA_LOUDNESS_TARGET`, Default −14 LUFS; begrenzt auf
−20…+12 dB und so, dass die Spitze unter −1 dBFS bleibt). `null` = noch nicht gemessen. Clients
verrechnen den Wert selbst (Web: nur leiser machen; App: leiser per Lautstärke, lauter per LoudnessEnhancer bis +6 dB).
Album-Objekt: `{"id","title","artist","year","track_count","duration_ms","cover_url"}`.
IDs stabil = Hash des relativen Pfads (Track) bzw. von (album_artist, album) (Album). `cover_url`/`stream_url` sind relativ zur Basis-URL.

| Methode | Pfad | Antwort |
|---|---|---|
| GET | `/api/albums` | `{"items":[Album…]}` sortiert nach Interpret und Titel. Optional filtert `?artist=` auf Alben, die mindestens einen Titel dieses Interpreten enthalten. |
| GET | `/api/albums/{album_id}` | `{"album":Album,"tracks":[Track…]}` sortiert Disc, Tracknr., Titel |
| GET | `/api/artists` | `{"items":[{"name","album_count","track_count"}]}` |
| GET | `/api/tracks?limit=&offset=&artist=` | `{"items":[Track…],"total":n}` (Default limit 500; `artist` filtert exakt auf einen Interpreten) |
| GET | `/api/tracks/ids` | `{"track_ids":["t_…",…]}` mit allen IDs in der Reihenfolge von `/api/tracks` für die Wiedergabe der ganzen Bibliothek |
| POST | `/api/tracks/resolve` | `{"track_ids":["t_…",…]}` mit 1–500 gültigen Titel-IDs → `{"items":[Track…]}` in Anfragereihenfolge, einschließlich Duplikaten. Unbekannte IDs werden ausgelassen. |
| GET | `/api/tracks/{id}` | Track |
| GET | `/api/folders?path=` | Ordneransicht der lokalen Dateien: `{"path","name","parent","folders":[{"path","name","track_count","cover_url"}],"tracks":[Track…]}`. `path` ist relativ zum Musikordner mit `/` (leer = Musikordner selbst), `parent` ist `null` an der Wurzel. Unterordner alphabetisch, Titel nach Dateiname; `track_count` zählt alle Titel darunter. Unbekannter Ordner → 404, ungültiger Pfad (`..`, absolut, Steuerzeichen) → 422 |
| GET | `/api/search?q=` | `{"tracks":[…max 100],"albums":[…max 50],"artists":[…max 50]}` (alle Suchwörter in beliebiger Reihenfolge über Titel, Interpret und Album verteilt, auch als Teilwörter, unabhängig von Großschreibung. Akzente können weggelassen werden. Explizite Umlaute bleiben unterscheidbar. Exakte Titel und Titelanfänge zuerst.) |
| GET | `/api/tracks/{id}/stream` | Datei, korrekter `Content-Type` (audio/mpeg, audio/flac …), `Accept-Ranges: bytes`, **HTTP Range → 206** mit `Content-Range`; ungültiger Range → 416 |
| GET | `/api/tracks/{id}/stream?bitrate=128` | **Datensparmodus:** MP3 mit fester Bitrate (64/96/128/160/192/256/320, Zwischenwerte werden abgerundet). `Content-Length` = Dauer × Bitrate, Range-Anfragen werden auf eine Zeitposition umgerechnet (spulbar), Header `X-Ora-Transcoded: mp3;128`. Ist die Datei schon ein MP3 mit höchstens dieser Bitrate, kommt das Original. Mehr als `ORA_TRANSCODE_JOBS` (Default 4) gleichzeitige Umwandlungen → 503 |
| GET | `/api/covers/{id}?sig=` | JPEG, PNG oder WebP mit `Cache-Control: private, max-age=86400`. `sig` entspricht den ersten 32 Hex-Zeichen von HMAC-SHA256(secret, id). Alternativ Bearer. Fehlt beides → 401 |
| POST | `/api/library/rescan` | `{"added","updated","removed","total","duration_ms"}` (synchron; parallele Scans serialisieren) |
| GET | `/api/library/status` | `{"total_tracks","total_albums","last_scan_at"(ISO),"scanning":bool,"music_dir_readable":bool,"watching":bool,"changed_at"(ISO\|null),"loudness":{"enabled","analyzed","pending","analyzing"}}` – `watching` = Live-Erkennung aktiv, `changed_at` = letzte Änderung der Bibliothek (Clients laden damit nach), `loudness` = Stand der Lautheitsmessung |

Scan: rekursiv `ORA_MUSIC_DIR` (Default `/music`; nur für Downloads beschreibbar nötig), Endungen .mp3 .flac (Pflicht) + .ogg .opus .m4a .wav.
Inkrementell (mtime+size). Beim Start, per `/rescan` und **live**: Linux-inotify überwacht den Musikordner rekursiv (`ORA_WATCH`, Default `on`); nach einer Änderung wird gescannt, sobald 2 s Ruhe ist (spätestens nach 20 s). `.part`- und andere Fremddateien lösen nichts aus. Zusätzlich als Rückfall alle `ORA_SCAN_INTERVAL` Sekunden (Default 120, 0 = aus).
Fehlende Tags: Dateiname `"<Interpret> - <Titel>"`, `"01 - <Titel>"`, `"01. <Titel>"`, `"01 <Titel>"`; Album = Name des Elternordners,
Interpret = Großelternordner (bei `Interpret/Album/Datei`) – sonst „Unbekannter Interpret“ / „Unbekanntes Album“.
Der Scan liest eingebettete Bilder aus ID3 APIC, FLAC Picture, MP4 covr und den Ogg-/Opus-Kommentaren `METADATA_BLOCK_PICTURE` und `COVERART`. Als Ersatz dienen ein Bild mit dem Namen der Audiodatei ohne Endung oder ein gemeinsames Bild namens `cover`, `folder` oder `front`. Unterstützte Endungen sind `.jpg`, `.jpeg`, `.png` und `.webp` (maximal 16 MiB). Titel ohne eigenes Bild übernehmen das Albumcover, wenn das Album genau ein unterschiedliches Bild enthält. Enthält es mehrere, bleibt `cover_url` bei diesen Titeln leer.

Die Bild-ID `c_<SHA-256 des Bildes>` ändert sich bei einem neuen Bild. Clients übernehmen die vollständige `cover_url` aus dem jeweiligen Objekt. Identische Bilder teilen sich eine URL. Der Cache liegt in `ORA_DATA_DIR/covers/`. Alte Links mit Album-ID bleiben gültig. Subsonic liefert die Bild-ID des Titels in `coverArt`.
Lautheit: vorhandene ReplayGain-Tags (ID3 TXXX, Vorbis, MP4) werden übernommen, sonst misst der Server im Hintergrund
mit ffmpeg (EBU R128, ein Titel nach dem anderen, niedrige Priorität). `ORA_LOUDNESS=off` schaltet die Messung ab (schon gemessene Werte bleiben); den Ausgleich selbst schaltet jedes Gerät für sich ab.

## Favoriten und Playlists
Einträge verweisen auf Track-IDs. Ist eine Datei vorübergehend weg (oder umbenannt/verschoben → neue ID), wird der
Eintrag nur ausgeblendet; er erscheint wieder, sobald der Titel unter demselben Pfad zurück ist.

Playlist-Objekt: `{"id":"p_<16 hex>","name","track_count","duration_ms","cover_url"|null,"created_at","updated_at"}`
(`track_count`/`duration_ms` zählen nur vorhandene Titel; Cover = erster Titel mit Cover).

| Methode | Pfad | Body | Antwort |
|---|---|---|---|
| GET | `/api/favorites` | – | `{"items":[Track…]}` zuletzt markierte zuerst |
| PUT | `/api/favorites/{track_id}` | – | `{"track_id","favorite":true}`; unbekannter Titel → 404 `TRACK_NOT_FOUND` |
| DELETE | `/api/favorites/{track_id}` | – | `{"track_id","favorite":false}` (idempotent) |
| GET | `/api/playlists` | – | `{"items":[Playlist…]}` nach Name |
| POST | `/api/playlists` | `{"name","track_ids":[…]?}` | 201 Playlist |
| GET | `/api/playlists/{id}` | – | `{"playlist":Playlist,"tracks":[Track + "position"…]}` |
| PATCH | `/api/playlists/{id}` | `{"name"}` | Playlist |
| DELETE | `/api/playlists/{id}` | – | 204 |
| POST | `/api/playlists/{id}/tracks` | `{"track_ids":[…]}` | Playlist (hängt hinten an, doppelte erlaubt) |
| DELETE | `/api/playlists/{id}/tracks/{position}` | – | Playlist (entfernt den Eintrag an dieser `position`) |
| POST | `/api/playlists/{id}/move` | `{"from_position","to_position"}` | Playlist |

`position` ist die gespeicherte Position (0-basiert, inkl. ausgeblendeter Einträge) und wird nach jeder Änderung neu
durchnummeriert – Clients laden die Playlist danach neu. Beim Umbenennen, Anhängen, Entfernen und Verschieben können sie
`expected_updated_at` als Query-Parameter mit dem unveränderten, URL-kodierten Wert von `playlist.updated_at`
mitsenden. Bei einer zwischenzeitlichen Änderung bleibt die Playlist unverändert (409 `PLAYLIST_CHANGED`).
Dann die aktuelle Liste anzeigen und die Auswahl erneut treffen lassen.

Name 1–100 Zeichen (Leerraum wird zusammengefasst) sonst 422
`INVALID_NAME`; höchstens 10 000 Titel je Playlist (422 `PLAYLIST_FULL`); ungültige Track-ID → 422 `INVALID_TRACK`.

## Server-Lautsprecher (Wiedergabe auf dem Server)
Läuft im Server-Prozess (mpv als Kindprozess, JSON-IPC), unabhängig von der App. Ausgabe: `ORA_AUDIO_DEVICE`
(z. B. `alsa/plughw:CARD=PCH,DEV=0`, Default `auto`). Verfügbar nur, wenn `ORA_SERVER_SPEAKER` ≠ `off` und ein
ALSA-Wiedergabegerät existiert (`/dev/snd/pcmC*D*p`). Sonst `available:false` + `reason` (deutsch, z. B. „Keine Soundkarte im Container (/dev/snd nicht freigegeben)“).

PlayerState:
```json
{"available":true,"reason":null,"state":"playing|paused|stopped","track":Track|null,
 "position_ms":12345,"duration_ms":215000,"volume":70,"queue":["t_…"],"queue_version":"…","index":0,
 "shuffle":false,"repeat":"off|all|one","updated_at":"ISO"}
```
| Methode | Pfad | Body | Antwort |
|---|---|---|---|
| GET | `/api/player?known_queue=…` | – | PlayerState (immer 200). Bei passender optionaler `queue_version` entfällt das Feld `queue`. |
| POST | `/api/player/play` | `{"track_ids":[…],"start_index":0,"position_ms":0,"keep_order":false,"allow_missing":false,"start_paused":false,"expected_queue_version":null}` | PlayerState (`keep_order:true` = Liste ist schon in Abspielreihenfolge, wird bei Zufall nicht neu gemischt) |
| POST | `/api/player/pause` · `/resume` · `/toggle` · `/next` · `/previous` · `/stop` | – | PlayerState |
| POST | `/api/player/clear?expected_queue_version=…` | – | PlayerState (stoppt und leert die gespeicherte Warteschlange) |
| POST | `/api/player/seek` | `{"position_ms":n}` | PlayerState |
| POST | `/api/player/volume` | `{"volume":0..100}` | PlayerState |
| POST | `/api/player/mode` | `{"shuffle":bool?,"repeat":"off"\|"all"\|"one"?}` | PlayerState (geht auch ohne Lautsprecher) |

Mit `start_paused:true` lädt der Server den Titel an der gewünschten Position und wartet auf „Fortsetzen“.
`/stop` erhält die Liste. Beim Bearbeiten einer Warteschlange kann der Client die zuletzt empfangene
`queue_version` als `expected_queue_version` an `/play` übergeben. Für `/clear` ist diese Angabe erforderlich.
Bei abweichender Version antwortet der Server mit 409 `QUEUE_CHANGED`. Der Client sollte die aktuelle
Warteschlange laden und die Änderung erneut bestätigen lassen.

Für regelmäßige Statusabfragen kann der Client die zuletzt empfangene `queue_version` als `known_queue` senden. Fehlt dann `queue`, bleibt die gespeicherte Liste gültig. Ein leeres Array ersetzt die alte Liste. Ohne Parameter kommt immer die vollständige Warteschlange.

Mit `allow_missing:true` bleiben gültige Titel-IDs auch bei vorübergehend fehlenden Dateien in der Liste. Die Wiedergabe sucht ab der Startposition den nächsten verfügbaren Titel und setzt bei einem Wechsel die Position auf null. Ohne spielbaren Titel bleibt die alte Liste erhalten (404). Standardmäßig wird beim Start die gesamte Liste geprüft. Bei späteren Titelwechseln überspringt der Server verschwundene Dateien in beiden Richtungen.

Nicht verfügbar → 503 `SPEAKER_UNAVAILABLE`. Ende der Queue → `stopped` (bei `repeat:"all"` weiter mit dem ersten Titel,
bei `"one"` wird der Titel wiederholt; `next` geht auch dann zum nächsten). `previous` bei Position > 3 s = an Titelanfang.
Zufall: `queue` steht in Abspielreihenfolge (aktueller Titel zuerst, Rest gemischt); beim Ausschalten wird die
ursprüngliche Reihenfolge wiederhergestellt. Lautstärke, Queue, Index, Zufall und Wiederholen werden in der DB
gespeichert (nach Neustart: Zustand `stopped`, Queue erhalten).

## Downloads (YouTube → Musikordner)
yt-dlp + ffmpeg im Server, ein Auftrag gleichzeitig, Warteschlange im Speicher (nach Neustart leer).

| Methode | Pfad | Body | Antwort |
|---|---|---|---|
| GET | `/api/downloads` | – | `{"available","version","writable","music_dir","folders":["Remix1","Remix1/YouTube",…],"jobs":[Job…]}` (neueste zuerst) |
| POST | `/api/downloads` | `{"url","folder":"Remix1/YouTube","format":"original"\|"m4a"\|"mp3","playlist":bool\|null,"subfolder":true}` | `201` Job |
| DELETE | `/api/downloads` | – | `204` (fertige, fehlgeschlagene und abgebrochene Aufträge entfernen) |
| DELETE | `/api/downloads/{id}` | – | laufend/wartend → Job mit `canceling`/`canceled`; erledigt → `204` (entfernt) · unbekannt → 404 |

`playlist`: `null` = nur bei reinen Playlist-Links; bei `watch?v=…&list=…` entscheidet der Wert; `/playlist?list=` ist immer eine Playlist.
Job: `{"id":"d_…","url","folder","format","playlist","subfolder","status":"queued|running|canceling|done|failed|canceled","title","playlist_title","progress":0..1,"item","items","files","skipped","last_file","error","created_at","finished_at"}`.
Nach jedem Auftrag mit neuen Dateien wird die Bibliothek eingelesen.

Fehler: 503 `DOWNLOADER_MISSING` (kein yt-dlp) · 409 `MUSIC_DIR_READONLY` · 422 `INVALID_URL` / `UNSUPPORTED_URL` (nur youtube.com, music.youtube.com, youtu.be) / `INVALID_FOLDER` (`..`, absolut, > 8 Ebenen, außerhalb) / `INVALID_FORMAT` · 429 `TOO_MANY_DOWNLOADS` (> 50 offen) · 401 ohne Anmeldung.
Umgebung: `ORA_DOWNLOAD_UMASK` (Default `022`), `ORA_MUSIC_CHOWN` (Default `false`, nur bei Start als root).

## Android-App (Updates über den Server)
| Methode | Pfad | Antwort |
|---|---|---|
| GET | `/api/app/latest` | `{"version_code":9,"version_name":"2.0.0","size":18746430,"sha256":"…"}` |
| GET | `/api/app/apk` | APK (`application/vnd.android.package-archive`, Dateiname `ORA-Music-<version>.apk`, `Cache-Control: no-store`) |

Beide nur mit Anmeldung (Bearer-Token oder Cookie der Web-Oberfläche), sonst 401. Die App vergleicht `version_code` mit ihrer eigenen Version und prüft nach dem Laden Größe und `sha256`. Ab 1.5.0 akzeptiert sie Updates bis 512 MiB und prüft vor der Installation Paketname, Versionscode und verfügbare Signaturzertifikate.

Quelle: `ora-music.apk` + `release.json` in `ORA_APK_DIR` (Default: `server/apk/` im Image, siehe `server/apk/README.md`). Neue Dateien werden ohne Neustart erkannt. Fehler: 404 `NO_APP_RELEASE`, wenn keine APK da ist, `release.json` fehlt oder ungültig ist oder die Prüfsumme nicht passt.

## Einstellungen
| GET | `/api/settings` | `{"server_volume":70,"scan_interval":120,"normalize":true, …}` – `normalize` = Lautstärke-Ausgleich am Server-Lautsprecher (ab dem nächsten Titel) |
| PUT | `/api/settings` | Teil-Objekt → komplettes Objekt (persistiert in SQLite) |

## Subsonic (iPhone, CarPlay)
Eine Subsonic-/OpenSubsonic-kompatible Schnittstelle (API 1.16.1) unter `/rest/<funktion>` bzw. `/rest/<funktion>.view`
für Apps wie Amperfy. Standardmäßig **aus**; `ORA_SUBSONIC=off` sperrt sie ganz.

Verwaltung (Anmeldung wie üblich):
| Methode | Pfad | Body | Antwort |
|---|---|---|---|
| GET | `/api/subsonic` | – | `{"available":bool,"enabled":bool,"username":"admin","password":"…","path":"/rest"}` |
| PUT | `/api/subsonic` | `{"enabled":bool}` | wie GET; einschalten bei `ORA_SUBSONIC=off` → 409 `SUBSONIC_UNAVAILABLE` |
| POST | `/api/subsonic/password` | – | wie GET mit neuem Passwort (alte Subsonic-Anmeldungen werden ungültig) |

- Anmeldung: Benutzer = `ORA_ADMIN_USER`, Passwort = **eigenes, zufälliges Subsonic-Passwort** (nicht das Admin-Passwort),
  per Token `t=md5(passwort+s)` + `s=<salt>` oder `p=` / `p=enc:<hex>`. Fehlversuche zählen in dieselbe Login-Sperre.
- Antworten als XML (Standard) oder JSON (`f=json`), POST mit Formular (`formPost`).
- Unterstützt: ping, getLicense, getMusicFolders, getUser(s), getScanStatus, startScan, getIndexes, getArtists, getArtist,
  getMusicDirectory, getAlbum, getSong, getAlbumList(2), getRandomSongs, getGenres, getSongsByGenre, search(2/3),
  getStarred(2), star, unstar, setRating, getPlaylists, getPlaylist, create/update/deletePlaylist, scrobble,
  getNowPlaying, getPlayQueue, savePlayQueue, stream, download, getCoverArt, getAvatar, getBookmarks, getLyrics(BySongId),
  getArtistInfo(2), getAlbumInfo(2), getSimilarSongs, getOpenSubsonicExtensions.
- Favoriten (`star`) und Playlists sind dieselben wie in App und Web-Player. Ordner erscheinen über getIndexes/getMusicDirectory.
- `stream`: `maxBitRate` und `format=mp3` wandeln um (wie `?bitrate=`), `timeOffset` startet mitten im Titel
  (Erweiterung `transcodeOffset`), `format=raw` liefert immer das Original. Titel tragen `replayGain` (trackGain/albumGain,
  Bezug −18 LUFS wie ReplayGain 2.0).

## Proxy
Uvicorn mit `--proxy-headers --forwarded-allow-ips="$ORA_TRUSTED_PROXIES"` (Default leer = keinem Proxy vertrauen).
Keine absoluten URLs in Antworten.
