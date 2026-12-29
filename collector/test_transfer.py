"""Checks for transfer.py: the exported file, what an import refuses, and the merge."""
import csv
import hashlib
import http.client
import io
import ipaddress
import json
import tempfile
import threading
import time
import unittest
import zipfile
from datetime import datetime, timezone
from http.server import ThreadingHTTPServer
from pathlib import Path
from unittest import mock

import api
import control
import transfer

COLS = ["timestamp_utc", "temp_c", "pm25_raw", "fpwr", "faults"]
HEADER = ",".join(COLS) + "\r\n"
T0 = int(datetime(2026, 12, 1, 10, tzinfo=timezone.utc).timestamp())


def row(minute: int, pm="5", faults="") -> str:
    return f"2026-12-01T10:{minute:02d}:00Z,21.05,{pm},ON,{faults}\r\n"


class TransferCase(unittest.TestCase):
    def setUp(self):
        d = tempfile.TemporaryDirectory()
        self.addCleanup(d.cleanup)
        self.dir = Path(d.name)
        self.old, self.new, self.sent = self.dir / "old.csv", self.dir / "env.csv", self.dir / "import.csv"

    def export(self, text: str, notes=()) -> io.BytesIO:
        self.old.write_bytes(text.encode())
        out = io.BytesIO()
        transfer.write_export(self.old, list(notes), out)
        return out

    def merge(self, cols=COLS):
        return transfer.merge(self.sent, self.new, cols, threading.Lock())

    def pm(self) -> dict[int, str]:
        """Minute → PM2.5 of the new collector's file, in the order of the file."""
        with open(self.new, newline="") as f:
            return {int(r["timestamp_utc"][14:16]): r["pm25_raw"] for r in csv.DictReader(f)}


class FileTest(TransferCase):
    def test_round_trip(self):
        quoted = "\"ui02=['FAIL', 'FAIL']\""   # found in a real env.csv
        text = HEADER + row(0) + row(1, "", quoted) + row(2)
        notes = [{"t": T0, "type": "cooking"}]
        out = self.export(text, notes)
        with zipfile.ZipFile(out) as z:
            about = json.loads(z.read("airlog.json"))
        self.assertEqual({k: about[k] for k in ("format", "version", "readings", "first", "last", "notes")},
                         {"format": "noxo-airlog-export", "version": 1, "readings": 3, "first": T0, "last": T0 + 120, "notes": 1})
        self.assertEqual(transfer.unpack(out, self.sent), notes)
        self.assertEqual(self.sent.read_text(newline=""), text)
        self.assertEqual(self.merge(), {"added": 3, "readings": 3})
        self.assertEqual(self.new.read_text(newline=""), text)

    def test_export_sorts_and_drops_repeated_and_cut_rows(self):
        out = self.export(HEADER + row(3) + row(1, "7") + row(1, "9") + "2026-12-0" + row(4) + row(2) + "2026-12-01T10:05:00Z,21")
        transfer.unpack(out, self.sent)
        self.assertEqual(self.sent.read_text(newline=""), HEADER + row(1, "9") + row(2) + row(3))

    def test_nothing_to_export(self):
        with self.assertRaisesRegex(ValueError, "no readings"):
            self.export(HEADER)

    def refused(self, data: io.BytesIO | bytes) -> str:
        with self.assertRaises(ValueError) as e:
            transfer.unpack(io.BytesIO(data) if isinstance(data, bytes) else data, self.sent)
        return str(e.exception)

    def zipped(self, **files) -> io.BytesIO:
        """A ZIP like an export; the keyword arguments replace its files, None leaves one out."""
        body = (HEADER + row(0)).encode()
        about = {"format": transfer.FORMAT, "version": 1, "sha256": hashlib.sha256(body).hexdigest()}
        names = {"about": ("airlog.json", about), "notes": ("notes.json", []), "env": ("env.csv", body)}
        out = io.BytesIO()
        with zipfile.ZipFile(out, "w") as z:
            for key, (name, content) in names.items():
                content = files.get(key, content)
                if content is not None:
                    z.writestr(name, content if isinstance(content, bytes) else json.dumps(content))
        return out

    def test_other_files_are_refused(self):
        self.assertEqual(transfer.unpack(self.zipped(), self.sent), [])   # the helper itself makes a good one
        for data in ((HEADER + row(0)).encode(), b"", self.zipped(about=None), self.zipped(about={"format": "x"}),
                     self.zipped(about=b"{"), self.zipped(about=[])):
            self.assertEqual(self.refused(data), transfer.NOT_OURS)
        self.assertEqual(self.refused(self.zipped(about={"format": transfer.FORMAT, "version": 2})), transfer.NEWER)

    def test_damaged_exports_are_refused(self):
        whole = self.export(HEADER + "".join(row(m) for m in range(50))).getvalue()
        flipped = bytearray(whole)
        flipped[60] ^= 0xFF
        for data in (whole[:-40], bytes(flipped), self.zipped(env=(HEADER + row(1)).encode()), self.zipped(env=None),
                     self.zipped(notes=None), self.zipped(notes={}), self.zipped(notes=[{"t": "1", "type": "x"}]),
                     self.zipped(notes=[{"t": 1, "type": "<b>"}])):
            self.assertIn(self.refused(data), (transfer.DAMAGED, transfer.NOT_OURS))


