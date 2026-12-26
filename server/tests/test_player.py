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
        self.pauses = []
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
            if args[0] == "pause":
                self.pauses.append(args[1])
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
    bad = client.post("/api/player/play", headers=auth, json={"track_ids": ids + ["t_" + "0"*64]})
    assert bad.status_code == 404
    assert client.get("/api/player", headers=auth).json()["queue"] == ids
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


def test_missing_songs_and_queue_version(client, auth, env, monkeypatch):
    player = client.app.state.player
    fake = FakeMpv()
    player.mpv.close()
    monkeypatch.setattr(player, "mpv", fake)
    monkeypatch.setattr(player, "reason", lambda: None)
    for name in "ABC":
        audio_file(env[0] / f"{name}.flac", {"title": name})
    client.post("/api/library/rescan", headers=auth)
    a, b, c = [t["id"] for t in client.get("/api/tracks", headers=auth).json()["items"]]
    missing = ["t_" + f"{i:064x}" for i in range(510)]
    ids = [a, *missing, b, c, a]

    def action(name, **body):
        response = client.post("/api/player/" + name, headers=auth, json=body or None)
        assert response.status_code == 200, response.text
        return response.json()

    state = action("play", track_ids=ids, allow_missing=True)
    version = state["queue_version"]
    assert state["queue"] == ids
    poll = client.get("/api/player", headers=auth, params={"known_queue": version}).json()
    assert "queue" not in poll and poll["index"] == 0 and poll["queue_version"] == version
    # Physisch nicht mehr vorhanden, aber noch im Katalog.
    (env[0] / "B.flac").unlink()
    state = action("next")
    assert state["track"]["id"] == c and state["queue_version"] == version
    assert action("previous")["index"] == 0
    fake.props["idle-active"] = True
    assert client.get("/api/player", headers=auth).json()["track"]["id"] == c
    assert action("next")["index"] == len(ids) - 1
    state = action("mode", repeat="all")
    assert action("next")["index"] == 0
    assert action("previous")["index"] == len(ids) - 1
    state = action("play", track_ids=[b, a], allow_missing=True, position_ms=123)
    assert state["index"] == 1 and state["position_ms"] == 0
    poll = client.get("/api/player", headers=auth, params={"known_queue": version}).json()
    assert poll["queue"] == [b, a] and poll["queue_version"] != version
    for bad, status in ((missing, 404), ([a, "falsch"], 422)):
        res = client.post("/api/player/play", headers=auth, json={"track_ids": bad, "allow_missing": True})
        assert res.status_code == status
        after = client.get("/api/player", headers=auth).json()
        assert after["queue"] == [b, a] and after["queue_version"] == state["queue_version"]
    # Auch bei „Alle wiederholen“ keine Endlosschleife, wenn alles verschwunden ist.
    (env[0] / "A.flac").unlink()
    assert action("next")["state"] == "stopped"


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
    result = client.post("/api/player/play", headers=auth, json={"track_ids": ids, "start_paused": True})
    assert result.status_code == 200 and result.json()["track"]["id"] == ids[0]
    assert result.json()["state"] == "paused"
    with player.lock:
        assert player.mpv.prop("pause") is True
    assert client.post("/api/player/resume", headers=auth).json()["state"] == "playing"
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


def test_mode_without_speaker(client, auth):
    r = client.post("/api/player/mode", headers=auth, json={"shuffle": True, "repeat": "all"})
    assert r.status_code == 200 and (r.json()["shuffle"], r.json()["repeat"]) == (True, "all")
    assert client.post("/api/player/mode", headers=auth, json={"repeat": "immer"}).status_code == 422
    assert client.get("/api/player", headers=auth).json()["repeat"] == "all"
    with TestClient(create_app()) as after:
        state = after.get("/api/player", headers=auth).json()
        assert (state["shuffle"], state["repeat"]) == (True, "all")


