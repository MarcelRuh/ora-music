# ORA Music

Eigene Musikbibliothek (MP3/FLAC) auf dem Heimserver – im **Ora-Design**. Die Musik wird so angezeigt, wie sie auf der Platte liegt: **Ordner sind die Hauptansicht** (z. B. Ordner *Remix1* → seine Lieder), Alben, Interpreten und Titel gibt es zusätzlich. Abspielen über die **Server-Lautsprecher**, im **Browser**, auf dem **Handy**, in **Android Auto** und – über Subsonic-Apps wie Amperfy – auf dem **iPhone und in CarPlay**.

| Teil | Ort |
|---|---|
| Server (FastAPI, SQLite, mpv) | `server/`, fertiges Image `ghcr.io/marcelruh/ora-music` (amd64/arm64, wöchentlich neu gebaut für ein aktuelles yt-dlp) oder lokal gebaut `ora-music-server:1.4.1` |
| Android-App (Kotlin, Compose, Media3) | `android/`, signierte Release-APK `android/app/build/outputs/apk/release/app-release.apk` (Paket `app.oramusic`); die aktuelle APK steckt auch im Server-Image (Updates in der App, Download in der Verwaltung) |
| Compose / ZimaOS | [`compose.yaml`](compose.yaml) für ZimaOS und Docker, `compose.local.yaml` mit `.env.example` und optional `compose.audio.yaml` für den lokalen Build |
| Logo / Icons | `branding/ora-music-logo.png`, Icons erzeugt mit `branding/make_icons.py` |
| Ausführliche Anleitung + Abnahme | [`docs/ANLEITUNG.md`](docs/ANLEITUNG.md), [`docs/ABNAHME.md`](docs/ABNAHME.md), [`server/tests/ABNAHME.md`](server/tests/ABNAHME.md) |
| Web-Oberfläche (Web-Player + Verwaltung) | im Server enthalten: `http://<host>:8780/`, Verwaltung unter `/admin` |
| API | [`API.md`](API.md) |

## 1. Installation

**ZimaOS oder Docker Compose mit fertigem Image (Standard)**

Die [`compose.yaml`](compose.yaml) ist identisch mit der [ZimaOS-Vorlage](zimaos/ora-music.compose.yaml). Beide verwenden das fertige Image und brauchen keine `.env`.

