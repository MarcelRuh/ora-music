"""Titelbilder mit echten, lokal erzeugten Audiodateien. Kein Netzwerkzugriff."""
import base64
import os
import threading
import time

import mutagen
import pytest
from fastapi.testclient import TestClient

from app import library
from app.main import create_app
from conftest import audio_file, embed, color_image


@pytest.mark.parametrize("ext", ["opus", "ogg", "m4a", "mp3"])
def test_embedded_download(client, env, auth, ext):
    path = audio_file(env[0] / f"Musik.{ext}")
    img = color_image(env[1] / "source.jpg", "red")
    embed(path, img)
    client.post("/api/library/rescan", headers=auth)
    track = client.get("/api/tracks", headers=auth).json()["items"][0]
    url = track["cover_url"]
    assert client.get(url).content == img.read_bytes()
    assert client.get(url.split("?")[0]).status_code == 401
    # Ältere Clients dürfen ihre gespeicherten Album-Links weiterverwenden.
    aid = track["album_id"]
    sig = client.app.state.store.sig(aid)
    assert client.get(f"/api/covers/{aid}?sig={sig}").content == img.read_bytes()


@pytest.mark.parametrize("old_folder_image", [False, True])
def test_upgrade_existing_opus_and_repair_cache(client, env, auth, old_folder_image, monkeypatch):
    folder = env[0] / "Downloads"
    path = audio_file(folder / "Titel.opus")
    img = color_image(env[1] / "source.jpg", "red")
    embed(path, img)
    original = path.read_bytes()
    if old_folder_image:
        color_image(folder / "folder.jpg", "green")
        audio_file(folder / "Z.opus")
    client.post("/api/library/rescan", headers=auth)
    track = client.get("/api/tracks", headers=auth).json()["items"][0]
    client.put("/api/favorites/" + track["id"], headers=auth)
    with client.app.state.store.db() as db:
        db.execute("DELETE FROM private_state WHERE key='artwork_version'")
        # Der alte Scan kannte nur das Ordnerbild bzw. kein Bild. Die Dateistempel bleiben gleich.
        db.execute("UPDATE tracks SET artwork=(SELECT artwork FROM tracks WHERE title='Z') WHERE id=?",
                   (track["id"],))
    started, resume = threading.Event(), threading.Event()
    real_read = library.read_tags

    def slow_read(*args):
        started.set()
        resume.wait(5)
        return real_read(*args)

    monkeypatch.setattr(library, "read_tags", slow_read)
    with TestClient(create_app()) as after:
        try:
            assert started.wait(3)
            assert after.get("/api/library/status", headers=auth).json()["scanning"]
            assert after.get("/api/favorites", headers=auth).json()["items"][0]["id"] == track["id"]
        finally:
            resume.set()
        deadline = time.monotonic() + 5
        while after.app.state.library.lock.locked():
            assert time.monotonic() < deadline
            time.sleep(0.01)
        song = after.get("/api/favorites", headers=auth).json()["items"][0]
        assert song["id"] == track["id"] and after.get(song["cover_url"]).content == img.read_bytes()
        assert after.post("/api/library/rescan", headers=auth).json()["updated"] == 0
        cid = song["cover_url"].split("?")[0].split("/")[-1]
        after.app.state.library.cover_path(cid).unlink()
        assert after.post("/api/library/rescan", headers=auth).json()["updated"] == 1
        assert after.get(song["cover_url"]).content == img.read_bytes()
        assert path.read_bytes() == original


def test_bad_tags_and_sidecar_changes(client, env, auth):
    path = audio_file(env[0] / "Titel.opus")
    tags = mutagen.File(path)
    tags["metadata_block_picture"] = ["broken!", "AA=="]
    tags.save()
    outside = color_image(env[1] / "outside.jpg", "blue")
    (env[0] / "Titel.jpg").symlink_to(outside)

    def scan():
        assert client.post("/api/library/rescan", headers=auth).status_code == 200
        return client.get("/api/tracks", headers=auth).json()["items"][0]["cover_url"]

    assert scan() is None
    shared = color_image(env[0] / "Cover.JPG", "red")
    common = scan()
    assert client.get(common).content == shared.read_bytes()
    own = color_image(env[0] / "Titel.JPEG", "green")
    specific = scan()
    assert specific != common and client.get(specific).content == own.read_bytes()
    own.unlink()
    assert scan() == common and client.get(specific).status_code == 404
    tags["coverart"] = [base64.b64encode(outside.read_bytes()).decode()]
    tags.save()
    assert client.get(scan()).content == outside.read_bytes()


def test_sidecar_fallback_and_retry(client, env, auth, monkeypatch):
    folder = env[0]
    audio_file(folder / "Titel.mp3")
    invalid = folder / "Titel.jpg"
    invalid.write_bytes(b"<html>not an image</html>")
    png = color_image(folder / "Titel.png", "green")
    common = color_image(folder / "cover.jpg", "red")

    def scan():
        assert client.post("/api/library/rescan", headers=auth).status_code == 200
        return client.get("/api/tracks", headers=auth).json()["items"][0]["cover_url"]

    assert client.get(scan()).content == png.read_bytes()
    png.unlink()
    assert client.get(scan()).content == common.read_bytes()
    invalid.unlink()
    own = color_image(invalid, "blue")
    real_open = os.open

    def no_access(path, *args, **kwargs):
        if path == own:
            raise PermissionError()
        return real_open(path, *args, **kwargs)

    with monkeypatch.context() as patch:
        patch.setattr(os, "open", no_access)
        original = common.read_bytes()
        common.unlink()
        assert client.get(scan()).content == original
    assert client.get(scan()).content == own.read_bytes()
    assert client.post("/api/library/rescan", headers=auth).json()["updated"] == 0
