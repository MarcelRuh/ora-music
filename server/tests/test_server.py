import base64
import os
import sqlite3
from contextlib import closing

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
    audio_file(file.parent / "02 Zweites.flac")
    client.post("/api/library/rescan", headers=auth)
    tracks = client.get("/api/folders", params={"path": "Album"}, headers=auth).json()["tracks"]
    assert [t["cover_url"] for t in tracks] == [url, url]
    plain = url.split("?")[0]
    assert client.get(plain).status_code == client.get(plain + "?sig=wrong").status_code == 401
    assert client.get(plain, headers=auth).content == png
    result = client.get(url)
    assert result.content == png and result.headers["cache-control"] == "private, max-age=86400"
    assert (env[1] / "cover.key").stat().st_mode & 0o777 == 0o600


def test_resolve_tracks(client, env, auth):
    audio_file(env[0] / "a.flac")
    audio_file(env[0] / "b.flac")
    client.post("/api/library/rescan", headers=auth)
    a, b = client.get("/api/tracks", headers=auth).json()["items"]
    assert client.get("/api/tracks/ids").status_code == 401
    assert client.get("/api/tracks/ids", headers=auth).json() == {"track_ids": [a["id"], b["id"]]}
    path = "/api/tracks/resolve"
    assert client.post(path, json={"track_ids": [a["id"]]}).status_code == 401

    def request(ids):
        return client.post(path, json={"track_ids": ids}, headers=auth)

    assert request([b["id"], "t_" + "0"*64, a["id"], b["id"]]).json() == {"items": [b, a, b]}
    assert request([a["id"]]*500).json()["items"] == [a]*500
    for invalid in ([], ["t_1234"], [a["id"] + "x"], [a["id"]]*501):
        assert request(invalid).status_code == 422


def test_search_words_and_ranking(client, env, auth):
    audio_file(env[0] / "a.flac", {"artist": "Beyoncé", "album": "Été", "title": "Straße"})
    audio_file(env[0] / "b.flac", {"artist": "A", "title": "Auf der Straße"})
    audio_file(env[0] / "c.flac", {"artist": "A", "title": "Straßenfest"})
    client.post("/api/library/rescan", headers=auth)

    def titles(query):
        found = client.get("/api/search", params={"q": query}, headers=auth).json()
        return [t["title"] for t in found["tracks"]]

    assert titles("STRASSE") == ["Straße", "Straßenfest", "Auf der Straße"]
    assert titles("ete  stra beyonce") == ["Straße"]
    assert titles("%_") == []


def test_folder_index_keeps_prefix_literal(client, env, auth):
    for name in ("Ä%_", "Ä%_0", "ä%_", "Äxy", "Ä%_/Unterordner"):
        audio_file(env[0] / name / "Lied.flac")
    client.post("/api/library/rescan", headers=auth)
    folder = client.get("/api/folders", headers=auth, params={"path": "Ä%_"}).json()
    assert len(folder["tracks"]) == 1
    assert [(d["path"], d["track_count"]) for d in folder["folders"]] == [("Ä%_/Unterordner", 1)]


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
    with closing(sqlite3.connect(env[1] / "ora-music.db")) as db:
        assert token != db.execute("SELECT hash FROM tokens").fetchone()[0]
        assert env[2].encode() != db.execute("SELECT hash FROM users").fetchone()[0]
    monkeypatch.delenv("ORA_ADMIN_PASSWORD")
    with TestClient(create_app()) as c:
        assert c.get("/api/tracks", headers=h).json() == t
        assert c.get("/api/settings", headers=h).json() == dict(server_volume=34, scan_interval=12, normalize=True)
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


@pytest.mark.parametrize("password", ["", "bitte-aendern", "kurz", " " * 12, pytest.param("p" * 4097, id="too-long")])
def test_initial_password(env, monkeypatch, password):
    monkeypatch.setenv("ORA_ADMIN_PASSWORD", password)
    with pytest.raises(RuntimeError, match="ORA_ADMIN_PASSWORD"), TestClient(create_app()):
        pass


WEB = {"X-Ora-Web": "1"}


def web_login(c, password, name="Firefox"):
    r = c.post("/api/auth/session", json=dict(username="admin", password=password, device_name=name))
    assert r.status_code == 200 and r.json() == {"username": "admin"}
    return r


def test_web_pages(client):
    page = client.get("/")
    assert page.status_code == 200 and page.headers["content-type"].startswith("text/html")
    assert "script-src 'self'" in page.headers["content-security-policy"]
    assert page.headers["x-frame-options"] == "DENY" and "/web/app.js" in page.text
    script = client.get("/web/app.js")
    assert script.status_code == 200 and "javascript" in script.headers["content-type"]
    assert client.get("/web/app.css").headers["content-type"].startswith("text/css")
    for path in ("/web/index.html", "/web/x", "/web/..%2Fmain.py"):
        assert client.get(path).status_code == 404
    admin = client.get("/admin", follow_redirects=False)
    assert admin.status_code == 307 and admin.headers["location"] == "/#/verwaltung"


