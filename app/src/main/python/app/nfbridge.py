"""Structured pushes for the NewsForge phone app.

NewsForge reads the same ntfy topic as everything else here. A message whose
JSON body carries `"nf": 1` is data for the app rather than prose for a
person: it is stored, decoded and drawn, never shown as a line of digits. The
board and candle history already travel this way (see board.as_payload and
commands.cmd_candles). This module adds the rest of what the app knows how to
read, which until now it was waiting for and never got:

  quotes     live Kite prices for everything you follow, one message a cycle
  positions  what you hold and trade, so the phone ranks news by exposure
  screen     the names a scan or query surfaced, as a list on the phone
  alert      a fired alert, flip or disclosure, tied to its symbol

Wire rules the phone's reader imposes (core/desk in NewsForge):

  * JSON objects are flattened to dotted keys and arrays are skipped, so
    every collection here is a map keyed by symbol, or a comma-separated
    string. Never a list.
  * Absent means unknown and is drawn as nothing; zero is drawn as a price.
    So every builder drops None rather than sending it.
  * Each message must fit NTFY_MESSAGE_LIMIT. Builders that can grow split
    into several self-contained messages instead of truncating.
  * priority=min: data, not something to buzz about. The human-readable push
    for an alert is still sent exactly as before; the structured copy rides
    alongside it so the phone can attach the alert to the right company.

Every push here is best-effort. A failure is printed and swallowed, because
nothing a phone app wants is worth an alert engine dying for.
"""
from __future__ import annotations

import hashlib
import json
import re
import time
from typing import Iterable

from . import config, notify

VERSION = 1

# One quote batch per this many seconds while the market is open. ntfy.sh is
# rate-limited per visitor, and a session is 375 minutes: five-minute batches
# are ~75 messages a day, which leaves room for alerts, the board and candles.
# A self-hosted server can go much lower. 0 turns quote pushes off.
DEFAULT_QUOTES_EVERY = 300

# A positions snapshot is sent when it changes, and at least this often so a
# phone that missed one catches up. Holdings rarely move intraday.
POSITIONS_REFRESH_SECONDS = 60 * 60


def enabled() -> bool:
    """NF_PUSH=0 silences every structured push from this module."""
    return config.get("NF_PUSH", "1").strip() not in ("0", "false", "no", "off")


def quotes_every() -> int:
    try:
        return max(0, int(config.get("NF_QUOTES_EVERY", str(DEFAULT_QUOTES_EVERY))))
    except ValueError:
        return DEFAULT_QUOTES_EVERY


def _dump(obj: dict) -> str:
    return json.dumps(obj, separators=(",", ":"), ensure_ascii=False)


def _clean(d: dict) -> dict:
    """Drop None, recursively, and empty nested maps."""
    out = {}
    for k, v in d.items():
        if isinstance(v, dict):
            v = _clean(v)
            if not v:
                continue
        if v is None:
            continue
        out[k] = v
    return out


def _r(v, dp: int = 2):
    try:
        return None if v is None else round(float(v), dp)
    except (TypeError, ValueError):
        return None


def _send(body: str, title: str, tags: str = "satellite") -> bool:
    try:
        return notify.send(body, title=title, priority="min", tags=tags)
    except (Exception, SystemExit) as e:          # noqa: BLE001
        print(f"[nf] push failed ({title}): {e}")
        return False


# ------------------------------------------------------------------ quotes
def quote_entry(snap: dict, extra: dict | None = None) -> dict:
    """One symbol's fields, from intraday.normalize_quote or build output."""
    e = {
        "ltp": _r(snap.get("ltp")),
        "prev_close": _r(snap.get("prev_close") or snap.get("pdc")),
        "vwap": _r(snap.get("vwap")),
        "volume": int(snap["volume"]) if snap.get("volume") else None,
        "day": {"o": _r(snap.get("open")), "h": _r(snap.get("high")),
                "l": _r(snap.get("low"))},
    }
    if extra:
        e.update(extra)
    return _clean(e)


def quotes_payloads(entries: dict[str, dict], ts: int | None = None,
                    limit: int | None = None) -> list[str]:
    """Split {SYMBOL: entry} into as few `quotes` messages as fit `limit`.

    Each message is complete on its own — the phone keys quotes by symbol and
    takes the newest, so order and loss do not matter.
    """
    limit = limit or config.NTFY_MESSAGE_LIMIT
    ts = int(ts or time.time())
    entries = {s.upper(): e for s, e in entries.items() if e.get("ltp") is not None}
    out: list[str] = []
    group: dict[str, dict] = {}

    def render(g: dict) -> str:
        return _dump({"nf": VERSION, "kind": "quotes", "ts": ts, "q": g})

    for sym, entry in entries.items():
        trial = {**group, sym: entry}
        if group and len(render(trial).encode()) > limit:
            out.append(render(group))
            group = {sym: entry}
        else:
            group = trial
    if group:
        out.append(render(group))
    return out


