import hashlib
import hmac
import json
import os
import secrets
import sqlite3
import time
from contextlib import contextmanager, closing
from datetime import datetime, timezone
from pathlib import Path
from threading import Lock


class Problem(Exception):
    def __init__(self, status, code, detail, headers=None):
        super().__init__(detail)
        self.status, self.code, self.detail = status, code, detail
        self.headers = headers or {}


def unauthorized():
    return Problem(401, "UNAUTHORIZED", "Anmeldung erforderlich", {"WWW-Authenticate": "Bearer"})


def now():
    return datetime.now(timezone.utc).isoformat()


def missing():
    return Problem(404, "NOT_FOUND", "Eintrag nicht gefunden. Bitte aktualisiere die Bibliothek.")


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
                CREATE VIEW IF NOT EXISTS albums AS SELECT album_id AS id, album AS title,
                    album_artist AS artist, MIN(year) AS year, COUNT(*) AS track_count,
                    SUM(duration_ms) AS duration_ms, MAX(artwork) AS artwork
                    FROM tracks GROUP BY album_id;
            """)
            for key, value in (("scan_interval", int(os.getenv("ORA_SCAN_INTERVAL", "120"))),
                               ("server_volume", 70)):
                db.execute("INSERT OR IGNORE INTO settings VALUES (?,?)", (key, json.dumps(value)))
            self.admin = os.getenv("ORA_ADMIN_USER") or "admin"
            row = db.execute("SELECT * FROM users WHERE name=?", (self.admin,)).fetchone()
            password = os.getenv("ORA_ADMIN_PASSWORD")
            if secret_file := os.getenv("ORA_ADMIN_PASSWORD_FILE"):
                password = Path(secret_file).read_text().rstrip("\r\n")
            if password == "bitte-aendern" or (not row and not password):
                raise RuntimeError("Setze ein eigenes ORA_ADMIN_PASSWORD oder ORA_ADMIN_PASSWORD_FILE.")
            if password and (not row or not hmac.compare_digest(row["hash"], password_hash(password, row["salt"]))):
                salt = secrets.token_bytes(16)
                db.execute("INSERT OR REPLACE INTO users VALUES (?,?,?)",
                           (self.admin, salt, password_hash(password, salt)))
                db.execute("DELETE FROM tokens WHERE name=?", (self.admin,))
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
            db.create_function("fold", 1, lambda s: s.casefold() if s else "")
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

    def authenticate(self, request):
        scheme, _, token = request.headers.get("authorization", "").partition(" ")
        if scheme.lower() == "bearer" and token:
            with self.db() as db:
                row = db.execute("SELECT name FROM tokens WHERE hash=?", (digest(token),)).fetchone()
                if row and row[0] == self.admin:
                    return row[0]
        raise unauthorized()

    def login(self, host, username, password):
        with self.login_lock, self.db() as db:
            t = time.monotonic()
            self.failures = {ip: entry for ip, entry in self.failures.items() if entry[1] > t}
            count, expiry = self.failures.get(host, (0, t + 60))
            if count >= 5:
                raise Problem(429, "RATE_LIMITED", "Zu viele Fehlversuche. Warte 60 Sekunden.",
                              {"Retry-After": str(max(1, int(expiry - t + 1)))})
            row = db.execute("SELECT * FROM users WHERE name=?", (self.admin,)).fetchone()
            good = hmac.compare_digest(row["hash"], password_hash(password, row["salt"]))
            if not good or username != self.admin:
                self.failures[host] = (count + 1, t + 60)
                raise Problem(401, "BAD_CREDENTIALS", "Benutzername oder Passwort falsch.")
            self.failures.pop(host, None)
            token = secrets.token_urlsafe(32)
            db.execute("INSERT INTO tokens VALUES (?,?)", (digest(token), username))
            return {"token": token, "username": username}

    def sig(self, album_id):
        return hmac.digest(self.secret, album_id.encode(), "sha256").hex()[:32]
