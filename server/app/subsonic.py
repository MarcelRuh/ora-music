"""Subsonic-/OpenSubsonic-Schnittstelle unter /rest – damit iPhone-Apps (z. B. Amperfy mit CarPlay),
Desktop- und andere Subsonic-Clients ORA als Server nutzen können.

Anmeldung: Benutzername des ORA-Admins plus eigenes Subsonic-Passwort (wird in der Weboberfläche angezeigt).
Das ORA-Passwort selbst ist nur als Hash gespeichert und kann für das Subsonic-Token-Verfahren
(md5(passwort + salt)) nicht verwendet werden – deshalb ein getrenntes, jederzeit neu erzeugbares Passwort.
"""
import hashlib
import hmac
import json
import os
import secrets
import subprocess
import threading
import unicodedata
from datetime import datetime, timezone
from urllib.parse import parse_qs
from xml.sax.saxutils import quoteattr

from fastapi import Request
from fastapi.responses import FileResponse, Response
from starlette.concurrency import run_in_threadpool

from .core import Problem, digest, now
from .library import MIME, TRACKS
from .loudness import REFERENCE
from .playlists import SUMMARY, TRACK_ID, clean_name
from .streaming import needs_transcode, snap_bitrate, source_info, stream_response, transcode_response

API_VERSION = "1.16.1"
ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"
ARTICLES = "The El La Los Las Le Les"
COVER_SIZES = (128, 256, 512, 1024)
BODY_LIMIT = 1024 * 1024
EXTENSIONS = [{"name": "formPost", "versions": [1]}, {"name": "transcodeOffset", "versions": [1]}]

SONGS = (TRACKS.replace("SELECT t.*", "SELECT t.*, (SELECT added_at FROM favorites f2 WHERE f2.track_id=t.id) "
                        "AS starred_at, pl.count AS play_count, pl.last_played AS played_at, "
                        "l.album_lufs AS album_lufs, l.album_peak AS album_peak", 1)
         .replace("LEFT JOIN loudness", "LEFT JOIN plays pl ON pl.track_id=t.id LEFT JOIN loudness", 1))
SONG_ORDER = " ORDER BY t.disc_no, t.track_no, fold(t.title), t.id"
ALBUMS = """SELECT t.album_id AS id, MAX(t.album) AS name, MAX(t.album_artist) AS artist, MIN(t.year) AS year,
    COUNT(*) AS song_count, SUM(t.duration_ms) AS duration_ms, MAX(t.artwork) AS artwork,
    MAX(CAST(substr(t.stamp, 1, instr(t.stamp, '/') - 1) AS INTEGER)) AS mtime_ns,
    (SELECT added_at FROM stars s WHERE s.id=t.album_id) AS starred_at,
    SUM(COALESCE(pl.count, 0)) AS play_count, MAX(pl.last_played) AS played_at
    FROM tracks t LEFT JOIN plays pl ON pl.track_id=t.id"""
ARTIST_ROWS = """SELECT album_artist AS name, COUNT(DISTINCT album_id) AS album_count,
    MAX(artwork IS NOT NULL) AS has_art FROM tracks GROUP BY album_artist"""


class SubsonicError(Exception):
    def __init__(self, code, message):
        super().__init__(message)
        self.code, self.message = code, message


def artist_id(name):
    return "ar_" + digest(name or "")[:32]


def iso_ms(ms):
    return datetime.fromtimestamp(ms / 1000, timezone.utc).isoformat()


def stamp_parts(stamp):
    """stamp = "mtime_ns/size[/…]" → (Änderungszeit als ISO-Text, Größe in Bytes)."""
    try:
        mtime, size = stamp.split("/")[:2]
        return datetime.fromtimestamp(int(mtime) / 1e9, timezone.utc).isoformat(), int(size)
    except (AttributeError, ValueError):
        return None, None


def sort_name(name):
    words = (name or "").split(" ", 1)
    if len(words) == 2 and words[0].casefold() in {a.casefold() for a in ARTICLES.split()}:
        return words[1]
    return name or ""


def index_letter(name):
    base = unicodedata.normalize("NFKD", sort_name(name).strip()[:1]).upper()[:1]
    return base if "A" <= base <= "Z" else "#"


def make_password():
    return "-".join("".join(secrets.choice(ALPHABET) for _ in range(5)) for _ in range(4))


# -- Antwortformat ---------------------------------------------------------------------------

def _clean(text):
    return "".join(c for c in str(text) if c in "\t\n\r" or ord(c) >= 32)


def _scalar(value):
    if isinstance(value, bool):
        return "true" if value else "false"
    return _clean(value)


