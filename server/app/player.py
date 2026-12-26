import json
import os
import random
import socket
import subprocess
import tempfile
import threading
import time
from itertools import islice
from pathlib import Path
from uuid import uuid4

from .core import Problem, missing, now
from .profiles import record


def unavailable(detail):
    return Problem(503, "SPEAKER_UNAVAILABLE", detail)


class Mpv:
    def __init__(self):
        self.temp = tempfile.TemporaryDirectory(prefix="ora-mpv-")
        self.sock = str(Path(self.temp.name) / "ipc")
        self.process = None

    def alive(self):
        return self.process is not None and self.process.poll() is None

    def start(self):
        if self.alive():
            return
        Path(self.sock).unlink(missing_ok=True)
        args = ["mpv", "--no-config", "--idle=yes", "--no-video", "--no-terminal",
                "--access-references=no", "--autoload-files=no", "--load-scripts=no", "--ytdl=no", "--audio-display=no",
                "--input-ipc-server=" + self.sock]
        device = os.getenv("ORA_AUDIO_DEVICE", "auto")
        if device and device != "auto":
            args.append("--audio-device=" + device)
        else:
            args.append("--ao=alsa")
        with open(os.devnull, "rb+") as devnull:
            self.process = subprocess.Popen(args, stdin=devnull, stdout=devnull, stderr=devnull)
        deadline = time.monotonic() + 3
        while self.alive() and time.monotonic() < deadline:
            if Path(self.sock).is_socket():
                return
            time.sleep(.025)
        self.shutdown()
        raise OSError("mpv startet nicht")

    def command(self, *args, wait_loaded=False):
        with socket.socket(socket.AF_UNIX) as sock:
            sock.settimeout(4)
            sock.connect(self.sock)
            sock.sendall(json.dumps({"command": args, "request_id": 1}).encode() + b"\n")
            deadline = time.monotonic() + 5
            with sock.makefile("rb") as stream:
                acknowledged = loaded = False
                while time.monotonic() < deadline:
                    line = stream.readline()
                    if not line:
                        break
                    event = json.loads(line)
                    if event.get("request_id") == 1:
                        if event["error"] == "property unavailable" and args[0] == "get_property":
                            return None
                        if event["error"] != "success":
                            raise OSError("mpv-Befehl fehlgeschlagen")
                        if not wait_loaded:
                            return event.get("data")
                        acknowledged = True
                    elif event.get("event") == "file-loaded":
                        loaded = True
                    elif event.get("event") == "end-file" and event.get("reason") == "error":
                        raise OSError("Fehler bei der Audioausgabe")
                    if acknowledged and loaded:
                        return
        raise OSError("mpv antwortet nicht")

    def prop(self, name):
        return self.command("get_property", name)

    def shutdown(self):
        if self.alive():
            self.process.terminate()
            try:
                self.process.wait(timeout=2)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait()
        self.process = None

    def close(self):
        self.shutdown()
        self.temp.cleanup()


