# ORA Music

**ORA Music ist ein selbst gehosteter Musikserver für Docker.** Du kannst ihn auf einem Linux-Server oder NAS mit Docker Compose betreiben. Der Webplayer und die Android-App zeigen deine MP3- und FLAC-Dateien in derselben Ordnerstruktur wie auf deiner Festplatte. Du kannst auch nach Alben, Interpreten und Titeln suchen.

- **Im Browser** hörst du Musik, verwaltest Playlists und steuerst bei Bedarf die Lautsprecher am Server.
- **Auf Android** kannst du Musik streamen, für unterwegs herunterladen und mit Android Auto abspielen.
- **Auf dem iPhone und in CarPlay** greifst du über eine Subsonic-App wie Amperfy auf deine Bibliothek zu.

[Compose-Datei](compose.yaml) · [Anleitung](docs/ANLEITUNG.md) · [ZimaOS-Import](docs/ANLEITUNG.md#4-zimaos) · [API](API.md)

### Neu in 2.0.0

- **Weiterhören** übernimmt deine Warteschlange und Position zwischen Browser und Android. Öffne auf dem Zielgerät die Startseite und tippe im Web auf „Weiterhören“ oder in der App auf „Hier fortsetzen“.
- **Deine Musik** zeigt zuletzt gehörte und neu hinzugefügte Titel, Lieblingsalben, Mixe und deinen Rückblick.
- **Bibliothek & Konten** in der Webverwaltung enthält Hörerkonten, Sicherungen und die Selbstdiagnose. Du kannst Metadaten und Cover direkt über das Titelmenü korrigieren.
- **Im Player** wechselst du per Wischgeste den Titel. Die Farben passen sich dem Cover an. Android und Webplayer bieten einen Sleep-Timer und optionales Überblenden. Android spielt Titel standardmäßig nahtlos ab. Der Browser kann den nächsten Titel vorladen.

## 1. Installation

### Schnellstart mit Docker Compose

Das fertige Image `ghcr.io/marcelruh/ora-music:latest` gibt es für `linux/amd64` und `linux/arm64`. Du brauchst dafür nur die [`compose.yaml`](compose.yaml).

1. Speichere die Datei in einem eigenen, privaten Ordner. Trage unter `ORA_ADMIN_PASSWORD` ein eigenes Passwort mit 8 bis 4096 Zeichen ein. Schreibe ein wörtliches `$` als `$$`.
2. Passe unter `volumes` die beiden `source`-Pfade an vorhandene Ordner auf deinem Server an. Die `target`-Pfade bleiben unverändert.

   | Ordner auf dem Server (`source`, Beispiel) | Im Container (`target`) | Inhalt |
   |---|---|---|
   | `/srv/music` | `/music` | Deine Musikbibliothek. Für Downloads braucht UID 1000 Schreibrechte. |
   | `/srv/ora-music/data` | `/data` | Nur für ORA Music. Der Container kann hier beim Start die Dateibesitzer ändern. Beim Update beibehalten. |

3. Prüfe und starte den Dienst im Ordner der Compose-Datei.

   ```sh
   sudo docker compose config --quiet
   sudo docker compose up -d
   ```

4. Öffne im Heimnetz `http://<Server-IP>:8780/` und melde dich mit `admin` und deinem Passwort an. Die Verwaltung findest du unter `/admin`.

### Import in ZimaOS oder CasaOS

Du kannst dieselbe Datei über die Oberfläche importieren. Die [Importvorlage](zimaos/ora-music.compose.yaml) ist identisch. Die Angaben unter `x-casaos` sind für das Dashboard vorgesehen. Die [Anleitung für ZimaOS](docs/ANLEITUNG.md#4-zimaos) erklärt den Import. Eine bestehende Installation braucht keinen Neuimport.

### Lokal aus dem Quellcode bauen

Kopiere [`.env.example`](.env.example) nach `.env` und passe Passwort, Hostpfade und gegebenenfalls den Reverse-Proxy an. Lege den Datenordner mit Schreibrechten für `PUID` und `PGID` an. Starte dann im Projektordner den lokalen Build.

```sh
sudo docker compose -f compose.local.yaml up -d --build
sudo docker compose -f compose.local.yaml ps
```

Für eine Soundkarte ergänze vor `up` die Option `-f compose.audio.yaml`. Wenn du bereits lokal mit einer älteren `.env` arbeitest, ergänze dort `COMPOSE_FILE=compose.local.yaml` oder gib weiterhin `-f compose.local.yaml` an. Weitere Hinweise zu Build, Audio und Reverse-Proxy findest du in der [Anleitung](docs/ANLEITUNG.md).

**Beim Update auf 2.0.0** den Container anhalten und den gesamten Datenordner separat sichern. Anschließend den Server mit denselben Pfaden und Einstellungen aktualisieren, Browser-Tabs neu laden und das App-Update installieren. Bisherige Favoriten und Listen bleiben beim Admin. Die Datenbank wird erweitert. Für einen Rückwechsel zu 1.5.0 brauchst du die Kopie von vor dem Update.

## 2. Anmeldung in der Android-App

1. In der Webverwaltung unter **Android-App → APK herunterladen** die signierte App vom Server laden und auf dem Handy installieren (Paket `app.oramusic`). Wer noch die alte Debug-App (`app.oramusic.debug`, bis 1.1.0) hat, wechselt einmalig – Anleitung, Abschnitt 6. Spätere Versionen kommen als Update über den Server.
2. App öffnen und die **Server-Adresse** eintragen. Im vertrauenswürdigen Heimnetz direkt über `http://<LAN-IP>:8780`, bei öffentlichen Adressen und Proxys ab 1.4.0 ausschließlich über `https://<deine-domain>`. Ab Android 17 bei einem lokalen Server den Zugriff auf das Heimnetz erlauben.
3. Mit dem eigenen Hörerkonto anmelden. Für die erste Anmeldung als Admin die Zugangsdaten aus der Compose-Datei oder der `.env` verwenden. Weitere Konten legst du in der Webverwaltung unter **Bibliothek & Konten** an. Das Token wird verschlüsselt im Android-Keystore gespeichert.
4. Android Auto nutzt dieselbe Anmeldung. Ohne Anmeldung zeigt das Auto nur den Hinweis „Bitte zuerst ORA Music auf dem Handy anmelden“.
5. **Offline:** Favoriten, Playlists, Alben und Ordner lassen sich mit „Herunterladen“ aufs Handy laden. Sie spielen dann ohne Netz und ohne mobile Daten – in der App, auf dem Sperrbildschirm und in Android Auto. Standardmäßig wird nur im WLAN geladen. Nach einem Verbindungsabbruch versucht die App den Download bei erlaubtem Netz automatisch erneut. Solange die Serverbibliothek leer oder nicht lesbar ist oder gerade neu eingelesen wird, behält die App beim automatischen Abgleich die bisherigen Downloads. Fehlen einzelne Titel im Katalog, findest du die lokalen Kopien unter „Ohne Liste“. Dort kannst du sie erneut prüfen und von Hand entfernen.
6. **Updates:** Hat der Server eine neuere App, erscheint in der App „Update verfügbar“; ein Tipp lädt und installiert sie. Von Hand: ⋮ → „Nach Updates suchen“.
7. **Wiedergabe-Einstellungen** (⋮ → „Wiedergabe“): *Lautstärke angleichen* (Standard an, alle Titel etwa gleich laut) und *Datensparmodus* – *Mobil* (Standard: über mobile Daten als MP3 mit 96/128/192 kbit/s, im WLAN Originalqualität), *Immer* oder *Aus*. Heruntergeladene Titel spielen immer in voller Qualität.

## 3. Erster Wiedergabetest

1. Einen Ordner mit MP3-Dateien (z. B. `Remix1/`) in den Musikordner legen – neue, geänderte und gelöschte Songs werden nach wenigen Sekunden automatisch erkannt (Live-Erkennung), die offene Ansicht lädt sich selbst nach. `ORA_SCAN_INTERVAL` ist nur noch der Rückfall, z. B. für Netzwerk-Freigaben.
2. Im Tab *Ordner* den Ordner öffnen, einen Titel antippen und als Ziel **„Dieses Gerät“** wählen: Die Wiedergabe läuft auf dem Handy, Vorspulen geht per Seek-Leiste.
3. Als Admin das Ziel **„Server-Lautsprecher“** wählen: Der Server spielt, auch wenn die App geschlossen ist. Ohne freigegebene Soundkarte erscheint „nicht verfügbar“.
4. Server-Schnelltest ohne Handy: `ORA_ADMIN_PASSWORD=… BASE_URL=http://127.0.0.1:8780 sh scripts/server-smoketest.sh`. Optional prüft `ORA_EXPECT_APK_SHA256` zusätzlich den Zugriffsschutz, die Größe und den SHA-256-Wert der ausgelieferten APK.

## 4. Web-Oberfläche (Web-Player und Verwaltung)

Im Browser `http://<LAN-IP>:8780/` (bzw. `https://<deine-domain>/`) öffnen und mit deinem Konto anmelden. Die folgenden Verwaltungsfunktionen stehen dem Admin zur Verfügung.

- **Start** zeigt deine zuletzt gehörten und neu hinzugefügten Titel. Auf dem Handy findest du die Seite unter **Mehr → Start**.
- **Ordner** zeigt die Musik so, wie sie auf der Platte liegt – Pfadleiste, Unterordner als Kacheln, Titel darunter. „Ordner abspielen“ spielt alle Titel des Ordners der Reihe nach; Titel ohne Tags erscheinen mit ihrem Dateinamen.
- Im **Web-Player** kannst du ganze Ordner, Alben oder die gesamte Bibliothek abspielen und mischen. Die Taste `/` öffnet die Suche, die Leertaste pausiert und startet. Die Warteschlange lässt sich über „…“ umsortieren. Der Browser merkt sich die Position. In der Verwaltung kannst du die Streamingqualität für diesen Browser auf 96, 128 oder 192 kbit/s begrenzen. Unten rechts wechselst du zwischen Browser und Server-Lautsprechern. Ein pausierter Titel bleibt beim Wechsel pausiert. „Stoppen“ am Server behält die Warteschlange. Entfernst du den letzten Titel, wird die Liste geleert.
- Unter **Alben** zwischen Raster und Liste wechseln oder die Auswahl nach Titel und Interpret filtern. Der Browser merkt sich die Ansicht.
- Das Cover unten im Player öffnet **Jetzt läuft** mit dem Bild in Großansicht. Über den Titel kommst du direkt zur Warteschlange.
- **Favoriten, Playlists, Zufall/Wiederholen:** Herz bei jedem Titel, eigene Playlists (anlegen, umbenennen, sortieren), Zufall und Wiederholen (aus/alle/Titel) – im Web-Player, in der App und in Android Auto, gespeichert auf dem Server. Hat jemand die Playlist inzwischen bearbeitet, laden Webplayer und Android-App beim Verschieben oder Entfernen die neue Liste und bitten dich, deine Auswahl zu prüfen. In einer Offline-Kopie sind diese Aktionen gesperrt, bis die App die Liste vom Server geladen hat.
- **Downloads:** YouTube-Videos und ganze Playlists als Audio direkt in einen Ordner laden (z. B. `Remix1/YouTube`), Playlists auf Wunsch in einem eigenen Unterordner. Formate: *Original* (beste Qualität, Opus/M4A ohne Umwandlung), *M4A* oder *MP3*. Der Server übernimmt verfügbare Metadaten und Bilder, auch aus Opus-Dateien. Nach dem Download liest er die Bibliothek automatisch neu ein. Jeder Titel kann sein eigenes Cover haben. Dafür muss der Musikordner beschreibbar sein (Anleitung, Abschnitt 9). **Lade nur Inhalte herunter, die du herunterladen darfst** (eigene Uploads, gemeinfreie oder passend lizenzierte Musik).
- **Verwaltung** (`/admin`): Server- und Bibliotheksstatus, Bibliothek neu einlesen, Server-Lautsprecher, **Lautstärke-Ausgleich** (Stand der Messung, Schalter für Server-Lautsprecher und diesen Browser), **iPhone & Subsonic** (Zugang ein/aus, Adresse und eigenes Passwort), Passwort ändern, angemeldete Geräte (Handy, Browser) einzeln oder alle anderen abmelden, **Android-App** (Version auf dem Server und „APK herunterladen“ für die Erstinstallation).

Das Passwort eines Hörerkontos kann der Admin unter **Bibliothek & Konten** zurücksetzen. Für ein vergessenes Admin-Passwort einen neuen Wert in `ORA_ADMIN_PASSWORD` eintragen. Führe den Startbefehl aus Abschnitt 1 erneut aus oder speichere die geänderten Einstellungen im Dashboard. Das meldet alle Geräte des Admin-Kontos ab.

## 5. iPhone und CarPlay (Subsonic)

Eine eigene iPhone-App gibt es nicht. Der Server spricht aber das verbreitete **Subsonic-Protokoll** (`/rest`), damit funktionieren fertige Apps – empfohlen: **Amperfy** (kostenlos, mit CarPlay).

1. Verwaltung → **iPhone & Subsonic** → „Zugang für Subsonic-Apps erlauben“ einschalten. Es erscheinen Adresse, Benutzer und ein **eigenes Subsonic-Passwort** (nicht dein Anmeldepasswort).
2. Amperfy installieren, *Subsonic* wählen und Server-Adresse, Benutzer und dieses Passwort eintragen. Unterwegs nur mit `https://<deine-domain>`.
3. Ordner, Alben, Favoriten und Playlists sind dieselben wie in App und Web-Player; CarPlay zeigt die Bibliothek im Auto. Datensparen stellt man in Amperfy über die Streaming-Bitrate ein, der Server wandelt dann in MP3 um.

Details: Anleitung, Abschnitt 10.

## Projektübersicht

| Bereich | Dateien und Technik |
|---|---|
| Server und Webplayer | [`server/`](server/) mit FastAPI, SQLite und mpv. Das veröffentlichte Image wird für aktuelle yt-dlp-Versionen auch wöchentlich neu gebaut. |
| Android-App | [`android/`](android/) mit Kotlin, Jetpack Compose und Media3. Die Release-APK liegt nach dem Build unter `android/app/build/outputs/apk/release/app-release.apk`. Das veröffentlichte Server-Image enthält die APK für Installation und Updates. |
| Logo und Icons | [Logo](branding/ora-music-logo.png) und [Skript zur Icon-Erstellung](branding/make_icons.py) |
| Prüfprotokolle | [Abnahme](docs/ABNAHME.md) und [Server-Tests](server/tests/ABNAHME.md) |

## Tests für Server und Web-Player

Im Verzeichnis `server/` in einer eigenen Python-Umgebung ausführen. Für die Audiodateien wird FFmpeg benötigt. Die Browser-Tests starten einen lokalen Testserver mit einer temporären Musikbibliothek.

```bash
python -m pip install -r requirements-dev.txt
# Optional für die Browser-Tests
python -m pip install -r requirements-webtest.txt
python -m playwright install --only-shell chromium
python -m pytest -q
```

Ohne das Python-Paket Playwright überspringt pytest die Browser-Tests. Vor dem Veröffentlichen des Docker-Images laufen auf GitHub die Server- und Chromium-Tests sowie Android-Unit-Tests, Lint und Gerätetests auf einem Android-15-Emulator. Bei einem Fehler bleibt das zuletzt veröffentlichte Image erhalten.

## Sicherheit

- Bibliothek, Streams und Fernsteuerung erfordern eine Anmeldung. Cover sind auch über den signierten Link des jeweiligen Bilds abrufbar.
- `X-Forwarded-*`-Header werden nur von den IPs in `ORA_TRUSTED_PROXIES` ausgewertet.
- Login: nach 5 Fehlversuchen 429 – das gilt auch für Subsonic-Apps.
- Subsonic (`/rest`) ist standardmäßig aus und nutzt ein eigenes, zufälliges Passwort (in der Verwaltung neu erzeugbar); `ORA_SUBSONIC=off` sperrt die Schnittstelle ganz.
- Web-Oberfläche: HttpOnly-Cookie (SameSite=Lax, `Secure` hinter https), CSRF-Schutz per eigenem Header, strikte Content-Security-Policy (nur eigene Quellen, auch die Schrift ist selbst gehostet).
- Eine ausgefüllte Compose-Datei privat halten und aus Git heraushalten. ORA speichert das Passwort in `/data` als Hash. Die APK enthält keine Zugangsdaten. Logs enthalten keine Tokens.
