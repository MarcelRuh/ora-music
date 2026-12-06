# ORA Music – Anleitung

Kurzfassung in der [README](../README.md). Hier stehen die Details.

## 1. Image bauen und bereitstellen

Fertiges Image: GitHub Actions baut bei jeder Änderung an `server/` automatisch `ghcr.io/marcelruh/ora-music` für amd64 und arm64 (Tags `latest`, `1.0.0`, Commit-SHA; bei Git-Tags `v*` zusätzlich die Version). Wer selbst bauen will, baut lokal aus `server/Dockerfile` (Basis `python:3.12.12-slim-bookworm`, mit Healthcheck auf `/healthz`).

Der Container startet kurz als root, gibt `/data` dem Benutzer 1000:1000 und läuft dann ohne Root-Rechte weiter. Mit `user:` in Compose startet er direkt als dieser Benutzer.

```sh
sudo docker build -t ora-music-server:1.0.0 ./server     # oder: sudo docker compose build
```

Für eine neue Version das Tag erhöhen (`1.0.1`) und `ORA_IMAGE_TAG` in `.env` anpassen. Ein Rollback geht durch Zurücksetzen des Tags.

**Auf einen anderen Host übertragen** (z. B. ZimaOS ohne Build-Werkzeuge):

```sh
# auf dem Build-Rechner (gleiche CPU-Architektur wie das Ziel, z. B. amd64)
sudo docker save ora-music-server:1.0.0 | gzip > ora-music-server-1.0.0.tar.gz
# auf dem Ziel
sudo docker load -i ora-music-server-1.0.0.tar.gz
```

Für ARM-Geräte auf dem Ziel selbst bauen oder `docker buildx build --platform linux/arm64 …` verwenden.

## 2. Docker Compose

1. `cp .env.example .env` und dann anpassen:
   - `ORA_MUSIC_HOST_DIR`: Musikordner, wird **read-only** eingebunden.
   - `ORA_DATA_HOST_DIR`: Datenordner für SQLite, Cover-Cache und Schlüssel.
   - `ORA_ADMIN_PASSWORD`: eigenes Passwort. Alternativ `ORA_ADMIN_PASSWORD_FILE` verwenden.
   - `ORA_TRUSTED_PROXIES`: siehe Abschnitt 5.
2. Den Datenordner für uid/gid 1000 anlegen (oder `PUID`/`PGID` anpassen):
   `sudo install -d -o 1000 -g 1000 /DATA/AppData/ora-music`
3. Starten mit `sudo docker compose up -d`. `sudo docker compose ps` muss `healthy` zeigen.
4. Update: neues Image bauen, Tag in `.env` setzen, dann `sudo docker compose up -d`. Daten und Einstellungen bleiben in `ORA_DATA_HOST_DIR` erhalten.
   **Nie `docker compose down -v`** verwenden.

`.env` und `data/` stehen in `.gitignore`. Zugangsdaten gehören nicht ins Repository.

## 3. Server-Lautsprecher (optional, Audio-Hardware)

Ohne Soundkarte läuft alles außer der Server-Wiedergabe. Die App zeigt dann „Server-Lautsprecher nicht verfügbar: Keine Soundkarte im Container (/dev/snd nicht freigegeben).“

Freigabe:

```sh
aplay -l                               # Karte/Gerät bestimmen, z. B. card 1, device 0
stat -c %g /dev/snd/pcmC1D0p           # Gruppen-ID der Audio-Geräte -> ORA_AUDIO_GID in .env
sudo docker compose -f compose.yaml -f compose.audio.yaml up -d
sudo docker compose exec ora-music mpv --audio-device=help   # verfügbare Ausgänge
```