def _xml(name, data):
    attrs, children, text = [], [], None
    for key, value in data.items():
        if value is None:
            continue
        if key == "value":
            text = value
        elif isinstance(value, dict):
            children.append(_xml(key, value))
        elif isinstance(value, list):
            for item in value:
                if isinstance(item, dict):
                    children.append(_xml(key, item))
                elif item is not None:
                    children.append(f"<{key}>{_esc(_scalar(item))}</{key}>")
        else:
            attrs.append(f" {key}={quoteattr(_scalar(value))}")
    inner = "".join(children) + (_esc(_scalar(text)) if text is not None else "")
    return f"<{name}{''.join(attrs)}>{inner}</{name}>" if inner else f"<{name}{''.join(attrs)}/>"


def _esc(text):
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")


def _json(value):
    """Wie Navidrome: leere Werte und leere Listen weglassen."""
    if isinstance(value, dict):
        return {k: _json(v) for k, v in value.items() if v is not None and v != []}
    if isinstance(value, list):
        return [_json(v) for v in value if v is not None]
    return value


def render(body, fmt, server_version, failed=False):
    envelope = {"status": "failed" if failed else "ok", "version": API_VERSION, "type": "ora-music",
                "serverVersion": server_version, "openSubsonic": True, **body}
    headers = {"Cache-Control": "no-store", "X-Content-Type-Options": "nosniff"}
    if fmt in ("json", "jsonp"):
        return Response(json.dumps({"subsonic-response": _json(envelope)}, ensure_ascii=False),
                        media_type="application/json", headers=headers)
    xml = _xml("subsonic-response", {"xmlns": "http://subsonic.org/restapi", **envelope})
    return Response('<?xml version="1.0" encoding="UTF-8"?>\n' + xml, media_type="text/xml; charset=utf-8",
                    headers=headers)


# -- Parameter -------------------------------------------------------------------------------

def first(params, key, default=None):
    values = params.get(key)
    return values[0] if values else default


def number(params, key, default=None, low=None, high=None):
    value = first(params, key)
    if value in (None, ""):
        return default
    try:
        result = int(float(value))
    except ValueError:
        raise SubsonicError(0, f"Ungültiger Wert für {key}.") from None
    if low is not None:
        result = max(low, result)
    if high is not None:
        result = min(high, result)
    return result


def required(params, key):
    value = first(params, key)
    if value in (None, ""):
        raise SubsonicError(10, f"Der Parameter „{key}“ fehlt.")
    return value


def flag(params, key, default=False):
    value = first(params, key)
    return default if value is None else value.strip().lower() in ("true", "1", "yes")


