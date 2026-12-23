import shutil

import pytest
from fastapi.testclient import TestClient

from app.main import create_app
from conftest import audio_file


@pytest.fixture
def ids(client, env, auth):
    for name in ("A.mp3", "B.mp3", "C.mp3"):
        audio_file(env[0] / name, {"title": name[0], "album": "X", "artist": "Y"})
    client.post("/api/library/rescan", headers=auth)
    items = client.get("/api/tracks", headers=auth).json()["items"]
    return {t["title"]: t["id"] for t in items}


@pytest.mark.parametrize("method,route", [
    ("get", "/api/favorites"), ("get", "/api/playlists"), ("post", "/api/playlists"),
    ("put", "/api/favorites/t_" + "0" * 64), ("post", "/api/player/mode")])
def test_auth_required(client, method, route):
    assert getattr(client, method)(route).status_code == 401


def test_favorites(client, auth, ids):
    a, b = ids["A"], ids["B"]
    assert client.get("/api/favorites", headers=auth).json()["items"] == []
    assert client.put(f"/api/favorites/{a}", headers=auth).json() == {"track_id": a, "favorite": True}
    assert client.put(f"/api/favorites/{a}", headers=auth).status_code == 200
    client.put(f"/api/favorites/{b}", headers=auth)
    favs = client.get("/api/favorites", headers=auth).json()["items"]
    assert {t["id"] for t in favs} == {a, b} and all(t["favorite"] for t in favs)
    tracks = {t["id"]: t["favorite"] for t in client.get("/api/tracks", headers=auth).json()["items"]}
    assert tracks == {a: True, b: True, ids["C"]: False}
    assert client.get(f"/api/tracks/{a}", headers=auth).json()["favorite"] is True
    assert client.delete(f"/api/favorites/{a}", headers=auth).json()["favorite"] is False
    assert client.delete(f"/api/favorites/{a}", headers=auth).status_code == 200
    assert [t["id"] for t in client.get("/api/favorites", headers=auth).json()["items"]] == [b]
    r = client.put("/api/favorites/t_" + "0" * 64, headers=auth)
    assert r.status_code == 404 and r.json()["code"] == "TRACK_NOT_FOUND"
    r = client.put("/api/favorites/kaputt", headers=auth)
    assert r.status_code == 422


def test_playlist_lifecycle(client, auth, ids):
    a, b, c = ids["A"], ids["B"], ids["C"]
    r = client.post("/api/playlists", headers=auth, json={"name": "  Auto   Mix ", "track_ids": [a, b]})
    assert r.status_code == 201
    pl = r.json()
    pid = pl["id"]
    assert pid.startswith("p_") and pl["name"] == "Auto Mix" and pl["track_count"] == 2 and pl["duration_ms"] > 0
    client.post("/api/playlists", headers=auth, json={"name": "abend"})
    names = [p["name"] for p in client.get("/api/playlists", headers=auth).json()["items"]]
    assert names == ["abend", "Auto Mix"]
    assert client.post(f"/api/playlists/{pid}/tracks", headers=auth, json={"track_ids": [c, a]}).json()["track_count"] == 4
    detail = client.get(f"/api/playlists/{pid}", headers=auth).json()
    assert [t["id"] for t in detail["tracks"]] == [a, b, c, a]
    assert [t["position"] for t in detail["tracks"]] == [0, 1, 2, 3]
    assert client.post(f"/api/playlists/{pid}/move", headers=auth,
                       json={"from_position": 2, "to_position": 0}).json()["track_count"] == 4
    assert [t["id"] for t in client.get(f"/api/playlists/{pid}", headers=auth).json()["tracks"]] == [c, a, b, a]
    assert client.delete(f"/api/playlists/{pid}/tracks/3", headers=auth).json()["track_count"] == 3
    assert [t["id"] for t in client.get(f"/api/playlists/{pid}", headers=auth).json()["tracks"]] == [c, a, b]
    assert client.patch(f"/api/playlists/{pid}", headers=auth, json={"name": "Neu"}).json()["name"] == "Neu"
    # Bleibt nach Neustart erhalten
    with TestClient(create_app()) as after:
        tracks = after.get(f"/api/playlists/{pid}", headers=auth).json()["tracks"]
        assert [t["id"] for t in tracks] == [c, a, b]
    assert client.delete(f"/api/playlists/{pid}", headers=auth).status_code == 204
    assert client.get(f"/api/playlists/{pid}", headers=auth).status_code == 404


