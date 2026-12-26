"""Private Hörprofile auf einer gemeinsamen Musikbibliothek."""

import json
import secrets
from typing import Literal

from fastapi import Query
from pydantic import BaseModel, Field

from .core import Problem, missing, now, password_hash
from .library import TRACKS
from .playlists import MAX_ENTRIES, clean_name


class Listener(BaseModel):
    username: str = Field(pattern=r"^[a-zA-Z0-9][a-zA-Z0-9_.-]{0,47}$")
    password: str = Field(min_length=8, max_length=4096)


class Access(BaseModel):
    enabled: bool | None = None
    password: str | None = Field(default=None, min_length=8, max_length=4096)


class Handoff(BaseModel):
    track_ids: list[str] = Field(min_length=1, max_length=MAX_ENTRIES)
    index: int = Field(ge=0)
    position_ms: int = Field(ge=0, le=2**53 - 1)
    device: str = Field(min_length=1, max_length=100)


class PlayEvent(BaseModel):
    track_id: str


Mode = Literal["frequent", "recent", "unplayed", "random"]


class Mix(BaseModel):
    name: str
    mode: Mode
    year: int | None = Field(default=None, ge=1, le=9999)
    genre: str | None = Field(default=None, max_length=150)


def credentials(password):
    if not password.strip():
        raise Problem(422, "PASSWORD_REQUIRED", "Gib ein Passwort ein.")
    salt = secrets.token_bytes(16)
    return salt, password_hash(password, salt)


def selection(lib, mode, year=None, genre=None, limit=100, period=""):
    where, order = {
        "frequent": ("h.n IS NOT NULL", "h.n DESC, h.last_play DESC"),
        "recent": ("h.n IS NOT NULL", "h.last_play DESC"),
        "unplayed": ("h.n IS NULL", "random()"),
        "random": ("1", "random()"),
    }[mode]
    args = [period + "%"]
    if year:
        where += " AND t.year=?"
        args.append(year)
    if genre and genre.strip():
        where += " AND fold(t.genre)=fold(?)"
        args.append(genre.strip())
    return lib.items(
        TRACKS
        + """
        LEFT JOIN (SELECT track_id,COUNT(*) n,MAX(played) last_play FROM history
                   WHERE owner=ora_owner() AND played LIKE ? GROUP BY track_id) h ON h.track_id=t.id
        """
        + f"WHERE {where} ORDER BY {order},t.id LIMIT ?",
        [*args, limit],
    )


def record(store, tid):
    with store.db() as db:
        return db.execute(
            "INSERT INTO history SELECT ora_owner(),id,?,duration_ms FROM tracks WHERE id=?", (now(), tid)
        ).rowcount


