"""Schedules: from – to, use these settings, then go back to the earlier ones. Runs inside logger.py, next to control.py.

Design: docs/superpowers/specs/2026-12-28-schedules-design.md
"""
import contextlib
import json
import os
import re
import secrets
import threading
import time
import traceback
from datetime import date, datetime, timedelta
from datetime import time as clock_time
from math import acos, asin, cos, degrees, radians, sin

from control import ControlError, _is_int, _write_private, command_data

# {"schedules", "alarms" (per phone), "runs" (periods that started and are not put back yet), "missed", "done"}
FILE = os.path.join(os.path.expanduser("~"), "airlog_schedules.json")
TICK_S = 30
MAX_SCHEDULES = 20
ALARM_WITHIN_S = 12 * 3600   # a later alarm, e.g. Monday's on a Saturday evening, is not the end of this night
RANG_S = 120                 # the phone's clock may be ahead of the collector's
# Order of sending; the other way round at the end. Night mode changes the fan speed, and a fan or oscillation command
# turns the purifier on, so power has to be last there.
ORDER = ("power", "night", "fan", "humidifier", "oscillation")
WAITING = "waiting until the purifier is turned on"
AWAY = "the purifier is not connected"


def _group(name: str) -> str:
    return "humidifier" if name == "humidity" else name   # one thing to go back to: off, or a target


def _by_group(settings: dict) -> dict:
    return {_group(name): {name: v} for name, v in settings.items()}


def _current(state: dict, group: str) -> dict | None:
    """The present value as a command, to compare with or to go back to. None = not known, or it can't be sent."""
    name = "humidity" if group == "humidifier" and state["humidifier"] else group
    body = {name: state[name]}
    try:
        command_data(body)
    except ControlError:
        return None
    return body


# ── when ──

def sun(day: date, lat: float, lon: float, rise: bool) -> int | None:
    """Sunrise or sunset in epoch seconds, within a few minutes. None = the sun does not rise or set."""
    n = day.toordinal() - date(2000, 1, 1).toordinal() - lon / 360
    m = radians(357.5291 + 0.98560028 * n)
    path = m + radians(1.9148 * sin(m) + 0.02 * sin(2 * m) + 0.0003 * sin(3 * m) + 180 + 102.9372)
    noon = n + 0.0053 * sin(m) - 0.0069 * sin(2 * path)
    tilt = asin(sin(path) * sin(radians(23.44)))
    x = (sin(radians(-0.833)) - sin(radians(lat)) * sin(tilt)) / (cos(radians(lat)) * cos(tilt))
    if not -1 <= x <= 1:
        return None
    half = degrees(acos(x)) / 360
    return int(946728000 + 86400 * (noon - half if rise else noon + half))   # 1 January 2000, 12:00 UTC


def _at(day: date, clock: str) -> int:
    return int(datetime.combine(day, clock_time.fromisoformat(clock)).timestamp())   # the collector's local time


def period(s: dict, day: date, alarms: list) -> tuple[int, int] | None:
    """Start and end of the period that starts on this day; alarms: the phone's last one that rang, and its next one."""
    start = sun(day, s["lat"], s["lon"], False) if s["start"] == "sunset" else _at(day, s["start"])
    if start is None:
        return None

    def first(times) -> int | None:
        return min((t for t in times if t is not None and t > start), default=None)

    days = [day + timedelta(days=i) for i in range(3)]
    if s["end"] == "sunrise":
        end = first(sun(d, s["lat"], s["lon"], True) for d in days)
    elif s["end"] == "alarm":
        end = first(_at(d, s["fallback"]) for d in days)
        alarm = first(alarms)
        if alarm and alarm <= max(end, start + ALARM_WITHIN_S):
            end = alarm
    else:
        end = first(_at(d, s["end"]) for d in days)
    return (start, end) if end else None


# ── what the app sends ──

def clean(s) -> dict:
    """The schedule with only the known fields; ControlError 400 when something is wrong."""
    def check(ok, what):
        if not ok:
            raise ControlError(400, f"wrong schedule: {what}")

    def is_clock(v) -> bool:
        return isinstance(v, str) and re.fullmatch("([01][0-9]|2[0-3]):[0-5][0-9]", v) is not None

    check(isinstance(s, dict), "not an object")
    check(isinstance(s.get("on"), bool), "on")
    days, start, end, settings = s.get("days"), s.get("start"), s.get("end"), s.get("settings")
    check(isinstance(days, list) and days and all(_is_int(d, 0, 6) for d in days) and len(set(days)) == len(days), "days")
    check(start == "sunset" or is_clock(start), "start")
    check(end in ("sunrise", "alarm") or is_clock(end) and end != start, "end")
    out = {"on": s["on"], "days": sorted(days), "start": start, "end": end}
    if end == "alarm":
        check(is_clock(s.get("fallback")) and s["fallback"] != start, "fallback")
        out["fallback"] = s["fallback"]
    if start == "sunset" or end == "sunrise":
        for name, limit in (("lat", 90), ("lon", 180)):
            v = s.get(name)
            check(isinstance(v, (int, float)) and not isinstance(v, bool) and -limit <= v <= limit, name)
            out[name] = v
    check(isinstance(settings, dict) and settings, "settings")
    groups = _by_group(settings)
    check(len(groups) == len(settings) and set(groups) <= set(ORDER), "settings")
    check(settings.get("power") is not False or len(settings) == 1, "power off goes alone")
    for body in groups.values():
        command_data(body)
    out["settings"] = settings
    return out


