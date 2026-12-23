import hashlib
import json
import os

import pytest
from fastapi.testclient import TestClient

from app.main import create_app

APK = b"PK\x03\x04 fake apk " + bytes(range(256)) * 50


@pytest.fixture
def apk_dir(env, tmp_path, monkeypatch):
    folder = tmp_path / "apk"
    folder.mkdir()
    monkeypatch.setenv("ORA_APK_DIR", str(folder))
    return folder


def release(folder, data=APK, **meta):
    (folder / "ora-music.apk").write_bytes(data)
    values = dict(version_code=3, version_name="1.2.0", sha256=hashlib.sha256(data).hexdigest())
    values.update(meta)
    (folder / "release.json").write_text(json.dumps(values))


@pytest.fixture
def app_client(apk_dir):
    with TestClient(create_app()) as c:
        yield c


@pytest.fixture
def token(app_client, env):
    r = app_client.post("/api/auth/login", json={"username": "admin", "password": env[2]})
    return {"Authorization": "Bearer " + r.json()["token"]}


@pytest.mark.parametrize("route", ["/api/app/latest", "/api/app/apk"])
def test_auth_required(app_client, apk_dir, route):
    release(apk_dir)
    assert app_client.get(route).status_code == 401


def test_no_release(app_client, apk_dir, token):
    for route in ("/api/app/latest", "/api/app/apk"):
        r = app_client.get(route, headers=token)
        assert r.status_code == 404 and r.json()["code"] == "NO_APP_RELEASE"
    (apk_dir / "release.json").write_text(json.dumps(dict(version_code=3, version_name="1.2.0", sha256="")))
    assert app_client.get("/api/app/latest", headers=token).status_code == 404


def test_latest_and_download(app_client, apk_dir, token):
    release(apk_dir)
    info = app_client.get("/api/app/latest", headers=token).json()
    assert info == dict(version_code=3, version_name="1.2.0", size=len(APK), sha256=hashlib.sha256(APK).hexdigest())
    r = app_client.get("/api/app/apk", headers=token)
    assert r.status_code == 200 and r.content == APK
    assert r.headers["content-type"] == "application/vnd.android.package-archive"
    assert 'filename="ORA-Music-1.2.0.apk"' in r.headers["content-disposition"]
    assert r.headers["cache-control"] == "no-store"


def test_new_release_is_picked_up(app_client, apk_dir, token):
    release(apk_dir)
    assert app_client.get("/api/app/latest", headers=token).json()["version_code"] == 3
    newer = APK + b"neu"
    release(apk_dir, newer, version_code=4, version_name="1.3.0")
    info = app_client.get("/api/app/latest", headers=token).json()
    assert info["version_code"] == 4 and info["sha256"] == hashlib.sha256(newer).hexdigest()


def test_empty_apk_is_not_offered(app_client, apk_dir, token):
    release(apk_dir, data=b"")
    assert app_client.get("/api/app/latest", headers=token).status_code == 404


def test_replaced_apk_same_size_and_mtime_is_checked(app_client, apk_dir, token):
    release(apk_dir)
    assert app_client.get("/api/app/latest", headers=token).status_code == 200
    apk = apk_dir / "ora-music.apk"
    previous = apk.stat()
    replacement = apk.with_suffix(".tmp")
    replacement.write_bytes(APK[:-1] + b"!")
    os.utime(replacement, ns=(previous.st_atime_ns, previous.st_mtime_ns))
    replacement.replace(apk)
    assert app_client.get("/api/app/latest", headers=token).status_code == 404
    assert app_client.get("/api/app/apk", headers=token).status_code == 404


def test_checksum_mismatch_is_not_offered(app_client, apk_dir, token):
    release(apk_dir, sha256="0" * 64)
    assert app_client.get("/api/app/latest", headers=token).status_code == 404
    assert app_client.get("/api/app/apk", headers=token).status_code == 404


@pytest.mark.parametrize("meta", [dict(version_code=0), dict(version_code="3"), dict(version_code=True),
                                  dict(version_name="1.2 <x>"), dict(sha256="kaputt")])
def test_invalid_release_json(app_client, apk_dir, token, meta):
    release(apk_dir, **meta)
    assert app_client.get("/api/app/latest", headers=token).status_code == 404


def test_without_sha_in_release_json(app_client, apk_dir, token):
    release(apk_dir, sha256=None)
    info = app_client.get("/api/app/latest", headers=token).json()
    assert info["sha256"] == hashlib.sha256(APK).hexdigest()


def test_web_cookie_download(app_client, apk_dir, env):
    release(apk_dir)
    r = app_client.post("/api/auth/session", json={"username": "admin", "password": env[2]})
    assert r.status_code == 200
    assert app_client.get("/api/app/apk").content == APK
