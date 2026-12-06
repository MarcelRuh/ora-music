# ora-music – Anleitung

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
   - `ORA_TRUSTED_PROXIES` und `ORA_PUBLIC_URL`: siehe Abschnitt 5.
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
   - bei Bedarf `ORA_TRUSTED_PROXIES` und `ORA_PUBLIC_URL`.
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
ORA_PUBLIC_URL=https://music.example.org
ORA_TRUSTED_PROXIES=192.168.1.10
```

- `X-Forwarded-For` und `X-Forwarded-Proto` wertet der Server **nur** aus, wenn die Verbindung von diesen IPs kommt. Header anderer Absender werden ignoriert.
- Läuft NPM auf demselben Docker-Host und zielt auf `192.168.1.20:8780`, kommt die Verbindung vom Gateway des ora-music-Netzes. Diese IP liefert:
  `sudo docker network inspect ora-music_default -f '{{(index .IPAM.Config 0).Gateway}}'`
- Eine falsche IP öffnet keine Lücke. Die Login-Sperre zählt Fehlversuche dann aber pro Proxy statt pro Gerät.

Der Spotify-OAuth-Rücksprung läuft immer über `ORA_PUBLIC_URL + /api/spotify/callback`, also über die öffentliche HTTPS-Domain.

## 6. Android-App und Android Auto

**Installation**
- Debug-APK `app-debug.apk` installieren (Paket `app.oramusic.debug`, minSdk 26 = Android 8). Dafür „Installation aus unbekannten Quellen“ erlauben.

**Anmeldung**
- Server-Adresse, Benutzername und Passwort eingeben.
- Bei `http://` außerhalb privater Netze warnt die App. Unterwegs immer die HTTPS-Domain verwenden.

**Ordner**
- Im Tab *Bibliothek* oben zwischen **Alben** (nach Tags) und **Ordner** (nach Dateien im Musikordner) wählen.
- Ordner antippen öffnet ihn; die Pfadleiste („Musik › Remix1 › …“), der Zurück-Pfeil und die Zurück-Geste führen wieder nach oben.
- **Ordner abspielen** spielt alle Titel direkt in diesem Ordner, ein einzelner Titel startet den Ordner ab dieser Stelle. Titel ohne Tags erscheinen mit ihrem Dateinamen.

**Wiedergabe**
- Media3/ExoPlayer mit MediaLibraryService: Benachrichtigung, Sperrbildschirm, Bluetooth- und Lenkradtasten.
- Bei einem Anruf oder einer Navigationsansage pausiert die App bzw. wird leiser (Audiofokus).
- Bricht die Verbindung ab, erscheint ein Hinweis mit **„Fortsetzen“**. Die Wiedergabe geht dann an derselben Stelle weiter.

**Android Auto**
- Die App erscheint als Medien-App. Navigation: *Alben* → Album → Titel oder *Ordner* → z. B. *Remix1* → Titel. Tippt man einen Titel an, kommt das ganze Album bzw. der ganze Ordner ab diesem Titel in die Warteschlange; per Lenkrad überspringen.
- Angemeldet wird nur am Handy. Spotify-Inhalte zeigt ora-music im Auto bewusst nicht (siehe Abschnitt 7).
- Sideload-Apps zeigt Android Auto erst, wenn in der Android-Auto-App die **Entwickleroptionen** aktiv sind (Version 10× antippen) und dort **„Unbekannte Quellen“** eingeschaltet ist.

**Selbst bauen**

```sh
cd android
ANDROID_HOME=$HOME/android-sdk ./gradlew assembleDebug testDebugUnitTest --no-daemon
```

## 7. Spotify (offizieller Weg)

Der Server gibt **keinen Spotify-Ton** selbst aus. Spotify läuft auf zwei offiziellen Wegen – beide **ohne Spotify-App** (Authorization Code + PKCE, ohne Client-Secret). Lokale Musik funktioniert ganz ohne Spotify-Konto.