def test_cookie_session(client, env):
    audio_file(env[0] / "Lied.flac")
    r = web_login(client, env[2])
    cookie = r.headers["set-cookie"]
    assert "ora_session=" in cookie and "HttpOnly" in cookie and "SameSite=lax" in cookie
    assert "Max-Age=7776000" in cookie and "Secure" not in cookie and "token" not in r.json()
    assert client.get("/api/auth/me").json() == {"username": "admin", "role": "admin"}
    assert client.post("/api/library/rescan").status_code == 403
    assert client.post("/api/library/rescan").json()["code"] == "CSRF_CHECK_FAILED"
    assert client.post("/api/library/rescan", headers=WEB).json()["added"] == 1
    track = client.get("/api/tracks").json()["items"][0]
    assert client.get(track["stream_url"]).content == (env[0] / "Lied.flac").read_bytes()
    items = client.get("/api/auth/sessions").json()["items"]
    assert [(i["kind"], i["device_name"], i["current"]) for i in items] == [("web", "Firefox", True)]
    assert client.post("/api/auth/logout").status_code == 403
    out = client.post("/api/auth/logout", headers=WEB)
    assert out.status_code == 204 and 'ora_session=""' in out.headers["set-cookie"]
    assert client.get("/api/auth/me").status_code == 401


def test_bearer_beats_cookie(client, env, auth):
    web_login(client, env[2])
    # Bearer-Anfragen brauchen keinen CSRF-Header, auch wenn ein Cookie mitkommt.
    assert client.post("/api/library/rescan", headers=auth).status_code == 200
    assert client.get("/api/auth/me", headers={"Authorization": "Bearer falsch"}).status_code == 401


def test_sessions_and_revoke(client, env, auth):
    web_login(client, env[2])
    items = client.get("/api/auth/sessions", headers=auth).json()["items"]
    assert sorted(i["kind"] for i in items) == ["app", "web"]
    web = next(i for i in items if i["kind"] == "web")
    assert not web["current"] and next(i for i in items if i["kind"] == "app")["current"]
    assert client.delete("/api/auth/sessions/unbekannt", headers=auth).status_code == 404
    assert client.delete("/api/auth/sessions/" + web["id"], headers=auth).status_code == 204
    assert client.get("/api/auth/me").status_code == 401  # Cookie ist noch da, Sitzung aber widerrufen
    web_login(client, env[2], "Zweiter")
    web_login(client, env[2], "Dritter")
    assert client.delete("/api/auth/sessions", headers=auth).status_code == 204
    assert [i["current"] for i in client.get("/api/auth/sessions", headers=auth).json()["items"]] == [True]
    # Die eigene Sitzung widerrufen meldet ab und löscht das Cookie.
    web_login(client, env[2])
    own = next(i for i in client.get("/api/auth/sessions").json()["items"] if i["current"])
    r = client.delete("/api/auth/sessions/" + own["id"], headers=WEB)
    assert r.status_code == 204 and "ora_session" in r.headers["set-cookie"]
    assert client.get("/api/auth/me").status_code == 401


def test_password_change_survives_restart(env, monkeypatch):
    with TestClient(create_app()) as c:
        token = c.post("/api/auth/login", json=dict(username="admin", password=env[2])).json()["token"]
        h = {"Authorization": "Bearer " + token}
        other = c.post("/api/auth/login", json=dict(username="admin", password=env[2])).json()["token"]
        body = dict(current_password="falsch", new_password="neues-passwort-1")
        r = c.post("/api/auth/password", json=body, headers=h)
        assert r.status_code == 403 and r.json()["code"] == "BAD_PASSWORD"
        weak = c.post("/api/auth/password", json=dict(current_password=env[2], new_password="kurz"), headers=h)
        assert weak.status_code == 422
        body["current_password"] = env[2]
        assert c.post("/api/auth/password", json=body, headers=h).status_code == 204
        assert c.get("/api/auth/me", headers=h).status_code == 200
        assert c.get("/api/auth/me", headers={"Authorization": "Bearer " + other}).status_code == 401
    # Neustart mit unverändertem ORA_ADMIN_PASSWORD: das neue Passwort bleibt.
    with TestClient(create_app()) as c:
        assert c.post("/api/auth/login", json=dict(username="admin", password=env[2])).status_code == 401
        assert c.post("/api/auth/login", json=dict(username="admin", password="neues-passwort-1")).status_code == 200
        assert c.get("/api/auth/me", headers=h).status_code == 200
    # Ein neues ORA_ADMIN_PASSWORD setzt zurück und meldet alle Geräte ab.
    monkeypatch.setenv("ORA_ADMIN_PASSWORD", "reset-passwort-2")
    with TestClient(create_app()) as c:
        assert c.get("/api/auth/me", headers=h).status_code == 401
        assert c.post("/api/auth/login", json=dict(username="admin", password="neues-passwort-1")).status_code == 401
        assert c.post("/api/auth/login", json=dict(username="admin", password="reset-passwort-2")).status_code == 200


