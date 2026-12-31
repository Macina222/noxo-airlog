#!/usr/bin/env python3
import csv
import http.client
import io
import ipaddress
import json
import math
import os
import shutil
import subprocess
import tempfile
import threading
import time
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlparse

import control
import transfer

PORT = 8000

# Sent in /api/now. Raise by 1 when the collector offers the app something new. Raise MIN_COLLECTOR_API in the app's
# data/DysonApi.kt too only when the app can't do without it: older collectors then get "Update the collector".
# 2 = control and pairing (control.py) and schedules (schedules.py); older collectors only lack them.
# 3 = export and import of the history (transfer.py), shared alert limits and notification settings (control.py); older collectors only lack it.
API_VERSION = 3

# Control works only over Tailscale, which encrypts the traffic: these are its addresses.
TAILSCALE = ipaddress.ip_network("100.64.0.0/10")

# Where to look for env.csv. $DYSON_DATA_DIR (set by run.py --data-dir) wins; ~/DysonData is the
# default on a Raspberry Pi / laptop, ~/storage/shared/DysonData on a Termux phone (see logger.py).
CANDIDATES = [
    *([Path(os.environ["DYSON_DATA_DIR"]) / "env.csv"] if os.environ.get("DYSON_DATA_DIR") else []),
    Path.home() / "storage" / "shared" / "DysonData" / "env.csv",  # same order as logger.py's OUT_DIR
    Path.home() / "DysonData" / "env.csv",
]

TIERS = [
    ("Good", "#22C55E"),
    ("Moderate", "#EAB308"),
    ("Bad", "#F97316"),
    ("Very bad", "#DC2626"),
    ("Extremely poor", "#991B1B"),
    ("Hazardous", "#7E22CE"),
]

CUTOFFS = {
    "pm25": [36.0, 54.0, 71.0, 151.0, 251.0, math.inf],
    "pm10": [51.0, 76.0, 101.0, 351.0, 421.0, math.inf],
    "hcho": [0.098, 0.246, 0.491, math.inf],
    "voc": [4.0, 7.0, 9.0, math.inf],
    "nox": [4.0, 7.0, 9.0, math.inf],
}

LABELS = {"pm25": "PM2.5", "pm10": "PM10", "voc": "VOC", "nox": "NO2", "hcho": "HCHO"}
UNITS = {"pm25": "µg/m³", "pm10": "µg/m³", "voc": "index", "nox": "index", "hcho": "mg/m³"}

# Temperature comfort band shown by clients.
TEMP_COMFORT = (19.0, 24.0)

IDLE_CLSC = {"", "NONE", "OFF", "CLNO", "CLCM", "INV", "NAN"}

# Collector phone battery via Termux:API (app + `pkg install termux-api`). Cached because the
# call takes ~1 s and can hang when the Termux:API app is missing or killed by Android.
BATTERY_TTL_S = 60
_battery_cache: dict = {"at": 0.0, "data": None}
_battery_lock = threading.Lock()


def linux_battery() -> dict | None:
    """Battery of a Linux laptop collector (/sys/class/power_supply/BAT*), None when there is none."""
    for bat in sorted(Path("/sys/class/power_supply").glob("BAT*")):
        try:
            pct = int((bat / "capacity").read_text().strip())
            status = (bat / "status").read_text().strip()   # Charging / Discharging / Full / Not charging
        except (OSError, ValueError):
            continue
        return {"battery_pct": pct, "plugged": status != "Discharging", "plugged_raw": status.upper(),
                "status": status.upper(), "health": None, "temperature_c": None}
    return None


def read_battery() -> dict:
    with _battery_lock:
        if _battery_cache["data"] is not None and time.monotonic() - _battery_cache["at"] < BATTERY_TTL_S:
            return _battery_cache["data"]
        try:
            proc = subprocess.run(["termux-battery-status"], capture_output=True, text=True, timeout=8)
            raw = json.loads(proc.stdout)
            plugged = str(raw.get("plugged", "")).upper()
            data = {
                "battery_pct": raw.get("percentage"),
                "plugged": plugged not in ("", "UNPLUGGED"),
                "plugged_raw": plugged,
                "status": raw.get("status"),
                "health": raw.get("health"),
                "temperature_c": raw.get("temperature"),
            }
        except FileNotFoundError:
            # Not Termux: a Linux laptop reports its battery in sysfs; a Raspberry Pi / desktop has none.
            data = linux_battery() or {"error": "no battery on this collector"}
        except subprocess.TimeoutExpired:
            data = {"error": "termux-battery-status timed out (is the Termux:API app installed?)"}
        except Exception as exc:
            data = {"error": f"battery read failed: {exc}"}
        data["read_at"] = datetime.now().astimezone().isoformat(timespec="seconds")
        _battery_cache.update(at=time.monotonic(), data=data)
        return data


