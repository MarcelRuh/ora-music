"""YouTube-Downloads (Einzelvideos und Playlists) in den Musikordner über yt-dlp."""
import importlib.util
import logging
import os
import queue
import re
import secrets
import shutil
import subprocess
import sys
import threading
import time
from urllib.parse import parse_qs, urlsplit

from .core import Problem, missing, now

log = logging.getLogger("uvicorn.error")

HOSTS = {"youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be"}
VIDEO_ID = re.compile(r"[A-Za-z0-9_-]{11}")
LIST_ID = re.compile(r"[A-Za-z0-9_-]{2,64}")
FORMATS = {
    "original": ["-f", "bestaudio/best", "-x", "--audio-format", "best"],
    "m4a": ["-f", "bestaudio[ext=m4a]/bestaudio/best", "-x", "--audio-format", "m4a"],
    "mp3": ["-f", "bestaudio/best", "-x", "--audio-format", "mp3", "--audio-quality", "0"],
}
BAD_CHARS = re.compile(r'[\x00-\x1f\x7f<>:"\\|?*]')
MAX_PENDING = 50
KEEP_FINISHED = 30
SQUARE = "ThumbnailsConvertor+ffmpeg_o:-c:v mjpeg -qmin 1 -qscale:v 2 -vf crop=\"'min(iw,ih)':'min(iw,ih)'\""


def check_url(raw):
    """Gibt (normalisierte URL, ist_playlist_möglich) zurück – nur YouTube-Video-/Playlist-Adressen."""
    url = (raw or "").strip()
    if not url or len(url) > 2048 or any(c.isspace() or ord(c) < 32 for c in url):
        raise Problem(422, "INVALID_URL", "Gib eine YouTube-Adresse an.")
    if "://" not in url:
        url = "https://" + url
    try:
        parts = urlsplit(url)
        host = (parts.hostname or "").lower()
        port = parts.port
    except ValueError:
        raise Problem(422, "INVALID_URL", "Die Adresse ist ungültig.") from None
    if parts.scheme not in ("http", "https") or host not in HOSTS or port not in (None, 80, 443) or parts.username:
        raise Problem(422, "UNSUPPORTED_URL", "Nur Adressen von youtube.com, music.youtube.com und youtu.be.")
    query = parse_qs(parts.query)
    video = (query.get("v") or [""])[0]
    plist = (query.get("list") or [""])[0]
    path = parts.path.rstrip("/")
    if host == "youtu.be":
        video = path.lstrip("/")
    elif m := re.fullmatch(r"/(?:shorts|live|embed)/([^/]+)", path):
        video = m[1]
    elif path not in ("/watch", "/playlist"):
        raise Problem(422, "UNSUPPORTED_URL", "Gib die Adresse eines Videos oder einer Playlist an.")
    if video and not VIDEO_ID.fullmatch(video):
        raise Problem(422, "INVALID_URL", "Die Video-ID in der Adresse ist ungültig.")
    if plist and not LIST_ID.fullmatch(plist):
        raise Problem(422, "INVALID_URL", "Die Playlist-ID in der Adresse ist ungültig.")
    if path == "/playlist" and not plist or not video and not plist:
        raise Problem(422, "INVALID_URL", "In der Adresse fehlt das Video bzw. die Playlist.")
    if not video:
        return f"https://www.youtube.com/playlist?list={plist}", "only"
    clean = f"https://www.youtube.com/watch?v={video}"
    if plist:
        return clean + f"&list={plist}", "optional"
    return clean, "no"


def check_folder(raw):
    """Relativer Zielordner unter /music; Teile werden für SMB/Windows bereinigt."""
    text = (raw or "").replace("\\", "/").strip().strip("/")
    if not text:
        return ""
    parts = []
    for part in text.split("/"):
        part = BAD_CHARS.sub("_", part).strip().rstrip(".")
        if not part or part in (".", "..") or part.startswith("."):
            raise Problem(422, "INVALID_FOLDER", "Der Ordnername ist ungültig.")
        if len(part) > 120:
            raise Problem(422, "INVALID_FOLDER", "Ein Ordnername darf höchstens 120 Zeichen lang sein.")
        parts.append(part)
    if len(parts) > 8:
        raise Problem(422, "INVALID_FOLDER", "Höchstens 8 Ordnerebenen.")
    return "/".join(parts)