def test_shuffle_and_repeat(client, auth, env, monkeypatch):
    player = client.app.state.player
    fake = FakeMpv()
    player.mpv.close()
    monkeypatch.setattr(player, "mpv", fake)
    monkeypatch.setattr(player, "reason", lambda: None)
    for name in "ABCDEF":
        audio_file(env[0] / f"{name}.mp3", {"title": name})
    client.post("/api/library/rescan", headers=auth)
    ids = [t["id"] for t in client.get("/api/tracks", headers=auth).json()["items"]]
    def action(name, **body):
        r = client.post("/api/player/"+name, headers=auth, json=body or None)
        assert r.status_code == 200, r.text
        return r.json()
    action("play", track_ids=ids, start_index=2)
    state = action("mode", shuffle=True)
    assert state["queue"][0] == ids[2] and state["index"] == 0 and sorted(state["queue"]) == sorted(ids)
    action("next")
    current = player.queue[player.index]
    state = action("mode", shuffle=False)
    assert state["queue"] == ids and state["queue"][state["index"]] == current
    # Wiederholen: alle → am Ende wieder vorn; previous am Anfang → letzter Titel
    action("mode", repeat="all")
    action("play", track_ids=ids, start_index=5)
    assert action("next")["index"] == 0
    assert action("previous")["index"] == 5
    # Einer: natürliches Ende spielt denselben Titel erneut, next geht weiter
    action("mode", repeat="one")
    loaded = len(fake.loaded)
    with player.lock:
        player.advance(auto=True)
    assert player.index == 5 and len(fake.loaded) == loaded + 1
    action("play", track_ids=ids, start_index=4)
    assert action("next")["index"] == 5
    # Aus: Ende der Queue stoppt
    action("mode", repeat="off")
    action("play", track_ids=ids, start_index=5)
    with player.lock:
        player.advance(auto=True)
    assert player.state == "stopped"
    # Neue Queue bei aktivem Zufall startet mit dem gewählten Titel
    action("mode", shuffle=True)
    state = action("play", track_ids=ids, start_index=3)
    assert state["track"]["id"] == ids[3] and state["queue"][0] == ids[3] and sorted(state["queue"]) == sorted(ids)
    # Bearbeitete Warteschlange (keep_order) wird trotz Zufall nicht neu gemischt
    state = action("play", track_ids=ids[::-1], start_index=1, keep_order=True)
    assert state["queue"] == ids[::-1] and state["index"] == 1 and state["shuffle"] is True
    state = action("mode", shuffle=False)
    assert state["queue"] == ids[::-1] and state["index"] == 1


def test_paused_start_and_clear_queue(client, auth, env, monkeypatch):
    player = client.app.state.player
    player.mpv.close()
    fake = FakeMpv()
    monkeypatch.setattr(player, "mpv", fake)
    monkeypatch.setattr(player, "reason", lambda: None)
    audio_file(env[0] / "A.flac")
    client.post("/api/library/rescan", headers=auth)
    tid = client.get("/api/tracks", headers=auth).json()["items"][0]["id"]
    url = "/api/player/"
    body = {"track_ids": [tid], "position_ms": 350, "start_paused": True, "allow_missing": True}
    paused = client.post(url + "play", headers=auth, json=body).json()
    assert paused["state"] == "paused" and paused["position_ms"] == 350
    assert fake.pauses and all(fake.pauses)
    version = {"expected_queue_version": paused["queue_version"]}
    new = client.post(url + "play", headers=auth, json={**body, **version, "track_ids": [tid, tid]}).json()
    assert new["queue"] == [tid, tid]
    stale = client.post(url + "play", headers=auth, json={**body, **version})
    assert stale.status_code == 409 and stale.json()["code"] == "QUEUE_CHANGED"
    assert client.post(url + "clear", headers=auth).status_code == 422
    assert client.post(url + "clear", headers=auth, params=version).status_code == 409
    assert client.get(url.rstrip("/"), headers=auth).json()["state"] == "paused"
    stopped = client.post(url + "stop", headers=auth).json()
    assert stopped["queue"] == [tid, tid]
    version = {"expected_queue_version": stopped["queue_version"]}
    cleared = client.post(url + "clear", headers=auth, params=version).json()
    assert not cleared["queue"] and cleared["queue_version"] != stopped["queue_version"]
    assert player.store.get("queue")[0] == []
    assert client.post(url + "resume", headers=auth).json()["track"] is None


def test_listening_history_during_rescan(client, auth, env, monkeypatch):
    player = client.app.state.player
    player.mpv.close()
    monkeypatch.setattr(player, "mpv", FakeMpv())
    monkeypatch.setattr(player, "reason", lambda: None)
    song = audio_file(env[0] / "A.flac")
    client.post("/api/library/rescan", headers=auth)
    tid = client.get("/api/tracks", headers=auth).json()["items"][0]["id"]
    url = "/api/player/"
    body = {"track_ids": [tid], "start_paused": True}
    assert client.post(url + "play", headers=auth, json=body).is_success
    assert not client.get("/api/home", headers=auth).json()["recent"]
    for cmd in ("resume", "pause", "resume"):
        assert client.post(url + cmd, headers=auth).is_success
    with player.store.db() as db:
        assert db.execute("SELECT COUNT(*) FROM history").fetchone()[0] == 1
    assert client.post(url + "play", headers=auth, json=body).is_success
    song.unlink()
    assert client.post("/api/library/rescan", headers=auth).is_success
    assert client.post("/api/history", headers=auth, json={"track_id": tid}).status_code == 404
    # mpv hat die Datei schon geöffnet. Die Statistik darf den Start nicht verhindern.
    assert client.post(url + "resume", headers=auth).is_success
