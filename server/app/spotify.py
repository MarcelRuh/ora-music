import base64
import hashlib
import ipaddress
import os
import secrets
import threading
import time
from urllib.parse import urlencode, urlsplit

import httpx
from fastapi import APIRouter, Depends, Request, Response
from fastapi.responses import HTMLResponse
from pydantic import BaseModel, Field

from .core import Problem

DEVICE_HINT = ("Öffne Spotify auf dem gewünschten Gerät (Lautsprecher/PC/Handy), "
               "damit es als Connect-Gerät erscheint, und wähle es hier aus.")
CONFIG_HINT = ("Setze ORA_SPOTIFY_CLIENT_ID und ORA_PUBLIC_URL. Trage die genaue "
               "Callback-URL im Spotify Developer Dashboard ein.")
CONNECT_HINT = "Verbinde dein Spotify-Konto erneut über die App oder die Weboberfläche."
TOKEN_URL = "https://accounts.spotify.com/api/token"
API = "https://api.spotify.com/v1"
SCOPES = "user-read-playback-state user-modify-playback-state user-read-currently-playing"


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


def mapped(response):
    status = response.status_code
    error = response.text.casefold()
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

    def exchange(self, fields, old_refresh=None):
        reply = self.send("POST", TOKEN_URL, data=dict(client_id=self.client_id, **fields))
        if not reply.is_success:
            error = mapped(reply)
            if error.code == "SPOTIFY_NOT_CONNECTED" and old_refresh:
                self.store.put("spotify", None)
            raise error
        data = reply.json()
        token = dict(access=data["access_token"], refresh=data.get("refresh_token") or old_refresh,
                     expires=time.time() + data["expires_in"])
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

    def call(self, method, path, **kwargs):
        self.check()
        with self.lock:
            token = self.store.get("spotify")
            if not token:
                raise Problem(409, "SPOTIFY_NOT_CONNECTED", CONNECT_HINT)
            for attempt in range(2):
                if attempt or token["expires"] < time.time() + 30:
                    token = self.exchange(dict(grant_type="refresh_token", refresh_token=token["refresh"]),
                                          token["refresh"])
                response = self.send(method, API + path, headers={"Authorization": "Bearer " + token["access"]},
                                     **kwargs)
                if response.status_code != 401 or attempt:
                    break
            if not response.is_success:
                raise mapped(response)
            return response.json() if response.content else {}

    def status(self):
        account = None
        connected = bool(self.configured and self.store.get("spotify"))
        if connected:
            profile = self.call("GET", "/me")
            account = {k: profile.get(k) for k in ("display_name", "product")}
        return dict(configured=self.configured, connected=connected, redirect_uri=self.redirect,
                    account=account, next_step=None if connected else CONNECT_HINT if self.configured else CONFIG_HINT)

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
    device_id: str = Field(min_length=1)
    play: bool = True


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
                                     "Content-Security-Policy": "default-src 'none'; style-src 'self'; "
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
