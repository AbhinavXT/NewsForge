"""The NewsForge API: what the phone may ask this machine directly.

ntfy is right for pushes and wrong for questions. A topic is public by name,
rate-limited and capped at 4 KB, and an answer has to be requested by sending
a message and polling for the reply. This is the other half: a small HTTP
server the phone calls when it opens a company, over a private network such
as Tailscale.

It is deliberately a separate app on a separate port, not more routes on the
web UI. The web UI has no login and refuses any Host that isn't loopback; that
guard stays exactly as it is. This server instead:

  * requires `Authorization: Bearer <NF_API_TOKEN>` on every request, and
    refuses to start without a token;
  * serves only /nf/* — never the order-approval, settings, paper or
    maintenance routes, which stay loopback-only behind the web UI;
  * writes only three things, each already possible from the phone through
    ntfy commands: arm or remove an alert, and log a journal trade.

Answers are shaped for a phone, not mirrored from the web API. A dossier is a
list of cards, each a title, a headline and rows of label/value pairs already
formatted. The app draws cards it has never seen, so a new section here needs
no app release.

Run:  python -m app.cli bridge     (also started by `up` when a token is set)
"""
from __future__ import annotations

import hmac
import time
from concurrent.futures import ThreadPoolExecutor, wait
from datetime import datetime

from fastapi import FastAPI, HTTPException, Request
from fastapi.responses import JSONResponse

from . import config, instruments

API_VERSION = 1
DEFAULT_PORT = 5055
# Long enough for a valuation and a signal scan on cold candles, short enough
# that a phone on mobile data is not left staring at a spinner.
DOSSIER_BUDGET_S = 12.0

app = FastAPI(title="TickerForge for NewsForge", docs_url=None, redoc_url=None,
              openapi_url=None)


def token() -> str:
    return (config.get("NF_API_TOKEN", "") or "").strip()


@app.middleware("http")
async def _auth(request: Request, call_next):
    expected = token()
    if not expected:
        return JSONResponse({"detail": "NF_API_TOKEN is not set."}, status_code=503)
    if not request.url.path.startswith("/nf/"):
        return JSONResponse({"detail": "Not found."}, status_code=404)
    got = request.headers.get("authorization", "")
    if not hmac.compare_digest(got.encode(), f"Bearer {expected}".encode()):
        return JSONResponse({"detail": "Bad or missing token."}, status_code=401)
    return await call_next(request)


@app.on_event("startup")
def _startup():
    from . import db
    db.init()


# ------------------------------------------------------------------ helpers
def _kite():
    from . import kite_auth
    try:
        return kite_auth.get_kite()
    except SystemExit:
        return None


def _inst(symbol: str) -> dict:
    inst = instruments.lookup(symbol)
    if not inst:
        raise HTTPException(404, f"Unknown symbol {symbol}")
    return inst


def _money(v, dp: int = 2) -> str:
    if v is None:
        return "—"
    try:
        return f"₹{float(v):,.{dp}f}"
    except (TypeError, ValueError):
        return str(v)


def _num(v, dp: int = 2, suffix: str = "") -> str:
    if v is None:
        return "—"
    try:
        return f"{float(v):,.{dp}f}{suffix}"
    except (TypeError, ValueError):
        return str(v)


def _pct(v, dp: int = 1) -> str:
    if v is None:
        return "—"
    return f"{float(v):+.{dp}f}%"


def _crore(v) -> str:
    """Rupee crores, as Screener stores quarter figures."""
    if v is None:
        return "—"
    return f"₹{float(v):,.0f} Cr"


def card(cid: str, title: str, headline: str | None = None, rows=None,
         tone: str = "neutral", note: str | None = None) -> dict:
    """tone: good | bad | warn | neutral — the phone colours the rail by it."""
    out = {"id": cid, "title": title, "tone": tone,
           "rows": [[str(k), str(v)] for k, v in (rows or []) if v not in (None, "")]}
    if headline:
        out["headline"] = headline
    if note:
        out["note"] = note
    return out


