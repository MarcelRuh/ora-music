# ora-music – Server-API (Vertrag zwischen Server und Android-App)

Basis: `http://<host>:8780` (intern, Container-Port 8780) bzw. `https://<domain>` hinter Nginx Proxy Manager.
Alle JSON-Antworten UTF-8, Feldnamen snake_case. Zeiten immer in Millisekunden (`*_ms`).
Fehler: HTTP-Status + `{"detail": "<deutscher Klartext>", "code": "<MASCHINEN_CODE>"}`.

## Authentifizierung
- `Authorization: Bearer <token>` für alle `/api/*`-Routen außer: `/api/info`, `/api/auth/login`, `/api/spotify/callback`,
  `/api/covers/*` (nur mit gültiger `sig`, s. u.).
- Ohne/mit ungültigem Token → `401 {"detail":"Anmeldung erforderlich","code":"UNAUTHORIZED"}` + `WWW-Authenticate: Bearer`.
- Token: 32 Byte zufällig (urlsafe), in der DB nur als SHA-256-Hash gespeichert, gültig bis Logout (kein Ablauf nötig).
- Admin-Konto: Benutzername `ORA_ADMIN_USER` (Default `admin`); Passwort beim ersten Start aus `ORA_ADMIN_PASSWORD`
  (oder `ORA_ADMIN_PASSWORD_FILE`) als scrypt/argon2-Hash in die DB übernommen. Später reicht die DB; ist die Variable
  gesetzt und weicht ab, wird der Hash aktualisiert. Passwörter/Tokens NIE loggen. Uvicorn-Access-Log darf keine Query-`sig` loggen
  (Access-Log aus oder eigener Filter).
- Login-Bremse: nach 5 Fehlversuchen pro Client-IP 60 s Sperre → 429.
- **Browser-Sitzung (Web-Oberfläche):** `POST /api/auth/session` setzt das Cookie `ora_session` (HttpOnly, SameSite=Lax,
  90 Tage, `Secure` bei https). Mit Cookie authentifizierte Anfragen außer GET/HEAD brauchen zusätzlich den Header
  `X-Ora-Web: 1`, sonst `403 CSRF_CHECK_FAILED`. Ein mitgeschickter Bearer-Token hat immer Vorrang vor dem Cookie.
- Passwort zurücksetzen: neuen Wert in `ORA_ADMIN_PASSWORD` setzen und Container neu starten – nur ein *geänderter*
  Umgebungswert überschreibt das in der Oberfläche gesetzte Passwort und meldet alle Geräte ab.

| Methode | Pfad | Body | Antwort |
|---|---|---|---|
| GET | `/healthz` | – | `{"status":"ok"}` (ohne Auth, für Docker-Healthcheck) |
| GET | `/api/info` | – | `{"name":"ora-music","version":"1.0.0","server_speaker":{"available":bool,"reason":str\|null},"spotify":{"configured":bool}}` |
| POST | `/api/auth/login` | `{"username","password","device_name"?}` | `{"token","username"}` · falsch → 401 `BAD_CREDENTIALS` |
| POST | `/api/auth/logout` | – | `204` (Token widerrufen) |
| GET | `/api/auth/me` | – | `{"username"}` |
| POST | `/api/auth/session` | `{"username","password","device_name"?}` | `{"username"}` + Cookie `ora_session` · falsch → 401 `BAD_CREDENTIALS` |
| POST | `/api/auth/password` | `{"current_password","new_password"}` (≥ 8 Zeichen) | `204`; aktuelle Sitzung bleibt, alle anderen werden abgemeldet · falsches Passwort → 403 `BAD_PASSWORD`, zu kurz → 422 |
| GET | `/api/auth/sessions` | – | `{"items":[{"id","kind":"app"\|"web","device_name","created_at","last_used","current":bool}]}` |
| DELETE | `/api/auth/sessions` | – | `204` (alle anderen Sitzungen abmelden) |
| DELETE | `/api/auth/sessions/{id}` | – | `204` · unbekannt → 404 (eigene Sitzung: Cookie wird gelöscht) |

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
 "cover_url":"/api/covers/a_<hex>?sig=…" | null, "stream_url":"/api/tracks/t_<hex>/stream"}
