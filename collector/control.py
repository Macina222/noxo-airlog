"""Purifier control and pairing. Runs inside logger.py, which owns the only connection to the purifier.

Serves /api/control, /api/schedules (schedules.py), /api/pair and /api/phones on 127.0.0.1 only; api.py passes them on for clients on Tailscale. The key
is checked here, not in api.py, because every program on the collector can reach this port.
Design: docs/superpowers/specs/2026-12-27-purifier-control-design.md and 2026-12-28-state-controls-design.md
"""
import hashlib
import json
import os
import secrets
import shutil
import subprocess
import tempfile
import threading
import time
import traceback
from collections import deque
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOME = os.path.expanduser("~")
# {"sha", "name", "paired"} per phone, sha = SHA-256 of its key; delete the file to unpair all
KEYS_FILE = os.path.join(HOME, "airlog_keys.json")
LIMITS_FILE = os.path.join(HOME, "airlog_limits.json")
NOTIFICATIONS_FILE = os.path.join(HOME, "airlog_notifications.json")
CODE_FILE = os.path.join(HOME, "airlog_pair_code.json")   # read by setup.py --code
PORT = 8001
MAX_BODY = 1024

CONTROLLED = {"358K"}   # models whose commands were tried on a real purifier (by MQTT product type)
CONFIRM_S = 5
COMMANDS_PER_MIN = 30
REMOTE_S = 60
REMOTE_STARTS = 5       # per REMOTE_STARTS_S: otherwise any device on Tailscale could wait all day for an ordinary press
REMOTE_STARTS_S = 60 * 60
CODE_S = 120
CLAIM_S = 30            # time to collect the key after the press
CODE_TRIES = 5
MAX_NAME = 40
CODE_PAUSE_S = 15 * 60  # wrong codes are counted over this time, also across pairings: a new code gives no new tries
REMOTE_REASON = "PRC"   # mode-reason of a change made with the purifier's remote


class ControlError(Exception):
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status


def _is_int(v, low: int, high: int) -> bool:
    return isinstance(v, int) and not isinstance(v, bool) and low <= v <= high


def command_data(body) -> dict:
    """One setting from the app, e.g. {"night": true} → the purifier's STATE-SET fields. ControlError 400 on anything else."""
    if not isinstance(body, dict) or len(body) != 1:
        raise ControlError(400, "send exactly one setting")
    (name, v), = body.items()
    if name in ("power", "night", "humidifier") and isinstance(v, bool):
        key, on = {"power": ("fpwr", "ON"), "night": ("nmod", "ON"), "humidifier": ("hume", "HUMD")}[name]
        return {key: on if v else "OFF"}
    if name == "fan":
        if v == "auto":
            return {"fpwr": "ON", "auto": "ON"}
        if _is_int(v, 1, 10):
            return {"fpwr": "ON", "auto": "OFF", "fnsp": f"{v:04d}"}
    if name == "humidity":
        if v == "auto":
            return {"hume": "HUMD", "haut": "ON"}
        if _is_int(v, 30, 70) and v % 5 == 0:
            return {"hume": "HUMD", "haut": "OFF", "humt": f"{v:04d}"}
    if name == "oscillation":
        on = {"fpwr": "ON", "oson": "ON"}
        if v == "off":
            return {"oson": "OFF"}
        if v == "breeze":
            return {**on, "ancp": "BRZE"}
        if type(v) is int and v in (45, 90):
            return {**on, "ancp": f"{v:04d}"}
        # The purifier ignores the angles unless CUST comes with them. Equal ends = a fixed direction.
        if (isinstance(v, list) and len(v) == 2 and all(_is_int(a, 5, 355) for a in v)
                and (v[0] == v[1] or v[1] - v[0] >= 30)):
            return {**on, "ancp": "CUST", "osal": f"{v[0]:04d}", "osau": f"{v[1]:04d}"}
    if name == "timer":
        if _is_int(v, 0, 0):
            return {"sltm": "OFF"}
        if _is_int(v, 15, 540):
            return {"sltm": f"{v:04d}"}
    if name == "airflow" and v in ("front", "back"):
        return {"fdir": "ON" if v == "front" else "OFF"}
    raise ControlError(400, f"wrong setting or value: {name}")


