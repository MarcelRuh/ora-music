# ora-music – Serverabnahme vom 5. Dezember 2026

Das lokal gebaute Image `ora-music-server:1.0.0` für Linux/amd64 läuft mit Python 3.12.12. Image-ID `sha256:e59df2c1441a1a07249fdd209b4f0aa0bc2ef3336295f98748748d1b57e555dd`. Der API-Vertrag im Projektstamm hat den SHA-256-Wert `5bb19197f0fb8c62d7e72ac38808af18fcb739dca0000c018dc5270afcc096ad`. Bei der Prüfung ergab sich keine Abweichung vom Vertrag.

## Ergebnisse

| Prüfung | Beobachtung |
|---|---|
| Host, Python 3.13.5, venv im Serverordner | 25 bestanden, 0 fehlgeschlagen, 0 übersprungen |
| Image, Python 3.12.12, getrennte Test-venv | 25 bestanden, 0 fehlgeschlagen, 0 übersprungen |
| Bibliothek | Echte MP3/FLAC mit ffmpeg erzeugt. Dateinamen-Fallback, Tags, eingebettetes und separates Cover, HMAC, Suche, neue/geänderte/entfernte Datei und stabile Track-ID geprüft. |
| Anmeldung | Ungültiger oder fehlender Bearer wurde abgewiesen. Die Sperre nach fünf Fehlversuchen und das Verhalten bei vertrauenswürdigem und fremdem Proxy wurden am Uvicorn-Proxy-Middleware geprüft. |
| Stream | HEAD mit Dateigröße, 206 mit korrekten Bytes und Content-Range, 416 bei ungültigem Bereich. Smoke-Test direkt auf Port 8780, im Compose-Container und über einen eigenen Nginx auf Port 8781. Ohne Anmeldung lieferte derselbe Titel jeweils 401. |
| Server-Player | Ohne Soundgerät meldete die API einen deutschen Grund und beim Startversuch 503. Ein echter mpv-Kindprozess mit zeitgesteuerter Nullausgabe spielte die lokale Queue, pausierte, sprang und wechselte ohne Client-Befehl zum nächsten Titel. Der Test mit simuliertem mpv prüfte zusätzlich Absturz/Wiederanlauf, Index, Lautstärke und Zurückspringen. |
| Spotify | PKCE mit Einmal-State, automatischer Refresh, Gerätesteuerung, 403/404/429 und Verhalten ohne Client-ID mit simuliertem Spotify geprüft. |
| Compose | Grunddatei, Audio-Override und ZimaOS-Importdatei gültig. Docker-Healthcheck vor und nach Restart erfolgreich. Derselbe Bearer lieferte anschließend identische Trackdaten, Einstellungen und Player-Lautstärke 37. Testcontainer anschließend gestoppt. |

Beide finalen pytest-Läufe meldeten eine Deprecation-Warnung von Starlettes TestClient für den httpx-Adapter. In einem Vorlauf verbrauchte das virtuelle ALSA-Gerät `alsa/null` die Testdatei vor dem Seek-Test. Der finale Test verwendet die zeitgesteuerte Nullausgabe von mpv.

## Dateien im Projekt

| Bereich | Dateien |
|---|---|
| API, Datenbank, Scanner, Audio, Spotify | `server/app/__init__.py`, `server/app/__main__.py`, `server/app/main.py`, `server/app/core.py`, `server/app/library.py`, `server/app/player.py`, `server/app/spotify.py` |
| Container und Abhängigkeiten | `server/Dockerfile`, `server/.dockerignore`, `server/requirements.txt`, `server/requirements-dev.txt` |
| Installation | `compose.yaml`, `compose.audio.yaml`, `zimaos/ora-music.compose.yaml`, `.env.example`, `.dockerignore`, `.gitignore` |
| Tests und Nachweis | `scripts/server-smoketest.sh`, `server/tests/conftest.py`, `server/tests/test_server.py`, `server/tests/test_player.py`, `server/tests/test_spotify.py`, `server/tests/ABNAHME.md` |

