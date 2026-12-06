import base64
import hashlib
import ipaddress
import os
import re
import secrets
import threading
import time
from urllib.parse import urlencode, urlsplit

import httpx
from fastapi import APIRouter, Depends, Query, Request, Response
from fastapi.responses import HTMLResponse, JSONResponse
from pydantic import BaseModel, Field, field_validator

from .core import Problem

DEVICE_HINT = ("Öffne Spotify auf dem gewünschten Gerät (Lautsprecher/PC/Handy), "
               "damit es als Connect-Gerät erscheint, und wähle es hier aus.")
CONFIG_HINT = ("Setze ORA_SPOTIFY_CLIENT_ID und ORA_PUBLIC_URL. Trage die genaue "
               "Callback-URL im Spotify Developer Dashboard ein.")
CONNECT_HINT = "Verbinde dein Spotify-Konto erneut über die App oder die Weboberfläche."
TOKEN_URL = "https://accounts.spotify.com/api/token"
API = "https://api.spotify.com/v1"
SCOPES = ("user-read-playback-state user-modify-playback-state user-read-currently-playing "
          "streaming user-read-email user-read-private playlist-read-private playlist-read-collaborative "
          "user-library-read user-library-modify user-follow-read user-follow-modify "
          "user-read-recently-played user-top-read")
REQUIRED = frozenset(SCOPES.split())
RECONNECT_HINT = ("Verbinde Spotify einmal neu, damit ora-music im Browser abspielen und deine Bibliothek, "
                  "Lieblingssongs und zuletzt gehörten Titel lesen darf (neue Berechtigungen).")
URI = re.compile(r"^spotify:(track|album|playlist|artist|episode|show):[A-Za-z0-9]{1,64}$")
ID = re.compile(r"^[A-Za-z0-9]{1,64}$")
PAGE = 10        # Development Mode: Suche und Künstler-Alben liefern höchstens 10 Einträge
MAX_OFFSET = 1000


def redirect_uri(base):
    try:
        parts = urlsplit(base)
        if not parts.hostname or parts.query or parts.fragment or parts.username or parts.password:
            return None
        if parts.scheme != "https":
            if parts.scheme != "http" or not ipaddress.ip_address(parts.hostname).is_loopback:
                return None
        return base.rstrip("/") + "/api/spotify/callback"
    except ValueError:
        return None


def mapped(response, not_found=None):
    status = response.status_code
    error = response.text.casefold()
    if status in (401, 403) and "scope" in error:
        return Problem(409, "SPOTIFY_RECONNECT_REQUIRED", RECONNECT_HINT)
    if status == 404 and not_found:
        return Problem(404, "NOT_FOUND", not_found)
    if status == 403:
        if "premium" in error:
            return Problem(403, "PREMIUM_REQUIRED", "Verwende ein Spotify-Premiumkonto für die Wiedergabesteuerung.")
        if any(s in error for s in ("allowlist", "not registered", "not be registered", "not approved", "whitelist")):
            return Problem(403, "USER_NOT_ALLOWLISTED", "Füge das Konto im Spotify-Dashboard unter Users Management hinzu.")
        return Problem(403, "SPOTIFY_FORBIDDEN", "Prüfe die Spotify-Kontofreigabe und wähle ein steuerbares Gerät.")
    if status == 404:
        return Problem(404, "NO_ACTIVE_DEVICE", DEVICE_HINT)
    if status == 429:
        retry = response.headers.get("Retry-After", "")
        return Problem(429, "SPOTIFY_RATE_LIMITED", "Warte vor dem nächsten Spotify-Aufruf.",
                       {"Retry-After": retry} if retry.isdecimal() else {})
    if status == 401 or "invalid_grant" in error:
        return Problem(409, "SPOTIFY_NOT_CONNECTED", CONNECT_HINT)
    return Problem(502, "SPOTIFY_ERROR", "Prüfe die Spotify-Verbindung und versuche es erneut.")


