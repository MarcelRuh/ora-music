"""Live-Erkennung von Änderungen im Musikordner (Linux inotify, ohne Zusatzpakete).

Jede relevante Änderung (Musikdatei oder Cover angelegt, fertig geschrieben, verschoben,
gelöscht, Ordner angelegt/verschoben/gelöscht) startet nach einer kurzen Ruhepause einen
inkrementellen Scan. Viele Änderungen hintereinander (Kopieren eines ganzen Albums,
Playlist-Download) werden zu einem Scan zusammengefasst; spätestens nach MAX_WAIT
Sekunden wird trotzdem gescannt, damit lange Kopiervorgänge schrittweise erscheinen.
"""
import ctypes
import errno
import logging
import os
import select
import struct
import threading
import time
from pathlib import Path

from .artwork import IMAGE_EXTENSIONS
from .library import MIME

log = logging.getLogger("uvicorn.error")

IN_ATTRIB, IN_CLOSE_WRITE = 0x4, 0x8
IN_MOVED_FROM, IN_MOVED_TO, IN_CREATE, IN_DELETE = 0x40, 0x80, 0x100, 0x200
IN_DELETE_SELF, IN_MOVE_SELF = 0x400, 0x800
IN_UNMOUNT, IN_Q_OVERFLOW, IN_IGNORED = 0x2000, 0x4000, 0x8000
IN_DONT_FOLLOW, IN_EXCL_UNLINK, IN_ISDIR = 0x2000000, 0x4000000, 0x40000000
MASK = (IN_ATTRIB | IN_CLOSE_WRITE | IN_MOVED_FROM | IN_MOVED_TO | IN_CREATE | IN_DELETE
        | IN_DELETE_SELF | IN_MOVE_SELF | IN_DONT_FOLLOW | IN_EXCL_UNLINK)
EVENT = struct.Struct("iIII")


def relevant(name, mask):
    if mask & (IN_Q_OVERFLOW | IN_UNMOUNT | IN_DELETE_SELF):
        return True
    if not name:
        return False
    if mask & IN_ISDIR:
        return bool(mask & (IN_CREATE | IN_DELETE | IN_MOVED_FROM | IN_MOVED_TO))
    ext = name.rpartition(".")[2].lower()
    return "." in name and (ext in MIME or ext in IMAGE_EXTENSIONS)


class Watcher:
    """Beobachtet `root` rekursiv und ruft `on_change()` entprellt auf."""

    def __init__(self, root, on_change, quiet=2.0, max_wait=20.0, retry=15.0):
        self.root, self.on_change = Path(root), on_change
        self.quiet, self.max_wait, self.retry = quiet, max_wait, retry
        self.paths, self.fd, self.active, self.limited = {}, None, False, False
        self.stop_event = threading.Event()
        self.thread = None
        try:
            self.libc = ctypes.CDLL(None, use_errno=True)
            self.libc.inotify_init1, self.libc.inotify_add_watch, self.libc.inotify_rm_watch
        except (OSError, AttributeError):
            self.libc = None

    # --- Steuerung ---------------------------------------------------------------
    def start(self):
        if self.libc is None:
            log.warning("Live-Erkennung nicht verfügbar (kein inotify) – nur Intervall-Scan aktiv.")
            return False
        fd = self.libc.inotify_init1(os.O_NONBLOCK | os.O_CLOEXEC)
        if fd < 0:
            log.warning("Live-Erkennung nicht verfügbar (%s) – nur Intervall-Scan aktiv.",
                        os.strerror(ctypes.get_errno()))
            return False
        self.fd = fd
        self.watch_tree(self.root)
        self.thread = threading.Thread(target=self.run, name="ora-watcher", daemon=True)
        self.thread.start()
        return True

    def close(self):
        self.stop_event.set()
        if self.thread:
            self.thread.join(5)
        if self.fd is not None:
            os.close(self.fd)
            self.fd = None
        self.active = False

    # --- Watches -----------------------------------------------------------------
    def add(self, path):
        wd = self.libc.inotify_add_watch(self.fd, os.fsencode(path), MASK)
        if wd < 0:
            err = ctypes.get_errno()
            if err == errno.ENOSPC and not self.limited:
                self.limited = True
                log.warning("Live-Erkennung: zu viele Ordner für inotify (fs.inotify.max_user_watches "
                            "auf dem Host erhöhen). Nicht beobachtete Ordner erfasst der Intervall-Scan.")
            return False
        self.paths[wd] = Path(path)
        return True

    def watch_tree(self, top):
        top = Path(top)
        if top == self.root:
            if not top.is_dir() or not self.add(top):
                self.active = False
                return
            self.active = True
        elif top.is_symlink() or not top.is_dir() or not self.add(top):
            return
        for folder, dirs, _ in os.walk(top):
            parent = Path(folder)
            dirs[:] = [d for d in dirs if not (parent / d).is_symlink() and self.add(parent / d)]

    # --- Hauptschleife -----------------------------------------------------------
    def run(self):
        poller = select.poll()
        poller.register(self.fd, select.POLLIN)
        first = last = None
        next_retry = time.monotonic() + self.retry
        while not self.stop_event.is_set():
            now = time.monotonic()
            timeout = 1.0
            if first is not None:
                due = min(last + self.quiet, first + self.max_wait)
                if now >= due:
                    first = last = None
                    self.fire()
                    continue
                timeout = min(timeout, due - now)
            if poller.poll(max(timeout, 0.01) * 1000):
                if self.read_events():
                    now = time.monotonic()
                    first = first if first is not None else now
                    last = now
            if not self.active and time.monotonic() >= next_retry:
                next_retry = time.monotonic() + self.retry
                self.watch_tree(self.root)
                if self.active:
                    log.info("Live-Erkennung: Musikordner wieder erreichbar.")
                    first = last = time.monotonic() - self.quiet

    def read_events(self):
        try:
            data = os.read(self.fd, 64 * 1024)
        except BlockingIOError:
            return False
        changed, offset = False, 0
        while offset + EVENT.size <= len(data):
            wd, mask, _, size = EVENT.unpack_from(data, offset)
            raw = data[offset + EVENT.size: offset + EVENT.size + size]
            offset += EVENT.size + size
            name = os.fsdecode(raw.split(b"\0", 1)[0])
            parent = self.paths.get(wd)
            if mask & IN_IGNORED:
                self.paths.pop(wd, None)
                if parent == self.root and not any(p == self.root for p in self.paths.values()):
                    self.active = False
                continue
            if mask & IN_ISDIR and mask & (IN_CREATE | IN_MOVED_TO) and parent is not None and name:
                self.watch_tree(parent / name)
            if mask & IN_Q_OVERFLOW:
                log.info("Live-Erkennung: zu viele Änderungen auf einmal – vollständiger Scan.")
            if relevant(name, mask):
                changed = True
        return changed

    def fire(self):
        try:
            self.on_change()
        except Exception:  # Watcher darf nie sterben
            log.exception("Automatischer Scan fehlgeschlagen")