def _number(v):
    return int(v) if isinstance(v, str) and v.isdigit() else None


def _oson(s: dict):
    return "ON" if s.get("oson") == "OION" else s.get("oson")   # OION: on, but not moving right now


def app_state(s: dict) -> dict:
    """The purifier's fields in the same form as the commands; None = not known yet."""
    def flag(key, on="ON"):
        return None if s.get(key) is None else s[key] == on

    preset = s.get("ancp")
    if _oson(s) != "ON":
        oscillation = None if s.get("oson") is None else "off"
    elif preset == "BRZE":
        oscillation = "breeze"
    elif preset == "CUST":
        oscillation = [_number(s.get("osal")), _number(s.get("osau"))]
    else:
        oscillation = _number(preset)
    return {
        "power": flag("fpwr"),
        "fan": "auto" if s.get("auto") == "ON" else _number(s.get("fnsp")),
        "night": flag("nmod"),
        "humidifier": flag("hume", "HUMD"),
        "humidity": "auto" if s.get("haut") == "ON" else _number(s.get("humt")),
        "oscillation": oscillation,
        "timer": 0 if s.get("sltm") == "OFF" else _number(s.get("sltm")),
        "airflow": {"ON": "front", "OFF": "back"}.get(s.get("fdir")),
    }


def _matches(state: dict, data: dict) -> bool:
    for key, want in data.items():
        got = _oson(state) if key == "oson" else state.get(key)
        if key == "sltm" and want != "OFF":   # counts down: 20 min is reported as 0019 at once
            left = _number(got)
            if left is None or not int(want) - 2 <= left <= int(want):
                return False
        elif got != want:
            return False
    return True


def _write_private(path: str, data) -> None:
    # Its own name for every save: two phones can save at once. mkstemp makes it readable only by this user.
    fd, tmp = tempfile.mkstemp(prefix=os.path.basename(path) + ".", dir=os.path.dirname(path))
    try:
        with os.fdopen(fd, "w") as f:
            json.dump(data, f)
        os.replace(tmp, path)
    except BaseException:
        os.remove(tmp)
        raise


def _sha(key: str) -> str:
    return hashlib.sha256(key.encode()).hexdigest()


LIMITS = ("pm25", "pm10", "voc", "nox", "hcho")


def load_limits() -> dict:
    """The alert limits that the paired phones share, also for notify.py. {} = none were sent yet."""
    try:
        with open(LIMITS_FILE) as f:
            return clean_limits(json.load(f))
    except FileNotFoundError:
        return {}
    except (OSError, ValueError, ControlError) as e:   # a phone sends them again
        print(f"{LIMITS_FILE} can't be read: {e}", flush=True)
        return {}


def clean_limits(v) -> dict:
    if not (isinstance(v, dict) and set(v) == set(LIMITS)
            and all(isinstance(x, (int, float)) and not isinstance(x, bool) and 0 < x < 1e6 for x in v.values())):
        raise ControlError(400, "wrong alert limits")
    return v


# What the app can turn off: the rules of notify.py without new_phone, or a stranger's phone could silence the push about itself.
# Same keys: PushRule in the app's data/Notifications.kt.
NOTIFICATIONS = ("indoor_pm25", "indoor_voc", "indoor_hcho", "water_tank", "tank_question", "filter", "schedule_missed",
                 "forecast_storm", "forecast_gusts", "forecast_smog", "forecast_airing", "collector_stale", "collector_power")


def load_notifications() -> dict | None:
    """The notification settings from the app, for notify.py. None = none were sent yet, so notify_config.json counts."""
    try:
        with open(NOTIFICATIONS_FILE) as f:
            return clean_notifications(json.load(f))
    except FileNotFoundError:
        return None
    except (OSError, ValueError, ControlError) as e:
        print(f"{NOTIFICATIONS_FILE} can't be read: {e}", flush=True)
        return None


