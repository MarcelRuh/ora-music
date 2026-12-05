import base64
import os
import sqlite3

import pytest
from fastapi.testclient import TestClient
from mutagen.flac import FLAC, Picture
from uvicorn.middleware.proxy_headers import ProxyHeadersMiddleware

from app.main import create_app
from conftest import audio_file


@pytest.mark.parametrize("route", ["/api/tracks", "/api/tracks/t_unknown/stream", "/api/player", "/api/settings"])
def test_auth_required(client, route):
    r = client.get(route)
    assert r.status_code == 401 and r.headers["WWW-Authenticate"] == "Bearer"
    assert r.json() == {"code": "UNAUTHORIZED", "detail": "Anmeldung erforderlich"}


def test_library(client, env, auth):
    folder = env[0] / "Interpret" / "Album"
    file = audio_file(folder / "01 - Unbenannt.mp3")
    audio_file(folder / "Interpret - Musik.flac", {"artist": "Änne", "title": "Sommer",
               "album_artist": "Gruppe", "album": "Wiese", "date": "2021", "track": "3/10", "disc": "2"})
    def scan():
        return client.post("/api/library/rescan", headers=auth).json()
    assert scan()["added"] == 2
    assert scan()["updated"] == 0
    tracks = client.get("/api/tracks", headers=auth).json()
    by_title = {t["title"]: t for t in tracks["items"]}
    assert tracks["total"] == 2
    first = by_title["Unbenannt"]
    assert (first["track_no"], first["artist"], first["album"]) == (1, "Interpret", "Album")
    tagged = by_title["Sommer"]
    assert (tagged["artist"], tagged["album_artist"], tagged["year"], tagged["track_no"], tagged["disc_no"]) == (
        "Änne", "Gruppe", 2021, 3, 2)
    assert 900 < tagged["duration_ms"] < 1200
    found = client.get("/api/search", params={"q":"ÄNN"}, headers=auth).json()
    assert found["tracks"] == [tagged] and found["artists"][0]["name"] == "Änne"
    album = client.get("/api/albums/" + tagged["album_id"], headers=auth).json()
    assert album["tracks"] == [tagged] and album["album"]["track_count"] == 1
    os.utime(file, ns=(file.stat().st_atime_ns, file.stat().st_mtime_ns+1000))
    assert scan()["updated"] == 1
    file.unlink()
    assert scan()["removed"] == 1


@pytest.mark.parametrize("name,title", [("01. Titel", "Titel"), ("02 Titel", "Titel"), ("Person - Lied", "Lied")])
def test_root_fallback(client, env, auth, name, title):
    audio_file(env[0] / (name + ".flac"))
    client.post("/api/library/rescan", headers=auth)
    t = client.get("/api/tracks", headers=auth).json()["items"][0]
    assert t["album"] == "Unbekanntes Album" and t["title"] == title
    assert t["artist"] == ("Person" if name.startswith("Person") else "Unbekannter Interpret")


@pytest.mark.parametrize("embedded", [True, False])
def test_cover(client, env, auth, embedded):
    file = audio_file(env[0] / "Album" / "01 Lied.flac")
    png = base64.b64decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=")
    if embedded:
        pic = Picture()
        pic.type, pic.mime, pic.data = 3, "image/png", png
        flac = FLAC(file)
        flac.add_picture(pic)
        flac.save()
    else:
        (file.parent / "folder.png").write_bytes(png)
    client.post("/api/library/rescan", headers=auth)
    url = client.get("/api/albums", headers=auth).json()["items"][0]["cover_url"]
    plain = url.split("?")[0]
    assert client.get(plain).status_code == client.get(plain + "?sig=wrong").status_code == 401
    assert client.get(plain, headers=auth).content == png
    result = client.get(url)
    assert result.content == png and result.headers["cache-control"] == "private, max-age=86400"
    assert (env[1] / "cover.key").stat().st_mode & 0o777 == 0o600


def test_stream(client, env, auth):
    file = audio_file(env[0] / "sample.mp3")
    client.post("/api/library/rescan", headers=auth)
    url = client.get("/api/tracks", headers=auth).json()["items"][0]["stream_url"]
    data = file.read_bytes()
    assert client.get(url).status_code == 401
    assert client.get(url, headers=auth).content == data
    head = client.head(url, headers=auth)
    assert head.content == b"" and int(head.headers["content-length"]) == len(data)
    for value, start, end in [("20-31", 20, 31), ("-4", len(data)-4, len(data)-1), ("9-", 9, len(data)-1)]:
        r = client.get(url, headers={**auth, "Range": "bytes="+value})
        assert r.status_code == 206 and r.content == data[start:end+1]
        assert r.headers["content-range"] == f"bytes {start}-{end}/{len(data)}"
        assert r.headers["accept-ranges"] == "bytes" and r.headers["content-type"] == "audio/mpeg"
    for value in ("bytes=4-2", "bytes=-0", "bogus", f"bytes={len(data)}-"):
        r = client.get(url, headers={**auth, "Range": value})
        assert r.status_code == 416 and r.headers["content-range"] == f"bytes */{len(data)}"


def test_logout_and_restart(env, monkeypatch):
    audio_file(env[0] / "A.flac")
    with TestClient(create_app()) as c:
        token = c.post("/api/auth/login", json=dict(username="admin", password=env[2])).json()["token"]
        h = {"Authorization":"Bearer "+token}
        t = c.get("/api/tracks", headers=h).json()
        assert c.put("/api/settings", json=dict(server_volume=34, scan_interval=12), headers=h).status_code == 200
    with sqlite3.connect(env[1] / "ora-music.db") as db:
        assert token != db.execute("SELECT hash FROM tokens").fetchone()[0]
        assert env[2].encode() != db.execute("SELECT hash FROM users").fetchone()[0]
    monkeypatch.delenv("ORA_ADMIN_PASSWORD")
    with TestClient(create_app()) as c:
        assert c.get("/api/tracks", headers=h).json() == t
        assert c.get("/api/settings", headers=h).json() == dict(server_volume=34, scan_interval=12)
        assert c.get("/api/player", headers=h).json()["volume"] == 34
        assert c.post("/api/auth/logout", headers=h).status_code == 204
        assert c.get("/api/auth/me", headers=h).status_code == 401


@pytest.mark.parametrize("trusted", [True, False])
def test_proxy_login_throttle(env, trusted):
    app = create_app()
    wrapped = ProxyHeadersMiddleware(app, trusted_hosts="192.0.2.9" if trusted else "")
    with TestClient(wrapped, client=("192.0.2.9", 1234)) as c:
        for i in range(5):
            r = c.post("/api/auth/login", headers={"X-Forwarded-For":"192.0.2.2"},
                       json={"username":"admin","password":"wrong"})
            assert r.status_code == 401 and r.json()["code"] == "BAD_CREDENTIALS"
        for ip, expected in [("192.0.2.2", 429), ("192.0.2.3", 200 if trusted else 429)]:
            r = c.post("/api/auth/login", headers={"X-Forwarded-For":ip},
                       json={"username":"admin","password":env[2]})
            assert r.status_code == expected


@pytest.mark.parametrize("password", ["", "bitte-aendern"])
def test_initial_password(env, monkeypatch, password):
    monkeypatch.setenv("ORA_ADMIN_PASSWORD", password)
    with pytest.raises(RuntimeError, match="ORA_ADMIN_PASSWORD"), TestClient(create_app()):
        pass
