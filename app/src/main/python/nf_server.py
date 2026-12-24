"""Runs TickerForge inside the app, for its own WebView and its own HTTP client.

On a Mac the web UI has no login, because only its owner can reach loopback. On a phone
every installed app can, so here each request must carry the key the app made for this run.
"""
import hmac
import os
import threading
import time
from http.cookies import CookieError, SimpleCookie

COOKIE = "nf_key"
_server = None
_thread = None


def allowed(scope, key: str) -> bool:
    """Whether the request carries the app's cookie."""
    raw = b"; ".join(v for k, v in scope.get("headers", []) if k == b"cookie")
    try:
        got = SimpleCookie(raw.decode("latin-1")).get(COOKIE)
    except CookieError:
        return False
    return got is not None and hmac.compare_digest(got.value.encode(), key.encode())


def guard(web, api, key: str):
    """/nf/* checks its own bearer token; everything else needs the cookie."""
    async def app(scope, receive, send):
        if scope["path"].startswith("/nf/"):
            await api(scope, receive, send)
        elif allowed(scope, key):
            await web(scope, receive, send)
        elif scope["type"] == "websocket":
            await send({"type": "websocket.close", "code": 1008})
        else:
            await send({"type": "http.response.start", "status": 403,
                        "headers": [(b"content-type", b"text/plain")]})
            await send({"type": "http.response.body", "body": b"Open TickerForge from NewsForge."})
    return app


def set_keys(api_key: str, api_secret: str) -> None:
    from app import config
    config.KITE_API_KEY, config.KITE_API_SECRET = api_key, api_secret


def start(home: str, key: str, api_key: str, api_secret: str, port: int = 5000) -> None:
    """Starts the server once and returns when it is answering; raises when it cannot."""
    global _server, _thread
    # uvicorn leaves `started` set after it stops, so ask the thread.
    if _thread is None or not _thread.is_alive():
        os.environ["TICKERFORGE_HOME"] = home
        os.environ["NF_API_TOKEN"] = key
        os.environ["NF_PUSH"] = "0"  # the app is the phone these pushes were for
        os.makedirs(home, exist_ok=True)

        import uvicorn
        from app import db, nfapi, server
        db.init()
        _server = uvicorn.Server(uvicorn.Config(
            guard(server.app, nfapi.app, key), host="127.0.0.1", port=port,
            lifespan="off", log_level="warning"))
        _thread = threading.Thread(target=_run, args=(_server,), name="tickerforge", daemon=True)
        _thread.start()
        while not _server.started:
            if not _thread.is_alive():
                _thread = None
                raise RuntimeError(f"Port {port} is taken by another app")
            time.sleep(0.05)
        if not any(t.name == "instruments" for t in threading.enumerate()):
            threading.Thread(target=_keep_instruments, name="instruments", daemon=True).start()
    set_keys(api_key, api_secret)


def _run(server) -> None:
    try:
        server.run()
    except SystemExit:  # uvicorn exits when it cannot bind
        pass


def _keep_instruments() -> None:
    """The Mac's nightly `sync-instruments`: once a day, as soon as Kite is logged in."""
    from datetime import date

    from app import db, instruments, kite_auth
    while True:
        wait = 20
        try:
            if kite_auth.load_token() and not (db.get_meta("instruments_synced_at") or "").startswith(date.today().isoformat()):
                instruments.sync(kite_auth.get_kite())
        except Exception as e:  # offline, or Kite refused: try again later
            print(f"[instruments] {e}")
            wait = 300
        time.sleep(wait)


def import_db(path: str) -> None:
    """Replaces the phone's TickerForge data with a copy of the Mac's tickerforge.db."""
    import sqlite3
    from contextlib import closing

    from app import config, db
    with closing(sqlite3.connect(f"file:{path}?mode=ro", uri=True)) as src:
        try:
            tables = {r[0] for r in src.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        except sqlite3.DatabaseError:
            raise ValueError("That is not a TickerForge database") from None
        if not {"watchlist", "trades"} <= tables:
            raise ValueError("That is not a TickerForge database")
        # What was here before the first import is kept beside it, so a wrong pick can be undone.
        kept_path = f"{config.DB_PATH}.before-import"
        with closing(sqlite3.connect(config.DB_PATH)) as live:
            if not os.path.exists(kept_path):
                # Renamed when whole, so a copy cut short is not taken for the backup.
                with closing(sqlite3.connect(f"{kept_path}.part")) as kept:
                    live.backup(kept)
                os.replace(f"{kept_path}.part", kept_path)
            src.backup(live)
    db.init()
