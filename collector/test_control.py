"""Checks for control.py: commands, confirmation, pairing. Run:  python -m unittest discover collector"""
import contextlib
import http.client
import io
import json
import os
import tempfile
import threading
import time
import unittest
from pathlib import Path
from unittest import mock

import control
import notify
import schedules
from control import Control, ControlError, command_data

START = {"fpwr": "ON", "auto": "ON", "fnsp": "AUTO", "nmod": "OFF", "hume": "HUMD", "haut": "ON", "humt": "0060",
         "oson": "ON", "ancp": "BRZE", "osal": "0180", "osau": "0180", "sltm": "OFF",
         "fdir": "ON"}


class FakePurifier:
    """Answers STATE-SET like the PH05 does; answers=False: stays silent."""
    def __init__(self, root="358K"):
        self.sent, self.answers, self.connected = [], True, True
        self.state = dict(START)
        self.control = Control(root, self.publish, lambda: self.connected)
        self.control.on_message({"msg": "CURRENT-STATE", "product-state": dict(self.state)})

    def publish(self, payload):
        self.sent.append(payload["data"])
        if self.answers:
            data = dict(payload["data"])
            if data.get("sltm", "OFF") != "OFF":
                data["sltm"] = f"{int(data['sltm']) - 1:04d}"
            self.change(data, "LAPP")

    def change(self, data, reason):
        old = dict(self.state)
        self.state.update(data)
        self.control.on_message({"msg": "STATE-CHANGE", "mode-reason": reason,
                                 "product-state": {k: [old.get(k), v] for k, v in self.state.items()}})


