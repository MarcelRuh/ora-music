"""Audio ausliefern: Original mit HTTP-Range oder unterwegs als MP3 mit kleinerer Bitrate (Datensparmodus).

Die MP3-Umwandlung liefert eine feste Bitrate (CBR). Dadurch ist die Länge vorab bekannt
(Dauer × Bitrate) und Player können wie bei einer normalen Datei per Range-Anfrage spulen:
Ein Byte-Bereich wird in eine Startzeit umgerechnet und ffmpeg beginnt dort neu.
"""
import asyncio
import os
import re
import select
import subprocess
import threading

from fastapi.responses import Response, StreamingResponse

from .core import Problem, missing

BITRATES = (64, 96, 128, 160, 192, 256, 320)
QUALITY = {"low": 96, "medium": 128, "high": 192}
JOBS = threading.BoundedSemaphore(max(1, int(os.getenv("ORA_TRANSCODE_JOBS", "4"))))


def snap_bitrate(kbps):
    """Gewünschte Bitrate auf eine unterstützte Stufe abrunden (mindestens 64 kbit/s)."""
    return max([b for b in BITRATES if b <= kbps] or [BITRATES[0]])


def parse_range(value, size):
    """HTTP-Range "bytes=a-b" für eine Datei der Länge size → (start, end) oder None ohne Range."""
    if value is None:
        return None
    error = Problem(416, "INVALID_RANGE", "Der angeforderte Dateibereich ist ungültig.",
                    {"Content-Range": f"bytes */{size}", "Accept-Ranges": "bytes"})
    match = re.fullmatch(r"bytes=(\d*)-(\d*)", value.strip(), re.ASCII | re.I)
    if not match or not any(match.groups()) or any(len(n) > 20 for n in match.groups()):
        raise error
    left, right = match.groups()
    end = size - 1
    if left:
        start = int(left)
        end = min(end, int(right)) if right else end
    else:
        start = max(0, size - int(right))
    if start > end:
        raise error
    return start, end


class AudioResponse(StreamingResponse):
    def __init__(self, audio, count, **kwargs):
        self.audio = audio

        def chunks():
            remaining = count
            while remaining:
                chunk = audio.read(min(128 * 1024, remaining))
                if not chunk:
                    break
                remaining -= len(chunk)
                yield chunk

        super().__init__(chunks(), **kwargs)

    async def __call__(self, scope, receive, send):
        try:
            await super().__call__(scope, receive, send)
        finally:
            self.audio.close()


def stream_response(library, tid, request, extra_headers=None):
    audio, mime = library.open_track(tid)
    try:
        size = os.fstat(audio.fileno()).st_size
        headers = {"Accept-Ranges": "bytes", "Cache-Control": "private", **(extra_headers or {})}
        status, (start, end) = 200, (0, size - 1)
        if (wanted := parse_range(request.headers.get("range"), size)) is not None:
            status, (start, end) = 206, wanted
            headers["Content-Range"] = f"bytes {start}-{end}/{size}"
        count = end - start + 1
        headers["Content-Length"] = str(count)
        if request.method == "HEAD":
            audio.close()
            return Response(status_code=status, media_type=mime, headers=headers)
        audio.seek(start)
        return AudioResponse(audio, count, status_code=status, media_type=mime, headers=headers)
    except BaseException:
        audio.close()
        raise


def source_info(library, tid):
    """Format, Dauer (ms) und Dateigröße eines Titels aus der Datenbank (Größe steckt im stamp)."""
    with library.store.db() as db:
        row = db.execute("SELECT format, duration_ms, stamp FROM tracks WHERE id=?", (tid,)).fetchone()
    if not row:
        return None
    try:
        size = int(row["stamp"].split("/")[1])
    except (IndexError, ValueError):
        size = 0
    return dict(format=row["format"], duration_ms=row["duration_ms"] or 0, size=size)


def needs_transcode(info, kbps):
    """MP3-Dateien, die schon klein genug sind, werden unverändert ausgeliefert."""
    if not info or info["format"] != "mp3" or not info["duration_ms"] or not info["size"]:
        return True
    source_kbps = info["size"] * 8 / info["duration_ms"]
    return source_kbps > kbps * 1.05


class Job:
    """Ein laufender ffmpeg-Prozess samt Platz im Semaphor; close() darf mehrfach aufgerufen werden."""

    def __init__(self, proc):
        self.proc = proc
        self.lock = threading.Lock()
        self.closed = False

    def close(self):
        with self.lock:
            if self.closed:
                return
            self.closed = True
        try:
            if self.proc.poll() is None:
                self.proc.kill()
            self.proc.wait(timeout=5)
        except (OSError, subprocess.TimeoutExpired):
            pass
        finally:
            if self.proc.stdout:
                self.proc.stdout.close()
            JOBS.release()


