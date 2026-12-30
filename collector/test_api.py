"""Checks for the collector's riskiest logic. Run:  python -m unittest discover collector"""
import contextlib
import http.client
import io
import ipaddress
import json
import socket
import tempfile
import threading
import time
import unittest
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

import api
import control
import notify

HEADER = "timestamp_utc,temp_c,humidity_pct,pm25,pm10,pm25_raw,pm10_raw,voc,nox,hcho,hcho_raw,fpwr\n"


def row(minute: int, pm: int = 5) -> str:
    return f"2026-12-01T10:{minute:02d}:00Z,21.0,45,{pm},{pm},{pm},{pm},10,10,1,20,ON\n"


class CsvTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.csv = Path(self.dir.name) / "env.csv"
        patcher = mock.patch.object(api, "CANDIDATES", [self.csv])
        patcher.start()
        self.addCleanup(patcher.stop)
        self.addCleanup(self.dir.cleanup)

    def write(self, text: str):
        self.csv.write_text(HEADER + text)

    def page_all(self, limit: int) -> list[int]:
        seen, since = [], 0
        while True:
            p = api.build_rows_payload(since, limit)
            seen += [r[0] for r in p["rows"]]
            since = p["next_since"]
            if not p["more"]:
                return seen

    def test_paging_returns_every_reading_once(self):
        # minute 3 logged twice (two loggers), with a half-written line in the middle
        self.write("".join(row(m) for m in range(3)) + row(3, pm=1) + row(3, pm=9)
                   + "2026-12-0" + "".join(row(m) for m in range(4, 12)))
        for limit in (1, 5, 50):
            seen = self.page_all(limit)
            self.assertEqual(seen, sorted(set(seen)), f"limit={limit}")
            # minute 4 shares its line with the broken one, so it is lost; all others arrive
            self.assertEqual(len(seen), 11, f"limit={limit}")
        pm = {r[0]: r[1] for r in api.build_rows_payload(0, 50)["rows"]}
        t3 = int(datetime.fromisoformat("2026-12-01T10:03:00+00:00").timestamp())
        self.assertEqual(pm[t3], 9.0)  # the last value wins, like the dashboard

    def test_rows_after_since_in_a_big_file(self):
        # big enough for the binary search in build_rows_payload; a broken line sits mid-file
        start = datetime(2026, 12, 1, tzinfo=timezone.utc)
        lines = [(start + timedelta(minutes=m)).strftime("%Y-%m-%dT%H:%M:%SZ") + ",21.0,45,5,5,5,5,10,10,1,20,ON\n"
                 for m in range(3000)]
        lines[1500] = "2026-12-0\n"
        self.write("".join(lines))
        t0 = int(start.timestamp())
        for m in (-1, 0, 1, 777, 1499, 1500, 2998, 2999, 5000):
            got = [r[0] for r in api.build_rows_payload(t0 + m * 60, 10000)["rows"]]
            want = [t0 + k * 60 for k in range(max(m + 1, 0), 3000) if k != 1500]
            self.assertEqual(got, want, f"since minute {m}")

    def test_load_rows_tail_matches_full_read(self):
        self.write("".join(row(m) for m in range(60)))
        full = api.load_rows(max_rows=1000)
        for n in (1, 7, 59, 60):
            self.assertEqual(api.load_rows(max_rows=n), full[-n:], f"max_rows={n}")

    def test_now_has_the_api_version(self):
        self.write(row(0))
        with mock.patch.object(api, "read_battery", return_value={}):
            self.assertEqual(api.build_now_payload()["api_version"], api.API_VERSION)

    def test_broken_line_does_not_fail_readers(self):
        self.write(row(0) + "2026-12-0")
        self.assertEqual(len(api.load_rows()), 1)