def find_csv() -> Path:
    for p in CANDIDATES:
        if p.exists():
            return p
    raise FileNotFoundError(f"env.csv not found in {[str(c) for c in CANDIDATES]}")


def effective_wacd(r: dict) -> str:
    """This model never sets wacd; tank empty/removed arrives as CURRENT-FAULTS warnings (same rule as app.py load_data)."""
    faults = ";" + (r.get("faults") or "")
    if ";tnke=" in faults:
        return "TNKE"
    if ";tnkp=" in faults:
        return "TNKP"
    return (r.get("wacd") or "").strip()


def to_float(val):
    try:
        if val is None or str(val).strip() == "":
            return None
        return float(val)
    except ValueError:
        return None


def parse_row(r: dict) -> dict | None:
    ts_raw = r.get("timestamp_utc")
    if not ts_raw:
        return None
    try:
        ts = datetime.fromisoformat(ts_raw.replace("Z", "+00:00")).astimezone()  # the collector's local zone = the user's home
    except ValueError:  # half-written line (phone died mid-append): skip it, don't fail every reader
        return None
    voc_raw = to_float(r.get("voc"))
    nox_raw = to_float(r.get("nox"))
    hcho_raw = to_float(r.get("hcho_raw"))
    return {
        "ts": ts,
        "pm25": to_float(r.get("pm25_raw")),
        "pm10": to_float(r.get("pm10_raw")),
        "voc": round(voc_raw / 10.0, 1) if voc_raw is not None else None,
        "nox": round(nox_raw / 10.0, 1) if nox_raw is not None else None,
        "hcho": round(hcho_raw / 1000.0, 3) if hcho_raw is not None else None,
        "temp_c": to_float(r.get("temp_c")),
        "humidity_pct": to_float(r.get("humidity_pct")),
        "fpwr": (r.get("fpwr") or "").strip(),
        "fnsp": (r.get("fnsp") or "").strip(),
        "auto": (r.get("auto") or "").strip(),
        "hume": (r.get("hume") or "").strip(),
        "msta": (r.get("msta") or "").strip(),
        "haut": (r.get("haut") or "").strip(),
        "rect": to_float(r.get("rect")),
        "humt": to_float(r.get("humt")),
        "hflr": to_float(r.get("hflr")),
        "cltr": to_float(r.get("cltr")),
        "wath": to_float(r.get("wath")),
        "wacd": effective_wacd(r),
        "faults": (r.get("faults") or "").strip(),
        "nmod": (r.get("nmod") or "").strip(),
        "cdrr": to_float(r.get("cdrr")),
        "clsc": (r.get("clcr") or r.get("clsc") or "").strip(),  # PH05 reports the stage as clcr
        "fdir": (r.get("fdir") or "").strip(),
        "oson": (r.get("oson") or "").strip(),
        "ancp": (r.get("ancp") or "").strip(),
        "osal": to_float(r.get("osal")),
        "osau": to_float(r.get("osau")),
    }


TAIL_BYTES_PER_ROW = 256  # rows are ~115 bytes (longest seen ~200), so this always over-reads


def load_rows(max_rows: int = 3000) -> list[dict]:
    """The last `max_rows` readings. Reads only the end of env.csv, which grows by ~525k rows a year."""
    path = find_csv()
    with path.open("rb") as f:
        header = f.readline()
        size = f.seek(0, os.SEEK_END)
        start = max(len(header), size - max_rows * TAIL_BYTES_PER_ROW)
        f.seek(start)
        if start > len(header):
            f.readline()  # we landed mid-line: drop that partial line
        tail = f.read()
    lines = (header + tail).decode("utf-8", errors="replace").splitlines()
    raw_rows = list(csv.DictReader(lines))[-max_rows:]
    return [p for r in raw_rows if (p := parse_row(r)) is not None]


