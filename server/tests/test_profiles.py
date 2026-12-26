from contextlib import closing
import base64
import shutil
import sqlite3
from datetime import datetime, timezone

import pytest
from conftest import audio_file, color_image


@pytest.fixture
def library(client, auth, env):
    song = audio_file(env[0] / "one.flac", dict(title="Original", artist="Test", genre="Jazz", date="2021"))
    shutil.copyfile(song, env[0] / "two.flac")
    (env[0] / "broken.flac").write_bytes(b"bad")
    assert client.post("/api/library/rescan", headers=auth).is_success
    return client.get("/api/tracks/ids", headers=auth).json()["track_ids"]


@pytest.fixture
def listener(client, auth):
    who = dict(username="lea", password="hello-listener")
    assert client.post("/api/admin/users", headers=auth, json=who).is_success
    r = client.post("/api/auth/login", json=who)
    assert r.is_success
    return {"Authorization": "Bearer " + r.json()["token"]}


def test_profiles(client, library, auth, listener):
    t = library[0]
    assert client.get("/api/auth/me", headers=listener).json() == dict(username="lea", role="listener")
    for resource in (
        "settings",
        "subsonic",
        "downloads",
        "player",
        "admin/users",
        "admin/backups",
        "admin/diagnostics",
    ):
        assert client.get("/api/" + resource, headers=listener).status_code == 403
    assert client.post("/api/library/rescan", headers=listener).status_code == 403
    for a, b in [(auth, listener), (listener, auth)]:
        assert client.put("/api/favorites/" + t, headers=a).is_success
        assert client.get("/api/tracks/" + t, headers=b).json()["favorite"] is False
        assert not client.get("/api/favorites", headers=b).json()["items"]
        assert client.delete("/api/favorites/" + t, headers=a).is_success
        pl = client.post("/api/playlists", headers=a, json=dict(name="privat", track_ids=[t, t])).json()
        uri = "/api/playlists/" + pl["id"]
        assert client.get(uri, headers=b).status_code == 404
        assert client.delete(uri, headers=b).status_code == 404
        assert client.patch(uri, headers=b, json=dict(name="neu")).status_code == 404
        assert client.get(uri, headers=a).json()["playlist"]["track_count"] == 2
    assert len(client.get("/api/playlists", headers=listener).json()["items"]) == 1
    assert len(client.get("/api/auth/sessions", headers=listener).json()["items"]) == 1
    client.delete("/api/auth/sessions", headers=listener)
    assert client.get("/api/auth/me", headers=auth).is_success
    assert client.patch("/api/admin/users/lea", headers=auth, json={"enabled": False}).is_success
    assert client.get("/api/auth/me", headers=listener).status_code == 401


def test_history_mix_handoff(client, library, auth, listener):
    q = dict(track_ids=library + library, index=2, position_ms=337, device="Test")
    assert client.put("/api/handoff", headers=auth, json=q).is_success
    assert client.put("/api/handoff", headers=auth, json=dict(q, index=4)).status_code == 422
    state = client.get("/api/handoff", headers=auth).json()["state"]
    assert state.pop("updated_at") and q == state
    assert client.get("/api/handoff", headers=listener).json() == dict(state=None)
    assert client.post("/api/history", headers=auth, json={"track_id": library[0]}).is_success
    assert client.get("/api/home", headers=auth).json()["recent"][0]["id"] == library[0]
    assert client.get("/api/home", headers=listener).json()["recent"] == []
    for length in [4, 7]:
        period = datetime.now(timezone.utc).isoformat()[:length]
        assert client.get("/api/stats?period=" + period, headers=auth).json()["plays"] == 1
        assert client.get("/api/stats?period=" + period, headers=listener).json()["plays"] == 0
    assert len(client.get("/api/mix?mode=unplayed&genre=jazz&year=2021", headers=auth).json()["items"]) == 1
    assert not client.get("/api/mix?mode=random&year=2020", headers=auth).json()["items"]


def test_backup_restore(client, library, auth, listener):
    url = "/api/admin/backups"
    assert client.get(url, headers=auth).json()["items"]
    path = "/api/favorites/" + library[0]
    assert client.put(path, headers=listener).is_success
    r = client.post("/api/playlists", headers=auth, json={"name": "Test", "track_ids": library * 2})
    uri = "/api/playlists/" + r.json()["id"]
    snap = client.post(url, headers=auth).json()["id"]
    assert client.delete(uri, headers=auth).is_success
    assert client.delete(path, headers=listener).is_success
    restore = url + "/" + snap + "/restore"
    assert client.post(restore, headers=listener, json={"confirm": True}).status_code == 403
    assert client.post(restore, headers=auth, json={"confirm": False}).status_code == 422
    assert client.post(restore, headers=auth, json={"confirm": True}).is_success
    assert client.get(uri, headers=auth).json()["playlist"]["track_count"] == 4
    assert len(client.get("/api/favorites", headers=listener).json()["items"]) == 1
    assert not client.get("/api/favorites", headers=auth).json()["items"]