- Ist der Standardausgang falsch, `ORA_AUDIO_DEVICE` setzen, z. B. `alsa/plughw:CARD=PCH,DEV=0`.
- Wer nur eine Karte freigeben will, ersetzt `/dev/snd` in `compose.audio.yaml` durch die drei auskommentierten Einzelknoten.
- Belegt PulseAudio oder PipeWire die Karte auf dem Host, ist sie für den Container blockiert.

Der Server spielt eigenständig mit mpv. App schließen oder Handy ausschalten beendet die Wiedergabe nicht. Wechselt man in der App auf „Dieses Gerät“, läuft der Server weiter, bis er dort pausiert wird.

## 4. ZimaOS

1. In `zimaos/ora-music.compose.yaml` die Werte anpassen:
   - `ORA_ADMIN_PASSWORD`,
   - den Musikpfad (Standard `/DATA/Media/Music`), Daten liegen unter `/DATA/AppData/ora-music`,
   - bei Bedarf `ORA_TRUSTED_PROXIES`.
2. Im ZimaOS-Dashboard **App Store → „+“ / Benutzerdefinierte App installieren → Import** wählen, die YAML einfügen und installieren. ZimaOS lädt das Image `ghcr.io/marcelruh/ora-music:latest` selbst, ein Build oder `docker load` ist nicht nötig. Den Datenordner legt der Container mit den richtigen Rechten an.
3. Für die Soundkarte den auskommentierten `devices`/`group_add`-Block in der YAML aktivieren.

## 5. Nginx Proxy Manager (Domain + TLS)

Beispiel: Domain `music.example.org`, ora-music läuft auf `192.168.1.20`, Port 8780. NPM erreicht den Server von `192.168.1.10`.

**Proxy Host in NPM**

| Feld | Wert |
|---|---|
| Domain Names | `music.example.org` |
| Scheme | `http` |
| Forward Hostname / IP | `192.168.1.20` |
| Forward Port | `8780` |
| Cache Assets | aus |
| Block Common Exploits | an |
| Websockets Support | nicht nötig |
| SSL | Let's-Encrypt-Zertifikat, **Force SSL** an, HTTP/2 an |

Optional unter *Advanced* für große FLAC-Dateien:

```nginx
proxy_buffering off;
proxy_request_buffering off;
```

NPM reicht den `Range`-Header unverändert durch. Das Vorspulen funktioniert damit ohne Zusatzkonfiguration; der Server antwortet mit `206`.

**In `.env`**

```sh
ORA_TRUSTED_PROXIES=192.168.1.10
```

- `X-Forwarded-For` und `X-Forwarded-Proto` wertet der Server **nur** aus, wenn die Verbindung von diesen IPs kommt. Header anderer Absender werden ignoriert.
- Läuft NPM auf demselben Docker-Host und zielt auf `192.168.1.20:8780`, kommt die Verbindung vom Gateway des ora-music-Netzes. Diese IP liefert:
  `sudo docker network inspect ora-music_default -f '{{(index .IPAM.Config 0).Gateway}}'`
- Eine falsche IP öffnet keine Lücke. Die Login-Sperre zählt Fehlversuche dann aber pro Proxy statt pro Gerät.

## 6. Android-App und Android Auto

**Installation**
- Debug-APK `app-debug.apk` installieren (Paket `app.oramusic.debug`, minSdk 26 = Android 8). Dafür „Installation aus unbekannten Quellen“ erlauben.

**Anmeldung**
- Server-Adresse, Benutzername und Passwort eingeben.
- Bei `http://` außerhalb privater Netze warnt die App. Unterwegs immer die HTTPS-Domain verwenden.

**Ordner**
- Die App startet im Tab **Ordner**: die Musik so, wie sie im Musikordner liegt. Alben (nach Tags) gibt es im Tab *Alben*.
- Ordner antippen öffnet ihn; die Pfadleiste („Musik › Remix1 › …“), der Zurück-Pfeil und die Zurück-Geste führen wieder nach oben.
- **Ordner abspielen** spielt alle Titel direkt in diesem Ordner, ein einzelner Titel startet den Ordner ab dieser Stelle. Titel ohne Tags erscheinen mit ihrem Dateinamen.

