"""Optionale Browser-Tests mit Playwright und Chromium, nur auf Loopback und mit Testdaten."""
import socket
import threading
import time

import pytest
import uvicorn

from app.main import create_app
from conftest import audio_file, embed, color_image

pw = pytest.importorskip("playwright.sync_api")
TITLE = "Morgenrot " + "Ä" * 90


@pytest.fixture
def page(env, request):
    tags = {"title": TITLE, "artist": "Test"}
    if getattr(request, "param", None) == "cover":
        path = audio_file(env[0] / "test.opus", tags)
        embed(path, color_image(env[0].parent / "thumbnail.jpg", "green"))
    else:
        audio_file(env[0] / "test.flac", tags)
    server = uvicorn.Server(uvicorn.Config(create_app(), access_log=False, log_level="error", ws="none"))
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        url = f"http://127.0.0.1:{sock.getsockname()[1]}"
        thread = threading.Thread(target=server.run, kwargs={"sockets": [sock]}, daemon=True)
        thread.start()
        try:
            deadline = time.monotonic() + 10
            while not server.started:
                assert thread.is_alive() and time.monotonic() < deadline, "Testserver startet nicht"
                time.sleep(0.02)
            with pw.sync_playwright() as playwright, playwright.chromium.launch() as browser:
                tab = browser.new_context(base_url=url).new_page()
                errors = []
                tab.on("pageerror", lambda exc: errors.append(str(exc)))
                tab.goto("/#/titel", wait_until="networkidle")
                tab.fill("#login-user", "admin")
                tab.fill("#login-pass", env[2])
                tab.click("#login-form button[type=submit]")
                tab.wait_for_selector(".play-btn", timeout=5000)
                yield tab
                assert not errors
        finally:
            server.should_exit = True
            thread.join(timeout=5)
            assert not thread.is_alive()


def test_main_views(page):
    for name in ("Ordner", "Alben", "Interpreten", "Warteschlange", "Favoriten", "Playlists",
                 "Downloads", "Verwaltung", "Titel"):
        page.locator(f'.nav a[href="#/{name.lower()}"]').click()
        pw.expect(page.locator("#view h1")).to_have_text(name)
        pw.expect(page.locator(".nav a[aria-current=page]")).to_have_count(1)


def test_live_search_and_skip_link(page):
    search = page.locator("#search")
    search.fill("Mor")
    pw.expect(page.locator("#view h1")).to_contain_text("Mor")
    assert search.evaluate("el => el === document.activeElement")
    page.keyboard.type("gen")
    pw.expect(page.locator("#view h1")).to_contain_text("Morgen")
    page.keyboard.press("Enter")
    pw.expect(page.locator("#view")).to_be_focused()
    page.locator(".skip").focus()
    page.keyboard.press("Enter")
    assert page.url.endswith("#/suche/Morgen")
    pw.expect(page.locator("#view")).to_be_focused()
    page.keyboard.press("/")
    pw.expect(search).to_be_focused()
    page.keyboard.press("Escape")
    pw.expect(page.locator("#view h1")).to_have_text("Suche")
    pw.expect(page.locator("#view .play-btn")).to_have_count(0)


def test_mobile_track_actions(page):
    for width in (1280, 760, 481, 360, 320):
        page.set_viewport_size({"width": width, "height": 740})
        assert page.locator("#view").evaluate("el => el.scrollWidth <= el.clientWidth"), width
        assert page.locator(".play-btn").bounding_box()["width"] >= 60, width
    pw.expect(page.locator(".narrow-op")).to_be_in_viewport(ratio=1)
    page.locator(".narrow-op").click()
    pw.expect(page.locator("#dialog")).to_be_visible()
    page.keyboard.press("Escape")
    pw.expect(page.locator(".narrow-op")).to_be_focused()


@pytest.mark.parametrize("page", ["cover"], indirect=True)
def test_song_image_in_rows_and_player(page):
    image = page.locator("tr.row .thumb img")
    pw.expect(image).to_have_js_property("naturalWidth", 64)
    url = image.get_attribute("src")
    page.locator('.nav a[href="#/interpreten"]').click()
    page.locator('#view a[href="#/interpret/Test"]').click()
    pw.expect(page.locator("#view .shelf .record img")).to_have_attribute("src", url)
    pw.expect(image).to_have_attribute("src", url)
    page.locator("tr.row .hide-s a").click()
    pw.expect(page.locator("tr.row td")).to_have_count(4)
    for width in (1280, 480, 360, 320):
        page.set_viewport_size({"width": width, "height": 740})
        pw.expect(image).to_be_visible()
        pw.expect(image).to_have_attribute("src", url)
        assert page.locator("#view").evaluate("el => el.scrollWidth <= el.clientWidth")
        assert page.locator(".play-btn").bounding_box()["width"] >= 60
    page.locator(".play-btn").click()
    now = page.locator("#now-cover img")
    pw.expect(now).to_have_attribute("src", url)
    pw.expect(now).to_have_js_property("naturalWidth", 64)
    page.locator("#now-cover").click()
    pw.expect(page.locator("#track-detail img")).to_have_attribute("src", url)
    assert page.locator("#dialog-body").evaluate("el => el.scrollWidth <= el.clientWidth")


