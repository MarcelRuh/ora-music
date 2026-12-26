import hashlib
import json
import os
import re
import stat
import time
from pathlib import Path
from threading import Lock

import mutagen

from .artwork import IMAGE_MIME, cover_id, image_extension, read_image, sidecars
from .core import Problem, digest, missing, now
from .loudness import gain_db, replaygain

MIME = {"mp3": "audio/mpeg", "flac": "audio/flac", "m4a": "audio/mp4",
        "ogg": "audio/ogg", "opus": "audio/ogg", "wav": "audio/wav"}
ARTWORK_VERSION = 2
# Nur ein eindeutiges Albumcover übernehmen. Bei Sammlungen haben Titel oft eigene Bilder.
# Zwei getrennte Indexabfragen statt einer Aggregation über alle Titel je Zeile.
COVER_SCOPE = "FROM tracks c WHERE c.album_id=t.album_id AND c.artwork IS NOT NULL"
FIRST_COVER = f"(SELECT MIN(c.artwork) {COVER_SCOPE})"
LAST_COVER = f"(SELECT MAX(c.artwork) {COVER_SCOPE})"
TRACK_COVER = f"COALESCE(t.artwork, CASE {FIRST_COVER} WHEN {LAST_COVER} THEN {LAST_COVER} END)"
TRACKS = f"""SELECT t.*, {TRACK_COVER} AS cover_art,
             EXISTS(SELECT 1 FROM favorites f WHERE f.owner=ora_owner() AND f.track_id=t.id) AS favorite,
             l.lufs AS loudness_lufs, l.peak AS loudness_peak
             FROM tracks t
             LEFT JOIN loudness l ON l.id=t.id AND l.stamp=t.stamp"""
ARTISTS = """SELECT artist AS name, COUNT(DISTINCT album_id) AS album_count,
             COUNT(*) AS track_count FROM tracks GROUP BY artist"""
TRACK_SORT = "fold(t.artist), fold(t.album), t.disc_no, t.track_no, fold(t.title), t.id"
ORDER = " ORDER BY " + TRACK_SORT


def number(value):
    match = re.match(r"\d+", str(value or ""))
    return int(match[0][:9]) if match else None


def read_tags(file, relative, candidates):
    meta = mutagen.File(file, easy=True)
    if meta is None:
        raise ValueError("Unbekanntes Audioformat")
    raw = mutagen.File(file)
    tags = meta.tags if meta and meta.tags else {}

    def first(key, alternate=None):
        value = tags.get(key)
        if not value and alternate:
            value = tags.get(alternate)
        if hasattr(value, "text"):
            value = value.text
        return str(value[0]).strip() if value else ""

    title = relative.stem
    numeric = re.match(r"^(\d+)(?:\s*[-.]\s*|\s+)(.+)$", title)
    if numeric:
        title = numeric[2].strip()
    artist = relative.parts[-3] if len(relative.parts) >= 3 else "Unbekannter Interpret"
    if " - " in title:
        artist, title = title.split(" - ", 1)
    artist = first("artist", "TPE1") or artist
    album = first("album", "TALB") or (relative.parent.name or "Unbekanntes Album")
    album_artist = first("albumartist", "TPE2") or artist
    album_id = "a_" + digest(json.dumps([album_artist, album], ensure_ascii=False))
    image, retry = read_image(raw, candidates)
    gain = replaygain(raw)
    return dict(title=first("title", "TIT2") or title, artist=artist, album=album,
                album_artist=album_artist, album_id=album_id, genre=first("genre", "TCON"),
                track_no=number(first("tracknumber", "TRCK")) or (number(numeric[1]) if numeric else None),
                disc_no=number(first("discnumber", "TPOS")) or 1,
                year=number(first("date", "TDRC")[:4]), duration_ms=round(getattr(meta.info, "length", 0) * 1000),
                format=relative.suffix[1:].lower()), image, gain, retry