class NotifyTest(unittest.TestCase):
    def test_pollutant_push_offers_auto_only_for_a_manual_fan(self):
        now = datetime(2026, 12, 1, 12, tzinfo=timezone.utc)

        def push(**state):
            rows = [{"ts": now - timedelta(minutes=m), "pm25": 40.0, "fpwr": "ON", "auto": "OFF", "fnsp": "0004", **state}
                    for m in range(9, -1, -1)]
            res = notify.rule_pollutant("indoor_pm25", rows, now, notify.DEFAULT_CONFIG)
            self.assertTrue(res["firing"])
            self.assertIn("(peak 40). ", res["message"])
            return "The fan is on 4: tap to switch it to Auto." in res["message"], res["click"]

        self.assertEqual(push(), (True, "noxoairlog://state"))
        for state in ({"fnsp": "0010"}, {"fnsp": "AUTO", "auto": "ON"}, {"auto": "ON"}, {"fpwr": "OFF"}, {"fnsp": ""}):
            self.assertEqual(push(**state), (False, None), state)

    def test_quiet_hours_cross_midnight(self):
        cfg = {"quiet_hours": [23, 7]}
        at = lambda h: datetime(2026, 12, 1, h).astimezone()  # noqa: E731
        self.assertEqual([notify.in_quiet_hours(cfg, at(h)) for h in (22, 23, 0, 6, 7)],
                         [False, True, True, True, False])
        self.assertFalse(notify.in_quiet_hours({"quiet_hours": [0, 0]}, at(3)))

    def test_water_tank_rule(self):
        def fires(codes):
            return notify.rule_water_tank([{"wacd": c} for c in codes], None, {})["firing"]
        out = ["NONE"] * 20
        self.assertFalse(fires(out[:-1] + ["TNKE"]))                         # one row could be a blip
        self.assertTrue(fires(out[:-notify.TANK_EMPTY_MIN] + ["TNKE"] * notify.TANK_EMPTY_MIN))
        self.assertFalse(fires(out[:-14] + ["TNKP"] * 14))                   # out for a refill: quiet
        self.assertTrue(fires(["TNKP"] * notify.TANK_REMOVED_MIN))           # forgotten out
        self.assertIsNone(notify.rule_water_tank([{"wacd": "NONE"}, {"wacd": ""}], None, {}))  # not logged

    def test_failed_send_keeps_the_others_saved(self):
        firing = {"firing": True, "clear": False, "title": "t", "message": "m", "priority": 3, "tags": []}
        cfg = {"enabled": {"a": True, "b": True}, "quiet_hours": [0, 0]}
        sent = []

        def fake_send(cfg, title, *a):
            if len(sent) == 1:
                raise OSError("ntfy down")
            sent.append(title)

        with tempfile.TemporaryDirectory() as d, \
                mock.patch.object(notify, "STATE_FILE", Path(d) / "state.json"), \
                mock.patch.object(notify, "evaluate", return_value=[("a", firing), ("b", firing)]), \
                mock.patch.object(notify, "send", side_effect=fake_send):
            notify.run_once(cfg)
            state = notify.load_json(notify.STATE_FILE, {})
        self.assertTrue(state["a"]["open"])   # sent and saved: not sent again next round
        self.assertNotIn("b", state)          # failed: retried next round



def epoch(day: int, h: int, m: int) -> int:
    return int(datetime(2026, 12, day, h, m, tzinfo=timezone.utc).timestamp())


def minutes(day: int, spans: list[tuple[str, int, int, int, int]]) -> list[tuple[int, str]]:
    """[(code, h0, m0, h1, m1)] → one (epoch, code) per minute, h0:m0 to h1:m1 inclusive."""
    out = []
    for code, h0, m0, h1, m1 in spans:
        t, end = epoch(day, h0, m0), epoch(day, h1, m1)
        while t <= end:
            out.append((t, code))
            t += 60
    return out


FLICKER = minutes(6, [("TNKE", 14, 0, 14, 0), ("NONE", 14, 1, 14, 1), ("TNKE", 14, 2, 14, 15),
                      ("NONE", 14, 16, 14, 16), ("TNKP", 14, 17, 14, 18), ("NONE", 14, 19, 15, 0)])


class EventsTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.dash = Path(d.name) / "dash.json"
        self.phone = Path(d.name) / "phone.json"
        for name, path in (("EVENTS_FILE", self.dash), ("PHONE_EVENTS_FILE", self.phone)):
            p = mock.patch.object(api, name, path)
            p.start()
            self.addCleanup(p.stop)
        self.now = int(datetime.now(timezone.utc).timestamp())

    def test_flicker_is_one_event(self):
        ev = api.tank_events(FLICKER)
        self.assertEqual(ev, [{"start": epoch(6, 14, 0), "end": epoch(6, 14, 19), "first_empty": epoch(6, 14, 0)}])

    def test_events_split_after_30_min(self):
        pts = minutes(1, [("TNKP", 10, 0, 10, 1), ("NONE", 10, 2, 10, 39), ("TNKP", 10, 40, 10, 40),
                          ("NONE", 10, 41, 11, 0)])
        ev = api.tank_events(pts)
        self.assertEqual([(e["end"], e["first_empty"]) for e in ev], [(epoch(1, 10, 2), None), (epoch(1, 10, 41), None)])

    def test_ongoing_alert_has_no_end(self):
        pts = minutes(1, [("NONE", 10, 0, 10, 5), ("", 10, 6, 10, 6), ("TNKP", 10, 7, 10, 9)])
        self.assertIsNone(api.tank_events(pts)[-1]["end"])

    def test_add_phone_event_stores_and_merges(self):
        self.dash.write_text(json.dumps([{"ts": "2026-12-01T10:00:00+00:00", "type": "refill"}]))
        stored = api.add_phone_event(json.dumps({"t": self.now - 60, "type": "tank_checked"}).encode())
        self.assertEqual(stored, {"t": self.now - 60, "type": "tank_checked"})
        events = api.build_events_payload()["events"]
        self.assertEqual(events, [{"t": epoch(1, 10, 0), "type": "refill"}, {"t": self.now - 60, "type": "tank_checked"}])

    def test_add_phone_event_spike_cause(self):
        stored = api.add_phone_event(json.dumps({"t": self.now - 60, "type": "smoking"}).encode())
        self.assertEqual(stored, {"t": self.now - 60, "type": "smoking"})

    def test_add_phone_event_rejects(self):
        bad = [b"nope", json.dumps({"t": self.now, "type": "dance"}).encode(),
               json.dumps({"t": self.now + 3600, "type": "refill"}).encode(),
               json.dumps({"t": self.now - 8 * 86400, "type": "refill"}).encode(),
               json.dumps({"t": self.now, "type": "refill", "pad": "x" * 2000}).encode(),
               json.dumps({"t": "soon", "type": "refill"}).encode(), b"[1]"]
        for body in bad:
            with self.assertRaises(ValueError, msg=body[:40]):
                api.add_phone_event(body)
        self.assertFalse(self.phone.exists())

    def test_phone_events_capped(self):
        for i in range(505):
            api.add_phone_event(json.dumps({"t": self.now - 600 + i, "type": "refill"}).encode())
        kept = json.loads(self.phone.read_text())
        self.assertEqual(len(kept), 500)
        self.assertEqual(api.build_events_payload()["events"][0]["t"], self.now - 595)