# -------------------------------------------------------------- the cards
def card_levels(kite, inst) -> dict | None:
    from . import intraday
    lv = intraday.levels(kite, inst["tradingsymbol"], inst["instrument_token"])
    if lv.get("ltp") is None:
        return None
    piv = lv.get("pivots") or {}
    orb = lv.get("orb") or {}
    above = lv.get("vwap") and lv["ltp"] > lv["vwap"]
    rows = [
        ("Last", f"{_money(lv['ltp'])}  {_pct(lv.get('chg_pct'), 2)}"),
        ("VWAP", f"{_money(lv.get('vwap'))}  ({'above' if above else 'below'})"
         if lv.get("vwap") else None),
        ("Day", f"O {_num(lv.get('open'))} · H {_num(lv.get('high'))} · L {_num(lv.get('low'))}"),
        ("Volume", intraday.humanize_vol(lv.get("volume"))),
        ("Gap", _pct(lv.get("gap_pct"), 2) if lv.get("gap_pct") is not None else None),
        ("Prev day", f"H {_num(lv.get('pdh'))} · L {_num(lv.get('pdl'))} · C {_num(lv.get('pdc'))}"
         if lv.get("pdh") else None),
        ("CPR", f"{_num(piv.get('BC'))} – {_num(piv.get('TC'))} (P {_num(piv.get('P'))})"
         if piv else None),
        ("R1 / S1", f"{_num(piv.get('R1'))} / {_num(piv.get('S1'))}" if piv else None),
        ("R2 / S2", f"{_num(piv.get('R2'))} / {_num(piv.get('S2'))}" if piv else None),
        (f"ORB {orb.get('minutes', '')}m", f"{_num(orb.get('high'))} / {_num(orb.get('low'))}"
         if orb else None),
    ]
    pos = lv.get("position") or []
    return card("levels", "Live levels (Kite)",
                headline=" · ".join(pos[:3]) if pos else None, rows=rows,
                tone="good" if above else "bad" if lv.get("vwap") else "neutral")


def card_confluence(kite, inst) -> dict | None:
    from . import intraday, watcher, confluence as C
    tok = inst["instrument_token"]
    q = intraday.quote_snapshot(kite, inst["tradingsymbol"]) or {}
    conf = watcher.confluence_for(kite, watcher._IndCache(), tok, q.get("ltp"))
    if not conf or conf.get("score_pct") is None:
        return None
    pct = conf["score_pct"]
    rows = []
    for tf, s in (conf.get("per_tf") or {}).items():
        adj = s.get("adjusted")
        rows.append((tf, f"{adj * 100:+.0f}%" if adj is not None else "—"))
    return card("confluence", "Timeframe confluence",
                headline=f"{pct:+.0f}% · {conf['verdict']}"
                         + (" · aligned" if conf.get("aligned") else ""),
                rows=rows, tone="good" if pct > 15 else "bad" if pct < -15 else "neutral",
                note="5m, 15m, 1h and daily indicator scores, weighted. "
                     "Aligned means every timeframe points the same way.")


def card_signals(kite, inst) -> dict | None:
    from . import signals
    res = signals.scan(symbols=[inst["tradingsymbol"]], push=False, kite=kite,
                       record=False)
    row = (res.get("matrix") or {}).get(inst["tradingsymbol"])
    if not row:
        return None
    names = {s["key"]: s["name"] for s in res.get("strategies", [])}
    longs = [names.get(k, k) for k, v in row.items() if v == 1]
    rows = [(names.get(k, k), "● long" if v == 1 else "○ flat") for k, v in row.items()]
    flips = [f for f in res.get("flips", []) if f["symbol"] == inst["tradingsymbol"]]
    note = None
    if flips:
        note = "Fresh: " + "; ".join(f"{f['name']} → {f['action']} at {f['price']:g}"
                                     for f in flips)
    n = len(row)
    return card("signals", "Strategy stance (daily)",
                headline=f"{len(longs)} of {n} strategies long",
                rows=rows, note=note,
                tone="good" if longs and len(longs) * 2 >= n else
                     "bad" if not longs else "neutral")


