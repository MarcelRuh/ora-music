import hmac
import logging
import os
import re
import threading
from contextlib import asynccontextmanager

from fastapi import APIRouter, Depends, FastAPI, Query, Request, Response
from fastapi.exceptions import RequestValidationError
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse, StreamingResponse
from pydantic import BaseModel, ConfigDict, Field
from starlette.exceptions import HTTPException

from . import spotify
from .core import Problem, Store, digest, missing
from .library import ARTISTS, ORDER, TRACKS, Library
from .player import Player


class Login(BaseModel):
    username: str = Field(max_length=1024)
    password: str = Field(max_length=4096)
    device_name: str | None = None


class Seek(BaseModel):
    position_ms: int = Field(ge=0)


class Play(Seek):
    track_ids: list[str] = Field(min_length=1)
    start_index: int = Field(default=0, ge=0)
    position_ms: int = Field(default=0, ge=0)


class Volume(BaseModel):
    volume: int = Field(ge=0, le=100)


class Settings(BaseModel):
    model_config = ConfigDict(extra="forbid")
    server_volume: int | None = Field(default=None, ge=0, le=100)
    scan_interval: int | None = Field(default=None, ge=0, le=2147483647)


class AudioResponse(StreamingResponse):
    def __init__(self, audio, count, **kwargs):
        self.audio = audio

        def chunks():
            remaining = count
            while remaining:
                chunk = audio.read(min(128 * 1024, remaining))
                if not chunk:
                    break
                remaining -= len(chunk)
                yield chunk

        super().__init__(chunks(), **kwargs)

    async def __call__(self, scope, receive, send):
        try:
            await super().__call__(scope, receive, send)
        finally:
            self.audio.close()


def stream_response(library, tid, request):
    audio, mime = library.open_track(tid)
    try:
        size = os.fstat(audio.fileno()).st_size
        start, end = 0, size - 1
        headers = {"Accept-Ranges": "bytes", "Cache-Control": "private"}
        status = 200
        if (value := request.headers.get("range")) is not None:
            match = re.fullmatch(r"bytes=(\d*)-(\d*)", value.strip(), re.ASCII | re.I)
            error = Problem(416, "INVALID_RANGE", "Der angeforderte Dateibereich ist ungültig.",
                            {"Content-Range": f"bytes */{size}", "Accept-Ranges": "bytes"})
            if not match or not any(match.groups()) or any(len(n) > 20 for n in match.groups()):
                raise error
            left, right = match.groups()
            if left:
                start = int(left)
                end = min(end, int(right)) if right else end
            else:
                start = max(0, size - int(right))
            if start > end:
                raise error
            status = 206
            headers["Content-Range"] = f"bytes {start}-{end}/{size}"
        count = end - start + 1
        headers["Content-Length"] = str(count)
        if request.method == "HEAD":
            audio.close()
            return Response(status_code=status, media_type=mime, headers=headers)
        audio.seek(start)
        return AudioResponse(audio, count, status_code=status, media_type=mime, headers=headers)
    except BaseException:
        audio.close()
        raise