class Spotify:
    def __init__(self, store, client=None):
        self.store = store
        self.client = client or httpx.Client(timeout=8)
        self.client_id = os.getenv("ORA_SPOTIFY_CLIENT_ID", "").strip()
        self.redirect = redirect_uri(os.getenv("ORA_PUBLIC_URL", ""))
        self.configured = bool(self.client_id and self.redirect)
        self.lock = threading.RLock()
        self.pending = {}

    def check(self):
        if not self.configured:
            raise Problem(409, "SPOTIFY_NOT_CONFIGURED", CONFIG_HINT)

    def login(self):
        self.check()
        state, verifier = secrets.token_urlsafe(32), secrets.token_urlsafe(64)
        with self.lock:
            self.pending = {s: pair for s, pair in self.pending.items() if pair[0] > time.monotonic()}
            self.pending[state] = (time.monotonic() + 600, verifier)
        challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip("=")
        query = urlencode(dict(client_id=self.client_id, response_type="code", redirect_uri=self.redirect,
                               scope=SCOPES, state=state, code_challenge_method="S256", code_challenge=challenge))
        return {"authorize_url": "https://accounts.spotify.com/authorize?" + query}

    def send(self, method, url, **kwargs):
        try:
            return self.client.request(method, url, **kwargs)
        except httpx.RequestError:
            raise Problem(502, "SPOTIFY_UNREACHABLE", "Prüfe die Internetverbindung zum Spotify-Dienst.") from None

    def exchange(self, fields, old=None):
        old = old or {}
        reply = self.send("POST", TOKEN_URL, data=dict(client_id=self.client_id, **fields))
        if not reply.is_success:
            error = mapped(reply)
            if error.code == "SPOTIFY_NOT_CONNECTED" and old:
                self.store.put("spotify", None)
            raise error
        data = reply.json()
        token = dict(access=data["access_token"], refresh=data.get("refresh_token") or old.get("refresh"),
                     expires=time.time() + data["expires_in"], scope=data.get("scope") or old.get("scope", ""))
        self.store.put("spotify", token)
        return token

    def callback(self, state, code):
        self.check()
        with self.lock:
            pending = self.pending.pop(state, None)
            if not pending or pending[0] <= time.monotonic() or not code:
                raise Problem(400, "INVALID_SPOTIFY_STATE", "Starte die Spotify-Anmeldung erneut in der App oder der Weboberfläche.")
            self.exchange(dict(grant_type="authorization_code", code=code, code_verifier=pending[1],
                               redirect_uri=self.redirect))

    def logout(self):
        with self.lock:
            self.pending.clear()
            self.store.put("spotify", None)

    def call(self, method, path, not_found=None, **kwargs):
        self.check()
        with self.lock:
            token = self.store.get("spotify")
            if not token:
                raise Problem(409, "SPOTIFY_NOT_CONNECTED", CONNECT_HINT)
            for attempt in range(2):
                if attempt or token["expires"] < time.time() + 30:
                    token = self.refresh(token)
                response = self.send(method, API + path, headers={"Authorization": "Bearer " + token["access"]},
                                     **kwargs)
                if response.status_code != 401 or attempt:
                    break
            if not response.is_success:
                raise mapped(response, not_found)
            return response.json() if response.content else {}

    def refresh(self, token):
        return self.exchange(dict(grant_type="refresh_token", refresh_token=token["refresh"]), token)

    def token(self):
        """Gültiges Zugriffstoken für das Web Playback SDK im Browser."""
        self.check()
        with self.lock:
            token = self.store.get("spotify")
            if not token:
                raise Problem(409, "SPOTIFY_NOT_CONNECTED", CONNECT_HINT)
            if not self.streaming(token):
                raise Problem(409, "SPOTIFY_RECONNECT_REQUIRED", RECONNECT_HINT)
            if token["expires"] < time.time() + 60:
                token = self.refresh(token)
            return dict(access_token=token["access"], expires_in=max(0, int(token["expires"] - time.time())))

    @staticmethod
    def streaming(token):
        return "streaming" in (token or {}).get("scope", "").split()

    @staticmethod
    def complete(token):
        return REQUIRED <= set((token or {}).get("scope", "").split())

    def status(self):
        account = None
        token = self.store.get("spotify") if self.configured else None
        connected = bool(token)
        if connected:
            profile = self.call("GET", "/me")
            account = {k: profile.get(k) for k in ("display_name", "product")}
        streaming = connected and self.streaming(token)
        reconnect = connected and not self.complete(token)
        step = (CONFIG_HINT if not self.configured else CONNECT_HINT if not connected
                else RECONNECT_HINT if reconnect else None)
        return dict(configured=self.configured, connected=connected, redirect_uri=self.redirect, account=account,
                    streaming=streaming, needs_reconnect=reconnect, next_step=step)

    def playback(self):
        data = self.call("GET", "/me/player")
        device, item = data.get("device"), data.get("item") or {}
        album = item.get("album") or {}
        images = album.get("images") or item.get("images") or []
        track = None
        if item:
            track = dict(name=item.get("name"), artists=[a["name"] for a in item.get("artists", [])],
                         album=album.get("name"), image_url=images[0]["url"] if images else None)
        return dict(active=bool(device), device={k: device.get(k) for k in ("id", "name", "type")} if device else None,
                    is_playing=bool(data.get("is_playing")), track=track, progress_ms=data.get("progress_ms") or 0,
                    duration_ms=item.get("duration_ms") or 0, next_step=None if device else DEVICE_HINT)