class TranscodeResponse(StreamingResponse):
    def __init__(self, job, first, count, **kwargs):
        self.job = job

        async def chunks():
            sent = 0
            chunk = first
            try:
                while chunk:
                    if count is not None:
                        chunk = chunk[:count - sent]
                    sent += len(chunk)
                    yield chunk
                    if sent == count:
                        return
                    chunk = await asyncio.to_thread(job.proc.stdout.read1, 64 * 1024)
                if await asyncio.to_thread(job.proc.wait, timeout=5) != 0:
                    raise OSError("Die Audio-Umwandlung wurde abgebrochen.")
                # Angekündigte Länge genau einhalten (geschätzt aus Dauer × Bitrate): Rest mit Nullbytes
                # auffüllen – MP3-Decoder überspringen sie beim Suchen des nächsten Frames.
                while count is not None and sent < count:
                    pad = min(64 * 1024, count - sent)
                    sent += pad
                    yield bytes(pad)
            finally:
                job.close()

        super().__init__(chunks(), **kwargs)

    async def __call__(self, scope, receive, send):
        try:
            await super().__call__(scope, receive, send)
        finally:
            self.job.close()


def transcode_response(library, tid, request, kbps, offset_s=0.0):
    """Titel als MP3 mit kbps kbit/s ausliefern; Range-Anfragen werden in Startzeiten umgerechnet."""
    kbps = snap_bitrate(kbps)
    info = source_info(library, tid)
    if not info:
        raise missing()
    rate = kbps * 125                                   # Bytes pro Sekunde
    offset_s = max(0.0, float(offset_s or 0))
    seconds = max(0.0, info["duration_ms"] / 1000 - offset_s)
    total = int(seconds * rate) if info["duration_ms"] else None
    headers = {"Cache-Control": "private", "X-Ora-Transcoded": f"mp3;{kbps}"}
    status, start, count = 200, 0, total
    if total:
        headers["Accept-Ranges"] = "bytes"
        if (wanted := parse_range(request.headers.get("range"), total)) is not None:
            status, (start, end) = 206, wanted
            count = end - start + 1
            headers["Content-Range"] = f"bytes {start}-{end}/{total}"
        headers["Content-Length"] = str(count)
    else:
        headers["Accept-Ranges"] = "none"
    if request.method == "HEAD" or total == 0:
        library.path(tid)
        return Response(status_code=status, media_type="audio/mpeg", headers=headers)
    if not JOBS.acquire(blocking=False):
        raise Problem(503, "TRANSCODE_BUSY", "Der Server wandelt gerade zu viele Titel um. Versuche es gleich erneut.",
                      {"Retry-After": "5"})
    try:
        audio, _ = library.open_track(tid)
    except BaseException:
        JOBS.release()
        raise
    with audio:
        fd = audio.fileno()
        begin = offset_s + start / rate
        command = ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-threads", "1"]
        if begin > 0:
            command += ["-ss", f"{begin:.3f}"]
        command += ["-i", f"file:/proc/self/fd/{fd}", "-map", "0:a:0", "-vn", "-sn", "-dn",
                    "-map_metadata", "-1", "-ac", "2", "-ar", "44100", "-c:a", "libmp3lame",
                    "-b:a", f"{kbps}k", "-write_xing", "0", "-id3v2_version", "0", "-f", "mp3", "pipe:1"]
        try:
            proc = subprocess.Popen(command, pass_fds=(fd,), stdin=subprocess.DEVNULL,
                                    stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
        except OSError:
            JOBS.release()
            raise Problem(503, "TRANSCODE_UNAVAILABLE", "Die Umwandlung ist auf dem Server nicht verfügbar.") from None
    # Vor dem HTTP-Erfolg auf erste Audiodaten warten. Läuft im Worker der synchronen Route.
    job = Job(proc)
    try:
        ready = select.poll()
        ready.register(proc.stdout, select.POLLIN)
        if not ready.poll(15_000):
            raise Problem(503, "TRANSCODE_TIMEOUT", "Die Umwandlung hat nicht rechtzeitig begonnen.")
        first = proc.stdout.read1(64 * 1024)
        # Beim Sprung ans Ende kann die auf Millisekunden gerundete Startzeit schon
        # hinter dem letzten Sample liegen. Nur bei erfolgreichem Ende auffüllen.
        if not first:
            try:
                failed = proc.wait(timeout=5) != 0
            except subprocess.TimeoutExpired:
                raise Problem(503, "TRANSCODE_TIMEOUT", "Die Umwandlung hat nicht rechtzeitig begonnen.") from None
            if failed or not begin:
                raise Problem(422, "TRANSCODE_FAILED", "Der Titel konnte nicht in MP3 umgewandelt werden.")
        return TranscodeResponse(job, first, count, status_code=status, media_type="audio/mpeg", headers=headers)
    except BaseException:
        job.close()
        raise