class ControlCase(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.keys = os.path.join(d.name, "keys.json")
        self.code = os.path.join(d.name, "code.json")
        self.clock = 1000.0
        self.log = io.StringIO()
        for p in (mock.patch.object(control, "KEYS_FILE", self.keys), mock.patch.object(control, "CODE_FILE", self.code),
                  mock.patch.object(control, "LIMITS_FILE", os.path.join(d.name, "limits.json")),
                  mock.patch.object(control, "NOTIFICATIONS_FILE", os.path.join(d.name, "notifications.json")),
                  mock.patch.object(notify, "CONFIG_FILE", Path(d.name) / "notify_config.json"),
                  mock.patch.object(control, "_notify_code"), mock.patch.object(control, "CONFIRM_S", 0.05),
                  mock.patch.object(control.time, "monotonic", lambda: self.clock),
                  contextlib.redirect_stdout(self.log), contextlib.redirect_stderr(self.log)):
            p.__enter__()
            self.addCleanup(p.__exit__, None, None, None)
        self.purifier = FakePurifier()
        self.control = self.purifier.control

    def fails(self, status, call, *args):
        with self.assertRaises(ControlError) as e:
            call(*args)
        self.assertEqual(e.exception.status, status, str(e.exception))
        return str(e.exception)

    def start(self, method, **extra):
        return self.control.pair({"method": method, **extra})[1]["id"]

    def shown_code(self):
        with open(self.code) as f:
            return json.load(f)["code"]

    def paired_key(self, name="Phone"):
        return self.control.pair({"id": self.start("code", name=name), "code": self.shown_code()})[1]["key"]


class CommandDataTest(unittest.TestCase):
    def test_every_setting(self):
        for body, data in [
            ({"power": False}, {"fpwr": "OFF"}),
            ({"night": True}, {"nmod": "ON"}),
            ({"humidifier": True}, {"hume": "HUMD"}),
            ({"humidifier": False}, {"hume": "OFF"}),
            ({"fan": "auto"}, {"fpwr": "ON", "auto": "ON"}),
            ({"fan": 10}, {"fpwr": "ON", "auto": "OFF", "fnsp": "0010"}),
            ({"humidity": "auto"}, {"hume": "HUMD", "haut": "ON"}),
            ({"humidity": 45}, {"hume": "HUMD", "haut": "OFF", "humt": "0045"}),
            ({"oscillation": "off"}, {"oson": "OFF"}),
            ({"oscillation": "breeze"}, {"fpwr": "ON", "oson": "ON", "ancp": "BRZE"}),
            ({"oscillation": 45}, {"fpwr": "ON", "oson": "ON", "ancp": "0045"}),
            ({"oscillation": [5, 355]}, {"fpwr": "ON", "oson": "ON", "ancp": "CUST", "osal": "0005", "osau": "0355"}),
            ({"oscillation": [150, 150]}, {"fpwr": "ON", "oson": "ON", "ancp": "CUST", "osal": "0150", "osau": "0150"}),
            ({"timer": 0}, {"sltm": "OFF"}),
            ({"timer": 540}, {"sltm": "0540"}),
            ({"airflow": "front"}, {"fdir": "ON"}),
            ({"airflow": "back"}, {"fdir": "OFF"}),
        ]:
            with self.subTest(body):
                self.assertEqual(command_data(body), data)

    def test_anything_else_is_refused(self):
        for body in [None, [], {}, {"night": True, "power": True}, {"rstf": "RSTF"}, {"nmod": "ON"}, {"night": 1},
                     {"night": "ON"}, {"fan": 0}, {"fan": 11}, {"fan": True}, {"fan": 4.0}, {"fan": None}, {"fan": []},
                     {"humidity": 25}, {"humidity": 52}, {"humidity": 75}, {"oscillation": 180}, {"oscillation": 60},
                     {"oscillation": [100, 120]}, {"oscillation": [200, 100]}, {"oscillation": [0, 90]},
                     {"oscillation": [90]}, {"oscillation": ["5", "90"]}, {"oscillation": {}},
                     {"timer": 14}, {"timer": 541}, {"timer": False}, {"airflow": "left"}, {"airflow": True},
                     {"airflow": []}]:
            with self.subTest(body), self.assertRaises(ControlError) as e:
                command_data(body)
            self.assertEqual(e.exception.status, 400)


class CommandTest(ControlCase):
    def setUp(self):
        super().setUp()
        self.key = self.paired_key()

    def set(self, **body):
        return self.control.command(self.key, body)["state"]

    def test_answers_with_the_confirmed_state_in_the_form_of_the_commands(self):
        self.assertEqual(self.control.info(self.key)["state"],
                         {"power": True, "fan": "auto", "night": False, "humidifier": True, "humidity": "auto",
                          "oscillation": "breeze", "timer": 0, "airflow": "front"})
        self.assertEqual(self.set(fan=4)["fan"], 4)
        self.assertEqual(self.set(oscillation=[100, 280])["oscillation"], [100, 280])
        self.assertEqual(self.set(oscillation=90)["oscillation"], 90)
        self.assertEqual(self.set(humidity=50)["humidity"], 50)
        self.assertEqual(self.set(timer=20)["timer"], 19)
        self.assertEqual(self.set(airflow="back")["airflow"], "back")

    def test_silent_purifier_is_not_a_success(self):
        self.purifier.answers = False
        self.fails(504, self.control.command, self.key, {"night": True})
        self.assertFalse(self.control.info(self.key)["state"]["night"])

    def test_disconnected_purifier_gets_no_command(self):
        self.purifier.connected = False
        self.fails(503, self.control.command, self.key, {"night": True})
        self.assertEqual(self.purifier.sent, [])

    def test_same_value_is_not_sent_again_but_a_timer_is(self):
        self.set(night=False)
        self.assertEqual(self.purifier.sent, [])
        self.set(timer=20)
        self.set(timer=20)
        self.assertEqual(self.purifier.sent, [{"sltm": "0020"}] * 2)

    def test_running_timer_does_not_confirm_a_different_one(self):
        self.set(timer=120)
        self.purifier.answers = False
        self.fails(504, self.control.command, self.key, {"timer": 30})

    def test_paused_oscillation_counts_as_on(self):
        self.purifier.change({"oson": "OION"}, "NONE")
        self.assertEqual(self.set(oscillation="breeze")["oscillation"], "breeze")

    def test_no_key_or_wrong_key(self):
        for key in ("", "wrong", self.key + "x", "ż"):
            self.fails(401, self.control.command, key, {"night": True})
            self.assertNotIn("state", self.control.info(key))
        self.assertEqual(self.purifier.sent, [])

    def test_deleting_the_file_unpairs(self):
        os.remove(self.keys)
        self.fails(401, self.control.command, self.key, {"night": True})

    def test_command_limit_clears_after_a_minute(self):
        for _ in range(control.COMMANDS_PER_MIN):
            self.set(night=False)
        self.fails(429, self.control.command, self.key, {"night": True})
        self.clock += 61
        self.assertTrue(self.set(night=True)["night"])

    def test_after_a_connection_loss_the_old_state_does_not_count(self):
        self.set(night=True)
        self.control.forget_state()
        self.assertFalse(self.control.info(self.key)["connected"])
        self.fails(503, self.control.command, self.key, {"night": True})
        self.fails(503, self.start, "remote")
        self.purifier.sent.clear()
        self.control.on_message({"msg": "CURRENT-STATE", "product-state": {**self.purifier.state, "nmod": "OFF"}})
        self.assertTrue(self.set(night=True)["night"])
        self.assertEqual(self.purifier.sent, [{"nmod": "ON"}])

    def test_timer_counts_down_without_messages(self):
        def left():
            return self.control.info(self.key)["state"]["timer"]
        self.set(timer=120)
        self.clock += 90 * 60
        self.assertEqual(left(), 29)
        self.purifier.change({"nmod": "ON"}, "PRC")   # the same old value again
        self.assertEqual(left(), 29)
        self.purifier.change({"sltm": "0025"}, "NONE")
        self.assertEqual(left(), 25)
        self.clock += 60 * 60
        self.assertEqual(left(), 0)
        self.set(timer=0)
        self.assertEqual(left(), 0)

    def test_same_timer_again_starts_from_the_beginning(self):
        self.set(timer=20)
        self.clock += 10 * 60
        self.assertEqual(self.set(timer=20)["timer"], 19)

    def test_other_models_are_refused(self):
        other = FakePurifier("438").control
        self.assertFalse(other.info(self.key)["supported"])
        self.fails(400, other.command, self.key, {"night": True})
        self.fails(400, other.pair, {"method": "remote"})

    def test_broken_message_never_reaches_the_logger(self):
        self.control.on_message({"msg": "STATE-CHANGE", "product-state": 5})
        self.assertIn("Traceback", self.log.getvalue())


class PairingTest(ControlCase):
    def test_remote_press_pairs_and_night_mode_is_put_back(self):
        pid = self.start("remote")
        self.assertEqual(self.control.pair({"id": pid})[0], 202)
        self.purifier.change({"nmod": "ON"}, "PRC")
        self.assertEqual(self.purifier.sent, [{"nmod": "OFF"}])
        status, answer = self.control.pair({"id": pid})
        self.assertEqual(status, 200)
        self.assertTrue(self.control.paired(answer["key"]))
        self.fails(410, self.control.pair, {"id": pid})   # the key is given once

    def test_only_night_mode_from_the_remote_counts(self):
        pid = self.start("remote")
        self.purifier.change({"nmod": "ON"}, "LAPP")    # an app
        self.purifier.change({"fnsp": "0004"}, "PRC")   # another button
        self.assertEqual(self.control.pair({"id": pid})[0], 202)
        self.assertEqual(self.purifier.sent, [])

    def test_press_without_or_after_pairing_does_nothing(self):
        self.purifier.change({"nmod": "ON"}, "PRC")
        pid = self.start("remote")
        self.assertEqual(self.control.pair({"id": pid})[0], 202)
        self.clock += control.REMOTE_S
        self.purifier.change({"nmod": "OFF"}, "PRC")
        self.fails(410, self.control.pair, {"id": pid})
        self.assertEqual(self.purifier.sent, [])

    def test_remote_needs_a_purifier_that_is_on(self):
        self.purifier.change({"fpwr": "OFF"}, "PRC")
        self.assertIn("off", self.fails(409, self.start, "remote"))
        self.purifier.connected = False
        self.fails(503, self.start, "remote")

    def test_code_works_once_and_leaves_no_trace(self):
        pid, code = self.start("code"), self.shown_code()
        self.assertRegex(code, r"^\d{6}$")
        key = self.control.pair({"id": pid, "code": code})[1]["key"]
        self.assertTrue(self.control.paired(key))
        self.assertFalse(os.path.exists(self.code))
        self.fails(410, self.control.pair, {"id": pid, "code": code})
        with open(self.keys) as f:
            self.assertNotIn(key, f.read())
        self.assertNotIn(code, self.log.getvalue())

    def test_saving_at_the_same_time(self):
        path, errors = os.path.join(os.path.dirname(self.keys), "limits.json"), []

        def save(n):
            try:
                for _ in range(40):
                    control._write_private(path, {"by": n, "text": "x" * 500 * n})
            except OSError as e:
                errors.append(e)

        threads = [threading.Thread(target=save, args=(n,)) for n in range(1, 6)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertEqual(errors, [])
        with open(path) as f:
            saved = json.load(f)
        self.assertEqual(len(saved["text"]), 500 * saved["by"])
        self.assertEqual([n for n in os.listdir(os.path.dirname(path)) if n.startswith("limits.json.")], [])

    def test_failed_save_keeps_the_old_file(self):
        path = os.path.join(os.path.dirname(self.keys), "limits.json")
        control._write_private(path, {"a": 1})
        with self.assertRaises(TypeError):
            control._write_private(path, {"a": object()})
        with open(path) as f:
            self.assertEqual(json.load(f), {"a": 1})
        self.assertEqual([n for n in os.listdir(os.path.dirname(path)) if n.startswith("limits.json.")], [])

    @unittest.skipIf(os.name == "nt", "Windows has no such permissions")
    def test_files_are_private(self):
        self.start("code")
        self.assertEqual(os.stat(self.code).st_mode & 0o777, 0o600)
        self.control._pairing = None
        self.paired_key()
        self.assertEqual(os.stat(self.keys).st_mode & 0o777, 0o600)

    def test_code_expires(self):
        pid, code = self.start("code"), self.shown_code()
        self.clock += control.CODE_S
        self.fails(410, self.control.pair, {"id": pid, "code": code})

    def test_a_new_code_gives_no_new_tries(self):
        pid = self.start("code")
        for left in (4, 3, 2):
            self.assertIn(str(left), self.fails(400, self.control.pair, {"id": pid, "code": "x"}))
        pid = self.start("code", id=pid)
        self.fails(400, self.control.pair, {"id": pid})
        self.fails(429, self.control.pair, {"id": pid, "code": "ż"})
        self.fails(410, self.control.pair, {"id": pid, "code": self.shown_code()})
        self.fails(429, self.start, "code")
        self.start("remote")   # still possible
        self.clock += control.CODE_PAUSE_S
        self.assertTrue(self.paired_key())

    def test_one_pairing_at_a_time_but_own_can_switch_to_the_code(self):
        pid = self.start("remote")
        self.fails(409, self.start, "remote")
        self.fails(409, self.control.pair, {"method": "code", "id": "someone else"})
        self.control.pair({"method": "code", "id": pid})
        self.fails(410, self.control.pair, {"id": pid})

    def test_remote_can_not_be_kept_waiting_for_a_press(self):
        pid = None
        for _ in range(control.REMOTE_STARTS):
            pid = self.start("remote", id=pid)
        self.assertIn("code", self.fails(429, self.control.pair, {"method": "remote", "id": pid}))
        self.clock += control.REMOTE_S
        self.paired_key()   # still possible
        self.fails(429, self.start, "remote")
        self.clock += control.REMOTE_STARTS_S
        self.start("remote")

    def test_unreadable_file_is_not_an_empty_one(self):
        key = self.paired_key()
        with open(self.keys) as f:
            good = f.read()
        for text in ("", "{}"):
            with open(self.keys, "w") as f:
                f.write(text)
            self.fails(500, self.control.command, key, {"night": True})
            self.fails(500, self.control.info, key)
            self.fails(500, self.paired_key)
            self.control._pairing = None
            with open(self.keys) as f:
                self.assertEqual(f.read(), text)
        with open(self.keys, "w") as f:
            f.write(good)
        self.assertTrue(self.control.paired(key))

    def test_second_phone_keeps_the_first(self):
        first, second = self.paired_key(), self.paired_key()
        self.assertTrue(self.control.paired(first) and self.control.paired(second))

    def test_wrong_requests(self):
        for body in (None, [], {"method": "nfc"}, {"method": None}):
            self.fails(400, self.control.pair, body)
        for body in ({}, {"id": None}, {"id": []}):
            self.fails(410, self.control.pair, body)


class ServerTest(ControlCase):
    def setUp(self):
        super().setUp()
        self.server = self.control.serve(0)
        self.addCleanup(self.server.server_close)
        self.addCleanup(self.server.shutdown)

    def call(self, method, path, body=None, **headers):
        c = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=5)
        self.addCleanup(c.close)
        c.request(method, path, body, {"Content-Type": "application/json", **headers})
        r = c.getresponse()
        return r.status, json.loads(r.read())

    def test_pair_then_control(self):
        self.assertEqual(self.call("GET", "/api/control"),
                         (200, {"supported": True, "connected": True, "paired": False}))
        self.assertEqual(self.call("POST", "/api/control", '{"night": true}')[0], 401)
        pid = self.call("POST", "/api/pair", '{"method": "remote"}')[1]["id"]
        self.assertEqual(self.call("POST", "/api/pair", json.dumps({"id": pid}))[0], 202)
        self.purifier.change({"nmod": "ON"}, "PRC")
        key = self.call("POST", "/api/pair", json.dumps({"id": pid}))[1]["key"]
        status, answer = self.call("POST", "/api/control", '{"night": true}', Authorization=f"Bearer {key}")
        self.assertEqual((status, answer["state"]["night"]), (200, True))

    def test_bad_requests(self):
        self.assertEqual(self.call("GET", "/api/other")[0], 404)
        self.assertEqual(self.call("POST", "/api/other", "{}")[0], 404)
        self.assertEqual(self.call("POST", "/api/pair", "not json")[0], 400)
        self.assertEqual(self.call("POST", "/api/pair", " " * (control.MAX_BODY + 1))[0], 400)
        self.assertEqual(self.call("POST", "/api/pair", '{"method": "code"}', **{"Content-Type": "text/plain"})[0], 400)
        self.assertFalse(os.path.exists(self.code))

    def test_error_inside_is_logged_and_answered(self):
        with mock.patch.object(self.control, "info", side_effect=RuntimeError("secret")):
            status, answer = self.call("GET", "/api/control")
        self.assertEqual(status, 500)
        self.assertNotIn("secret", answer["error"])
        self.assertIn("RuntimeError", self.log.getvalue())

    def test_schedules(self):
        night = {"on": True, "days": [0], "start": "23:30", "end": "07:00", "settings": {"night": True}}
        with mock.patch.object(schedules, "FILE", os.path.join(os.path.dirname(self.keys), "schedules.json")):
            self.control.schedules = schedules.Schedules(self.control)
            self.assertEqual(self.call("POST", "/api/schedules", json.dumps({"save": night}))[0], 401)
            auth = {"Authorization": f"Bearer {self.paired_key()}"}
            status, answer = self.call("POST", "/api/schedules", json.dumps({"save": night}), **auth)
            self.assertEqual((status, len(answer["schedules"]), answer["alarm"]), (200, 1, None))
            self.assertEqual(self.call("GET", "/api/control", **auth)[1]["schedules"], answer["schedules"])

    def test_limits(self):
        limits = {"pm25": 10.0, "pm10": 45, "voc": 4.0, "nox": 4.0, "hcho": 0.1}
        self.assertEqual(self.call("POST", "/api/limits", json.dumps(limits))[0], 401)
        auth = {"Authorization": f"Bearer {self.paired_key()}"}
        self.assertEqual(self.call("GET", "/api/control", **auth)[1]["limits"], {})
        self.assertEqual(self.call("POST", "/api/limits", json.dumps(limits), **auth), (200, {"limits": limits}))
        self.assertEqual(self.call("GET", "/api/control", **auth)[1]["limits"], limits)
        for wrong in ([], {}, {"pm25": 10.0}, {**limits, "x": 1}, {**limits, "voc": 0}, {**limits, "voc": True},
                      {**limits, "voc": "4"}, {**limits, "voc": float("nan")}, {**limits, "voc": float("inf")}):
            self.assertEqual(self.call("POST", "/api/limits", json.dumps(wrong), **auth)[0], 400, wrong)
        self.assertEqual(control.load_limits(), limits)
        self.assertNotIn("limits", self.call("GET", "/api/control")[1])
        with open(control.LIMITS_FILE, "w") as f:
            f.write("{")
        self.assertEqual(control.load_limits(), {})

    def test_notifications(self):
        body = {"quiet": True, "quiet_hours": [22, 6], "enabled": {**dict.fromkeys(control.NOTIFICATIONS, True), "filter": False}}
        self.assertEqual(self.call("POST", "/api/notifications", json.dumps(body))[0], 401)
        self.assertNotIn("notifications", self.call("GET", "/api/control")[1])
        auth = {"Authorization": f"Bearer {self.paired_key()}"}
        first = self.call("GET", "/api/control", **auth)[1]["notifications"]
        self.assertEqual(first, {"quiet": True, "quiet_hours": [23, 7], "enabled": dict.fromkeys(control.NOTIFICATIONS, True),
                                 "topic_set": False, "location_set": False})
        saved = {**body, "topic_set": False, "location_set": False}
        self.assertEqual(self.call("POST", "/api/notifications", json.dumps(body), **auth), (200, {"notifications": saved}))
        self.assertEqual(self.call("GET", "/api/control", **auth)[1]["notifications"], saved)
        for wrong in ([], {}, {**body, "x": 1}, {**body, "quiet": 1}, {**body, "quiet_hours": [7, 7]},
                      {**body, "quiet_hours": [23, 24]}, {**body, "quiet_hours": [True, 7]}, {**body, "quiet_hours": [23]},
                      {**body, "enabled": {}}, {**body, "enabled": {**body["enabled"], "new_phone": False}},
                      {**body, "enabled": {**body["enabled"], "filter": 0}}):
            self.assertEqual(self.call("POST", "/api/notifications", json.dumps(wrong), **auth)[0], 400, wrong)

    def test_notification_keys_match_the_rules(self):
        self.assertEqual({*control.NOTIFICATIONS, "new_phone"}, set(notify.DEFAULT_CONFIG["enabled"]))

    def test_taken_port_only_turns_control_off(self):
        self.assertIsNone(self.control.serve(self.server.server_port))
        self.assertIn("control is off", self.log.getvalue())


class PhonesTest(ControlCase):
    def test_list_marks_the_caller(self):
        self.paired_key("Pixel 11 Pro")
        b = self.paired_key("Xperia 1 VI")
        phones = self.control.phones(b)["phones"]
        self.assertEqual([(p["name"], p["this"]) for p in phones], [("Pixel 11 Pro", False), ("Xperia 1 VI", True)])
        self.assertEqual(set(phones[0]), {"id", "name", "paired", "this"})
        self.assertAlmostEqual(phones[0]["paired"], time.time(), delta=5)

    def test_removed_phone_is_out_and_the_others_stay(self):
        a, b = self.paired_key("A"), self.paired_key("B")
        first = self.control.phones(b)["phones"][0]["id"]
        self.assertEqual([p["name"] for p in self.control.remove_phone(b, {"remove": first})["phones"]], ["B"])
        self.fails(401, self.control.phones, a)
        self.assertTrue(self.control.paired(b))
        self.assertEqual(len(self.control.remove_phone(b, {"remove": first})["phones"]), 1)   # already gone: no error

    def test_phone_can_remove_itself(self):
        a = self.paired_key()
        own = self.control.phones(a)["phones"][0]["id"]
        self.assertEqual(self.control.remove_phone(a, {"remove": own}), {"phones": []})
        self.fails(401, self.control.phones, a)

    def test_needs_a_key_but_not_the_purifier(self):
        a = self.paired_key()
        self.purifier.connected = False
        self.assertEqual(len(self.control.phones(a)["phones"]), 1)
        for key in ("", "wrong"):
            self.fails(401, self.control.phones, key)
            self.fails(401, self.control.remove_phone, key, {"remove": "x"})
        for body in (None, {}, {"remove": 1}, {"remove": "x", "y": 1}):
            self.fails(400, self.control.remove_phone, a, body)

    def test_names_are_cleaned(self):
        for sent, shown in (("x" * 60, "x" * 40), ("a\n\u202eb", "ab"), ("  ", "Phone"), (None, "Phone"), (5, "Phone")):
            with self.subTest(sent):
                key = self.paired_key(sent)
                self.assertEqual(self.control.phones(key)["phones"][-1]["name"], shown)

    def test_pairing_and_removing_at_once_lose_nothing(self):
        keys = [self.paired_key(str(i)) for i in range(5)]
        ids = [p["id"] for p in self.control.phones(keys[0])["phones"]]
        pid, code = self.start("code", name="new"), self.shown_code()
        jobs = [threading.Thread(target=self.control.remove_phone, args=(keys[0], {"remove": i})) for i in ids[1:]]
        jobs.append(threading.Thread(target=self.control.pair, args=({"id": pid, "code": code},)))
        for j in jobs:
            j.start()
        for j in jobs:
            j.join()
        self.assertEqual(sorted(p["name"] for p in self.control.phones(keys[0])["phones"]), ["0", "new"])

    def test_broken_entries_in_the_file_are_skipped(self):
        a = self.paired_key("A")
        with open(self.keys) as f:
            good = json.load(f)
        with open(self.keys, "w") as f:
            json.dump(["x", None, {"sha": 1}, {"sha": "y", "name": "n"}] + good, f)
        self.assertEqual([p["name"] for p in self.control.phones(a)["phones"]], ["A"])


if __name__ == "__main__":
    unittest.main()