1. In einer privaten Kopie `ORA_ADMIN_PASSWORD=` ausfüllen. Die beiden Host-Ordner für Musik (`/DATA/Media/Music`) und Daten (`/DATA/AppData/ora-music`) müssen vorhanden sein. Bei Bedarf die Pfade unter `source` ändern.
2. Die YAML im [ZimaOS-Dashboard importieren](docs/ANLEITUNG.md#4-zimaos). Für Docker Compose im Ordner der Kopie `sudo docker compose up -d` ausführen.
3. `http://<LAN-IP>:8780/` öffnen und anmelden.

**Lokal bauen (`compose.local.yaml` mit `.env`)**

```sh
cp .env.example .env            # Pfade, ORA_ADMIN_PASSWORD, ORA_TRUSTED_PROXIES anpassen
sudo install -d -o 1000 -g 1000 /DATA/AppData/ora-music   # Datenordner = ORA_DATA_HOST_DIR
sudo install -d -o 1000 -g 1000 /DATA/Media/Music             # Musikordner = ORA_MUSIC_HOST_DIR, für Downloads beschreibbar
sudo docker build -t ora-music-server:1.4.1 ./server
sudo docker compose -f compose.local.yaml up -d
sudo docker compose -f compose.local.yaml ps          # Status "healthy"
```

Mit Soundkarte lautet der Befehl `sudo docker compose -f compose.local.yaml -f compose.audio.yaml up -d` (Anleitung, Abschnitt 3).

**Bei bestehenden ZimaOS-Installationen ist kein Neuimport nötig.** Wer bisher lokal mit `.env` gebaut hat, ergänzt dort vor dem nächsten Start `COMPOSE_FILE=compose.local.yaml` oder verwendet `-f compose.local.yaml`. Die [Anleitung](docs/ANLEITUNG.md) erklärt den Umstieg in Abschnitt 2 und die Proxy-Einstellungen in Abschnitt 5.

## 2. Anmeldung

1. `ORA-Music-1.4.1.apk` auf das Handy kopieren und installieren (Paket `app.oramusic`). Wer noch die alte Debug-App (`app.oramusic.debug`, bis 1.1.0) hat, wechselt einmalig – Anleitung, Abschnitt 6. Spätere Versionen kommen als Update über den Server.
2. App öffnen und die **Server-Adresse** eintragen. Im vertrauenswürdigen Heimnetz direkt über `http://<LAN-IP>:8780`, bei öffentlichen Adressen und Proxys ab 1.4.0 ausschließlich über `https://<deine-domain>`. Ab Android 17 bei einem lokalen Server den Zugriff auf das Heimnetz erlauben.
3. **Benutzername** und **Passwort** aus der Compose-Datei bzw. `.env` eingeben (`ORA_ADMIN_USER` / `ORA_ADMIN_PASSWORD`). Das Token wird verschlüsselt im Android-Keystore gespeichert.
4. Android Auto nutzt dieselbe Anmeldung. Ohne Anmeldung zeigt das Auto nur den Hinweis „Bitte zuerst ORA Music auf dem Handy anmelden“.
5. **Offline:** Favoriten, Playlists, Alben und Ordner lassen sich mit „Herunterladen“ aufs Handy laden. Sie spielen dann ohne Netz und ohne mobile Daten – in der App, auf dem Sperrbildschirm und in Android Auto. Standardmäßig wird nur im WLAN geladen. Solange die Serverbibliothek leer oder nicht lesbar ist oder gerade neu eingelesen wird, behält die App beim automatischen Abgleich die bisherigen Downloads. Fehlen einzelne Titel im Katalog, findest du die lokalen Kopien unter „Ohne Liste“. Dort kannst du sie erneut prüfen und von Hand entfernen.
6. **Updates:** Hat der Server eine neuere App, erscheint in der App „Update verfügbar“; ein Tipp lädt und installiert sie. Von Hand: ⋮ → „Nach Updates suchen“.
7. **Wiedergabe-Einstellungen** (⋮ → „Wiedergabe“): *Lautstärke angleichen* (Standard an, alle Titel etwa gleich laut) und *Datensparmodus* – *Mobil* (Standard: über mobile Daten als MP3 mit 96/128/192 kbit/s, im WLAN Originalqualität), *Immer* oder *Aus*. Heruntergeladene Titel spielen immer in voller Qualität.

## 3. Erster Wiedergabetest

1. Einen Ordner mit MP3-Dateien (z. B. `Remix1/`) in den Musikordner legen – neue, geänderte und gelöschte Songs werden nach wenigen Sekunden automatisch erkannt (Live-Erkennung), die offene Ansicht lädt sich selbst nach. `ORA_SCAN_INTERVAL` ist nur noch der Rückfall, z. B. für Netzwerk-Freigaben.
2. Im Tab *Ordner* den Ordner öffnen, einen Titel antippen und als Ziel **„Dieses Gerät“** wählen: Die Wiedergabe läuft auf dem Handy, Vorspulen geht per Seek-Leiste.
3. Als Ziel **„Server-Lautsprecher“** wählen: Der Server spielt, auch wenn die App geschlossen ist. Ohne freigegebene Soundkarte erscheint „nicht verfügbar“.
4. Server-Schnelltest ohne Handy: `ORA_ADMIN_PASSWORD=… BASE_URL=http://127.0.0.1:8780 sh scripts/server-smoketest.sh`. Optional prüft `ORA_EXPECT_APK_SHA256` zusätzlich den Zugriffsschutz, die Größe und den SHA-256-Wert der ausgelieferten APK.

## 4. Web-Oberfläche (Web-Player und Verwaltung)

Im Browser `http://<LAN-IP>:8780/` (bzw. `https://<deine-domain>/`) öffnen und mit `ORA_ADMIN_USER` / `ORA_ADMIN_PASSWORD` anmelden.

- **Ordner (Startseite):** Die Musik so, wie sie auf der Platte liegt – Pfadleiste, Unterordner als Kacheln, Titel darunter. „Ordner abspielen“ spielt alle Titel des Ordners der Reihe nach; Titel ohne Tags erscheinen mit ihrem Dateinamen.
- Im **Web-Player** kannst du ganze Ordner, Alben oder die gesamte Bibliothek abspielen und mischen. Die Taste `/` öffnet die Suche, die Leertaste pausiert und startet. Die Warteschlange lässt sich über „…“ umsortieren. Der Browser merkt sich die Position. In der Verwaltung kannst du die Streamingqualität für diesen Browser auf 96, 128 oder 192 kbit/s begrenzen. Unten rechts wechselst du zwischen Browser und Server-Lautsprechern.
- **Favoriten, Playlists, Zufall/Wiederholen:** Herz bei jedem Titel, eigene Playlists (anlegen, umbenennen, sortieren), Zufall und Wiederholen (aus/alle/Titel) – im Web-Player, in der App und in Android Auto, gespeichert auf dem Server.
- **Downloads:** YouTube-Videos und ganze Playlists als Audio direkt in einen Ordner laden (z. B. `Remix1/YouTube`), Playlists auf Wunsch in einem eigenen Unterordner. Formate: *Original* (beste Qualität, Opus/M4A ohne Umwandlung), *M4A* oder *MP3*. Der Server übernimmt verfügbare Metadaten und Bilder, auch aus Opus-Dateien. Nach dem Download liest er die Bibliothek automatisch neu ein. Jeder Titel kann sein eigenes Cover haben. Dafür muss der Musikordner beschreibbar sein (Anleitung, Abschnitt 9). **Lade nur Inhalte herunter, die du herunterladen darfst** (eigene Uploads, gemeinfreie oder passend lizenzierte Musik).
- **Verwaltung** (`/admin`): Server- und Bibliotheksstatus, Bibliothek neu einlesen, Server-Lautsprecher, **Lautstärke-Ausgleich** (Stand der Messung, Schalter für Server-Lautsprecher und diesen Browser), **iPhone & Subsonic** (Zugang ein/aus, Adresse und eigenes Passwort), Passwort ändern, angemeldete Geräte (Handy, Browser) einzeln oder alle anderen abmelden, **Android-App** (Version auf dem Server und „APK herunterladen“ für die Erstinstallation).

Passwort vergessen? Einen neuen Wert in `ORA_ADMIN_PASSWORD` eintragen. Den Container durch Speichern der App-Einstellungen in ZimaOS oder mit dem passenden `up -d` neu erstellen. Die Passwortänderung meldet alle Geräte ab.

## 5. iPhone und CarPlay (Subsonic)

Eine eigene iPhone-App gibt es nicht. Der Server spricht aber das verbreitete **Subsonic-Protokoll** (`/rest`), damit funktionieren fertige Apps – empfohlen: **Amperfy** (kostenlos, mit CarPlay).

1. Verwaltung → **iPhone & Subsonic** → „Zugang für Subsonic-Apps erlauben“ einschalten. Es erscheinen Adresse, Benutzer und ein **eigenes Subsonic-Passwort** (nicht dein Anmeldepasswort).
2. Amperfy installieren, *Subsonic* wählen und Server-Adresse, Benutzer und dieses Passwort eintragen. Unterwegs nur mit `https://<deine-domain>`.
3. Ordner, Alben, Favoriten und Playlists sind dieselben wie in App und Web-Player; CarPlay zeigt die Bibliothek im Auto. Datensparen stellt man in Amperfy über die Streaming-Bitrate ein, der Server wandelt dann in MP3 um.

Details: Anleitung, Abschnitt 10.

## Tests für Server und Web-Player

Im Verzeichnis `server/` in einer eigenen Python-Umgebung ausführen. Für die Audiodateien wird FFmpeg benötigt. Die Browser-Tests starten einen lokalen Testserver mit einer temporären Musikbibliothek.

```bash
python -m pip install -r requirements-dev.txt
# Optional für die Browser-Tests
python -m pip install -r requirements-webtest.txt
python -m playwright install --only-shell chromium
python -m pytest -q
```

Ohne das Python-Paket Playwright überspringt pytest die Browser-Tests. Der GitHub-Workflow führt vor jedem Docker-Build die Server- und Chromium-Tests aus. Bei einem Fehler bleibt das zuletzt veröffentlichte Image erhalten.

## Sicherheit

- Bibliothek, Streams und Fernsteuerung erfordern eine Anmeldung. Cover sind auch über den signierten Link des jeweiligen Bilds abrufbar.
- `X-Forwarded-*`-Header werden nur von den IPs in `ORA_TRUSTED_PROXIES` ausgewertet.
- Login: nach 5 Fehlversuchen 429 – das gilt auch für Subsonic-Apps.
- Subsonic (`/rest`) ist standardmäßig aus und nutzt ein eigenes, zufälliges Passwort (in der Verwaltung neu erzeugbar); `ORA_SUBSONIC=off` sperrt die Schnittstelle ganz.
- Web-Oberfläche: HttpOnly-Cookie (SameSite=Lax, `Secure` hinter https), CSRF-Schutz per eigenem Header, strikte Content-Security-Policy (nur eigene Quellen, auch die Schrift ist selbst gehostet).
- Eine ausgefüllte Compose-Datei privat halten und aus Git heraushalten. ORA speichert das Passwort in `/data` als Hash. Die APK enthält keine Zugangsdaten. Logs enthalten keine Tokens.
