import time

from fastapi.testclient import TestClient

from app.main import create_app
from conftest import audio_file


def test_speaker_unavailable(client, auth, monkeypatch):
    monkeypatch.setenv("ORA_SERVER_SPEAKER", "auto")
    monkeypatch.setattr("app.player.Path.glob", lambda *args: iter([]))
    state = client.get("/api/player", headers=auth)
    assert state.status_code == 200 and not state.json()["available"] and state.json()["reason"]
    r = client.post("/api/player/play", json={"track_ids":["t_0"]}, headers=auth)
    assert r.status_code == 503 and r.json()["code"] == "SPEAKER_UNAVAILABLE"


class FakeMpv:
    def __init__(self):
        self.running = False
        self.props = {}
        self.loaded = []
        self.starts = 0

    def start(self):
        if not self.running:
            self.starts += 1
        self.running = True

    def alive(self):
        return self.running

    def prop(self, key):
        return self.props.get(key)

    def command(self, name, *args, **kwargs):
        if name == "loadfile":
            self.loaded.append(args[0])
            self.props.update({"time-pos":0, "duration":60, "idle-active":False})
        elif name == "set_property":
            self.props[args[0]] = args[1]
        elif name == "seek":
            self.props["time-pos"] = args[0]
        elif name == "stop":
            self.props["idle-active"] = True

    def shutdown(self):
        self.running = False

    close = shutdown


def test_queue_and_crash_restart(client, auth, env, monkeypatch):
    player = client.app.state.player
    fake = FakeMpv()
    player.mpv.close()
    monkeypatch.setattr(player, "mpv", fake)
    monkeypatch.setattr(player, "reason", lambda: None)
    for name in ("A.mp3", "B.flac"):
        audio_file(env[0] / name)
    client.post("/api/library/rescan", headers=auth)
    ids = [t["id"] for t in client.get("/api/tracks", headers=auth).json()["items"]]
    def action(name, **body):
        r = client.post("/api/player/"+name, headers=auth, json=body or None)
        assert r.status_code == 200
        return r.json()
    assert action("play", track_ids=ids)["track"]["id"] == ids[0]
    assert fake.loaded == [str(env[0] / "A.mp3")]
    assert action("next")["index"] == 1
    assert action("seek", position_ms=4200)["position_ms"] == 4200
    assert action("previous")["index"] == 1
    assert action("previous")["index"] == 0
    assert action("pause")["state"] == "paused"
    fake.shutdown()
    assert client.get("/api/player", headers=auth).json()["state"] == "paused"
    assert fake.starts == 2
    assert action("toggle")["state"] == "playing"
    assert action("volume", volume=43)["volume"] == 43
    fake.props["idle-active"] = True
    deadline = time.monotonic() + 2
    while player.index == 0 and time.monotonic() < deadline:
        time.sleep(.025)
    assert player.index == 1
    fake.props["idle-active"] = True
    state = client.get("/api/player", headers=auth).json()
    assert state["state"] == "stopped" and state["track"] is None
    with TestClient(create_app()) as after:
        state = after.get("/api/player", headers=auth).json()
        assert (state["state"], state["queue"], state["index"], state["volume"]) == ("stopped", ids, 1, 43)


def test_real_mpv_with_null_output(client, auth, env, monkeypatch):
    import shutil
    import pytest
    if not shutil.which("mpv"):
        pytest.skip("Optionaler IPC-Test benötigt mpv.")
    monkeypatch.setenv("ORA_AUDIO_DEVICE", "null")
    player = client.app.state.player
    monkeypatch.setattr(player, "reason", lambda: None)
    audio_file(env[0] / "A.flac")
    audio_file(env[0] / "B.mp3")
    client.post("/api/library/rescan", headers=auth)
    ids = [t["id"] for t in client.get("/api/tracks", headers=auth).json()["items"]]
    result = client.post("/api/player/play", headers=auth, json={"track_ids":ids})
    assert result.status_code == 200 and result.json()["track"]["id"] == ids[0]
    assert client.post("/api/player/pause", headers=auth).json()["state"] == "paused"
    state = client.post("/api/player/seek", headers=auth, json={"position_ms":500}).json()
    assert state["position_ms"] == 500
    assert client.post("/api/player/resume", headers=auth).json()["state"] == "playing"
    observed = set()
    deadline = time.monotonic() + 6
    while time.monotonic() < deadline:
        with player.lock:
            observed.add(player.index)
            if player.state == "stopped":
                break
        time.sleep(.04)
    assert 1 in observed and player.state == "stopped"
