"""Lautstärke-Ausgleich: Lautheit je Titel nach EBU R128 messen oder aus ReplayGain-Tags übernehmen.

Die Messung läuft gedrosselt im Hintergrund (ein Titel nach dem anderen, niedrige Priorität). Ergebnis
ist eine Verstärkung in dB (gain_db), mit der jeder Titel ungefähr gleich laut klingt (Ziel -14 LUFS).
"""
import logging
import math
import os
import re
import subprocess
import threading

log = logging.getLogger("ora.loudness")

TARGET = float(os.getenv("ORA_LOUDNESS_TARGET", "-14"))
REFERENCE = -18.0          # Bezugspegel von ReplayGain 2.0
HEADROOM = -1.0            # Spitzen sollen unter -1 dBFS bleiben
BATCH = 20
NUMBER = re.compile(r"[-+]?\d+(?:[.,]\d+)?")


def gain_db(lufs, peak=None):
    """Verstärkung in dB für einen Titel mit gemessener Lautheit (LUFS) und linearer Spitze."""
    if lufs is None:
        return None
    gain = TARGET - lufs
    if gain > 0 and peak:
        gain = max(0.0, min(gain, HEADROOM - 20 * math.log10(peak)))
    return round(max(-20.0, min(12.0, gain)), 2)


def _value(value):
    if isinstance(value, (list, tuple)):
        value = value[0] if value else ""
    if hasattr(value, "text"):
        value = value.text[0] if value.text else ""
    if isinstance(value, bytes):
        value = value.decode("utf-8", "replace")
    match = NUMBER.search(str(value))
    return float(match[0].replace(",", ".")) if match else None


def replaygain(raw):
    """ReplayGain-Werte aus ID3 (TXXX), Vorbis-Kommentaren und MP4-Freiform-Tags lesen."""
    tags = getattr(raw, "tags", None)
    if not tags:
        return None
    found = {}
    try:
        items = list(tags.items())
    except Exception:  # noqa: BLE001 – exotische Tag-Formate einfach überspringen
        return None
    for key, value in items:
        name = str(key).lower().rsplit(":", 1)[-1]
        if name in ("replaygain_track_gain", "replaygain_track_peak",
                    "replaygain_album_gain", "replaygain_album_peak"):
            number = _value(value)
            if number is not None and math.isfinite(number):
                found[name[11:]] = number
    if "track_gain" not in found:
        return None
    peak = found.get("track_peak")
    album_peak = found.get("album_peak")
    return dict(lufs=REFERENCE - found["track_gain"], peak=peak if peak and peak > 0 else None,
                album_lufs=REFERENCE - found["album_gain"] if "album_gain" in found else None,
                album_peak=album_peak if album_peak and album_peak > 0 else None)


def measure(fileobj, timeout=600):
    """Lautheit (LUFS) und Spitze (linear) mit ffmpeg ebur128 messen; None bei Stille oder Fehler."""
    fd = fileobj.fileno()
    command = ["ffmpeg", "-nostdin", "-hide_banner", "-nostats", "-threads", "1",
               "-i", f"file:/proc/self/fd/{fd}", "-map", "0:a:0", "-vn", "-sn", "-dn",
               "-af", "ebur128=peak=sample", "-f", "null", "-"]
    if os.path.exists("/usr/bin/nice"):
        command = ["nice", "-n", "19"] + command
    try:
        result = subprocess.run(command, pass_fds=(fd,), stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                stderr=subprocess.PIPE, timeout=timeout)
    except (OSError, subprocess.TimeoutExpired):
        return None
    text = result.stderr.decode("utf-8", "replace")
    if result.returncode != 0 or "Summary:" not in text:
        return None
    summary = text.rsplit("Summary:", 1)[1]
    lufs = re.search(r"I:\s*(-?[\d.]+|-inf)\s*LUFS", summary)
    peak = re.search(r"Peak:\s*(-?[\d.]+|-inf)\s*dBFS", summary)
    if not lufs or lufs[1] == "-inf" or float(lufs[1]) <= -69:
        return None
    return dict(lufs=float(lufs[1]),
                peak=10 ** (float(peak[1]) / 20) if peak and peak[1] != "-inf" else None)


class Loudness:
    """Hintergrund-Messung aller Titel ohne gültigen Lautheitswert."""

    def __init__(self, store, library):
        self.store = store
        self.library = library
        self.enabled = os.getenv("ORA_LOUDNESS", "on").lower() not in ("0", "off", "false", "no")
        self.wake = threading.Event()
        self.stop = threading.Event()
        self.busy = False
        self.thread = None

    PENDING = """FROM tracks t LEFT JOIN loudness l ON l.id=t.id
                 WHERE l.id IS NULL OR l.stamp != t.stamp"""

    def start(self):
        if self.enabled and not self.thread:
            self.thread = threading.Thread(target=self._run, name="ora-loudness", daemon=True)
            self.thread.start()
            self.wake.set()

    def close(self):
        self.stop.set()
        self.wake.set()

    def status(self):
        with self.store.db() as db:
            pending = db.execute("SELECT COUNT(*) " + self.PENDING).fetchone()[0]
            done = db.execute("SELECT COUNT(*) FROM tracks t JOIN loudness l ON l.id=t.id AND l.stamp=t.stamp"
                              " WHERE l.lufs IS NOT NULL").fetchone()[0]
        return dict(enabled=self.enabled, analyzed=done, pending=pending if self.enabled else 0,
                    analyzing=self.busy)

    def _run(self):
        while not self.stop.is_set():
            self.wake.wait()
            self.wake.clear()
            while not self.stop.is_set():
                with self.store.db() as db:
                    rows = db.execute("SELECT t.id, t.stamp " + self.PENDING + " LIMIT ?", (BATCH,)).fetchall()
                if not rows:
                    break
                self.busy = True
                try:
                    for tid, stamp in rows:
                        if self.stop.is_set():
                            break
                        self.analyze(tid, stamp)
                finally:
                    self.busy = False

    def analyze(self, tid, stamp):
        result = None
        try:
            audio, _ = self.library.open_track(tid)
        except Exception:  # noqa: BLE001 – Datei weg oder unlesbar: als fehlgeschlagen merken
            audio = None
        if audio:
            with audio:
                result = measure(audio)
        with self.store.db() as db:
            # Nur speichern, wenn der Titel inzwischen nicht neu eingelesen wurde.
            current = db.execute("SELECT stamp FROM tracks WHERE id=?", (tid,)).fetchone()
            if not current or current[0] != stamp:
                return
            db.execute("INSERT OR REPLACE INTO loudness VALUES (?,?,?,?,NULL,NULL,?)",
                       (tid, stamp, result and result["lufs"], result and result["peak"],
                        "measured" if result else "failed"))
