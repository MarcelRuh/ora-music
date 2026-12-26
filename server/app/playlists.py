"""Favoriten und Playlists des aktuellen Kontos.

Einträge verweisen auf Titel-IDs. Gelesen wird immer über einen JOIN mit der Bibliothek:
Fehlt eine Datei (z. B. Netzlaufwerk kurz weg), wird der Eintrag nur ausgeblendet und
erscheint wieder, sobald der Titel unter demselben Pfad zurück ist.
"""
import re
import secrets
import threading

from .core import Problem, missing, now
from .library import TRACKS, TRACK_COVER

TRACK_ID = re.compile(r"t_[0-9a-f]{64}")
PLAYLIST_ID = re.compile(r"p_[0-9a-f]{16}")
MAX_ENTRIES = 10000
MAX_PLAYLISTS = 1000
SUMMARY = f"""SELECT p.id, p.name, p.created_at, p.updated_at,
    (SELECT COUNT(*) FROM playlist_tracks e JOIN tracks t ON t.id=e.track_id WHERE e.playlist_id=p.id) AS track_count,
    (SELECT COALESCE(SUM(t.duration_ms),0) FROM playlist_tracks e JOIN tracks t ON t.id=e.track_id
        WHERE e.playlist_id=p.id) AS duration_ms,
    (SELECT {TRACK_COVER} FROM playlist_tracks e JOIN tracks t ON t.id=e.track_id
        WHERE e.playlist_id=p.id AND {TRACK_COVER} IS NOT NULL ORDER BY e.position LIMIT 1) AS cover_art
    FROM (SELECT * FROM playlists WHERE owner=ora_owner()) p"""


def clean_name(name):
    name = " ".join((name or "").split())
    if not 1 <= len(name) <= 100 or any(ord(c) < 32 or ord(c) == 127 for c in name):
        raise Problem(422, "INVALID_NAME", "Gib einen Namen mit 1 bis 100 Zeichen ein.")
    return name


