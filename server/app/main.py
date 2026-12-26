import hmac
import logging
import os
import threading
from contextlib import asynccontextmanager
from pathlib import Path
from typing import Annotated, Literal
from urllib.parse import unquote

from fastapi import APIRouter, Depends, FastAPI, Query, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, JSONResponse, RedirectResponse
from pydantic import BaseModel, ConfigDict, Field
from starlette.concurrency import run_in_threadpool
from starlette.datastructures import MutableHeaders
from starlette.exceptions import HTTPException

from .appupdate import AppRelease
from .artwork import IMAGE_MIME
from .profiles import install_profiles
from .maintenance import install_maintenance, BackupStore
from .core import principal, owner, COOKIE, WEB_SESSION_DAYS, Problem, Store, missing, search_key
from .downloads import Downloads
from .library import ARTISTS, ORDER, TRACKS, TRACK_SORT, Library
from .loudness import Loudness
from .player import Player
from .playlists import TRACK_ID, Playlists
from .streaming import needs_transcode, source_info, stream_response, transcode_response
from .subsonic import install as install_subsonic

VERSION = "2.0.0"
from .watcher import Watcher


class Login(BaseModel):
    username: str = Field(max_length=1024)
    password: str = Field(max_length=4096)
    device_name: str | None = None


class PasswordChange(BaseModel):
    current_password: str = Field(max_length=4096)
    new_password: str = Field(min_length=8, max_length=4096)


WEB = Path(__file__).parent / "web"
WEB_FILES = {"app.js": "text/javascript", "app.css": "text/css", "favicon-32.png": "image/png",
             "apple-touch-icon.png": "image/png", "icon-512.png": "image/png", "logo.png": "image/png",
             "logo-mark.png": "image/png", "logo-word.png": "image/png",
             "AtkinsonHyperlegible-Regular.woff2": "font/woff2", "AtkinsonHyperlegible-Bold.woff2": "font/woff2"}
CSP = ("default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data:; "
       "media-src 'self' blob:; connect-src 'self'; manifest-src 'self'; base-uri 'none'; form-action 'self'; "
       "frame-ancestors 'none'")
DEFAULT_HEADERS = {"Referrer-Policy": "no-referrer", "X-Content-Type-Options": "nosniff"}
SECURITY = {"Content-Security-Policy": CSP, "Permissions-Policy": "camera=(), microphone=(), geolocation=()",
            "X-Frame-Options": "DENY", "Cache-Control": "no-cache"}


LOGIN_BODY_LIMIT = 96 * 1024  # Auch vollständig JSON-maskierte Anmeldedaten zulassen.


class ResponseHeaders:
    """Nur die Header ergänzen, Audio und APK unverändert durchreichen."""

    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http":
            return await self.app(scope, receive, send)

        rejected = False

        async def send_headers(message):
            nonlocal rejected
            if rejected:
                return
            if message["type"] == "http.response.start":
                # Die Größenbegrenzung antwortet vor dem FastAPI-Fehlerhandler mit Klartext.
                if message["status"] == 413:
                    rejected = True
                    response = JSONResponse({"detail": "Die Anfrage ist zu groß.", "code": "REQUEST_TOO_LARGE"},
                                            413, headers={**DEFAULT_HEADERS, "Cache-Control": "no-store"})
                    return await response(scope, receive, send)
                headers = MutableHeaders(scope=message)
                for key, value in DEFAULT_HEADERS.items():
                    headers.setdefault(key, value)
                if scope["path"].startswith(("/api/", "/rest/")):
                    headers.setdefault("Cache-Control", "no-store")
            await send(message)

        await self.app(scope, receive, send_headers)


def host(request):
    return request.client.host if request.client else ""


class Seek(BaseModel):
    position_ms: int = Field(ge=0)


class TrackLookup(BaseModel):
    model_config = ConfigDict(extra="forbid")
    track_ids: list[Annotated[str, Field(pattern=f"^{TRACK_ID.pattern}$")]] = Field(min_length=1, max_length=500)


class Play(Seek):
    track_ids: list[str] = Field(min_length=1)
    start_index: int = Field(default=0, ge=0)
    position_ms: int = Field(default=0, ge=0)
    # true = Liste ist schon in Abspielreihenfolge (z. B. bearbeitete Warteschlange), nicht neu mischen
    keep_order: bool = False
    # Bei einer gespeicherten Liste auch vorübergehend fehlende Titel als Platzhalter behalten.
    allow_missing: bool = False
    start_paused: bool = False
    expected_queue_version: str | None = Field(default=None, min_length=1, max_length=64)