## Offene Geräteabnahme

- **ZimaOS und Hardware.** Das vorhandene Image wurde auf amd64 gebaut. Auf dem Zielhost `docker build -t ora-music-server:1.0.0 ./server` ausführen oder ein für diesen Host gebautes Image mit `docker load` laden. Datenverzeichnis für UID/GID 1000 vorbereiten bzw. PUID/PGID anpassen. Im ZimaOS-Importdialog die mitgelieferte YAML laden, Passwort ersetzen, App starten und den gesunden Status prüfen. Der grafische Import und ein ARM64-Build wurden hier nicht ausgeführt.
- **Hörprobe.** Auf dem Zielhost mit `aplay -l` die Karte bestimmen, passende Geräteknoten und GID im Audio-Override auswählen und Compose mit beiden Dateien starten. Zwei Titel auf „Server-Lautsprecher“ starten, die Handy-App schließen, erneut öffnen und Titel, Position, hörbaren Ton und Pause prüfen. Auf dem Projektserver fehlte `/dev/snd`.
- **Mobilfunk und Nginx Proxy Manager.** Im bestehenden Proxy den internen HTTP-Zielport 8780 und die LAN-IP des Servers hinterlegen, die IP des Proxys unter `ORA_TRUSTED_PROXIES` setzen und TLS am Proxy aktivieren. WLAN am Handy ausschalten, über die öffentliche HTTPS-Adresse anmelden, neue Datei suchen und im Titel zur Mitte springen. Der lokale Nginx-Test deckt HTTP-Weiterleitung und Range ab. Für den Mobilfunkweg fehlen die öffentliche Installation und ein Handy.
- **Spotify.** Für den realen Test im Dashboard Client-ID, HTTPS-Redirect und Nutzerfreigabe einrichten, ein Premiumkonto verbinden und Spotify auf einem vorhandenen Connect-Gerät öffnen. Gerät wählen, übertragen, pausieren und die Audioausgabe dort hören. Der Server steuert dieses Gerät. Es standen kein Konto und kein Connect-Gerät für eine Hörprobe zur Verfügung. [Spotify-Kontingente und Nutzerfreigabe](https://developer.spotify.com/documentation/web-api/concepts/quota-modes) · [Transfer Playback](https://developer.spotify.com/documentation/web-api/reference/transfer-a-users-playback)
- **Android und Auto.** Die App- und DHU-Abnahme liegt beim Android-Teilprojekt. Spotify-Metadaten gehören außerhalb der lokalen Mediensitzung. Für Spotify-Sprachsteuerung und kombinierte Inhalte gelten die Vorgaben des Anbieters. Das Feld `account.product` bleibt vorhanden und kann bei Development-Mode-Konten `null` sein. [Spotify Developer Policy](https://developer.spotify.com/policy) · [Änderungen an Profilfeldern](https://developer.spotify.com/documentation/web-api/references/changes/february-2026)

## Ausgeführte Build- und Testbefehle

Arbeitsordner war `/srv/project/ora-music`. Die Shellblöcke enthalten die Variablen und Befehle des erfolgreichen Laufs. Zum Wiederholen der abhängigen Blöcke den vom ersten Smoke-Test ausgegebenen neuen temporären Pfad verwenden. Kennwörter wurden zur Laufzeit zufällig erzeugt.

### Host-venv und Image

```bash
python3 -m venv server/.venv
server/.venv/bin/python -m pip install -q -r server/requirements-dev.txt
server/.venv/bin/python -m pip check
cd server && .venv/bin/python -m pytest -q --tb=short
```

Ergebnis im finalen Host-Lauf: 25 bestanden in 5,12 s. Der folgende Build lief aus dem Projektstamm.

```bash
sudo docker build -t ora-music-server:1.0.0 ./server >/tmp/ora-music-image-build.log 2>&1 && tail -5 /tmp/ora-music-image-build.log
```

### Test mit Python und mpv des fertigen Images

```bash
sudo docker run --rm -u root -v "$PWD/server:/src:ro" --entrypoint sh ora-music-server:1.0.0 -ec '
  apt-get update -qq && apt-get install -y --no-install-recommends ffmpeg >/dev/null
  install -d -o ora -g ora /tmp/abnahme/server
  cd /tmp/abnahme/server
  cp -r /src/tests /src/requirements*.txt /opt/ora-music/app .
  runuser -u ora -- python -m venv --system-site-packages .venv
  runuser -u ora -- .venv/bin/python -m pip install -q -r requirements-dev.txt
  runuser -u ora -- .venv/bin/python -m pytest -q --tb=short tests
'
```

Ergebnis im Image-Lauf: 25 bestanden in 6,76 s.

### Lokaler Uvicorn und Smoke-Test

```bash
set -eu
umask 077
run_dir=$(mktemp -d /tmp/ora-music-abnahme.XXXXXXXX)
export ORA_MUSIC_DIR="$run_dir/music" ORA_DATA_DIR="$run_dir/local-data" ORA_SCAN_INTERVAL=0
export ORA_ADMIN_PASSWORD_FILE="$run_dir/password" ORA_BIND_HOST=127.0.0.1
mkdir -p "$ORA_MUSIC_DIR"
python3 -c 'import secrets; print(secrets.token_urlsafe(32))' > "$ORA_ADMIN_PASSWORD_FILE"
ffmpeg -nostdin -loglevel error -f lavfi -i sine=frequency=440:duration=2 "$ORA_MUSIC_DIR/01 - Hörprobe.flac"
(cd server && exec .venv/bin/python -m app) > "$run_dir/uvicorn.log" 2>&1 &
server_pid=$!
trap 'kill "$server_pid" 2>/dev/null || true; wait "$server_pid" 2>/dev/null || true' EXIT
for n in $(seq 1 50); do
  kill -0 "$server_pid"
  if curl -fsS http://127.0.0.1:8780/healthz >/dev/null 2>&1; then break; fi
  sleep .2
done
BASE_URL=http://127.0.0.1:8780 ORA_ADMIN_PASSWORD="$(cat "$ORA_ADMIN_PASSWORD_FILE")" scripts/server-smoketest.sh
echo "Testverzeichnis: $run_dir"
```

Der finale Lauf verwendete `/tmp/ora-music-abnahme.UhximQWL`. Alle HTTP-Prüfungen waren erfolgreich.

### ZimaOS-YAML, Compose-Healthcheck und Neustart

```bash
set -eu
umask 077
run_dir=/tmp/ora-music-abnahme.UhximQWL
test -s "$run_dir/password"
mkdir -p "$run_dir/docker-data"
ln -sfn "$PWD/server" "$run_dir/server"
cp compose.yaml compose.audio.yaml "$run_dir/"
export ORA_ADMIN_PASSWORD="$(cat "$run_dir/password")"
python3 - "$run_dir" <<'PY'
import os, sys
from pathlib import Path
run = Path(sys.argv[1])
values = dict(ORA_ADMIN_USER="admin", ORA_ADMIN_PASSWORD=os.environ["ORA_ADMIN_PASSWORD"],
              ORA_MUSIC_HOST_DIR=run/"music", ORA_DATA_HOST_DIR=run/"docker-data",
              ORA_HTTP_PORT="127.0.0.1:8780", ORA_SCAN_INTERVAL=0)
(run/".env").write_text("".join(f"{k}={v}\n" for k,v in values.items()))
PY
compose() { sudo docker compose --env-file "$run_dir/.env" -p ora-music-abnahmetest -f "$run_dir/compose.yaml" "$@"; }
compose config --quiet
compose -f "$run_dir/compose.audio.yaml" config --quiet
sudo docker compose -f zimaos/ora-music.compose.yaml config --quiet
compose up -d --wait --wait-timeout 90
trap 'compose stop' EXIT
BASE_URL=http://127.0.0.1:8780 scripts/server-smoketest.sh
python3 - "$run_dir" <<'PY'
import json, os, sys, urllib.request as u
from pathlib import Path
base = "http://127.0.0.1:8780/api/"
def call(path, method, data=None, headers=None):
    req = u.Request(base+path, method=method, headers={"Content-Type":"application/json", **(headers or {})},
                    data=json.dumps(data).encode() if data else None)
    with u.urlopen(req) as r:
        return json.load(r)
token = call("auth/login","POST",{"username":"admin","password":os.environ["ORA_ADMIN_PASSWORD"]})["token"]
h = {"Authorization":"Bearer "+token}
assert call("settings","PUT",{"server_volume":37,"scan_interval":0},h)["server_volume"] == 37
tracks = call("tracks","GET",headers=h)
assert tracks["total"] == 1
(Path(sys.argv[1])/"before.json").write_text(json.dumps([token,tracks]))
PY
compose restart
compose up -d --wait --wait-timeout 90
python3 - "$run_dir" <<'PY'
import json, sys, urllib.request as u
from pathlib import Path
state = Path(sys.argv[1])/"before.json"
token, tracks = json.loads(state.read_text())
def req(path, method="GET"):
    return u.urlopen(u.Request("http://127.0.0.1:8780/api/"+path, method=method,
                               headers={"Authorization":"Bearer "+token}))
with req("tracks") as r:
    assert json.load(r) == tracks
with req("settings") as r:
    assert json.load(r)["server_volume"] == 37
with req("player") as r:
    assert json.load(r)["volume"] == 37
with req("auth/logout","POST") as r:
    assert r.status == 204
print("Neustart bestätigt: Token gültig, Track-ID/Metadaten identisch, Einstellung und Player-Lautstärke 37.")
PY
sudo docker inspect "$(compose ps -q)" --format 'Docker-Healthcheck: {{.State.Health.Status}}'
compose exec -T ora-music python --version
```

Der Test verwendete einen eigenen Compose-Projektnamen sowie temporäre Bind-Mounts. Die ausgelieferte Compose-Datei enthält `name: ora-music`.

### Lokaler Reverse-Proxy

```bash
set -eu
umask 077
run_dir=/tmp/ora-music-abnahme.UhximQWL
cat > "$run_dir/nginx.conf" <<'NGINX'
events {}
http {
    access_log off;
    server {
        listen 127.0.0.1:8781;
        location / {
            proxy_pass http://127.0.0.1:8782;
            proxy_http_version 1.1;
            proxy_set_header Host $host;
            proxy_set_header X-Forwarded-For $remote_addr;
            proxy_set_header X-Forwarded-Proto $scheme;
        }
    }
}
NGINX
export ORA_MUSIC_DIR="$run_dir/music" ORA_DATA_DIR="$run_dir/proxy-data" ORA_SCAN_INTERVAL=0
export ORA_ADMIN_PASSWORD_FILE="$run_dir/password" ORA_TRUSTED_PROXIES=127.0.0.1
(cd server && exec .venv/bin/python -m uvicorn app.main:app --host 127.0.0.1 --port 8782 --no-access-log --proxy-headers --forwarded-allow-ips="$ORA_TRUSTED_PROXIES") > "$run_dir/proxy-uvicorn.log" 2>&1 &
server_pid=$!
proxy=
cleanup() {
  if [ -n "$proxy" ]; then sudo docker stop "$proxy" >/dev/null; fi
  kill "$server_pid" 2>/dev/null || true
  wait "$server_pid" 2>/dev/null || true
}
trap cleanup EXIT
proxy=$(sudo docker run -d --rm --network host -v "$run_dir/nginx.conf:/etc/nginx/nginx.conf:ro" nginx:1.28.0-alpine)
for n in $(seq 1 50); do
  if curl -fsS http://127.0.0.1:8781/healthz >/dev/null 2>&1; then break; fi
  sleep .2
done
BASE_URL=http://127.0.0.1:8781 ORA_ADMIN_PASSWORD="$(cat "$run_dir/password")" scripts/server-smoketest.sh
```

Der Smoke-Test lieferte über Nginx 200 für HEAD, 206 für das mittlere Byte und 401 für denselben Stream ohne Anmeldung.
