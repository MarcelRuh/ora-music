"""Lautheit, MP3-Umwandlung (Datensparmodus) und Subsonic-Schnittstelle."""
import hashlib
import secrets
import subprocess
import time
import xml.etree.ElementTree as ET

from fastapi.testclient import TestClient

from app.loudness import gain_db, measure
from app.main import create_app
from conftest import audio_file, color_image

NS = "{http://subsonic.org/restapi}"


def tracks(client, auth):
    return {t["title"]: t for t in client.get("/api/tracks", headers=auth).json()["items"]}


def enable(client, auth):
    r = client.put("/api/subsonic", json=dict(enabled=True), headers=auth)
    assert r.status_code == 200 and r.json()["enabled"] is True
    return r.json()


def params(cfg, **extra):
    salt = secrets.token_hex(6)
    token = hashlib.md5((cfg["password"] + salt).encode()).hexdigest()
    return dict(u=cfg["username"], t=token, s=salt, c="test", v="1.16.1", f="json", **extra)


def call(client, cfg, method, **extra):
    r = client.get(f"/rest/{method}", params=params(cfg, **extra))
    assert r.status_code == 200
    return r.json()["subsonic-response"]


def test_track_covers_in_shared_album(client, env, auth):
    config = enable(client, auth)
    images = {}
    folder = env[0] / "Mix"
    for title, color in (("A", "green"), ("B", "blue")):
        audio_file(folder / f"{title}.opus")
        suffix = "webp" if title == "B" else "jpg"
        images[title] = color_image(folder / f"{title}.{suffix}", color).read_bytes()
    audio_file(folder / "C.opus")
    client.post("/api/library/rescan", headers=auth)
    a, b, c = client.get("/api/folders", headers=auth, params={"path": "Mix"}).json()["tracks"]
    assert c["cover_url"] is None
    assert client.get(b["cover_url"]).headers["content-type"] == "image/webp"
    albums = client.get("/api/albums", headers=auth, params={"artist": a["artist"]}).json()["items"]
    assert albums == client.get("/api/albums", headers=auth).json()["items"]
    assert client.get("/api/albums", headers=auth, params={"artist": "Nobody"}).json()["items"] == []
    assert a["album_id"] == b["album_id"] and a["cover_url"] != b["cover_url"]
    assert client.get("/api/folders", headers=auth).json()["folders"][0]["cover_url"] == a["cover_url"]
    for track in (a, b):
        image = images[track["title"]]
        assert client.get(track["cover_url"]).content == image
        song = call(client, config, "getSong", id=track["id"])["song"]
        for cid in (song["coverArt"], track["id"]):
            cover = client.get("/rest/getCoverArt", params=params(config, id=cid))
            assert cover.content == image
            assert cover.headers["content-type"] == ("image/webp" if track is b else "image/jpeg")
    pl = client.post("/api/playlists", headers=auth,
                     json={"name": "Mix", "track_ids": [b["id"], a["id"]]}).json()
    assert pl["cover_url"] == b["cover_url"]
    assert client.get("/rest/getCoverArt", params=params(config, id=pl["id"])).content == images["B"]


# -- Lautheit ---------------------------------------------------------------------------------

def test_gain_rules():
    assert gain_db(None) is None
    assert gain_db(-8.0, 1.0) == -6.0                 # zu laut → leiser
    assert gain_db(-20.0, 0.5) == 5.02                # leise → lauter, aber Spitze bleibt unter -1 dBFS
    assert gain_db(-20.0, 0.95) == 0.0                # keine Reserve → nicht anheben
    assert gain_db(-60.0, None) == 12.0               # Obergrenze
    assert gain_db(30.0, 1.0) == -20.0                # Untergrenze


def test_replaygain_tags_and_measurement(env, client, auth):
    audio_file(env[0] / "rg.mp3", {"title": "RG", "REPLAYGAIN_TRACK_GAIN": "-3.50 dB",
                                    "REPLAYGAIN_TRACK_PEAK": "0.5", "REPLAYGAIN_ALBUM_GAIN": "-2 dB"})
    audio_file(env[0] / "plain.flac", {"title": "Plain"})
    client.post("/api/library/rescan", headers=auth)
    items = tracks(client, auth)
    assert items["RG"]["gain_db"] == 0.5              # -18 + 3.5 = -14.5 LUFS → +0.5 dB auf -14 LUFS
    assert items["Plain"]["gain_db"] is None          # Messung ist im Test abgeschaltet
    with open(env[0] / "plain.flac", "rb") as f:
        result = measure(f)
    assert result and -30 < result["lufs"] < -10 and 0 < result["peak"] <= 1
    status = client.get("/api/library/status", headers=auth).json()["loudness"]
    assert status["enabled"] is False and status["analyzed"] == 1