```
Album-Objekt: `{"id","title","artist","year","track_count","duration_ms","cover_url"}`.
IDs stabil = Hash des relativen Pfads (Track) bzw. von (album_artist, album) (Album). `cover_url`/`stream_url` sind relativ zur Basis-URL.

| Methode | Pfad | Antwort |
|---|---|---|
| GET | `/api/albums` | `{"items":[Album…]}` sortiert nach Interpret, Titel |
| GET | `/api/albums/{album_id}` | `{"album":Album,"tracks":[Track…]}` sortiert Disc, Tracknr., Titel |
| GET | `/api/artists` | `{"items":[{"name","album_count","track_count"}]}` |
| GET | `/api/tracks?limit=&offset=&artist=` | `{"items":[Track…],"total":n}` (Default limit 500; `artist` filtert exakt auf einen Interpreten) |
| GET | `/api/tracks/{id}` | Track |
| GET | `/api/folders?path=` | Ordneransicht der lokalen Dateien: `{"path","name","parent","folders":[{"path","name","track_count","cover_url"}],"tracks":[Track…]}`. `path` ist relativ zum Musikordner mit `/` (leer = Musikordner selbst), `parent` ist `null` an der Wurzel. Unterordner alphabetisch, Titel nach Dateiname; `track_count` zählt alle Titel darunter. Unbekannter Ordner → 404, ungültiger Pfad (`..`, absolut, Steuerzeichen) → 422 |
| GET | `/api/search?q=` | `{"tracks":[…max 100],"albums":[…max 50],"artists":[…max 50]}` (case-insensitiv, Teilstring in Titel/Interpret/Album) |
| GET | `/api/tracks/{id}/stream` | Datei, korrekter `Content-Type` (audio/mpeg, audio/flac …), `Accept-Ranges: bytes`, **HTTP Range → 206** mit `Content-Range`; ungültiger Range → 416 |
| GET | `/api/covers/{album_id}?sig=` | Bild (jpeg/png), `Cache-Control: private, max-age=86400`; `sig` = HMAC-SHA256(secret, album_id) hex, erste 32 Zeichen. Alternativ Bearer. Fehlt beides → 401 |
| POST | `/api/library/rescan` | `{"added","updated","removed","total","duration_ms"}` (synchron; parallele Scans serialisieren) |
| GET | `/api/library/status` | `{"total_tracks","total_albums","last_scan_at"(ISO),"scanning":bool,"music_dir_readable":bool}` |

Scan: rekursiv `ORA_MUSIC_DIR` (Default `/music`, read-only), Endungen .mp3 .flac (Pflicht) + .ogg .opus .m4a .wav.
Inkrementell (mtime+size). Beim Start, dann alle `ORA_SCAN_INTERVAL` Sekunden (Default 120, 0 = aus) und per `/rescan`.
Fehlende Tags: Dateiname `"<Interpret> - <Titel>"`, `"01 - <Titel>"`, `"01. <Titel>"`, `"01 <Titel>"`; Album = Name des Elternordners,
Interpret = Großelternordner (bei `Interpret/Album/Datei`) – sonst „Unbekannter Interpret“ / „Unbekanntes Album“.
Cover: eingebettet (ID3 APIC, FLAC-Picture, MP4 covr) sonst `cover.jpg|folder.jpg|front.jpg|cover.png|folder.png` im Ordner;
zwischengespeichert in `ORA_DATA_DIR/covers/`.

## Server-Lautsprecher (Wiedergabe auf dem Server)
Läuft im Server-Prozess (mpv als Kindprozess, JSON-IPC), unabhängig von der App. Ausgabe: `ORA_AUDIO_DEVICE`
(z. B. `alsa/plughw:CARD=PCH,DEV=0`, Default `auto`). Verfügbar nur, wenn `ORA_SERVER_SPEAKER` ≠ `off` und ein
ALSA-Wiedergabegerät existiert (`/dev/snd/pcmC*D*p`). Sonst `available:false` + `reason` (deutsch, z. B. „Keine Soundkarte im Container (/dev/snd nicht freigegeben)“).

PlayerState:
```json
{"available":true,"reason":null,"state":"playing|paused|stopped","track":Track|null,
 "position_ms":12345,"duration_ms":215000,"volume":70,"queue":["t_…"],"index":0,"updated_at":"ISO"}