def valid_hours(v) -> bool:
    """[start, end) in full hours."""
    return isinstance(v, list) and len(v) == 2 and all(type(h) is int and 0 <= h <= 23 for h in v)


def clean_notifications(v) -> dict:
    if not (isinstance(v, dict) and set(v) == {"quiet", "quiet_hours", "enabled"} and isinstance(v["quiet"], bool)
            and valid_hours(v["quiet_hours"]) and v["quiet_hours"][0] != v["quiet_hours"][1]
            and isinstance(v["enabled"], dict) and set(v["enabled"]) == set(NOTIFICATIONS)
            and all(isinstance(on, bool) for on in v["enabled"].values())):
        raise ControlError(400, "wrong notification settings")
    return v


def _notification_info() -> dict:
    import notify   # here, because notify.py imports this file
    return notify.app_settings()


def _load_keys() -> list[dict]:
    """ControlError 500 when the file can't be read: as an empty list it would unpair the phones, and pairing would erase them."""
    try:
        with open(KEYS_FILE) as f:
            keys = json.load(f)
        if not isinstance(keys, list):
            raise ValueError("wrong contents")
    except FileNotFoundError:
        return []
    except (OSError, ValueError) as e:
        print(f"{KEYS_FILE} can't be read: {e}", flush=True)
        raise ControlError(500, "the list of paired phones can't be read, see the logger's log") from None
    return [k for k in keys if isinstance(k, dict) and isinstance(k.get("sha"), str) and isinstance(k.get("name"), str)
            and isinstance(k.get("paired"), int)]


def _find(key: str, phones: list[dict]) -> dict | None:
    digest = _sha(key)
    return next((p for p in phones if secrets.compare_digest(digest.encode(), p["sha"].encode())), None)


def _clean_name(name) -> str:
    """The phone's model, shown on the other phones: it comes from the network, so no control characters or long texts."""
    text = "".join(c for c in name if c.isprintable())[:MAX_NAME].strip() if isinstance(name, str) else ""
    return text or "Phone"


def _notify_code(code: str | None) -> None:
    """Shows the code on a Termux collector's screen, or removes it (None). Elsewhere: setup.py --code."""
    cmd = (["termux-notification", "--id", "airlog-pair", "--title", "Noxo AirLog pairing code", "--content", code]
           if code else ["termux-notification-remove", "airlog-pair"])
    if not shutil.which(cmd[0]):
        return

    def run():
        try:
            subprocess.run(cmd, stdin=subprocess.DEVNULL, capture_output=True, timeout=10)
        except (OSError, subprocess.SubprocessError) as e:
            print("pairing code notification failed:", type(e).__name__, flush=True)
    threading.Thread(target=run, daemon=True).start()   # hangs when the Termux:API app is missing