def card_board(kite, inst) -> dict | None:
    from . import board
    d = board.detail(kite, inst["tradingsymbol"])
    if not d:
        return None
    ob = d.get("ob")
    side = {"bull": "Bullish", "bear": "Bearish"}.get(d.get("side"), "Choppy")
    rows = [
        ("Order block", f"{_num(ob['bottom'])} – {_num(ob['top'])} ({ob['dir']})" if ob else "none live"),
        ("Resistance", _num(d.get("resistance"))),
        ("Support", _num(d.get("support"))),
        ("ATR", _num(d.get("atr"))),
    ]
    for lq in (d.get("liquidity") or [])[:4]:
        rows.append((f"Liquidity {lq['kind'].upper()}", _num(lq.get("price"))))
    note = None
    t = d.get("trap")
    if t:
        note = (f"Liquidity trap: swept {t['kind'].upper()} {_num(t['price'])} "
                f"→ {'up' if t['dir'] == 'bull' else 'down'}")
    if d.get("reversal"):
        note = ((note + " · ") if note else "") + "Reversal building at the order block"
    return card("board", "Order blocks & liquidity",
                headline=f"{side} · score {d.get('score', 0)}", rows=rows, note=note,
                tone="good" if d.get("side") == "bull" else
                     "bad" if d.get("side") == "bear" else "neutral")


def card_valuation(inst) -> dict | None:
    from . import valuation
    v = valuation.value(inst["tradingsymbol"], {})
    if not v or v.get("composite") is None and not v.get("models"):
        return None
    rows = [(k, _money(m, 0)) for k, m in (v.get("models") or {}).items() if m is not None]
    rows += [("Price", _money(v.get("price"), 0)), ("P/E", _num(v.get("pe"), 1)),
             ("ROE", _num(v.get("roe"), 1, "%")),
             ("EPS growth used", _num(v.get("g_used_pct"), 1, "%"))]
    mos = v.get("mos_pct")
    verdict = (v.get("verdict") or "").replace("_", " ")
    return card("valuation", "Valuation (Damodaran-style)",
                headline=f"{verdict.capitalize()} · fair {_money(v.get('composite'), 0)}"
                         + (f" · margin {mos:+.0f}%" if mos is not None else ""),
                rows=rows,
                tone="good" if mos is not None and mos > 15 else
                     "bad" if mos is not None and mos < -15 else "neutral",
                note=f"Median of {v.get('n_models', 0)} models. A model, not a price target.")


def card_fundamentals(inst) -> dict | None:
    from . import fundamentals
    f = fundamentals.summary(inst["tradingsymbol"])
    if not f:
        return None
    snap = f.get("snapshot") or {}
    comp = f.get("computed") or {}
    rows = [(k, snap[k]) for k in ("Market Cap", "Stock P/E", "ROE", "ROCE",
                                   "Dividend Yield", "Book Value", "High / Low") if k in snap]
    rows += [(k, _num(v, 1)) for k, v in comp.items() if v is not None]
    return card("fundamentals", "Fundamentals", rows=rows,
                note=("Stale — last fetched " + str(f.get("fetched_at"))[:10])
                if f.get("stale") else None)