# Columns served by /api/rows for client-side sync (the Android app keeps a local copy).
# fpwr/msta/wacd/hflr/cltr/wath/cdrr/clsc feed the app's maintenance predictions (Predictions.kt).
SYNC_COLUMNS = ["t", "pm25", "pm10", "voc", "nox", "hcho", "temp_c", "humidity_pct",
                "fpwr", "fnsp", "msta", "wacd", "hflr", "cltr", "wath", "cdrr", "clsc"]
SYNC_MAX_LIMIT = 10000


def build_rows_payload(since: int, limit: int) -> dict:
    """Every reading strictly after epoch-second `since`, oldest first, in compact row arrays.

    Clients call it repeatedly with `next_since` while `more` is true. Values use the same
    app scaling as /api/now (parse_row), `t` is epoch seconds (UTC). A timestamp logged twice
    (e.g. by two loggers at once) is sent once, with its last value, like the dashboard's load_data.
    """
    since_iso = datetime.fromtimestamp(since, tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    path = find_csv()
    picked: dict[str, dict] = {}
    with path.open("rb") as f:
        header = f.readline()
        lo, hi = len(header), f.seek(0, os.SEEK_END)
        # Rows are appended in time order: binary-search the byte offset of `since` so a sync with
        # nothing new doesn't parse a year-long file. An unreadable probe counts as newer, so it never
        # makes us skip rows; the filter below still drops everything up to `since`.
        while hi - lo > 8192:
            mid = (lo + hi) // 2
            f.seek(mid)
            f.readline()  # finish the line we landed in
            ts = f.readline().split(b",", 1)[0].decode("ascii", "replace")
            if len(ts) == len(since_iso) and ts <= since_iso:
                lo = mid
            else:
                hi = mid
        f.seek(lo)
        if lo > len(header):
            f.readline()
        fields = next(csv.reader([header.decode("utf-8", "replace")]))
        for r in csv.DictReader(io.TextIOWrapper(f, encoding="utf-8", errors="replace"), fieldnames=fields):
            # ISO-8601 UTC strings sort chronologically, so filter before the (slower) parsing.
            ts = r.get("timestamp_utc") or ""
            if ts <= since_iso:
                continue
            if ts not in picked and len(picked) > limit:
                break  # one extra row is enough to know there is "more"
            # Drop unreadable lines here: one counted in the page but sent as nothing could leave a
            # page with no rows, and the app stops syncing at an empty page.
            if (p := parse_row(r)) is not None:
                picked[ts] = p
    more = len(picked) > limit
    rows = []
    for p in list(picked.values())[:limit]:
        rows.append([int(p["ts"].timestamp())] + [p[c] if p[c] != "" else None for c in SYNC_COLUMNS[1:]])
    return {
        "columns": SYNC_COLUMNS,
        "rows": rows,
        "more": more,
        "next_since": rows[-1][0] if rows else since,
    }


EVENTS_FILE = Path.home() / "dyson_events.json"  # old notes from the removed desktop dashboard, and imported ones


# Answers from the app ("Water tank filled?") and its spike causes.
PHONE_EVENTS_FILE = Path.home() / "dyson_phone_events.json"
PHONE_EVENT_TYPES = {"refill", "tank_checked",
                     "cooking", "cleaning", "window", "spray", "candles", "smoking", "shower", "pets", "other"}
PHONE_EVENTS_KEEP = 500
PHONE_EVENT_MAX_BYTES = 1024
_phone_lock = threading.Lock()

IMPORT_S = 15 * 60  # a slow phone with years of readings
_import_lock = threading.Lock()


def _read_events(path: Path) -> list[dict]:
    try:
        data = json.loads(path.read_text())
    except (OSError, ValueError):
        return []
    return data if isinstance(data, list) else []


def build_events_payload() -> dict:
    """User notes (dashboard + app answers), as epoch seconds + type."""
    events = []
    for e in _read_events(EVENTS_FILE) + _read_events(PHONE_EVENTS_FILE):
        try:
            t = int(datetime.fromisoformat(e["ts"]).timestamp())
        except (KeyError, ValueError, TypeError):
            continue
        events.append({"t": t, "type": str(e.get("type", ""))})
    return {"events": sorted(events, key=lambda e: e["t"])}


def add_phone_event(body: bytes) -> dict:
    """Validates and stores one answer or spike note from the app (POST /api/events). Raises ValueError on bad input."""
    if len(body) > PHONE_EVENT_MAX_BYTES:
        raise ValueError("body too large")
    try:
        data = json.loads(body)
    except ValueError:
        raise ValueError("body is not JSON") from None
    if not isinstance(data, dict) or data.get("type") not in PHONE_EVENT_TYPES:
        raise ValueError(f"type must be one of {sorted(PHONE_EVENT_TYPES)}")
    t = data.get("t")
    now = time.time()
    if not isinstance(t, int) or isinstance(t, bool) or not now - 7 * 86400 <= t <= now + 300:
        raise ValueError("t must be epoch seconds within the last 7 days")
    event = {"ts": datetime.fromtimestamp(t).astimezone().isoformat(), "type": data["type"]}
    with _phone_lock:
        kept = (_read_events(PHONE_EVENTS_FILE) + [event])[-PHONE_EVENTS_KEEP:]
        tmp = PHONE_EVENTS_FILE.with_suffix(".tmp")
        tmp.write_text(json.dumps(kept, indent=1))
        tmp.replace(PHONE_EVENTS_FILE)
    return {"t": t, "type": data["type"]}


TANK_MERGE_S = 30 * 60  # tank alerts less than this apart are one event (the purifier's warnings flicker)


def tank_events(points: list[tuple[int, str]]) -> list[dict]:
    """Groups (epoch s, wacd) rows, oldest first, into tank events: alerts (TNKE empty / TNKP out) less than
    TANK_MERGE_S apart. end = time of the last alert → NONE (None while the alert is on);
    first_empty = first TNKE row (None = the tank was only taken out). Mirrors data/TankEvents.kt."""
    events: list[dict] = []
    for t, code in points:
        code = (code or "").strip().upper()
        if code in ("", "NAN"):
            continue
        if code == "NONE":
            if events and events[-1]["end"] is None:
                events[-1]["end"] = t
            continue
        last = events[-1] if events else None
        if last is not None and (last["end"] is None or t - last["end"] < TANK_MERGE_S):
            last["end"] = None
        else:
            last = {"start": t, "end": None, "first_empty": None}
            events.append(last)
        if code == "TNKE" and last["first_empty"] is None:
            last["first_empty"] = t
    return events


def severity(val: float | None, key: str) -> tuple[int, float]:
    if val is None:
        return -1, -1.0
    low = 0.0
    for idx, high in enumerate(CUTOFFS[key]):
        if val < high:
            span = (high - low) if math.isfinite(high) else max(low, 1.0)
            prog = min(max((val - low) / span, 0.0), 0.999)
            return idx, idx + prog
        low = high
    return len(CUTOFFS[key]) - 1, float(len(CUTOFFS[key]))


def optimal_humidity(temp_c: float, dew_low: float = 7.0, dew_high: float = 12.0) -> list[float]:
    a, b = 17.62, 243.12

    def rh(d):
        val = 100.0 * math.exp(a * d / (b + d) - a * temp_c / (b + temp_c))
        return round(min(max(val, 30.0), 60.0), 1)

    return [rh(dew_low), rh(dew_high)]


def oscillation_label(r: dict) -> str | None:
    """'off', 'breeze', '45°'…'350°' or 'custom 90°' (same wording as app.py's oscillation_text)."""
    if not r["oson"]:
        return None
    if r["oson"].upper() != "ON":
        return "off"
    preset = r["ancp"].upper()
    if preset == "BRZE":
        return "breeze"
    if preset.isdigit():
        return f"{int(preset)}°"
    if r["osal"] is not None and r["osau"] is not None:
        return f"custom {abs(r['osau'] - r['osal']):.0f}°"
    return "on"


def build_now_payload() -> dict:
    rows = load_rows(max_rows=2000)
    if not rows:
        return {"error": "No rows in env.csv"}
    last = rows[-1]
    now = datetime.now().astimezone()
    age_sec = int((now - last["ts"]).total_seconds())

    pollutants = {}
    top_key, top_score, top_tier = "pm25", -1.0, 0
    for k in ("pm25", "pm10", "voc", "nox", "hcho"):
        v = last[k]
        t_idx, sc = severity(v, k)
        t_name, t_col = TIERS[t_idx] if t_idx >= 0 else ("Unknown", "#94A3B8")
        pollutants[k] = {
            "label": LABELS[k],
            "value": v,
            "unit": UNITS[k],
            "tier": t_name,
            "color": t_col,
            "good_below": CUTOFFS[k][0],  # upper edge of the "Good" tier — handy as a chart guide line
        }
        if sc > top_score:
            top_score, top_key, top_tier = sc, k, max(t_idx, 0)

    aqi_name, aqi_color = TIERS[top_tier]
    t_c = last["temp_c"]
    opt_rh = optimal_humidity(t_c) if t_c is not None else [39.0, 55.0]

    cut_24 = last["ts"] - timedelta(hours=24)
    recent = [r for r in rows if r["ts"] >= cut_24]
    mist_duty = (
        sum(1 for r in recent if r["msta"].upper() == "HUMD") / len(recent)
        if recent
        else 0.0
    )

    clean_h = last["cltr"]
    clean_max = last["wath"] if (last["wath"] and last["wath"] > 0) else 1350.0
    haut_on = last["haut"].upper() == "ON"
    clsc_up = last["clsc"].upper()
    cdrr_val = last["cdrr"]
    dc_active = (clsc_up not in IDLE_CLSC) or (cdrr_val is not None and 0 < cdrr_val < 60)
    # How long auto mode has been off (None while it is on). Capped by the rows loaded (~33 h).
    auto_off_h = None
    if last["auto"].upper() == "OFF":
        on_rows = [i for i, r in enumerate(rows) if r["auto"].upper() != "OFF"]
        off_since = rows[on_rows[-1] + 1]["ts"] if on_rows else rows[0]["ts"]
        auto_off_h = round((last["ts"] - off_since).total_seconds() / 3600.0, 1)

    return {
        "api_version": API_VERSION,
        "timestamp": last["ts"].isoformat(),
        "timestamp_display": last["ts"].strftime("%d %b %Y, %H:%M"),
        "age_seconds": age_sec,
        "aqi": {
            "tier": aqi_name,
            "color": aqi_color,
            "dominant_key": top_key,
            "dominant_label": LABELS[top_key],
            "dominant_value": last[top_key],
            "dominant_unit": UNITS[top_key],
        },
        "pollutants": pollutants,
        "climate": {
            "temp_c": t_c,
            "humidity_pct": last["humidity_pct"],
            "optimal_humidity_range": opt_rh,
            "temp_comfort_range": list(TEMP_COMFORT),
            "target_humidity_pct": last["rect"] if haut_on else last["humt"],
        },
        "state": {
            "power": last["fpwr"],
            "fan_speed": last["fnsp"],
            "auto_mode": last["auto"],
            "auto_off_hours": auto_off_h,
            "night_mode": last["nmod"].upper() == "ON",
            "night_mode_raw": last["nmod"],
            "humidifier_enabled": last["hume"].upper() == "HUMD",
            "mist_active": last["msta"].upper() == "HUMD",
            "auto_humidity": haut_on,
            "water_tank_ok": last["wacd"].upper() == "NONE" if last["wacd"] else None,
            "water_alert_code": last["wacd"],
            "filter_life_pct": last["hflr"],
            "deep_clean_hours_left": clean_h,
            "deep_clean_cycle_hours": clean_max,
            "deep_clean_active": dc_active,
            "deep_clean_minutes_left": int(cdrr_val) if cdrr_val is not None else None,
            "deep_clean_stage": last["clsc"],
            "mist_duty_24h_pct": round(mist_duty * 100.0, 1),
            "airflow": {"ON": "front", "OFF": "back"}.get(last["fdir"].upper()),
            "oscillation": oscillation_label(last),
        },
        "collector": read_battery(),
    }


def build_history_payload(hours: int = 6, step_min: int = 2) -> dict:
    rows = load_rows(max_rows=5000)
    if not rows:
        return {"points": []}
    cutoff = rows[-1]["ts"] - timedelta(hours=hours)
    sub = [r for r in rows if r["ts"] >= cutoff]
    if not sub:
        return {"points": []}

    buckets: dict[int, list[dict]] = {}
    step_sec = max(step_min, 1) * 60
    for r in sub:
        b = int(r["ts"].timestamp()) // step_sec
        buckets.setdefault(b, []).append(r)

    points = []
    for b in sorted(buckets):
        grp = buckets[b]

        def avg(k):
            vals = [x[k] for x in grp if x[k] is not None]
            return round(sum(vals) / len(vals), 3 if k == "hcho" else 1) if vals else None

        points.append(
            {
                "t": grp[-1]["ts"].strftime("%H:%M"),
                "ts": grp[-1]["ts"].isoformat(),
                "pm25": avg("pm25"),
                "pm10": avg("pm10"),
                "voc": avg("voc"),
                "nox": avg("nox"),
                "hcho": avg("hcho"),
                "temp_c": avg("temp_c"),
                "humidity_pct": avg("humidity_pct"),
            }
        )
    return {"hours": hours, "step_min": step_min, "points": points}


MOBILE_HTML = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Noxo AirLog</title>
<style>
  body{margin:0;padding:16px;background:#0b1220;color:#f1f5f9;font-family:system-ui,-apple-system,sans-serif}
  .card{background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.1);border-radius:16px;padding:14px 16px;margin-bottom:12px}
  .grid{display:grid;grid-template-columns:1fr 1fr;gap:10px}
  .lbl{font-size:.78rem;opacity:.7}.val{font-size:1.45rem;font-weight:800;margin-top:2px}
  .sub{font-size:.75rem;opacity:.65;margin-top:4px}
</style>
</head>
<body>
  <div id="aqi" class="card"><div class="lbl">Loading…</div></div>
  <div id="climate" class="grid"></div>
  <div id="pollutants" class="grid" style="margin-top:10px"></div>
  <div id="state" class="card" style="margin-top:10px"></div>
<script>
function batTxt(c){
  if(!c) return '';
  if(c.error) return `<div class="sub">Collector battery: <span style="color:#F59E0B">${c.error}</span></div>`;
  const warn = !c.plugged || c.battery_pct < 20;
  const col = warn ? (c.battery_pct < 20 ? '#EF4444' : '#F59E0B') : '#22C55E';
  return `<div class="sub" style="opacity:.9">Collector battery: <b style="color:${col}">${c.battery_pct}% · ${c.plugged ? 'charging (' + c.plugged_raw + ')' : 'UNPLUGGED'}</b></div>`;
}
async function refresh(){
  const r = await fetch('/api/now'); const d = await r.json();
  if(d.error){ document.getElementById('aqi').innerText = d.error; return; }
  const darkTxt = ['Good','Moderate','Bad'].includes(d.aqi.tier) ? '#0b1220' : '#fff';
  const aqi = document.getElementById('aqi');
  aqi.style.background = d.aqi.color; aqi.style.color = darkTxt;
  aqi.innerHTML = `<div class="lbl" style="opacity:.85;font-weight:700">OVERALL AQI · ${d.timestamp_display}</div>
    <div style="font-size:1.85rem;font-weight:900;margin:2px 0">${d.aqi.tier}</div>
    <div style="font-size:.85rem;font-weight:700">Dominant: ${d.aqi.dominant_label} (${d.aqi.dominant_value} ${d.aqi.dominant_unit})</div>`;
  document.getElementById('climate').innerHTML = `
    <div class="card" style="margin:0"><div class="lbl">Temperature</div><div class="val">${d.climate.temp_c}°C</div></div>
    <div class="card" style="margin:0"><div class="lbl">Humidity</div><div class="val">${d.climate.humidity_pct}%</div><div class="sub">Optimal ${d.climate.optimal_humidity_range[0]}–${d.climate.optimal_humidity_range[1]}%</div></div>`;
  document.getElementById('pollutants').innerHTML = Object.values(d.pollutants).map(p =>
    `<div class="card" style="margin:0"><div class="lbl">${p.label} · <span style="color:${p.color};font-weight:700">${p.tier}</span></div>
     <div class="val">${p.value ?? '—'} <span style="font-size:.75rem;font-weight:400;opacity:.65">${p.unit}</span></div></div>`
  ).join('');
  const s = d.state;
  const dcTxt = s.deep_clean_active ? `ACTIVE (${s.deep_clean_minutes_left ?? '?'}m left)` : `${s.deep_clean_hours_left}h`;
  document.getElementById('state').innerHTML = `
    <div class="lbl" style="font-weight:700;margin-bottom:6px">PURIFIER STATE</div>
    <div class="sub" style="opacity:.9">Power: <b>${s.power}</b> · Fan: <b>${s.fan_speed}</b> · Night: <b>${s.night_mode ? 'ON' : 'OFF'}</b> · Target: <b>${d.climate.target_humidity_pct}%</b></div>
    <div class="sub" style="opacity:.9">Airflow: <b>${s.airflow ?? '—'}</b> · Oscillation: <b>${s.oscillation ?? '—'}</b></div>
    <div class="sub" style="opacity:.9">Tank: <b>${s.water_tank_ok ? 'OK' : s.water_alert_code}</b> · Filter: <b>${s.filter_life_pct}%</b> · Deep clean: <b>${dcTxt}</b></div>
    ${batTxt(d.collector)}`;
}
refresh(); setInterval(refresh, 30000);
</script>
</body>
</html>"""


class Handler(BaseHTTPRequestHandler):
    # A client that went silent would keep its thread forever. Also the limit for sending a whole answer: a page of
    # /api/rows is about 400 kB, which takes a while over a slow mobile network.
    timeout = 60

    def _send(self, code: int, body: bytes, content_type: str):
        self.send_response(code)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        parsed = urlparse(self.path)
        qs = parse_qs(parsed.query)
        try:
            if parsed.path == "/api/now":
                payload = json.dumps(build_now_payload()).encode("utf-8")
                self._send(200, payload, "application/json; charset=utf-8")
            elif parsed.path == "/api/history":
                hours = min(max(int(qs.get("hours", ["6"])[0]), 1), 72)
                step = min(max(int(qs.get("step", ["2"])[0]), 1), 60)
                payload = json.dumps(build_history_payload(hours, step)).encode("utf-8")
                self._send(200, payload, "application/json; charset=utf-8")
            elif parsed.path == "/api/rows":
                since = max(int(qs.get("since", ["0"])[0]), 0)
                limit = min(max(int(qs.get("limit", ["5000"])[0]), 1), SYNC_MAX_LIMIT)
                payload = json.dumps(build_rows_payload(since, limit), separators=(",", ":")).encode("utf-8")
                self._send(200, payload, "application/json; charset=utf-8")
            elif parsed.path == "/api/events":
                payload = json.dumps(build_events_payload()).encode("utf-8")
                self._send(200, payload, "application/json; charset=utf-8")
            elif parsed.path == "/api/export":
                with tempfile.TemporaryFile() as f:   # whole before the answer starts: its size and errors are known then
                    transfer.write_export(find_csv(), build_events_payload()["events"], f)
                    self.send_response(200)
                    self.send_header("Content-Type", "application/zip")
                    self.send_header("Content-Length", str(f.tell()))
                    self.end_headers()
                    f.seek(0)
                    shutil.copyfileobj(f, self.wfile)
            elif parsed.path == "/api/import":
                self._pass_to_logger("GET", "/api/phones")   # may this phone import? Asked before the upload
            elif parsed.path in ("/api/control", "/api/phones"):
                self._pass_to_logger("GET", parsed.path)
            elif parsed.path in ("/", "/index.html"):
                self._send(200, MOBILE_HTML.encode("utf-8"), "text/html; charset=utf-8")
            else:
                self._send(404, b'{"error":"Not found"}', "application/json")
        except Exception as exc:
            err = json.dumps({"error": str(exc)}).encode("utf-8")
            self._send(500, err, "application/json")

    def _pass_to_logger(self, method: str, path: str, body: bytes | None = None):
        status, payload = self._ask_logger(method, path, body, self.headers["Content-Type"])
        self._send(status, payload, "application/json; charset=utf-8")

    def _ask_logger(self, method: str, path: str, body: bytes | None = None, content_type: str | None = None,
                    timeout: float = 3 * control.CONFIRM_S) -> tuple[int, bytes]:
        """Control and pairing run in logger.py (control.py), which has the connection to the purifier."""
        if ipaddress.ip_address(self.client_address[0]) not in TAILSCALE:
            return 403, b'{"error":"control works only over Tailscale"}'
        headers = {k: v for k, v in (("Authorization", self.headers["Authorization"]), ("Content-Type", content_type)) if v}
        conn = http.client.HTTPConnection("127.0.0.1", control.PORT, timeout=timeout)
        try:
            conn.request(method, path, body, headers)
            answer = conn.getresponse()
            status, payload = answer.status, answer.read()
        except (OSError, http.client.HTTPException):
            status, payload = 503, b'{"error":"the collector\'s logger is not answering"}'
        finally:
            conn.close()
        return status, payload

    def _import_history(self) -> tuple[int, bytes]:
        """An export from another collector: api.py checks the file, logger.py merges its readings."""
        def error(status, text):
            return status, json.dumps({"error": text}).encode("utf-8")

        length = self.headers.get("Content-Length", "")
        if self.headers.get("Content-Type") != "application/zip" or not (length.isascii() and length.isdigit()):
            return error(400, "send the export as application/zip")
        if int(length) > transfer.MAX_ZIP:
            return error(413, "the file is too large")
        status, payload = self._ask_logger("GET", "/api/phones")
        if status != 200:
            return status, payload
        if not _import_lock.acquire(blocking=False):
            return error(409, "another import is running")
        try:
            with tempfile.TemporaryFile() as f:
                left = int(length)
                while left and (chunk := self.rfile.read(min(left, 1 << 16))):
                    f.write(chunk)
                    left -= len(chunk)
                notes = transfer.unpack(f, transfer.IMPORT_FILE)
            status, payload = self._ask_logger("POST", "/api/import", b"{}", "application/json", IMPORT_S)
            if status == 200:
                payload = json.dumps({**json.loads(payload), "notes": transfer.add_notes(notes, EVENTS_FILE)}).encode("utf-8")
            return status, payload
        except ValueError as exc:
            return error(400, str(exc))
        except OSError as exc:
            return error(500, f"the history can't be saved: {exc.strerror or exc}")
        finally:
            Path(transfer.IMPORT_FILE).unlink(missing_ok=True)
            _import_lock.release()

    def do_POST(self):
        path = urlparse(self.path).path
        if path == "/api/import":
            self.close_connection = True   # a refused file is not read
            status, payload = self._import_history()
            self._send(status, payload, "application/json; charset=utf-8")
            return
        if path not in ("/api/events", "/api/control", "/api/schedules", "/api/limits", "/api/notifications", "/api/pair", "/api/phones"):
            self._send(404, b'{"error":"Not found"}', "application/json")
            return
        try:
            length = int(self.headers.get("Content-Length", ""))
        except ValueError:
            length = -1
        if not 0 < length <= PHONE_EVENT_MAX_BYTES:
            self._send(400, b'{"error":"Content-Length missing or too large"}', "application/json")
            return
        if path != "/api/events":
            self._pass_to_logger("POST", path, self.rfile.read(length))
            return
        body = self.rfile.read(length)
        # A web page can't send this type to another address without asking first, and nothing here allows it (as in control.py).
        if self.headers.get("Content-Type", "").split(";")[0].strip() != "application/json":
            self._send(400, b'{"error":"Content-Type must be application/json"}', "application/json")
            return
        try:
            payload = add_phone_event(body)
            self._send(200, json.dumps(payload).encode("utf-8"), "application/json; charset=utf-8")
        except ValueError as exc:
            self._send(400, json.dumps({"error": str(exc)}).encode("utf-8"), "application/json")
        except Exception as exc:
            self._send(500, json.dumps({"error": str(exc)}).encode("utf-8"), "application/json")

    def log_message(self, format, *args):
        pass


if __name__ == "__main__":
    server = ThreadingHTTPServer(("0.0.0.0", PORT), Handler)
    try:
        source = str(find_csv())
    except FileNotFoundError:   # fresh install: logger.py hasn't written its first reading yet
        source = "no env.csv yet — waiting for logger.py"
    print(f"API listening on http://0.0.0.0:{PORT} (reading {source})", flush=True)
    server.serve_forever()