**Wiedergabe**
- Media3/ExoPlayer mit MediaLibraryService: Benachrichtigung, Sperrbildschirm, Bluetooth- und Lenkradtasten.
- Bei einem Anruf oder einer Navigationsansage pausiert die App bzw. wird leiser (Audiofokus).
- Bricht die Verbindung ab, erscheint ein Hinweis mit **„Fortsetzen“**. Die Wiedergabe geht dann an derselben Stelle weiter.

**Spotify (Tab *Spotify*)**
- Im Tab läuft der vollständige Spotify-Webplayer (open.spotify.com) direkt in der App – mit Suche, Neuerscheinungen, Playlists und Bibliothek. Keine Spotify-App, kein API-Schlüssel nötig.
- Einmal mit **E-Mail/Benutzername und Passwort** bei Spotify anmelden; die Anmeldung bleibt gespeichert. „Mit Google fortfahren“ funktioniert in eingebetteten Browsern nicht.
- Volle Titel brauchen **Spotify Premium** (der Webplayer spielt Free-Konten nur eingeschränkt).
- Die Wiedergabe läuft beim Tab-Wechsel und mit ausgeschaltetem Display weiter (Benachrichtigung mit Play/Pause). Startet man lokale Musik, pausiert Spotify – und umgekehrt.
- Spotify erscheint nicht in Android Auto (dort nur die lokale Musik).

**Android Auto**
- Die App erscheint als Medien-App. Navigation: *Ordner* → z. B. *Remix1* → Titel oder *Alben* → Album → Titel. Tippt man einen Titel an, kommt das ganze Album bzw. der ganze Ordner ab diesem Titel in die Warteschlange; per Lenkrad überspringen.
- Angemeldet wird nur am Handy.
- Sideload-Apps zeigt Android Auto erst, wenn in der Android-Auto-App die **Entwickleroptionen** aktiv sind (Version 10× antippen) und dort **„Unbekannte Quellen“** eingeschaltet ist.

**Selbst bauen**

```sh
cd android
ANDROID_HOME=$HOME/android-sdk ./gradlew assembleDebug testDebugUnitTest --no-daemon
```

## 7. Web-Oberfläche (Web-Player und Verwaltung)

Der Server liefert eine Web-Oberfläche mit, es muss nichts zusätzlich installiert werden.

1. Im Browser `http://<LAN-IP>:8780/` öffnen (hinter dem Nginx Proxy Manager `https://<domain>/`).
2. Mit `ORA_ADMIN_USER` und `ORA_ADMIN_PASSWORD` anmelden. Die Sitzung bleibt 90 Tage gültig.
3. **Web-Player:** Alben, Ordner, Interpreten, Titel und Suche. Unter **Ordner** sieht man die lokale Musik wie im Dateisystem (z. B. *Remix1* mit seinen Liedern), mit Pfadleiste, „Ordner abspielen“ und Unterordnern. Unten rechts wählt man das Ziel:
   - **Dieser Browser** – der Titel wird in den Browser gestreamt (Vorspulen, Lautstärke, Warteschlange). Nach dem Neuladen geht es an derselben Stelle weiter.
   - **Server-Lautsprecher** – der Server spielt über mpv; der Browser ist dann nur Fernbedienung.
   - Tastatur: Leertaste = Play/Pause.