- **Web-Oberfläche:** Der Browser wird über das offizielle **Web Playback SDK** selbst zum Spotify-Gerät („ora-music (Browser auf System)“). Eine Spotify-App oder ein Launcher ist nicht nötig.
- **Android-App:** Die App lädt dasselbe Web Playback SDK in einer unsichtbaren WebView und wird damit selbst zum Spotify-Gerät („ora-music (<Handyname>)“). Suche, Neuerscheinungen, Playlists und Lieblingssongs laufen über die **Web API** des Servers. Eine Spotify-App ist nicht nötig; andere Connect-Geräte lassen sich zusätzlich fernsteuern.

| Ort | Wer gibt den Ton aus? | Wo wird gesteuert? |
|---|---|---|
| Browser (PC) | Der Browser selbst (Web Playback SDK) | Web-Oberfläche, Bereich *Spotify*: Suche, Entdecken, Bibliothek, Player unten |
| Handy | **Die ora-music-App selbst** (Web Playback SDK in der App). Optional weiter: Spotify-App oder anderes Connect-Gerät. | ora-music-Tab *Spotify*: Suche, Neu, Playlists, Lieblingssongs, Player mit Pause/Vor/Zurück/Vorspulen, Benachrichtigung. „Hierher holen“ übernimmt eine laufende Wiedergabe. |
| Server | Nur ein **offizieller Spotify-Client oder Connect-Lautsprecher** am Server, angemeldet mit demselben Premium-Konto. Er erscheint dann in der Geräteliste, „Hier abspielen“ überträgt die Wiedergabe. Der Linux-Desktop-Client existiert (deb/snap), wird von Spotify aber „nicht aktiv unterstützt“. Ohne ihn ist der Server **kein** Spotify-Ziel. | ora-music-Tab *Spotify* |
| Auto | Die Spotify-App auf dem Handy | Der **eigene Spotify-Eintrag** in Android Auto. ora-music zeigt im Auto keine Spotify-Inhalte (Policy III.5/III.7). |

**Gründe (Stand 12/2026)**
- **Web Playback SDK:**
  - Es braucht Premium und einen Desktop-Browser mit Widevine (Chrome, Edge, Firefox, Safari).
  - Die Seite muss über **https** laufen (z. B. hinter dem Nginx Proxy Manager) oder über `http://localhost`. Über `http://<LAN-IP>:8780` blockiert der Browser die Wiedergabe; dann bleibt das Steuern anderer Geräte.
  - Mobile Browser werden offiziell nicht unterstützt; im Handy-Browser ist der Web-Player daher nur Fernbedienung. **Die Android-App** lädt das SDK in einer eigenen WebView von einer sicheren Adresse (`https://appassets.androidplatform.net`) und braucht dafür Widevine im Android-System WebView (bei Geräten mit Play Store vorhanden). Klappt das auf einem Gerät nicht, zeigt die App den Grund und „Erneut starten“.
  - In der App läuft Spotify mit einer eigenen Benachrichtigung („Spotify in ora-music“). Lokale Musik und Spotify pausieren sich gegenseitig, es spielt immer nur eins.
  - Kommerzielle Nutzung ist ohne Genehmigung nicht erlaubt.
- Im Development Mode liefert die Suche höchstens **10 Treffer** pro Art (Titel, Alben, Playlists).
- Die Developer Policy verbietet Sprachsteuerung (III.3), die Integration mit Streams anderer Dienste (III.5) und das Mischen von Inhalten (III.7). Sie erlaubt nur Premium und private Nutzung (III.10, IV.1).
- Deshalb bleibt Spotify in einem eigenen Tab und gelangt nicht in die Media-Session, nicht ins Auto und nicht in die Sprachsuche.
- Die Transfer-API braucht Premium, den Scope `user-modify-playback-state` und genau eine `device_id`.
- **Development Mode:**
  - Der Owner braucht Premium.
  - Höchstens 5 Nutzer, jeder muss im Dashboard unter *User Management* eingetragen sein; andere bekommen 403.
  - Extended Quota gibt es seit 15.05.2025 nur für Organisationen.