def apply_edits(fields, edits):
    original = fields["artist"]
    fields.update(edits)
    if fields["artist"] != original and fields["album_artist"] == original:
        fields["album_artist"] = edits["artist"]
    fields["album_id"] = "a_" + digest(json.dumps([fields["album_artist"], fields["album"]], ensure_ascii=False))
    return fields


class Library:
    def __init__(self, store):
        self.store = store
        self.lock = Lock()
        self.watcher = None

    def upgrading_artwork(self):
        return self.store.get("artwork_version") != ARTWORK_VERSION

    def scan(self):
        with self.lock:
            started = time.monotonic()
            root = self.store.music
            if not root.is_dir() or not os.access(root, os.R_OK | os.X_OK):
                raise Problem(503, "MUSIC_DIR_UNREADABLE", "Prüfe Pfad und Leserechte des Musikordners.")
            with self.store.db() as db:
                edits = {k: json.loads(v) for k, v in db.execute("SELECT * FROM edits")}
                old = {tid: (stamp, art, added) for tid, stamp, art, added in
                       db.execute("SELECT id,stamp,artwork,added_at FROM tracks")}
            errors = []
            # Unveränderte Downloads beim ersten Start nach dem Update ebenfalls prüfen.
            upgrade = self.upgrading_artwork()
            seen, changes, gains = set(), [], []
            def failed(exc):
                raise exc
            try:
                cached_names = set(os.listdir(self.store.covers))
                for folder, dirs, names in os.walk(root, onerror=failed):
                    parent = Path(folder)
                    dirs[:] = [d for d in dirs if not (parent / d).is_symlink()]
                    sidecar_for = sidecars(parent, names)
                    for name in names:
                        path = parent / name
                        if path.suffix[1:].lower() not in MIME or path.is_symlink() or not path.is_file():
                            continue
                        rel = path.relative_to(root)
                        tid = "t_" + digest(str(rel))
                        info = path.stat()
                        candidates, side_stamp = sidecar_for(path.stem)
                        stamp = f"{info.st_mtime_ns}/{info.st_size}{side_stamp}"
                        seen.add(tid)
                        previous, artwork, added_at = old.get(tid, (None, None, None))
                        # Bei Opus kann bisher auch das gemeinsame Ordnerbild statt des
                        # eingebetteten Bildes gespeichert sein.
                        recheck = upgrade and (not added_at or not artwork or path.suffix.lower() in (".opus", ".ogg"))
                        if previous == stamp and not recheck and (not artwork or artwork in cached_names):
                            continue
                        try:
                            fields, image, gain, retry = read_tags(path, rel, candidates)
                        except (mutagen.MutagenError, ValueError):
                            errors.append((str(rel),))
                            seen.discard(tid)
                            continue
                        cover = None
                        if retry:
                            stamp += "/retry"
                            if artwork in cached_names:
                                cover, image = artwork, None
                        if ext := image_extension(image):
                            cover = hashlib.sha256(image).hexdigest() + ext
                            cached = self.store.covers / cover
                            if not cached.exists():
                                tmp = cached.with_suffix(".tmp")
                                tmp.write_bytes(image)
                                tmp.replace(cached)
                                cached_names.add(cover)
                        if retry and previous == stamp and cover == artwork and not recheck:
                            continue
                        changes.append(apply_edits(dict(id=tid, path=str(rel), stamp=stamp, artwork=cover,
                                                        added_at=added_at or now(), **fields), edits.get(tid, {})))
                        if gain:
                            gains.append(dict(id=tid, stamp=stamp, **gain))
            except OSError:
                raise Problem(503, "MUSIC_DIR_UNREADABLE", "Prüfe den Musikordner und starte den Scan erneut.") from None
            removed = old.keys() - seen
            with self.store.db() as db:
                db.execute("DELETE FROM scan_errors")
                db.executemany("INSERT INTO scan_errors VALUES (?)", errors)
                db.executemany("DELETE FROM tracks WHERE id=?", ((k,) for k in removed))
                db.executemany("DELETE FROM loudness WHERE id=?", ((k,) for k in removed))
                if changes:
                    keys = list(changes[0])
                    db.executemany(f"INSERT OR REPLACE INTO tracks ({','.join(keys)}) "
                                   f"VALUES ({','.join(':'+k for k in keys)})", changes)
                # Lautheit aus ReplayGain-Tags übernehmen; alle anderen Titel misst loudness.py nach.
                db.executemany("INSERT OR REPLACE INTO loudness VALUES "
                               "(:id,:stamp,:lufs,:peak,:album_lufs,:album_peak,'tag')", gains)
                db.execute("INSERT OR REPLACE INTO private_state VALUES ('last_scan',?)", (json.dumps(now()),))
                if upgrade:
                    db.execute("INSERT OR REPLACE INTO private_state VALUES ('artwork_version',?)",
                               (json.dumps(ARTWORK_VERSION),))
                if changes or removed:
                    db.execute("INSERT OR REPLACE INTO private_state VALUES ('library_changed',?)",
                               (json.dumps(now()),))
            added = len(seen - old.keys())
            return dict(added=added, updated=len(changes)-added, removed=len(removed),
                        total=len(seen), duration_ms=round((time.monotonic()-started)*1000))

    def status(self):
        with self.store.db() as db:
            tracks, albums = db.execute("SELECT COUNT(*), COUNT(DISTINCT album_id) FROM tracks").fetchone()
        return dict(total_tracks=tracks, total_albums=albums, last_scan_at=self.store.get("last_scan"),
                    changed_at=self.store.get("library_changed"),
                    scanning=self.lock.locked(), watching=bool(self.watcher and self.watcher.active),
                    music_dir_readable=self.store.music.is_dir() and
                    os.access(self.store.music, os.R_OK | os.X_OK))

    def cover_url(self, artwork):
        cid = cover_id(artwork)
        return f"/api/covers/{cid}?sig={self.store.sig(cid)}" if cid else None

    def cover_path(self, cid):
        # Nur Cover aktiver Titel ausliefern. Alte Album-Links bleiben gültig.
        with self.store.db() as db:
            if cid.startswith("c_"):
                row = db.execute("SELECT artwork FROM tracks WHERE artwork IN (?,?,?) LIMIT 1",
                                 tuple(cid[2:] + ext for ext in IMAGE_MIME)).fetchone()
            elif cid.startswith("t_"):
                row = db.execute(f"SELECT {TRACK_COVER} FROM tracks t WHERE t.id=?", (cid,)).fetchone()
            else:
                row = db.execute("SELECT artwork FROM albums WHERE id=?", (cid,)).fetchone()
        if row and row[0]:
            path = self.store.covers / row[0]
            if path.is_file():
                return path
        return None

    def items(self, query, args=()):
        with self.store.db() as db:
            rows = db.execute(query, args).fetchall()
        result = []
        for raw in rows:
            row = dict(raw)
            if "artwork" in row:
                cover = row.pop("artwork")
                if "path" in row:
                    row.pop("path")
                    row.pop("stamp")
                    cover = row.pop("cover_art")
                    row["stream_url"] = f"/api/tracks/{row['id']}/stream"
                    row["favorite"] = bool(row.get("favorite"))
                    row["gain_db"] = gain_db(row.pop("loudness_lufs", None), row.pop("loudness_peak", None))
                row["cover_url"] = self.cover_url(cover)
            result.append(row)
        return result

    def folder(self, path=""):
        """Ordneransicht aus den gespeicherten relativen Pfaden (kein Dateisystemzugriff)."""
        path = (path or "").strip("/")
        parts = path.split("/") if path else []
        if any(p in ("", ".", "..") or "\0" in p for p in parts) or len(path) > 4096:
            raise Problem(422, "INVALID_PATH", "Ungültiger Ordnerpfad.")
        prefix = path + "/" if path else ""
        n = len(prefix)
        # Im binären Pfadindex folgt "0" unmittelbar auf "/". Auch % und _ sind hier wörtlich.
        scope = "t.path>=? AND t.path<? AND " if prefix else ""
        args = (prefix, path + "0", n + 1) if prefix else (1,)
        where = " WHERE " + scope + "instr(substr(t.path,?),'/')"
        tracks = self.items(TRACKS + where + "=0 ORDER BY fold(t.path), t.id", args)
        with self.store.db() as db:
            rows = db.execute(f"SELECT t.path, {TRACK_COVER} FROM tracks t"
                              + where + ">0 ORDER BY t.path", args).fetchall()
        folders = {}
        for rel, artwork in rows:
            name = rel[n:].split("/", 1)[0]
            entry = folders.setdefault(name, {"path": prefix + name, "name": name, "track_count": 0, "cover_url": None})
            entry["track_count"] += 1
            if artwork and not entry["cover_url"]:
                entry["cover_url"] = self.cover_url(artwork)
        if parts and not tracks and not folders:
            raise missing()
        return {"path": path, "name": parts[-1] if parts else "", "parent": "/".join(parts[:-1]) if parts else None,
                "folders": sorted(folders.values(), key=lambda f: (f["name"].casefold(), f["name"])),
                "tracks": tracks}

    def resolve(self, track_ids):
        """Fehlende Titel auslassen, Positionen und Mehrfachnennungen erhalten."""
        ids = tuple(dict.fromkeys(track_ids))
        if not ids:
            return []
        marks = ",".join("?" for _ in ids)
        rows = self.items(TRACKS + f" WHERE t.id IN ({marks})", ids)
        found = {row["id"]: row for row in rows}
        return [found[tid] for tid in track_ids if tid in found]

    def track(self, tid):
        rows = self.items(TRACKS + " WHERE t.id=?", (tid,))
        if not rows:
            raise missing()
        return rows[0]

    def path(self, tid):
        with self.store.db() as db:
            row = db.execute("SELECT path FROM tracks WHERE id=?", (tid,)).fetchone()
        if not row:
            raise missing()
        return self.checked_path(row[0])

    def queue_paths(self, track_ids):
        """Gespeicherte relative Pfade, noch ohne Dateiprüfung."""
        ids = tuple(dict.fromkeys(track_ids))
        paths = {}
        with self.store.db() as db:
            for start in range(0, len(ids), 500):
                batch = ids[start:start + 500]
                marks = ",".join("?" for _ in batch)
                paths.update(db.execute(f"SELECT id, path FROM tracks WHERE id IN ({marks})", batch))
        return paths

    def validate_queue(self, track_ids):
        paths = self.queue_paths(track_ids)
        if len(paths) != len(set(track_ids)):
            raise missing()
        for relative in paths.values():
            self.checked_path(relative)

    def checked_path(self, relative):
        path = self.store.music / relative
        if path.resolve() != path or not path.is_relative_to(self.store.music) or not path.is_file():
            raise missing()
        return path

    def open_track(self, tid):
        path = self.path(tid)
        # Pin the opened inode, including while a network share is being reindexed.
        root = self.store.music
        fd = os.open(root, os.O_DIRECTORY)
        try:
            for part in path.relative_to(root).parts[:-1]:
                child = os.open(part, os.O_DIRECTORY | os.O_NOFOLLOW, dir_fd=fd)
                os.close(fd)
                fd = child
            audio = os.fdopen(os.open(path.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd), "rb")
        except OSError:
            raise missing() from None
        finally:
            os.close(fd)
        if not stat.S_ISREG(os.fstat(audio.fileno()).st_mode):
            audio.close()
            raise missing()
        return audio, MIME[path.suffix[1:].lower()]