def test_compact_navigation(page):
    page.set_viewport_size({"width": 320, "height": 720})
    pw.expect(page.locator(".nav a:visible, .nav button:visible")).to_have_count(5)
    assert page.locator(".nav a:visible, .nav button:visible").evaluate_all(
        "items => items.every(el => el.offsetWidth >= 44 && el.offsetHeight >= 44 && el.scrollWidth <= el.clientWidth)")
    more = page.locator("#nav-more")
    more.click()
    pw.expect(page.locator("#dialog a")).to_have_count(6)
    pw.expect(page.locator("#dialog a[href='#/start']")).to_be_visible()
    pw.expect(page.locator("#dialog a").first).to_be_focused()
    page.keyboard.press("Escape")
    pw.expect(more).to_be_focused()
    more.click()
    page.locator("#dialog").get_by_role("link", name="Favoriten").click()
    pw.expect(page.locator("#dialog")).to_be_hidden()
    pw.expect(page.locator("#view h1")).to_have_text("Favoriten")
    pw.expect(page.locator("#nav-more.active")).to_be_visible()
    page.set_viewport_size({"width": 1280, "height": 720})
    pw.expect(more).to_be_hidden()
    pw.expect(page.locator(".nav a[aria-current=page]")).to_have_text("Favoriten")


def test_album_uses_space_for_long_titles(page):
    page.set_viewport_size({"width": 1280, "height": 800})
    page.locator("tr.row .hide-s a").click()
    pw.expect(page.locator("tr.row td")).to_have_count(4)
    assert page.locator("tr.row").evaluate("row => row.cells[1].offsetWidth / row.offsetWidth") > 0.6


def test_playlist_duplicate_favorites(page):
    tid = page.locator("tr.row").get_attribute("data-id")
    response = page.request.post("/api/playlists", headers={"X-Ora-Web": "1"},
                                 data={"name": "Reise", "track_ids": [tid, tid]})
    assert response.ok
    page.goto("/#/playlist/" + response.json()["id"])
    hearts = page.locator(".fav")
    pw.expect(hearts).to_have_count(2)
    hearts.first.click()
    pw.expect(page.locator('.fav[aria-pressed="true"]')).to_have_count(2, timeout=2000)
    hearts.last.click()
    pw.expect(page.locator('.fav[aria-pressed="false"]')).to_have_count(2, timeout=2000)


def test_playlist_move_past_missing_track(page, env):
    headers = {"X-Ora-Web": "1"}
    audio_file(env[0] / "weg.flac", {"title": "Weg"})
    audio_file(env[0] / "ende.flac", {"title": "Ende"})
    assert page.request.post("/api/library/rescan", headers=headers).ok
    ids = {t["title"]: t["id"] for t in page.request.get("/api/tracks").json()["items"]}
    response = page.request.post("/api/playlists", headers=headers, data={
        "name": "Reise", "track_ids": [ids[TITLE], ids["Weg"], ids["Ende"]]})
    assert response.ok
    (env[0] / "weg.flac").rename(env[0] / "weg.bak")
    assert page.request.post("/api/library/rescan", headers=headers).ok
    page.goto("/#/playlist/" + response.json()["id"])
    pw.expect(page.locator(".play-btn")).to_have_text([TITLE, "Ende"])
    page.get_by_role("button", name="Nach unten", exact=True).first.click()
    pw.expect(page.locator(".play-btn")).to_have_text(["Ende", TITLE])


def test_play_pause_repeat_and_shuffle(page):
    page.click("#btn-repeat")
    page.click("#btn-repeat")
    pw.expect(page.locator("#btn-repeat")).to_have_attribute("aria-label", "Wiederholen: aktuellen Titel")
    page.click(".play-btn")
    page.wait_for_function("() => document.querySelector('#audio').currentTime > 0", timeout=5000)
    pw.expect(page.locator("#now-title")).to_have_text(TITLE)
    page.click("#btn-toggle")
    pw.expect(page.locator("#audio")).to_have_js_property("paused", True)
    page.click("#btn-shuffle")
    pw.expect(page.locator("#btn-shuffle")).to_have_attribute("aria-pressed", "true")
    page.click("#btn-prev")
    pw.expect(page.locator("#audio")).to_have_js_property("currentTime", 0)
    pw.expect(page.locator("#seek")).to_have_attribute("aria-valuetext", "0:00 von 0:01")