def test_playlist_validation(client, auth, ids):
    a = ids["A"]
    for name in ("", "   ", "x" * 101, "a\x00b"):
        r = client.post("/api/playlists", headers=auth, json={"name": name})
        assert r.status_code == 422, name
    r = client.post("/api/playlists", headers=auth, json={"name": "X", "track_ids": ["t_" + "1" * 64]})
    assert r.status_code == 404 and r.json()["code"] == "TRACK_NOT_FOUND"
    r = client.post("/api/playlists", headers=auth, json={"name": "X", "track_ids": ["boese"]})
    assert r.status_code == 422 and r.json()["code"] == "INVALID_TRACK"
    r = client.post("/api/playlists", headers=auth, json={"name": "X", "extra": 1})
    assert r.status_code == 422
    assert client.get("/api/playlists", headers=auth).json()["items"] == []
    pid = client.post("/api/playlists", headers=auth, json={"name": "X", "track_ids": [a]}).json()["id"]
    assert client.delete(f"/api/playlists/{pid}/tracks/5", headers=auth).status_code == 404
    r = client.post(f"/api/playlists/{pid}/move", headers=auth, json={"from_position": 0, "to_position": 3})
    assert r.status_code == 422
    assert client.post(f"/api/playlists/{pid}/tracks", headers=auth, json={"track_ids": []}).status_code == 422
    for bad in ("p_0000000000000000", "../x", "p_zz"):
        assert client.get(f"/api/playlists/{bad}", headers=auth).status_code == 404
        assert client.patch(f"/api/playlists/{bad}", headers=auth, json={"name": "Y"}).status_code == 404


def test_missing_track_hidden_and_back(client, env, auth, ids):
    a, b = ids["A"], ids["B"]
    pid = client.post("/api/playlists", headers=auth, json={"name": "X", "track_ids": [a, b]}).json()["id"]
    client.put(f"/api/favorites/{a}", headers=auth)
    moved = env[0].parent / "A.mp3.weg"
    shutil.move(env[0] / "A.mp3", moved)
    client.post("/api/library/rescan", headers=auth)
    detail = client.get(f"/api/playlists/{pid}", headers=auth).json()
    assert detail["playlist"]["track_count"] == 1
    assert [(t["id"], t["position"]) for t in detail["tracks"]] == [(b, 1)]
    assert client.get("/api/favorites", headers=auth).json()["items"] == []
    shutil.move(moved, env[0] / "A.mp3")
    client.post("/api/library/rescan", headers=auth)
    assert [t["id"] for t in client.get(f"/api/playlists/{pid}", headers=auth).json()["tracks"]] == [a, b]
    assert [t["id"] for t in client.get("/api/favorites", headers=auth).json()["items"]] == [a]


def test_web_cookie_needs_header(client, env, ids):
    r = client.post("/api/auth/session", json=dict(username="admin", password=env[2], device_name="Firefox"))
    assert r.status_code == 200
    r = client.put(f"/api/favorites/{ids['A']}")
    assert r.status_code == 403 and r.json()["code"] == "CSRF_CHECK_FAILED"
    assert client.put(f"/api/favorites/{ids['A']}", headers={"X-Ora-Web": "1"}).status_code == 200


def test_stale_playlist_positions(client, auth, ids):
    tracks = [ids["A"], ids["B"], ids["C"]]
    playlist = client.post("/api/playlists", headers=auth, json={"name": "Fahrt", "track_ids": tracks}).json()
    base = "/api/playlists/" + playlist["id"]
    version = {"expected_updated_at": playlist["updated_at"]}
    assert client.delete(base + "/tracks/0", headers=auth, params=version).status_code == 200
    stale = client.post(base + "/move", headers=auth, params=version,
                        json={"from_position": 0, "to_position": 1})
    assert stale.status_code == 409 and stale.json()["code"] == "PLAYLIST_CHANGED"
    assert client.delete(base + "/tracks/0", headers=auth, params=version).status_code == 409
    assert client.patch(base, headers=auth, params=version, json={"name": "Neu"}).status_code == 409
    assert client.post(base + "/tracks", headers=auth, params=version, json={"track_ids": tracks}).status_code == 409
    current = client.get(base, headers=auth).json()
    assert [t["id"] for t in current["tracks"]] == tracks[1:]
    version = {"expected_updated_at": current["playlist"]["updated_at"]}
    assert client.delete(base + "/tracks/0", headers=auth, params=version).status_code == 200
