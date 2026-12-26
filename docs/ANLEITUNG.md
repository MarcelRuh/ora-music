# ORA Music – Anleitung

Kurzfassung in der [README](../README.md). Hier stehen die Details.

## 1. Image bauen und bereitstellen

ORA Music ist ein Linux-Container für Server und NAS mit Docker und Docker Compose. Das fertige Image `ghcr.io/marcelruh/ora-music` gibt es für amd64 und arm64. Ob ein bestimmtes NAS passt, hängt von CPU und Docker-Version ab. Eine Liste geprüfter Modelle gibt es nicht.

**Schneller Einstieg mit fertigem Image**

1. Die [`compose.yaml`](../compose.yaml) in einen eigenen Ordner kopieren und dort Passwort, Musikordner und Datenordner eintragen.
2. In diesem Ordner `sudo docker compose up -d` ausführen.
3. Im Browser `http://<LAN-IP>:8780/` öffnen und anmelden.

Die einzelnen Schritte mit Beispielpfaden stehen in [Abschnitt 2](#2-docker-compose). Unter ZimaOS kannst du dieselbe Datei auch im Dashboard importieren ([Abschnitt 4](#4-zimaos)).

GitHub Actions baut das Image bei jeder Änderung an `server/` und zusätzlich jeden Montag neu (Tags `latest`, `2.0.0`, Commit-SHA, bei Git-Tags `v*` auch die Version).

Der Container startet kurz als root, gibt `/data` dem Benutzer 1000:1000 und läuft dann ohne Root-Rechte weiter. Mit `user:` in Compose startet er direkt als dieser Benutzer.

**Selbst bauen (optional)**

Der lokale Build verwendet `server/Dockerfile` (Basis `python:3.12.12-slim-bookworm`, mit Healthcheck auf `/healthz`). Konfiguration und Start stehen in Abschnitt 2 unter „Lokal bauen“.

```sh
sudo docker build -t ora-music-server:2.0.0 ./server     # oder: sudo docker compose -f compose.local.yaml build
```

Für eine neue lokale Version das Image mit einem neuen Tag bauen und `ORA_IMAGE_TAG` in `.env` anpassen. Ein Rollback geht durch Zurücksetzen des Tags.

**Selbst gebautes Image auf einen anderen Host übertragen** (für das fertige Image nicht nötig):

```sh
# auf dem Build-Rechner (gleiche CPU-Architektur wie das Ziel, z. B. amd64)
sudo docker save ora-music-server:2.0.0 | gzip > ora-music-server-2.0.0.tar.gz
# auf dem Ziel
sudo docker load -i ora-music-server-2.0.0.tar.gz
```

In der dortigen Compose-Datei dann `image: ora-music-server:2.0.0` eintragen. Für ARM-Geräte auf dem Ziel selbst bauen oder `docker buildx build --platform linux/arm64 …` verwenden.

**App im Image:** Das fertige Image von GitHub enthält die aktuelle Android-App (für Updates in der App und den Download in der Verwaltung). Die APK liegt nicht auf `main`, sondern auf dem Zweig `app-release`; die CI holt sie beim Bauen und prüft die Prüfsumme gegen `server/apk/release.json`. Ein **lokal** gebautes Image enthält sie nur, wenn man sie vorher holt:

```sh
git fetch origin app-release && git show FETCH_HEAD:ora-music.apk > server/apk/ora-music.apk
```

Ohne APK läuft der Server ganz normal, bietet nur kein App-Update an. Mit `ORA_APK_DIR` lässt sich ein eigener Ordner einbinden (Details in `server/apk/README.md`).

## 2. Docker Compose

| Datei | Zweck |
|---|---|
| `compose.yaml` = `zimaos/ora-music.compose.yaml` | Eigenständige Vorlage mit dem fertigen Image für Docker Compose und den optionalen ZimaOS-Import, ohne `.env` und ohne lokalen Build |
| `compose.local.yaml` | Image lokal bauen, Werte aus `.env` |
| `compose.audio.yaml` | Zusatz zu `compose.local.yaml` für die Soundkarte (Abschnitt 3) |

**Fertiges Image**

Voraussetzung ist Docker mit dem Compose-Plugin. `sudo docker compose version` muss eine Version ausgeben. Im Beispiel liegt die Musik in `/srv/music`, die Compose-Datei in `/srv/ora-music` und die Datenbank in `/srv/ora-music/data`. Beide Host-Pfade sind frei wählbar.

1. Den Ordner für ORA anlegen. Vorhandene Ordner bleiben dabei unverändert.

   ```sh
   sudo mkdir -p /srv/ora-music/data
   cd /srv/ora-music
   ```

   Der Musikordner muss ebenfalls vorhanden sein. Nur wenn es noch keinen gibt, legt `sudo install -d -o 1000 -g 1000 /srv/music` einen neuen an, in den ORA auch Downloads speichern kann.
2. Bei einer Neuinstallation die [`compose.yaml` öffnen](https://raw.githubusercontent.com/MarcelRuh/ora-music/main/compose.yaml) und den Inhalt in eine neue Datei kopieren. Mit `sudo nano compose.yaml` kannst du sie auch dann anlegen, wenn der Ordner root gehört. Nach dem Speichern mit `sudo chmod 600 compose.yaml` den Zugriff auf den Besitzer beschränken. Eine vorhandene Datei mit eigenen Einstellungen behalten.

3. Die Werte in der Datei anpassen, etwa mit `sudo nano compose.yaml`.
   - Hinter `ORA_ADMIN_PASSWORD=` ein eigenes Passwort mit 8 bis 4096 Zeichen eintragen. Eine Neuinstallation startet ohne Passwort nicht. Ein `$` im Passwort als `$$` schreiben. Enthält es Leerzeichen oder `#`, die ganze Angabe nach dem Listenstrich in einfache Anführungszeichen setzen.
   - Unter `volumes` bei `source` die eigenen Host-Pfade eintragen. Die Pfade mit `/DATA/` in der Vorlage sind nur Beispiele. `/music` und `/data` bei `target` sind die Pfade im Container und bleiben so.

     ```yaml
     volumes:
       - source: /srv/music
         target: /music
         type: bind
       - source: /srv/ora-music/data
         target: /data
         type: bind
     ```

   - `ORA_TRUSTED_PROXIES=` ohne Reverse-Proxy leer lassen (siehe Abschnitt 5).
   - Ist Port 8780 auf dem Host belegt, bei `published` einen anderen eintragen und diesen auch in der Browser-Adresse verwenden. `target` bleibt 8780.
4. Mit `sudo docker compose up -d` starten. Nach kurzer Zeit muss `sudo docker compose ps` den Status `healthy` zeigen. Falls nicht, hilft `sudo docker compose logs`.
5. Im Browser `http://<LAN-IP>:8780/` öffnen und mit `admin` und dem eigenen Passwort anmelden.

Die Vorlagen verwenden einen Init-Prozess und verhindern über `no-new-privileges` zusätzliche Rechte beim Start von Programmen. Docker rotiert das Containerprotokoll nach 10 MB und behält bis zu drei Dateien. Wer bereits eine eigene Compose-Datei nutzt, kann diese Einstellungen einzeln übernehmen.

Für Updates im selben Ordner `sudo docker compose pull` und dann `sudo docker compose up -d` ausführen. Konto, Playlists und Einstellungen bleiben im Datenordner erhalten.

**Zugriffsrechte beim fertigen Image**

- **Datenordner** – Für `/data` einen eigenen Ordner verwenden, den keine andere App nutzt. Gehört er nicht UID und GID 1000, übergibt der Container ihn beim Start samt Inhalt an diesen Benutzer.
- **Musikordner** – Zum Abspielen genügen Leserechte für UID 1000. Downloads (Abschnitt 9) brauchen auch Schreibrechte, und der Ordner darf nicht mit `read_only: true` oder `:ro` eingebunden sein. Fehlen die Schreibrechte, sind nur die Downloads gesperrt. Das Log meldet dann „/music ist für UID 1000 nicht beschreibbar“.
- **Anderer Benutzer** – Gehört die Musik einem anderen Benutzer ohne Root-Rechte, kann der Container direkt mit dessen Kennung laufen. `stat -c '%u:%g' /srv/music` zeigt sie an. Beim Dienst `ora-music` dann `user: "<UID>:<GID>"` ergänzen. Der Container ändert in diesem Fall keine Besitzer, deshalb muss dieser Benutzer den Datenordner schon vor dem Start beschreiben können.
- **`ORA_MUSIC_CHOWN`** – Normalerweise bleibt der Wert auf `false`. Mit `true` übergibt der Container bei jedem Start **alle** Dateien im Musikordner an UID und GID 1000. Freigaben und andere Apps können dadurch den Zugriff verlieren.

**Bestehende Daten übernehmen**

Der Host-Pfad für `/data` muss auf den bisherigen Datenordner zeigen. Dort liegen Konto, Favoriten, Playlists und Einstellungen. Mit einem leeren Ordner beginnt ORA von vorn. Vor einem Wechsel den alten Container stoppen und den Datenordner sichern. Zwei Container dürfen nie gleichzeitig denselben Datenordner verwenden.

Auch die bisherigen Werte für `ORA_ADMIN_USER`, `ORA_ADMIN_PASSWORD`, `ORA_TRUSTED_PROXIES`, `ORA_MUSIC_CHOWN`, `user`, eigene Zusatzvariablen (z. B. `ORA_SUBSONIC=off`) und Audio-Freigaben übernehmen. Ein neues Admin-Passwort meldet alle Geräte des Admin-Kontos ab. Bleibt das Feld beim bestehenden Konto leer, gilt das bisherige Passwort weiter.

**Lokal bauen**

1. Im Repository mit `cp .env.example .env` die lokale Konfiguration anlegen und die folgenden Werte prüfen. Die Host-Pfade darin sind nur Beispiele. Eine vorhandene `.env` behalten.
   - `ORA_MUSIC_HOST_DIR` zeigt auf den Musikordner, z. B. `/srv/music`. Für reine Wiedergabe kann man in `compose.local.yaml` am Musik-Volume `:ro` anhängen.
   - `ORA_DATA_HOST_DIR` enthält SQLite-Datenbank, Cover-Cache und Schlüssel, z. B. `/srv/ora-music/data`.
   - In `ORA_ADMIN_PASSWORD` ein eigenes Passwort mit 8 bis 4096 Zeichen setzen. In der `.env` Werte mit `$` in einfache Anführungszeichen setzen. Alternativ `ORA_ADMIN_PASSWORD_FILE` mit einer eingebundenen Datei verwenden.
   - `ORA_TRUSTED_PROXIES` ist in Abschnitt 5 erklärt.
2. Den Datenordner für UID und GID 1000 anlegen oder `PUID` und `PGID` anpassen. Für einen neuen Datenordner eignet sich `sudo install -d -o 1000 -g 1000 /srv/ora-music/data`. Bei vorhandenen Daten `PUID` und `PGID` auf den bisherigen Besitzer setzen. Für Downloads braucht der Benutzer auch Schreibrechte im Musikordner.
3. Image bauen (Abschnitt 1) und starten mit `sudo docker compose -f compose.local.yaml up -d`. `sudo docker compose -f compose.local.yaml ps` muss `healthy` zeigen.
4. Für Updates das neue Image bauen, den Tag in `.env` setzen und `sudo docker compose -f compose.local.yaml up -d` ausführen. Daten und Einstellungen bleiben in `ORA_DATA_HOST_DIR` erhalten.

**Umstieg von der früheren `compose.yaml` mit `.env`**

Die lokale Variante heißt jetzt `compose.local.yaml`. Vor dem nächsten Start entweder `-f compose.local.yaml` verwenden oder `COMPOSE_FILE=compose.local.yaml` in der vorhandenen `.env` ergänzen. Andernfalls verwendet Compose die Vorlage für das fertige Image mit ihren Beispielpfaden und leerem Passwort.

Die neue `.env.example` enthält diese Zeile bereits. Damit genügt `sudo docker compose up -d`. Mit Soundkarte unter Linux `COMPOSE_FILE=compose.local.yaml:compose.audio.yaml` eintragen.

**Nie `docker compose down -v`** verwenden.

**Neue Songs erkennen (Live-Erkennung):** Der Server überwacht den Musikordner samt Unterordnern (Linux-inotify). Neue, geänderte, umbenannte oder gelöschte Songs erscheinen etwa 2 Sekunden nach dem Kopieren in der Bibliothek; geöffnete Ansichten (Ordner, Alben, Interpreten, Titel) laden sich selbst nach. Große Kopiervorgänge werden gebündelt (gescannt wird, sobald 2 s Ruhe ist, spätestens alle 20 s).
- `ORA_WATCH` (Standard `on`): `off` schaltet die Live-Erkennung ab.
- `ORA_SCAN_INTERVAL` (Standard 120 s): nur noch Rückfall, z. B. wenn der Musikordner eine Netzwerk-Freigabe (SMB/NFS) ist – dort meldet der Kernel Änderungen anderer Rechner nicht.
- Sehr große Sammlungen mit zehntausenden Ordnern: Meldet das Log „Live-Erkennung: zu viele Ordner für inotify“, auf dem Host `fs.inotify.max_user_watches` erhöhen (z. B. `sudo sysctl fs.inotify.max_user_watches=524288`). Bis dahin greift der Intervall-Scan.

Git ignoriert `.env` und `data/`. Ausgefüllte Kopien der `compose.yaml` gehören außerhalb des Repositorys.

## 3. Server-Lautsprecher (optional, Audio-Hardware)

Ohne Soundkarte läuft alles außer der Server-Wiedergabe. Die App zeigt dann „Server-Lautsprecher nicht verfügbar: Keine Soundkarte im Container (/dev/snd nicht freigegeben).“

**Fertiges Image**

In der eigenen `compose.yaml` den auskommentierten Block `devices`/`group_add` aktivieren. Das gilt auch für den ZimaOS-Import. Kartennummer und Gruppen-ID mit den ersten beiden Befehlen unten ermitteln und anpassen, danach den Container neu erstellen. Die verfügbaren Ausgänge zeigt `sudo docker exec ora-music mpv --audio-device=help`.

**Lokaler Build**

```sh
aplay -l                               # Karte/Gerät bestimmen, z. B. card 1, device 0
stat -c %g /dev/snd/pcmC1D0p           # Gruppen-ID der Audio-Geräte -> ORA_AUDIO_GID in .env
sudo docker compose -f compose.local.yaml -f compose.audio.yaml up -d
sudo docker compose -f compose.local.yaml -f compose.audio.yaml exec ora-music mpv --audio-device=help   # verfügbare Ausgänge
```

- Ist der Standardausgang falsch, `ORA_AUDIO_DEVICE` setzen, z. B. `alsa/plughw:CARD=PCH,DEV=0`.
- Wer nur eine Karte freigeben will, ersetzt `/dev/snd` in `compose.audio.yaml` durch die drei auskommentierten Einzelknoten.
- Belegt PulseAudio oder PipeWire die Karte auf dem Host, ist sie für den Container blockiert.

Der Server spielt eigenständig mit mpv. App schließen oder Handy ausschalten beendet die Wiedergabe nicht. Wechselt man in der App auf „Dieses Gerät“, läuft der Server weiter, bis er dort pausiert wird.

## 4. ZimaOS

ZimaOS ist eine optionale Variante. Dort lässt sich die Vorlage im Dashboard importieren, statt sie auf der Kommandozeile zu starten. Für andere Systeme gilt [Abschnitt 2](#2-docker-compose).

1. Eine private Kopie der [Importvorlage](../zimaos/ora-music.compose.yaml) anlegen und vor dem ersten Start anpassen. Sie ist identisch mit der [`compose.yaml`](../compose.yaml).
   - Hinter `ORA_ADMIN_PASSWORD=` ein eigenes Passwort mit 8 bis 4096 Zeichen eintragen. Eine Neuinstallation startet mit leerem Passwort nicht. In der YAML ein `$` als `$$` schreiben. In einem reinen Passwortfeld das tatsächliche Passwort verwenden.
   - Unter `source` für das Ziel `/music` den eigenen Musikordner eintragen, z. B. `/DATA/Media/Music`.
   - Unter `source` für `/data` den Datenordner angeben, z. B. `/DATA/AppData/ora-music`. Beide Ordner vorher anlegen, falls sie fehlen.
   - `ORA_TRUSTED_PROXIES=` ohne Reverse-Proxy leer lassen (siehe Abschnitt 5).
2. Im ZimaOS-Dashboard **App Store → „+“ / Benutzerdefinierte App installieren → Import** wählen, die YAML einfügen und installieren. ZimaOS lädt `ghcr.io/marcelruh/ora-music:latest` direkt.
3. Für die Soundkarte den auskommentierten `devices`/`group_add`-Block in der YAML aktivieren (Abschnitt 3).
4. Für Downloads (Abschnitt 9) braucht UID 1000 Schreibrechte im Musikordner. Was dabei für Musik- und Datenordner gilt, steht in Abschnitt 2 unter „Zugriffsrechte beim fertigen Image“.
5. Für Updates in ZimaOS das Image `ghcr.io/marcelruh/ora-music:latest` neu ziehen. Das Image wird jeden Montag neu gebaut, damit yt-dlp mit YouTube Schritt hält.

**Bestehende Installation**

Ein Neuimport ist unnötig. Wer die Vorlage trotzdem übernimmt, behält beide Host-Pfade und die bisherigen Werte bei. Insbesondere `/data` muss auf den bisherigen Ordner zeigen. Einzelheiten stehen in Abschnitt 2 unter „Bestehende Daten übernehmen“.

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

**In der Compose-Datei bzw. `.env`**

```sh
ORA_TRUSTED_PROXIES=192.168.1.10
```

- `X-Forwarded-For` und `X-Forwarded-Proto` wertet der Server **nur** aus, wenn die Verbindung von diesen IPs kommt. Header anderer Absender werden ignoriert.
- Maßgeblich ist die direkte Quell-IP, die der Container bei der Verbindung vom Proxy sieht. Auf einem anderen Gerät ist das meist dessen LAN-IP. Auf demselben Docker-Host hängt die Adresse vom Netzaufbau ab.
- Ein Docker-Gateway nur dann als vertrauenswürdig eintragen, wenn ausschließlich der Proxy Port 8780 über diese Adresse erreichen kann.
- Fehlt die richtige IP, zählt die Login-Sperre Fehlversuche pro Proxy statt pro Gerät, und das Browser-Cookie bekommt kein `Secure`.

## 6. Android-App und Android Auto

**Update von 1.5.0 auf 2.0.0**
Den Container für die Sicherung anhalten und den vollständigen Datenordner an einen anderen Ort kopieren. Die automatische Sicherung in ORA ersetzt diese Kopie nicht. 2.0.0 erweitert das Datenbankschema. Ein Rückwechsel auf 1.5.0 erfordert den alten Datenstand. Bisherige Favoriten und Listen gehören nach dem Update zum Admin-Konto. Beim ersten Start liest ORA im Hintergrund auch Genres ein. Den Server mit demselben Datenordner und denselben Einstellungen aktualisieren, den Webplayer neu laden und das angebotene Update in der Android-App installieren. Die App kann installiert bleiben. Browser-Sitzungen, die bereits 90 Tage alt sind, erfordern eine neue Anmeldung. App-Sitzungen haben diese Frist nicht.

**Installation**
- `ORA-Music-2.0.0.apk` installieren (Paket `app.oramusic`, signierte Release-App, minSdk 26 = Android 8). Dafür „Installation aus unbekannten Quellen“ erlauben. Die APK gibt es auch in der Web-Verwaltung unter **Android-App → „APK herunterladen“**.
- **Einmaliger Wechsel von der Debug-App (bis 1.1.0):** Die alte App hieß intern `app.oramusic.debug`, die neue `app.oramusic`. Android behandelt sie als zwei Apps, deshalb:
  1. Neue APK installieren (die alte bleibt vorerst daneben).
  2. Die neue App öffnen und neu anmelden. Favoriten und Playlists liegen auf dem Server und sind sofort da.
  3. Die alte „ORA Music“ deinstallieren (Einstellungen → Apps; die alte ist die mit der älteren Version 1.1.0).
  4. Android Auto: unter **„Launcher anpassen“** die neue ORA Music wieder einblenden.
- Ab jetzt kommen neue Versionen als Update über den Server (siehe unten). Anmeldung, Einstellungen und Downloads bleiben dabei erhalten.

**Anmeldung**
- Server-Adresse, Benutzername und Passwort eingeben.
- Seit 1.4.0 verlangt die App für öffentliche Adressen HTTPS. HTTP ist nur direkt im vertrauenswürdigen Heimnetz erlaubt, etwa mit einer privaten IP oder einem `.local`-Namen, der auf eine private Adresse zeigt. Bei einem Proxy oder einer öffentlichen Adresse die HTTPS-Adresse direkt eingeben. Die App folgt keinem Wechsel zwischen HTTP und HTTPS.
- Lokale Namen wie `nas.fritz.box`, `server.home` und `zima.internal` funktionieren bei direkter Verbindung zu privaten Adressen. Löst ein Heimnetzname auf eine private IPv4-Adresse und eine öffentliche IPv6-Adresse auf, nutzt die App die private Adresse.
- Bei einer gespeicherten öffentlichen HTTP-Adresse oder einer Tailscale-Adresse im Bereich `100.64.0.0/10` brauchst du ab 1.4.0 eine funktionierende HTTPS-Adresse. Prüfe sie vor dem Wechsel. **Abmelden entfernt lokale Downloads.** Bei einem Adresswechsel müssen die gewünschten Titel erneut heruntergeladen werden.
- Wenn du ab Android 17 einen Server im Heimnetz verwendest, tippe auf **„Zugriff auf Server im Heimnetz erlauben“** und bestätige den Android-Dialog. Nach einem Update findest du die Schaltfläche bei Verbindungsproblemen auch in der Bibliothek. Falls Android nicht erneut fragt, öffne die App-Berechtigungen für ORA Music und erlaube den Zugriff auf das lokale Netzwerk. Zum Offline-Hören brauchst du diese Freigabe nicht.

**Ordner**
- Die App startet im Tab **Ordner**: die Musik so, wie sie im Musikordner liegt. Alben (nach Tags) gibt es im Tab *Alben*.
- Ordner antippen öffnet ihn; die Pfadleiste („Musik › Remix1 › …“), der Zurück-Pfeil und die Zurück-Geste führen wieder nach oben.
- **Ordner abspielen** spielt alle Titel direkt in diesem Ordner, ein einzelner Titel startet den Ordner ab dieser Stelle. Titel ohne Tags erscheinen mit ihrem Dateinamen.

**Wiedergabe**
- Media3/ExoPlayer mit MediaLibraryService: Benachrichtigung, Sperrbildschirm, Bluetooth- und Lenkradtasten.
- Bei einem Anruf oder einer Navigationsansage pausiert die App bzw. wird leiser (Audiofokus).
- Bricht die Verbindung ab, erscheint ein Hinweis mit **„Fortsetzen“**. Die Wiedergabe geht dann an derselben Stelle weiter.
- Im Player gibt es links **Zufall** (an/aus) und rechts **Wiederholen** (aus → alle Titel → aktueller Titel, Symbol mit „1“). Aktive Knöpfe sind farbig, darunter steht der Modus.

**Wiedergabe-Einstellungen (⋮ → „Wiedergabe“)**
- **Lautstärke angleichen** (Standard an): Alle Titel klingen etwa gleich laut, auch beim Mischen von leisen alten und lauten neuen Aufnahmen. Der Server liefert dafür je Titel einen Wert (aus ReplayGain-Tags oder eigener Messung, Ziel −14 LUFS). Zu laute Titel macht die App leiser, zu leise hebt sie um höchstens 6 dB an. Gilt ab dem nächsten Titel auch auf dem Sperrbildschirm und in Android Auto.
- **Datensparmodus:**
  - *Mobil* (Standard): Über mobile Daten (genauer: jedes getaktete Netz, z. B. auch ein Handy-Hotspot) kommt die Musik als MP3 mit der gewählten Qualität, im WLAN in Originalqualität.
  - *Immer*: immer als MP3, auch im WLAN.
  - *Aus*: immer Originalqualität (FLAC bleibt FLAC).
- **Qualität:** 96, 128 (Standard) oder 192 kbit/s – etwa 43, 58 bzw. 86 MB pro Stunde Musik. Zum Vergleich: FLAC braucht oft 250–400 MB pro Stunde.
- Heruntergeladene Titel spielen immer in voller Qualität vom Handy. Die Wahl gilt je Titel: Wechselt das Netz mitten im Lied, spielt es ohne Unterbrechung im bisherigen Format weiter; ab dem nächsten Titel gilt die neue Einstellung. Vorspulen geht auch bei MP3-Umwandlung.

**Favoriten und Playlists**
- Das **Herz** bei jedem Titel (und im Player neben dem Titel) macht ihn zum Favoriten bzw. nimmt ihn wieder heraus.
- Über **⋮ → „Zur Playlist hinzufügen“** kommt ein Titel in eine vorhandene oder neue Playlist.
- Der Tab **Listen** zeigt oben *Favoriten*, darunter die eigenen Playlists und „Neue Playlist“. In einer Playlist: **Abspielen**, umbenennen, löschen (mit Rückfrage) und pro Titel über ⋮ *Nach oben*, *Nach unten*, *Aus Playlist entfernen*.
- Favoriten und Playlists liegen auf dem Server und sind damit in App, Web-Player und Android Auto gleich.

**Offline-Modus (Musik aufs Handy laden)**
- In den **Favoriten**, einer **Playlist**, einem **Album** oder einem **Ordner** auf **„Herunterladen“** tippen. Bei einem Ordner kommen nach einer Rückfrage auch alle Unterordner mit.
- Heruntergeladene Titel spielen danach **immer von der lokalen Kopie** – in der App, auf dem Sperrbildschirm und in Android Auto. Kein Ruckeln bei Funklöchern, keine mobilen Daten. Titel, die nicht heruntergeladen sind, kommen wie bisher vom Server.
- **Cover auf dem Handy** siehst du neben den Titeln, unter „Heruntergeladen“ und im Player. Öffne die aktualisierte App nach dem Server-Update einmal mit Verbindung zum Server, am besten im WLAN. Beim Abgleich ergänzt sie fehlende Bilder auch bei vorhandenen Downloads. Lass die App dafür geöffnet. Der Bildspeicher für Downloads ist auf 256 MiB begrenzt und berücksichtigt „Nur im WLAN laden“. Gespeicherte Bilder stehen nach einem Neustart ohne Netz zur Verfügung. Ändert sich ein Cover, bleibt das bisherige Bild auf dem Handy verfügbar, bis die App den Ersatz geladen hat.
- Beim Abgleich lädt die App neue Titel nach. Entfernst du einen Titel aus einer Liste, löscht die App die lokale Kopie erst, wenn der Server den Titel noch kennt und keine andere gespeicherte Liste ihn braucht. Bei einer leeren Bibliothek, einem Scan oder einer fehlenden Verbindung bleiben die Downloads erhalten.
- Unter **„Ohne Liste“** findest du lokale Kopien ohne eindeutige Zuordnung, etwa wenn ein Teilordner nicht erreichbar war. Du kannst sie abspielen, erneut prüfen und nach Rückfrage einzeln oder zusammen vom Handy entfernen. Die Originaldateien auf dem Server bleiben erhalten.
- Übersicht im Tab **Listen → „Heruntergeladen“**: Fortschritt je Liste, belegter Speicher, Abspielen, Entfernen (mit Rückfrage, auf dem Server bleibt alles erhalten), „Erneut versuchen“ bei Fehlern.
- **„Nur im WLAN laden“** ist standardmäßig an (spart mobiles Datenvolumen). Solange Downloads warten, zeigt Android eine Benachrichtigung („Wartet auf WLAN“ bzw. „Speicher fast voll“). Die Downloads laufen im Hintergrund weiter, auch bei geschlossener App.
- **Ohne Netz** zeigt die App die heruntergeladene Musik und den Hinweis „Kein Netz – du siehst deine heruntergeladene Musik“. Abspielbar sind dann nur heruntergeladene Titel.
- **Abmelden** (⋮ → „Abmelden“) löscht alle Downloads vom Handy – vorher fragt die App nach.

Im Player bleiben die Tasten und der Regler sichtbar. In der Liste ist der aktuelle Titel hervorgehoben. Auf kleinen Handys im Querformat kannst du den Textbereich scrollen, um den Interpreten zu sehen.

**Updates über den Server**
- Die App fragt beim Start und beim Aktualisieren den Server, ob eine neuere Version da ist. Dann erscheint oben **„Update verfügbar“**; ein Tipp auf „Installieren“ lädt die APK (mit Fortschritt) und startet die Installation.
- Von Hand: ⋮ (oben rechts) → **„Nach Updates suchen“**.
- Beim **ersten** Update fragt Android, ob ORA Music „Unbekannte Apps installieren“ darf – einmal erlauben und zurück. Danach reicht die Bestätigung im Installationsdialog.
- Ab Version 1.5.0 prüft die App bei künftigen Updates neben Größe und Prüfsumme auch Paketnamen und Versionscode. Ab Android 9 vergleicht sie außerdem die Signaturzertifikate, sofern Android sie bereitstellt. Android selbst prüft die Signatur bei der Installation. Die Datei kommt über die angemeldete Verbindung, wie die Musik.

**Android Auto**
- Die App erscheint als Medien-App. Navigation: *Ordner* → z. B. *Remix1* → Titel oder *Alben* → Album → Titel. Tippt man einen Titel an, kommt das ganze Album bzw. der ganze Ordner ab diesem Titel in die Warteschlange; per Lenkrad überspringen.
- Der Tab **Playlists** enthält zuerst *Favoriten*, danach die eigenen Playlists und – sobald etwas heruntergeladen ist – *Heruntergeladen*. Ein angetippter Titel startet die ganze Liste ab dieser Stelle.
- Ohne Netz (z. B. Tiefgarage, Funkloch) zeigt Android Auto die heruntergeladenen Listen, Alben und Titel und spielt sie direkt vom Handy. In den Listen von Android Auto können offline weiterhin Cover fehlen.
- In der Wiedergabe-Ansicht gibt es Knöpfe für **Zufall** und **Wiederholen** (aus → alle → Titel). Je nach Fahrzeug liegen sie direkt neben den Tasten oder im Überlauf-Menü (⋯).
- Angemeldet wird nur am Handy.
- Sideload-Apps zeigt Android Auto erst, wenn in der Android-Auto-App die **Entwickleroptionen** aktiv sind (Version 10× antippen) und dort **„Unbekannte Quellen“** eingeschaltet ist.

**Selbst bauen**

Für 2.0.0 das Android SDK mit Plattform 37.2 und Build Tools 36.0.0 installieren. Das Projekt verwendet den mitgelieferten Gradle-Wrapper und zielt auf API 37. Die Mindestversion bleibt Android 8.

```sh
cd android
ANDROID_HOME=$HOME/android-sdk ./gradlew assembleRelease testReleaseUnitTest --no-daemon
```

- Die Release-APK wird mit dem Schlüssel aus `~/.config/ora-music/signing.properties` signiert (oder der Datei in `ORA_SIGNING_PROPERTIES`; Felder `storeFile`, `storePassword`, `keyAlias`, `keyPassword`). Schlüssel und Passwörter liegen **nie** im Repository. Fehlt die Datei, entsteht nur eine unsignierte APK (`app-release-unsigned.apk`).
- **Den Schlüssel sichern:** Ohne genau diesen Schlüssel lässt sich kein Update über die installierte App mehr einspielen (dann nur noch Deinstallieren und neu installieren).
- Neue Version veröffentlichen: `versionCode`/`versionName` in `android/app/build.gradle.kts` erhöhen, bauen, die APK als `ora-music.apk` auf den Zweig `app-release` legen und `server/apk/release.json` (Version + SHA-256) auf `main` anpassen. Das neue Image bietet sie dann allen Apps an.
- `assembleDebug` baut weiterhin eine Debug-App (`app.oramusic.debug`) zum Testen – sie bekommt keine Updates über den Server.

## 7. Web-Oberfläche (Web-Player und Verwaltung)

Der Server liefert die Web-Oberfläche mit. Beim ersten Aufruf öffnet sich die persönliche Startseite.

### Weiterhören, Mixe und Rückblick

- Auf dem ersten Gerät pausieren. Auf dem zweiten Gerät mit demselben Konto anmelden, **Start** öffnen und im Web **Weiterhören** oder auf Android **Hier fortsetzen** wählen. Dabei wird die aktuelle Reihenfolge samt Wiederholungen übernommen. Bei Bedarf die Seite neu laden. Der Webplayer meldet beim Start, etwa alle 15 Sekunden und beim Pausieren die aktuelle Warteschlange mit bis zu 10.000 Titeln. Der letzte gemeldete Stand gilt. Es gibt keine automatische Fernsteuerung des anderen Geräts.
- **Intelligente Mixe** kombiniert zufällige, häufige, zuletzt oder noch nie gehörte Titel mit Jahr und Genre. **Anzeigen** berechnet die Auswahl. **Mix speichern** merkt sich die Regel. Der Mix wird bei jedem Öffnen neu berechnet. Für eine unveränderliche Reihenfolge die Auswahl als normale Playlist speichern.
- **Rückblick** zeigt Wiedergaben, verschiedene Titel und Top-Titel im gewählten Monat oder Jahr. Die Zuordnung erfolgt nach Eingang der Meldung in UTC. Der Browser meldet den Titel beim Start. Android zählt nach 30 Sekunden oder nach der Hälfte des Titels, je nachdem, was zuerst eintritt. Die App merkt sich bis zu 500 ausstehende Meldungen. Offline gehörte Titel können daher in den nächsten Zeitraum fallen. Die Minuten sind die Summe der Titellängen und können bei abgebrochenen Titeln zu hoch sein.
- Öffne in der Android-App den großen Player. Mit dem Mondsymbol stellst du den **Sleep-Timer** für eine Dauer oder bis zum Titelende ein. Er blendet über die letzten 20 Sekunden aus. Unter **Wiedergabe → Überblenden** wählst du 3, 6 oder 10 Sekunden. Standardmäßig ist das Überblenden aus. Titel desselben Albums und sehr kurze Stücke werden nicht überblendet. Format, Netz und Gerät beeinflussen die Wiedergabe. Bei MP3 mit variabler Bitrate sind kleine Sprünge möglich.
- In der Android-Warteschlange startet ein Tipp den Titel. Wischen nach links entfernt ihn aus dieser Warteschlange. Die Playlist bleibt unverändert. Bei unterbrochenen Downloads berücksichtigt die App die WLAN-Einstellung und begrenzt automatische Wiederholungen auf drei Versuche. Danach kannst du es von Hand erneut versuchen.
- Tippe im Browser auf das Cover im Player. Wischen nach links oder rechts wechselt den Titel. In der Warteschlange verschiebt die Geste einen Eintrag um eine Position. Die Schaltflächen bleiben erreichbar. Der **Sleep-Timer** im Browser blendet in den letzten 15 Sekunden aus und pausiert. Das Browserfenster muss dafür geöffnet bleiben.
- **Übergang** im Browser bietet normales Streaming, Vorladen oder 2 bis 8 Sekunden Überblendung. Die letzte Einstellung gilt für diesen Browser. Das Vorladen nutzt zusätzlichen Datenverkehr. Bei kurzen Titeln bleibt die Überblendung auf die halbe Titellänge begrenzt. Browser, Format und Pufferung beeinflussen den tatsächlichen Übergang. Der separate Server-Lautsprecher hat diese Browserfunktionen nicht.

### Bibliothek & Konten

Öffne **Verwaltung → Bibliothek & Konten** mit dem Admin-Konto.

- **Hörerkonten** teilen die Musikdateien und den Katalog. Jedes Konto hat eigene Favoriten, Playlists, Mixe, Sitzungen, Wiedergabe und Statistik. Hörer dürfen streamen, für unterwegs speichern, ihr Passwort ändern und eigene Sitzungen beenden. Importe auf den Server, Einstellungen, Server-Lautsprecher, Subsonic-Zugang und Verwaltung bleiben beim Admin. Sperren beendet die Sitzungen, behält die Listen und löscht keine bereits auf Geräten gespeicherten Dateien. Die Freigabe erfordert eine neue Anmeldung. Subsonic bleibt mit dem ursprünglichen Admin-Profil verbunden.
- **Selbstdiagnose** prüft den Datenbankzustand und den freien Platz beider Ordner. Sie zeigt die vom letzten Scan als unlesbar erkannten Audiodateien sowie Titel ohne Cover. Duplikatvorschläge beruhen auf gleichem Titel, Interpreten und gleicher Laufzeit. Vor dem Löschen von Dateien immer selbst prüfen. Ein erfolgreicher Scan ist kein vollständiger Audiodekodiertest.
- Über das Menü eines Titels **Titel bearbeiten** wählen. Alternativ einen Dateipfad in der Diagnose anklicken. Titel, Interpret, Album, Genre, Jahr und Cover gelten für alle. Ein neues Bild darf höchstens 4 MiB und 20 Megapixel haben. ORA legt eine JPEG-Kopie im Datenordner ab. Die Originalmusikdatei bleibt unverändert. **Original anzeigen** setzt die Katalogänderungen für diesen Titel zurück. Bei einem geänderten Dateipfad entsteht wie bisher eine neue Titel-ID.
- **Sicherungen** liegen in `/data/backups`. ORA erstellt einmal pro UTC-Tag eine Sicherung, zusätzlich auf Wunsch und unmittelbar vor jeder Wiederherstellung. Es bleiben je Kategorie sieben Stände. **Einspielen** ersetzt Favoriten, Playlists, Mixe, Subsonic-Sterne und Servereinstellungen aller Konten gemeinsam. Vorher Bearbeitungen auf anderen Geräten beenden. Danach Ansichten neu laden.
- Die Sicherungen enthalten keine Musik, Cover, Katalogkorrekturen, Konten, Passwörter, Sitzungen, Hörhistorie oder Geräteeinstellungen. Die Wiederherstellung ist für dieselbe Installation gedacht. Den gesamten Datenordner und die Musik zusätzlich extern sichern.

### Bedienung im Browser

1. Im Browser `http://<LAN-IP>:8780/` öffnen (hinter dem Nginx Proxy Manager `https://<domain>/`).
2. Mit dem eigenen Hörerkonto oder als Admin anmelden. Beim ersten Start gelten für den Admin `ORA_ADMIN_USER` und `ORA_ADMIN_PASSWORD`. Die Browser-Sitzung läuft 90 Tage nach der Anmeldung ab. Im Anmeldeformular zeigt **Zeigen** das eingegebene Passwort, **Verbergen** blendet es wieder aus.
3. **Web-Player:** Alben, Ordner, Interpreten, Titel und Suche. Unter **Ordner** sieht man die lokale Musik wie im Dateisystem (z. B. *Remix1* mit seinen Liedern), mit Pfadleiste, „Ordner abspielen“ und Unterordnern. Unten rechts wählt man das Ziel:
   - **Dieser Browser** – der Titel wird in den Browser gestreamt (Vorspulen, Lautstärke, Warteschlange). Nach dem Neuladen geht es an derselben Stelle weiter.
   - **Server-Lautsprecher** – der Server spielt über mpv; der Browser ist dann nur Fernbedienung.
   - **Zufall** und **Wiederholen** (aus → alle Titel → aktueller Titel) in der Player-Leiste und in der Warteschlange. Sie gelten für beide Ziele: im Browser und beim Server-Lautsprecher.
   - Mit dem Herz markierst du deine **Favoriten**. Im mobilen Browser findest du sie unter *Mehr → Favoriten*, in der Android-App unter *Listen*.
   - **Playlists:** Titel über das Plus-Symbol (auf dem Handy über „…“) oder die ganze Warteschlange über **„Zur Playlist“** hinzufügen. In der Playlist umbenennen, löschen, Titel nach oben/unten schieben oder entfernen.
   - Über **Verwaltung → Datensparmodus** wählst du für diesen Browser Originalqualität oder MP3 mit 96, 128 oder 192 kbit/s. Die Änderung gilt ab dem nächsten Titel. Der Browser merkt sich die Auswahl unabhängig von Android-App und Server-Lautsprecher.
   - Auf schmalen Handybildschirmen führt **Player** zur Warteschlange. Unter **Mehr** findest du Alben, Interpreten, Favoriten, Downloads und Verwaltung.
   - Unter **Titel** gelten „Alle abspielen“ und „Alle mischen“ für die gesamte Bibliothek. Mit „Seite abspielen“ hörst du nur die angezeigte Seite.
   - Die **Warteschlange** zeigt bis zu 100 Einträge pro Seite. „Zum aktuellen Titel“ führt zur laufenden Seite zurück. Über „…“ verschiebst du einen Titel oder lässt ihn als Nächstes spielen. Fehlt ein Lied beim Einlesen der Warteschlange, behalten Browser und Server-Lautsprecher den Platz und überspringen es beim Abspielen.
   - Mit **/** springst du ins Suchfeld. Du kannst Wörter aus Titel, Interpret und Album kombinieren. „Beyonce“ findet auch „Beyoncé“. Ein ausdrücklich eingegebenes „ä“ bleibt von „a“ unterscheidbar. Mit **Enter** wechselst du zu den Treffern. Die **Leertaste** startet und pausiert außerhalb von Eingabefeldern und Bedienelementen.
4. **Ordneransicht** über **Ordner** öffnen. Die Pfadleiste („Musik › Remix1 › …“) führt zurück nach oben, Unterordner erscheinen als Kacheln (mit dem Cover des ersten Titels, sonst mit Ordnersymbol), darunter die Titel. **Ordner abspielen** spielt alle Titel direkt in diesem Ordner; ein angeklickter Titel startet den Ordner ab dieser Stelle.
5. **Downloads:** YouTube-Videos und Playlists direkt in einen Ordner laden – siehe Abschnitt 9.
6. **Verwaltung** (`/admin` bzw. Menüpunkt *Verwaltung*):
   - Server: Version, Server-Lautsprecher verfügbar ja/nein.
   - Bibliothek: Anzahl Titel/Alben, Musikordner lesbar, **Live-Erkennung** (aktiv/aus), letzter Scan, Rückfall-Intervall, **Bibliothek neu einlesen**.
   - **Passwort ändern:** das neue Passwort gilt sofort; alle anderen Geräte des Kontos (Handy, andere Browser) werden abgemeldet.
   - **Angemeldete Geräte:** alle App- und Browser-Sitzungen mit letzter Nutzung, einzeln abmelden oder „alle anderen abmelden“.
   - **Lautstärke-Ausgleich:** Stand der Messung (gemessen/ausstehend) und zwei Schalter: *Server-Lautsprecher* (gilt ab dem nächsten Titel, auf dem Server gespeichert) und *Dieser Browser* (nur für diesen Browser gespeichert). Der Browser macht zu laute Titel leiser, lauter als die eingestellte Lautstärke wird nichts. Die Android-App hat ihren eigenen Schalter (Abschnitt 6).
   - **iPhone & Subsonic:** Zugang für Subsonic-Apps ein-/ausschalten, Adresse, Benutzer und das eigene Subsonic-Passwort anzeigen und kopieren, neues Passwort erzeugen – siehe Abschnitt 10.

In der Albenansicht zwischen Raster und Liste wechseln. Der Filter zählt passende Alben. Im Player öffnet das Cover eine Großansicht mit Titel, Interpret und Album. Mit Esc zurück zum Player oder über **Warteschlange** zur Liste. Fehlt das Bild, erscheint eine Schallplatte als Platzhalter.

**Passwort vergessen?** Der Admin kann für Hörerkonten in der Webverwaltung ein neues Passwort setzen. Für das Admin-Konto in der eigenen `compose.yaml` einen *neuen* Wert für `ORA_ADMIN_PASSWORD` eintragen und den Container mit `sudo docker compose up -d` neu erstellen. Beim lokalen Build steht der Wert in der `.env`. In ZimaOS änderst du ihn in den App-Einstellungen und speicherst. Nur ein geänderter Wert ersetzt das in der Oberfläche gesetzte Passwort und meldet alle Geräte des Admin-Kontos ab. Bleibt der Wert gleich, gilt weiter das zuletzt in der Oberfläche gesetzte Passwort.

## 8. Sicherheit

**Anmeldung**
- Alle Endpunkte außer `/healthz`, `/api/info`, `/api/auth/login` und `/api/auth/session` verlangen eine Anmeldung: in der App ein Bearer-Token, im Browser das Sitzungs-Cookie. Das gilt auch für Streams und die Fernsteuerung.
- Das Browser-Cookie `ora_session` ist HttpOnly und SameSite=Lax, hinter https zusätzlich `Secure`. Ändernde Anfragen aus dem Browser brauchen den Header `X-Ora-Web: 1` (Schutz vor CSRF).
- Die Web-Oberfläche läuft mit strikter Content-Security-Policy: nur eigene Quellen (`'self'`), keine Inline-Skripte, keine externen Schriften oder CDNs.
- Cover-URLs für Android Auto sind HMAC-signiert (`sig`). Der Schlüssel liegt in `/data/cover.key`.
- Login: nach 5 Fehlversuchen kommt 429. Fehlversuche aus Subsonic-Apps zählen mit.
- Subsonic (`/rest`): standardmäßig aus, eigenes zufälliges Passwort statt des Admin-Passworts (das Subsonic-Protokoll verlangt, dass der Server das Passwort im Klartext kennt). `ORA_SUBSONIC=off` sperrt die Schnittstelle ganz.

**Proxy-Header**
- `X-Forwarded-*` gilt nur für Verbindungen von `ORA_TRUSTED_PROXIES`.

**Geheimnisse**
- Die private Compose-Datei, `.env` und Secret-Dateien vor fremdem Zugriff schützen. ORA speichert in `/data` den Passwort-Hash.
- In der App liegt das Token im Android-Keystore (EncryptedSharedPreferences) und ist vom Backup ausgeschlossen.
- Die APK enthält keine Zugangsdaten.
- Es gibt kein Access-Log, die Logs enthalten keine Tokens.

## 9. Downloads von YouTube (Videos und Playlists)

Menüpunkt **Downloads** in der Web-Oberfläche (`#/downloads`).

1. Link einfügen: ein Video (`youtube.com/watch?v=…`, `youtu.be/…`, `/shorts/…`, `music.youtube.com/…`) oder eine Playlist (`/playlist?list=…`). Unter **„Was laden?“** wählst du **„Nur dieses Lied“** oder **„Ganze Playlist“** – die Wahl gilt bei Videos aus einer Playlist (`watch?v=…&list=…`); ein reiner Video-Link lädt immer nur das Lied, ein `/playlist?list=…`-Link immer die ganze Playlist. Die letzte Wahl wird gemerkt.
2. **Ordner** aus der Liste der vorhandenen Ordner wählen („Musik (Hauptordner)“ = direkt in den Musikordner). Mit **„Neuer Ordner“** legst du darin einen neuen Ordner an, z. B. `YouTube` oder `Mixe/2026` (wird beim Download angelegt, höchstens 8 Ebenen). Unter dem Formular steht immer das genaue Ziel.
3. Bei Playlists: **„Eigener Unterordner mit dem Namen der Playlist“** (Standard an) → `Remix1/YouTube/<Playlist>/01 - Titel.opus`. Einzelne Videos landen als `<Interpret> - <Titel>.<ext>` im Ordner.
4. **Format:**
   - *Original* – beste Qualität, so wie YouTube sie liefert (meist Opus, sonst M4A), ohne Umwandlung.
   - *M4A* – AAC, gut für Apple-Geräte und ältere Player.
   - *MP3* – für alte Geräte, wird umgewandelt (VBR, beste Stufe). Höher als das Original wird die Qualität dadurch nicht.
5. **Herunterladen.** Unter *Aufträge* stehen oben die laufenden und wartenden Downloads (*Läuft*, mit Fortschritt in Prozent, „Titel x von y“ und dem aktuellen Lied, Abbrechen), darunter der *Verlauf* mit Status-Symbol, Format, Zielordner, Uhrzeit, Anzahl gespeicherter Dateien und eventuellen Fehlern. Es läuft immer ein Auftrag, weitere warten (höchstens 50). Danach liest der Server die Bibliothek neu ein; „Öffnen“ springt in den Zielordner.

ORA übernimmt die verfügbaren Angaben zu Titel, Interpret, Album (bei Playlists der Playlist-Name) und Tracknummer. Wenn ein Vorschaubild vorliegt, bettet der Downloader es in die Musikdatei ein. Vorhandene Dateien werden übersprungen – eine Playlist einfach erneut laden, um neue Titel nachzuholen. Private, gelöschte oder gesperrte Videos werden als Fehler gemeldet, der Rest der Playlist läuft weiter.

**Wenn bei vorhandenen Songs Bilder fehlen**

Beim ersten Start nach dem Server-Update prüft ORA die vorhandenen Opus- und Ogg-Downloads sowie Titel ohne Bild im Hintergrund. Bei großen Bibliotheken kann es etwas dauern, bis alle Bilder erscheinen. Die Musikdateien bleiben unverändert. Ein erneuter Download ist nicht nötig. Einen Scan kannst du auch über **Verwaltung → Jetzt neu scannen** starten.

Fehlt ein eingebettetes Bild, kannst du neben `01 - Titel.opus` ein Bild namens `01 - Titel.jpg` ablegen. Ein gemeinsames `cover.jpg` gilt für den ganzen Ordner. ORA liest auch JPEG, PNG und WebP bis 16 MiB. Gibt es im Album nur ein Bild, verwendet ORA es auch für Songs ohne eigenes Cover. Bei mehreren unterschiedlichen Covern im Album bleibt für solche Songs ein Platzhalter sichtbar.

**Rechtliches:** Lade nur Inhalte herunter, die du herunterladen darfst – etwa eigene Uploads, gemeinfreie Musik oder Titel mit passender Lizenz. Die Nutzungsbedingungen von YouTube und das Urheberrecht gelten weiter.

**Technik und Einstellungen**
- Der Download läuft mit yt-dlp und ffmpeg im Container. GitHub Actions baut das Image jeden Montag neu und holt dabei das neueste yt-dlp. Funktioniert ein Download plötzlich nicht mehr, hilft meist das aktuelle Image (Updates in Abschnitt 2, bei ZimaOS in Abschnitt 4).
- `/music` muss für UID 1000 beschreibbar sein, beim lokalen Build für `PUID` und mit `user:` für den dort eingetragenen Benutzer. Näheres steht in Abschnitt 2 unter „Zugriffsrechte beim fertigen Image“. `ORA_MUSIC_CHOWN=true` wirkt nur beim Start als root, also weder beim lokalen Build noch mit `user:`.
- `ORA_DOWNLOAD_UMASK` (Standard `022`): neue Dateien `644`, Ordner `755`, damit Samba/andere Apps sie lesen können. `002` macht sie für die Gruppe beschreibbar.
- Eine Anmeldung ist nötig; nur Adressen von youtube.com, music.youtube.com und youtu.be werden angenommen, Zielordner können den Musikordner nicht verlassen.

## 10. iPhone und CarPlay (Subsonic)

Eine eigene iPhone-App gibt es nicht. ORA spricht stattdessen das **Subsonic-Protokoll** (OpenSubsonic, API 1.16.1) unter `/rest`. Damit funktionieren viele fertige Apps; empfohlen ist **Amperfy** (kostenlos, Open Source, mit CarPlay).

**Einrichten**
1. Web-Oberfläche → **Verwaltung → iPhone & Subsonic** → „Zugang für Subsonic-Apps erlauben“ einschalten.
2. Dort stehen **Server** (die Adresse, unter der du die Web-Oberfläche gerade geöffnet hast), **Benutzer** und **Passwort**. Das Passwort ist ein eigenes, zufälliges Passwort nur für Subsonic-Apps – dein Anmeldepasswort bleibt geheim. „Adresse kopieren“ und „Passwort kopieren“ helfen beim Übertragen.
3. Auf dem iPhone **Amperfy** aus dem App Store installieren, als Server-Typ **Subsonic** wählen, Server-Adresse, Benutzer und Passwort eintragen und anmelden. Amperfy lädt danach die Bibliothek.
4. **Unterwegs:** Das iPhone braucht die öffentliche HTTPS-Adresse (`https://<deine-domain>`, Abschnitt 5). Mit der LAN-Adresse (`http://192.168.…:8780`) geht es nur im Heimnetz.
5. **CarPlay:** iPhone mit dem Auto verbinden, Amperfy erscheint als Audio-App. Navigation über Bibliothek, Playlists und Favoriten.

**Was geht**
- Ordner, Interpreten, Alben, Titel, Suche, Zufallsmix, Favoriten (Stern = Herz in ORA) und Playlists – Favoriten und Playlists sind dieselben wie in der Android-App und im Web-Player. Gespielte Titel zählen in „Zuletzt gespielt“/„Häufig gespielt“.
- **Datensparen:** In Amperfy unter den Einstellungen eine Streaming-Bitrate für mobile Daten wählen. Der Server wandelt dann in MP3 um (wie der Datensparmodus der Android-App).
- **Lautstärke:** Jeder Titel trägt ReplayGain-Werte (Bezug −18 LUFS). Ob die App sie nutzt, hängt von der App ab.
- Neue Songs erscheinen nach dem nächsten Abgleich in der App (Live-Erkennung auf dem Server; in Amperfy ggf. Bibliothek aktualisieren).

**Passwort und Abschalten**
- „Neues Passwort“ erzeugt ein neues Subsonic-Passwort. Alle Subsonic-Apps müssen es danach neu eingetragen bekommen. Ein geändertes Anmeldepasswort wirkt sich auf das Subsonic-Passwort nicht aus.
- Schalter aus → Subsonic-Apps bekommen sofort keine Antwort mehr (Fehler „ausgeschaltet“).
- `ORA_SUBSONIC=off` sperrt die Schnittstelle ganz. Beim fertigen Image kommt die Zeile unter `environment` in die eigene `compose.yaml` (auch bei ZimaOS), beim lokalen Build in die `.env`. Die Verwaltung zeigt dann nur einen Hinweis.

**Technik und Einstellungen**
- `ORA_LOUDNESS` (Standard `on`) misst die Lautheit neuer Titel im Hintergrund mit ffmpeg (niedrige Priorität), `ORA_LOUDNESS_TARGET` (Standard `-14`) ist der Zielpegel in LUFS. Vorhandene ReplayGain-Tags werden ohne Messung übernommen. Eine große Bibliothek ist nach dem ersten Start nach und nach gemessen; der Stand steht in der Verwaltung.
- `ORA_TRANSCODE_JOBS` (Standard `4`) begrenzt gleichzeitige MP3-Umwandlungen (Datensparmodus in App und Browser sowie Subsonic-Bitrate). Weitere Anfragen beantwortet der Server dann mit 503 (ausgelastet).