**Einrichtung**
1. Auf <https://developer.spotify.com/dashboard> eine App anlegen (API: *Web API*).
2. Als Redirect URI genau `https://music.example.org/api/spotify/callback` eintragen.
3. Unter *User Management* das eigene Konto eintragen.
4. Die Client-ID in `.env` als `ORA_SPOTIFY_CLIENT_ID` eintragen und den Container neu starten. Das Client-Secret wird nicht gebraucht.
5. **Verbinden:** in der Web-Oberfläche unter *Spotify* bzw. *Verwaltung* oder in der App im Tab *Spotify* auf **„Mit Spotify verbinden“** und bei Spotify anmelden.
   - Wer Spotify vor diesem Update verbunden hat, muss **einmal neu verbinden**, weil neue Berechtigungen dazukommen (`streaming`, Bibliothek lesen/ändern, Künstlern folgen, zuletzt gehört, Top-Titel). Die Oberfläche zeigt dann „Neu verbinden“.
6. **Im Browser:** Titel, Album oder Playlist anklicken. Der Ton kommt direkt aus dem Browser. Mit **„Wiedergabe hierher holen“** übernimmt der Browser eine laufende Wiedergabe von einem anderen Gerät. Unter *Geräte* lässt sie sich wieder an Handy oder Lautsprecher abgeben.
7. **In der App:** Tab *Spotify* öffnen. Sobald „Bereit“ steht, Titel, Album oder Playlist antippen – der Ton kommt direkt aus dem Handy. Mit **„Hierher holen“** übernimmt die App eine laufende Wiedergabe von einem anderen Gerät; unter *Geräte* lässt sie sich mit „Dort abspielen“ wieder abgeben. Wer die App schon vorher verbunden hatte, tippt einmal auf **„Spotify neu verbinden (Wiedergabe freischalten)“**.