class Volume(BaseModel):
    volume: int = Field(ge=0, le=100)


class PlayerMode(BaseModel):
    model_config = ConfigDict(extra="forbid")
    shuffle: bool | None = None
    repeat: Literal["off", "all", "one"] | None = None


class PlaylistCreate(BaseModel):
    model_config = ConfigDict(extra="forbid")
    name: str = Field(max_length=1000)
    track_ids: list[str] = Field(default_factory=list, max_length=10000)


class PlaylistRename(BaseModel):
    model_config = ConfigDict(extra="forbid")
    name: str = Field(max_length=1000)


class PlaylistAdd(BaseModel):
    model_config = ConfigDict(extra="forbid")
    track_ids: list[str] = Field(min_length=1, max_length=10000)


class PlaylistMove(BaseModel):
    model_config = ConfigDict(extra="forbid")
    from_position: int = Field(ge=0)
    to_position: int = Field(ge=0)


class Settings(BaseModel):
    model_config = ConfigDict(extra="forbid")
    server_volume: int | None = Field(default=None, ge=0, le=100)
    scan_interval: int | None = Field(default=None, ge=0, le=2147483647)
    normalize: bool | None = None


class SubsonicSettings(BaseModel):
    model_config = ConfigDict(extra="forbid")
    enabled: bool


class DownloadRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    url: str = Field(max_length=2048)
    folder: str = Field(default="", max_length=1024)
    format: str = Field(default="original", max_length=8)
    playlist: bool | None = None
    subfolder: bool = True