def test_queue_keeps_missing_and_duplicate_positions(page):
    tid = page.locator("tr.row").get_attribute("data-id")
    missing = ["t_" + f"{n:064x}" for n in range(3)]
    ids = [tid, *missing, tid, tid]
    page.evaluate("""queue => localStorage.setItem('ora.player', JSON.stringify({
        queue, index: 4, shuffle: true, order: [0,1,2,3,4,5], position: 500}))""", ids)
    tab = page.context.new_page()
    batches = []
    tab.on("request", lambda r: batches.append(r.post_data_json) if r.url.endswith("/tracks/resolve") else None)
    try:
        tab.goto("/#/warteschlange", wait_until="networkidle")
        pw.expect(tab.locator("tr.playing")).to_have_attribute("data-queue", "4")
        pw.expect(tab.locator("tr.unavailable")).to_have_count(3)
        assert batches == [{"track_ids": [tid]}, {"track_ids": missing}]
        tab.set_viewport_size({"width": 320, "height": 740})
        assert tab.locator("#view").evaluate("el => el.scrollWidth <= el.clientWidth")
        tab.locator("tr.playing [aria-label^='Weitere Aktionen']").click()
        tab.get_by_role("button", name="Nach unten").click()
        pw.expect(tab.locator("tr.playing")).to_have_attribute("data-queue", "5")
        state = tab.evaluate("JSON.parse(localStorage.getItem('ora.player'))")
        assert state["queue"] == ids and state["position"] == 500
        assert state["order"] == [0, 1, 2, 3, 5, 4]
        tab.click("#view .mode-shuffle")
        pw.expect(tab.locator("tr.playing")).to_have_attribute("data-queue", "4")
        tab.locator("tr.unavailable button").first.click()
        pw.expect(tab.locator("tr.playing")).to_have_attribute("data-queue", "3")
        tab.click("#btn-prev")
        pw.expect(tab.locator("tr.playing")).to_have_attribute("data-queue", "0")
    finally:
        tab.close()


def test_play_whole_library_and_page_queue(page):
    # Der erste Titel ist eine echte Datei. Weitere Katalogeinträge simulieren die zweite Seite.
    track = page.request.get("/api/tracks").json()["items"][0]
    ids = [track["id"]] + ["t_" + f"{i:064x}" for i in range(102)]
    page.route("**/api/tracks?*", lambda r: r.fulfill(json={"total": len(ids), "items": [track]}))
    page.route("**/api/tracks/ids", lambda r: r.fulfill(json={"track_ids": ids}))
    page.goto("/#/titel/1")
    page.get_by_role("button", name="Alle abspielen").click()
    pw.expect(page.locator("#now-title")).to_have_text(TITLE)
    page.click("#btn-toggle")
    page.goto("/#/warteschlange")
    pw.expect(page.locator("tr[data-queue]")).to_have_count(100)
    page.locator(".pager a").click()
    pw.expect(page.locator("tr[data-queue]")).to_have_count(3)
    pw.expect(page.locator("tr[data-queue]").first).to_have_attribute("data-queue", "100")
    page.get_by_role("link", name="Zum aktuellen Titel").click()
    pw.expect(page.locator("tr.playing")).to_have_attribute("data-queue", "0")
    assert page.evaluate("JSON.parse(localStorage.getItem('ora.player')).queue") == ids


def test_data_saver_applies_on_next_play_and_survives_reload(page):
    page.goto("/#/verwaltung")
    quality = page.locator("#browser-bitrate")
    pw.expect(quality).to_have_value("0")
    quality.select_option("128")
    page.reload()
    pw.expect(quality).to_have_value("128")
    page.goto("/#/titel")
    with page.expect_response("**/stream?bitrate=128", timeout=5000) as response:
        page.click(".play-btn")
    assert response.value.ok and response.value.headers["content-type"].startswith("audio/mpeg")
    page.wait_for_function("() => document.querySelector('#audio').currentTime > 0", timeout=5000)
    page.goto("/#/verwaltung")
    quality.select_option("0")
    assert page.locator("#audio").get_attribute("src").endswith("?bitrate=128")
    page.goto("/#/titel")
    with page.expect_response("**/stream", timeout=5000) as original:
        page.click(".play-btn")
    assert original.value.ok and "flac" in original.value.headers["content-type"]


def test_failed_catalog_lookup_keeps_current_queue(page):
    track = page.request.get("/api/tracks").json()["items"][0]
    page.click(".play-btn")
    pw.expect(page.locator("#now-title")).to_have_text(TITLE)
    page.click("#btn-toggle")
    page.route("**/api/tracks?*", lambda r: r.fulfill(json={"total": 101, "items": [track]}))
    page.route("**/api/tracks/ids", lambda r: r.fulfill(json={"track_ids": ["t_" + "f"*64]}))
    page.route("**/api/tracks/resolve", lambda r: r.fulfill(status=503, json={"detail": "Server ausgelastet"}))
    page.goto("/#/titel/1")
    pw.expect(page.get_by_role("button", name="Seite abspielen")).to_be_visible()
    page.get_by_role("button", name="Alle abspielen").click()
    pw.expect(page.locator("#toast")).to_have_text("Server ausgelastet")
    page.goto("/#/warteschlange")
    pw.expect(page.locator("tr.playing")).to_have_attribute("data-id", track["id"])
    assert page.evaluate("JSON.parse(localStorage.getItem('ora.player')).queue") == [track["id"]]