def test_tracks_by_artist(client, env, auth):
    audio_file(env[0] / "a.flac", {"artist": "Erste", "title": "Eins"})
    audio_file(env[0] / "b.flac", {"artist": "Zweite", "title": "Zwei"})
    client.post("/api/library/rescan", headers=auth)
    r = client.get("/api/tracks", params={"artist": "Zweite"}, headers=auth).json()
    assert r["total"] == 1 and r["items"][0]["title"] == "Zwei"


def test_folders(client, env, auth):
    audio_file(env[0] / "Remix1" / "b Lied.flac", {"title": "Zweites", "album": "X"})
    audio_file(env[0] / "Remix1" / "a Lied.flac", {"title": "Erstes", "album": "Y"})
    audio_file(env[0] / "Remix1" / "Mehr" / "c.flac", {"title": "Drittes"})
    audio_file(env[0] / "lose.flac", {"title": "Lose"})
    client.post("/api/library/rescan", headers=auth)
    root = client.get("/api/folders", headers=auth).json()
    assert root["path"] == "" and root["parent"] is None
    assert [(f["name"], f["path"], f["track_count"]) for f in root["folders"]] == [("Remix1", "Remix1", 3)]
    assert [t["title"] for t in root["tracks"]] == ["Lose"]
    remix = client.get("/api/folders", params={"path": "Remix1/"}, headers=auth).json()
    assert (remix["name"], remix["parent"]) == ("Remix1", "")
    assert [t["title"] for t in remix["tracks"]] == ["Erstes", "Zweites"]
    assert remix["tracks"][0]["stream_url"].startswith("/api/tracks/") and "path" not in remix["tracks"][0]
    assert [(f["path"], f["track_count"]) for f in remix["folders"]] == [("Remix1/Mehr", 1)]
    sub = client.get("/api/folders", params={"path": "Remix1/Mehr"}, headers=auth).json()
    assert sub["parent"] == "Remix1" and [t["title"] for t in sub["tracks"]] == ["Drittes"]
    assert client.get("/api/folders", params={"path": "Remix"}, headers=auth).status_code == 404
    for bad in ("../etc", "Remix1/../x", "a//b"):
        assert client.get("/api/folders", params={"path": bad}, headers=auth).status_code == 422
    assert client.get("/api/folders").status_code == 401


def test_web_session_lifetime_and_app_login(client, auth, env):
    login = web_login(client, env[2])
    assert "Max-Age=7776000" in login.headers["set-cookie"]
    with client.app.state.store.db() as db:
        db.execute("UPDATE tokens SET created_at=datetime('now', '-89 days')")
    assert client.get("/api/auth/me").status_code == 200
    with client.app.state.store.db() as db:
        db.execute("UPDATE tokens SET created_at=datetime('now', '-91 days')")
    assert client.get("/api/auth/me").status_code == 401
    sessions = client.get("/api/auth/sessions", headers=auth).json()["items"]
    assert [item["kind"] for item in sessions] == ["app"]


def test_private_responses(client, env):
    for response in (client.get("/api/auth/me"), web_login(client, env[2]), client.get("/api/tracks"),
                     client.get("/api/auth/sessions"), client.get("/rest/ping.view")):
        assert response.headers["cache-control"] == "no-store"
        assert response.headers["x-content-type-options"] == "nosniff"
        assert response.headers["referrer-policy"] == "no-referrer"


def test_login_body_limit(client):
    for route in ("/api/auth/login", "/api/auth/session"):
        response = client.post(route, json={"username": "admin", "password": "a" * 100000})
        assert response.status_code == 413
        assert response.json()["code"] == "REQUEST_TOO_LARGE"


def test_legacy_password_and_secret_file(env, monkeypatch, tmp_path):
    # Einen Stand vor Einführung der Mindestlänge nachbilden.
    with TestClient(create_app()) as c:
        store = c.app.state.store
        with store.db() as db:
            store._set_password(db, "alt")
            db.execute("DELETE FROM private_state WHERE key='admin_env'")
    secret = tmp_path / "secret"
    monkeypatch.setenv("ORA_ADMIN_PASSWORD_FILE", str(secret))
    secret.write_text("alt\n")
    with TestClient(create_app()) as c:
        web_login(c, "alt")
    secret.write_text("neu\n")
    with pytest.raises(RuntimeError, match="ORA_ADMIN_PASSWORD"), TestClient(create_app()):
        pass
    secret.write_text(env[2] + "\n")
    with TestClient(create_app()) as c:
        web_login(c, env[2])


def test_admin_name_change_with_same_secret(env, monkeypatch):
    with TestClient(create_app()) as c:
        web_login(c, env[2])
    monkeypatch.setenv("ORA_ADMIN_USER", "musik")
    with TestClient(create_app()) as c:
        assert c.post("/api/auth/login", json=dict(username="musik", password=env[2])).status_code == 200