def followed_symbols(kite=None) -> dict[str, set[str]]:
    from . import portfolio
    try:
        return portfolio.followed(kite)
    except Exception as e:                        # noqa: BLE001
        print(f"[nf] followed lookup failed: {e}")
        return {}


def push_quotes(kite, symbols: Iterable[str] | None = None,
                levels_by_sym: dict[str, dict] | None = None) -> int:
    """One live quote() for everything followed, sent as `quotes` batches.

    levels_by_sym, when the caller already built intraday levels this cycle
    (the alert watcher does), adds PDH/PDL/CPR to the names it covers at no
    extra cost.
    """
    from . import intraday
    syms = sorted({s.upper() for s in (symbols or followed_symbols(kite))})
    if not syms:
        return 0
    entries: dict[str, dict] = {}
    for i in range(0, len(syms), 200):            # Kite takes ~500 keys a call
        chunk = syms[i:i + 200]
        raw = intraday.quote_batch(kite, [f"NSE:{s}" for s in chunk])
        for s in chunk:
            q = raw.get(f"NSE:{s}")
            if not q:
                continue
            snap = intraday.normalize_quote(q)
            extra = None
            lv = (levels_by_sym or {}).get(s)
            if lv:
                extra = {"levels": _clean({k: _r(lv.get(k)) for k in
                                           ("pdh", "pdl", "pdc", "cpr_tc", "cpr_p",
                                            "cpr_bc", "r1", "s1")})}
            entries[s] = quote_entry(snap, extra)
    sent = 0
    for body in quotes_payloads(entries):
        if not _send(body, "Quotes", tags="chart_with_upwards_trend"):
            break
        sent += 1
    return sent


class QuoteClock:
    """Decides when the next quote batch is due. One per watcher process."""

    def __init__(self, every: int | None = None, clock=time.monotonic):
        self.every = quotes_every() if every is None else every
        self.clock = clock
        self.last = float("-inf")       # first call is always due

    def due(self) -> bool:
        if self.every <= 0 or not enabled():
            return False
        now = self.clock()
        if now - self.last >= self.every:
            self.last = now
            return True
        return False


# --------------------------------------------------------------- positions
_FNO = re.compile(r"^([A-Z0-9&\-]+?)(\d{2}[A-Z]{3}|\d{2}[1-9OND]\d{2})")


def underlying(tradingsymbol: str, exchange: str | None) -> str:
    """RELIANCE24DECFUT -> RELIANCE. Cash symbols come back unchanged."""
    sym = (tradingsymbol or "").upper()
    if (exchange or "").upper() in ("NFO", "BFO", "MCX", "CDS"):
        m = _FNO.match(sym)
        if m:
            return m.group(1)
    return sym


def positions_payload(*, leveraged: Iterable[str], holding: Iterable[str],
                      watching: Iterable[str], weights: dict[str, float] | None = None,
                      ts: int | None = None) -> str:
    """The `positions` snapshot. A symbol sits in its strongest tier only.

    Every tier key is always present, empty or not: an empty tier is what lets
    a flat book clear yesterday's positions on the phone.
    """
    lev = {s.upper() for s in leveraged if s}
    hold = {s.upper() for s in holding if s} - lev
    watch = {s.upper() for s in watching if s} - lev - hold
    body = {
        "nf": VERSION, "kind": "positions", "ts": int(ts or time.time()),
        "leveraged": ",".join(sorted(lev)),
        "holding": ",".join(sorted(hold)),
        "watching": ",".join(sorted(watch)),
    }
    w = {s.upper(): round(float(v), 2) for s, v in (weights or {}).items()
         if v is not None and s}
    if w:
        body["w"] = w
    return _dump(body)


def build_positions(kite=None) -> str | None:
    """Gather tiers from Kite, the journal and the watchlist."""
    from . import journal, portfolio, watchlist
    lev: set[str] = set()
    hold: set[str] = set()
    weights: dict[str, float] = {}
    try:
        for p in portfolio.raw_positions(kite):
            if int(portfolio._num(p.get("quantity"))):
                lev.add(underlying(p.get("tradingsymbol"), p.get("exchange")))
    except Exception as e:                        # noqa: BLE001
        print(f"[nf] positions unavailable: {e}")
    try:
        for t in journal.open_positions():
            # Paper trades are practice, not exposure.
            if (t.get("source") or "") != "paper":
                lev.add(t["symbol"].upper())
    except Exception as e:                        # noqa: BLE001
        print(f"[nf] journal unavailable: {e}")
    try:
        rows = [portfolio._norm_holding(h) for h in portfolio.raw_holdings(kite)]
        rows = [h for h in rows if h["qty"]]
        total = sum(h["value"] for h in rows)
        for h in rows:
            hold.add(h["symbol"])
            if total:
                weights[h["symbol"]] = h["value"] / total * 100
    except Exception as e:                        # noqa: BLE001
        print(f"[nf] holdings unavailable: {e}")
    watch = {w["tradingsymbol"] for w in watchlist.items()}
    if not (lev or hold or watch):
        return None
    return positions_payload(leveraged=lev, holding=hold, watching=watch,
                             weights=weights)