def create_app():
    @asynccontextmanager
    async def lifespan(app):
        store = Store()
        lib = Library(store)
        player = Player(store, lib)
        remote = spotify.Spotify(store)
        state = app.state
        state.store, state.library, state.player, state.spotify = store, lib, player, remote
        wake, done = threading.Event(), threading.Event()
        state.wake = wake

        def scan():
            try:
                lib.scan()
            except Problem as exc:
                logging.getLogger("uvicorn.error").warning("%s", exc.detail)

        def schedule():
            while not done.is_set():
                interval = store.settings()["scan_interval"]
                if not wake.wait(interval or None):
                    scan()
                wake.clear()

        scan()
        worker = threading.Thread(target=schedule, daemon=True)
        worker.start()
        try:
            yield
        finally:
            done.set()
            wake.set()
            worker.join()
            player.close()
            remote.client.close()

    app = FastAPI(title="ora-music", version="1.0.0", lifespan=lifespan,
                  docs_url=None, redoc_url=None, openapi_url=None, redirect_slashes=False)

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

    def auth(request: Request):
        return request.app.state.store.authenticate(request)

    api = APIRouter(prefix="/api", dependencies=[Depends(auth)])
    state = app.state

    @app.get("/", response_class=HTMLResponse)
    def home():
        return ('<!doctype html><html lang="de"><meta charset="utf-8"><title>ora-music</title>'
                '<h1>ora-music</h1><p>Öffne die Android-App und trage diese Serveradresse ein.</p></html>')

    @app.get("/healthz")
    def health():
        return {"status": "ok"}

    @app.get("/api/info")
    def info():
        reason = state.player.reason()
        return dict(name="ora-music", version="1.0.0", server_speaker=dict(available=reason is None, reason=reason),
                    spotify=dict(configured=state.spotify.configured))

    @app.post("/api/auth/login")
    def login(body: Login, request: Request):
        return state.store.login(request.client.host if request.client else "", body.username, body.password)

    @api.get("/auth/me")
    def me(user: str = Depends(auth)):
        return {"username": user}

    @api.post("/auth/logout")
    def logout(request: Request):
        with state.store.db() as db:
            db.execute("DELETE FROM tokens WHERE hash=?", (digest(request.headers["authorization"].split(" ", 1)[1]),))
        return Response(status_code=204)

    @api.get("/albums")
    def albums():
        return {"items": state.library.items("SELECT * FROM albums ORDER BY fold(artist), fold(title), id")}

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

    @api.get("/tracks")
    def tracks(limit: int = Query(500, ge=0), offset: int = Query(0, ge=0)):
        items = state.library.items(TRACKS + ORDER + " LIMIT ? OFFSET ?", (min(limit, 2**63-1), min(offset, 2**63-1)))
        with state.store.db() as db:
            total = db.execute("SELECT COUNT(*) FROM tracks").fetchone()[0]
        return dict(items=items, total=total)

    @api.get("/tracks/{tid}")
    def track(tid: str):
        return state.library.track(tid)

    @api.api_route("/tracks/{tid}/stream", methods=["GET", "HEAD"])
    def stream(tid: str, request: Request):
        return stream_response(state.library, tid, request)

    @app.get("/api/covers/{aid}")
    def cover(aid: str, request: Request, sig: str = ""):
        if not hmac.compare_digest(state.store.sig(aid).encode(), sig.encode()):
            auth(request)
        with state.store.db() as db:
            row = db.execute("SELECT artwork FROM albums WHERE id=?", (aid,)).fetchone()
        if not row or not row[0] or not (path := state.store.covers / row[0]).is_file():
            raise missing()
        return FileResponse(path, headers={"Cache-Control": "private, max-age=86400"})

    @api.get("/search")
    def search(q: str):
        term = (q.casefold(),)
        match = " WHERE instr(fold(t.title),?) OR instr(fold(t.artist),?) OR instr(fold(t.album),?)"
        return dict(tracks=state.library.items(TRACKS + match + ORDER + " LIMIT 100", term*3),
                    albums=state.library.items("SELECT * FROM albums WHERE instr(fold(title),?) OR instr(fold(artist),?) "
                                               "ORDER BY fold(artist), fold(title) LIMIT 50", term*2),
                    artists=state.library.items("SELECT * FROM (" + ARTISTS + ") WHERE instr(fold(name),?) "
                                                "ORDER BY fold(name) LIMIT 50", term))

    @api.post("/library/rescan")
    def rescan():
        return state.library.scan()

    @api.get("/library/status")
    def library_status():
        return state.library.status()

    @api.get("/player")
    def player_state():
        return state.player.action()

    @api.post("/player/play")
    def play(body: Play):
        return state.player.action("play", **body.model_dump())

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

    app.include_router(api)
    app.include_router(spotify.routes(auth))
    return app


app = create_app()