class TankQuestionTest(unittest.TestCase):
    """notify.rule_tank_question: rows are notify-style dicts, one per minute."""

    def rows(self, spans):
        return [{"ts": datetime.fromtimestamp(t, timezone.utc), "wacd": c} for t, c in minutes(1, spans)]

    OUT = [("TNKP", 10, 0, 10, 2), ("NONE", 10, 3, 10, 59)]

    def ask(self, spans, now, answers=(), state=None):
        rows = [r for r in self.rows(spans) if r["ts"] <= now]
        return notify.rule_tank_question(rows, now, {}, {} if state is None else state, list(answers))

    def at(self, h, m, day=1):
        return datetime(2026, 12, day, h, m, tzinfo=timezone.utc)

    def test_tank_question_fires_once(self):
        state = {}
        res = self.ask(self.OUT, self.at(10, 9), state=state)
        self.assertTrue(res["firing"])
        self.assertEqual(res["click"], "noxoairlog://state")
        res["on_sent"]()
        self.assertFalse(self.ask(self.OUT, self.at(10, 12), state=state)["firing"])

    def test_tank_question_waits_5_min(self):
        self.assertFalse(self.ask(self.OUT, self.at(10, 6))["firing"])

    def test_tank_question_not_after_answer(self):
        self.assertFalse(self.ask(self.OUT, self.at(10, 9), answers=[epoch(1, 10, 3)])["firing"])

    def test_tank_question_not_after_empty(self):
        self.assertFalse(self.ask([("TNKE", 10, 0, 10, 2), ("NONE", 10, 3, 10, 59)], self.at(10, 9))["firing"])

    def test_tank_question_expires(self):
        rows = self.rows(self.OUT)
        res = notify.rule_tank_question(rows, self.at(11, 4, day=2), {}, {}, [])
        self.assertFalse(res["firing"])

    def test_tank_question_held_in_quiet_hours(self):
        res = self.ask(self.OUT, self.at(10, 9))
        cfg = {"enabled": {"tank_question": True}, "quiet_hours": [0, 24]}
        sent = []
        with tempfile.TemporaryDirectory() as d, \
                mock.patch.object(notify, "STATE_FILE", Path(d) / "state.json"), \
                mock.patch.object(notify, "evaluate", return_value=[("tank_question", res)]), \
                mock.patch.object(notify, "send", side_effect=lambda *a: sent.append(a)):
            notify.run_once(cfg)
            self.assertEqual(sent, [])
            cfg["quiet_hours"] = [0, 0]
            notify.run_once(cfg)
        self.assertEqual(len(sent), 1)
        self.assertEqual(sent[0][-1], "noxoairlog://state")


class NewPhoneTest(unittest.TestCase):
    """notify.rule_new_phone: every pairing is told, so nobody can pair unnoticed."""
    def test_each_new_phone_is_told_once(self):
        phones, sent = [{"sha": "a" * 64, "name": "Old", "paired": 1}], []
        cfg = {"enabled": {"new_phone": True}, "quiet_hours": [0, 24]}   # also at night
        with tempfile.TemporaryDirectory() as d, \
                mock.patch.object(notify, "STATE_FILE", Path(d) / "state.json"), \
                mock.patch.object(notify, "_load_keys", side_effect=lambda: list(phones)), \
                mock.patch.object(notify, "evaluate", side_effect=lambda c, s, n: [("new_phone", notify.rule_new_phone(s))]), \
                mock.patch.object(notify, "send", side_effect=lambda *a: sent.append(a[1])):
            notify.run_once(cfg)
            self.assertEqual(sent, [])   # paired before this rule was there
            for name in ("Pixel", "Xperia"):
                phones.append({"sha": name.ljust(64, "x"), "name": name, "paired": 2})
                for _ in range(3):
                    notify.run_once(cfg)
            phones.pop(0)
            notify.run_once(cfg)
        self.assertEqual(sent, [f"New phone can control the purifier: {n}" for n in ("Pixel", "Xperia")])

    def test_unreadable_list_is_left_out(self):
        with mock.patch.object(notify, "_load_keys", side_effect=api.control.ControlError(500, "x")):
            self.assertIsNone(notify.rule_new_phone({}))