class PositionsSender:
    """Sends the snapshot when it changes, or hourly as a heartbeat."""

    def __init__(self, clock=time.monotonic):
        self.clock = clock
        self.last_hash = None
        self.last_sent = 0.0
        self.last_checked = -1e9

    def maybe_send(self, kite, check_every: float = 300) -> bool:
        if not enabled():
            return False
        now = self.clock()
        if now - self.last_checked < check_every:
            return False
        self.last_checked = now
        body = build_positions(kite)
        if body is None:
            return False
        # Hash without the timestamp, or every check would look like a change.
        digest = hashlib.sha1(re.sub(r'"ts":\d+', "", body).encode()).hexdigest()
        if digest == self.last_hash and now - self.last_sent < POSITIONS_REFRESH_SECONDS:
            return False
        if _send(body, "Positions", tags="briefcase"):
            self.last_hash, self.last_sent = digest, now
            return True
        return False


# ------------------------------------------------------------------ screens
def screen_payload(name: str, symbols: Iterable[str], ts: int | None = None,
                   limit: int | None = None) -> str:
    """One named screen. Trimmed from the end (the weakest hits) to fit."""
    limit = limit or config.NTFY_MESSAGE_LIMIT
    syms = [s.upper() for s in symbols if s]
    ts = int(ts or time.time())
    name = (name or "Screen").strip()[:40]

    def render() -> str:
        return _dump({"nf": VERSION, "kind": "screen", "ts": ts,
                      "s": {name: ",".join(syms)}})

    out = render()
    while syms and len(out.encode()) > limit:
        syms.pop()
        out = render()
    return out


def push_screen(name: str, hits: Iterable) -> bool:
    """Push a scan or query result. `hits` are symbols or dicts with 'symbol'."""
    if not enabled():
        return False
    syms = [h["symbol"] if isinstance(h, dict) else h for h in hits]
    return _send(screen_payload(name, syms), f"Screen: {name}", tags="mag")


# ------------------------------------------------------------------- alerts
# Where an alert came from. The phone labels and ranks by this.
SOURCES = ("alert", "signal", "insider", "delivery", "preopen", "board", "result")


def alert_payload(symbol: str, text: str, *, source: str = "alert",
                  price=None, chg_pct=None, side: str | None = None,
                  level=None, ts: int | None = None) -> str:
    text = (text or "").strip()
    body = _clean({
        "nf": VERSION, "kind": "alert", "ts": int(ts or time.time()),
        "symbol": symbol.upper(),
        "src": source if source in SOURCES else "alert",
        "text": text[:400],
        "price": _r(price), "chg": _r(chg_pct), "level": _r(level),
        "side": side,
    })
    return _dump(body)


def alerts_payloads(items: list[dict], source: str, ts: int | None = None,
                    limit: int | None = None) -> list[str]:
    """Many alerts from one source in as few messages as fit.

    Keyed by symbol (`a.SYM.text`), so two alerts for one symbol in one batch
    are joined into one line rather than one silently winning.
    """
    limit = limit or config.NTFY_MESSAGE_LIMIT
    ts = int(ts or time.time())
    merged: dict[str, dict] = {}
    for it in items:
        sym = (it.get("symbol") or "").upper()
        if not sym:
            continue
        e = merged.get(sym)
        entry = _clean({"text": (it.get("text") or "").strip()[:300],
                        "price": _r(it.get("price")), "side": it.get("side")})
        if e:
            e["text"] = (e.get("text", "") + " · " + entry.get("text", "")).strip(" ·")[:400]
        else:
            merged[sym] = entry

    def render(g: dict) -> str:
        return _dump({"nf": VERSION, "kind": "alert", "ts": ts,
                      "src": source if source in SOURCES else "alert", "a": g})

    out, group = [], {}
    for sym, entry in merged.items():
        trial = {**group, sym: entry}
        if group and len(render(trial).encode()) > limit:
            out.append(render(group))
            group = {sym: entry}
        else:
            group = trial
    if group:
        out.append(render(group))
    return out


def push_alert(symbol: str, text: str, **kw) -> bool:
    if not enabled():
        return False
    return _send(alert_payload(symbol, text, **kw), f"{symbol.upper()} alert",
                 tags="bell")


def push_alerts(items: list[dict], source: str) -> int:
    if not enabled() or not items:
        return 0
    sent = 0
    for body in alerts_payloads(items, source):
        if not _send(body, f"{source.title()} alerts", tags="bell"):
            break
        sent += 1
    return sent