def test_background_measurement(env, monkeypatch):
    audio_file(env[0] / "a.flac", {"title": "A"})
    monkeypatch.setenv("ORA_LOUDNESS", "on")
    with TestClient(create_app()) as c:
        h = {"Authorization": "Bearer " + c.post("/api/auth/login", json=dict(
            username="admin", password=env[2])).json()["token"]}
        loudness = c.app.state.loudness
        for _ in range(200):
            if loudness.status()["pending"] == 0 and not loudness.status()["analyzing"]:
                break
            loudness.wake.set()
            time.sleep(0.05)
        assert loudness.status()["analyzed"] == 1
        assert isinstance(tracks(c, h)["A"]["gain_db"], float)


# -- Datensparmodus ---------------------------------------------------------------------------

def test_transcode_with_range(env, client, auth):
    audio_file(env[0] / "x.flac", {"title": "X"})
    client.post("/api/library/rescan", headers=auth)
    tid = tracks(client, auth)["X"]["id"]
    r = client.get(f"/api/tracks/{tid}/stream?bitrate=96", headers=auth)
    assert r.status_code in (200, 206) and r.headers["x-ora-transcoded"] == "mp3;96"
    assert r.headers["content-type"] == "audio/mpeg" and len(r.content) == int(r.headers["content-length"]) == 12000
    assert r.content[:2] in (b"\xff\xfb", b"\xff\xf3", b"\xff\xfa") or r.content[:3] == b"ID3"
    r = client.get(f"/api/tracks/{tid}/stream?bitrate=96", headers={**auth, "Range": "bytes=6000-"})
    assert r.status_code == 206 and r.headers["content-range"] == "bytes 6000-11999/12000"
    assert len(r.content) == 6000
    r = client.get(f"/api/tracks/{tid}/stream?bitrate=96", headers={**auth, "Range": "bytes=-1"})
    assert r.status_code == 206 and r.headers["content-range"] == "bytes 11999-11999/12000"
    assert len(r.content) == 1
    r = client.head(f"/api/tracks/{tid}/stream?bitrate=96", headers=auth)
    assert r.status_code in (200, 206) and r.headers["content-length"] == "12000"
    original = client.get(f"/api/tracks/{tid}/stream", headers=auth)
    assert original.status_code == 200 and original.headers["content-type"] == "audio/flac"
    assert client.get(f"/api/tracks/{tid}/stream?bitrate=999", headers=auth).status_code == 422


def test_transcode_rejects_unreadable_audio_and_releases_slot(env, client, auth, monkeypatch):
    import threading
    from app import streaming

    monkeypatch.setattr(streaming, "JOBS", threading.BoundedSemaphore(1))
    path = audio_file(env[0] / "x.flac", {"title": "X"})
    client.post("/api/library/rescan", headers=auth)
    url = f"/api/tracks/{tracks(client, auth)['X']['id']}/stream?bitrate=96"
    original = path.read_bytes()
    path.write_bytes(b"")
    response = client.get(url, headers=auth)
    assert response.status_code == 422 and response.json()["code"] == "TRANSCODE_FAILED"
    path.write_bytes(original)
    assert client.get(url, headers=auth).headers["x-ora-transcoded"] == "mp3;96"


def test_transcode_start_timeout_releases_slot(env, client, auth, monkeypatch):
    import threading
    from unittest.mock import Mock
    from app import streaming

    audio_file(env[0] / "x.flac", {"title": "X"})
    client.post("/api/library/rescan", headers=auth)
    url = f"/api/tracks/{tracks(client, auth)['X']['id']}/stream?bitrate=96"
    monkeypatch.setattr(streaming, "JOBS", threading.BoundedSemaphore(1))
    with monkeypatch.context() as patch:
        selector = Mock()
        selector.poll.return_value.poll.return_value = []
        patch.setattr(streaming, "select", selector)
        response = client.get(url, headers=auth)
        assert response.status_code == 503 and response.json()["code"] == "TRANSCODE_TIMEOUT"
    assert client.get(url, headers=auth).status_code == 200


