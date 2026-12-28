"""Checks for logger.py: CSV header migration, saving a row, and restarting after a failed save."""
import contextlib
import csv
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest import mock

# logger.py reads its config on import and needs paho, which only the collector has installed.
_home = tempfile.TemporaryDirectory()
unittest.addModuleCleanup(_home.cleanup)
Path(_home.name, ".dyson_local.json").write_text(json.dumps({"serial": "S", "root": "358K", "pw": "x", "host": "h"}))
_paho = {n: mock.MagicMock() for n in ("paho", "paho.mqtt", "paho.mqtt.client")}
with mock.patch.dict(os.environ, {"HOME": _home.name, "USERPROFILE": _home.name, "DYSON_DATA_DIR": _home.name}), \
        mock.patch.dict(sys.modules, _paho):
    import logger


def reading(time="2026-12-01T10:00:00.000Z"):
    payload = {"msg": "ENVIRONMENTAL-CURRENT-SENSOR-DATA", "time": time,
               "data": {"tact": "2950", "hact": "0045", "p25r": "0007", "va10": "OFF"}}
    return SimpleNamespace(topic="358K/S/status/current", payload=json.dumps(payload).encode())


class LoggerTest(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.out = Path(d.name) / "env.csv"
        for name, value in (("OUT", str(self.out)), ("last_ts", None), ("state", {"fpwr": "ON"})):
            p = mock.patch.object(logger, name, value)
            p.start()
            self.addCleanup(p.stop)
        self.log = io.StringIO()
        for redirect in (contextlib.redirect_stdout(self.log), contextlib.redirect_stderr(self.log)):
            redirect.__enter__()
            self.addCleanup(redirect.__exit__, None, None, None)

    def rows(self):
        with open(self.out, newline="") as f:
            return list(csv.DictReader(f))

    def test_reading_is_saved_once_with_header(self):
        logger.on_message(None, None, reading())
        logger.on_message(None, None, reading())
        rows = self.rows()
        self.assertEqual(len(rows), 1)
        self.assertEqual(list(rows[0]), logger.COLS)
        got = {k: rows[0][k] for k in ("timestamp_utc", "temp_c", "humidity_pct", "pm25_raw", "voc", "fpwr")}
        self.assertEqual(got, {"timestamp_utc": "2026-12-01T10:00:00Z", "temp_c": "21.85", "humidity_pct": "45",
                               "pm25_raw": "7", "voc": "", "fpwr": "ON"})

    def test_migration_keeps_old_rows_and_adds_columns(self):
        self.out.write_text("timestamp_utc,temp_c,fpwr\n2026-12-01T09:00:00Z,20.5,OFF\n")
        logger.migrate_csv_header()
        rows = self.rows()
        self.assertEqual(list(rows[0]), logger.COLS)
        self.assertEqual((rows[0]["temp_c"], rows[0]["fpwr"], rows[0]["faults"]), ("20.5", "OFF", ""))

    def test_control_forgets_the_state_when_the_connection_is_lost(self):
        with mock.patch.object(logger, "control") as control:
            logger.on_disconnect(None, None, None, 7)
            control.forget_state.assert_called_once_with()
        logger.on_disconnect(None, None, None, 7)   # before control is there

    def test_control_gets_state_messages_only(self):
        with mock.patch.object(logger, "control") as control:
            logger.on_message(None, None, reading())
            control.on_message.assert_not_called()
            change = {"msg": "STATE-CHANGE", "mode-reason": "PRC", "product-state": {"nmod": ["OFF", "ON"]}}
            logger.on_message(None, None, SimpleNamespace(topic="358K/S/status/current", payload=json.dumps(change).encode()))
            control.on_message.assert_called_once_with(change)

    def test_failed_save_logs_the_error_and_ends_the_process(self):
        self.out.mkdir()  # opening a folder for writing raises OSError, like a full disk
        with mock.patch.object(logger.os, "_exit", side_effect=SystemExit) as end:
            with self.assertRaises(SystemExit):
                logger.on_message(None, None, reading())
        end.assert_called_once_with(1)
        self.assertIn("Traceback", self.log.getvalue())


if __name__ == "__main__":
    unittest.main()