def test_queue_lookup_survives_edit(page):
    track = page.request.get("/api/tracks").json()["items"][0]
    second = dict(track, id="t_" + "e" * 64, title="Zweiter Titel")
    page.evaluate("""queue => localStorage.setItem('ora.player', JSON.stringify({
        queue, index: 0}))""", [track["id"], second["id"]])
    tab = page.context.new_page()
    pending = []
    try:
        tab.goto("/#/titel", wait_until="networkidle")
        tab.route("**/api/tracks/resolve", lambda route: pending.append(route))
        with tab.expect_request("**/api/tracks/resolve"):
            tab.click("#btn-next")
        tab.get_by_role("button", name="Als Nächstes abspielen").click(timeout=5000)
        pending[0].fulfill(json={"items": [second]})
        pw.expect(tab.locator("#now-title")).to_have_text("Zweiter Titel")
        saved = tab.evaluate("JSON.parse(localStorage.getItem('ora.player'))")
        assert saved["index"] == 2 and saved["queue"] == [track["id"], track["id"], second["id"]]
    finally:
        tab.close()


def test_server_handoff_and_compact_poll(request, monkeypatch):
    from test_player import FakeMpv

    monkeypatch.setattr("app.player.Mpv", FakeMpv)
    monkeypatch.setattr("app.player.Player.reason", lambda self: None)
    tab = request.getfixturevalue("page")
    tid = tab.locator("tr.row").get_attribute("data-id")
    ids = [tid, "t_" + "1" * 64, "t_" + "2" * 64, tid]
    tab.evaluate("""queue => localStorage.setItem('ora.player', JSON.stringify({
        queue, index: 0, position: 500}))""", ids)
    tab = tab.context.new_page()
    request.addfinalizer(tab.close)
    tab.goto("/#/warteschlange", wait_until="networkidle")
    pw.expect(tab.locator("tr.unavailable")).to_have_count(2)
    with tab.expect_response("**/api/player?known_queue=*", timeout=5000) as response:
        tab.select_option("#target", "server")
    state = response.value.json()
    assert state["position_ms"] == 500 and state["state"] == "paused"
    assert "queue" not in state and state["queue_version"]
    assert tab.request.get("/api/player").json()["queue"] == ids
    tab.click("#btn-next")
    pw.expect(tab.locator("tr.playing")).to_have_attribute("data-queue", "3")
    tab.locator("tr.unavailable button").first.click()
    pw.expect(tab.locator("tr.unavailable")).to_have_count(1)
    pw.expect(tab.locator("tr.playing")).to_have_attribute("data-queue", "2")
    tab.select_option("#target", "browser")
    pw.expect(tab.locator("#target")).to_be_enabled()
    assert tab.evaluate("JSON.parse(localStorage.getItem('ora.player')).queue") == [tid, ids[2], tid]
    pw.expect(tab.get_by_role("button", name="Leeren", exact=True)).to_be_visible()
    tab.locator("tr.unavailable button").click(timeout=5000)
    pw.expect(tab.locator("tr.unavailable")).to_have_count(0)
    assert tab.request.get("/api/player").json()["queue"] == [tid, ids[2], tid]


def test_catalog_change_does_not_clear_loaded_metadata(page, env):
    page.click(".play-btn")
    page.wait_for_function("() => document.querySelector('#audio').currentTime > 0", timeout=5000)
    page.click("#btn-toggle")
    page.goto("/#/warteschlange")
    pw.expect(page.locator("tr.playing")).to_have_count(1)
    (env[0] / "test.flac").rename(env[0] / "test.bak")
    assert page.request.post("/api/library/rescan", headers={"X-Ora-Web": "1"}).ok
    pw.expect(page.locator("tr.unavailable")).to_have_count(1, timeout=8000)
    page.click("#btn-repeat")
    pw.expect(page.locator("#now-title")).to_have_text(TITLE)
    pw.expect(page.locator("#seek")).to_be_enabled()


def test_missing_stream_error(page):
    page.route("**/stream", lambda route: route.fulfill(status=404, body=""))
    page.click(".play-btn")
    page.wait_for_function("() => document.querySelector('#audio').error !== null", timeout=5000)
    pw.expect(page.locator("#toast")).to_have_text("Der Titel ist nicht erreichbar oder der Browser unterstützt das Format nicht.")