def card_results(inst) -> dict | None:
    from . import fundamentals, results
    c = results.card(inst["tradingsymbol"])
    if not c:
        return None
    if c.get("released"):
        rows = [(r["label"], f"{_crore(r['cur'])}  YoY {_pct(r.get('yoy_growth'), 0)}"
                              f" · QoQ {_pct(r.get('qoq_growth'), 0)}")
                for r in c.get("rows", [])]
        yoy = next((r.get("yoy_growth") for r in c.get("rows", [])
                    if r["label"].lower().startswith("net")), None)
        return card("results", f"Results · {c['quarter']}",
                    headline="Released" + (f" · net profit {_pct(yoy, 0)} YoY" if yoy is not None else ""),
                    rows=rows, tone="good" if (yoy or 0) > 10 else "bad" if (yoy or 0) < -10 else "neutral")
    rows = [("Awaited", c.get("quarter")), ("Expected on", c.get("date") or "not announced"),
            ("Last reported", c.get("last_reported"))]
    f = fundamentals.summary(inst["tradingsymbol"]) or {}
    q = f.get("quarters") or {}
    periods = q.get("periods") or []
    for i in range(max(0, len(periods) - 4), len(periods)):
        sales = (q.get("Sales") or [None] * len(periods))[i]
        np_ = (q.get("Net Profit") or [None] * len(periods))[i]
        rows.append((periods[i], f"Sales {_crore(sales)} · NP {_crore(np_)}"))
    return card("results", f"Results · {c['quarter']} pending", rows=rows)


def card_insider(inst) -> dict | None:
    from . import insider
    sym = inst["tradingsymbol"]
    rows_raw = insider.recent(symbol=sym, days=180)
    net = insider.net(sym, days=90) or {}
    if not rows_raw and not net.get("trades"):
        return None
    rows = [(r.get("disclosed") or r.get("trade_to") or "", insider.line(r)) for r in rows_raw[:6]]
    value = net.get("value") or 0
    flags = [w for w, on in (("pledged", net.get("pledged")), ("invoked", net.get("invoked")),
                             ("selling", net.get("sold"))) if on]
    return card("insider", "Insider & promoter trades",
                headline=f"90d net {'+' if value >= 0 else '−'}₹{abs(value) / 1e7:,.2f} Cr"
                         f" over {net.get('trades', 0)} trade(s)"
                         + (" · " + ", ".join(flags) if flags else ""),
                rows=rows, tone="bad" if flags else "good" if value > 0 else "neutral")


def card_delivery(inst) -> dict | None:
    from . import delivery
    s = delivery.stats(inst["tradingsymbol"])
    if not s:
        return None
    ratio = s.get("deliv_ratio")
    return card("delivery", f"Delivery · {s.get('day')}",
                headline=f"{_num(ratio, 1, 'x')} its {s.get('sessions')}-day average"
                         if ratio else None,
                rows=[("Delivery %", _num(s.get("deliv_pct"), 1, "%")),
                      ("Average %", _num(s.get("avg_deliv_pct"), 1, "%")),
                      ("Close", f"{_money(s.get('close'))}  {_pct(s.get('change_pct'), 2)}"
                       if s.get("change_pct") is not None else _money(s.get("close")))],
                tone="good" if ratio and ratio >= 2 and (s.get("change_pct") or 0) > 0 else
                     "warn" if ratio and ratio >= 2 else "neutral")


def card_filings(inst) -> dict | None:
    from . import events
    evs = events.recent(limit=6, symbol=inst["tradingsymbol"])
    if not evs:
        return None
    rows = [((e.get("when") or e.get("seen_at") or "")[:11], e.get("headline") or e.get("detail"))
            for e in evs]
    return card("filings", "Exchange filings", rows=rows)


# -------------------------------------------------------------- endpoints
@app.get("/nf/health")
def health():
    kite = _kite()
    return {"ok": True, "api": API_VERSION, "session": kite is not None,
            "time": datetime.now().isoformat(timespec="seconds")}


