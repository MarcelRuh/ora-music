import hashlib
import json
import os
import re
import stat
import time
from pathlib import Path
from threading import Lock

import mutagen

from .core import Problem, digest, missing, now
from .loudness import gain_db, replaygain

MIME = {"mp3": "audio/mpeg", "flac": "audio/flac", "m4a": "audio/mp4",
        "ogg": "audio/ogg", "opus": "audio/ogg", "wav": "audio/wav"}
COVER_NAMES = ("cover.jpg", "folder.jpg", "front.jpg", "cover.png", "folder.png")
TRACKS = """SELECT t.*, a.artwork AS album_art,
             EXISTS(SELECT 1 FROM favorites f WHERE f.track_id=t.id) AS favorite,
             l.lufs AS loudness_lufs, l.peak AS loudness_peak
             FROM tracks t JOIN albums a ON a.id=t.album_id
             LEFT JOIN loudness l ON l.id=t.id AND l.stamp=t.stamp"""
ARTISTS = """SELECT artist AS name, COUNT(DISTINCT album_id) AS album_count,
             COUNT(*) AS track_count FROM tracks GROUP BY artist"""
ORDER = " ORDER BY fold(t.artist), fold(t.album), t.disc_no, t.track_no, fold(t.title), t.id"


def number(value):
    match = re.match(r"\d+", str(value or ""))
    return int(match[0][:9]) if match else None


def read_tags(file, relative, sidecar):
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
    image = None
    if pictures := getattr(raw, "pictures", None):
        image = pictures[0].data
    elif raw is not None and raw.tags:
        if hasattr(raw.tags, "getall") and (pictures := raw.tags.getall("APIC")):
            image = pictures[0].data
        elif pictures := raw.tags.get("covr"):
            image = bytes(pictures[0])
    if not image and sidecar:
        image = sidecar.read_bytes()
    gain = replaygain(raw)
    return dict(title=first("title", "TIT2") or title, artist=artist, album=album,
                album_artist=album_artist, album_id=album_id,
                track_no=number(first("tracknumber", "TRCK")) or (number(numeric[1]) if numeric else None),
                disc_no=number(first("discnumber", "TPOS")) or 1,
                year=number(first("date", "TDRC")[:4]), duration_ms=round(getattr(meta.info, "length", 0) * 1000),
                format=relative.suffix[1:].lower()), image, gain


class Library:
    def __init__(self, store):
        self.store = store
        self.lock = Lock()
        self.watcher = None

    def scan(self):
        with self.lock:
            started = time.monotonic()
            root = self.store.music
            if not root.is_dir() or not os.access(root, os.R_OK | os.X_OK):
                raise Problem(503, "MUSIC_DIR_UNREADABLE", "Prüfe Pfad und Leserechte des Musikordners.")
            with self.store.db() as db:
                old = dict(db.execute("SELECT id, stamp FROM tracks"))
            seen, changes, gains = set(), [], []
            def failed(exc):
                raise exc
            try:
                for folder, dirs, names in os.walk(root, onerror=failed):
                    parent = Path(folder)
                    dirs[:] = [d for d in dirs if not (parent / d).is_symlink()]
                    sidecar = next((parent / n for n in COVER_NAMES if n in names
                                    and not (parent / n).is_symlink() and (parent / n).is_file()), None)
                    side_stat = sidecar.stat() if sidecar else None
                    for name in names:
                        path = parent / name
                        if path.suffix[1:].lower() not in MIME or path.is_symlink() or not path.is_file():
                            continue
                        rel = path.relative_to(root)
                        tid = "t_" + digest(str(rel))
                        info = path.stat()
                        stamp = f"{info.st_mtime_ns}/{info.st_size}"
                        if side_stat:
                            stamp += f"/{sidecar.name}/{side_stat.st_mtime_ns}/{side_stat.st_size}"
                        seen.add(tid)
                        if old.get(tid) == stamp:
                            continue
                        try:
                            fields, image, gain = read_tags(path, rel, sidecar)
                        except (mutagen.MutagenError, ValueError):
                            seen.discard(tid)
                            continue
                        cover = None
                        if image and (image.startswith(b"\xff\xd8\xff") or image.startswith(b"\x89PNG\r\n\x1a\n")):
                            ext = ".png" if image.startswith(b"\x89") else ".jpg"
                            cover = hashlib.sha256(image).hexdigest() + ext
                            cached = self.store.covers / cover
                            if not cached.exists():
                                tmp = cached.with_suffix(".tmp")
                                tmp.write_bytes(image)
                                tmp.replace(cached)
                        changes.append(dict(id=tid, path=str(rel), stamp=stamp, artwork=cover, **fields))
                        if gain:
                            gains.append(dict(id=tid, stamp=stamp, **gain))
            except OSError:
                raise Problem(503, "MUSIC_DIR_UNREADABLE", "Prüfe den Musikordner und starte den Scan erneut.") from None
            removed = old.keys() - seen
            with self.store.db() as db:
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

    def items(self, query, args=()):
        with self.store.db() as db:
            rows = db.execute(query, args).fetchall()
        result = []
        for raw in rows:
            row = dict(raw)
            if "artwork" in row:
                cover = row.pop("artwork")
                album_id = row["id"]
                if "path" in row:
                    row.pop("path")
                    row.pop("stamp")
                    cover = row.pop("album_art")
                    album_id = row["album_id"]
                    row["stream_url"] = f"/api/tracks/{row['id']}/stream"
                    row["favorite"] = bool(row.get("favorite"))
                    row["gain_db"] = gain_db(row.pop("loudness_lufs", None), row.pop("loudness_peak", None))
                row["cover_url"] = f"/api/covers/{album_id}?sig={self.store.sig(album_id)}" if cover else None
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
        tracks = self.items(TRACKS + " WHERE substr(t.path,1,?)=? AND instr(substr(t.path,?),'/')=0"
                            " ORDER BY fold(t.path), t.id", (n, prefix, n + 1))
        with self.store.db() as db:
            rows = db.execute("SELECT t.path, t.album_id, a.artwork FROM tracks t JOIN albums a ON a.id=t.album_id"
                              " WHERE substr(t.path,1,?)=? AND instr(substr(t.path,?),'/')>0"
                              " ORDER BY t.path", (n, prefix, n + 1)).fetchall()
        folders = {}
        for rel, album_id, artwork in rows:
            name = rel[n:].split("/", 1)[0]
            entry = folders.setdefault(name, {"path": prefix + name, "name": name, "track_count": 0, "cover_url": None})
            entry["track_count"] += 1
            if artwork and not entry["cover_url"]:
                entry["cover_url"] = f"/api/covers/{album_id}?sig={self.store.sig(album_id)}"
        if parts and not tracks and not folders:
            raise missing()
        return {"path": path, "name": parts[-1] if parts else "", "parent": "/".join(parts[:-1]) if parts else None,
                "folders": sorted(folders.values(), key=lambda f: (f["name"].casefold(), f["name"])),
                "tracks": tracks}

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
        path = self.store.music / row[0]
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