def test_resume_before_metadata(page):
    tid = page.locator("tr.row").get_attribute("data-id")
    page.evaluate("""id => localStorage.setItem('ora.player',
        JSON.stringify({queue: [id], index: 0, position: 500}))""", tid)
    # Neuer Tab im selben Profil. Während des Ladens darf kein Speichern auf 0 zurücksetzen.
    tab = page.context.new_page()
    tab.route("**/stream*", lambda route: None)
    try:
        tab.goto("/#/titel", wait_until="networkidle")
        with tab.expect_request("**/stream*"):
            tab.click("#btn-toggle")
        assert tab.evaluate("JSON.parse(localStorage.getItem('ora.player')).position") == 500
    finally:
        tab.close()


def test_paused_handoff_and_last_removal(request, monkeypatch):
    from test_player import FakeMpv

    monkeypatch.setattr("app.player.Mpv", FakeMpv)
    monkeypatch.setattr("app.player.Player.reason", lambda self: None)
    first = request.getfixturevalue("page")
    tid = first.locator("tr.row").get_attribute("data-id")
    first.evaluate("""id => localStorage.setItem('ora.player', JSON.stringify({
        queue: [id], index: 0, position: 500}))""", tid)
    tab = first.context.new_page()
    request.addfinalizer(tab.close)
    tab.goto("/#/warteschlange", wait_until="networkidle")
    with tab.expect_response("**/api/player/play", timeout=5000) as response:
        tab.select_option("#target", "server")
    assert response.value.json()["state"] == "paused"
    pw.expect(tab.locator("#target")).to_be_enabled()
    pw.expect(tab.get_by_role("button", name="Stoppen", exact=True)).to_be_visible()
    tab.get_by_role("button", name="Aus der Warteschlange entfernen", exact=True).click(timeout=5000)
    pw.expect(tab.locator("#view .empty")).to_contain_text("Warteschlange ist leer")
    assert tab.request.get("/api/player").json()["queue"] == []


def test_stale_playlist_view(page):
    tid = page.locator("tr.row").get_attribute("data-id")
    headers = {"X-Ora-Web": "1"}
    playlist = page.request.post("/api/playlists", headers=headers,
                                 data={"name": "Fahrt", "track_ids": [tid] * 3}).json()
    base = "/api/playlists/" + playlist["id"]
    page.goto("/#/playlist/" + playlist["id"])
    rows = page.locator("#view .play-btn")
    pw.expect(rows).to_have_count(3)
    assert page.request.delete(base + "/tracks/0", headers=headers).ok
    remove = page.get_by_role("button", name="Aus der Playlist entfernen", exact=True).first
    with page.expect_response("**/tracks/0*", timeout=5000) as response:
        remove.click(timeout=5000)
    assert response.value.status == 409
    pw.expect(rows).to_have_count(2)
    remove.click(timeout=5000)
    pw.expect(rows).to_have_count(1)


def test_album_filter_survives_rescan(page, env):
    page.goto("/#/alben")
    field = page.get_by_role("searchbox", name="Alben filtern")
    field.fill("Frisch", timeout=5000)
    records = page.locator("#view .record:visible")
    pw.expect(records).to_have_count(0)
    audio_file(env[0] / "neu.flac", {"album": "Frisch", "artist": "Test"})
    assert page.request.post("/api/library/rescan", headers={"X-Ora-Web": "1"}).ok
    pw.expect(records).to_have_count(1, timeout=8000)
    pw.expect(field).to_be_focused()
    pw.expect(field).to_have_value("Frisch")
    field.fill("")
    pw.expect(records).to_have_count(2)


def test_old_tab_preserves_newer_queue(page):
    page.locator(".play-btn").click()
    page.wait_for_function("() => document.querySelector('audio').readyState >= 1", timeout=5000)
    page.locator("audio").evaluate("el => el.pause()")
    with page.context.new_page() as other:
        other.goto("/#/warteschlange")
        other.get_by_role("button", name="Leeren", exact=True).click(timeout=5000)
        pw.expect(other.locator("#view .empty")).to_contain_text("Warteschlange ist leer")
        page.goto("about:blank")
        assert other.evaluate("JSON.parse(localStorage.getItem('ora.player')).queue") == []


def test_wait_for_server_queue_before_edit(request, monkeypatch):
    from test_player import FakeMpv

    monkeypatch.setattr("app.player.Mpv", FakeMpv)
    monkeypatch.setattr("app.player.Player.reason", lambda self: None)
    page = request.getfixturevalue("page")
    tid = page.locator("tr.row").get_attribute("data-id")
    page.evaluate("""id => localStorage.setItem('ora.player', JSON.stringify({
        target: 'server', queue: [id, id], index: 0}))""", tid)
    with page.context.new_page() as tab:
        tab.route("**/api/player", lambda route: route.abort())
        tab.goto("/#/warteschlange", wait_until="networkidle")
        tab.get_by_role("button", name="Aus der Warteschlange entfernen", exact=True).first.click(timeout=5000)
        pw.expect(tab.locator("#toast")).to_contain_text("Warteschlange", timeout=2500)
        assert page.request.get("/api/player").json()["queue"] == []
        # Der Server liefert später genau dieselbe Liste wie der lokale Speicher.
        assert page.request.post("/api/player/play", headers={"X-Ora-Web": "1"},
                                 data={"track_ids": [tid, tid], "start_index": 0}).ok
        with tab.expect_response("**/api/player?known_queue=*", timeout=5000):
            tab.unroute("**/api/player")
        tab.get_by_role("button", name="Aus der Warteschlange entfernen", exact=True).first.click(timeout=5000)
        pw.expect(tab.locator("tr[data-queue]")).to_have_count(1)


