"""Checks for schedules.py. Run:  python -m unittest discover collector"""
import os
import tempfile
import unittest
from datetime import date, datetime, timezone
from pathlib import Path
from unittest import mock

import notify
import schedules
from control import command_data
from schedules import Schedules, clean, period, sun
from test_control import ControlCase

NIGHT = {"on": True, "days": [0, 1, 2, 3, 4, 5, 6], "start": "23:30", "end": "07:00", "settings": {"night": True}}
MON, TUE = date(2026, 12, 28), date(2026, 12, 29)


def at(day, clock):
    """Local time, as the user means it."""
    return int(datetime.strptime(f"{day} {clock}", "%Y-%m-%d %H:%M").timestamp())


class CleanTest(ControlCase):
    def test_good_ones_pass_and_unknown_fields_are_dropped(self):
        self.assertEqual(clean({**NIGHT, "active": True, "x": 1}), NIGHT)
        for extra in ({"settings": {"power": False}}, {"settings": {"power": True, "fan": 4, "humidity": 50, "oscillation": [90, 270]}},
                      {"settings": {"humidifier": False, "fan": "auto", "oscillation": "off"}},
                      {"end": "alarm", "fallback": "09:00"}, {"start": "sunset", "end": "sunrise", "lat": 52.2, "lon": 21.0}):
            with self.subTest(extra):
                self.assertEqual(clean({**NIGHT, **extra}), {**NIGHT, **extra})

    def test_bad_ones_are_refused(self):
        for bad in ({"on": 1}, {"days": []}, {"days": [7]}, {"days": [1, 1]}, {"days": [True]}, {"days": "Mon"}, {"start": "24:00"},
                    {"start": "7:00"}, {"start": "alarm"}, {"start": None}, {"end": "23:30"}, {"end": "sunset"}, {"end": []},
                    {"end": "alarm"}, {"end": "alarm", "fallback": "23:30"}, {"end": "sunrise"},
                    {"start": "sunset", "lat": 91, "lon": 0}, {"start": "sunset", "lat": True, "lon": 0},
                    {"start": "sunset", "lat": float("nan"), "lon": 0},
                    {"settings": {}}, {"settings": None}, {"settings": {"timer": 60}}, {"settings": {"airflow": "back"}},
                    {"settings": {"fan": 11}}, {"settings": {"nmod": "ON"}}, {"settings": {"power": False, "fan": 4}},
                    {"settings": {"humidifier": False, "humidity": 50}}):
            with self.subTest(bad):
                self.fails(400, clean, {**NIGHT, **bad})
        self.fails(400, clean, None)


class PeriodTest(ControlCase):
    def test_sun_is_within_3_minutes_of_open_meteo(self):
        for day, rise, clock in ((MON, True, "2026-12-28T06:45"), (MON, False, "2026-12-28T14:29"),
                                 (date(2026, 6, 21), True, "2026-06-21T02:14"), (date(2026, 6, 21), False, "2026-06-21T19:01")):
            want = datetime.fromisoformat(clock).replace(tzinfo=timezone.utc).timestamp()
            self.assertAlmostEqual(sun(day, 52.23, 21.01, rise), want, delta=180)
        self.assertIsNone(sun(MON, 78.2, 15.6, True))   # polar night

    def test_times(self):
        self.assertEqual(period(NIGHT, MON, []), (at(MON, "23:30"), at(TUE, "07:00")))
        self.assertEqual(period({**NIGHT, "start": "06:00"}, MON, []), (at(MON, "06:00"), at(MON, "07:00")))

    def test_sunset_to_sunrise(self):
        s = {**NIGHT, "start": "sunset", "end": "sunrise", "lat": 52.23, "lon": 21.01}
        self.assertEqual(period(s, MON, []), (sun(MON, 52.23, 21.01, False), sun(TUE, 52.23, 21.01, True)))
        self.assertIsNone(period({**s, "lat": 78.2}, MON, []))

    def test_alarm(self):
        s = {**NIGHT, "end": "alarm", "fallback": "09:00"}
        for alarms, end in (([], at(TUE, "09:00")),
                            ([None, at(TUE, "06:50")], at(TUE, "06:50")),
                            ([at(TUE, "06:50"), at(TUE, "07:00")], at(TUE, "06:50")),    # rang, the next one is later
                            ([at(MON, "06:50"), None], at(TUE, "09:00")),                # yesterday's
                            ([None, at(TUE, "10:30")], at(TUE, "10:30")),                # after the fallback, within 12 h
                            ([None, at(TUE, "14:00")], at(TUE, "09:00"))):               # not this morning's
            with self.subTest(alarms):
                self.assertEqual(period(s, MON, alarms)[1], end)