def umask_from_env():
    """Musikdateien sollen für SMB/andere Nutzer lesbar sein (Server selbst läuft mit umask 077)."""
    try:
        value = int(os.environ.get("ORA_DOWNLOAD_UMASK", "022"), 8)
    except ValueError:
        value = 0o022
    return value & 0o077


DOWNLOAD_UMASK = umask_from_env()


def available():
    return importlib.util.find_spec("yt_dlp") is not None


def version():
    try:
        from yt_dlp.version import __version__
        return __version__
    except ImportError:
        return None


def number(text):
    try:
        return float(text)
    except (TypeError, ValueError):
        return None


class Downloads:
    def __init__(self, store, rescan):
        self.store = store
        self.rescan = rescan
        self.lock = threading.Lock()
        self.jobs = {}
        self.pending = queue.Queue()
        self.proc = None
        self.closed = False
        self.temp = store.data / "tmp" / "downloads"
        shutil.rmtree(self.temp, ignore_errors=True)
        self.worker = threading.Thread(target=self.run, name="downloads", daemon=True)
        self.worker.start()

    # ---- Abfragen -------------------------------------------------------
    def writable(self):
        music = self.store.music
        return music.is_dir() and os.access(music, os.W_OK | os.X_OK)

    def folders(self, limit=500, depth=3):
        root = self.store.music
        result = []
        if not root.is_dir():
            return result

        def walk(path, rel, level):
            try:
                entries = sorted(os.scandir(path), key=lambda e: (e.name.casefold(), e.name))
            except OSError:
                return
            for entry in entries:
                if len(result) >= limit:
                    return
                if entry.name.startswith(".") or not entry.is_dir(follow_symlinks=False):
                    continue
                child = f"{rel}/{entry.name}" if rel else entry.name
                result.append(child)
                if level < depth:
                    walk(entry.path, child, level + 1)

        walk(root, "", 1)
        return result

    def status(self):
        with self.lock:
            jobs = [dict(j) for j in reversed(self.jobs.values())]
        for job in jobs:
            job.pop("args", None)
        return {"available": available(), "version": version(), "writable": self.writable(),
                "music_dir": str(self.store.music), "folders": self.folders(), "jobs": jobs}

    # ---- Aufträge -------------------------------------------------------
    def add(self, url, folder="", fmt="original", playlist=None, subfolder=True):
        if not available():
            raise Problem(503, "DOWNLOADER_MISSING", "yt-dlp ist im Server nicht installiert.")
        if not self.writable():
            raise Problem(409, "MUSIC_DIR_READONLY",
                          "Der Musikordner ist nicht beschreibbar. Entferne „:ro“ beim /music-Volume und gib UID 1000 "
                          "Schreibrechte (oder ORA_MUSIC_CHOWN=true), dann neu starten.")
        if fmt not in FORMATS:
            raise Problem(422, "INVALID_FORMAT", "Unbekanntes Format.")
        url, kind = check_url(url)
        folder = check_folder(folder)
        if kind == "only":
            playlist = True
        elif kind == "no":
            playlist = False
        else:
            playlist = bool(playlist)
        target = self.store.music / folder if folder else self.store.music
        resolved = target.resolve()
        if not resolved.is_relative_to(self.store.music) or (target.exists() and not target.is_dir()):
            raise Problem(422, "INVALID_FOLDER", "Der Zielordner liegt außerhalb des Musikordners.")
        with self.lock:
            if self.closed:
                raise Problem(503, "SHUTTING_DOWN", "Der Server wird gerade beendet.")
            if sum(j["status"] in ("queued", "running") for j in self.jobs.values()) >= MAX_PENDING:
                raise Problem(429, "TOO_MANY_DOWNLOADS", "Es warten schon zu viele Downloads.")
            job = {"id": "d_" + secrets.token_hex(6), "url": url, "folder": folder, "format": fmt,
                   "playlist": playlist, "subfolder": bool(subfolder) and playlist, "status": "queued",
                   "title": None, "playlist_title": None, "progress": 0.0, "item": 0, "items": 1 if not playlist else 0,
                   "files": 0, "skipped": 0, "last_file": None, "error": None, "created_at": now(), "finished_at": None}
            self.jobs[job["id"]] = job
            self.trim()
        self.pending.put(job["id"])
        return {k: v for k, v in job.items()}

    def trim(self):
        finished = [k for k, j in self.jobs.items() if j["status"] not in ("queued", "running", "canceling")]
        for key in finished[:-KEEP_FINISHED] if len(finished) > KEEP_FINISHED else []:
            del self.jobs[key]

    def cancel(self, jid):
        with self.lock:
            job = self.jobs.get(jid)
            if not job:
                raise missing()
            if job["status"] == "queued":
                job.update(status="canceled", finished_at=now())
            elif job["status"] == "running":
                job["status"] = "canceling"
                if self.proc and self.proc.poll() is None:
                    self.proc.terminate()
            elif job["status"] != "canceling":
                del self.jobs[jid]
                return None
            return dict(job)

    def clear(self):
        with self.lock:
            for key in [k for k, j in self.jobs.items() if j["status"] not in ("queued", "running", "canceling")]:
                del self.jobs[key]

    def close(self):
        with self.lock:
            self.closed = True
            if self.proc and self.proc.poll() is None:
                self.proc.terminate()
        self.pending.put(None)
        self.worker.join(timeout=15)

    # ---- Ausführung -----------------------------------------------------
    def command(self, job, temp):
        escape = lambda text: text.replace("%", "%%")
        out = escape(job["folder"]) + "/" if job["folder"] else ""
        if job["playlist"]:
            if job["subfolder"]:
                out += "%(playlist_title,playlist_id)s/"
            out += "%(playlist_index)s - %(title)s.%(ext)s"
        else:
            out += "%(title)s.%(ext)s"
        cmd = [sys.executable, "-m", "yt_dlp", "--ignore-config", "--no-colors", "--newline", "--progress",
               "--windows-filenames", "--trim-filenames", "180", "--no-overwrites", "--no-post-overwrites",
               "--ignore-errors", "--no-mtime", "--match-filter", "!is_live",
               "--cache-dir", str(self.store.data / "cache" / "yt-dlp"),
               "-P", f"home:{self.store.music}", "-P", f"temp:{temp}", "-o", out,
               *FORMATS[job["format"]],
               "--embed-metadata", "--embed-thumbnail", "--convert-thumbnails", "jpg", "--ppa", SQUARE,
               "--print", "before_dl:ORAI %(playlist_index|0)s/%(n_entries|0)s|%(playlist_title|)s|%(title)s",
               "--print", "after_move:ORAF %(filepath)s",
               "--progress-template",
               "download:ORAP %(progress.downloaded_bytes)s %(progress.total_bytes)s %(progress.total_bytes_estimate)s"]
        if job["playlist"]:
            cmd += ["--yes-playlist", "--parse-metadata", "playlist_title:%(album)s",
                    "--parse-metadata", "playlist_index:%(track_number)s"]
        else:
            cmd += ["--no-playlist"]
        return cmd + ["--", job["url"]]

    def update(self, job, **values):
        with self.lock:
            job.update(values)

    def run(self):
        while True:
            jid = self.pending.get()
            if jid is None:
                return
            with self.lock:
                job = self.jobs.get(jid)
                if self.closed or not job or job["status"] != "queued":
                    continue
                job["status"] = "running"
            scanned = False
            try:
                scanned = self.execute(job)
            except Exception as exc:  # noqa: BLE001 – Worker darf nie sterben
                log.exception("Download fehlgeschlagen")
                self.update(job, status="failed", error=str(exc)[:300] or "Unbekannter Fehler")
            finally:
                with self.lock:
                    # Abbruch nach Freigabe des Jobs, aber noch vor dem Prozessstart.
                    if job["status"] == "canceling" or (self.closed and job["status"] == "running"):
                        job["status"] = "canceled"
                    job["finished_at"] = now()
                    self.proc = None
                if not scanned:
                    try:
                        self.rescan()
                    except Exception:  # noqa: BLE001
                        log.exception("Scan nach Download fehlgeschlagen")

    def execute(self, job):
        temp = self.temp / job["id"]
        temp.mkdir(parents=True, exist_ok=True)
        bindir = os.path.dirname(sys.executable)
        env = dict(os.environ, PATH=bindir + os.pathsep + os.environ.get("PATH", "/usr/bin:/bin"),
                   PYTHONUNBUFFERED="1", PYTHONIOENCODING="utf-8")
        try:
            with self.lock:
                if self.closed or job["status"] != "running":
                    return
                self.proc = subprocess.Popen(self.command(job, temp), stdin=subprocess.DEVNULL,
                                             stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=env,
                                             cwd=temp, text=True, encoding="utf-8", errors="replace", bufsize=1,
                                             umask=DOWNLOAD_UMASK)
                proc = self.proc
            # Popen schließt die Ausgabe auch bei Abbruch und wartet auf den Prozess.
            with proc:
                try:
                    errors = self.read_progress(job, proc.stdout)
                except Exception:
                    proc.kill()
                    raise
            code = proc.returncode
        finally:
            shutil.rmtree(temp, ignore_errors=True)
        # Erst die Bibliothek aktualisieren, dann den Auftrag abschliessen: Wer
        # "fertig" sieht, findet die neuen Titel sofort in der Bibliothek.
        scanned = bool(job["files"])
        scan_failed = False
        if scanned:
            try:
                scan_failed = self.rescan() is None
            except Exception:  # noqa: BLE001
                scan_failed = True
                log.exception("Scan nach Download fehlgeschlagen")
        with self.lock:
            if job["status"] == "canceling":
                job["status"] = "canceled"
            elif code == 0 or job["files"] or job["skipped"]:
                job["status"] = "done"
                job["progress"] = 1.0
                if errors:
                    job["error"] = f"{len(errors)} Titel übersprungen: {short(errors[-1])}"
            else:
                job["status"] = "failed"
                job["error"] = short(errors[-1]) if errors else f"yt-dlp beendet mit Code {code}."
            if scan_failed:
                notice = "Dateien gespeichert. Bitte die Bibliothek in der Verwaltung erneut einlesen."
                job["error"] = " ".join(filter(None, (job.get("error"), notice)))
        return scanned

    def read_progress(self, job, output):
        errors, last_scan = [], time.monotonic()
        item_done = 0.0
        for line in output:
            line = line.rstrip("\n")
            if line.startswith("ORAP "):
                done, total, estimate = (number(x) for x in (line.split() + ["", "", ""])[1:4])
                size = total or estimate
                if done is not None and size:
                    item_done = min(done / size, 1.0)
                    self.progress(job, item_done)
            elif line.startswith("ORAI "):
                head, _, rest = line[5:].partition("|")
                ptitle, _, title = rest.partition("|")
                index, _, count = head.partition("/")
                index, count = int(number(index) or 0), int(number(count) or 0)
                item_done = 0.0
                values = {"title": title or None, "item": index or 1}
                if job["playlist"]:
                    values["playlist_title"] = ptitle or None
                    values["items"] = count or job["items"]
                self.update(job, **values)
                self.progress(job, 0.0)
            elif line.startswith("ORAF "):
                path = line[5:]
                try:
                    rel = os.path.relpath(path, self.store.music)
                except ValueError:
                    rel = os.path.basename(path)
                with self.lock:
                    job["files"] += 1
                    job["last_file"] = rel
                if job["playlist"] and time.monotonic() - last_scan > 30:
                    last_scan = time.monotonic()
                    threading.Thread(target=self.quiet_rescan, daemon=True).start()
            elif "has already been downloaded" in line or "already been recorded" in line:
                with self.lock:
                    job["skipped"] += 1
            elif line.startswith("ERROR:"):
                errors.append(line[6:].strip())
        return errors

    def progress(self, job, fraction):
        with self.lock:
            items = max(job["items"] or 1, 1)
            item = max(job["item"] or 1, 1)
            job["progress"] = round(min(((item - 1) + fraction) / items, 0.999), 4)

    def quiet_rescan(self):
        try:
            self.rescan()
        except Exception:  # noqa: BLE001
            log.exception("Zwischenscan fehlgeschlagen")


def short(message):
    message = re.sub(r"^\[[^\]]+\]\s*[\w-]*:?\s*", "", message)
    lower = message.lower()
    if "private video" in lower:
        return "Video ist privat."
    if "sign in to confirm your age" in lower or "age-restricted" in lower:
        return "Video ist altersbeschränkt."
    if "video unavailable" in lower or "not available" in lower:
        return "Video ist nicht verfügbar."
    if "sign in to confirm you" in lower and "bot" in lower:
        return "YouTube blockiert den Server gerade (Bot-Prüfung). Später erneut versuchen."
    return message[:300]