class Player:
    def __init__(self, store, library, mpv=None):
        self.store, self.library = store, library
        self.mpv = mpv or Mpv()
        self.lock = threading.RLock()
        self.done = threading.Event()
        saved = store.get("queue", [[], 0])
        self.queue, self.index = saved[0], saved[1]
        # order[i] = Position von queue[i] in der ursprünglichen Reihenfolge (nur bei Zufallswiedergabe)
        self.order = saved[2] if len(saved) > 2 and saved[2] and len(saved[2]) == len(self.queue) else None
        mode = store.get("player_mode", {})
        self.shuffle = bool(mode.get("shuffle"))
        self.repeat = mode.get("repeat") if mode.get("repeat") in ("off", "all", "one") else "off"
        self.volume = store.settings()["server_volume"]
        self.track = None
        self.position = self.duration = 0
        self.state = "stopped"
        self.thread = threading.Thread(target=self.monitor, daemon=True)
        self.thread.start()

    @property
    def queue(self):
        return self._queue

    @queue.setter
    def queue(self, ids):
        # Die Liste wird immer ersetzt. Auch nach einem Neustart alte Clientstände erkennen.
        self._queue = tuple(ids)
        self.queue_version = uuid4().hex

    def reason(self):
        if os.getenv("ORA_SERVER_SPEAKER", "auto") == "off":
            return "Server-Lautsprecher sind deaktiviert."
        if not any(Path("/dev/snd").glob("pcmC*D*p")):
            return "Keine Soundkarte im Container (/dev/snd nicht freigegeben)."
        return None

    def reset(self):
        self.track = None
        self.state = "stopped"
        self.position = self.duration = 0

    def load(self, index, position=0, paused=False):
        tid = self.queue[index]
        track = self.library.track(tid)
        path = self.library.path(tid)
        self.mpv.start()
        self.mpv.command("set_property", "pause", True)
        self.mpv.command("set_property", "volume", self.volume)
        # Lautstärke-Ausgleich: gemessene Verstärkung des Titels als Audiofilter.
        gain = track.get("gain_db") if self.store.settings().get("normalize", True) else None
        try:
            self.mpv.command("set_property", "af", f"lavfi=[volume={gain:.2f}dB]" if gain else "")
        except Exception:  # noqa: BLE001 – ohne Filter weiterspielen
            pass
        self.mpv.command("loadfile", str(path), "replace", wait_loaded=True)
        if position:
            self.mpv.command("seek", position / 1000, "absolute+exact")
        self.mpv.command("set_property", "pause", paused)
        self.index, self.track = index, track
        self.state = "paused" if paused else "playing"
        self.position, self.duration = position, track["duration_ms"]
        self.unplayed = paused
        if not paused:
            record(self.store, tid)
        self.save()

    def save(self):
        self.store.put("queue", [self.queue, self.index, self.order])
        self.store.put("player_mode", {"shuffle": self.shuffle, "repeat": self.repeat})

    def shuffled(self, ids, start):
        """Startet bei ids[start], der Rest in zufälliger Reihenfolge."""
        rest = [i for i in range(len(ids)) if i != start]
        random.shuffle(rest)
        order = [start] + rest
        return [ids[i] for i in order], order

    def set_shuffle(self, value):
        if value == self.shuffle:
            return
        if value and self.queue:
            self.queue, self.order = self.shuffled(self.queue, self.index)
            self.index = 0
        elif not value and self.order:
            original = [None] * len(self.queue)
            for position, tid in zip(self.order, self.queue):
                original[position] = tid
            self.index = self.order[self.index] if self.index < len(self.order) else 0
            self.queue, self.order = original, None
        self.shuffle = value
        self.save()

    def load_available(self, start, step=1, position=0, paused=False):
        """Höchstens eine Runde, ohne Platzhalter oder doppelte Titel aus der Liste zu entfernen."""
        size = len(self.queue)
        count = size if self.repeat == "all" else (size - start if step > 0 else start + 1)
        positions = ((start + i * step) % size for i in range(count))
        # Der Normalfall braucht nur load(). Lücken in großen Listen gesammelt überspringen.
        seen = set()
        while batch := list(islice(positions, 500 if seen else 1)):
            paths = self.library.queue_paths(self.queue[i] for i in batch) if seen else None
            for index in batch:
                tid = self.queue[index]
                if tid in seen or (paths is not None and tid not in paths):
                    continue
                seen.add(tid)
                try:
                    self.load(index, position if index == start else 0, paused)
                    return True
                except Problem as exc:
                    if exc.status != 404:
                        raise
        return False

    def advance(self, auto=False):
        start = self.index if auto and self.repeat == "one" else self.index + 1
        if not self.load_available(start):
            if self.mpv.alive():
                self.mpv.command("stop")
            self.reset()

    def refresh(self):
        if self.track is None:
            return
        if not self.mpv.alive():
            if not self.load_available(self.index, position=self.position, paused=self.state == "paused"):
                self.reset()
        elif self.mpv.prop("idle-active"):
            self.advance(auto=True)
        else:
            self.state = "paused" if self.mpv.prop("pause") else "playing"
            seconds = self.mpv.prop("time-pos")
            if seconds is not None:
                self.position = max(0, round(seconds * 1000))
            seconds = self.mpv.prop("duration")
            if seconds is not None:
                self.duration = round(seconds * 1000)

    def monitor(self):
        while not self.done.wait(.25):
            with self.lock:
                try:
                    self.refresh()
                except (OSError, ValueError, Problem):
                    self.mpv.shutdown()
                    self.reset()

    def snapshot(self, known_queue=None):
        reason = self.reason()
        state = dict(available=reason is None, reason=reason, state=self.state, track=self.track,
                     position_ms=self.position, duration_ms=self.duration, volume=self.volume,
                     queue_version=self.queue_version, index=self.index, shuffle=self.shuffle,
                     repeat=self.repeat, updated_at=now())
        if known_queue != self.queue_version:
            state["queue"] = list(self.queue)
        return state

    def change_volume(self, value):
        if self.mpv.alive():
            self.mpv.command("set_property", "volume", value)
        self.store.settings({"server_volume": value})
        self.volume = value

    def action(self, action=None, **body):
        with self.lock:
            if action == "mode":
                # Zufall/Wiederholen gehen auch ohne Lautsprecher (werden gespeichert).
                if body.get("repeat") is not None:
                    self.repeat = body["repeat"]
                if body.get("shuffle") is not None:
                    self.set_shuffle(body["shuffle"])
                self.save()
                return self.snapshot()
            if action and (reason := self.reason()):
                raise unavailable(reason)
            try:
                self.refresh()
                expected = body.get("expected_queue_version")
                if expected is not None and expected != self.queue_version:
                    raise Problem(409, "QUEUE_CHANGED", "Die Warteschlange wurde inzwischen geändert. Bitte prüfe die Liste.")
                if action == "play":
                    ids = body["track_ids"]
                    index = body["start_index"]
                    if not 0 <= index < len(ids):
                        raise Problem(422, "INVALID_QUEUE", "Wähle einen gültigen Starttitel.")
                    if not body.get("allow_missing"):
                        self.library.validate_queue(ids)
                    previous = self.queue, self.order, self.queue_version
                    if self.shuffle and not body.get("keep_order"):
                        (self.queue, self.order), index = self.shuffled(ids, index), 0
                    else:
                        self.queue, self.order = ids, None
                    try:
                        if not self.load_available(index, position=body["position_ms"], paused=body.get("start_paused", False)):
                            raise missing()
                    except Exception:
                        # Kein Wechsel nach außen – auch die Versionskennung bleibt gültig.
                        self._queue, self.order, self.queue_version = previous
                        raise
                elif action == "volume":
                    self.change_volume(body["volume"])
                elif action in ("stop", "clear"):
                    if self.track:
                        self.mpv.command("stop")
                        self.reset()
                    if action == "clear":
                        self.queue, self.index, self.order = (), 0, None
                        self.save()
                elif action in ("toggle", "resume") and self.track is None and self.queue:
                    if not self.load_available(self.index):
                        raise missing()
                elif action == "next" and self.queue:
                    self.advance()
                elif action == "previous" and self.queue:
                    restart = self.position > 3000 or (self.index == 0 and self.repeat != "all")
                    if not self.load_available(self.index if restart else self.index - 1, step=-1):
                        raise missing()
                elif self.track and action == "seek":
                    self.mpv.command("seek", body["position_ms"] / 1000, "absolute+exact")
                    self.position = body["position_ms"]
                elif self.track and action in ("toggle", "resume", "pause"):
                    pause = action == "pause" or (action == "toggle" and self.state == "playing")
                    self.mpv.command("set_property", "pause", pause)
                    self.state = "paused" if pause else "playing"
                    if not pause and self.unplayed:
                        self.unplayed = False
                        record(self.store, self.track["id"])
            except (OSError, ValueError):
                self.mpv.shutdown()
                self.reset()
                if action:
                    raise unavailable("Prüfe das ALSA-Gerät, die Zugriffsrechte und die Audiodatei.") from None
            return self.snapshot(body.get("known_queue"))

    def close(self):
        self.done.set()
        self.thread.join()
        self.mpv.close()
