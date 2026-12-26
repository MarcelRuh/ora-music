from contextvars import ContextVar
import hashlib
import hmac
import json
import os
import secrets
import sqlite3
import time
import unicodedata
from contextlib import contextmanager, closing
from datetime import datetime, timezone
from pathlib import Path
from threading import Lock

# Pro Request gesetzt, auch in den synchronen FastAPI-Handlern. Hintergrunddienste
# und die bisherige Subsonic-Anbindung verwenden das ursprüngliche Profil.
principal = ContextVar("principal", default=None)


def owner():
    current = principal.get()
    return current[1] if current else ""


COOKIE = "ora_session"
WEB_SESSION_DAYS = 90
# Auch alte App-Sitzungen ohne kind und created_at bleiben gültig.
VALID_SESSION = ("(kind IS NOT 'web' OR "
                 f"COALESCE(julianday(created_at) > julianday('now', '-{WEB_SESSION_DAYS} days'), 0))")


class Problem(Exception):
    def __init__(self, status, code, detail, headers=None):
        super().__init__(detail)
        self.status, self.code, self.detail = status, code, detail
        self.headers = headers or {}


def unauthorized():
    return Problem(401, "UNAUTHORIZED", "Anmeldung erforderlich", {"WWW-Authenticate": "Bearer"})


def now():
    return datetime.now(timezone.utc).isoformat(timespec="microseconds")


def missing():
    return Problem(404, "NOT_FOUND", "Eintrag nicht gefunden. Bitte aktualisiere die Bibliothek.")


def search_key(value):
    """Großschreibung und Akzente bei der Suche ignorieren, Sortierung unverändert lassen."""
    folded = (value or "").casefold()
    if folded.isascii():
        return folded
    return "".join(ch for ch in unicodedata.normalize("NFD", folded) if not unicodedata.combining(ch))


def contains_words(value, terms):
    # Wer ausdrücklich „Änn“ eingibt, erwartet „Änne“, aber nicht „Unbenannt“.
    text = unicodedata.normalize("NFC", (value or "").casefold())
    plain = None
    for word in unicodedata.normalize("NFC", terms).split():
        if word in text:
            continue
        if search_key(word) != word:
            return False
        if plain is None:
            plain = search_key(text)
        if word not in plain:
            return False
    return True


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


def password_hash(password, salt):
    return hashlib.scrypt(password.encode(), salt=salt, n=16384, r=8, p=1)