class Subsonic:
    def __init__(self, state, server_version):
        self.state = state
        self.version = server_version
        self.available = os.getenv("ORA_SUBSONIC", "on").strip().lower() not in ("0", "off", "false", "no", "aus")
        self.lock = threading.Lock()
        self.handlers = {name[3:]: getattr(self, name) for name in dir(self) if name.startswith("do_")}
        self._config = None

    @property
    def store(self):
        return self.state.store

    @property
    def library(self):
        return self.state.library

    # -- Einstellungen (Admin-API) -----------------------------------------------------------

    def config(self):
        with self.lock:
            if self._config is None:
                cfg = self.store.get("subsonic") or {}
                if not cfg.get("password"):
                    cfg = {"enabled": bool(cfg.get("enabled")), "password": make_password()}
                    self.store.put("subsonic", cfg)
                self._config = cfg
            return dict(self._config)

    def update(self, enabled=None, new_password=False):
        current = self.config()
        if enabled and not self.available:
            raise Problem(409, "SUBSONIC_UNAVAILABLE",
                          "Die Subsonic-Schnittstelle ist auf dem Server abgeschaltet (ORA_SUBSONIC=off).")
        if enabled is not None:
            current["enabled"] = bool(enabled)
        if new_password:
            current["password"] = make_password()
        with self.lock:
            self.store.put("subsonic", current)
            self._config = current
        return self.describe()

    def describe(self):
        cfg = self.config()
        return {"available": self.available, "enabled": self.available and cfg["enabled"],
                "username": self.store.admin, "password": cfg["password"], "path": "/rest"}

    # -- Anfrage annehmen ----------------------------------------------------------------------

    async def endpoint(self, method: str, request: Request):
        params = {}
        for key, value in request.query_params.multi_items():
            params.setdefault(key, []).append(value)
        fmt = (first(params, "f") or "xml").lower()
        try:
            if request.method == "POST" and "application/x-www-form-urlencoded" in \
                    request.headers.get("content-type", ""):
                body, size = [], 0
                async for chunk in request.stream():
                    size += len(chunk)
                    if size > BODY_LIMIT:
                        raise SubsonicError(0, "Die Anfrage ist zu groß.")
                    body.append(chunk)
                for key, values in parse_qs(b"".join(body).decode("utf-8", "replace"),
                                            keep_blank_values=True).items():
                    params.setdefault(key, []).extend(values)
                fmt = (first(params, "f") or "xml").lower()
            name = method[:-5] if method.endswith(".view") else method
            if name == "getOpenSubsonicExtensions":
                return render({"openSubsonicExtensions": EXTENSIONS}, fmt, self.version)
            client = request.client.host if request.client else ""
            await run_in_threadpool(self.authenticate, params, client)
            handler = self.handlers.get(name)
            if not handler:
                raise SubsonicError(0, f"Die Funktion „{name[:60]}“ wird von ORA nicht unterstützt.")
            result = await run_in_threadpool(handler, params, request)
            if isinstance(result, Response):
                return result
            return render(result or {}, fmt, self.version)
        except SubsonicError as exc:
            return render({"error": {"code": exc.code, "message": exc.message}}, fmt, self.version, failed=True)
        except Problem as exc:
            code = 70 if exc.status == 404 else 10 if exc.status == 422 else 0
            return render({"error": {"code": code, "message": exc.detail}}, fmt, self.version, failed=True)

    def authenticate(self, params, client):
        if not self.available:
            raise SubsonicError(50, "Die Subsonic-Schnittstelle ist auf diesem Server abgeschaltet.")
        cfg = self.config()
        if not cfg["enabled"]:
            raise SubsonicError(50, "Die Subsonic-Schnittstelle ist ausgeschaltet. "
                                    "Schalte sie in den ORA-Einstellungen unter „iPhone & Subsonic“ ein.")
        if first(params, "apiKey"):
            if first(params, "u"):
                raise SubsonicError(43, "Bitte nur eine Anmeldeart verwenden.")
            raise SubsonicError(42, "Anmeldung per API-Schlüssel wird nicht unterstützt. "
                                    "Nutze Benutzername und Passwort.")
        user = required(params, "u")
        token, salt, password = first(params, "t"), first(params, "s"), first(params, "p")
        if not (token and salt) and password is None:
            raise SubsonicError(10, "Benutzername und Passwort (oder Token und Salt) fehlen.")
        with self.store.login_lock:
            try:
                count = self.store.throttle(client)
            except Problem as exc:
                raise SubsonicError(40, exc.detail) from None
            secret = cfg["password"].encode()
            if token and salt:
                expected = hashlib.md5(secret + salt.encode(), usedforsecurity=False).hexdigest()
                good = hmac.compare_digest(expected.encode(), token.strip().lower().encode())
            else:
                if password.startswith("enc:"):
                    try:
                        password = bytes.fromhex(password[4:]).decode("utf-8")
                    except ValueError:
                        password = ""
                good = hmac.compare_digest(secret, password.encode())
            good = hmac.compare_digest(user.encode(), self.store.admin.encode()) and good
            if not good:
                self.store.failed(client, count)
                raise SubsonicError(40, "Benutzername oder Passwort falsch.")
            self.store.failures.pop(client, None)

    # -- Bausteine -----------------------------------------------------------------------------

    def rows(self, query, args=()):
        with self.store.db() as db:
            return [dict(r) for r in db.execute(query, args).fetchall()]

    def song(self, r):
        created, size = stamp_parts(r["stamp"])
        ms = r["duration_ms"] or 0
        item = dict(id=r["id"], parent=r["album_id"], isDir=False, title=r["title"], album=r["album"],
                    artist=r["artist"], track=r["track_no"], discNumber=r["disc_no"], year=r["year"],
                    coverArt=r["album_id"] if r["album_art"] else None, size=size,
                    contentType=MIME.get(r["format"], "application/octet-stream"), suffix=r["format"],
                    duration=round(ms / 1000), bitRate=round(size * 8 / ms) if size and ms else None,
                    path=r["path"], isVideo=False, created=created, albumId=r["album_id"],
                    artistId=artist_id(r["artist"]), type="music", mediaType="song",
                    starred=r.get("starred_at"), playCount=r.get("play_count") or 0, played=r.get("played_at"))
        if r.get("loudness_lufs") is not None:
            gain = {"trackGain": round(REFERENCE - r["loudness_lufs"], 2),
                    "trackPeak": round(r["loudness_peak"], 6) if r.get("loudness_peak") else None}
            if r.get("album_lufs") is not None:
                gain["albumGain"] = round(REFERENCE - r["album_lufs"], 2)
                gain["albumPeak"] = round(r["album_peak"], 6) if r.get("album_peak") else None
            item["replayGain"] = gain
        return item

    def songs(self, where="", args=(), order=SONG_ORDER):
        return [self.song(r) for r in self.rows(SONGS + where + order, args)]

    def album(self, r):
        created = iso_ms(r["mtime_ns"] / 1e6) if r.get("mtime_ns") else None
        return dict(id=r["id"], parent=artist_id(r["artist"]), isDir=True, title=r["name"], name=r["name"],
                    album=r["name"], artist=r["artist"], artistId=artist_id(r["artist"]),
                    coverArt=r["id"] if r["artwork"] else None, songCount=r["song_count"],
                    duration=round((r["duration_ms"] or 0) / 1000), created=created, year=r["year"],
                    starred=r.get("starred_at"), playCount=r.get("play_count") or 0, played=r.get("played_at"))

    def albums(self, where="", args=(), tail=" ORDER BY fold(name), id"):
        return [self.album(r) for r in self.rows(ALBUMS + where + " GROUP BY t.album_id" + tail, args)]

    def artist_name(self, aid):
        if not (aid or "").startswith("ar_"):
            return None
        with self.store.db() as db:
            for (name,) in db.execute("SELECT DISTINCT album_artist FROM tracks UNION SELECT DISTINCT artist FROM tracks"):
                if artist_id(name) == aid:
                    return name
        return None

    def starred_artists(self):
        return {r["id"]: r for r in self.rows("SELECT * FROM stars WHERE kind='artist'")}

    def artist_list(self):
        stars = self.starred_artists()
        result = []
        for r in self.rows(ARTIST_ROWS):
            aid = artist_id(r["name"])
            result.append(dict(id=aid, name=r["name"] or "", albumCount=r["album_count"],
                               coverArt=aid if r["has_art"] else None,
                               starred=stars.get(aid, {}).get("added_at")))
        result.sort(key=lambda a: (sort_name(a["name"]).casefold(), a["name"]))
        return result

    def indexed(self, artists, keys=("id", "name", "albumCount", "coverArt", "starred")):
        groups = {}
        for artist in artists:
            groups.setdefault(index_letter(artist["name"]), []).append({k: artist.get(k) for k in keys})
        order = sorted(groups, key=lambda letter: (letter == "#", letter))
        return [{"name": letter, "artist": groups[letter]} for letter in order]

    def playlist_summary(self, r):
        return dict(id=r["id"], name=r["name"], comment="", owner=self.store.admin, public=False,
                    songCount=r["track_count"], duration=round((r["duration_ms"] or 0) / 1000),
                    created=r["created_at"], changed=r["updated_at"], coverArt=r["cover_album"])

    def playlist(self, pid):
        rows = self.rows(SUMMARY + " WHERE p.id=?", (pid,))
        if not rows:
            raise SubsonicError(70, "Die Playlist wurde nicht gefunden.")
        entries = self.songs(" JOIN playlist_tracks e ON e.track_id=t.id WHERE e.playlist_id=?", (pid,),
                             " ORDER BY e.position")
        return {"playlist": {**self.playlist_summary(rows[0]), "entry": entries}}

    # -- System --------------------------------------------------------------------------------

    def do_ping(self, params, request):
        return {}

    def do_getLicense(self, params, request):
        return {"license": {"valid": True}}

    def do_getMusicFolders(self, params, request):
        return {"musicFolders": {"musicFolder": [{"id": 1, "name": "Musik"}]}}

    def do_getUser(self, params, request):
        return {"user": self.user()}

    def do_getUsers(self, params, request):
        return {"users": {"user": [self.user()]}}

    def user(self):
        roles = dict(scrobblingEnabled=True, adminRole=True, settingsRole=True, downloadRole=True,
                     uploadRole=False, playlistRole=True, coverArtRole=True, commentRole=False,
                     podcastRole=False, streamRole=True, jukeboxRole=False, shareRole=False,
                     videoConversionRole=False)
        return {"username": self.store.admin, **roles, "folder": [1]}

    def do_getScanStatus(self, params, request):
        status = self.library.status()
        return {"scanStatus": {"scanning": status["scanning"], "count": status["total_tracks"]}}

    def do_startScan(self, params, request):
        scan = getattr(self.state, "scan", None) or self.library.scan
        threading.Thread(target=scan, daemon=True, name="ora-subsonic-scan").start()
        status = self.library.status()
        return {"scanStatus": {"scanning": True, "count": status["total_tracks"]}}

    # -- Bibliothek ----------------------------------------------------------------------------

    def do_getIndexes(self, params, request):
        changed = self.store.get("library_changed") or self.store.get("last_scan")
        modified = int(datetime.fromisoformat(changed).timestamp() * 1000) if changed else 0
        return {"indexes": {"ignoredArticles": ARTICLES, "lastModified": modified,
                            "index": self.indexed(self.artist_list(), ("id", "name", "starred"))}}

    def do_getArtists(self, params, request):
        return {"artists": {"ignoredArticles": ARTICLES, "index": self.indexed(self.artist_list())}}

    def artist_albums(self, name):
        albums = self.albums(" WHERE t.album_id IN (SELECT album_id FROM tracks WHERE album_artist=?)", (name,),
                             " ORDER BY year, fold(name), id")
        if not albums:
            albums = self.albums(" WHERE t.album_id IN (SELECT album_id FROM tracks WHERE artist=?)", (name,),
                                 " ORDER BY year, fold(name), id")
        return albums

    def do_getArtist(self, params, request):
        aid = required(params, "id")
        name = self.artist_name(aid)
        if name is None:
            raise SubsonicError(70, "Interpret nicht gefunden.")
        albums = self.artist_albums(name)
        star = self.starred_artists().get(aid, {})
        return {"artist": {"id": aid, "name": name, "albumCount": len(albums),
                           "coverArt": aid if any(a["coverArt"] for a in albums) else None,
                           "starred": star.get("added_at"), "album": albums}}

    def do_getMusicDirectory(self, params, request):
        did = required(params, "id")
        if did.startswith("a_"):
            album = self.albums(" WHERE t.album_id=?", (did,))
            if not album:
                raise SubsonicError(70, "Album nicht gefunden.")
            a = album[0]
            return {"directory": {"id": did, "name": a["name"], "parent": a["parent"], "starred": a["starred"],
                                  "playCount": a["playCount"], "child": self.songs(" WHERE t.album_id=?", (did,))}}
        name = self.artist_name(did)
        if name is None:
            raise SubsonicError(70, "Ordner nicht gefunden.")
        star = self.starred_artists().get(did, {})
        return {"directory": {"id": did, "name": name, "parent": "1", "starred": star.get("added_at"),
                              "child": self.artist_albums(name)}}

    def do_getAlbum(self, params, request):
        aid = required(params, "id")
        album = self.albums(" WHERE t.album_id=?", (aid,))
        if not album:
            raise SubsonicError(70, "Album nicht gefunden.")
        return {"album": {**album[0], "song": self.songs(" WHERE t.album_id=?", (aid,))}}

    def do_getSong(self, params, request):
        tid = required(params, "id")
        songs = self.songs(" WHERE t.id=?", (tid,))
        if not songs:
            raise SubsonicError(70, "Titel nicht gefunden.")
        return {"song": songs[0]}

    def album_list(self, params):
        kind = required(params, "type")
        size = number(params, "size", 10, 1, 500)
        offset = number(params, "offset", 0, 0)
        page = " LIMIT ? OFFSET ?"
        tails = {
            "random": " ORDER BY random()",
            "newest": " ORDER BY mtime_ns DESC, id",
            "frequent": " HAVING play_count > 0 ORDER BY play_count DESC, id",
            "highest": " HAVING play_count > 0 ORDER BY play_count DESC, id",
            "recent": " HAVING played_at IS NOT NULL ORDER BY played_at DESC, id",
            "alphabeticalByName": " ORDER BY fold(name), id",
            "alphabeticalByArtist": " ORDER BY fold(artist), fold(name), id",
            "starred": " HAVING starred_at IS NOT NULL ORDER BY starred_at DESC, id",
        }
        if kind == "byYear":
            start, end = number(params, "fromYear"), number(params, "toYear")
            if start is None or end is None:
                raise SubsonicError(10, "Für „byYear“ fehlen fromYear oder toYear.")
            low, high = sorted((start, end))
            direction = "DESC" if start > end else "ASC"
            return self.albums("", (low, high, size, offset),
                               f" HAVING year BETWEEN ? AND ? ORDER BY year {direction}, fold(name), id" + page)
        if kind == "byGenre":
            required(params, "genre")
            return []                                     # ORA kennt (noch) keine Genres
        if kind not in tails:
            raise SubsonicError(0, f"Unbekannte Albumliste „{kind[:40]}“.")
        return self.albums("", (size, offset), tails[kind] + page)

    def do_getAlbumList(self, params, request):
        return {"albumList": {"album": self.album_list(params)}}

    def do_getAlbumList2(self, params, request):
        return {"albumList2": {"album": self.album_list(params)}}

    def do_getRandomSongs(self, params, request):
        size = number(params, "size", 10, 1, 500)
        if first(params, "genre"):
            return {"randomSongs": {"song": []}}
        where, args = [], []
        if (start := number(params, "fromYear")) is not None:
            where.append("t.year >= ?")
            args.append(start)
        if (end := number(params, "toYear")) is not None:
            where.append("t.year <= ?")
            args.append(end)
        clause = (" WHERE " + " AND ".join(where)) if where else ""
        return {"randomSongs": {"song": self.songs(clause, (*args, size), " ORDER BY random() LIMIT ?")}}

    def do_getGenres(self, params, request):
        return {"genres": {"genre": []}}

    def do_getSongsByGenre(self, params, request):
        required(params, "genre")
        return {"songsByGenre": {"song": []}}

    def search(self, params):
        words = [w for w in (first(params, "query") or "").replace('"', " ").replace("*", " ").casefold().split()]
        counts = {}
        for kind in ("artist", "album", "song"):
            counts[kind] = (number(params, kind + "Count", 20, 0, 2000), number(params, kind + "Offset", 0, 0))

        def where(columns):
            if not words:
                return "", []
            text = " || ' ' || ".join(f"fold({c})" for c in columns)
            return " WHERE " + " AND ".join(f"instr({text}, ?) > 0" for _ in words), list(words)

        artists = []
        if counts["artist"][0]:
            artists = [a for a in self.artist_list() if all(w in (a["name"] or "").casefold() for w in words)]
            artists = artists[counts["artist"][1]:counts["artist"][1] + counts["artist"][0]]
        albums = []
        if counts["album"][0]:
            clause, args = where(("t.album", "t.album_artist"))
            albums = self.albums(clause, (*args, *counts["album"]), " ORDER BY fold(name), id LIMIT ? OFFSET ?")
        songs = []
        if counts["song"][0]:
            clause, args = where(("t.title", "t.artist", "t.album"))
            songs = self.songs(clause, (*args, *counts["song"]),
                               " ORDER BY fold(t.artist), fold(t.album), t.disc_no, t.track_no, t.id LIMIT ? OFFSET ?")
        return artists, albums, songs

    def do_search2(self, params, request):
        artists, albums, songs = self.search(params)
        return {"searchResult2": {"artist": [{"id": a["id"], "name": a["name"], "starred": a["starred"]}
                                             for a in artists], "album": albums, "song": songs}}

    def do_search3(self, params, request):
        artists, albums, songs = self.search(params)
        return {"searchResult3": {"artist": artists, "album": albums, "song": songs}}

    def do_search(self, params, request):
        raise SubsonicError(0, "Die alte Suche wird nicht unterstützt. Nutze search3.")

    # -- Favoriten -----------------------------------------------------------------------------

    def starred(self):
        stars = self.starred_artists()
        artists = [a for a in self.artist_list() if a["id"] in stars]
        known = {a["id"] for a in artists}
        artists += [dict(id=aid, name=s["name"] or "", albumCount=0, starred=s["added_at"])
                    for aid, s in stars.items() if aid not in known and self.artist_name(aid)]
        albums = self.albums("", (), " HAVING starred_at IS NOT NULL ORDER BY starred_at DESC, id")
        songs = self.songs(" JOIN favorites fav ON fav.track_id=t.id", (), " ORDER BY fav.added_at DESC, t.id")
        return artists, albums, songs

    def do_getStarred(self, params, request):
        artists, albums, songs = self.starred()
        return {"starred": {"artist": [{"id": a["id"], "name": a["name"], "starred": a["starred"]} for a in artists],
                            "album": albums, "song": songs}}

    def do_getStarred2(self, params, request):
        artists, albums, songs = self.starred()
        return {"starred2": {"artist": artists, "album": albums, "song": songs}}

    def set_star(self, params, value):
        ids = params.get("id", []) + params.get("albumId", []) + params.get("artistId", [])
        if not ids:
            raise SubsonicError(10, "Es fehlt eine id, albumId oder artistId.")
        for item in ids:
            if item.startswith("t_"):
                self.state.playlists.set_favorite(item, value)
            elif item.startswith("a_") or item.startswith("ar_"):
                kind = "album" if item.startswith("a_") else "artist"
                name = None
                if kind == "artist":
                    name = self.artist_name(item)
                    if name is None and value:
                        raise SubsonicError(70, "Interpret nicht gefunden.")
                elif value and not self.rows("SELECT 1 FROM tracks WHERE album_id=? LIMIT 1", (item,)):
                    raise SubsonicError(70, "Album nicht gefunden.")
                with self.store.db() as db:
                    if value:
                        db.execute("INSERT OR IGNORE INTO stars VALUES (?,?,?,?)", (item, kind, name, now()))
                    else:
                        db.execute("DELETE FROM stars WHERE id=?", (item,))
            else:
                raise SubsonicError(70, "Eintrag nicht gefunden.")
        return {}

    def do_star(self, params, request):
        return self.set_star(params, True)

    def do_unstar(self, params, request):
        return self.set_star(params, False)

    def do_setRating(self, params, request):
        required(params, "id")
        return {}                                          # Bewertungen gibt es in ORA nicht

    # -- Playlists -----------------------------------------------------------------------------

    def do_getPlaylists(self, params, request):
        rows = self.rows(SUMMARY + " ORDER BY fold(p.name), p.created_at, p.id")
        return {"playlists": {"playlist": [self.playlist_summary(r) for r in rows]}}

    def do_getPlaylist(self, params, request):
        return self.playlist(required(params, "id"))

    def do_createPlaylist(self, params, request):
        lists = self.state.playlists
        ids = params.get("songId", [])
        pid = first(params, "playlistId")
        if pid:
            name = first(params, "name")
            with lists.lock, self.store.db() as db:
                lists._require(db, pid)
                entries = lists._known(db, ids)
                if name:
                    db.execute("UPDATE playlists SET name=? WHERE id=?", (clean_name(name), pid))
                lists._store_entries(db, pid, entries)
        else:
            pid = lists.create(required(params, "name"), ids)["id"]
        return self.playlist(pid)

    def do_updatePlaylist(self, params, request):
        lists = self.state.playlists
        pid = required(params, "playlistId")
        if (name := first(params, "name")) is not None and name.strip():
            lists.rename(pid, name)
        remove = params.get("songIndexToRemove", [])
        if remove:
            visible = [t["position"] for t in lists.get(pid)["tracks"]]
            positions = set()
            for value in remove:
                try:
                    positions.add(visible[int(value)])
                except (ValueError, IndexError):
                    raise SubsonicError(70, "Diese Position gibt es in der Playlist nicht.") from None
            for position in sorted(positions, reverse=True):
                lists.remove(pid, position)
        if add := params.get("songIdToAdd", []):
            lists.add(pid, add)
        if not (name or remove or add):
            lists.get(pid)
        return {}

    def do_deletePlaylist(self, params, request):
        self.state.playlists.delete(required(params, "id"))
        return {}

    # -- Wiedergabe ----------------------------------------------------------------------------

    def do_scrobble(self, params, request):
        ids = params.get("id", [])
        if not ids:
            raise SubsonicError(10, "Der Parameter „id“ fehlt.")
        if not flag(params, "submission", True):
            return {}
        times = params.get("time", [])
        with self.store.db() as db:
            for i, tid in enumerate(ids):
                if not TRACK_ID.fullmatch(tid) or not db.execute("SELECT 1 FROM tracks WHERE id=?", (tid,)).fetchone():
                    continue
                try:
                    played = iso_ms(int(times[i])) if i < len(times) else now()
                except (ValueError, OverflowError, OSError):
                    played = now()
                db.execute("INSERT INTO plays VALUES (?,1,?) ON CONFLICT(track_id) DO UPDATE SET "
                           "count=count+1, last_played=excluded.last_played", (tid, played))
        return {}

    def do_getNowPlaying(self, params, request):
        return {"nowPlaying": {"entry": []}}

    def do_getPlayQueue(self, params, request):
        saved = self.store.get("subsonic_queue")
        if not saved:
            return {}
        songs = {s["id"]: s for s in self.songs(" WHERE t.id IN (SELECT value FROM json_each(?))",
                                                (json.dumps(saved["ids"]),), "")}
        return {"playQueue": {"current": saved.get("current"), "position": saved.get("position", 0),
                              "username": self.store.admin, "changed": saved.get("changed"),
                              "changedBy": saved.get("changedBy", ""),
                              "entry": [songs[i] for i in saved["ids"] if i in songs]}}

    def do_savePlayQueue(self, params, request):
        ids = [i for i in params.get("id", []) if TRACK_ID.fullmatch(i)][:5000]
        if not ids:
            self.store.put("subsonic_queue", None)
            return {}
        current = first(params, "current")
        self.store.put("subsonic_queue", {"ids": ids, "current": current if current in ids else ids[0],
                                          "position": number(params, "position", 0, 0),
                                          "changed": now(), "changedBy": (first(params, "c") or "")[:80]})
        return {}

    def do_stream(self, params, request):
        tid = required(params, "id")
        info = source_info(self.library, tid)
        if not info:
            raise SubsonicError(70, "Titel nicht gefunden.")
        fmt = (first(params, "format") or "").strip().lower()
        kbps = number(params, "maxBitRate", 0, 0, 320)
        offset = number(params, "timeOffset", 0, 0)
        if fmt != "raw" and (kbps or (fmt and fmt != info["format"]) or offset):
            target = snap_bitrate(kbps or 192)
            if offset or fmt not in ("", "mp3") or needs_transcode(info, target):
                return transcode_response(self.library, tid, request, target, offset)
        return stream_response(self.library, tid, request)

    def do_download(self, params, request):
        tid = required(params, "id")
        if not tid.startswith("t_"):
            raise SubsonicError(70, "Nur einzelne Titel können heruntergeladen werden.")
        return stream_response(self.library, tid, request)

    def do_getCoverArt(self, params, request):
        cid = required(params, "id")
        album = self.cover_album(cid)
        with self.store.db() as db:
            row = db.execute("SELECT artwork FROM albums WHERE id=?", (album,)).fetchone() if album else None
        if not row or not row[0] or not (path := self.store.covers / row[0]).is_file():
            raise SubsonicError(70, "Kein Cover vorhanden.")
        size = number(params, "size", 0, 0)
        if size and size <= COVER_SIZES[-1]:
            path = self.sized_cover(path, next(s for s in COVER_SIZES if s >= size)) or path
        return FileResponse(path, headers={"Cache-Control": "private, max-age=86400"})

    def do_getAvatar(self, params, request):
        raise SubsonicError(70, "Kein Profilbild vorhanden.")

    def cover_album(self, cid):
        if cid.startswith("a_"):
            return cid
        if cid.startswith("t_"):
            rows = self.rows("SELECT album_id FROM tracks WHERE id=?", (cid,))
            return rows[0]["album_id"] if rows else None
        if cid.startswith("p_"):
            rows = self.rows(SUMMARY + " WHERE p.id=?", (cid,))
            return rows[0]["cover_album"] if rows else None
        if cid.startswith("ar_") and (name := self.artist_name(cid)) is not None:
            rows = self.rows("SELECT t.album_id FROM tracks t JOIN albums a ON a.id=t.album_id WHERE "
                             "a.artwork IS NOT NULL AND (t.album_artist=? OR t.artist=?) "
                             "ORDER BY t.album_artist=? DESC, a.year DESC LIMIT 1", (name, name, name))
            return rows[0]["album_id"] if rows else None
        return None

    def sized_cover(self, path, size):
        """Verkleinertes Cover (zwischengespeichert); bei Fehlern das Original."""
        folder = self.store.covers / "sized"
        target = folder / f"{path.stem}-{size}.jpg"
        if target.is_file():
            return target
        try:
            folder.mkdir(exist_ok=True)
            tmp = folder / f".{secrets.token_hex(6)}.jpg"
            subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-y", "-i", str(path), "-vf",
                            f"scale='min({size},iw)':'min({size},ih)':force_original_aspect_ratio=decrease",
                            "-frames:v", "1", "-q:v", "3", str(tmp)],
                           check=True, timeout=30, stdin=subprocess.DEVNULL,
                           stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            tmp.replace(target)
            return target
        except (OSError, subprocess.SubprocessError):
            try:
                tmp.unlink(missing_ok=True)
            except (OSError, UnboundLocalError):
                pass
            return None

    # -- Nicht vorhandene Funktionen: leere, gültige Antworten ---------------------------------

    def do_getBookmarks(self, params, request):
        return {"bookmarks": {"bookmark": []}}

    def do_getLyrics(self, params, request):
        return {"lyrics": {}}

    def do_getLyricsBySongId(self, params, request):
        return {"lyricsList": {"structuredLyrics": []}}

    def do_getArtistInfo(self, params, request):
        return {"artistInfo": {}}

    def do_getArtistInfo2(self, params, request):
        return {"artistInfo2": {}}

    def do_getAlbumInfo(self, params, request):
        return {"albumInfo": {}}

    def do_getAlbumInfo2(self, params, request):
        return {"albumInfo": {}}

    def do_getSimilarSongs(self, params, request):
        return {"similarSongs": {"song": []}}

    def do_getSimilarSongs2(self, params, request):
        return {"similarSongs2": {"song": []}}

    def do_getTopSongs(self, params, request):
        return {"topSongs": {"song": []}}

    def do_getInternetRadioStations(self, params, request):
        return {"internetRadioStations": {"internetRadioStation": []}}

    def do_getPodcasts(self, params, request):
        return {"podcasts": {"channel": []}}

    def do_getNewestPodcasts(self, params, request):
        return {"newestPodcasts": {"episode": []}}

    def do_getShares(self, params, request):
        return {"shares": {"share": []}}

    def do_getVideos(self, params, request):
        return {"videos": {"video": []}}

    def do_getChatMessages(self, params, request):
        return {"chatMessages": {"chatMessage": []}}


def install(app, state, server_version):
    """Subsonic-Routen am App-Objekt anmelden (außerhalb von /api, eigene Anmeldung)."""
    subsonic = Subsonic(state, server_version)
    app.add_api_route("/rest/{method}", subsonic.endpoint, methods=["GET", "POST", "HEAD"],
                      include_in_schema=False)
    return subsonic