Quellen:
- [Web Playback SDK](https://developer.spotify.com/documentation/web-playback-sdk)
- [Web-API-Änderungen Development Mode 2026](https://developer.spotify.com/documentation/web-api/tutorials/february-2026-migration-guide)
- [Developer Policy](https://developer.spotify.com/policy)
- [Quota Modes](https://developer.spotify.com/documentation/web-api/concepts/quota-modes)
- [Extended Access 2025](https://developer.spotify.com/blog/2025-04-15-updating-the-criteria-for-web-api-extended-access)
- [Transfer Playback](https://developer.spotify.com/documentation/web-api/reference/transfer-a-users-playback)
- [Spotify für Linux](https://www.spotify.com/de/download/linux/)

## 8. Web-Oberfläche (Web-Player und Verwaltung)

Der Server liefert eine Web-Oberfläche mit, es muss nichts zusätzlich installiert werden.

1. Im Browser `http://<LAN-IP>:8780/` öffnen (hinter dem Nginx Proxy Manager `https://<domain>/`).
2. Mit `ORA_ADMIN_USER` und `ORA_ADMIN_PASSWORD` anmelden. Die Sitzung bleibt 90 Tage gültig.
3. **Web-Player:** Alben, Ordner, Interpreten, Titel und Suche. Unter **Ordner** sieht man die lokale Musik wie im Dateisystem (z. B. *Remix1* mit seinen Liedern), mit Pfadleiste, „Ordner abspielen“ und Unterordnern. Unten rechts wählt man das Ziel:
   - **Dieser Browser** – der Titel wird in den Browser gestreamt (Vorspulen, Lautstärke, Warteschlange). Nach dem Neuladen geht es an derselben Stelle weiter.
   - **Server-Lautsprecher** – der Server spielt über mpv; der Browser ist dann nur Fernbedienung.
   - Tastatur: Leertaste = Play/Pause.
4. **Spotify:** spielt Spotify direkt im Browser ab, ganz ohne Spotify-App. Der Player unten steuert dann Spotify und färbt sich grün (siehe Abschnitt 7).
   - **Suchen:** Im Spotify-Bereich sucht das Suchfeld oben bei Spotify (Titel, Künstler, Alben, Playlists, mit Filter und „Mehr laden“).
   - **Entdecken:** Neuerscheinungen, zuletzt gehört, deine Top-Titel und Top-Künstler (4 Wochen, 6 Monate, 1 Jahr).
   - **Bibliothek:** deine Playlists, Lieblingssongs, gespeicherten Alben und gefolgten Künstler.
   - **Künstler-, Album- und Playlist-Seiten:** abspielen, ab einem Titel starten, mit dem Herz speichern bzw. folgen, Titel in die Warteschlange.
   - **Geräte & Konto:** Geräteliste und „Wiedergabe hierher holen“.
   - Grenzen des Spotify Development Mode: je Suchseite höchstens 10 Treffer; „Beliebte Titel“ eines Künstlers kommen aus der Suche; bei fremden Playlists (z. B. von Spotify) zeigt Spotify keine Titelliste, „Abspielen“ geht trotzdem.
5. **Verwaltung** (`/admin` bzw. Menüpunkt *Verwaltung*):
   - Server: Version, Server-Lautsprecher verfügbar ja/nein, Spotify eingerichtet ja/nein.
   - Bibliothek: Anzahl Titel/Alben, letzter Scan, Musikordner lesbar, **Bibliothek neu einlesen**.
   - Spotify verbinden bzw. trennen.
   - **Passwort ändern:** das neue Passwort gilt sofort; alle anderen Geräte (Handy, andere Browser) werden abgemeldet.
   - **Angemeldete Geräte:** alle App- und Browser-Sitzungen mit letzter Nutzung, einzeln abmelden oder „alle anderen abmelden“.

**Passwort vergessen:** In ZimaOS bzw. `.env` einen *neuen* Wert für `ORA_ADMIN_PASSWORD` eintragen und den Container neu starten. Nur ein geänderter Wert ersetzt das in der Oberfläche gesetzte Passwort; dabei werden alle Geräte abgemeldet. Bleibt der Wert gleich, gilt weiter das zuletzt in der Oberfläche gesetzte Passwort.

## 9. Sicherheit

**Anmeldung**
- Alle Endpunkte außer `/healthz`, `/api/info`, `/api/auth/login` und `/api/auth/session` verlangen eine Anmeldung: in der App ein Bearer-Token, im Browser das Sitzungs-Cookie. Das gilt auch für Streams und die Fernsteuerung.
- Das Browser-Cookie `ora_session` ist HttpOnly und SameSite=Lax, hinter https zusätzlich `Secure`. Ändernde Anfragen aus dem Browser brauchen den Header `X-Ora-Web: 1` (Schutz vor CSRF).
- Die Web-Oberfläche läuft mit strikter Content-Security-Policy: nur eigene Skripte, keine Inline-Skripte. Ausnahme ist das offizielle Spotify-SDK von `sdk.scdn.co`; dazu sind Spotify-Cover und die Verbindungen zu `*.spotify.com` erlaubt.
- Das Spotify-Zugriffstoken für den Browser gibt `/api/spotify/token` nur an angemeldete Sitzungen aus (ohne Cache, etwa 1 h gültig). Das Refresh-Token verlässt den Server nie.
- Cover-URLs für Android Auto sind HMAC-signiert (`sig`). Der Schlüssel liegt in `/data/cover.key`.
- Login: nach 5 Fehlversuchen kommt 429.

**Proxy-Header**
- `X-Forwarded-*` gilt nur für Verbindungen von `ORA_TRUSTED_PROXIES`.

**Geheimnisse**
- Das Passwort steht nur in `.env` bzw. in einer Secret-Datei.
- Spotify-Tokens liegen in `/data`.
- In der App liegt das Token im Android-Keystore (EncryptedSharedPreferences) und ist vom Backup ausgeschlossen.
- Die APK enthält keine Zugangsdaten.
- Es gibt kein Access-Log, die Logs enthalten keine Tokens.