def test_small_mp3_is_not_transcoded(env, client, auth):
    subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i", "sine=frequency=440:duration=2",
                    "-ac", "2", "-b:a", "256k", "-metadata", "title=S", str(env[0] / "s.mp3")], check=True)
    client.post("/api/library/rescan", headers=auth)
    tid = tracks(client, auth)["S"]["id"]
    r = client.get(f"/api/tracks/{tid}/stream?bitrate=320", headers=auth)
    assert r.status_code == 200 and "x-ora-transcoded" not in r.headers
    r = client.get(f"/api/tracks/{tid}/stream?bitrate=128", headers=auth)
    assert r.headers["x-ora-transcoded"] == "mp3;128"

    # Die gemeldete MP3-Dauer kann durch das letzte Frame knapp über zwei Sekunden liegen.
    cfg = enable(client, auth)
    tail = client.get("/rest/stream", params=params(cfg, id=tid, maxBitRate=128, timeOffset=2))
    assert tail.status_code == 200 and tail.headers["content-type"] == "audio/mpeg"
    assert len(tail.content) == int(tail.headers["content-length"]) < 1600


# -- Subsonic ---------------------------------------------------------------------------------

def test_subsonic_settings_and_auth(env, client, auth):
    cfg = client.get("/api/subsonic", headers=auth).json()
    assert cfg["available"] and not cfg["enabled"] and cfg["username"] == "admin" and cfg["path"] == "/rest"
    assert len(cfg["password"]) == 23
    off = call(client, cfg, "ping")
    assert off["status"] == "failed" and off["error"]["code"] == 50
    assert client.get("/api/subsonic").status_code == 401
    cfg = enable(client, auth)
    ok = call(client, cfg, "ping.view")
    assert ok["status"] == "ok" and ok["openSubsonic"] is True and ok["serverVersion"] == "1.4.1"
    # Klartext- und enc:-Passwort, XML-Ausgabe
    r = client.get("/rest/ping", params=dict(u="admin", p=cfg["password"], c="t", v="1.13.0"))
    root = ET.fromstring(r.content)
    assert root.tag == NS + "subsonic-response" and root.get("status") == "ok"
    r = client.get("/rest/ping", params=dict(u="admin", p="enc:" + cfg["password"].encode().hex(), f="json"))
    assert r.json()["subsonic-response"]["status"] == "ok"
    # Fehlerfälle
    assert client.get("/rest/ping", params=dict(f="json")).json()["subsonic-response"]["error"]["code"] == 10
    assert client.get("/rest/ping", params=dict(apiKey="x", f="json")).json()["subsonic-response"]["error"]["code"] == 42
    bad = client.get("/rest/ping", params=dict(u="admin", p="falsch", f="json")).json()["subsonic-response"]
    assert bad["error"]["code"] == 40
    wrong_user = dict(params(cfg), u="jemand")
    assert client.get("/rest/ping", params=wrong_user).json()["subsonic-response"]["error"]["code"] == 40
    # Ohne Anmeldung erlaubt
    ext = client.get("/rest/getOpenSubsonicExtensions", params=dict(f="json")).json()["subsonic-response"]
    assert {e["name"] for e in ext["openSubsonicExtensions"]} == {"formPost", "transcodeOffset"}
    # Neues Passwort macht das alte ungültig
    new = client.post("/api/subsonic/password", headers=auth).json()
    assert new["password"] != cfg["password"]
    assert call(client, cfg, "ping")["error"]["code"] == 40
    assert call(client, new, "ping")["status"] == "ok"


def test_subsonic_rate_limit(env, client, auth):
    cfg = enable(client, auth)
    for _ in range(5):
        client.get("/rest/ping", params=dict(u="admin", p="nein", f="json"))
    locked = call(client, cfg, "ping")
    assert locked["status"] == "failed" and "Fehlversuche" in locked["error"]["message"]