class Schedules:
    def __init__(self, control):
        self._control = control
        self._lock = threading.Lock()   # guards _data; never held while a command is on its way
        self._wake = threading.Event()
        self._data = {"schedules": [], "alarms": {}, "runs": [], "missed": {}, "done": {}}
        try:
            with open(FILE) as f:
                saved = json.load(f)
            if not isinstance(saved, dict) or any(type(saved.get(k)) is not type(v) for k, v in self._data.items()):
                raise ValueError("wrong contents")
            self._data = saved
        except FileNotFoundError:
            pass
        except (OSError, ValueError) as e:
            print(f"schedules can't be read, starting without them (kept as {FILE}.broken):", e, flush=True)
            with contextlib.suppress(OSError):
                os.replace(FILE, FILE + ".broken")   # the next save would write over it

    def start(self) -> None:
        def loop():
            while True:
                try:
                    self.tick()
                except Exception:
                    traceback.print_exc()
                self._wake.wait(TICK_S)
                self._wake.clear()
        threading.Thread(target=loop, daemon=True).start()

    def _save(self) -> None:
        _write_private(FILE, self._data)

    # ── requests ──

    def info(self, phone: str) -> dict:
        with self._lock:
            return self._info(phone)

    def _info(self, phone: str) -> dict:
        now, names = time.time(), self._control.phone_names()
        self._drop_alarms(names)
        shown = []
        for s in self._data["schedules"]:
            active = self._active(s, now)
            notes = [r["note"] for r in self._data["runs"] if r["id"] == s["id"] and r["note"]]
            missed = self._data["missed"].get(s["id"])
            shown.append({**s, "active": active is not None, "next": active or self._upcoming(s, now),
                          "note": notes[-1] if notes else f"last time: {missed}" if missed else None,
                          "alarm_phone": names.get(s.get("phone"))})
        return {"schedules": shown, "alarm": self._data["alarms"].get(phone, [None, None])[1]}

    def change(self, key: str, body) -> dict:
        phone = self._control.phone_id(key)
        if not isinstance(body, dict) or len(body) != 1:
            raise ControlError(400, "send save, delete or alarm")
        (what, v), = body.items()
        with self._lock:
            if what == "save":
                self._save_schedule(phone, v)
            elif what == "delete":
                self._data["schedules"] = [s for s in self._data["schedules"] if s["id"] != v]
            elif what == "alarm" and (v is None or _is_int(v, 0, 2 ** 40)):
                self._set_alarm(phone, v)
            else:
                raise ControlError(400, "send save, delete or alarm")
            self._save()
            answer = self._info(phone)
        self._wake.set()
        return answer

    def _save_schedule(self, phone: str, v) -> None:
        new, all_of_them = clean(v), self._data["schedules"]
        old = None
        if v.get("id") is not None:
            old = next((s for s in all_of_them if s["id"] == v["id"]), None)
            if old is None:
                raise ControlError(400, "this schedule was deleted")
        elif len(all_of_them) >= MAX_SCHEDULES:
            raise ControlError(400, f"no more than {MAX_SCHEDULES} schedules")
        new["id"] = old["id"] if old else secrets.token_hex(4)
        if new["end"] == "alarm":   # switching it on and off on another phone does not change whose alarm it is
            owner = old and old.get("phone")
            new["phone"] = owner if owner in self._control.phone_names() else phone
        if old:
            all_of_them[all_of_them.index(old)] = new
        else:
            all_of_them.append(new)
        for kept in ("missed", "done"):
            self._data[kept].pop(new["id"], None)

    def _set_alarm(self, phone: str, t: int | None) -> None:
        rang, old = self._data["alarms"].get(phone, [None, None])
        # A ringing alarm is replaced by the next one at once, but this period still has to end with it.
        if old is not None and old != t and old <= time.time() + RANG_S:
            rang = old
        self._data["alarms"][phone] = [rang, t]

    def _drop_alarms(self, names: dict) -> None:
        """The alarm of a phone that is no longer paired does not end anything."""
        self._data["alarms"] = {p: a for p, a in self._data["alarms"].items() if p in names}

    # ── periods ──

    def _period(self, s: dict, day: date) -> list[int] | None:
        found = day.weekday() in s["days"] and period(s, day, self._data["alarms"].get(s.get("phone"), []))
        return list(found) if found else None

    def _active(self, s: dict, now: float) -> list[int] | None:
        if not s["on"]:
            return None
        for back in (0, 1):
            p = self._period(s, date.fromtimestamp(now) - timedelta(days=back))
            # An alarm set after the end would make the period longer again.
            if p and p[0] <= now < p[1] and p[0] != self._data["done"].get(s["id"]):
                return p
        return None

    def _upcoming(self, s: dict, now: float) -> list[int] | None:
        if not s["on"]:
            return None
        periods = (self._period(s, date.fromtimestamp(now) + timedelta(days=i)) for i in range(8))
        return next((p for p in periods if p and p[0] > now), None)

    def tick(self) -> None:
        """Sends everything that is due, one command at a time. What fails is tried again in the next tick."""
        failed = set()
        while True:
            with self._lock:
                before = json.dumps(self._data)
                step = self._next(time.time(), failed)
                if json.dumps(self._data) != before:
                    self._save()
            if step is None:
                return
            run, group, body = step
            try:
                self._control.apply(command_data(body))
                error = None
            except ControlError as e:
                error = str(e)
                failed.add((run["id"], run["start"], run["over"], group))
            else:
                print("schedule: set", body, flush=True)
            with self._lock:
                if error:
                    run["note"] = error
                elif run["over"]:
                    del run["set"][group]
                else:
                    run["set"][group] = run["todo"].pop(group)
                self._save()

    def _next(self, now: float, failed: set):
        """Brings the runs up to date and returns the next (run, group, command) to send, or None."""
        data, state = self._data, self._control.state()
        with contextlib.suppress(ControlError):   # the list of phones can't be read: they still count
            self._drop_alarms(self._control.phone_names())
        runs = data["runs"]
        by_id = {s["id"]: s for s in data["schedules"]}
        for run in runs:
            s = by_id.get(run["id"])
            p = s and self._active(s, now)
            if not run["over"] and (not p or p[0] != run["start"] or s["settings"] != run["settings"]):
                run["over"] = True
                if s and s["on"] and not p:
                    data["done"][s["id"]] = run["start"]
                    if run["todo"] and run["note"] not in (None, WAITING):
                        data["missed"][s["id"]] = run["note"]
                run["note"] = None
        for s in data["schedules"]:
            p = self._active(s, now)
            if p and not any(r["id"] == s["id"] and not r["over"] for r in runs):
                runs.append({"id": s["id"], "start": p[0], "settings": s["settings"], "todo": _by_group(s["settings"]),
                             "set": {}, "before": None, "note": None, "over": False})
                data["missed"].pop(s["id"], None)
        for kept in ("missed", "done"):
            data[kept] = {i: v for i, v in data[kept].items() if i in by_id}

        # All earlier values at once and before the first command, because the settings change each other.
        for run in runs:
            if not run["over"] and run["before"] is None and state and (state["power"] or "power" in run["todo"]):
                run["before"], run["at"] = {g: _current(state, g) for g in run["todo"]}, now

        step = None
        for run in sorted(runs, key=lambda r: not r["over"]):   # the ended ones first
            step = step or (self._put_back if run["over"] else self._set)(run, state, failed)
        data["runs"] = [r for r in runs if not r["over"] or r["set"]]
        return step

    def _put_back(self, run: dict, state: dict | None, failed: set):
        for group in reversed(ORDER):
            mine = run["set"].get(group)
            if mine is None:
                continue
            earlier = run["before"].get(group)
            later = next((r for r in self._data["runs"] if r is not run and (group in r["set"] or group in r["todo"])
                          and r["before"] and r["at"] > run["at"] and r["before"].get(group) == mine), None)
            if later:   # another schedule changed it since: that one goes back to the earlier value, not to this one's
                later["before"][group] = earlier
                del run["set"][group]
            elif state is None:
                run["note"] = AWAY
            elif state["power"] or group == "power":
                if earlier is None or earlier == mine or _current(state, group) != mine:   # changed by hand: stays
                    del run["set"][group]
                elif (run["id"], run["start"], True, group) not in failed:
                    return run, group, earlier
        if state and not state["power"]:
            run["note"] = None   # it goes back when the purifier is turned on, nothing to say until then
        return None

    @staticmethod
    def _set(run: dict, state: dict | None, failed: set):
        for group in ORDER:
            wanted = run["todo"].get(group)
            if wanted is None:
                continue
            if state is None:
                run["note"] = AWAY
                return None
            if not state["power"] and group != "power":
                run["note"] = WAITING
                return None
            if _current(state, group) == wanted:
                run["set"][group] = run["todo"].pop(group)
            elif (run["id"], run["start"], False, group) not in failed:
                return run, group, wanted
        if not run["todo"]:
            run["note"] = None
        return None
