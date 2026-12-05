#!/bin/sh
set -eu
: "${ORA_ADMIN_PASSWORD:?Setze das Testpasswort als Umgebungsvariable ORA_ADMIN_PASSWORD.}"
exec python3 - <<'PY'
import json
import os
import sys
import urllib.error
import urllib.request

base = os.environ.get("BASE_URL", "http://127.0.0.1:8780").rstrip("/")
token = None

class Direct(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None

opener = urllib.request.build_opener(Direct)

def call(method, path, status, body=None, headers=None, auth=True):
    hdr = dict(headers or {})
    if auth and token:
        hdr["Authorization"] = "Bearer " + token
    if body is not None:
        hdr["Content-Type"] = "application/json"
    req = urllib.request.Request(base + path, method=method, headers=hdr,
                                 data=json.dumps(body).encode() if body is not None else None)
    try:
        res = opener.open(req, timeout=120)
    except urllib.error.HTTPError as error:
        res = error
    with res:
        if res.status != status:
            sys.exit(f"FEHLER {method} {path}: HTTP {res.status}, erwartet {status}")
        print(f"OK {method} {path}: HTTP {status}")
        return res.headers, res.read()

call("GET", "/healthz", 200)
call("GET", "/api/tracks", 401)
_, data = call("POST", "/api/auth/login", 200, dict(username=os.getenv("ORA_ADMIN_USER", "admin"),
                                                    password=os.environ["ORA_ADMIN_PASSWORD"],
                                                    device_name="Server-Smoke-Test"))
token = json.loads(data)["token"]
try:
    call("POST", "/api/library/rescan", 200)
    _, data = call("GET", "/api/tracks?limit=1", 200)
    tracks = json.loads(data)["items"]
    if not tracks:
        sys.exit("FEHLER: Lege eine MP3- oder FLAC-Testdatei im Musikordner ab.")
    path = tracks[0]["stream_url"]
    call("GET", path, 401, auth=False)
    hdr, _ = call("HEAD", path, 200)
    size = int(hdr["Content-Length"])
    mid = size // 2
    hdr, audio = call("GET", path, 206, headers={"Range": f"bytes={mid}-{mid}"})
    if len(audio) != 1 or hdr["Content-Range"] != f"bytes {mid}-{mid}/{size}":
        sys.exit("FEHLER: Bytebereich oder Antwortlänge stimmt nicht.")
    _, data = call("GET", "/api/player", 200)
    player = json.loads(data)
    print("Server-Lautsprecher:", player["reason"] or player["state"])
finally:
    call("POST", "/api/auth/logout", 204)
PY