def test_subsonic_browse(env, client, auth):
    audio_file(env[0] / "The Band/One/01.flac", {"title": "Erster", "artist": "The Band", "album": "One",
                                                 "album_artist": "The Band", "track": "1", "date": "2001"})
    audio_file(env[0] / "The Band/One/02.flac", {"title": "Zweiter", "artist": "Gast", "album": "One",
                                                 "album_artist": "The Band", "track": "2", "date": "2001"})
    audio_file(env[0] / "Ärzte/Zwei/01.mp3", {"title": "Dritter", "artist": "Ärzte", "album": "Zwei",
                                               "album_artist": "Ärzte", "date": "1999"})
    client.post("/api/library/rescan", headers=auth)
    cfg = enable(client, auth)
    folders = call(client, cfg, "getMusicFolders")["musicFolders"]["musicFolder"]
    assert folders == [{"id": 1, "name": "Musik"}]
    index = call(client, cfg, "getArtists")["artists"]["index"]
    assert [i["name"] for i in index] == ["A", "B"]                      # Ä → A, „The“ wird ignoriert
    band = index[1]["artist"][0]
    assert band["name"] == "The Band" and band["albumCount"] == 1
    artist = call(client, cfg, "getArtist", id=band["id"])["artist"]
    album_id = artist["album"][0]["id"]
    assert artist["album"][0]["name"] == "One" and artist["album"][0]["songCount"] == 2
    album = call(client, cfg, "getAlbum", id=album_id)["album"]
    assert [s["title"] for s in album["song"]] == ["Erster", "Zweiter"] and album["year"] == 2001
    song = album["song"][0]
    assert song["suffix"] == "flac" and song["contentType"] == "audio/flac" and song["duration"] == 1
    assert song["size"] > 0 and song["albumId"] == album_id and song["isDir"] is False
    assert call(client, cfg, "getSong", id=song["id"])["song"]["title"] == "Erster"
    assert call(client, cfg, "getSong", id="t_" + "0" * 64)["error"]["code"] == 70
    directory = call(client, cfg, "getMusicDirectory", id=band["id"])["directory"]
    assert directory["child"][0]["id"] == album_id
    assert len(call(client, cfg, "getMusicDirectory", id=album_id)["directory"]["child"]) == 2
    indexes = call(client, cfg, "getIndexes")["indexes"]
    assert indexes["ignoredArticles"] and len(indexes["index"]) == 2
    # Albumlisten
    names = lambda kind, **kw: [a["name"] for a in call(client, cfg, "getAlbumList2", type=kind, **kw)
                                ["albumList2"].get("album", [])]
    assert names("alphabeticalByName") == ["One", "Zwei"]
    assert names("byYear", fromYear=2010, toYear=1990) == ["One", "Zwei"]
    assert names("byYear", fromYear=1990, toYear=2000) == ["Zwei"]
    assert names("frequent") == [] and names("starred") == []
    assert len(names("random", size=1)) == 1
    assert call(client, cfg, "getAlbumList2", type="byYear")["error"]["code"] == 10
    assert call(client, cfg, "getAlbumList", type="newest")["albumList"]["album"]
    # Suche
    found = call(client, cfg, "search3", query="zwei")["searchResult3"]
    assert {a["name"] for a in found["album"]} == {"Zwei"} and {s["title"] for s in found["song"]} == {"Zweiter", "Dritter"}
    mixed = call(client, cfg, "search3", query="dritt ARZTE")["searchResult3"]
    assert [s["title"] for s in mixed["song"]] == ["Dritter"]
    everything = call(client, cfg, "search3", query='""', songCount=10)["searchResult3"]
    assert len(everything["song"]) == 3 and len(everything["artist"]) == 2
    assert len(call(client, cfg, "getRandomSongs", size=2)["randomSongs"]["song"]) == 2
    # Leere, aber gültige Antworten
    assert call(client, cfg, "getGenres")["status"] == "ok"
    assert call(client, cfg, "getArtistInfo2", id=band["id"])["status"] == "ok"
    assert call(client, cfg, "gibtsNicht")["error"]["code"] == 0
    # Kein Cover in den Testdateien
    r = client.get("/rest/getCoverArt", params=params(cfg, id=album_id))
    assert r.json()["subsonic-response"]["error"]["code"] == 70