class Transfer(BaseModel):
    device_id: str = Field(min_length=1, max_length=128)
    play: bool = True


class Play(BaseModel):
    device_id: str | None = Field(default=None, min_length=1, max_length=128)
    context_uri: str | None = None
    uris: list[str] | None = Field(default=None, min_length=1, max_length=100)
    offset: int | None = Field(default=None, ge=0, le=10000)
    offset_uri: str | None = None

    @field_validator("context_uri")
    @classmethod
    def context(cls, value):
        if value is not None and not URI.match(value):
            raise ValueError("ungültige Spotify-URI")
        return value

    @field_validator("uris")
    @classmethod
    def tracks(cls, value):
        if value is not None and not all(URI.match(u) and u.split(":")[1] in ("track", "episode") for u in value):
            raise ValueError("ungültige Titel-URI")
        return value

    @field_validator("offset_uri")
    @classmethod
    def start(cls, value):
        if value is not None and not (URI.match(value) and value.split(":")[1] in ("track", "episode")):
            raise ValueError("ungültige Titel-URI")
        return value


def image(images):
    images = [i for i in images or [] if i and i.get("url")]
    if not images:
        return None
    return min(images, key=lambda i: abs((i.get("width") or 300) - 300))["url"]


def ident(uri):
    return (uri or "").rsplit(":", 1)[-1] or None


def refs(people):
    return [dict(id=a.get("id") or ident(a.get("uri")), name=a.get("name")) for a in people or [] if a]


def valid(entry):
    return bool(entry) and bool(URI.match(entry.get("uri") or ""))


def track_item(t, album=None):
    album = t.get("album") or album or {}
    return dict(uri=t.get("uri"), id=ident(t.get("uri")), name=t.get("name"),
                artists=[a.get("name") for a in t.get("artists") or []], artist_refs=refs(t.get("artists")),
                album=album.get("name"), album_id=ident(album.get("uri")) if album.get("uri") else album.get("id"),
                image_url=image(album.get("images") or t.get("images")), duration_ms=t.get("duration_ms") or 0,
                explicit=bool(t.get("explicit")))


def album_item(a):
    return dict(uri=a.get("uri"), id=ident(a.get("uri")), name=a.get("name"),
                artists=[x.get("name") for x in a.get("artists") or []], artist_refs=refs(a.get("artists")),
                image_url=image(a.get("images")), year=(a.get("release_date") or "")[:4] or None,
                total=a.get("total_tracks"), album_type=a.get("album_type"))


def artist_item(a):
    return dict(uri=a.get("uri"), id=ident(a.get("uri")), name=a.get("name"), image_url=image(a.get("images")),
                genres=list(a.get("genres") or [])[:3])


def playlist_item(p):
    count = p.get("items") or p.get("tracks") or {}
    return dict(uri=p.get("uri"), id=ident(p.get("uri")), name=p.get("name"),
                owner=(p.get("owner") or {}).get("display_name"), image_url=image(p.get("images")),
                total=count.get("total") if isinstance(count, dict) else None,
                description=p.get("description") or None)


def tracks(entries, key="track", album=None):
    """Titel aus Spotify-Listen; lokale Dateien und leere Einträge fallen heraus."""
    found = []
    for entry in entries or []:
        track = entry if key is None else (entry or {}).get("item") or (entry or {}).get(key)
        if valid(track) and track.get("type", "track") in ("track", "episode"):
            found.append(track_item(track, album))
    return found


def following(page, offset, size, cap=None):
    """Offset der nächsten Seite oder None, wenn Spotify keine weitere liefert."""
    if not page.get("next"):
        return None
    after = offset + size
    return after if cap is None or after <= cap else None