class RunCase(ControlCase):
    def setUp(self):
        super().setUp()
        self.now = at(MON, "12:00")
        for p in (mock.patch.object(schedules, "FILE", os.path.join(os.path.dirname(self.keys), "schedules.json")),
                  mock.patch.object(schedules.time, "time", lambda: self.now)):
            p.start()
            self.addCleanup(p.stop)
        self.key = self.paired_key("Pixel 11 Pro")
        self.restart()
        self.purifier.change({"auto": "OFF", "fnsp": "0007"}, "LAPP")

    def restart(self):
        self.s = self.control.schedules = Schedules(self.control)

    def save(self, key=None, **extra):
        """Returns the saved schedule."""
        return self.s.change(key or self.key, {"save": {**NIGHT, **extra}})["schedules"][-1]

    def shown(self, i=0):
        return self.control.info(self.key)["schedules"][i]

    def go(self, day, clock):
        """To that time, one step before and one at it; returns what was sent."""
        before = len(self.purifier.sent)
        self.now = at(day, clock)
        self.s.tick()
        return self.purifier.sent[before:]


class RunTest(RunCase):
    def test_sets_and_goes_back(self):
        self.save(settings={"oscillation": 45, "fan": 3, "humidity": 40, "night": True})
        self.assertEqual(self.go(MON, "23:29"), [])
        on = [{"nmod": "ON"}, command_data({"fan": 3}), command_data({"humidity": 40}), command_data({"oscillation": 45})]
        self.assertEqual(self.go(MON, "23:30"), on)
        self.assertEqual(self.go(TUE, "03:00"), [])
        self.assertEqual(self.go(TUE, "07:00"), [command_data({"oscillation": "breeze"}), command_data({"humidity": "auto"}),
                                                 command_data({"fan": 7}), {"nmod": "OFF"}])
        self.assertEqual(self.go(TUE, "07:01"), [])
        self.assertEqual(self.go(TUE, "23:30"), on)

    def test_only_on_its_days(self):
        self.save(days=[1])
        self.assertEqual(self.go(MON, "23:30"), [])
        self.assertEqual(self.go(TUE, "23:30"), [{"nmod": "ON"}])
        self.assertEqual(self.go(date(2026, 12, 30), "07:00"), [{"nmod": "OFF"}])   # ends on a day that is not picked

    def test_speed_that_night_mode_lowered_comes_back(self):
        self.save(settings={"night": True, "fan": 3})
        change = self.purifier.change
        def lowers(data, reason):
            change({**data, "fnsp": "0004"} if data == {"nmod": "ON"} else data, reason)
        with mock.patch.object(self.purifier, "change", lowers):
            self.go(MON, "23:30")
        self.assertIn(command_data({"fan": 7}), self.go(TUE, "07:00"))

    def test_manual_change_wins(self):
        self.save(settings={"night": True, "fan": 3})
        self.go(MON, "23:30")
        self.purifier.change({"fnsp": "0002"}, "PRC")
        self.assertEqual(self.go(TUE, "01:00"), [])
        self.assertEqual(self.go(TUE, "07:00"), [{"nmod": "OFF"}])

    def test_what_was_already_so_stays(self):
        self.save()
        self.purifier.change({"nmod": "ON"}, "PRC")
        self.assertEqual(self.go(MON, "23:30") + self.go(TUE, "07:00"), [])

    def test_restart_keeps_the_earlier_values(self):
        self.save()
        self.go(MON, "23:30")
        self.restart()
        self.assertEqual(self.go(TUE, "03:00"), [])
        self.assertEqual(self.go(TUE, "07:00"), [{"nmod": "OFF"}])

    def test_failed_command_is_repeated_and_shown(self):
        self.save(settings={"night": True, "fan": 3})
        self.purifier.answers = False
        self.assertEqual(len(self.go(MON, "23:30")), 2)   # one that fails does not stop the others
        self.assertEqual(self.shown()["note"], "the purifier did not confirm the change")
        self.purifier.connected = False
        self.assertEqual(self.go(MON, "23:31"), [])
        self.assertEqual(self.shown()["note"], "the purifier is not connected")
        self.purifier.answers = self.purifier.connected = True
        self.assertEqual(len(self.go(MON, "23:33")), 2)
        self.assertIsNone(self.shown()["note"])
        self.purifier.connected = False
        self.go(TUE, "07:00")
        self.assertEqual(self.shown()["note"], "the purifier is not connected")
        self.purifier.connected = True
        self.assertEqual(self.go(TUE, "09:00"), [command_data({"fan": 7}), {"nmod": "OFF"}])
        self.assertIsNone(self.shown()["note"])

    def test_push_about_a_missed_period(self):
        cfg, sent = {"enabled": {"schedule_missed": True}, "quiet_hours": [0, 0]}, []
        with tempfile.TemporaryDirectory() as d, mock.patch.object(notify, "STATE_FILE", Path(d) / "state.json"), \
                mock.patch.object(notify, "evaluate", side_effect=lambda c, s, n: [("schedule_missed", notify.rule_schedule_missed(s))]), \
                mock.patch.object(notify, "send", side_effect=lambda *a: sent.append(a[2])):
            notify.run_once(cfg)   # no schedules yet
            self.save()
            self.purifier.connected = False
            self.go(MON, "23:30")
            notify.run_once(cfg)
            self.assertEqual(sent, [])   # it can still work
            self.go(TUE, "07:00")
            for _ in range(3):
                notify.run_once(cfg)
            self.assertEqual(sent, ["23:30 → 07:00: the purifier is not connected."])
            self.go(TUE, "23:30")
            notify.run_once(cfg)
            self.go(date(2026, 12, 30), "07:00")
            for _ in range(3):
                notify.run_once(cfg)
            self.assertEqual(len(sent), 2)   # the next night is told again
            self.purifier.connected = True
            self.purifier.change({"fpwr": "OFF"}, "PRC")
            self.go(date(2026, 12, 30), "23:30")
            self.go(date(2026, 12, 31), "07:00")
            for _ in range(3):
                notify.run_once(cfg)
            self.assertEqual(len(sent), 2)   # it was only off

    def test_whole_period_missed(self):
        self.save()
        self.purifier.connected = False
        self.go(MON, "23:30")
        self.go(TUE, "07:00")
        self.purifier.connected = True
        self.assertEqual(self.go(TUE, "07:01"), [])
        self.assertEqual(self.shown()["note"], "last time: the purifier is not connected")
        self.go(TUE, "23:30")
        self.assertIsNone(self.shown()["note"])

    def test_nothing_is_sent_before_the_state_is_known(self):
        self.save()
        self.control._state.clear()
        self.assertEqual(self.go(MON, "23:30"), [])

    # ── power ──

    def test_purifier_that_is_off_stays_off(self):
        self.save(settings={"night": True, "fan": 3})
        self.purifier.change({"fpwr": "OFF"}, "PRC")
        self.assertEqual(self.go(MON, "23:30"), [])
        self.assertEqual(self.shown()["note"], "waiting until the purifier is turned on")
        self.purifier.change({"fpwr": "ON"}, "PRC")
        self.assertEqual(len(self.go(MON, "23:50")), 2)
        self.purifier.change({"fpwr": "OFF"}, "PRC")
        self.assertEqual(self.go(TUE, "07:00"), [])
        self.assertIsNone(self.shown()["note"])
        self.purifier.change({"fpwr": "ON"}, "PRC")
        self.assertEqual(self.go(TUE, "18:00"), [command_data({"fan": 7}), {"nmod": "OFF"}])

    def test_power_on(self):
        self.save(settings={"power": True, "night": True})
        self.purifier.change({"fpwr": "OFF"}, "PRC")
        self.assertEqual(self.go(MON, "23:30"), [{"fpwr": "ON"}, {"nmod": "ON"}])
        self.assertEqual(self.go(TUE, "07:00"), [{"nmod": "OFF"}, {"fpwr": "OFF"}])

    def test_power_on_again_after_it_was_turned_off_by_hand(self):
        self.save(settings={"power": True, "night": True})
        self.go(MON, "23:30")
        self.purifier.change({"fpwr": "OFF"}, "PRC")
        self.assertEqual(self.go(TUE, "07:00"), [])
        self.assertEqual(self.go(TUE, "23:30"), [{"fpwr": "ON"}])   # night mode is still on from yesterday
        self.assertEqual(self.go(date(2026, 12, 30), "07:00"), [{"nmod": "OFF"}, {"fpwr": "OFF"}])

    def test_power_off(self):
        self.save(start="09:00", end="16:00", settings={"power": False})
        self.assertEqual(self.go(TUE, "09:00"), [{"fpwr": "OFF"}])
        self.assertEqual(self.go(TUE, "16:00"), [{"fpwr": "ON"}])

    # ── two schedules ──

    def test_overlap(self):
        self.save(start="22:00", end="06:00", settings={"fan": 3})
        self.save(start="05:00", end="08:00", settings={"fan": 9})
        self.assertEqual(self.go(MON, "22:00"), [command_data({"fan": 3})])
        self.assertEqual(self.go(TUE, "05:00"), [command_data({"fan": 9})])
        self.assertEqual(self.go(TUE, "06:00"), [])
        self.assertEqual(self.go(TUE, "08:00"), [command_data({"fan": 7})])

    def test_one_inside_the_other(self):
        self.save(start="22:00", end="08:00", settings={"fan": 3})
        self.save(start="01:00", end="02:00", settings={"fan": 9})
        self.go(MON, "22:00")
        self.go(TUE, "01:00")
        self.assertEqual(self.go(TUE, "02:00"), [command_data({"fan": 3})])
        self.assertEqual(self.go(TUE, "08:00"), [command_data({"fan": 7})])

    def test_inner_one_with_the_value_from_before_the_outer_one(self):
        self.save(start="22:00", end="08:00", settings={"night": True})
        self.save(start="01:00", end="02:00", settings={"night": False})
        self.go(MON, "22:00")
        self.assertEqual(self.go(TUE, "01:00"), [{"nmod": "OFF"}])
        self.assertEqual(self.go(TUE, "02:00"), [{"nmod": "ON"}])
        self.assertEqual(self.go(TUE, "08:00"), [{"nmod": "OFF"}])

    def test_one_right_after_the_other(self):
        self.save(start="22:00", end="06:00", settings={"fan": 3})
        self.save(start="06:00", end="08:00", settings={"fan": 9})
        self.go(MON, "22:00")
        self.assertEqual(self.go(TUE, "06:00"), [command_data({"fan": 9})])
        self.assertEqual(self.go(TUE, "08:00"), [command_data({"fan": 7})])

    # ── changes while it runs ──

    def test_off_delete_and_edit_while_it_runs(self):
        s = self.save()
        self.go(MON, "23:30")
        self.save(id=s["id"], on=False)
        self.assertEqual(self.go(MON, "23:40"), [{"nmod": "OFF"}])
        self.assertIsNone(self.shown()["note"])
        self.save(id=s["id"])
        self.assertEqual(self.go(MON, "23:50"), [{"nmod": "ON"}])
        self.save(id=s["id"], settings={"fan": 3})
        self.assertCountEqual(self.go(TUE, "00:10"), [{"nmod": "OFF"}, command_data({"fan": 3})])
        self.assertEqual(self.s.change(self.key, {"delete": s["id"]})["schedules"], [])
        self.assertEqual(self.go(TUE, "00:20"), [command_data({"fan": 7})])
        self.assertEqual(self.go(TUE, "00:21"), [])

    # ── alarm ──

    def alarm(self, t, key=None):
        return self.s.change(key or self.key, {"alarm": t})

    def test_ends_when_the_alarm_rings_although_the_phone_already_sent_the_next_one(self):
        self.save(end="alarm", fallback="09:00")
        self.assertEqual(self.alarm(at(TUE, "06:50"))["alarm"], at(TUE, "06:50"))
        self.assertEqual(self.shown()["next"], [at(MON, "23:30"), at(TUE, "06:50")])
        self.go(MON, "23:30")
        self.now = at(TUE, "06:50") - 5   # the phone's clock is a bit ahead
        self.alarm(at(date(2026, 12, 30), "06:50"))
        self.assertEqual(self.go(TUE, "06:50"), [{"nmod": "OFF"}])

    def test_moved_alarm_moves_the_end(self):
        self.save(end="alarm", fallback="09:00")
        self.alarm(at(TUE, "06:50"))
        self.go(MON, "23:30")
        self.alarm(at(TUE, "08:00"))
        self.assertEqual(self.go(TUE, "06:50"), [])
        self.assertEqual(self.go(TUE, "08:00"), [{"nmod": "OFF"}])

    def test_alarm_set_after_the_end_does_not_start_it_again(self):
        self.save(end="alarm", fallback="09:00")
        self.go(MON, "23:30")
        self.assertEqual(self.go(TUE, "09:00"), [{"nmod": "OFF"}])
        self.alarm(at(TUE, "10:00"))
        self.assertEqual(self.go(TUE, "09:10"), [])
        self.assertFalse(self.shown()["active"])

    def test_alarm_is_the_one_of_the_phone_that_saved_it(self):
        other = self.paired_key("Xperia")
        s = self.save(end="alarm", fallback="09:00")
        self.alarm(at(TUE, "06:00"), other)
        self.assertEqual(self.shown()["next"][1], at(TUE, "09:00"))
        self.save(other, id=s["id"], end="alarm", fallback="09:00")   # e.g. switched off and on there
        self.assertEqual(self.shown()["alarm_phone"], "Pixel 11 Pro")
        for p in self.control.phones(other)["phones"]:
            if not p["this"]:
                self.control.remove_phone(other, {"remove": p["id"]})
        shown = self.control.info(other)["schedules"][0]
        self.assertEqual((shown["alarm_phone"], shown["next"][1]), (None, at(TUE, "09:00")))
        self.save(other, id=s["id"], end="alarm", fallback="09:00")
        self.assertEqual(self.control.info(other)["schedules"][0]["next"][1], at(TUE, "06:00"))

    def test_alarm_of_a_removed_phone_does_not_end_it(self):
        self.save(end="alarm", fallback="09:00")
        self.alarm(at(TUE, "05:30"))
        self.go(MON, "23:30")
        os.remove(self.keys)
        self.assertEqual(self.go(TUE, "05:30"), [])
        self.assertEqual(self.go(TUE, "09:00"), [{"nmod": "OFF"}])

    def test_unreadable_list_of_phones_does_not_stop_the_schedules(self):
        self.save(end="alarm", fallback="09:00")
        self.alarm(at(TUE, "05:30"))
        self.go(MON, "23:30")
        with open(self.keys, "w") as f:
            f.write("x")
        self.assertEqual(self.go(TUE, "05:30"), [{"nmod": "OFF"}])

    # ── requests ──

    def test_shown(self):
        s = self.save()
        self.assertEqual({k: s[k] for k in NIGHT}, NIGHT)
        self.assertEqual((s["active"], s["next"], s["note"], s["alarm_phone"]),
                         (False, [at(MON, "23:30"), at(TUE, "07:00")], None, None))
        self.now = at(TUE, "01:00")
        self.assertEqual((self.shown()["active"], self.shown()["next"][0]), (True, at(MON, "23:30")))
        self.assertIsNone(self.save(id=s["id"], on=False)["next"])

    def test_wrong_requests(self):
        self.fails(401, self.s.change, "wrong", {"save": NIGHT})
        self.assertNotIn("schedules", self.control.info("wrong"))
        for body in (None, {}, {"save": NIGHT, "delete": "x"}, {"save": {**NIGHT, "id": "gone"}}, {"save": {**NIGHT, "id": 5}},
                     {"alarm": -1}, {"alarm": True}, {"alarm": "7"}, {"other": 1}):
            with self.subTest(body):
                self.fails(400, self.s.change, self.key, body)
        self.s.change(self.key, {"delete": "gone"})   # already deleted on another phone: no error
        for _ in range(schedules.MAX_SCHEDULES):
            self.save()
        self.fails(400, self.save)

    def test_broken_file_starts_empty_and_is_kept(self):
        for text in ("x", "[]", '{"schedules": 1}'):
            with open(schedules.FILE, "w") as f:
                f.write(text)
            self.restart()
            self.assertEqual(self.control.info(self.key)["schedules"], [])
            self.assertTrue(self.save()["id"])
            with open(schedules.FILE + ".broken") as f:
                self.assertEqual(f.read(), text)


if __name__ == "__main__":
    unittest.main()