```
| Methode | Pfad | Body | Antwort |
|---|---|---|---|
| GET | `/api/player` | – | PlayerState (immer 200, auch wenn nicht verfügbar) |
| POST | `/api/player/play` | `{"track_ids":[…],"start_index":0,"position_ms":0}` | PlayerState |
| POST | `/api/player/pause` · `/resume` · `/toggle` · `/next` · `/previous` · `/stop` | – | PlayerState |
| POST | `/api/player/seek` | `{"position_ms":n}` | PlayerState |
| POST | `/api/player/volume` | `{"volume":0..100}` | PlayerState |
Nicht verfügbar → 503 `SPEAKER_UNAVAILABLE`. Ende der Queue → `stopped`. `previous` bei Position > 3 s = an Titelanfang.
Lautstärke, Queue, Index werden in der DB gespeichert (nach Neustart: Zustand `stopped`, Queue erhalten).

## Einstellungen
| GET | `/api/settings` | `{"server_volume":70,"scan_interval":120, …}` |
| PUT | `/api/settings` | Teil-Objekt → komplettes Objekt (persistiert in SQLite) |

## Spotify (offizielle Web API + Web Playback SDK, Authorization Code + PKCE)
Konfiguration: `ORA_SPOTIFY_CLIENT_ID` (kein Secret nötig), `ORA_PUBLIC_URL` (z. B. `https://music.example.de`).
Redirect-URI = `ORA_PUBLIC_URL + "/api/spotify/callback"` (muss exakt im Spotify-Dashboard eingetragen sein).
Scopes: `user-read-playback-state user-modify-playback-state user-read-currently-playing streaming user-read-email user-read-private playlist-read-private playlist-read-collaborative`.
Verbindungen von vor dem Update haben `streaming` noch nicht → `status.needs_reconnect:true`, einmal neu verbinden.
Tokens (access/refresh) nur in der DB, nie im Log.