def install_profiles(api, state):
    @api.get("/admin/users")
    def users():
        with state.store.db() as db:
            return dict(
                items=[
                    dict(username=name, enabled=bool(active))
                    for name, active in db.execute("SELECT name,enabled FROM listeners ORDER BY fold(name)")
                ]
            )

    @api.post("/admin/users", status_code=201, max_body_size=96 * 1024)
    def create_user(body: Listener):
        with state.store.login_lock, state.store.db() as db:
            if db.execute(
                "SELECT name FROM users WHERE fold(name)=fold(?) UNION "
                "SELECT name FROM listeners WHERE fold(name)=fold(?)",
                (body.username,) * 2,
            ).fetchone():
                raise Problem(409, "NAME_EXISTS", "Dieser Kontoname ist bereits vergeben.")
            db.execute(
                "INSERT INTO listeners(name,salt,hash) VALUES (?,?,?)",
                (body.username, *credentials(body.password)),
            )
        return {"ok": True}

    @api.patch("/admin/users/{name}", max_body_size=96 * 1024)
    def change_user(name: str, body: Access):
        with state.store.login_lock, state.store.db() as db:
            if not db.execute("SELECT 1 FROM listeners WHERE name=?", (name,)).fetchone():
                raise missing()
            if body.enabled is not None:
                db.execute("UPDATE listeners SET enabled=? WHERE name=?", (body.enabled, name))
            if body.password is not None:
                db.execute(
                    "UPDATE listeners SET salt=?,hash=? WHERE name=?", (*credentials(body.password), name)
                )
            if body.enabled is False or body.password is not None:
                db.execute("DELETE FROM tokens WHERE name=?", (name,))
        return {"ok": True}

    @api.post("/history")
    def history(body: PlayEvent):
        if not record(state.store, body.track_id):
            raise missing()
        return {"ok": True}

    @api.get("/stats")
    def stats(period: str = Query(pattern=r"^\d{4}(-(0[1-9]|1[0-2]))?$")):
        with state.store.db() as db:
            plays, tracks, duration = db.execute(
                "SELECT COUNT(*),COUNT(DISTINCT track_id),SUM(duration_ms) FROM history "
                "WHERE owner=ora_owner() AND played LIKE ?",
                (period + "%",),
            ).fetchone()
        return dict(
            period=period,
            plays=plays,
            tracks=tracks,
            minutes=round((duration or 0) / 60000),
            top=selection(state.library, "frequent", period=period, limit=10),
        )

    @api.get("/home")
    def home():
        lib = state.library
        return dict(
            recent=selection(lib, "recent", limit=12),
            newest=lib.items(TRACKS + " ORDER BY t.added_at DESC,t.id LIMIT 12"),
            favorites=lib.items(
                TRACKS + " JOIN favorites f ON f.track_id=t.id WHERE "
                "f.owner=ora_owner() ORDER BY f.added_at DESC LIMIT 12"
            ),
            albums=lib.items(
                "SELECT a.* FROM albums a JOIN (SELECT t.album_id,COUNT(*) n, "
                "MAX(f.added_at) last FROM favorites f JOIN tracks t ON t.id=f.track_id "
                "WHERE f.owner=ora_owner() GROUP BY t.album_id) b ON b.album_id=a.id "
                "ORDER BY b.n DESC,b.last DESC LIMIT 12"
            ),
        )

    @api.get("/mix")
    def mix(
        mode: Mode = "random",
        year: int | None = Query(None, ge=1, le=9999),
        genre: str | None = Query(None, max_length=150),
    ):
        return {"items": selection(state.library, mode, year, genre)}

    @api.get("/mixes")
    def mixes():
        with state.store.db() as db:
            return {
                "items": [
                    dict(id=mid, name=name, **json.loads(rule))
                    for mid, name, rule in db.execute(
                        "SELECT id,name,rule FROM mixes WHERE owner=ora_owner() ORDER BY fold(name)"
                    )
                ]
            }

    @api.post("/mixes", status_code=201)
    def save_mix(body: Mix):
        mid = secrets.token_hex(12)
        with state.store.db() as db:
            db.execute("BEGIN IMMEDIATE")
            if db.execute("SELECT count(*) FROM mixes WHERE owner=ora_owner()").fetchone()[0] >= 100:
                raise Problem(422, "MIX_LIMIT", "Du kannst bis zu 100 Mixe speichern.")
            db.execute(
                "INSERT INTO mixes VALUES (?,ora_owner(),?,?)",
                (mid, clean_name(body.name), body.model_dump_json(exclude={"name"}, exclude_none=True)),
            )
        return {"id": mid}

    @api.delete("/mixes/{mid}")
    def delete_mix(mid: str):
        with state.store.db() as db:
            if not db.execute("DELETE FROM mixes WHERE id=? AND owner=ora_owner()", (mid,)).rowcount:
                raise missing()
        return {"ok": True}

    @api.get("/handoff")
    def handoff():
        with state.store.db() as db:
            row = db.execute("SELECT state FROM handoff WHERE owner=ora_owner()").fetchone()
        return {"state": json.loads(row[0]) if row else None}

    @api.put("/handoff", max_body_size=1024 * 1024)
    def share(body: Handoff):
        if body.index >= len(body.track_ids):
            raise Problem(422, "INVALID_INDEX", "Der Titel fehlt in der Warteschlange.")
        with state.store.db() as db:
            state.playlists._known(db, body.track_ids)
            db.execute(
                "INSERT OR REPLACE INTO handoff VALUES (ora_owner(),?)",
                (json.dumps(dict(**body.model_dump(), updated_at=now())),),
            )
        return {"ok": True}