class PassToLoggerTest(unittest.TestCase):
    """/api/control, /api/pair and /api/phones: only over Tailscale, passed on to the server in logger.py."""
    def serve(self, handler):
        server = ThreadingHTTPServer(("127.0.0.1", 0), handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        return server.server_port

    def call(self, method, path, body=None, **headers):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        self.addCleanup(conn.close)
        conn.request(method, path, body, headers)
        r = conn.getresponse()
        return r.status, r.read()

    def setUp(self):
        self.seen = seen = []

        class Logger(BaseHTTPRequestHandler):
            def do_POST(self):
                body = self.rfile.read(int(self.headers["Content-Length"]))
                seen.append((self.path, self.headers["Authorization"], self.headers["Content-Type"], body))
                self.send_response(504)
                self.end_headers()
                self.wfile.write(b'{"error":"x"}')
            do_GET = lambda self: (seen.append(self.path), self.send_response(200), self.end_headers())

            def log_message(self, *a):
                pass

        self.port = self.serve(api.Handler)
        for p in (mock.patch.object(api.control, "PORT", self.serve(Logger)),
                  mock.patch.object(api, "TAILSCALE", ipaddress.ip_network("127.0.0.0/8"))):
            p.start()
            self.addCleanup(p.stop)

    def test_request_and_answer_pass_unchanged(self):
        answer = self.call("POST", "/api/control", b'{"night":true}', Authorization="Bearer k",
                           **{"Content-Type": "application/json"})
        self.assertEqual(answer, (504, b'{"error":"x"}'))
        self.assertEqual(self.seen, [("/api/control", "Bearer k", "application/json", b'{"night":true}')])
        for path in ("/api/control", "/api/phones"):
            self.assertEqual(self.call("GET", path)[0], 200)
        self.assertEqual(self.call("POST", "/api/phones", b'{"remove":"a1"}')[0], 504)
        self.assertEqual([s if isinstance(s, str) else s[0] for s in self.seen], ["/api/control", "/api/control", "/api/phones", "/api/phones"])

    def test_other_networks_are_refused(self):
        with mock.patch.object(api, "TAILSCALE", ipaddress.ip_network("100.64.0.0/10")):
            for method, path, body in (("GET", "/api/control", None), ("POST", "/api/control", "{}"), ("POST", "/api/pair", "{}"),
                                       ("GET", "/api/phones", None), ("POST", "/api/phones", "{}")):
                self.assertEqual(self.call(method, path, body)[0], 403)
        self.assertEqual(self.seen, [])

    def test_logger_away(self):
        with mock.patch.object(api.control, "PORT", 1):
            self.assertEqual(self.call("GET", "/api/control")[0], 503)


class PostEventTest(unittest.TestCase):
    """POST /api/events through the real server."""
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)
        self.file = Path(self.dir.name) / "phone.json"
        for p in (mock.patch.object(api, "PHONE_EVENTS_FILE", self.file),
                  # 0.6 s instead of a minute; fails when Handler has no time limit
                  mock.patch.object(api.Handler, "timeout", (api.Handler.timeout or 0) / 100 or None)):
            p.start()
            self.addCleanup(p.stop)
        server = ThreadingHTTPServer(("127.0.0.1", 0), api.Handler)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        self.port = server.server_port

    def post(self, content_type):
        conn = http.client.HTTPConnection("127.0.0.1", self.port, timeout=5)
        self.addCleanup(conn.close)
        body = json.dumps({"t": int(time.time()) - 60, "type": "refill"})
        conn.request("POST", "/api/events", body, {"Content-Type": content_type} if content_type else {})
        return conn.getresponse().status

    def test_a_web_page_cannot_store_notes(self):
        for content_type in ("text/plain", "application/x-www-form-urlencoded", None):
            self.assertEqual(self.post(content_type), 400)
        self.assertFalse(self.file.exists())
        for content_type in ("application/json", "application/json; charset=utf-8"):
            self.assertEqual(self.post(content_type), 200)

    def test_silent_connection_is_closed(self):
        with socket.create_connection(("127.0.0.1", self.port), timeout=3) as s:
            self.assertEqual(s.recv(1), b"")


