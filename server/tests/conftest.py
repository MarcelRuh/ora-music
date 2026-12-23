import secrets
import subprocess

import pytest
from fastapi.testclient import TestClient

from yt_dlp import YoutubeDL
from yt_dlp.postprocessor.embedthumbnail import EmbedThumbnailPP

from app.main import create_app


def audio_file(path, tags=None):
    path.parent.mkdir(parents=True, exist_ok=True)
    command = ["ffmpeg", "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i",
               "sine=frequency=440:duration=1"]
    for key, value in (tags or {}).items():
        command.extend(["-metadata", f"{key}={value}"])
    subprocess.run(command + [str(path)], check=True)
    return path


def color_image(path, color):
    subprocess.run(["ffmpeg", "-nostdin", "-loglevel", "error", "-f", "lavfi", "-i",
                    f"color={color}:s=64x64:d=0.1", "-frames:v", "1", str(path)], check=True)
    return path


def embed(path, image):
    # Derselbe Nachbearbeitungsschritt wie bei --embed-thumbnail, ohne YouTube-Aufruf.
    with YoutubeDL({"quiet": True}) as ydl:
        EmbedThumbnailPP(ydl, already_have_thumbnail=True).run({
            "filepath": str(path), "ext": path.suffix[1:],
            "thumbnails": [{"filepath": str(image), "url": image.as_uri()}],
        })


@pytest.fixture
def env(tmp_path, monkeypatch):
    music, data = tmp_path / "music", tmp_path / "data"
    music.mkdir()
    password = secrets.token_urlsafe(24)
    for k in ("ORA_ADMIN_PASSWORD_FILE",):
        monkeypatch.delenv(k, raising=False)
    for k, v in dict(ORA_ADMIN_USER="admin", ORA_ADMIN_PASSWORD=password, ORA_SCAN_INTERVAL="0", ORA_WATCH="off",
                     ORA_DATA_DIR=str(data), ORA_MUSIC_DIR=str(music), ORA_SERVER_SPEAKER="off", ORA_LOUDNESS="off").items():
        monkeypatch.setenv(k, v)
    return music, data, password


@pytest.fixture
def client(env):
    with TestClient(create_app()) as c:
        yield c


@pytest.fixture
def auth(client, env):
    response = client.post("/api/auth/login", json=dict(username="admin", password=env[2]))
    assert response.status_code == 200
    return {"Authorization": "Bearer " + response.json()["token"]}