@app.get("/nf/quotes")
def quotes(symbols: str):
    """Live quotes, shaped exactly like the `quotes` push, so the phone stores
    an answer and a push the same way."""
    from . import intraday, nfbridge
    kite = _kite()
    if not kite:
        raise HTTPException(401, "No Kite session — log in on the desk.")
    syms = sorted({s.strip().upper() for s in symbols.split(",") if s.strip()})[:200]
    raw = intraday.quote_batch(kite, [f"NSE:{s}" for s in syms])
    q = {}
    for s in syms:
        r = raw.get(f"NSE:{s}")
        if r:
            q[s] = nfbridge.quote_entry(intraday.normalize_quote(r))
    return {"nf": 1, "kind": "quotes", "ts": int(time.time()), "q": q}


@app.get("/nf/symbol/{symbol}")
def dossier(symbol: str):
    """Everything this machine knows about one company, as cards.

    Sections run in parallel and each is isolated: a slow valuation or a dead
    Kite session costs that card, and the rest still arrive in the budget.
    """
    from . import alerts, journal
    inst = _inst(symbol)
    sym = inst["tradingsymbol"]
    kite = _kite()

    jobs = {
        "valuation": lambda: card_valuation(inst),
        "results": lambda: card_results(inst),
        "fundamentals": lambda: card_fundamentals(inst),
        "insider": lambda: card_insider(inst),
        "delivery": lambda: card_delivery(inst),
        "filings": lambda: card_filings(inst),
    }
    if kite:
        jobs = {"levels": lambda: card_levels(kite, inst),
                "confluence": lambda: card_confluence(kite, inst),
                "board": lambda: card_board(kite, inst),
                "signals": lambda: card_signals(kite, inst),
                **jobs}

    cards, errors = {}, {}
    pool = ThreadPoolExecutor(max_workers=len(jobs))
    futures = {pool.submit(fn): name for name, fn in jobs.items()}
    done, pending = wait(futures, timeout=DOSSIER_BUDGET_S)
    for fut in done:
        name = futures[fut]
        try:
            c = fut.result()
            if c:
                cards[name] = c
        except (Exception, SystemExit) as e:          # noqa: BLE001
            errors[name] = str(e)[:200]
    for fut in pending:
        errors[futures[fut]] = "timed out"
    pool.shutdown(wait=False, cancel_futures=True)

    armed = alerts.active(sym)
    trades = [t for t in journal.open_positions(sym) if (t.get("source") or "") != "paper"]
    return {
        "api": API_VERSION,
        "symbol": sym,
        "name": inst.get("name") or sym,
        "ts": int(time.time()),
        "session": kite is not None,
        "cards": [cards[k] for k in jobs if k in cards],
        "alerts": [{"id": a["id"], "label": alerts.label(a), "kind": a.get("kind")}
                   for a in armed],
        "trades": [{k: t.get(k) for k in ("id", "side", "entry", "stop", "target",
                                          "qty", "tag", "entry_time")} for t in trades],
        "errors": errors,
    }


@app.get("/nf/brief")
def morning_brief():
    """The pre-market brief as sections, each isolated like compose()."""
    from . import brief
    out, failed = [], []
    for name, fn in brief.SECTIONS:
        try:
            lines = fn()
        except (Exception, SystemExit) as e:          # noqa: BLE001
            failed.append({"id": name, "error": str(e)[:200]})
            continue
        if lines:
            out.append({"id": name, "lines": [str(l) for l in lines]})
    return {"ts": int(time.time()), "sections": out, "failed": failed}


@app.get("/nf/portfolio")
def portfolio_view():
    from . import portfolio
    try:
        snap = portfolio.snapshot(annotate_rows=False)
    except portfolio.PortfolioError as e:
        raise HTTPException(401, str(e))
    keep = ("symbol", "qty", "avg_price", "last_price", "value", "pnl", "pnl_pct",
            "day_change_pct", "weight_pct", "side", "product")
    return {
        "ts": int(time.time()),
        "totals": snap["totals"],
        "holdings": [{k: h.get(k) for k in keep if k in h} for h in snap["holdings"]],
        "positions": [{k: p.get(k) for k in keep if k in p} for p in snap["positions"]],
        "flags": snap.get("flags", []),
    }