4. **Ordneransicht:** Startseite des Web-Players. Die Pfadleiste („Musik › Remix1 › …“) führt zurück nach oben, Unterordner erscheinen als Kacheln (mit dem Cover des ersten Titels, sonst mit Ordnersymbol), darunter die Titel. **Ordner abspielen** spielt alle Titel direkt in diesem Ordner; ein angeklickter Titel startet den Ordner ab dieser Stelle.
5. **Spotify** (Menüpunkt *Spotify*):
   - Ein Klick öffnet den echten Spotify-Webplayer (open.spotify.com) in einem eigenen, schlanken App-Fenster – alles wie gewohnt: Suche, Bibliothek, Startseite, Songtexte, Warteschlange, Geräte. Keine API, keine Client-ID.
   - Ist das Fenster schon offen, holt ein weiterer Klick (oder **Spotify zeigen**) es nach vorne – auch nach einem Neuladen von ORA Music öffnet sich kein zweites Fenster.
   - Beim ersten Mal im Fenster bei Spotify anmelden; der Browser merkt sich das. Volle Titel mit Spotify Premium.
   - Blockiert der Browser das Fenster, Pop-ups für die ORA-Music-Adresse erlauben und erneut klicken. Auf dem Handy öffnet sich statt eines Fensters ein neuer Tab.
   - Tipp: In Chrome oder Edge im Spotify-Fenster „App installieren“ wählen – dann läuft Spotify wie ein eigenes Programm.
   - Lokale Musik und Spotify laufen getrennt; vor dem Wechsel das jeweils andere pausieren. Einbetten in die Seite selbst verbietet Spotify (`frame-ancestors`).
6. **Verwaltung** (`/admin` bzw. Menüpunkt *Verwaltung*):
   - Server: Version, Server-Lautsprecher verfügbar ja/nein.
   - Bibliothek: Anzahl Titel/Alben, letzter Scan, Musikordner lesbar, **Bibliothek neu einlesen**.
   - **Passwort ändern:** das neue Passwort gilt sofort; alle anderen Geräte (Handy, andere Browser) werden abgemeldet.
   - **Angemeldete Geräte:** alle App- und Browser-Sitzungen mit letzter Nutzung, einzeln abmelden oder „alle anderen abmelden“.

**Passwort vergessen:** In ZimaOS bzw. `.env` einen *neuen* Wert für `ORA_ADMIN_PASSWORD` eintragen und den Container neu starten. Nur ein geänderter Wert ersetzt das in der Oberfläche gesetzte Passwort; dabei werden alle Geräte abgemeldet. Bleibt der Wert gleich, gilt weiter das zuletzt in der Oberfläche gesetzte Passwort.

## 8. Sicherheit

**Anmeldung**
- Alle Endpunkte außer `/healthz`, `/api/info`, `/api/auth/login` und `/api/auth/session` verlangen eine Anmeldung: in der App ein Bearer-Token, im Browser das Sitzungs-Cookie. Das gilt auch für Streams und die Fernsteuerung.
- Das Browser-Cookie `ora_session` ist HttpOnly und SameSite=Lax, hinter https zusätzlich `Secure`. Ändernde Anfragen aus dem Browser brauchen den Header `X-Ora-Web: 1` (Schutz vor CSRF).
- Die Web-Oberfläche läuft mit strikter Content-Security-Policy: nur eigene Quellen (`'self'`), keine Inline-Skripte, keine externen Schriften oder CDNs. Fremde Seiten dürfen ORA Music nicht einbetten (`frame-ancestors 'none'`). Spotify läuft in einem eigenen Fenster und braucht deshalb keine Ausnahme.
- Cover-URLs für Android Auto sind HMAC-signiert (`sig`). Der Schlüssel liegt in `/data/cover.key`.
- Login: nach 5 Fehlversuchen kommt 429.

**Proxy-Header**
- `X-Forwarded-*` gilt nur für Verbindungen von `ORA_TRUSTED_PROXIES`.

**Geheimnisse**
- Das Passwort steht nur in `.env` bzw. in einer Secret-Datei.
- In der App liegt das Token im Android-Keystore (EncryptedSharedPreferences) und ist vom Backup ausgeschlossen.
- Die APK enthält keine Zugangsdaten.
- Es gibt kein Access-Log, die Logs enthalten keine Tokens.