def check_id(value):
    if not ID.match(value):
        raise Problem(422, "INVALID_ID", "Verwende eine gültige Spotify-ID.")
    return value


class Library(BaseModel):
    uris: list[str] = Field(min_length=1, max_length=40)

    @field_validator("uris")
    @classmethod
    def known(cls, value):
        if not all(URI.match(u) for u in value):
            raise ValueError("ungültige Spotify-URI")
        return value


class Queue(BaseModel):
    uri: str
    device_id: str | None = Field(default=None, min_length=1, max_length=128)

    @field_validator("uri")
    @classmethod
    def playable(cls, value):
        if not URI.match(value) or value.split(":")[1] not in ("track", "episode"):
            raise ValueError("ungültige Titel-URI")
        return value


def routes(auth):
    private = APIRouter(prefix="/api/spotify", dependencies=[Depends(auth)])
    public = APIRouter()

    @private.get("/status")
    def status(request: Request):
        return request.app.state.spotify.status()

    @private.post("/login")
    def login(request: Request):
        return request.app.state.spotify.login()

    @public.get("/api/spotify/callback", response_class=HTMLResponse)
    def callback(request: Request, state: str = "", code: str = ""):
        request.app.state.spotify.callback(state, code)
        return HTMLResponse('<!doctype html><html lang="de"><meta charset="utf-8">'
                            '<meta name="viewport" content="width=device-width,initial-scale=1">'
                            '<title>ora-music</title><link rel="stylesheet" href="/web/app.css">'
                            '<main class="callback"><h1>Spotify ist verbunden.</h1>'
                            '<p><a href="ora-music://spotify">In der App öffnen</a></p>'
                            '<p><a href="/#/spotify">Zurück zur Weboberfläche</a></p></main></html>',
                            headers={"Cache-Control": "no-store", "Referrer-Policy": "no-referrer",
                                     "Content-Security-Policy": "default-src 'none'; style-src 'self'; font-src 'self'; "
                                                                "base-uri 'none'; frame-ancestors 'none'"})

    @private.post("/logout")
    def logout(request: Request):
        request.app.state.spotify.logout()
        return Response(status_code=204)

    @private.get("/devices")
    def devices(request: Request):
        raw = request.app.state.spotify.call("GET", "/me/player/devices").get("devices", [])
        keys = ("id", "name", "type", "is_active", "volume_percent", "is_restricted")
        return {"items": [{k: d.get(k) for k in keys} for d in raw],
                "next_step": None if any(d.get("id") and not d.get("is_restricted") for d in raw) else DEVICE_HINT}

    @private.get("/playback")
    def playback(request: Request):
        return request.app.state.spotify.playback()

    @private.get("/token")
    def token(request: Request):
        return JSONResponse(request.app.state.spotify.token(), headers={"Cache-Control": "no-store"})

    kinds = {"track": "tracks", "album": "albums", "artist": "artists", "playlist": "playlists"}
    mappers = {"tracks": track_item, "albums": album_item, "artists": artist_item, "playlists": playlist_item}

    @private.get("/search")
    def search(request: Request, q: str = Query(min_length=1, max_length=200),
               type: str = Query(default="all", pattern="^(all|track|album|artist|playlist)$"),
               offset: int = Query(default=0, ge=0, le=MAX_OFFSET)):
        wanted = list(kinds) if type == "all" else [type]
        data = request.app.state.spotify.call("GET", "/search", params=dict(q=q, type=",".join(wanted), limit=PAGE,
                                                                            offset=offset))
        result, more = {}, {}
        for kind, key in kinds.items():
            page = data.get(key) or {}
            result[key] = [mappers[key](i) for i in page.get("items") or [] if valid(i)]
            more[key] = following(page, offset, PAGE, MAX_OFFSET) if kind in wanted else None
        result["next_offset"] = more
        return result

    @private.get("/new")
    def releases(request: Request, offset: int = Query(default=0, ge=0, le=MAX_OFFSET)):
        """Neuerscheinungen: Der Browse-Endpunkt fehlt im Development Mode, daher die Suche mit tag:new."""
        page = request.app.state.spotify.call("GET", "/search", params=dict(q="tag:new", type="album", limit=PAGE,
                                                                            offset=offset)).get("albums") or {}
        return dict(items=[album_item(a) for a in page.get("items") or [] if valid(a)],
                    next_offset=following(page, offset, PAGE, MAX_OFFSET))

    @private.get("/album/{album_id}")
    def album(album_id: str, request: Request):
        spotify = request.app.state.spotify
        data = spotify.call("GET", "/albums/" + check_id(album_id), not_found="Dieses Album gibt es bei Spotify nicht.")
        page = data.get("tracks") or {}
        entries = list(page.get("items") or [])
        offset = len(entries)
        while page.get("next") and offset < 500:
            page = spotify.call("GET", f"/albums/{album_id}/tracks", params=dict(limit=50, offset=offset))
            batch = page.get("items") or []
            if not batch:
                break
            entries += batch
            offset += len(batch)
        info = album_item(data)
        info.update(release_date=data.get("release_date"), tracks=tracks(entries, key=None, album=data))
        return info

    @private.get("/artist/{artist_id}")
    def artist(artist_id: str, request: Request):
        spotify = request.app.state.spotify
        data = spotify.call("GET", "/artists/" + check_id(artist_id),
                            not_found="Diesen Künstler gibt es bei Spotify nicht.")
        info = artist_item(data)
        albums = spotify.call("GET", f"/artists/{artist_id}/albums",
                              params=dict(include_groups="album,single", limit=PAGE))
        info["albums"] = [album_item(a) for a in albums.get("items") or [] if valid(a)]
        info["albums_next_offset"] = following(albums, 0, PAGE)
        # Die Top-Titel-Schnittstelle fehlt im Development Mode: beliebte Titel über die Suche.
        name = (data.get("name") or "").replace('"', "")
        found = spotify.call("GET", "/search", params=dict(q=f'artist:"{name}"', type="track", limit=PAGE))
        songs = [t for t in (found.get("tracks") or {}).get("items") or []
                 if valid(t) and any(a.get("id") == artist_id for a in t.get("artists") or [])]
        info["tracks"] = [track_item(t) for t in songs]
        return info

    @private.get("/artist/{artist_id}/albums")
    def artist_albums(artist_id: str, request: Request, offset: int = Query(default=0, ge=0, le=MAX_OFFSET)):
        page = request.app.state.spotify.call("GET", f"/artists/{check_id(artist_id)}/albums",
                                              params=dict(include_groups="album,single", limit=PAGE, offset=offset),
                                              not_found="Diesen Künstler gibt es bei Spotify nicht.")
        return dict(items=[album_item(a) for a in page.get("items") or [] if valid(a)],
                    next_offset=following(page, offset, PAGE))

    @private.get("/playlist/{playlist_id}")
    def playlist(playlist_id: str, request: Request):
        data = request.app.state.spotify.call("GET", "/playlists/" + check_id(playlist_id),
                                              not_found="Diese Playlist gibt es nicht oder sie ist privat.")
        info = playlist_item(data)
        page = next((data[k] for k in ("items", "tracks") if isinstance(data.get(k), dict)), None)
        if page is None or "items" not in page:
            # Fremde Playlists: Spotify liefert im Development Mode nur die Eckdaten.
            info.update(tracks=None, readable=False, next_offset=None)
        else:
            entries = page.get("items") or []
            info.update(tracks=tracks(entries), readable=True,
                        next_offset=following(page, 0, len(entries)) if entries else None)
        return info

    @private.get("/playlist/{playlist_id}/items")
    def playlist_items(playlist_id: str, request: Request, offset: int = Query(default=0, ge=0, le=100000)):
        page = request.app.state.spotify.call("GET", f"/playlists/{check_id(playlist_id)}/items",
                                              params=dict(limit=50, offset=offset),
                                              not_found="Diese Playlist gibt es nicht oder sie ist privat.")
        return dict(items=tracks(page.get("items")), next_offset=following(page, offset, 50))

    @private.get("/library/tracks")
    def liked(request: Request, offset: int = Query(default=0, ge=0, le=100000)):
        page = request.app.state.spotify.call("GET", "/me/tracks", params=dict(limit=50, offset=offset))
        return dict(items=tracks(page.get("items")), total=page.get("total"), next_offset=following(page, offset, 50))

    @private.get("/library/albums")
    def saved_albums(request: Request, offset: int = Query(default=0, ge=0, le=100000)):
        page = request.app.state.spotify.call("GET", "/me/albums", params=dict(limit=50, offset=offset))
        found = [e.get("album") for e in page.get("items") or [] if e]
        return dict(items=[album_item(a) for a in found if valid(a)], total=page.get("total"),
                    next_offset=following(page, offset, 50))

    @private.get("/library/artists")
    def followed(request: Request, after: str | None = Query(default=None, pattern="^[A-Za-z0-9]{1,64}$")):
        params = dict(type="artist", limit=50)
        if after:
            params["after"] = after
        page = request.app.state.spotify.call("GET", "/me/following", params=params).get("artists") or {}
        return dict(items=[artist_item(a) for a in page.get("items") or [] if valid(a)], total=page.get("total"),
                    next_after=(page.get("cursors") or {}).get("after") if page.get("next") else None)

    @private.get("/library/contains")
    def contains(request: Request, uris: str = Query(min_length=1, max_length=4000)):
        wanted = uris.split(",")
        if len(wanted) > 40 or not all(URI.match(u) for u in wanted):
            raise Problem(422, "INVALID_URI", "Übergib höchstens 40 gültige Spotify-URIs.")
        flags = request.app.state.spotify.call("GET", "/me/library/contains", params=dict(uris=",".join(wanted)))
        flags = flags if isinstance(flags, list) else []
        return {uri: bool(flag) for uri, flag in zip(wanted, flags)}

    @private.put("/library")
    @private.delete("/library")
    def library(body: Library, request: Request):
        request.app.state.spotify.call(request.method, "/me/library", params=dict(uris=",".join(body.uris)))
        return Response(status_code=204)

    @private.get("/recent")
    def recent(request: Request):
        page = request.app.state.spotify.call("GET", "/me/player/recently-played", params=dict(limit=50))
        seen, items = set(), []
        for track in tracks(page.get("items")):
            if track["uri"] not in seen:
                seen.add(track["uri"])
                items.append(track)
        return {"items": items}

    @private.get("/top")
    def top(request: Request, type: str = Query(default="tracks", pattern="^(tracks|artists)$"),
            range: str = Query(default="short_term", pattern="^(short_term|medium_term|long_term)$")):
        page = request.app.state.spotify.call("GET", "/me/top/" + type, params=dict(limit=20, time_range=range))
        entries = [e for e in page.get("items") or [] if valid(e)]
        return {"items": [track_item(e) for e in entries] if type == "tracks" else [artist_item(e) for e in entries]}

    @private.post("/queue")
    def queue(body: Queue, request: Request):
        params = dict(uri=body.uri)
        if body.device_id:
            params["device_id"] = body.device_id
        request.app.state.spotify.call("POST", "/me/player/queue", params=params)
        return Response(status_code=204)

    @private.get("/playlists")
    def playlists(request: Request, offset: int = Query(default=0, ge=0, le=100000)):
        page = request.app.state.spotify.call("GET", "/me/playlists", params=dict(limit=50, offset=offset))
        return {"items": [playlist_item(p) for p in page.get("items") or [] if valid(p)],
                "next_offset": following(page, offset, 50)}

    @private.post("/play")
    def play(body: Play, request: Request):
        payload = {}
        if body.context_uri:
            payload["context_uri"] = body.context_uri
            if body.offset_uri:
                payload["offset"] = {"uri": body.offset_uri}
            elif body.offset is not None:
                payload["offset"] = {"position": body.offset}
        elif body.uris:
            payload["uris"] = body.uris
            if body.offset is not None and body.offset < len(body.uris):
                payload["offset"] = {"position": body.offset}
        params = {"device_id": body.device_id} if body.device_id else None
        request.app.state.spotify.call("PUT", "/me/player/play", params=params, json=payload or None)
        return Response(status_code=204)

    @private.post("/transfer")
    def transfer(body: Transfer, request: Request):
        request.app.state.spotify.call("PUT", "/me/player", json=dict(device_ids=[body.device_id], play=body.play))
        return Response(status_code=204)

    @private.post("/toggle")
    def toggle(request: Request):
        spotify = request.app.state.spotify
        with spotify.lock:
            state = spotify.playback()
            command = "pause" if state["is_playing"] else "play"
            spotify.call("PUT", "/me/player/" + command)
        return Response(status_code=204)

    @private.post("/next")
    @private.post("/previous")
    def skip(request: Request):
        request.app.state.spotify.call("POST", "/me/player/" + request.url.path.rsplit("/", 1)[1])
        return Response(status_code=204)

    public.include_router(private)
    return public