def test_old_tab_automatic_next_preserves_newer_queue(page):
    tid = page.locator("tr.row").get_attribute("data-id")
    page.evaluate("""id => localStorage.setItem('ora.player', JSON.stringify({
        queue: [id, id], index: 0}))""", tid)
    with page.context.new_page() as tab:
        tab.goto("/#/warteschlange", wait_until="networkidle")
        tab.click("#btn-toggle")
        tab.wait_for_function("() => document.querySelector('audio').readyState >= 1", timeout=5000)
        tab.locator("audio").evaluate("a => a.pause()")
        page.evaluate("localStorage.setItem('ora.player', JSON.stringify({queue: [], index: -1}))")
        tab.locator("audio").evaluate("a => a.dispatchEvent(new Event('ended'))")
        pw.expect(tab.locator("tr.playing")).to_have_attribute("data-queue", "1")
        assert page.evaluate("JSON.parse(localStorage.getItem('ora.player')).queue") == []


def test_volume_from_second_tab_keeps_resume_position(page):
    page.click(".play-btn")
    page.wait_for_function("() => document.querySelector('audio').readyState >= 1", timeout=5000)
    page.locator("audio").evaluate("a => a.pause()")
    saved = page.evaluate("""() => {
        const previous = JSON.parse(localStorage.getItem('ora.player'));
        localStorage.setItem('ora.player', JSON.stringify({...previous, volume: 27}));
        document.querySelector('audio').currentTime = 0.4;
        window.dispatchEvent(new Event('pagehide'));
        window.dispatchEvent(new Event('pagehide'));
        return JSON.parse(localStorage.getItem('ora.player'));
    }""")
    assert saved["volume"] == 27 and saved["position"] == 400


def test_rapid_playlist_removals(page):
    tid = page.locator("tr.row").get_attribute("data-id")
    playlist = page.request.post("/api/playlists", headers={"X-Ora-Web": "1"},
                                 data={"name": "Fahrt", "track_ids": [tid] * 3}).json()
    page.goto("/#/playlist/" + playlist["id"])
    remove = page.get_by_role("button", name="Aus der Playlist entfernen", exact=True)
    pw.expect(remove).to_have_count(3)
    remove.evaluate_all("buttons => { buttons[0].click(); buttons[2].click(); }")
    pw.expect(remove).to_have_count(1)


def test_rapid_server_queue_edits(request, monkeypatch):
    from test_player import FakeMpv

    monkeypatch.setattr("app.player.Mpv", FakeMpv)
    monkeypatch.setattr("app.player.Player.reason", lambda self: None)
    tab = request.getfixturevalue("page")
    tab.select_option("#target", "server")
    pw.expect(tab.locator("#target")).to_be_enabled()
    add = tab.get_by_role("button", name="Zur Warteschlange hinzufügen", exact=True)
    with tab.expect_request("**/api/player/play", timeout=5000) as first:
        add.evaluate("button => { button.click(); button.click(); }")
    assert first.value.post_data_json["expected_queue_version"]
    tab.goto("/#/warteschlange")
    remove = tab.get_by_role("button", name="Aus der Warteschlange entfernen", exact=True)
    pw.expect(remove).to_have_count(2)
    remove.evaluate_all("buttons => { buttons[0].click(); buttons[1].click(); }")
    pw.expect(tab.locator("#view .empty")).to_contain_text("Warteschlange ist leer")


def test_large_artwork_and_signout(page):
    page.locator(".play-btn").click()
    page.locator("#now-cover").click(timeout=4000)
    detail = page.get_by_role("dialog", name="Jetzt läuft")
    pw.expect(detail).to_contain_text(TITLE)
    pw.expect(detail.locator(".vinyl")).to_be_visible()
    page.keyboard.press("Escape")
    pw.expect(page.locator("#now-cover")).to_be_focused()
    page.goto("/#/verwaltung")
    page.get_by_role("button", name="Abmelden", exact=True).first.click(timeout=4000)
    pw.expect(page.locator("#login")).to_be_visible()
    assert page.locator("#view").inner_html() == ""
    assert page.locator("#dialog-body").inner_html() == ""
    assert page.locator("audio").get_attribute("src") is None
    assert page.evaluate("() => !navigator.mediaSession?.metadata")
    page.locator("#login-pass").fill("Test")
    page.get_by_role("button", name="Passwort anzeigen").click(timeout=4000)
    pw.expect(page.locator("#login-pass")).to_have_attribute("type", "text")
    page.get_by_role("button", name="Passwort verbergen").click()
    pw.expect(page.locator("#login-pass")).to_have_attribute("type", "password")


