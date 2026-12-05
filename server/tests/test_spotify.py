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
    assert found["tracks"] == [dict(uri="spotify:track:abc", name="Lied", artists=["Band"], album="Platte",
                                    image_url="https://i.scdn.co/x", duration_ms=1000)]
    assert found["albums"][0]["year"] == "2001" and found["playlists"][0]["total"] == 4
    assert client.get("/api/spotify/playlists", headers=auth).json()["items"][0]["total"] == 7
    body = {"device_id": "web", "context_uri": "spotify:playlist:ghi", "offset": 2}
    assert client.post("/api/spotify/play", headers=auth, json=body).status_code == 204
    assert seen["play"] == ({"device_id": "web"}, {"context_uri": "spotify:playlist:ghi", "offset": {"position": 2}})
    for bad in ({"context_uri": "https://evil"}, {"uris": ["spotify:album:x"]}, {"uris": []}):
        assert client.post("/api/spotify/play", headers=auth, json=bad).status_code == 422
