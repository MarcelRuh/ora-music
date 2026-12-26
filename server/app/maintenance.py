"""Lokale Sicherungen, Diagnose und zerstörungsfreie Katalogkorrekturen."""

import base64
import gzip
import hashlib
import io
import json
import logging
import os
import re
import secrets
import shutil
import sqlite3
import tempfile
import threading
import zlib
from collections import defaultdict
from pathlib import Path

import mutagen
from PIL import Image, ImageOps
from pydantic import BaseModel, Field, StrictBool, ValidationError

from .core import Problem, missing, now
from .library import TRACK_COVER, apply_edits, read_tags
from .profiles import Mix
from .artwork import image_extension, sidecars

# Nur Nutzdaten. Anmeldedaten, Geräte, Pfade und private_state nie exportieren.
TABLES = {
    "favorites": "track_id,added_at,owner",
    "playlists": "id,name,created_at,updated_at,owner",
    "playlist_tracks": "playlist_id,position,track_id",
    "settings": "key,value",
    "stars": "id,kind,name,added_at",
    "mixes": "id,owner,name,rule",
}
BACKUP_ID = re.compile(r"\d{4}-\d\d-\d\dT\d{6}-\d{6}-[a-f0-9]{12}-(auto|manual|before)")
LOG = logging.getLogger("uvicorn.error")


class BackupStore:
    def __init__(self, store):
        self.store = store
        self.folder = store.data / "backups"
        self.lock = threading.Lock()
        self.done = threading.Event()
        self.worker = threading.Thread(target=self._worker, daemon=True)

    def start(self):
        self.daily()
        self.worker.start()

    def stop(self):
        self.done.set()
        self.worker.join()

    def _worker(self):
        while not self.done.wait(3600):
            self.daily()

    def daily(self):
        try:
            with self.lock:
                if not any(x["id"].startswith(now()[:10]) and x["id"].endswith("-auto") for x in self.items()):
                    with self.store.db() as db:
                        db.execute("BEGIN")
                        self.create(db, "auto")
        except (OSError, sqlite3.Error):
            LOG.exception("Tägliche Sicherung fehlgeschlagen")

    def items(self):
        if self.folder.is_symlink():
            raise OSError("Unzulässiger Sicherungsordner")
        self.folder.mkdir(mode=0o700, exist_ok=True)
        return [
            {"id": p.name[:-8], "bytes": p.stat().st_size}
            for p in sorted(self.folder.glob("*.json.gz"), reverse=True)
            if not p.is_symlink() and p.is_file() and BACKUP_ID.fullmatch(p.name[:-8])
        ]

    def create(self, db, kind):
        previous = [r["id"] for r in self.items() if r["id"].endswith("-" + kind)]
        bid = now()[:26].replace(":", "").replace(".", "-") + "-" + secrets.token_hex(6) + "-" + kind
        data = {
            table: [tuple(row) for row in db.execute(f"SELECT {cols} FROM {table}")]
            for table, cols in TABLES.items()
        }
        with tempfile.NamedTemporaryFile(dir=self.folder, delete=False) as tmp:
            path = Path(tmp.name)
        try:
            with gzip.open(path, "wt", encoding="utf-8") as out:
                json.dump({"version": 1, "tables": data}, out)
            with path.open("rb") as source:
                os.fsync(source.fileno())
            path.replace(self.folder / (bid + ".json.gz"))
        finally:
            path.unlink(missing_ok=True)
        for old in previous[6:]:
            (self.folder / (old + ".json.gz")).unlink(missing_ok=True)
        return {"id": bid}

    def restore(self, bid):
        with self.lock, self.store.db() as db:
            if bid not in {x["id"] for x in self.items()}:
                raise missing()
            try:
                with gzip.open(self.folder / (bid + ".json.gz"), "rt", encoding="utf-8") as f:
                    data = json.load(f)
                tables = data["tables"]
                if data["version"] != 1 or tables.keys() != TABLES.keys():
                    raise ValueError
                settings = {k: json.loads(v) for k, v in tables["settings"]}
                if (
                    set(settings) != {"server_volume", "scan_interval", "normalize"}
                    or type(settings["normalize"]) is not bool
                    or type(settings["server_volume"]) is not int
                    or type(settings["scan_interval"]) is not int
                    or not 0 <= settings["server_volume"] <= 100
                    or not 0 <= settings["scan_interval"] <= 2147483647
                ):
                    raise ValueError
                for _, _, name, rule in tables["mixes"]:
                    Mix(name=name, **json.loads(rule))
                accounts = {""} | {r[0] for r in db.execute("SELECT name FROM listeners")}
                owners = [r[2] for r in tables["favorites"]] + [r[4] for r in tables["playlists"]]
                if not accounts.issuperset(owners + [r[1] for r in tables["mixes"]]):
                    raise ValueError
                db.execute("BEGIN IMMEDIATE")
                snapshot = self.create(db, "before")
                for table, cols in TABLES.items():
                    db.execute(f"DELETE FROM {table}")
                    params = ",".join("?" for _ in cols.split(","))
                    db.executemany(f"INSERT INTO {table}({cols}) VALUES ({params})", tables[table])
                # Alte Clients dürfen Positionen von vor der Wiederherstellung nicht weiterverwenden.
                db.execute("UPDATE playlists SET updated_at=?", (now(),))
                return snapshot
            except (
                KeyError,
                IndexError,
                AttributeError,
                ValueError,
                TypeError,
                EOFError,
                gzip.BadGzipFile,
                ValidationError,
                OverflowError,
                zlib.error,
                sqlite3.IntegrityError,
                sqlite3.ProgrammingError,
            ) as exc:
                raise Problem(422, "INVALID_BACKUP", "Diese Sicherung kann nicht eingelesen werden.") from exc