def test_album_layout_and_filter_reset(page):
    page.goto("/#/alben")
    page.set_viewport_size({"width": 320, "height": 720})
    switch = page.get_by_role("button", name="Listenansicht")
    switch.click(timeout=4000)
    page.reload()
    pw.expect(switch).to_have_attribute("aria-pressed", "true")
    assert page.locator("#view").evaluate("el => el.scrollWidth <= el.clientWidth")
    field = page.get_by_role("searchbox", name="Alben filtern")
    field.fill("Kein Album")
    pw.expect(page.locator("#view [role=status]")).to_contain_text("0 von 1")
    page.get_by_role("button", name="Filter löschen").click()
    pw.expect(field).to_be_focused()
    pw.expect(page.locator(".shelf .record")).to_be_visible()


def test_session_ended_and_login_again(page, env):
    page.locator(".play-btn").click()
    pw.expect(page.locator("#now-title")).to_have_text(TITLE)
    assert page.request.post("/api/auth/logout", headers={"X-Ora-Web": "1"}).status == 204
    page.goto("/#/favoriten")
    pw.expect(page.locator("#login")).to_be_visible()
    pw.expect(page.locator("#now-title")).to_be_empty()
    assert page.locator("audio").get_attribute("src") is None
    page.fill("#login-pass", env[2])
    page.click("#login-form button[type=submit]")
    pw.expect(page.locator("#now-title")).to_have_text(TITLE)
    assert page.locator("audio").evaluate("el => el.paused")


def test_personal_dashboard(page):
    page.goto('/#/start')
    pw.expect(page.locator('#view h1')).to_contain_text("admin")
    page.locator('#view .start-play').first.click()
    pw.expect(page.locator('#now-title')).to_have_text(TITLE)
    page.locator('#now-cover').click()
    page.select_option('#sleep', '15')
    page.select_option('#blend', '3')
    pw.expect(page.locator('#timer-status')).to_contain_text('15')
    page.locator('#dialog-close').click()
    page.goto('/#/mixe')
    page.fill('#mix-name', 'Meine Auswahl')
    page.get_by_role('button', name='Mix speichern').click()
    pw.expect(page.locator('.saved-mix').first).to_contain_text('Meine Auswahl')
    for route in ['start', 'mixe', 'rueckblick', 'pflege']:
        page.goto('/#/'+route)
        page.wait_for_selector('#view h1', timeout=5000)
        for width in [1280, 760, 360, 320]:
            page.set_viewport_size(dict(width=width, height=740))
            assert page.locator('#view').evaluate('el => el.scrollWidth <= el.clientWidth'), (route, width)


def test_listener_switch(page):
    page.goto('/#/pflege')
    page.fill('#new-user', 'lea', timeout=3500)
    page.fill('#new-pass', 'super-password')
    page.get_by_role('button', name='Konto anlegen').click()
    pw.expect(page.locator('#account-list')).to_contain_text('lea')
    page.goto('/#/verwaltung')
    page.locator('.head').get_by_role('button', name='Abmelden').click()
    page.fill('#login-user', 'lea')
    pw.expect(page.locator('#login-user')).to_have_value('lea')
    page.fill('#login-pass', 'super-password')
    page.click('#login-form button[type=submit]')
    pw.expect(page.locator('#view h1')).to_have_text('Mein Konto')
    pw.expect(page.locator('[data-nav=downloads]')).not_to_be_visible()
    pw.expect(page.locator('#target')).not_to_be_visible()
    page.goto('/#/pflege')
    pw.expect(page.locator('#new-user')).to_have_count(0)
    page.goto('/#/start')
    pw.expect(page.locator('#view h1')).to_contain_text('lea')


def test_continue_from_device_and_fade(page):
    tid = page.request.get('/api/tracks/ids').json()['track_ids'][0]
    body = dict(track_ids=[tid]*3, index=1, position_ms=220, device='Telefon')
    assert page.request.put('/api/handoff', headers={'X-Ora-Web':'1'}, data=body).ok
    page.goto('/#/start')
    pw.expect(page.locator('.feature .eyebrow')).to_contain_text('Telefon')
    page.evaluate("""() => {
        const OriginalAudio = Audio;
        window.prepared = [];
        window.Audio = class extends OriginalAudio {
          constructor() { super(); window.prepared.push(this); }
        };
    }""")
    page.locator('.start-play').click()
    page.wait_for_function("() => document.querySelector('#audio').currentTime >= 0.2", timeout=3500)
    page.locator('#audio').evaluate("a => a.pause()")
    page.locator('#now-cover').click()
    page.select_option('#blend', '2')
    page.locator('#full-toggle').click()
    page.wait_for_function("""() => prepared.some(a => !a.paused && a.volume > 0 && !a.isConnected)
         && !document.querySelector('#audio').paused""", timeout=4000)
    page.wait_for_function("() => prepared.some(a => a.isConnected)", timeout=4000)
    page.locator('#audio').evaluate("a => a.pause()")
    saved = page.evaluate("JSON.parse(localStorage.getItem('ora.player'))")
    assert saved['index'] == 2 and saved['queue'] == [tid]*3
    assert page.request.get('/api/home').json()['recent'][0]['id'] == tid


