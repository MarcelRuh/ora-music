import base64
import hashlib
import time
from urllib.parse import parse_qs, urlsplit

import httpx
import pytest


def test_unconfigured(client, auth):
    r = client.get("/api/spotify/status", headers=auth).json()
    assert r["configured"] is False and not r["connected"]
    assert "ORA_SPOTIFY_CLIENT_ID" in r["next_step"]
    assert client.post("/api/spotify/login", headers=auth).json()["code"] == "SPOTIFY_NOT_CONFIGURED"


@pytest.fixture
def remote(client, auth, monkeypatch):
    s = client.app.state.spotify
    s.configured, s.client_id, s.redirect = True, "test-client", "https://example.test/api/spotify/callback"
    def use(handler):
        s.client.close()
        s.client = httpx.Client(transport=httpx.MockTransport(handler))
    return s, use


@pytest.mark.parametrize("status,payload,code", [
    (403, {"error":{"reason":"PREMIUM_REQUIRED"}}, "PREMIUM_REQUIRED"),
    (403, {"error":{"message":"User not registered in the Developer Dashboard"}}, "USER_NOT_ALLOWLISTED"),
    (404, {"error":{"reason":"NO_ACTIVE_DEVICE"}}, "NO_ACTIVE_DEVICE"),
    (429, {"error":{"status":429}}, "SPOTIFY_RATE_LIMITED")])
def test_errors(client, auth, remote, status, payload, code):
    s, use = remote
    s.store.put("spotify", dict(access="a", refresh="b", expires=time.time()+3600))
    use(lambda req: httpx.Response(status, json=payload, headers={"Retry-After":"12"}))
    r = client.post("/api/spotify/next", headers=auth)
    assert r.status_code == status and r.json()["code"] == code and r.json()["detail"]
    if status == 429:
        assert r.headers["Retry-After"] == "12"


def test_connect_and_control(client, auth, remote):
    s, use = remote
    called = []
    fields = {}
    def handle(req):
        path = req.url.path
        called.append((req.method, path))
        if path == "/api/token":
            form = parse_qs(req.content.decode())
            if form["grant_type"] == ["authorization_code"]:
                verifier = form["code_verifier"][0]
                challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
                assert [challenge] == fields["code_challenge"]
                assert form["redirect_uri"] == [s.redirect]
                return httpx.Response(200, json=dict(access_token="first", refresh_token="refresh", expires_in=1))
            assert form["refresh_token"] == ["refresh"]
            return httpx.Response(200, json=dict(access_token="second", expires_in=3600))
        assert req.headers["authorization"] == "Bearer second"
        if path == "/v1/me":
            return httpx.Response(200, json={"display_name":"Musik"})
        if path.endswith("/devices"):
            return httpx.Response(200, json={"devices":[{"id":"id", "name":"Küche", "type":"Speaker"}]})
        if path == "/v1/me/player" and req.method == "GET":
            return httpx.Response(200, json={"device":{"id":"id", "name":"Küche","type":"Speaker"},
                                  "is_playing":True, "progress_ms":234,
                                  "item":{"name":"Titel","artists":[{"name":"Band"}],
                                          "album":{"name":"Album","images":[]},"duration_ms":12345}})
        if path == "/v1/me/player" and req.method == "PUT":
            import json
            assert json.loads(req.content) == {"device_ids":["id"],"play":True}
        return httpx.Response(204)
    use(handle)
    r = client.post("/api/spotify/login", headers=auth).json()
    fields = parse_qs(urlsplit(r["authorize_url"]).query)
    params = {"state": fields["state"][0], "code":"test"}
    assert "ora-music://spotify" in client.get("/api/spotify/callback", params=params).text
    assert client.get("/api/spotify/callback", params=params).status_code == 400
    assert client.get("/api/spotify/status", headers=auth).json()["account"] == {"display_name":"Musik","product":None}
    assert client.get("/api/spotify/devices", headers=auth).json()["items"][0]["id"] == "id"
    assert client.get("/api/spotify/playback", headers=auth).json()["track"]["artists"] == ["Band"]
    assert client.post("/api/spotify/transfer", headers=auth, json={"device_id":"id"}).status_code == 204
    for action in ("toggle", "next", "previous"):
        assert client.post("/api/spotify/"+action, headers=auth).status_code == 204
    assert ("PUT", "/v1/me/player/pause") in called and ("POST", "/v1/me/player/previous") in called
    assert client.post("/api/spotify/logout", headers=auth).status_code == 204
    r = client.get("/api/spotify/playback", headers=auth)
    # 409 statt 401: die App darf deswegen nicht von ora-music abmelden
    assert r.status_code == 409 and r.json()["code"] == "SPOTIFY_NOT_CONNECTED"