def test_subsonic_star_playlists_scrobble(env, client, auth):
    for n in (1, 2, 3):
        audio_file(env[0] / f"{n}.flac", {"title": f"T{n}", "album": "Alb", "artist": "Art", "track": str(n)})
    client.post("/api/library/rescan", headers=auth)
    cfg = enable(client, auth)
    songs = call(client, cfg, "getAlbumList2", type="newest")["albumList2"]["album"]
    album_id = songs[0]["id"]
    ids = [s["id"] for s in call(client, cfg, "getAlbum", id=album_id)["album"]["song"]]
    artist_id = songs[0]["artistId"]
    # Favoriten: Titel landen in den ORA-Favoriten
    assert call(client, cfg, "star", id=ids[0], albumId=album_id, artistId=artist_id)["status"] == "ok"
    assert client.get("/api/favorites", headers=auth).json()["items"][0]["id"] == ids[0]
    starred = call(client, cfg, "getStarred2")["starred2"]
    assert [s["id"] for s in starred["song"]] == [ids[0]]
    assert [a["id"] for a in starred["album"]] == [album_id] and [a["id"] for a in starred["artist"]] == [artist_id]
    call(client, cfg, "unstar", id=ids[0], albumId=album_id, artistId=artist_id)
    assert call(client, cfg, "getStarred")["starred"] == {}
    # Playlists
    created = call(client, cfg, "createPlaylist", name="Auto", songId=[ids[0], ids[1]])["playlist"]
    pid = created["id"]
    assert created["songCount"] == 2 and [e["id"] for e in created["entry"]] == ids[:2]
    assert client.get(f"/api/playlists/{pid}", headers=auth).json()["playlist"]["name"] == "Auto"
    call(client, cfg, "updatePlaylist", playlistId=pid, name="Fahrt", songIndexToRemove=0, songIdToAdd=ids[2])
    pl = call(client, cfg, "getPlaylist", id=pid)["playlist"]
    assert pl["name"] == "Fahrt" and [e["id"] for e in pl["entry"]] == [ids[1], ids[2]]
    replaced = call(client, cfg, "createPlaylist", playlistId=pid, songId=[ids[2]])["playlist"]
    assert [e["id"] for e in replaced["entry"]] == [ids[2]]
    assert [p["name"] for p in call(client, cfg, "getPlaylists")["playlists"]["playlist"]] == ["Fahrt"]
    assert call(client, cfg, "updatePlaylist", playlistId=pid, songIndexToRemove=9)["error"]["code"] == 70
    call(client, cfg, "deletePlaylist", id=pid)
    assert call(client, cfg, "getPlaylist", id=pid)["error"]["code"] == 70
    # Formular-POST (OpenSubsonic formPost)
    r = client.post("/rest/createPlaylist", data=dict(params(cfg), name="Formular", songId=ids[0]))
    assert r.json()["subsonic-response"]["playlist"]["name"] == "Formular"
    # Wiedergabezähler
    call(client, cfg, "scrobble", id=ids[1], submission="false")
    assert call(client, cfg, "getAlbumList2", type="frequent")["albumList2"] == {}
    call(client, cfg, "scrobble", id=ids[1])
    call(client, cfg, "scrobble", id=ids[1], time=1700000000000)
    song = call(client, cfg, "getSong", id=ids[1])["song"]
    assert song["playCount"] == 2 and song["played"].startswith("2023-11-14")
    assert call(client, cfg, "getAlbumList2", type="recent")["albumList2"]["album"][0]["playCount"] == 2
    # Warteschlange über Geräte hinweg
    call(client, cfg, "savePlayQueue", id=[ids[2], ids[0]], current=ids[0], position=1500)
    queue = call(client, cfg, "getPlayQueue")["playQueue"]
    assert [e["id"] for e in queue["entry"]] == [ids[2], ids[0]] and queue["position"] == 1500
    assert queue["current"] == ids[0]


def test_playlist_update_is_atomic(env, client, auth):
    audio_file(env[0] / "a.flac", {"title": "A"})
    client.post("/api/library/rescan", headers=auth)
    cfg = enable(client, auth)
    tid = tracks(client, auth)["A"]["id"]
    pl = call(client, cfg, "createPlaylist", name="Auto", songId=[tid, tid])["playlist"]
    for change in (dict(songIndexToRemove=0, songIdToAdd="t_" + "0" * 64),
                   dict(songIndexToRemove=-1), dict(songIndexToRemove=[0, 3])):
        response = call(client, cfg, "updatePlaylist", playlistId=pl["id"], name="Reise", **change)
        assert response["error"]["code"] == 70
        assert call(client, cfg, "getPlaylist", id=pl["id"])["playlist"] == pl