def test_catalog_edit_and_restore(page):
    page.locator('.narrow-op').first.click(timeout=4000)
    page.get_by_role('button', name='Titel bearbeiten').click()
    page.locator('#dialog input').first.fill('Neu')
    page.locator('#dialog button[type=submit]').click()
    pw.expect(page.locator('.play-btn')).to_have_text('Neu')
    page.goto('/#/pflege')
    page.get_by_role('button', name='Diagnose starten').click()
    pw.expect(page.locator('.care')).to_contain_text('Datenbank · ok')
    page.get_by_role('button', name='Jetzt sichern').click()
    pw.expect(page.locator('.care')).to_contain_text('Manuell')

def test_sleep_fades_then_pauses(page):
    page.locator('.play-btn').click()
    page.wait_for_function("() => !document.querySelector('#audio').paused")
    level = page.locator('#audio').evaluate("a => { a.loop = true; return a.volume; }")
    page.locator('#now-cover').click()
    page.select_option('#sleep', '5')
    page.evaluate("() => { const now = Date.now(); Date.now = () => now + 292500; }")
    page.wait_for_function("""level => {
        const a = document.querySelector('#audio');
        return !a.paused && a.volume > level * 0.35 && a.volume < level * 0.65;
    }""", arg=level, timeout=3000)
    page.evaluate("() => { const now = Date.now(); Date.now = () => now + 8000; }")
    page.wait_for_function("() => document.querySelector('#audio').paused", timeout=3000)
    pw.expect(page.locator('#sleep')).to_have_value('0')
    assert page.locator('#audio').evaluate("a => a.volume") == pytest.approx(level)


@pytest.mark.parametrize("page", ["cover"], indirect=True)
def test_touch_queue_and_player(page):
    page.set_viewport_size({"width": 360, "height": 740})
    tid = page.locator("tr.row").get_attribute("data-id")
    page.evaluate("""id => localStorage.setItem('ora.player', JSON.stringify({
        queue: [id,id], index: 0, position: 0}))""", tid)
    page.goto("/#/warteschlange")
    page.reload(wait_until="networkidle")
    session = page.context.new_cdp_session(page)
    session.send("Emulation.setTouchEmulationEnabled", {"enabled": True})

    def drag(selector, left):
        el = page.locator(selector)
        el.scroll_into_view_if_needed()
        box = el.bounding_box()
        y = box["y"] + box["height"] / 2
        for n in range(7):
            x = 225 - n * 22 if left else 93 + n * 22
            session.send("Input.dispatchTouchEvent", {
                "type": "touchMove" if n else "touchStart", "touchPoints": [{"x": x, "y": y}]
            })
        session.send("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})

    color = page.evaluate("document.documentElement.style.getPropertyValue('--album-tint')")
    red, green, blue = map(int, color.split())
    assert green > max(red, blue)
    drag("tr.playing .cell-track", True)
    pw.expect(page.locator("tr.playing")).to_have_attribute("data-queue", "1")
    page.locator("#now-cover").click()
    drag("#track-detail .artwork", False)
    page.wait_for_function("() => JSON.parse(localStorage.getItem('ora.player')).index === 0", timeout=2500)


def test_reset_listener_password(page):
    assert page.request.post("/api/admin/users", headers={"X-Ora-Web": "1"},
                             data={"username": "sam", "password": "before123"}).ok
    tab = page.context.browser.new_context(base_url=page.url.split('/#')[0])
    try:
        assert tab.request.post("/api/auth/session", headers={"X-Ora-Web": "1"},
                                data={"username": "sam", "password": "before123"}).ok
        page.set_viewport_size(dict(width=320, height=720))
        page.goto("/#/pflege")
        page.locator("#account-list").get_by_role("button", name="Passwort setzen").click(timeout=2500)
        page.fill("#dialog input[type=password]", "after123")
        page.click("#dialog button[type=submit]")
        pw.expect(page.locator("#dialog")).not_to_be_visible()
        assert tab.request.get("/api/auth/me").status == 401
        assert tab.request.post("/api/auth/login", data={"username": "sam", "password": "after123"}).ok
        assert page.request.get("/api/auth/me").json()["role"] == "admin"
        assert page.locator("#view").evaluate("el => el.scrollWidth <= el.clientWidth")
    finally:
        tab.close()
