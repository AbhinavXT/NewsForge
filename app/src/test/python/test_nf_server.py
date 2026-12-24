"""The phone's front door to TickerForge: who gets in, and what an import may replace."""
import sqlite3
import urllib.error
import urllib.request

import pytest

import nf_server

PORT = 5987


def get(path, **headers):
    request = urllib.request.Request(f"http://127.0.0.1:{PORT}{path}", headers=headers)
    try:
        with urllib.request.urlopen(request) as r:
            return r.status
    except urllib.error.HTTPError as e:
        return e.code


@pytest.fixture(scope="module", autouse=True)
def server():
    from app import config
    nf_server.start(str(config.PROJECT_ROOT), "k3y", "", "", PORT)


def test_only_the_app_gets_in():
    assert get("/") == 403
    assert get("/api/watchlist", Cookie="nf_key=wrong") == 403
    assert get("/api/watchlist", Cookie="nf_key=k3y") == 200
    assert get("/", Cookie="a=b; nf_key=k3y") == 200


def test_the_api_keeps_its_own_token():
    assert get("/nf/health", Cookie="nf_key=k3y") == 401
    assert get("/nf/health", Authorization="Bearer k3y") == 200


def test_import_replaces_data_and_keeps_the_old(tmp_path):
    from app import config, db
    with db.connect() as c:
        c.execute("INSERT INTO watchlist (tradingsymbol, exchange) VALUES ('OLD', 'NSE')")
    mac = tmp_path / "tickerforge.db"
    with sqlite3.connect(config.DB_PATH) as live, sqlite3.connect(mac) as out:
        live.backup(out)
        out.execute("UPDATE watchlist SET tradingsymbol='NEW'")
    nf_server.import_db(str(mac))

    def names(path):
        with sqlite3.connect(path) as c:
            return [r[0] for r in c.execute("SELECT tradingsymbol FROM watchlist")]
    assert names(config.DB_PATH) == ["NEW"]
    assert names(f"{config.DB_PATH}.before-import") == ["OLD"]

    nf_server.import_db(str(mac))
    assert names(f"{config.DB_PATH}.before-import") == ["OLD"]


def test_import_refuses_other_files(tmp_path):
    junk = tmp_path / "photo.db"
    junk.write_bytes(b"not a database" * 100)
    with pytest.raises(ValueError):
        nf_server.import_db(str(junk))


def test_start_revives_a_stopped_server():
    from app import config
    nf_server._server.should_exit = True
    nf_server._thread.join(10)
    assert not nf_server._thread.is_alive()
    nf_server.start(str(config.PROJECT_ROOT), "k3y", "", "", PORT)
    assert get("/", Cookie="nf_key=k3y") == 200