@app.get("/nf/alerts")
def list_alerts(symbol: str | None = None):
    from . import alerts
    return {"alerts": [{"id": a["id"], "symbol": a["symbol"], "label": alerts.label(a),
                        "kind": a.get("kind")} for a in alerts.active(symbol)]}


@app.post("/nf/alerts")
def add_alert(symbol: str, cond: str):
    """Same grammar as the phone command: `> 412`, `cross_vwap`, `rsi < 30`…"""
    from . import alerts
    inst = _inst(symbol)
    try:
        kind, params, lbl = alerts.parse(cond.split())
    except ValueError as e:
        raise HTTPException(400, str(e))
    aid = alerts.add(inst["tradingsymbol"], inst["instrument_token"], kind,
                     {**params, "label": lbl})
    return {"id": aid, "symbol": inst["tradingsymbol"], "label": lbl}


@app.delete("/nf/alerts/{alert_id}")
def remove_alert(alert_id: int):
    from . import alerts
    # Numeric id only. The web route also takes a symbol or "all"; one tap on
    # a phone should never be able to clear every alert.
    return {"removed": alerts.remove(str(alert_id))}


@app.get("/nf/risk/size")
def risk_size(entry: float, stop: float, symbol: str | None = None,
              lot_size: int = 1):
    """Position size from the desk's own account size and risk %."""
    from . import risk
    account = float(config.get("ACCOUNT_SIZE", 0) or 0)
    risk_pct = float(config.get("RISK_PCT", 1) or 1)
    if account <= 0:
        raise HTTPException(400, "ACCOUNT_SIZE is not set on the desk.")
    try:
        out = risk.size(entry, stop, account, risk_pct,
                        max_position_pct=float(config.get("MAX_POSITION_PCT", 100)),
                        lot_size=lot_size)
    except risk.RiskError as e:
        raise HTTPException(400, str(e))
    out["targets"] = risk.targets(entry, stop)
    out["account"] = account
    out["risk_pct"] = risk_pct
    if symbol:
        from . import checklist
        side = "long" if entry > stop else "short"
        try:
            out["warnings"] = checklist.run(symbol.upper(), entry, stop, side, None)
        except Exception:                             # noqa: BLE001
            pass
    return out


@app.post("/nf/journal")
def log_trade(symbol: str, entry: float, qty: int, stop: float | None = None,
              side: str = "long", target: float | None = None,
              tag: str | None = None, notes: str | None = None):
    from . import checklist, journal
    inst = instruments.lookup(symbol)
    sym = inst["tradingsymbol"] if inst else symbol.upper()
    warnings = checklist.run(sym, entry, stop, side, target)
    try:
        tid = journal.open_trade(sym, entry=entry, qty=qty, stop=stop, side=side,
                                 target=target, tag=tag, notes=notes,
                                 source="newsforge",
                                 checks=checklist.encode(warnings))
    except journal.JournalError as e:
        raise HTTPException(400, str(e))
    return {**journal.get(tid), "warnings": warnings}


@app.get("/nf/journal")
def journal_view():
    from . import journal
    return {"open": [t for t in journal.open_positions()
                     if (t.get("source") or "") != "paper"],
            "stats": journal.stats(),
            "guard": journal.guard(daily_loss_r=float(config.get("DAILY_LOSS_R", 2)),
                                   max_positions=int(config.get("MAX_POSITIONS", 5)))}


def serve() -> None:
    import uvicorn
    if not token():
        raise SystemExit("Set NF_API_TOKEN in .env first — a long random string. "
                         "The phone sends it with every request.")
    host = config.get("NF_API_HOST", "127.0.0.1")
    port = int(config.get("NF_API_PORT", str(DEFAULT_PORT)))
    print(f"NewsForge API on http://{host}:{port}/nf/  (token required)")
    uvicorn.run(app, host=host, port=port, log_level="warning")