| Methode | Pfad | Antwort |
|---|---|---|
| GET | `/api/spotify/status` | `{"configured":bool,"connected":bool,"streaming":bool,"needs_reconnect":bool,"redirect_uri":str\|null,"account":{"display_name","product"}\|null,"next_step":str\|null}` |
| GET | `/api/spotify/token` | `{"access_token","expires_in"}` für das Web Playback SDK im Browser (`Cache-Control: no-store`, wird bei Bedarf erneuert); 409 `SPOTIFY_RECONNECT_REQUIRED` ohne Scope `streaming` |
| GET | `/api/spotify/search?q=&type=all\|track\|album\|artist\|playlist&offset=` | `{"tracks":[Track],"albums":[Album],"artists":[Artist],"playlists":[Playlist],"next_offset":{"tracks":int\|null,…}}` – je Seite höchstens 10 (Development Mode), `offset` ≤ 1000 |
| GET | `/api/spotify/new?offset=` | Neuerscheinungen `{"items":[Album],"next_offset"}` (Suche mit `tag:new`, der Browse-Endpunkt fehlt im Development Mode) |
| GET | `/api/spotify/album/{id}` | `Album` + `release_date`, `tracks:[Track]` (bis 500 Titel) |
| GET | `/api/spotify/artist/{id}` | `Artist` + `tracks:[Track]` (beliebte Titel über die Suche), `albums:[Album]`, `albums_next_offset` |
| GET | `/api/spotify/artist/{id}/albums?offset=` | `{"items":[Album],"next_offset"}` |
| GET | `/api/spotify/playlist/{id}` | `Playlist` + `readable:bool`, `tracks:[Track]\|null`, `next_offset`. Fremde Playlists liefert Spotify im Development Mode ohne Titel → `readable:false` (Abspielen per `context_uri` geht trotzdem) |
| GET | `/api/spotify/playlist/{id}/items?offset=` | `{"items":[Track],"next_offset"}` |
| GET | `/api/spotify/library/tracks?offset=` · `/library/albums?offset=` | Lieblingssongs bzw. gespeicherte Alben `{"items","total","next_offset"}` |
| GET | `/api/spotify/library/artists?after=` | gefolgte Künstler `{"items":[Artist],"total","next_after"}` |
| GET | `/api/spotify/library/contains?uris=a,b` | `{"spotify:track:…":bool,…}` (gespeichert/gefolgt?) |
| PUT · DELETE | `/api/spotify/library` | Body `{"uris":[…]}` (max. 40; Titel, Alben, Playlists, Künstler) → 204: speichern/folgen bzw. entfernen |
| GET | `/api/spotify/recent` | `{"items":[Track]}` zuletzt gehört (ohne Doppelte) |
| GET | `/api/spotify/top?type=tracks\|artists&range=short_term\|medium_term\|long_term` | `{"items":[Track]\|[Artist]}` (max. 20) |
| POST | `/api/spotify/queue` | Body `{"uri","device_id"?}` → 204 (Titel in die Spotify-Warteschlange) |
| GET | `/api/spotify/playlists?offset=` | `{"items":[Playlist],"next_offset"}` (eigene und gefolgte, je 50) |
| POST | `/api/spotify/play` | Body `{"device_id"?, "context_uri"?, "uris"?, "offset"?, "offset_uri"?}` → 204. `context_uri` = `spotify:album:…`/`spotify:playlist:…`/`spotify:artist:…`, `uris` = Titel-URIs (max. 100), Start per Position `offset` oder Titel `offset_uri`; ungültige URIs → 422 |
| POST | `/api/spotify/login` | `{"authorize_url":"https://accounts.spotify.com/authorize?…"}` (state+verifier serverseitig, 10 min gültig) |
| GET | `/api/spotify/callback?code&state` | HTML-Seite (deutsch) „Spotify verbunden – zurück zur App“ mit Link `ora-music://spotify` |
| POST | `/api/spotify/logout` | 204 |
| GET | `/api/spotify/devices` | `{"items":[{"id","name","type","is_active","volume_percent","is_restricted"}],"next_step":str\|null}` |
| GET | `/api/spotify/playback` | `{"active":bool,"device":{"id","name","type"}\|null,"is_playing":bool,"track":{"name","artists","album","image_url"}\|null,"progress_ms","duration_ms","next_step":str\|null}` |
| POST | `/api/spotify/transfer` | Body `{"device_id","play":true}` → 204 |
| POST | `/api/spotify/toggle` · `/next` · `/previous` | 204 |
Objekte: `Track` = `{"uri","id","name","artists","artist_refs":[{"id","name"}],"album","album_id","image_url","duration_ms","explicit"}`,
`Album` = `{"uri","id","name","artists","artist_refs","image_url","year","total","album_type"}`, `Artist` = `{"uri","id","name","image_url","genres"}`,
`Playlist` = `{"uri","id","name","owner","image_url","total","description"}`.

Fehlerabbildung → 4xx mit `code`: `SPOTIFY_NOT_CONFIGURED`, `SPOTIFY_NOT_CONNECTED` (409 – nie 401, damit die App nicht von ora-music abmeldet), `PREMIUM_REQUIRED` (403 der Web API),
`NO_ACTIVE_DEVICE` (404), `USER_NOT_ALLOWLISTED` (403 dev mode), `SPOTIFY_RATE_LIMITED` (429); `detail` = nächster Schritt auf Deutsch.

## Proxy
Uvicorn mit `--proxy-headers --forwarded-allow-ips="$ORA_TRUSTED_PROXIES"` (Default leer = keinem Proxy vertrauen).
Keine absoluten URLs in Antworten außer Spotify-Redirect (aus `ORA_PUBLIC_URL`).