class Confirmation(BaseModel):
    confirm: StrictBool


class Edit(BaseModel):
    title: str = Field(min_length=1, max_length=512)
    artist: str = Field(min_length=1, max_length=512)
    album: str = Field(min_length=1, max_length=512)
    year: int | None = Field(default=None, ge=1, le=9999)
    genre: str = Field(default="", max_length=150)
    cover: str | None = Field(default=None, max_length=5600000)


def cache_image(store, data):
    try:
        raw = base64.b64decode(data, validate=True)
        if len(raw) > 4 * 1024 * 1024:
            raise ValueError
        with Image.open(io.BytesIO(raw), formats=("JPEG", "PNG", "WEBP")) as img:
            if img.width * img.height > 20000000:
                raise ValueError
            img.thumbnail((1200, 1200))
            out = io.BytesIO()
            ImageOps.exif_transpose(img).convert("RGB").save(out, "JPEG", quality=90)
            raw = out.getvalue()
    except (
        ValueError,
        SyntaxError,
        OSError,
        Image.DecompressionBombError,
        Image.DecompressionBombWarning,
    ) as exc:
        raise Problem(
            422, "INVALID_IMAGE", "Verwende ein lesbares JPG, PNG oder WebP bis 4 MB und 20 MP."
        ) from exc
    return save_image(store, raw)


def save_image(store, data):
    ext = image_extension(data)
    if not ext:
        return None
    name = hashlib.sha256(data).hexdigest() + ext
    with tempfile.NamedTemporaryFile(dir=store.covers, delete=False) as tmp:
        tmp.write(data)
    Path(tmp.name).replace(store.covers / name)
    return name


def update_track(state, tid, body):
    store = state.store
    with state.library.lock, store.db() as db:
        item = db.execute("SELECT * FROM tracks WHERE id=?", (tid,)).fetchone()
        if not item:
            raise missing()
        if body:
            changes = body.model_dump(exclude={"cover"})
            if any(not changes[k].strip() for k in ("title", "artist", "album")):
                raise Problem(422, "EMPTY_FIELD", "Titel, Interpret und Album dürfen nicht leer sein.")
            existing = db.execute("SELECT fields FROM edits WHERE id=?", (tid,)).fetchone()
            if body.cover:
                changes["artwork"] = cache_image(store, body.cover)
            elif existing and (art := json.loads(existing[0]).get("artwork")):
                changes["artwork"] = art
            fields = apply_edits(dict(item), changes)
            db.execute("INSERT OR REPLACE INTO edits VALUES (?,?)", (tid, json.dumps(changes)))
        else:
            path = state.library.checked_path(item["path"])
            try:
                candidates, _ = sidecars(path.parent, os.listdir(path.parent))(path.stem)
                fields, image, _, retry = read_tags(path, Path(item["path"]), candidates)
                if retry:
                    raise ValueError
                fields["artwork"] = save_image(store, image)
            except (OSError, ValueError, mutagen.MutagenError) as exc:
                raise Problem(422, "UNREADABLE", "Original ist momentan nicht lesbar.") from exc
            db.execute("DELETE FROM edits WHERE id=?", (tid,))
        db.execute(
            "UPDATE tracks SET title=:title,artist=:artist,album=:album,album_artist=:album_artist,"
            "album_id=:album_id,year=:year,genre=:genre,artwork=:artwork WHERE id=:id",
            dict(fields, id=tid),
        )
        db.execute("INSERT OR REPLACE INTO private_state VALUES ('library_changed',?)", (json.dumps(now()),))
    return state.library.track(tid)


def diagnostics(store):
    with store.db() as db:
        check = db.execute("PRAGMA quick_check").fetchone()[0]
        errors = [r[0] for r in db.execute("SELECT path FROM scan_errors ORDER BY path")]
        missing_rows = [
            dict(r) for r in db.execute(f"SELECT t.id,t.path FROM tracks t WHERE {TRACK_COVER} IS NULL")
        ]
        groups = defaultdict(list)
        for row in db.execute("""SELECT id,path,fold(trim(title)),fold(trim(artist)),duration_ms
                                 FROM tracks ORDER BY path"""):
            groups[tuple(row)[2:]].append(dict(id=row[0], path=row[1]))
    return dict(
        database=check,
        errors=errors,
        missing_covers=len(missing_rows),
        missing=missing_rows,
        duplicates=[group for group in groups.values() if len(group) > 1],
        storage={
            label: shutil.disk_usage(folder)._asdict() if folder.is_dir() else None
            for label, folder in (("music", store.music), ("data", store.data))
        },
    )


def install_maintenance(api, state):
    @api.get("/admin/backups")
    def backups():
        with state.backups.lock:
            return {"items": state.backups.items()}

    @api.post("/admin/backups")
    def backup():
        with state.backups.lock, state.store.db() as db:
            db.execute("BEGIN")
            return state.backups.create(db, "manual")

    @api.post("/admin/backups/{bid}/restore")
    def restore(bid: str, body: Confirmation):
        if not body.confirm:
            raise Problem(422, "CONFIRM", "Bestätige die Wiederherstellung.")
        with state.playlists.lock, state.player.lock:
            snapshot = state.backups.restore(bid)
            state.player.change_volume(state.store.settings()["server_volume"])
            state.wake.set()
        return snapshot

    @api.get("/admin/diagnostics")
    def check_library():
        return diagnostics(state.store)

    @api.put("/admin/tracks/{tid}", max_body_size=6 * 1024 * 1024)
    def edit(tid: str, body: Edit):
        return update_track(state, tid, body)

    @api.delete("/admin/tracks/{tid}")
    def reset(tid: str):
        return update_track(state, tid, None)
