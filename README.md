# ora-music

Eigene Musikbibliothek (MP3/FLAC) auf dem Heimserver: abspielen über die **Server-Lautsprecher**, unterwegs streamen auf das **Handy** und in **Android Auto**. Spotify läuft über das offizielle Web Playback SDK **direkt in der Web-Oberfläche und direkt in der Android-App** – ohne Spotify-App auf dem Gerät. Lokale Musik und Spotify also in einer Anwendung.

| Teil | Ort |
|---|---|
| Server (FastAPI, SQLite, mpv) | `server/`, fertiges Image `ghcr.io/marcelruh/ora-music` (amd64/arm64) oder lokal gebaut `ora-music-server:1.0.0` |
| Android-App (Kotlin, Compose, Media3) | `android/`, Debug-APK `android/app/build/outputs/apk/debug/app-debug.apk` |
| Compose / ZimaOS | `compose.yaml`, `compose.audio.yaml`, `zimaos/ora-music.compose.yaml`, `.env.example` |
| Ausführliche Anleitung + Abnahme | [`docs/ANLEITUNG.md`](docs/ANLEITUNG.md), [`docs/ABNAHME.md`](docs/ABNAHME.md), [`server/tests/ABNAHME.md`](server/tests/ABNAHME.md) |
| Web-Oberfläche (Web-Player + Verwaltung) | im Server enthalten: `http://<host>:8780/`, Verwaltung unter `/admin` |
| API | [`API.md`](API.md) |

## 1. Installation (Docker Compose)

```sh
cp .env.example .env            # Pfade, ORA_ADMIN_PASSWORD, ORA_TRUSTED_PROXIES, ORA_PUBLIC_URL anpassen
sudo install -d -o 1000 -g 1000 /DATA/AppData/ora-music   # Datenordner = ORA_DATA_HOST_DIR
sudo docker build -t ora-music-server:1.0.0 ./server
sudo docker compose up -d
sudo docker compose ps          # Status "healthy"
```

Mit Soundkarte: `sudo docker compose -f compose.yaml -f compose.audio.yaml up -d` (siehe Anleitung, Abschnitt 3).
ZimaOS: `zimaos/ora-music.compose.yaml` im Dashboard importieren, das Image kommt fertig von GitHub (Anleitung, Abschnitt 4).
Für ZimaOS und den Nginx Proxy Manager siehe [`docs/ANLEITUNG.md`](docs/ANLEITUNG.md).

## 2. Anmeldung

1. APK auf das Handy kopieren und installieren (Debug-Build, Paket `app.oramusic.debug`).
2. App öffnen und die **Server-Adresse** eintragen. Im Heimnetz `http://<LAN-IP>:8780`, unterwegs `https://<deine-domain>`.
3. **Benutzername** und **Passwort** aus `.env` eingeben (`ORA_ADMIN_USER` / `ORA_ADMIN_PASSWORD`). Das Token wird verschlüsselt im Android-Keystore gespeichert.
4. Android Auto nutzt dieselbe Anmeldung. Ohne Anmeldung zeigt das Auto nur den Hinweis „Bitte zuerst ora-music auf dem Handy anmelden“.

## 3. Erster Wiedergabetest

1. Eine MP3- oder FLAC-Datei in den Musikordner legen und in der App im Tab *Bibliothek* oben auf das Aktualisieren-Symbol („Bibliothek neu einlesen“) tippen (sonst automatisch nach `ORA_SCAN_INTERVAL` Sekunden).
2. Titel antippen und als Ziel **„Dieses Gerät“** wählen: Die Wiedergabe läuft auf dem Handy, Vorspulen geht per Seek-Leiste.
3. Als Ziel **„Server-Lautsprecher“** wählen: Der Server spielt, auch wenn die App geschlossen ist. Ohne freigegebene Soundkarte erscheint „nicht verfügbar“.
4. Server-Schnelltest ohne Handy: `ORA_ADMIN_PASSWORD=… BASE_URL=http://127.0.0.1:8780 sh scripts/server-smoketest.sh`

## 4. Web-Oberfläche (Web-Player und Verwaltung)

Im Browser `http://<LAN-IP>:8780/` (bzw. `https://<deine-domain>/`) öffnen und mit `ORA_ADMIN_USER` / `ORA_ADMIN_PASSWORD` anmelden.

- **Web-Player:** Alben, **Ordner**, Interpreten, Titel, Suche und Warteschlange. Abspielen wahlweise **im Browser** oder auf den **Server-Lautsprechern** (Umschalter unten rechts). Leertaste = Play/Pause, Wiedergabe wird nach dem Neuladen fortgesetzt.
- **Ordner:** Die lokale Musik lässt sich auch so durchsuchen, wie sie auf der Platte liegt (z. B. Ordner *Remix1* → seine Lieder) – im Web unter *Ordner*, in der App im Tab *Bibliothek* über den Umschalter *Alben | Ordner* und in Android Auto unter *Ordner*. „Ordner abspielen“ spielt alle Titel des Ordners der Reihe nach.
- **Spotify direkt im Browser** (ohne Spotify-App): Der Browser wird selbst zum Spotify-Gerät. Komplett im Browser stöbern: Suche (Titel, Künstler, Alben, Playlists), Neuerscheinungen, Künstler-, Album- und Playlist-Seiten, die eigene Bibliothek (Playlists, Lieblingssongs, Alben, Künstler), zuletzt gehört und Top-Titel, Herz zum Speichern, Titel in die Warteschlange und Wiedergabe auf andere Geräte (Handy, Lautsprecher) übertragen. Braucht Premium, einen Desktop-Browser und https (oder `localhost`). Details: [Anleitung §7](docs/ANLEITUNG.md#7-spotify-offizieller-weg).
- **Spotify direkt in der Android-App** (ohne Spotify-App): Im Tab *Spotify* wird das Handy selbst zum Spotify-Gerät „ora-music (…)“. Suche (Titel, Künstler, Alben, Playlists), Neuerscheinungen, eigene Playlists und Lieblingssongs, Player mit Cover, Fortschritt und Vor/Zurück, Benachrichtigung mit Pause/Weiter. Startet man lokale Musik, pausiert Spotify automatisch und umgekehrt. Braucht Premium und ein Handy mit Widevine (Standard bei Play-Store-Geräten). Kein Spotify in Android Auto (Spotify-Richtlinie).
- **Verwaltung** (`/admin`): Server- und Bibliotheksstatus, Bibliothek neu einlesen, Server-Lautsprecher, Spotify verbinden/trennen, Passwort ändern, angemeldete Geräte (Handy, Browser) einzeln oder alle anderen abmelden.

Passwort vergessen? Neuen Wert in `ORA_ADMIN_PASSWORD` eintragen und den Container neu starten (meldet alle Geräte ab).

## Sicherheit

- Bibliothek, Streams, Cover und Fernsteuerung sind nur mit Anmeldung erreichbar (401 ohne Token).
- `X-Forwarded-*`-Header werden nur von den IPs in `ORA_TRUSTED_PROXIES` ausgewertet.
- Login: nach 5 Fehlversuchen 429.
- Web-Oberfläche: HttpOnly-Cookie (SameSite=Lax, `Secure` hinter https), CSRF-Schutz per eigenem Header, strikte Content-Security-Policy.
- Passwort und Spotify-Daten stehen nur in `.env` bzw. `/data` (beide in `.gitignore`), nie in der APK. Logs enthalten keine Tokens.
