import shutil
import threading
import time

import pytest
from fastapi.testclient import TestClient

from app.main import create_app
from app.watcher import Watcher, relevant, IN_CLOSE_WRITE, IN_CREATE, IN_ISDIR

from conftest import audio_file


def wait_for(check, timeout=10.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if check():
            return True
        time.sleep(0.05)
    return False


@pytest.fixture
def watched(tmp_path):
    root = tmp_path / "music"
    root.mkdir()
    calls = []
    event = threading.Event()

    def changed():
        calls.append(time.monotonic())
        event.set()

    watcher = Watcher(root, changed, quiet=0.2, max_wait=2.0)
    assert watcher.start() and watcher.active
    yield root, calls, event
    watcher.close()


def test_relevant_filters_noise():
    assert relevant("song.MP3", IN_CLOSE_WRITE)
    assert relevant("cover.jpg", IN_CLOSE_WRITE)
    assert relevant("Mein Titel.JPEG", IN_CLOSE_WRITE)
    assert relevant("Titel.webp", IN_CLOSE_WRITE)
    assert relevant("Neues Album", IN_CREATE | IN_ISDIR)
    assert not relevant("song.mp3.part", IN_CLOSE_WRITE)
    assert not relevant("notes.txt", IN_CLOSE_WRITE)
    assert not relevant("mp3", IN_CLOSE_WRITE)


def test_changes_are_debounced_into_one_call(watched):
    root, calls, event = watched
    for i in range(5):
        (root / f"{i}.mp3").write_bytes(b"x")
    assert event.wait(5)
    time.sleep(0.5)
    assert len(calls) == 1


def test_ignores_unrelated_files(watched):
    root, calls, event = watched
    (root / "notes.txt").write_text("x")
    (root / "song.mp3.part").write_bytes(b"x")
    assert not event.wait(1)


def test_new_subfolders_rename_and_delete_are_seen(watched):
    root, calls, event = watched
    album = root / "A" / "B"
    album.mkdir(parents=True)
    assert event.wait(5)
    event.clear()
    (album / "track.flac").write_bytes(b"x")       # Datei in frisch angelegtem Unterordner
    assert event.wait(5)
    event.clear()
    (root / "A").rename(root / "C")                # Ordner umbenannt
    assert event.wait(5)
    event.clear()
    (root / "C" / "B" / "neu.mp3").write_bytes(b"x")
    assert event.wait(5)
    event.clear()
    shutil.rmtree(root / "C")                      # Ordner gelöscht
    assert event.wait(5)


def test_unavailable_root_is_retried(tmp_path):
    root = tmp_path / "later"
    event = threading.Event()
    watcher = Watcher(root, event.set, quiet=0.1, retry=0.3)
    try:
        assert watcher.start() and not watcher.active
        root.mkdir()
        assert wait_for(lambda: watcher.active, 5)
        assert event.wait(5)
    finally:
        watcher.close()


def test_library_updates_itself_without_rescan(env, monkeypatch):
    music, _, password = env
    monkeypatch.setenv("ORA_WATCH", "on")
    with TestClient(create_app()) as c:
        token = c.post("/api/auth/login", json=dict(username="admin", password=password)).json()["token"]
        h = {"Authorization": "Bearer " + token}
        status = lambda: c.get("/api/library/status", headers=h).json()
        first = status()
        assert first["watching"] is True and first["total_tracks"] == 0 and first["changed_at"] is None

        tmp = audio_file(music.parent / "staging" / "song.mp3", dict(title="Live", artist="Ora"))
        (music / "Remix1").mkdir()
        shutil.move(tmp, music / "Remix1" / "song.mp3")
        assert wait_for(lambda: status()["total_tracks"] == 1)
        assert status()["changed_at"] is not None
        folder = c.get("/api/folders", params=dict(path="Remix1"), headers=h)
        assert folder.status_code == 200 and "Live" in folder.text

        (music / "Remix1" / "song.mp3").unlink()
        assert wait_for(lambda: status()["total_tracks"] == 0)


def test_watch_can_be_switched_off(client, auth):
    assert client.get("/api/library/status", headers=auth).json()["watching"] is False