class ConfigTest(unittest.TestCase):
    def test_limits_from_the_app_win(self):
        with tempfile.TemporaryDirectory() as d:
            cfg = Path(d) / "notify_config.json"
            cfg.write_text('{"topic": "t", "thresholds": {"pm25": 20.0, "voc": 5.0}}')
            with mock.patch.object(notify, "CONFIG_FILE", cfg), \
                    mock.patch.object(control, "LIMITS_FILE", str(Path(d) / "limits.json")):
                self.assertEqual(notify.load_config()["thresholds"], {"pm25": 20.0, "voc": 5.0, "hcho": 0.1})
                Path(control.LIMITS_FILE).write_text('{"pm25": 10, "pm10": 45, "voc": 3, "nox": 4, "hcho": 0.2}')
                got = notify.load_config()
        self.assertEqual([got["thresholds"][k] for k in ("pm25", "voc", "hcho")], [10, 3, 0.2])
        self.assertEqual(got["topic"], "t")

    def files(self, config: str, app: str | None = None):
        """notify_config.json and, when given, what a paired phone sent."""
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        cfg, saved = Path(d.name) / "notify_config.json", Path(d.name) / "notifications.json"
        cfg.write_text(config)
        if app is not None:
            saved.write_text(app)
        for p in (mock.patch.object(notify, "CONFIG_FILE", cfg), mock.patch.object(control, "NOTIFICATIONS_FILE", str(saved)),
                  mock.patch.object(control, "LIMITS_FILE", str(Path(d.name) / "limits.json")),
                  contextlib.redirect_stdout(io.StringIO())):
            p.__enter__()
            self.addCleanup(p.__exit__, None, None, None)

    BY_HAND = '{"topic": "t", "quiet_hours": [21, 8], "enabled": {"filter": false, "new_phone": false}}'

    def test_notifications_by_hand_until_the_app_sends_some(self):
        self.files(self.BY_HAND)
        got = notify.load_config()
        self.assertEqual((got["quiet_hours"], got["enabled"]["filter"]), ([21, 8], False))
        self.assertTrue(got["enabled"]["new_phone"])   # can't be turned off
        self.assertEqual(notify.app_settings()["quiet_hours"], [21, 8])

    def test_notifications_from_the_app_win(self):
        self.files(self.BY_HAND, json.dumps({"quiet": False, "quiet_hours": [22, 6],
                                             "enabled": dict.fromkeys(control.NOTIFICATIONS, True)}))
        got = notify.load_config()
        self.assertEqual((got["quiet_hours"], got["enabled"]["filter"]), ([0, 0], True))
        app = notify.app_settings()
        self.assertEqual((app["quiet"], app["quiet_hours"], app["topic_set"]), (False, [22, 6], True))

    def test_damaged_notifications_file_keeps_the_config(self):
        self.files(self.BY_HAND, "{")
        self.assertEqual(notify.load_config()["quiet_hours"], [21, 8])

    def test_quiet_hours_off_by_hand(self):
        self.files('{"quiet_hours": [0, 0]}')
        app = notify.app_settings()
        self.assertEqual((app["quiet"], app["quiet_hours"]), (False, [23, 7]))

    def test_wrong_types_in_config(self):
        self.files("{}")
        default = notify.app_settings()
        for wrong in ('{"enabled": true, "quiet_hours": "23-7"}', '{"quiet_hours": [23]}', '{"quiet_hours": [23, 99]}',
                      '{"thresholds": null}', '{"thresholds": 5}', "[]", "null", "5"):
            self.files(wrong)
            self.assertEqual(notify.app_settings(), default, wrong)

    def test_wrong_quiet_hours_are_told_once(self):
        out, told = io.StringIO(), set()
        for hours in ("[22, 24]", "[22, 24]", '["22", "8"]'):
            self.files('{"quiet_hours": %s}' % hours)
            with mock.patch.object(notify, "_told_hours", told), contextlib.redirect_stdout(out):
                notify.load_config()
        lines = out.getvalue().splitlines()
        self.assertEqual(len(lines), 2, lines)
        self.assertIn("[22, 24]", lines[0])
        self.assertIn("23:00-7:00", lines[0])

    def test_typo_in_config_names_the_file_and_line(self):
        with tempfile.TemporaryDirectory() as d:
            path = Path(d) / "notify_config.json"
            path.write_text('{\n  "topic": "x"\n  "server": "y"\n}\n')   # comma missing after line 2
            out = io.StringIO()
            with mock.patch.object(notify, "CONFIG_FILE", path), contextlib.redirect_stdout(out):
                self.assertEqual(notify.load_config(), notify.DEFAULT_CONFIG)
            self.assertIn("notify_config.json", out.getvalue())
            self.assertIn("line 3", out.getvalue())

    def test_missing_config_is_not_an_error(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            self.assertEqual(notify.load_json(Path("/nonexistent/notify_config.json"), {}), {})
        self.assertEqual(out.getvalue(), "")


if __name__ == "__main__":
    unittest.main()