def test_playlist_removes_visible_indices_once(env, client, auth):
    for title in "ABC":
        audio_file(env[0] / f"{title}.flac", {"title": title})
    client.post("/api/library/rescan", headers=auth)
    cfg = enable(client, auth)
    items = tracks(client, auth)
    a, b, c = [items[t]["id"] for t in "ABC"]
    pid = call(client, cfg, "createPlaylist", name="Auto", songId=[a, b, c, a])["playlist"]["id"]
    # B ist zeitweise nicht im Musikordner. Die App sieht nur A, C, A.
    path = env[0] / "B.flac"
    hidden = path.rename(path.with_suffix(".bak"))
    client.post("/api/library/rescan", headers=auth)
    result = call(client, cfg, "updatePlaylist", playlistId=pid, name="Fahrt",
                  songIndexToRemove=[2, 0, 2], songIdToAdd=a)
    assert result["status"] == "ok"
    hidden.rename(path)
    client.post("/api/library/rescan", headers=auth)
    playlist = call(client, cfg, "getPlaylist", id=pid)["playlist"]
    assert playlist["name"] == "Fahrt"
    assert [entry["id"] for entry in playlist["entry"]] == [b, c, a]


def test_queue_resumes_when_current_track_is_missing(env, client, auth):
    for title in "ABC":
        audio_file(env[0] / f"{title}.flac", {"title": title})
    client.post("/api/library/rescan", headers=auth)
    cfg = enable(client, auth)
    items = tracks(client, auth)
    a, b, c = [items[t]["id"] for t in "ABC"]
    call(client, cfg, "savePlayQueue", id=[a, b, c, a], current=b, position=500)
    path = env[0] / "B.flac"
    hidden = path.rename(path.with_suffix(".bak"))
    client.post("/api/library/rescan", headers=auth)
    queue = call(client, cfg, "getPlayQueue")["playQueue"]
    assert [entry["id"] for entry in queue["entry"]] == [a, c, a]
    assert queue["current"] == c and queue["position"] == 0
    (env[0] / "C.flac").rename(env[0] / "C.bak")
    client.post("/api/library/rescan", headers=auth)
    queue = call(client, cfg, "getPlayQueue")["playQueue"]
    assert queue["current"] == a and queue["position"] == 0
    (env[0] / "A.flac").rename(env[0] / "A.bak")
    client.post("/api/library/rescan", headers=auth)
    assert "playQueue" not in call(client, cfg, "getPlayQueue")
    hidden.rename(path)
    client.post("/api/library/rescan", headers=auth)
    queue = call(client, cfg, "getPlayQueue")["playQueue"]
    assert queue["current"] == b and queue["position"] == 500


def test_subsonic_stream(env, client, auth):
    audio_file(env[0] / "x.flac", {"title": "X"})
    client.post("/api/library/rescan", headers=auth)
    cfg = enable(client, auth)
    tid = tracks(client, auth)["X"]["id"]
    raw = client.get("/rest/stream", params=params(cfg, id=tid))
    assert raw.status_code == 200 and raw.headers["content-type"] == "audio/flac"
    part = client.get("/rest/stream", params=params(cfg, id=tid), headers={"Range": "bytes=0-9"})
    assert part.status_code == 206 and len(part.content) == 10
    small = client.get("/rest/stream", params=params(cfg, id=tid, maxBitRate=128))
    assert small.headers["x-ora-transcoded"] == "mp3;128" and len(small.content) == 16000
    mp3 = client.get("/rest/stream", params=params(cfg, id=tid, format="mp3"))
    assert mp3.headers["x-ora-transcoded"] == "mp3;192"
    later = client.get("/rest/stream", params=params(cfg, id=tid, maxBitRate=128, timeOffset=0))
    assert later.status_code in (200, 206)
    assert client.get("/rest/stream", params=params(cfg, id=tid, format="raw", maxBitRate=64)).headers[
        "content-type"] == "audio/flac"
    assert client.get("/rest/download", params=params(cfg, id=tid)).content == raw.content
    missing = client.get("/rest/stream", params=params(cfg, id="t_" + "0" * 64)).json()["subsonic-response"]
    assert missing["error"]["code"] == 70
