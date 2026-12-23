import sys
import time

import pytest

from app import downloads as dl
from app.core import Problem
from conftest import audio_file

VIDEO = "jNQXAC9IVRw"
PLIST = "PL6IaIsEjSbf96XFRuNccS_RuEXwNdsoEu"


@pytest.mark.parametrize("raw,url,kind", [
    (f"https://www.youtube.com/watch?v={VIDEO}", f"https://www.youtube.com/watch?v={VIDEO}", "no"),
    (f"youtube.com/watch?v={VIDEO}&t=10s", f"https://www.youtube.com/watch?v={VIDEO}", "no"),
    (f"https://youtu.be/{VIDEO}?si=abc", f"https://www.youtube.com/watch?v={VIDEO}", "no"),
    (f"https://www.youtube.com/shorts/{VIDEO}", f"https://www.youtube.com/watch?v={VIDEO}", "no"),
    (f"https://music.youtube.com/watch?v={VIDEO}&list={PLIST}",
     f"https://www.youtube.com/watch?v={VIDEO}&list={PLIST}", "optional"),
    (f"https://m.youtube.com/playlist?list={PLIST}", f"https://www.youtube.com/playlist?list={PLIST}", "only"),
])
def test_check_url(raw, url, kind):
    assert dl.check_url(raw) == (url, kind)


@pytest.mark.parametrize("raw,code", [
    ("", "INVALID_URL"), ("https://evil.com/watch?v=" + VIDEO, "UNSUPPORTED_URL"),
    ("https://youtube.com.evil.com/watch?v=" + VIDEO, "UNSUPPORTED_URL"),
    ("file:///etc/passwd", "UNSUPPORTED_URL"), ("https://www.youtube.com/@kanal", "UNSUPPORTED_URL"),
    ("https://www.youtube.com/watch?v=--exec", "INVALID_URL"), ("https://www.youtube.com/playlist", "INVALID_URL"),
    ("https://user@www.youtube.com/watch?v=" + VIDEO, "UNSUPPORTED_URL"),
])
def test_check_url_rejects(raw, code):
    with pytest.raises(Problem) as err:
        dl.check_url(raw)
    assert err.value.code == code


def test_check_folder():
    assert dl.check_folder("") == ""
    assert dl.check_folder("/Remix1\\JODA15/") == "Remix1/JODA15"
    assert dl.check_folder("Mix: Neu?") == "Mix_ Neu_"
    for bad in ("..", "a/../b", ".versteckt", "a/./b", "/".join("x" * 9)):
        with pytest.raises(Problem):
            dl.check_folder(bad)


def fake_ytdlp(monkeypatch, music, lines_before=(), exit_code=0, sleep=0.0):
    """Ersetzt yt-dlp durch ein kleines Python-Skript mit derselben Ausgabe."""
    def command(self, job, temp):
        target = music / job["folder"] / "Test - Lied.opus"
        script = (
            "import sys, time, pathlib, subprocess\n"
            f"for line in {list(lines_before)!r}: print(line, flush=True)\n"
            f"time.sleep({sleep})\n"
            f"p = pathlib.Path({str(target)!r}); p.parent.mkdir(parents=True, exist_ok=True)\n"
            "subprocess.run(['ffmpeg','-nostdin','-loglevel','error','-f','lavfi','-i','sine=duration=1',"
            "'-metadata','title=Lied','-metadata','artist=Test',str(p)], check=True)\n"
            "print('ORAP 50 100 NA', flush=True)\n"
            "print('ORAF ' + str(p), flush=True)\n"
            f"sys.exit({exit_code})\n")
        return [sys.executable, "-c", script]
    monkeypatch.setattr(dl.Downloads, "command", command)
    monkeypatch.setattr(dl, "available", lambda: True)


def wait_for(client, auth, jid, timeout=20):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        job = next(j for j in client.get("/api/downloads", headers=auth).json()["jobs"] if j["id"] == jid)
        if job["status"] not in ("queued", "running", "canceling"):
            return job
        time.sleep(0.1)
    raise AssertionError("Download wurde nicht fertig")