def test_web_playback(client, auth, remote):
    import json
    s, use = remote
    seen = {}
    def handle(req):
        path = req.url.path
        if path == "/api/token":
            return httpx.Response(200, json=dict(access_token="fresh", expires_in=3600, scope="streaming"))
        if path == "/v1/search":
            seen["search"] = dict(req.url.params)
            return httpx.Response(200, json={
                "tracks": {"items": [None, {"uri": "spotify:track:abc", "name": "Lied", "duration_ms": 1000,
                                            "artists": [{"name": "Band"}],
                                            "album": {"name": "Platte", "images": [{"url": "https://i.scdn.co/x",
                                                                                    "width": 640}]}}]},
                "albums": {"items": [{"uri": "spotify:album:def", "name": "Platte", "release_date": "2001-02-03",
                                      "artists": [{"name": "Band"}], "images": [], "total_tracks": 9}]},
                "playlists": {"items": [None, {"uri": "spotify:playlist:ghi", "name": "Liste",
                                               "owner": {"display_name": "Ich"}, "items": {"total": 4}}]}})
        if path == "/v1/me/playlists":
            return httpx.Response(200, json={"items": [{"uri": "spotify:playlist:ghi", "name": "Liste",
                                                        "tracks": {"total": 7}, "images": None}]})
        if path == "/v1/me/player/play":
            seen["play"] = (dict(req.url.params), json.loads(req.content) if req.content else None)
        return httpx.Response(204)
    use(handle)
    # alte Verbindung ohne streaming-Recht: neu verbinden nötig
    s.store.put("spotify", dict(access="old", refresh="r", expires=time.time() + 3600, scope="user-read-playback-state"))
    r = client.get("/api/spotify/token", headers=auth)
    assert r.status_code == 409 and r.json()["code"] == "SPOTIFY_RECONNECT_REQUIRED"
    s.store.put("spotify", dict(access="old", refresh="r", expires=time.time() + 10, scope="streaming user-read-email"))
    r = client.get("/api/spotify/token", headers=auth)
    assert r.status_code == 200 and r.json()["access_token"] == "fresh" and r.headers["cache-control"] == "no-store"
    found = client.get("/api/spotify/search", headers=auth, params={"q": "lied"}).json()
    assert seen["search"]["limit"] == "10"
    assert found["tracks"] == [dict(uri="spotify:track:abc", id="abc", name="Lied", artists=["Band"],
                                    artist_refs=[dict(id=None, name="Band")], album="Platte", album_id=None,
                                    image_url="https://i.scdn.co/x", duration_ms=1000, explicit=False)]
    assert found["next_offset"]["tracks"] is None and found["artists"] == []
    assert found["albums"][0]["year"] == "2001" and found["playlists"][0]["total"] == 4
    assert client.get("/api/spotify/playlists", headers=auth).json()["items"][0]["total"] == 7
    body = {"device_id": "web", "context_uri": "spotify:playlist:ghi", "offset": 2}
    assert client.post("/api/spotify/play", headers=auth, json=body).status_code == 204
    assert seen["play"] == ({"device_id": "web"}, {"context_uri": "spotify:playlist:ghi", "offset": {"position": 2}})
    body = {"device_id": "web", "context_uri": "spotify:playlist:ghi", "offset": 2, "offset_uri": "spotify:track:t9"}
    assert client.post("/api/spotify/play", headers=auth, json=body).status_code == 204
    assert seen["play"][1] == {"context_uri": "spotify:playlist:ghi", "offset": {"uri": "spotify:track:t9"}}
    for bad in ({"context_uri": "https://evil"}, {"uris": ["spotify:album:x"]}, {"uris": []},
                {"context_uri": "spotify:playlist:ghi", "offset_uri": "spotify:album:x"}):
        assert client.post("/api/spotify/play", headers=auth, json=bad).status_code == 422