class Store:
    def __init__(self):
        self.data = Path(os.getenv("ORA_DATA_DIR", "/data")).resolve()
        self.music = Path(os.getenv("ORA_MUSIC_DIR", "/music")).resolve()
        self.data.mkdir(parents=True, exist_ok=True)
        self.covers = self.data / "covers"
        self.covers.mkdir(exist_ok=True)
        self.file = self.data / "ora-music.db"
        self.file.touch(mode=0o600, exist_ok=True)
        with self.db() as db:
            db.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS users (name TEXT PRIMARY KEY, salt BLOB, hash BLOB);
                CREATE TABLE IF NOT EXISTS tokens (hash TEXT PRIMARY KEY, name TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS private_state (key TEXT PRIMARY KEY, value TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS tracks (
                    id TEXT PRIMARY KEY, path TEXT UNIQUE, stamp TEXT, title TEXT, artist TEXT,
                    album TEXT, album_artist TEXT, album_id TEXT, track_no INTEGER, disc_no INTEGER,
                    year INTEGER, duration_ms INTEGER, format TEXT, artwork TEXT
                );
                CREATE INDEX IF NOT EXISTS tracks_by_album ON tracks(album_id, disc_no, track_no);
                CREATE INDEX IF NOT EXISTS tracks_with_artwork ON tracks(album_id, artwork)
                    WHERE artwork IS NOT NULL;
                CREATE INDEX IF NOT EXISTS tracks_by_artwork ON tracks(artwork) WHERE artwork IS NOT NULL;
                CREATE VIEW IF NOT EXISTS albums AS SELECT album_id AS id, album AS title,
                    album_artist AS artist, MIN(year) AS year, COUNT(*) AS track_count,
                    SUM(duration_ms) AS duration_ms, MAX(artwork) AS artwork
                    FROM tracks GROUP BY album_id;
                -- Favoriten und Playlists verweisen auf Titel-IDs. Fehlt eine Datei vorübergehend,
                -- bleibt der Eintrag erhalten und erscheint wieder, sobald sie zurück ist.
                CREATE TABLE IF NOT EXISTS favorites (track_id TEXT PRIMARY KEY, added_at TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS playlists (
                    id TEXT PRIMARY KEY, name TEXT NOT NULL, created_at TEXT NOT NULL, updated_at TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS playlist_tracks (
                    playlist_id TEXT NOT NULL, position INTEGER NOT NULL, track_id TEXT NOT NULL,
                    PRIMARY KEY (playlist_id, position)
                );
                -- Lautheit je Titel (aus ReplayGain-Tags oder eigener Messung). Gilt nur, solange
                -- stamp zum Titel passt; ändert sich die Datei, wird neu gemessen.
                CREATE TABLE IF NOT EXISTS loudness (
                    id TEXT PRIMARY KEY, stamp TEXT NOT NULL, lufs REAL, peak REAL,
                    album_lufs REAL, album_peak REAL, source TEXT NOT NULL
                );
                -- Für Subsonic-Apps: Sterne für Alben/Interpreten und Wiedergabezähler.
                CREATE TABLE IF NOT EXISTS stars (
                    id TEXT PRIMARY KEY, kind TEXT NOT NULL, name TEXT, added_at TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS plays (
                    track_id TEXT PRIMARY KEY, count INTEGER NOT NULL, last_played TEXT
                );
            """)
            db.executescript("""
                CREATE TABLE IF NOT EXISTS listeners (
                    name TEXT PRIMARY KEY, salt BLOB NOT NULL, hash BLOB NOT NULL,
                    enabled INTEGER NOT NULL DEFAULT 1
                );
                CREATE TABLE IF NOT EXISTS history (
                    owner TEXT NOT NULL, track_id TEXT NOT NULL, played TEXT NOT NULL, duration_ms INTEGER
                );
                CREATE INDEX IF NOT EXISTS history_by_date ON history(owner,played);
                CREATE INDEX IF NOT EXISTS history_by_track ON history(owner,track_id);
                CREATE TABLE IF NOT EXISTS handoff (owner TEXT PRIMARY KEY, state TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS edits (id TEXT PRIMARY KEY, fields TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS scan_errors (path TEXT PRIMARY KEY);
                CREATE TABLE IF NOT EXISTS mixes (
                    id TEXT PRIMARY KEY, owner TEXT NOT NULL, name TEXT NOT NULL, rule TEXT NOT NULL
                );
            """)
            db.execute("BEGIN IMMEDIATE")
            if "owner" not in {r[1] for r in db.execute("PRAGMA table_info(favorites)")}:
                db.execute("ALTER TABLE favorites RENAME TO previous_favorites")
                db.execute("CREATE TABLE favorites (track_id TEXT, added_at TEXT NOT NULL, "
                           "owner TEXT NOT NULL DEFAULT '', PRIMARY KEY(owner,track_id))")
                db.execute("INSERT INTO favorites SELECT track_id,added_at,'' FROM previous_favorites")
                db.execute("DROP TABLE previous_favorites")
            if "owner" not in {r[1] for r in db.execute("PRAGMA table_info(playlists)")}:
                db.execute("ALTER TABLE playlists ADD COLUMN owner TEXT NOT NULL DEFAULT ''")
            columns = {r[1] for r in db.execute("PRAGMA table_info(tracks)")}
            if "genre" not in columns:
                db.execute("ALTER TABLE tracks ADD COLUMN genre TEXT")
            if "added_at" not in columns:
                db.execute("ALTER TABLE tracks ADD COLUMN added_at TEXT")
            for key, value in (("scan_interval", int(os.getenv("ORA_SCAN_INTERVAL", "120"))),
                               ("server_volume", 70), ("normalize", True)):
                db.execute("INSERT OR IGNORE INTO settings VALUES (?,?)", (key, json.dumps(value)))
            columns = {r["name"] for r in db.execute("PRAGMA table_info(tokens)")}
            for column in ("id", "kind", "device_name", "created_at", "last_used"):
                if column not in columns:
                    db.execute(f"ALTER TABLE tokens ADD COLUMN {column} TEXT")
            db.execute("UPDATE tokens SET id=lower(hex(randomblob(8))) WHERE id IS NULL")
            self.admin = os.getenv("ORA_ADMIN_USER") or "admin"
            if db.execute("SELECT 1 FROM listeners WHERE name=?", (self.admin,)).fetchone():
                raise RuntimeError("Dieser Admin-Name ist bereits als Hörer vergeben.")
            row = db.execute("SELECT * FROM users WHERE name=?", (self.admin,)).fetchone()
            password = os.getenv("ORA_ADMIN_PASSWORD")
            if secret_file := os.getenv("ORA_ADMIN_PASSWORD_FILE"):
                password = Path(secret_file).read_text().rstrip("\r\n")
            if password == "bitte-aendern" or (not row and not password):
                raise RuntimeError("Setze ein eigenes ORA_ADMIN_PASSWORD oder ORA_ADMIN_PASSWORD_FILE.")
            if password:
                # Das Passwort aus der Umgebung gilt nur, wenn es neu ist. Ein in der Weboberfläche
                # geändertes Passwort bleibt so über Neustarts erhalten.
                seen = db.execute("SELECT value FROM private_state WHERE key='admin_env'").fetchone()
                seen = json.loads(seen[0]) if seen else None
                unchanged = seen and hmac.compare_digest(
                    bytes.fromhex(seen["hash"]), password_hash(password, bytes.fromhex(seen["salt"])))
                if not row or not unchanged:
                    if not row or not hmac.compare_digest(row["hash"], password_hash(password, row["salt"])):
                        if not password.strip() or not 8 <= len(password) <= 4096:
                            raise RuntimeError("ORA_ADMIN_PASSWORD muss 8 bis 4096 Zeichen lang sein "
                                               "und darf nicht nur aus Leerzeichen bestehen.")
                        self._set_password(db, password)
                    salt = secrets.token_bytes(16)
                    db.execute("INSERT OR REPLACE INTO private_state VALUES ('admin_env',?)", (json.dumps(
                        dict(salt=salt.hex(), hash=password_hash(password, salt).hex())),))
        keyfile = self.data / "cover.key"
        try:
            fd = os.open(keyfile, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        except FileExistsError:
            pass
        else:
            with os.fdopen(fd, "wb") as out:
                out.write(secrets.token_bytes(32))
        self.secret = keyfile.read_bytes()
        if len(self.secret) != 32:
            raise RuntimeError("Ungültige Cover-Schlüsseldatei im Datenordner.")
        self.failures = {}
        self.login_lock = Lock()

    @contextmanager
    def db(self):
        with closing(sqlite3.connect(self.file, timeout=30)) as db:
            db.row_factory = sqlite3.Row
            current = owner()
            db.create_function("ora_owner", 0, lambda: current, deterministic=True)
            db.create_function("fold", 1, lambda s: s.casefold() if s else "")
            db.create_function("search_key", 1, search_key, deterministic=True)
            db.create_function("contains_words", 2, contains_words, deterministic=True)
            with db:
                yield db

    def get(self, key, default=None):
        with self.db() as db:
            row = db.execute("SELECT value FROM private_state WHERE key=?", (key,)).fetchone()
            return json.loads(row[0]) if row else default

    def put(self, key, value):
        with self.db() as db:
            db.execute("INSERT OR REPLACE INTO private_state VALUES (?,?)", (key, json.dumps(value)))

    def settings(self, changes=None):
        with self.db() as db:
            for k, v in (changes or {}).items():
                db.execute("INSERT OR REPLACE INTO settings VALUES (?,?)", (k, json.dumps(v)))
            return {k: json.loads(v) for k, v in db.execute("SELECT * FROM settings")}

    @property
    def user(self):
        return principal.get()[0] if principal.get() else self.admin

    def _set_password(self, db, password, keep=None):
        salt = secrets.token_bytes(16)
        if owner():
            db.execute("UPDATE listeners SET salt=?,hash=? WHERE name=? AND enabled=1",
                       (salt, password_hash(password, salt), self.user))
        else:
            db.execute("INSERT OR REPLACE INTO users VALUES (?,?,?)", (self.admin, salt, password_hash(password, salt)))
        db.execute("DELETE FROM tokens WHERE name=? AND hash IS NOT ?", (self.user, keep))

    def authenticate(self, request):
        scheme, _, token = request.headers.get("authorization", "").partition(" ")
        if not (scheme.lower() == "bearer" and token):
            token = request.cookies.get(COOKIE)
            if not token:
                raise unauthorized()
            # Browser-Sitzung: ändernde Anfragen brauchen den eigenen Header (Schutz vor CSRF).
            if request.method not in ("GET", "HEAD") and request.headers.get("x-ora-web") != "1":
                raise Problem(403, "CSRF_CHECK_FAILED", "Lade die Weboberfläche neu und versuche es erneut.")
        hashed = digest(token)
        with self.db() as db:
            row = db.execute("SELECT name, last_used FROM tokens WHERE hash=? AND " + VALID_SESSION,
                             (hashed,)).fetchone()
            if not row or (row[0] != self.admin and not db.execute(
                    "SELECT 1 FROM listeners WHERE name=? AND enabled=1", (row[0],)).fetchone()):
                raise unauthorized()
            stamp = datetime.now(timezone.utc)
            try:
                stale = not row[1] or (stamp - datetime.fromisoformat(row[1])).total_seconds() > 60
            except (ValueError, TypeError):
                stale = True
            if stale:
                db.execute("UPDATE tokens SET last_used=? WHERE hash=?", (stamp.isoformat(), hashed))
        request.state.token_hash = hashed
        return row[0]

    def throttle(self, host):
        """Höchstens 5 Fehlversuche je Adresse und Minute (Anmeldung und Subsonic gemeinsam)."""
        t = time.monotonic()
        self.failures = {ip: entry for ip, entry in self.failures.items() if entry[1] > t}
        count, expiry = self.failures.get(host, (0, t + 60))
        if count >= 5:
            raise Problem(429, "RATE_LIMITED", "Zu viele Fehlversuche. Warte 60 Sekunden.",
                          {"Retry-After": str(max(1, int(expiry - t + 1)))})
        return count

    def failed(self, host, count):
        self.failures[host] = (count + 1, time.monotonic() + 60)

    def check_password(self, db, host, password, username=None):
        count = self.throttle(host)
        name = username if username is not None else self.user
        row = None
        if name != self.admin:
            row = db.execute("SELECT * FROM listeners WHERE name=? AND enabled=1", (name,)).fetchone()
        # Auch für unbekannte Konten denselben Passwortvergleich ausführen.
        if not row:
            row = db.execute("SELECT * FROM users WHERE name=?", (self.admin,)).fetchone()
        good = hmac.compare_digest(row["hash"], password_hash(password, row["salt"]))
        if not good or row["name"] != name:
            self.failed(host, count)
            if username is None:
                raise Problem(403, "BAD_PASSWORD", "Das aktuelle Passwort stimmt nicht.")
            raise Problem(401, "BAD_CREDENTIALS", "Benutzername oder Passwort falsch.")
        self.failures.pop(host, None)

    def login(self, host, username, password, device_name=None, kind="app"):
        with self.login_lock, self.db() as db:
            self.check_password(db, host, password, username)
            db.execute("DELETE FROM tokens WHERE NOT " + VALID_SESSION)
            token = secrets.token_urlsafe(32)
            stamp = now()
            name = " ".join((device_name or "").split())[:80] or None
            db.execute("INSERT INTO tokens (hash, name, id, kind, device_name, created_at, last_used) "
                       "VALUES (?,?,?,?,?,?,?)",
                       (digest(token), username, secrets.token_hex(8), kind, name, stamp, stamp))
            return {"token": token, "username": username}

    def change_password(self, host, current, new, keep):
        with self.login_lock, self.db() as db:
            self.check_password(db, host, current)
            self._set_password(db, new, keep)

    def sessions(self, current):
        with self.db() as db:
            rows = db.execute("SELECT * FROM tokens WHERE name=? AND " + VALID_SESSION +
                              " ORDER BY last_used DESC", (self.user,)).fetchall()
        return {"items": [dict(id=r["id"], kind=r["kind"] or "app", device_name=r["device_name"],
                               created_at=r["created_at"], last_used=r["last_used"], current=r["hash"] == current)
                          for r in rows]}

    def revoke(self, session_id=None, keep=None):
        with self.db() as db:
            if session_id is None:
                db.execute("DELETE FROM tokens WHERE name=? AND hash IS NOT ?", (self.user, keep))
                return True
            return db.execute("DELETE FROM tokens WHERE name=? AND id=?", (self.user, session_id)).rowcount > 0

    def revoke_hash(self, hashed):
        with self.db() as db:
            db.execute("DELETE FROM tokens WHERE hash=?", (hashed,))

    def sig(self, cover_id):
        return hmac.digest(self.secret, cover_id.encode(), "sha256").hex()[:32]