class Control:
    def __init__(self, root: str, publish, connected):
        """publish(payload dict) sends to the purifier's command topic; connected() tells if the purifier is there."""
        self.supported = root in CONTROLLED
        self._publish, self._connected = publish, connected
        self._cond = threading.Condition()   # guards everything below
        self._state: dict = {}
        self._timer_at = 0.0                 # when the sleep timer had the value in _state
        self._seq = 0                        # state messages received
        self._sent: deque = deque()          # times of the last commands
        self._wrong: deque = deque()         # times of the last wrong codes
        self._remote_starts: deque = deque()  # times of the last pairings with the remote
        self._pairing: dict | None = None
        self._one_command = threading.Lock()
        self.schedules = None                # schedules.py, set by logger.py
        self.import_history = None           # transfer.merge, set by logger.py

    # ── from the purifier ──

    def on_message(self, j: dict) -> None:
        """Every CURRENT-STATE / STATE-CHANGE from logger.py. Never raises: an exception there ends the logger."""
        try:
            self._on_state(j)
        except Exception:
            traceback.print_exc()

    def _on_state(self, j: dict) -> None:
        new = {k: v[-1] if isinstance(v, list) else v for k, v in j.get("product-state", {}).items()}
        restore = None
        with self._cond:
            before = self._state.get("nmod")
            if new.get("sltm", self._state.get("sltm")) != self._state.get("sltm"):
                self._timer_at = time.monotonic()
            self._state.update(new)
            self._seq += 1
            p = self._pairing
            if (p and p["method"] == "remote" and not p["pressed"] and time.monotonic() < p["expires"]
                    and j.get("msg") == "STATE-CHANGE" and j.get("mode-reason") == REMOTE_REASON
                    and before is not None and self._state.get("nmod") != before):
                p["pressed"] = True
                p["expires"] = time.monotonic() + CLAIM_S
                restore = before
            self._cond.notify_all()
        if restore is not None:
            self._send({"nmod": restore})

    def forget_state(self) -> None:
        """The connection was lost: what changes until the next CURRENT-STATE is not known."""
        with self._cond:
            self._state.clear()

    def _send(self, data: dict) -> None:
        self._publish({"msg": "STATE-SET", "time": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
                       "mode-reason": "LAPP", "data": data})

    # ── commands ──

    def paired(self, key: str) -> bool:
        return _find(key, _load_keys()) is not None

    def phone_id(self, key: str) -> str:
        phone = _find(key, _load_keys())
        if phone is None:
            raise ControlError(401, "this phone is not paired")
        return phone["sha"][:12]

    def phone_names(self) -> dict:
        return {p["sha"][:12]: p["name"] for p in _load_keys()}

    def state(self) -> dict | None:
        """None = the purifier is not connected, or its state is not known yet."""
        with self._cond:
            return self._app_state() if self._connected() and "fpwr" in self._state else None

    def _app_state(self) -> dict:
        """app_state with the sleep timer as it is now: the purifier does not have to report every minute of it."""
        s = app_state(self._state)
        if s["timer"]:
            s["timer"] = max(0, s["timer"] - int((time.monotonic() - self._timer_at) // 60))
        return s

    def info(self, key: str) -> dict:
        paired = self.paired(key)
        out = {"supported": self.supported, "connected": self.state() is not None, "paired": paired}
        if paired:
            with self._cond:
                out["state"] = self._app_state()
            out["limits"] = load_limits()
            out["notifications"] = _notification_info()
            if self.schedules:
                out.update(self.schedules.info(self.phone_id(key)))
        return out

    def command(self, key: str, body) -> dict:
        self._check_model()
        if not self.paired(key):
            raise ControlError(401, "this phone is not paired")
        data = command_data(body)
        with self._cond:
            self._drop_old(self._sent, 60)
            if len(self._sent) >= COMMANDS_PER_MIN:
                raise ControlError(429, "too many commands, wait a minute")
            self._sent.append(time.monotonic())
        return {"state": self.apply(data)}

    def apply(self, data: dict) -> dict:
        """Sends the fields and returns the state once the purifier confirmed them. Also for schedules.py."""
        if not self._one_command.acquire(timeout=CONFIRM_S):
            raise ControlError(429, "another command is still running")
        try:
            self._check_connected()
            with self._cond:
                if _matches(self._state, data) and data.get("sltm", "OFF") == "OFF":
                    return self._app_state()
                seq = self._seq
            self._send(data)
            with self._cond:
                if not self._cond.wait_for(lambda: self._seq > seq and _matches(self._state, data), CONFIRM_S):
                    raise ControlError(504, "the purifier did not confirm the change")
                if "sltm" in data:   # also when it had the same value before
                    self._timer_at = time.monotonic()
                return self._app_state()
        finally:
            self._one_command.release()

    def _check_model(self) -> None:
        if not self.supported:
            raise ControlError(400, "control is not supported for this purifier model")

    def _check_connected(self) -> None:
        if self.state() is None:
            raise ControlError(503, "the purifier is not connected")

    @staticmethod
    def _drop_old(times: deque, seconds: float) -> None:
        while times and time.monotonic() - times[0] >= seconds:
            times.popleft()

    # ── pairing ──

    def pair(self, body) -> tuple[int, dict]:
        self._check_model()
        if not isinstance(body, dict):
            raise ControlError(400, "body must be an object")
        if "method" in body:
            return 200, self._start_pairing(body["method"], body.get("id"), body.get("name"))
        return self._finish_pairing(body.get("id"), body.get("code"))

    def _check_tries(self) -> None:
        self._drop_old(self._wrong, CODE_PAUSE_S)
        if len(self._wrong) >= CODE_TRIES:
            raise ControlError(429, "too many wrong codes, try again in 15 minutes")

    def _start_pairing(self, method, old_id, name) -> dict:
        """old_id: the caller's own running pairing, which the new one replaces (from the remote to the code)."""
        if method not in ("remote", "code"):
            raise ControlError(400, 'method must be "remote" or "code"')
        if method == "remote":
            self._check_connected()
        with self._cond:
            p = self._pairing
            if p and time.monotonic() < p["expires"] and p["id"] != old_id:
                raise ControlError(409, "another phone is pairing, wait 2 minutes")
            code = None
            if method == "remote":
                if self._state.get("fpwr") != "ON":
                    raise ControlError(409, "the purifier is off, turn it on first")
                self._drop_old(self._remote_starts, REMOTE_STARTS_S)
                if len(self._remote_starts) >= REMOTE_STARTS:
                    raise ControlError(429, "too many tries with the remote, use a code or try again in an hour")
                self._remote_starts.append(time.monotonic())
            else:
                self._check_tries()
                code = f"{secrets.randbelow(10 ** 6):06d}"
                _write_private(CODE_FILE, {"code": code, "expires": time.time() + CODE_S})
            seconds = REMOTE_S if method == "remote" else CODE_S
            self._pairing = {"id": secrets.token_urlsafe(16), "method": method, "code": code, "pressed": False,
                             "name": _clean_name(name), "expires": time.monotonic() + seconds}
            started = {"id": self._pairing["id"], "expires_in": seconds}
        if code:
            _notify_code(code)
        return started

    def _finish_pairing(self, pair_id, code) -> tuple[int, dict]:
        with self._cond:
            p = self._pairing
            if not p or p["id"] != pair_id or time.monotonic() >= p["expires"]:
                raise ControlError(410, "pairing expired, start again")
            if p["method"] == "remote":
                if not p["pressed"]:
                    return 202, {"waiting": True}
            else:
                self._check_tries()
                if not secrets.compare_digest(str(code).encode(), p["code"].encode()):
                    self._wrong.append(time.monotonic())
                    if len(self._wrong) >= CODE_TRIES:
                        self._pairing = None
                    self._check_tries()
                    raise ControlError(400, f"wrong code, tries left: {CODE_TRIES - len(self._wrong)}")
            key = secrets.token_urlsafe(32)
            _write_private(KEYS_FILE, _load_keys() + [{"sha": _sha(key), "name": p["name"], "paired": int(time.time())}])
            self._pairing = None
            self._wrong.clear()
        if p["method"] == "code":
            _notify_code(None)
            try:
                os.remove(CODE_FILE)
            except OSError:
                pass
        print("a phone was paired by", p["method"], flush=True)
        return 200, {"key": key}

    # ── paired phones ──

    @staticmethod
    def _phones(phones: list[dict], own: dict | None) -> dict:
        return {"phones": [{"id": p["sha"][:12], "name": p["name"], "paired": p["paired"], "this": p is own} for p in phones]}

    def phones(self, key: str) -> dict:
        phones = _load_keys()
        own = _find(key, phones)
        if own is None:
            raise ControlError(401, "this phone is not paired")
        return self._phones(phones, own)

    def remove_phone(self, key: str, body) -> dict:
        """Any paired phone can remove any other, otherwise a lost one could not be cut off."""
        with self._cond:   # as in _finish_pairing, so that neither writes over the other's change
            phones = _load_keys()
            own = _find(key, phones)
            if own is None:
                raise ControlError(401, "this phone is not paired")
            if not isinstance(body, dict) or list(body) != ["remove"] or not isinstance(body["remove"], str):
                raise ControlError(400, 'send {"remove": id}')
            left = [p for p in phones if p["sha"][:12] != body["remove"]]
            if len(left) < len(phones):
                _write_private(KEYS_FILE, left)
                print("a paired phone was removed", flush=True)
        return self._phones(left, own)

    # ── alert limits ──

    def set_limits(self, key: str, body) -> dict:
        if not self.paired(key):
            raise ControlError(401, "this phone is not paired")
        _write_private(LIMITS_FILE, clean_limits(body))
        return {"limits": body}

    # ── notifications ──

    def set_notifications(self, key: str, body) -> dict:
        if not self.paired(key):
            raise ControlError(401, "this phone is not paired")
        _write_private(NOTIFICATIONS_FILE, clean_notifications(body))
        return {"notifications": _notification_info()}

    # ── history from another collector ──

    def add_history(self, key: str) -> dict:
        """Merges the file that api.py has unpacked (transfer.py)."""
        if not self.paired(key):
            raise ControlError(401, "this phone is not paired")
        try:
            result = self.import_history()
        except ValueError as e:
            raise ControlError(400, str(e)) from None
        except OSError as e:   # e.g. a full disk
            traceback.print_exc()
            raise ControlError(500, f"the history can't be saved: {e.strerror or e}") from None
        print("history imported:", result, flush=True)
        return result

    # ── local server ──

    def serve(self, port: int = PORT) -> ThreadingHTTPServer | None:
        try:
            server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
        except OSError as e:
            print(f"control is off, port {port} can't be opened: {e}", flush=True)
            return None
        server.control = self
        threading.Thread(target=server.serve_forever, daemon=True).start()
        return server


class Handler(BaseHTTPRequestHandler):
    timeout = 10   # a client that never sends its body

    def _answer(self, handle) -> None:
        try:
            status, payload = handle()
        except ControlError as e:
            status, payload = e.status, {"error": str(e)}
        except Exception:
            traceback.print_exc()
            status, payload = 500, {"error": "control failed, see the logger's log"}
        body = json.dumps(payload).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def _key(self) -> str:
        return self.headers.get("Authorization", "").removeprefix("Bearer ").strip()

    def _body(self):
        # A web page can't send this type to another address without asking first, and nothing here allows it.
        if self.headers.get("Content-Type", "").split(";")[0].strip() != "application/json":
            raise ControlError(400, "Content-Type must be application/json")
        length = self.headers.get("Content-Length", "")
        if not (length.isascii() and length.isdigit()) or not 0 < int(length) <= MAX_BODY:
            raise ControlError(400, "Content-Length missing or too large")
        try:
            return json.loads(self.rfile.read(int(length)))
        except (ValueError, RecursionError):
            raise ControlError(400, "body is not JSON") from None

    def do_GET(self):
        def handle():
            if self.path == "/api/control":
                return 200, self.server.control.info(self._key())
            if self.path == "/api/phones":
                return 200, self.server.control.phones(self._key())
            raise ControlError(404, "Not found")
        self._answer(handle)

    def do_POST(self):
        def handle():
            if self.path == "/api/control":
                return 200, self.server.control.command(self._key(), self._body())
            if self.path == "/api/schedules" and self.server.control.schedules:
                return 200, self.server.control.schedules.change(self._key(), self._body())
            if self.path == "/api/limits":
                return 200, self.server.control.set_limits(self._key(), self._body())
            if self.path == "/api/notifications":
                return 200, self.server.control.set_notifications(self._key(), self._body())
            if self.path == "/api/pair":
                return self.server.control.pair(self._body())
            if self.path == "/api/phones":
                return 200, self.server.control.remove_phone(self._key(), self._body())
            if self.path == "/api/import" and self.server.control.import_history:
                self._body()   # {}; as everywhere, no answer to a web page
                return 200, self.server.control.add_history(self._key())
            raise ControlError(404, "Not found")
        self._answer(handle)

    def log_message(self, format, *args):
        pass