def test_diagnostics_and_edits(client, library, auth, env):
    r = client.get("/api/admin/diagnostics", headers=auth).json()
    assert len(r["duplicates"]) == 1 and r["errors"] == ["broken.flac"] and r["missing_covers"] == 2
    t = library[0]
    url = "/api/admin/tracks/" + t
    image = color_image(env[1] / "red.png", "red")
    body = dict(
        title="Neuer Titel",
        genre="Pop",
        artist="Neu",
        album="Platte",
        year=2022,
        cover=base64.b64encode(image.read_bytes()).decode(),
    )
    assert client.put(url, headers=auth, json=dict(body, cover="abc")).status_code == 422
    assert client.put(url, headers=auth, json=body).is_success
    client.post("/api/library/rescan", headers=auth)
    track = client.get("/api/tracks/" + t, headers=auth).json()
    assert track["title"] == "Neuer Titel" and track["cover_url"] and track["genre"] == "Pop"
    assert (env[0] / "one.flac").read_bytes() == (env[0] / "two.flac").read_bytes()
    assert client.delete(url, headers=auth).is_success
    assert client.get("/api/tracks/" + t, headers=auth).json()["title"] == "Original"


def test_migration(env):
    from app.core import Store

    store = Store()
    with closing(sqlite3.connect(store.file)) as db, db:
        db.executescript("""
            DROP TABLE favorites;
            CREATE TABLE favorites(track_id TEXT PRIMARY KEY, added_at TEXT NOT NULL);
            INSERT INTO favorites VALUES('old','now');
            DROP TABLE playlists;
            CREATE TABLE playlists(id TEXT PRIMARY KEY,name TEXT,created_at TEXT,updated_at TEXT);
            INSERT INTO playlists VALUES('p_0123456789abcdef','Old','1','2');
        """)
    store = Store()
    with store.db() as db:
        assert db.execute("SELECT owner FROM favorites").fetchone()[0] == ""
        assert db.execute("SELECT owner FROM playlists").fetchone()[0] == ""


def test_invalid_backup_rollback(client, auth, library, env):
    import json
    import gzip

    url = "/api/admin/backups"
    tid = library[0]
    client.put("/api/favorites/" + tid, headers=auth)
    client.put("/api/settings", headers=auth, json={"server_volume": 33})
    for _ in range(8):
        bid = client.post(url, headers=auth).json()["id"]
    snaps = client.get(url, headers=auth).json()["items"]
    assert len([item for item in snaps if item["id"].endswith("-manual")]) == 7
    path = env[1] / "backups" / (bid + ".json.gz")
    data = json.loads(gzip.decompress(path.read_bytes()))
    assert not {"users", "listeners", "private_state", "tokens"} & data["tables"].keys()
    assert env[2] not in json.dumps(data)
    client.delete("/api/favorites/" + tid, headers=auth)
    client.put("/api/settings", headers=auth, json={"server_volume": 55})
    restore = url + "/" + bid + "/restore"
    before = client.post(restore, headers=auth, json={"confirm": True}).json()["id"]
    assert client.get("/api/settings", headers=auth).json()["server_volume"] == 33
    assert client.post(url + "/" + before + "/restore", headers=auth, json={"confirm": True}).is_success
    assert client.get("/api/settings", headers=auth).json()["server_volume"] == 55
    data["tables"]["stars"] = [["bad"]]
    path.write_bytes(gzip.compress(json.dumps(data).encode()))
    assert client.post(restore, headers=auth, json={"confirm": True}).status_code == 422
    assert client.get("/api/settings", headers=auth).json()["server_volume"] == 55
    assert not client.get("/api/favorites", headers=auth).json()["items"]


def test_profile_mix_scope_and_password(client, auth, library, listener):
    res = client.post("/api/mixes", headers=listener, json=dict(name="Lea", mode="unplayed", year=2021))
    mid = res.json()["id"]
    assert not client.get("/api/mixes", headers=auth).json()["items"]
    assert client.delete("/api/mixes/" + mid, headers=auth).status_code == 404
    assert client.get("/api/mixes", headers=listener).json()["items"][0]["year"] == 2021
    assert client.delete("/api/mixes/" + mid, headers=listener).is_success
    assert (
        client.post(
            "/api/admin/users", headers=auth, json=dict(username="Admin", password="new-password")
        ).status_code
        == 409
    )
    assert client.post(
        "/api/auth/password",
        headers=listener,
        json=dict(current_password="hello-listener", new_password="changed-111"),
    ).is_success
    assert client.post("/api/auth/login", json=dict(username="lea", password="changed-111")).is_success
    assert client.get("/api/auth/me", headers=auth).json()["role"] == "admin"
    assert client.get("/api/home", headers={**auth, "x-ora-user": "lea"}).status_code == 401
    assert client.get("/api/auth/me", headers=auth).is_success
