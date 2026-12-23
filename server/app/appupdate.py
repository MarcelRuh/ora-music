"""Android-App-Updates: Der Server liefert die aktuelle APK aus (Ordner ORA_APK_DIR).

Erwartet werden ``ora-music.apk`` und ``release.json`` mit ``version_code``,
``version_name`` und ``sha256``. Passt die Prüfsumme nicht zur Datei, gilt die
APK als nicht vorhanden – eine kaputte oder fremde Datei wird nie angeboten.
"""
import hashlib
import json
import logging
import os
import re
from pathlib import Path
from threading import Lock

log = logging.getLogger("uvicorn.error")
APK_NAME = "ora-music.apk"
RELEASE_NAME = "release.json"
SHA256 = re.compile(r"^[0-9a-f]{64}$")
VERSION = re.compile(r"^[0-9A-Za-z.+-]{1,40}$")


def apk_dir():
    value = os.environ.get("ORA_APK_DIR")
    return Path(value) if value else Path(__file__).resolve().parent.parent / "apk"


class AppRelease:
    def __init__(self, folder=None):
        self.folder = Path(folder) if folder else apk_dir()
        self.lock = Lock()
        self.cache = None  # (Dateiidentitäten und Änderungsstände, Ergebnis)
        self.warned = None

    @property
    def apk(self):
        return self.folder / APK_NAME

    def _hash(self, path):
        h = hashlib.sha256()
        with open(path, "rb") as f:
            for block in iter(lambda: f.read(1 << 20), b""):
                h.update(block)
        return h.hexdigest()

    def _warn(self, key, text, *args):
        if self.warned != key:
            self.warned = key
            log.warning(text, *args)

    def latest(self):
        """Infos zur angebotenen APK oder None, wenn keine gültige APK vorhanden ist."""
        try:
            apk = self.apk.stat()
            meta_path = self.folder / RELEASE_NAME
            meta_stat = meta_path.stat()
        except OSError:
            return None
        if not apk.st_size:
            return None
        # Beim atomaren Austausch können Größe und Änderungsdatum unverändert bleiben.
        key = tuple((s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_ctime_ns) for s in (apk, meta_stat))
        with self.lock:
            if self.cache and self.cache[0] == key:
                return self.cache[1]
            result = None
            try:
                meta = json.loads(meta_path.read_text(encoding="utf-8"))
                code = meta.get("version_code")
                name = str(meta.get("version_name") or "")
                expected = str(meta.get("sha256") or "").lower()
                if not isinstance(code, int) or isinstance(code, bool) or code < 1 or not VERSION.match(name):
                    self._warn(key, "App-Update: %s ist ungültig (version_code/version_name).", RELEASE_NAME)
                else:
                    actual = self._hash(self.apk)
                    if expected and not SHA256.match(expected):
                        self._warn(key, "App-Update: sha256 in %s ist ungültig.", RELEASE_NAME)
                    elif expected and expected != actual:
                        self._warn(key, "App-Update: Prüfsumme der APK passt nicht zu %s – APK wird nicht angeboten.",
                                   RELEASE_NAME)
                    else:
                        result = dict(version_code=code, version_name=name, size=apk.st_size, sha256=actual)
            except (OSError, ValueError, AttributeError) as exc:
                self._warn(key, "App-Update: %s nicht lesbar (%s).", RELEASE_NAME, exc)
            self.cache = (key, result)
            return result
