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


def test_compact_navigation(page):
    page.set_viewport_size({"width": 320, "height": 720})
    pw.expect(page.locator(".nav a:visible, .nav button:visible")).to_have_count(5)
    assert page.locator(".nav a:visible, .nav button:visible").evaluate_all(
        "items => items.every(el => el.offsetWidth >= 44 && el.offsetHeight >= 44 && el.scrollWidth <= el.clientWidth)")
    more = page.locator("#nav-more")
    more.click()
    pw.expect(page.locator("#dialog a")).to_have_count(5)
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