class Playlists:
    def __init__(self, store, library):
        self.store, self.library = store, library
        self.lock = threading.Lock()

    # -- Hilfen -----------------------------------------------------------------------------

    def _known(self, db, ids):
        ids = list(ids)
        if any(not isinstance(tid, str) or not TRACK_ID.fullmatch(tid) for tid in ids):
            raise Problem(422, "INVALID_TRACK", "Mindestens ein Titel ist ungültig.")
        unique = sorted(set(ids))
        found = set()
        for start in range(0, len(unique), 500):
            chunk = unique[start:start + 500]
            found.update(r[0] for r in db.execute(
                f"SELECT id FROM tracks WHERE id IN ({','.join('?' * len(chunk))})", chunk))
        if found != set(unique):
            raise Problem(404, "TRACK_NOT_FOUND", "Mindestens ein Titel ist nicht (mehr) in der Bibliothek.")
        return ids

    def _summary(self, db, pid):
        row = db.execute(SUMMARY + " WHERE p.id=?", (pid,)).fetchone()
        if not row:
            raise missing()
        return self._present(row)

    def _present(self, row):
        item = dict(row)
        item["cover_url"] = self.library.cover_url(item.pop("cover_art"))
        return item

    def _entries(self, db, pid):
        return [r[0] for r in db.execute(
            "SELECT track_id FROM playlist_tracks WHERE playlist_id=? ORDER BY position", (pid,))]

    def _store_entries(self, db, pid, entries):
        if len(entries) > MAX_ENTRIES:
            raise Problem(422, "PLAYLIST_FULL", f"Eine Playlist kann höchstens {MAX_ENTRIES} Titel enthalten.")
        db.execute("DELETE FROM playlist_tracks WHERE playlist_id=?", (pid,))
        db.executemany("INSERT INTO playlist_tracks VALUES (?,?,?)",
                       [(pid, position, tid) for position, tid in enumerate(entries)])
        db.execute("UPDATE playlists SET updated_at=? WHERE id=?", (now(), pid))

    def _require(self, db, pid, expected_updated_at=None):
        if not PLAYLIST_ID.fullmatch(pid or ""):
            raise missing()
        row = db.execute("SELECT updated_at FROM playlists WHERE owner=ora_owner() AND id=?", (pid,)).fetchone()
        if not row:
            raise missing()
        if expected_updated_at is not None and expected_updated_at != row["updated_at"]:
            raise Problem(409, "PLAYLIST_CHANGED", "Die Playlist wurde inzwischen geändert. Bitte prüfe die Liste.")

    # -- Favoriten --------------------------------------------------------------------------

    def favorites(self):
        return {"items": self.library.items(
            TRACKS + " JOIN favorites fav ON fav.owner=ora_owner() AND fav.track_id=t.id ORDER BY fav.added_at DESC, t.id")}

    def set_favorite(self, tid, value):
        with self.lock, self.store.db() as db:
            if value:
                self._known(db, [tid])
                db.execute("INSERT OR IGNORE INTO favorites VALUES (?,?,ora_owner())", (tid, now()))
            else:
                if not TRACK_ID.fullmatch(tid or ""):
                    raise Problem(422, "INVALID_TRACK", "Mindestens ein Titel ist ungültig.")
                db.execute("DELETE FROM favorites WHERE owner=ora_owner() AND track_id=?", (tid,))
        return {"track_id": tid, "favorite": bool(value)}

    # -- Playlists --------------------------------------------------------------------------

    def list(self):
        with self.store.db() as db:
            rows = db.execute(SUMMARY + " ORDER BY fold(p.name), p.created_at, p.id").fetchall()
        return {"items": [self._present(r) for r in rows]}

    def create(self, name, track_ids=()):
        name = clean_name(name)
        with self.lock, self.store.db() as db:
            if db.execute("SELECT COUNT(*) FROM playlists WHERE owner=ora_owner()").fetchone()[0] >= MAX_PLAYLISTS:
                raise Problem(422, "TOO_MANY_PLAYLISTS", f"Es sind höchstens {MAX_PLAYLISTS} Playlists möglich.")
            ids = self._known(db, track_ids)
            pid, stamp = "p_" + secrets.token_hex(8), now()
            db.execute("INSERT INTO playlists VALUES (?,?,?,?,ora_owner())", (pid, name, stamp, stamp))
            self._store_entries(db, pid, ids)
            return self._summary(db, pid)

    def get(self, pid):
        # Zeitstempel und Positionen müssen denselben Stand der Playlist beschreiben.
        with self.lock, self.store.db() as db:
            self._require(db, pid)
            summary = self._summary(db, pid)
            tracks = self.library.items(
                TRACKS.replace("SELECT t.*", "SELECT e.position AS position, t.*", 1)
                + " JOIN playlist_tracks e ON e.track_id=t.id WHERE e.playlist_id=? ORDER BY e.position", (pid,))
        return {"playlist": summary, "tracks": tracks}

    def rename(self, pid, name, *, expected_updated_at=None):
        name = clean_name(name)
        with self.lock, self.store.db() as db:
            self._require(db, pid, expected_updated_at)
            db.execute("UPDATE playlists SET name=?, updated_at=? WHERE id=?", (name, now(), pid))
            return self._summary(db, pid)

    def delete(self, pid):
        with self.lock, self.store.db() as db:
            self._require(db, pid)
            db.execute("DELETE FROM playlist_tracks WHERE playlist_id=?", (pid,))
            db.execute("DELETE FROM playlists WHERE id=?", (pid,))

    def add(self, pid, track_ids, *, expected_updated_at=None):
        with self.lock, self.store.db() as db:
            self._require(db, pid, expected_updated_at)
            ids = self._known(db, track_ids)
            self._store_entries(db, pid, self._entries(db, pid) + ids)
            return self._summary(db, pid)

    def update_visible(self, pid, name, remove, add):
        """Eine Änderung auf Basis der für den Client sichtbaren Titel atomar übernehmen."""
        with self.lock, self.store.db() as db:
            # Auch ein paralleler Bibliotheksscan darf die sichtbaren Positionen nicht verschieben.
            db.execute("BEGIN IMMEDIATE")
            self._require(db, pid)
            if name and name.strip():
                db.execute("UPDATE playlists SET name=?, updated_at=? WHERE id=?", (clean_name(name), now(), pid))
            if not (remove or add):
                return
            entries = self._entries(db, pid)
            if remove:
                visible = [r[0] for r in db.execute(
                    "SELECT e.position FROM playlist_tracks e JOIN tracks t ON t.id=e.track_id "
                    "WHERE e.playlist_id=? ORDER BY e.position", (pid,))]
                if any(i < 0 or i >= len(visible) for i in remove):
                    raise Problem(404, "INVALID_POSITION", "Diese Position gibt es in der Playlist nicht.")
                positions = {visible[i] for i in remove}
                entries = [tid for i, tid in enumerate(entries) if i not in positions]
            self._store_entries(db, pid, entries + self._known(db, add))

    def remove(self, pid, position, *, expected_updated_at=None):
        with self.lock, self.store.db() as db:
            self._require(db, pid, expected_updated_at)
            entries = self._entries(db, pid)
            if not 0 <= position < len(entries):
                raise missing()
            del entries[position]
            self._store_entries(db, pid, entries)
            return self._summary(db, pid)

    def move(self, pid, source, target, *, expected_updated_at=None):
        with self.lock, self.store.db() as db:
            self._require(db, pid, expected_updated_at)
            entries = self._entries(db, pid)
            if not (0 <= source < len(entries) and 0 <= target < len(entries)):
                raise Problem(422, "INVALID_POSITION", "Die Position liegt außerhalb der Playlist.")
            entries.insert(target, entries.pop(source))
            self._store_entries(db, pid, entries)
            return self._summary(db, pid)