def create_app():
    @asynccontextmanager
    async def lifespan(app):
        store = Store()
        lib = Library(store)
        player = Player(store, lib)
        state = app.state
        state.store, state.library, state.player = store, lib, player
        state.playlists = Playlists(store, lib)
        state.loudness = loudness = Loudness(store, lib)
        wake, done = threading.Event(), threading.Event()
        state.wake = wake
        state.backups = backups = BackupStore(store)

        def scan():
            try:
                result = lib.scan()
                loudness.wake.set()
                return result
            except Problem as exc:
                logging.getLogger("uvicorn.error").warning("%s", exc.detail)

        def live_scan():
            result = scan()
            if result and (result["added"] or result["updated"] or result["removed"]):
                logging.getLogger("uvicorn.error").info(
                    "Live-Erkennung: %(added)d neu, %(updated)d geändert, %(removed)d entfernt", result)

        # Beim Update aus dem vorhandenen Katalog bedienen, während die Bilder nachgelesen werden.
        background_scan = lib.upgrading_artwork() and bool(store.get("last_scan"))

        def schedule():
            if background_scan:
                scan()
            while not done.is_set():
                interval = store.settings()["scan_interval"]
                if not wake.wait(interval or None):
                    scan()
                wake.clear()

        watcher = None
        if os.getenv("ORA_WATCH", "on").strip().lower() not in ("off", "0", "false", "no", "aus"):
            watcher = Watcher(store.music, live_scan)
            watcher.start()
        lib.watcher = watcher
        state.scan = scan
        if not background_scan:
            scan()
        loudness.start()
        state.downloads = downloads = Downloads(store, scan)
        worker = threading.Thread(target=schedule, daemon=True)
        worker.start()
        backups.start()
        try:
            yield
        finally:
            backups.stop()
            done.set()
            wake.set()
            loudness.close()
            worker.join()
            if watcher:
                watcher.close()
            downloads.close()
            player.close()

    app = FastAPI(title="ora-music", version=VERSION, lifespan=lifespan,
                  docs_url=None, redoc_url=None, openapi_url=None, redirect_slashes=False)

    app.add_middleware(ResponseHeaders)

    @app.exception_handler(Problem)
    async def problem(request, exc):
        return JSONResponse({"detail": exc.detail, "code": exc.code}, exc.status, headers=exc.headers)

    @app.exception_handler(RequestValidationError)
    async def invalid(request, exc):
        return JSONResponse({"detail": "Prüfe die übergebenen Werte.", "code": "INVALID_REQUEST"}, 422)

    @app.exception_handler(HTTPException)
    async def http_error(request, exc):
        return JSONResponse({"detail": "Pfad oder Methode ungültig.", "code": "HTTP_ERROR"},
                            exc.status_code, headers=exc.headers)

    async def auth(request: Request):
        store = request.app.state.store
        name = await run_in_threadpool(store.authenticate, request)
        # Bei einem Kontowechsel in einem anderen Tab kann das Cookie schon gewechselt haben.
        expected = request.headers.get("x-ora-user")
        if expected is not None and unquote(expected) != name:
            raise Problem(401, "ACCOUNT_CHANGED", "Das aktive Konto wurde gewechselt.")
        account = "" if name == store.admin else name
        route = request.scope["route"].path
        if account and (route == "/api/library/rescan" or route.split("/")[2] not in {
                "auth", "tracks", "albums", "artists", "search", "folders", "app", "playlists", "favorites",
                "library", "mix", "mixes", "stats", "handoff", "home", "history"}):
            raise Problem(403, "ADMIN_ONLY", "Diese Funktion ist der Verwaltung vorbehalten.")
        marker = principal.set((name, account))
        try:
            yield
        finally:
            principal.reset(marker)

    api = APIRouter(prefix="/api", dependencies=[Depends(auth)])
    state = app.state
    state.app_release = AppRelease()
    state.subsonic = install_subsonic(app, state, VERSION)

    @app.get("/")
    def home():
        return FileResponse(WEB / "index.html", media_type="text/html", headers=SECURITY)

    @app.get("/admin")
    def admin_page():
        return RedirectResponse("/#/verwaltung", 307)

    @app.get("/web/{name}")
    def web_file(name: str):
        if name not in WEB_FILES:
            raise missing()
        return FileResponse(WEB / name, media_type=WEB_FILES[name], headers=SECURITY)

    @app.get("/healthz")
    def health():
        return {"status": "ok"}

    @app.get("/api/info")
    def info():
        reason = state.player.reason()
        return dict(name="ora-music", version=VERSION, server_speaker=dict(available=reason is None, reason=reason))

    @app.post("/api/auth/login", max_body_size=LOGIN_BODY_LIMIT)
    def login(body: Login, request: Request):
        return state.store.login(host(request), body.username, body.password, body.device_name)

    @app.post("/api/auth/session", max_body_size=LOGIN_BODY_LIMIT)
    def web_login(body: Login, request: Request, response: Response):
        result = state.store.login(host(request), body.username, body.password,
                                   body.device_name or "Browser", kind="web")
        response.set_cookie(COOKIE, result["token"], max_age=WEB_SESSION_DAYS * 86400, path="/", httponly=True,
                            samesite="lax", secure=request.url.scheme == "https")
        return {"username": result["username"]}

    @api.get("/auth/me")
    def me():
        return {"username": state.store.user, "role": "listener" if owner() else "admin"}

    def end_session(request, response):
        if request.state.token_hash and request.cookies.get(COOKIE) and \
                not request.headers.get("authorization", "").lower().startswith("bearer "):
            response.delete_cookie(COOKIE, path="/", httponly=True, samesite="lax",
                                   secure=request.url.scheme == "https")
        return response

    @api.post("/auth/logout")
    def logout(request: Request):
        state.store.revoke_hash(request.state.token_hash)
        return end_session(request, Response(status_code=204))

    @api.post("/auth/password", max_body_size=LOGIN_BODY_LIMIT)
    def change_password(body: PasswordChange, request: Request):
        if body.new_password == "bitte-aendern" or not body.new_password.strip():
            raise Problem(422, "WEAK_PASSWORD", "Wähle ein eigenes Passwort mit mindestens 8 Zeichen.")
        state.store.change_password(host(request), body.current_password, body.new_password,
                                    request.state.token_hash)
        return Response(status_code=204)

    @api.get("/auth/sessions")
    def sessions(request: Request):
        return state.store.sessions(request.state.token_hash)

    @api.delete("/auth/sessions")
    def revoke_others(request: Request):
        state.store.revoke(keep=request.state.token_hash)
        return Response(status_code=204)

    @api.delete("/auth/sessions/{sid}")
    def revoke(sid: str, request: Request):
        current = any(item["current"] and item["id"] == sid
                      for item in state.store.sessions(request.state.token_hash)["items"])
        if not state.store.revoke(sid):
            raise missing()
        response = Response(status_code=204)
        return end_session(request, response) if current else response

    @api.get("/albums")
    def albums(artist: str | None = None):
        where = " WHERE id IN (SELECT album_id FROM tracks WHERE artist=?)" if artist is not None else ""
        args = (artist,) if artist is not None else ()
        return {"items": state.library.items("SELECT * FROM albums" + where + " ORDER BY fold(artist), fold(title), id", args)}

    @api.get("/albums/{aid}")
    def album(aid: str):
        result = state.library.items("SELECT * FROM albums WHERE id=?", (aid,))
        if not result:
            raise missing()
        tracks = state.library.items(TRACKS + " WHERE t.album_id=? ORDER BY t.disc_no, t.track_no, fold(t.title), t.id", (aid,))
        return {"album": result[0], "tracks": tracks}

    @api.get("/artists")
    def artists():
        return {"items": state.library.items(ARTISTS + " ORDER BY fold(artist)")}

    @api.get("/folders")
    def folders(path: str = ""):
        return state.library.folder(path)

    @api.get("/tracks")
    def tracks(limit: int = Query(500, ge=0), offset: int = Query(0, ge=0), artist: str | None = None):
        where, args = (" WHERE t.artist=?", (artist,)) if artist is not None else ("", ())
        items = state.library.items(TRACKS + where + ORDER + " LIMIT ? OFFSET ?",
                                    args + (min(limit, 2**63-1), min(offset, 2**63-1)))
        with state.store.db() as db:
            total = db.execute("SELECT COUNT(*) FROM tracks t" + where, args).fetchone()[0]
        return dict(items=items, total=total)

    @api.get("/tracks/ids")
    def track_ids():
        with state.store.db() as db:
            return {"track_ids": [row[0] for row in db.execute("SELECT t.id FROM tracks t" + ORDER)]}

    @api.post("/tracks/resolve")
    def resolve_tracks(body: TrackLookup):
        return {"items": state.library.resolve(body.track_ids)}

    @api.get("/tracks/{tid}")
    def track(tid: str):
        return state.library.track(tid)

    @api.api_route("/tracks/{tid}/stream", methods=["GET", "HEAD"])
    def stream(tid: str, request: Request, bitrate: int = Query(default=0, ge=0, le=320)):
        # Datensparmodus: ?bitrate=96|128|192 … liefert MP3 mit fester Bitrate (spulbar per Range).
        if bitrate and needs_transcode(source_info(state.library, tid), bitrate):
            return transcode_response(state.library, tid, request, bitrate)
        return stream_response(state.library, tid, request)

    @app.get("/api/covers/{aid}")
    def cover(aid: str, request: Request, sig: str = ""):
        if not hmac.compare_digest(state.store.sig(aid).encode(), sig.encode()):
            state.store.authenticate(request)
        if not (path := state.library.cover_path(aid)):
            raise missing()
        return FileResponse(path, media_type=IMAGE_MIME[path.suffix],
                            headers={"Cache-Control": "private, max-age=86400"})

    @api.get("/search")
    def search(q: str):
        terms = " ".join(q.casefold().split())
        title = search_key(terms)
        rank = " ORDER BY (search_key(t.title)=?) DESC, (instr(search_key(t.title),?)=1) DESC, "
        return dict(
            tracks=state.library.items(
                TRACKS + " WHERE contains_words(t.title || ' ' || t.artist || ' ' || t.album, ?)"
                + rank + TRACK_SORT + " LIMIT 100", (terms, title, title)),
            albums=state.library.items(
                "SELECT * FROM albums WHERE contains_words(title || ' ' || artist, ?) "
                "ORDER BY fold(artist), fold(title) LIMIT 50", (terms,)),
            artists=state.library.items(
                "SELECT * FROM (" + ARTISTS + ") WHERE contains_words(name, ?) ORDER BY fold(name) LIMIT 50", (terms,)))

    @api.post("/library/rescan")
    def rescan():
        result = state.library.scan()
        state.loudness.wake.set()
        return result

    @api.get("/library/status")
    def library_status():
        return {**state.library.status(), "loudness": state.loudness.status()}

    @api.get("/player")
    def player_state(known_queue: str | None = Query(None, max_length=64)):
        return state.player.action(known_queue=known_queue)

    @api.post("/player/play")
    def play(body: Play):
        if body.allow_missing and any(not TRACK_ID.fullmatch(tid) for tid in body.track_ids):
            raise Problem(422, "INVALID_QUEUE", "Die Liste enthält ungültige Titel-IDs.")
        return state.player.action("play", **body.model_dump())

    @api.post("/player/clear")
    def clear_queue(expected_queue_version: Annotated[str, Query(min_length=1, max_length=64)]):
        return state.player.action("clear", expected_queue_version=expected_queue_version)

    @api.post("/player/seek")
    def seek(body: Seek):
        return state.player.action("seek", **body.model_dump())

    @api.post("/player/volume")
    def volume(body: Volume):
        return state.player.action("volume", **body.model_dump())

    def control(request: Request):
        return state.player.action(request.url.path.rsplit("/", 1)[1])

    for action in ("pause", "resume", "toggle", "next", "previous", "stop"):
        api.add_api_route("/player/" + action, control, methods=["POST"])

    @api.post("/player/mode")
    def player_mode(body: PlayerMode):
        return state.player.action("mode", **body.model_dump())

    @api.get("/favorites")
    def favorites():
        return state.playlists.favorites()

    @api.put("/favorites/{tid}")
    def favorite_add(tid: str):
        return state.playlists.set_favorite(tid, True)

    @api.delete("/favorites/{tid}")
    def favorite_remove(tid: str):
        return state.playlists.set_favorite(tid, False)

    @api.get("/playlists")
    def playlists():
        return state.playlists.list()

    @api.post("/playlists", status_code=201)
    def playlist_create(body: PlaylistCreate):
        return state.playlists.create(body.name, body.track_ids)

    @api.get("/playlists/{pid}")
    def playlist(pid: str):
        return state.playlists.get(pid)

    @api.patch("/playlists/{pid}")
    def playlist_rename(pid: str, body: PlaylistRename, expected_updated_at: str | None = Query(None, max_length=64)):
        return state.playlists.rename(pid, body.name, expected_updated_at=expected_updated_at)

    @api.delete("/playlists/{pid}")
    def playlist_delete(pid: str):
        state.playlists.delete(pid)
        return Response(status_code=204)

    @api.post("/playlists/{pid}/tracks")
    def playlist_add(pid: str, body: PlaylistAdd, expected_updated_at: str | None = Query(None, max_length=64)):
        return state.playlists.add(pid, body.track_ids, expected_updated_at=expected_updated_at)

    @api.delete("/playlists/{pid}/tracks/{position}")
    def playlist_remove(pid: str, position: int, expected_updated_at: str | None = Query(None, max_length=64)):
        return state.playlists.remove(pid, position, expected_updated_at=expected_updated_at)

    @api.post("/playlists/{pid}/move")
    def playlist_move(pid: str, body: PlaylistMove, expected_updated_at: str | None = Query(None, max_length=64)):
        return state.playlists.move(pid, body.from_position, body.to_position, expected_updated_at=expected_updated_at)

    @api.get("/settings")
    def settings():
        return state.store.settings()

    @api.put("/settings")
    def set_settings(body: Settings):
        changes = body.model_dump(exclude_none=True)
        with state.player.lock:
            if "server_volume" in changes:
                state.player.change_volume(changes.pop("server_volume"))
            values = state.store.settings(changes)
            state.wake.set()
            return values

    @api.get("/subsonic")
    def subsonic_status():
        return state.subsonic.describe()

    @api.put("/subsonic")
    def subsonic_update(body: SubsonicSettings):
        return state.subsonic.update(enabled=body.enabled)

    @api.post("/subsonic/password")
    def subsonic_password():
        return state.subsonic.update(new_password=True)

    @api.get("/downloads")
    def downloads_status():
        return state.downloads.status()

    @api.post("/downloads", status_code=201)
    def download_add(body: DownloadRequest):
        return state.downloads.add(body.url, body.folder, body.format, body.playlist, body.subfolder)

    @api.delete("/downloads")
    def downloads_clear():
        state.downloads.clear()
        return Response(status_code=204)

    @api.delete("/downloads/{jid}")
    def download_cancel(jid: str):
        job = state.downloads.cancel(jid)
        return job if job else Response(status_code=204)

    @api.get("/app/latest")
    def app_latest():
        release = state.app_release.latest()
        if not release:
            raise Problem(404, "NO_APP_RELEASE", "Auf dem Server liegt keine App-Version zum Herunterladen.")
        return release

    @api.get("/app/apk")
    def app_apk():
        release = state.app_release.latest()
        if not release:
            raise Problem(404, "NO_APP_RELEASE", "Auf dem Server liegt keine App-Version zum Herunterladen.")
        return FileResponse(state.app_release.apk, media_type="application/vnd.android.package-archive",
                            filename=f"ORA-Music-{release['version_name']}.apk",
                            headers={"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff"})

    install_profiles(api, state)
    install_maintenance(api, state)
    app.include_router(api)
    return app


app = create_app()