def test_browse_and_library(client, auth, remote):
    import json
    s, use = remote
    seen = []
    track = lambda i, artist="a1": {"uri": f"spotify:track:t{i}", "name": f"Lied {i}", "duration_ms": 1000,
                                    "artists": [{"id": artist, "uri": f"spotify:artist:{artist}", "name": "Band"}],
                                    "album": {"uri": "spotify:album:al", "name": "Platte", "images": []}}
    def handle(req):
        path, params = req.url.path, dict(req.url.params)
        seen.append((req.method, path, params))
        if path == "/v1/search" and params["q"] == "tag:new":
            return httpx.Response(200, json={"albums": {"next": "x", "items": [
                {"uri": "spotify:album:n1", "name": "Neu", "release_date": "2026-12-01", "artists": []}]}})
        if path == "/v1/search" and params["type"] == "artist":
            return httpx.Response(200, json={"artists": {"next": "x", "items": [
                {"uri": "spotify:artist:a1", "name": "Band", "images": [], "genres": ["rock"]}]}})
        if path == "/v1/search":
            return httpx.Response(200, json={"tracks": {"items": [track(1), track(2, "fremd")]}})
        if path == "/v1/albums/al":
            return httpx.Response(200, json={"uri": "spotify:album:al", "name": "Platte", "artists": [],
                                             "images": [{"url": "https://i.scdn.co/c"}], "release_date": "1999",
                                             "tracks": {"next": "y", "items": [
                                                 {"uri": "spotify:track:t1", "name": "Eins", "artists": []}]}})
        if path == "/v1/albums/al/tracks":
            return httpx.Response(200, json={"items": [{"uri": "spotify:track:t2", "name": "Zwei", "artists": []}]})
        if path == "/v1/albums/weg":
            return httpx.Response(404, json={"error": {"status": 404, "message": "Non existing id"}})
        if path == "/v1/artists/a1":
            return httpx.Response(200, json={"uri": "spotify:artist:a1", "name": "Band", "images": []})
        if path == "/v1/artists/a1/albums":
            return httpx.Response(200, json={"items": [{"uri": "spotify:album:al", "name": "Platte"}]})
        if path == "/v1/playlists/mine":
            return httpx.Response(200, json={"uri": "spotify:playlist:mine", "name": "Meine", "items": {
                "total": 2, "items": [{"item": track(1)}, {"item": {"uri": "spotify:local:x", "name": "lokal"}}]}})
        if path == "/v1/playlists/other":
            return httpx.Response(200, json={"uri": "spotify:playlist:other", "name": "Fremd"})
        if path == "/v1/me/tracks":
            return httpx.Response(200, json={"total": 1, "items": [{"track": track(3)}]})
        if path == "/v1/me/following":
            return httpx.Response(200, json={"artists": {"next": "z", "cursors": {"after": "a1"}, "items": [
                {"uri": "spotify:artist:a1", "name": "Band"}]}})
        if path == "/v1/me/library/contains":
            return httpx.Response(200, json=[True, False])
        if path == "/v1/me/player/recently-played":
            return httpx.Response(200, json={"items": [{"track": track(1)}, {"track": track(1)}, {"track": track(2)}]})
        if path == "/v1/me/top/artists":
            return httpx.Response(403, json={"error": {"status": 403, "message": "Insufficient client scope"}})
        if path == "/v1/me/library":
            return httpx.Response(200)
        return httpx.Response(204)
    use(handle)
    s.store.put("spotify", dict(access="a", refresh="r", expires=time.time() + 3600, scope="streaming"))
    status = client.get("/api/spotify/status", headers=auth).json()
    assert status["streaming"] and status["needs_reconnect"] and "neu" in status["next_step"]
    from app.spotify import SCOPES
    s.store.put("spotify", dict(access="a", refresh="r", expires=time.time() + 3600, scope=SCOPES))
    assert client.get("/api/spotify/status", headers=auth).json()["needs_reconnect"] is False

    new = client.get("/api/spotify/new", headers=auth, params={"offset": 10}).json()
    assert new["items"][0]["id"] == "n1" and new["next_offset"] == 20
    assert seen[-1][2] == {"q": "tag:new", "type": "album", "limit": "10", "offset": "10"}
    found = client.get("/api/spotify/search", headers=auth, params={"q": "band", "type": "artist"}).json()
    assert found["artists"][0]["genres"] == ["rock"] and found["next_offset"]["artists"] == 10
    assert client.get("/api/spotify/search", headers=auth, params={"q": "x", "type": "foo"}).status_code == 422

    album = client.get("/api/spotify/album/al", headers=auth).json()
    assert [t["name"] for t in album["tracks"]] == ["Eins", "Zwei"]
    assert album["tracks"][1]["image_url"] == "https://i.scdn.co/c" and album["year"] == "1999"
    r = client.get("/api/spotify/album/weg", headers=auth)
    assert r.status_code == 404 and r.json()["code"] == "NOT_FOUND"
    assert client.get("/api/spotify/album/b%C3%A4d", headers=auth).status_code == 422

    artist = client.get("/api/spotify/artist/a1", headers=auth).json()
    assert artist["albums"][0]["id"] == "al" and [t["id"] for t in artist["tracks"]] == ["t1"]
    assert ("GET", "/v1/search", {"q": 'artist:"Band"', "type": "track", "limit": "10"}) in seen

    mine = client.get("/api/spotify/playlist/mine", headers=auth).json()
    assert mine["readable"] and [t["id"] for t in mine["tracks"]] == ["t1"] and mine["total"] == 2
    other = client.get("/api/spotify/playlist/other", headers=auth).json()
    assert other["readable"] is False and other["tracks"] is None

    liked = client.get("/api/spotify/library/tracks", headers=auth).json()
    assert liked["items"][0]["id"] == "t3" and liked["next_offset"] is None
    artists = client.get("/api/spotify/library/artists", headers=auth).json()
    assert artists["next_after"] == "a1"
    flags = client.get("/api/spotify/library/contains", headers=auth,
                       params={"uris": "spotify:track:t1,spotify:album:al"}).json()
    assert flags == {"spotify:track:t1": True, "spotify:album:al": False}
    assert client.get("/api/spotify/library/contains", headers=auth, params={"uris": "evil"}).status_code == 422
    body = {"uris": ["spotify:track:t1", "spotify:album:al"]}
    assert client.put("/api/spotify/library", headers=auth, json=body).status_code == 204
    assert seen[-1][:3] == ("PUT", "/v1/me/library", {"uris": "spotify:track:t1,spotify:album:al"})
    assert client.request("DELETE", "/api/spotify/library", headers=auth, json=body).status_code == 204
    assert seen[-1][0] == "DELETE"
    assert client.put("/api/spotify/library", headers=auth, json={"uris": ["x"] * 41}).status_code == 422

    assert [t["id"] for t in client.get("/api/spotify/recent", headers=auth).json()["items"]] == ["t1", "t2"]
    r = client.get("/api/spotify/top", headers=auth, params={"type": "artists"})
    assert r.status_code == 409 and r.json()["code"] == "SPOTIFY_RECONNECT_REQUIRED"
    assert client.post("/api/spotify/queue", headers=auth, json={"uri": "spotify:track:t1"}).status_code == 204
    assert seen[-1][1:] == ("/v1/me/player/queue", {"uri": "spotify:track:t1"})
    assert client.post("/api/spotify/queue", headers=auth, json={"uri": "spotify:album:al"}).status_code == 422