class MergeTest(TransferCase):
    def test_own_readings_win_and_a_second_import_changes_nothing(self):
        self.new.write_bytes((HEADER + row(2, "20") + row(4, "40")).encode())
        self.sent.write_bytes((HEADER + "".join(row(m) for m in range(4))).encode())
        self.assertEqual(self.merge(), {"added": 3, "readings": 5})
        self.assertEqual(list(self.pm().items()), [(0, "5"), (1, "5"), (2, "20"), (3, "5"), (4, "40")])
        before = self.new.read_bytes()
        self.assertEqual(self.merge(), {"added": 0, "readings": 5})
        self.assertEqual(self.new.read_bytes(), before)

    def test_file_from_before_is_kept(self):
        self.new.write_bytes((HEADER + row(9)).encode())
        self.sent.write_bytes((HEADER + row(1)).encode())
        self.merge()
        self.assertEqual((self.dir / "env.csv.before-import").read_text(newline=""), HEADER + row(9))
        self.assertEqual(sorted(p.name for p in self.dir.iterdir()), ["env.csv", "env.csv.before-import", "import.csv"])

    def test_columns_of_an_older_collector(self):
        self.sent.write_text("timestamp_utc,fpwr,temp_c\n2026-12-01T10:00:00Z,OFF,20.5\n")
        self.merge()
        self.assertEqual(self.new.read_text(newline=""), HEADER + "2026-12-01T10:00:00Z,20.5,,OFF,\r\n")

    def test_wrong_rows_change_nothing(self):
        future = datetime.fromtimestamp(time.time() + 86400, timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        self.new.write_bytes((HEADER + row(9)).encode())
        for bad, why in ((HEADER + row(0) + row(1, "abc"), "1 wrong"), (HEADER + row(0).replace("12-01", "02-30"), "1 wrong"),
                         (HEADER + row(0) + "2026-12-01T10:01:00Z,21\r\n", "1 wrong"), (HEADER + f"{future},21,5,ON,\r\n", "1 wrong"),
                         (HEADER, "no readings"), ("a,b\r\n1,2\r\n", "damaged"), ("", "damaged"),
                         (HEADER.replace("fpwr", "new_one") + row(0), "newer")):
            self.sent.write_bytes(bad.encode())
            with self.assertRaisesRegex(ValueError, why):
                self.merge()
            self.assertEqual(self.new.read_text(newline=""), HEADER + row(9))
        self.assertFalse(list(self.dir.glob("*.tmp")))

    def test_readings_saved_during_the_merge_are_kept(self):
        for start in (HEADER + row(8), None):   # None: a new collector that has saved nothing yet
            self.new.unlink(missing_ok=True)
            if start:
                self.new.write_bytes(start.encode())
            self.sent.write_bytes((HEADER + row(0) + row(1)).encode())

            class LoggerWrites:   # between the two times the merge holds the lock
                times = 0

                def __enter__(lock):
                    lock.times += 1
                    if lock.times == 2:
                        with open(self.new, "ab") as f:
                            f.write(((HEADER if not start else "") + row(9)).encode())

                def __exit__(lock, *a):
                    pass
            transfer.merge(self.sent, self.new, COLS, LoggerWrites())
            self.assertEqual(list(self.pm()), [0, 1, 8, 9] if start else [0, 1, 9])

    def test_notes_are_added_once(self):
        path = self.dir / "events.json"
        path.write_text(json.dumps([{"ts": datetime.fromtimestamp(T0).astimezone().isoformat(), "type": "cooking", "note": "x"}]))
        notes = [{"t": T0, "type": "cooking"}, {"t": T0 + 60, "type": "refill"}]
        self.assertEqual([transfer.add_notes(notes, path), transfer.add_notes(notes, path)], [1, 0])
        self.assertEqual([(e["type"], e.get("note")) for e in json.loads(path.read_text())], [("cooking", "x"), ("refill", None)])
        path.write_text("{")
        with self.assertRaises(ValueError):   # not overwritten
            transfer.add_notes(notes, path)


class HttpTest(TransferCase):
    """Export from api.py and import through api.py and the server in logger.py."""
    def setUp(self):
        super().setUp()
        self.keys = self.dir / "keys.json"
        self.keys.write_text(json.dumps([{"sha": control._sha("k"), "name": "P", "paired": 1}]))
        c = control.Control("358K", lambda payload: None, lambda: True)
        c.import_history = lambda: self.merge()
        logger = c.serve(0)
        self.api = ThreadingHTTPServer(("127.0.0.1", 0), api.Handler)
        threading.Thread(target=self.api.serve_forever, daemon=True).start()
        for server in (logger, self.api):
            self.addCleanup(server.server_close)
            self.addCleanup(server.shutdown)
        for target, name, value in ((control, "KEYS_FILE", str(self.keys)), (control, "PORT", logger.server_port),
                                    (transfer, "IMPORT_FILE", str(self.sent)), (api, "CANDIDATES", [self.new]),
                                    (api, "TAILSCALE", ipaddress.ip_network("127.0.0.0/8")),
                                    (api, "EVENTS_FILE", self.dir / "events.json"),
                                    (api, "PHONE_EVENTS_FILE", self.dir / "phone.json"), (control, "print", lambda *a, **k: None)):
            p = mock.patch.object(target, name, value, create=name == "print")
            p.start()
            self.addCleanup(p.stop)

    def call(self, method, path, body=None, key="k", content_type="application/zip"):
        conn = http.client.HTTPConnection("127.0.0.1", self.api.server_port, timeout=10)
        self.addCleanup(conn.close)
        conn.request(method, path, body, {"Authorization": f"Bearer {key}", "Content-Type": content_type})
        r = conn.getresponse()
        return r.status, r.read()

    def test_from_one_collector_to_another(self):
        zipped = self.export(HEADER + row(0) + row(1), [{"t": T0, "type": "cooking"}]).getvalue()
        self.new.write_bytes((HEADER + row(5)).encode())
        self.assertEqual(self.call("GET", "/api/import")[0], 200)
        status, answer = self.call("POST", "/api/import", zipped)
        self.assertEqual((status, json.loads(answer)), (200, {"added": 2, "readings": 3, "notes": 1}))
        self.assertFalse(self.sent.exists())
        status, answer = self.call("GET", "/api/export")   # and on to the next one
        self.assertEqual(status, 200)
        self.assertEqual(transfer.unpack(io.BytesIO(answer), self.sent), [{"t": T0, "type": "cooking"}])
        self.assertEqual(self.sent.read_text(newline=""), HEADER + row(0) + row(1) + row(5))

    def test_refused(self):
        zipped = self.export(HEADER + row(0)).getvalue()
        self.new.write_bytes((HEADER + row(5)).encode())
        self.assertEqual(self.call("GET", "/api/import", key="x")[0], 401)
        self.assertEqual(self.call("POST", "/api/import", zipped, key="x")[0], 401)
        self.assertEqual(self.call("POST", "/api/import", zipped, content_type="text/plain")[0], 400)
        self.assertEqual(self.call("POST", "/api/import", b"hello"), (400, json.dumps({"error": transfer.NOT_OURS}).encode()))
        with mock.patch.object(transfer, "MAX_ZIP", 10):
            self.assertEqual(self.call("POST", "/api/import", zipped)[0], 413)
        with mock.patch.object(api, "TAILSCALE", ipaddress.ip_network("100.64.0.0/10")):
            self.assertEqual(self.call("POST", "/api/import", zipped)[0], 403)
        self.assertEqual(self.new.read_text(newline=""), HEADER + row(5))
        self.assertFalse(self.sent.exists())


if __name__ == "__main__":
    unittest.main()