def test_download_flow(client, env, auth, monkeypatch):
    music = env[0]
    audio_file(music / "Remix1" / "01 Alt.mp3")
    fake_ytdlp(monkeypatch, music, ["ORAI 1/1||Lied"])
    status = client.get("/api/downloads", headers=auth).json()
    assert status["available"] and status["writable"] and "Remix1" in status["folders"]
    r = client.post("/api/downloads", headers=auth,
                    json={"url": f"https://youtu.be/{VIDEO}", "folder": "Remix1/YouTube", "format": "original"})
    assert r.status_code == 201, r.text
    job = r.json()
    assert (job["folder"], job["playlist"], job["status"]) == ("Remix1/YouTube", False, "queued")
    job = wait_for(client, auth, job["id"])
    assert job["status"] == "done" and job["files"] == 1 and job["progress"] == 1.0
    assert job["last_file"] == "Remix1/YouTube/Test - Lied.opus"
    assert (music / job["last_file"]).stat().st_mode & 0o777 == 0o644
    assert (music / "Remix1" / "YouTube").stat().st_mode & 0o777 == 0o755
    titles = {t["title"] for t in client.get("/api/tracks", headers=auth).json()["items"]}
    assert "Lied" in titles
    assert client.delete("/api/downloads", headers=auth).status_code == 204
    assert client.get("/api/downloads", headers=auth).json()["jobs"] == []


def test_download_reports_scan_failure(client, env, auth, monkeypatch):
    fake_ytdlp(monkeypatch, env[0], ["ERROR: Ein anderer Titel fehlt"])
    monkeypatch.setattr(client.app.state.downloads, "rescan", lambda: None)
    jid = client.post("/api/downloads", headers=auth, json={"url": f"https://youtu.be/{VIDEO}"}).json()["id"]
    job = wait_for(client, auth, jid)
    assert job["files"] == 1 and job["status"] == "done"
    assert "Bibliothek" in job["error"] and "übersprungen" in job["error"]


def test_cancel_before_process_start(client, auth, monkeypatch):
    downloads = client.app.state.downloads
    execute = downloads.execute
    monkeypatch.setattr(dl, "available", lambda: True)

    def cancel_first(job):
        downloads.cancel(job["id"])
        return execute(job)

    monkeypatch.setattr(downloads, "execute", cancel_first)
    jid = client.post("/api/downloads", headers=auth, json={"url": f"https://youtu.be/{VIDEO}"}).json()["id"]
    job = wait_for(client, auth, jid, timeout=5)
    assert job["status"] == "canceled" and job["finished_at"]
    assert downloads.proc is None


def test_download_failure_and_cancel(client, env, auth, monkeypatch):
    fake_ytdlp(monkeypatch, env[0], ["ERROR: [youtube] abc: Private video"], exit_code=1, sleep=0)
    monkeypatch.setattr(dl.Downloads, "command", lambda self, job, temp: [
        sys.executable, "-c", "print('ERROR: [youtube] abc: Private video'); raise SystemExit(1)"])
    jid = client.post("/api/downloads", headers=auth, json={"url": f"https://youtu.be/{VIDEO}"}).json()["id"]
    job = wait_for(client, auth, jid)
    assert job["status"] == "failed" and job["error"] == "Video ist privat."

    monkeypatch.setattr(dl.Downloads, "command", lambda self, job, temp: [
        sys.executable, "-c", "import time; print('ORAI 1/3|Liste|Eins', flush=True); time.sleep(30)"])
    jid = client.post("/api/downloads", headers=auth,
                      json={"url": f"https://www.youtube.com/playlist?list={PLIST}"}).json()["id"]
    end = time.monotonic() + 10
    while client.get("/api/downloads", headers=auth).json()["jobs"][0]["status"] != "running":
        assert time.monotonic() < end
        time.sleep(0.05)
    assert client.delete(f"/api/downloads/{jid}", headers=auth).json()["status"] == "canceling"
    assert wait_for(client, auth, jid)["status"] == "canceled"
    assert client.delete("/api/downloads/d_unbekannt", headers=auth).status_code == 404


def test_download_errors(client, env, auth, monkeypatch):
    monkeypatch.setattr(dl, "available", lambda: False)
    r = client.post("/api/downloads", headers=auth, json={"url": f"https://youtu.be/{VIDEO}"})
    assert r.status_code == 503 and r.json()["code"] == "DOWNLOADER_MISSING"
    monkeypatch.setattr(dl, "available", lambda: True)
    for body, code in (({"url": "https://evil.com/x"}, "UNSUPPORTED_URL"),
                       ({"url": f"https://youtu.be/{VIDEO}", "folder": "../raus"}, "INVALID_FOLDER"),
                       ({"url": f"https://youtu.be/{VIDEO}", "format": "exe"}, "INVALID_FORMAT")):
        r = client.post("/api/downloads", headers=auth, json=body)
        assert r.status_code == 422 and r.json()["code"] == code, r.text
    assert client.post("/api/downloads", json={"url": f"https://youtu.be/{VIDEO}"}).status_code == 401
    env[0].chmod(0o555)
    try:
        r = client.post("/api/downloads", headers=auth, json={"url": f"https://youtu.be/{VIDEO}"})
        assert r.status_code == 409 and r.json()["code"] == "MUSIC_DIR_READONLY"
    finally:
        env[0].chmod(0o755)
