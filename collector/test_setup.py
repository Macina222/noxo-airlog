"""Checks for the new-purifier report. Run:  python -m unittest discover collector"""
import contextlib
import io
import os
import tempfile
import time
import json
import unittest
from unittest import mock
import urllib.parse

import setup

CFG = {"root": "438M", "serial": "AB1-EU-XYZ123", "host": "192.168.1.50", "pw": "secret", "model": "TP09"}


class ReportTest(unittest.TestCase):
    def test_hides_serial_ip_and_password(self):
        msgs = {"CURRENT-STATE": {"msg": "CURRENT-STATE", "serial": "AB1-EU-XYZ123",
                                  "product-state": {"note": "at 192.168.1.50"}, "list": ["AB1-EU-XYZ123"]}}
        text = json.dumps(setup.build_report(CFG, msgs))
        for private in ("AB1-EU-XYZ123", "192.168.1.50", "secret"):
            self.assertNotIn(private, text)
        self.assertIn("<hidden>", text)
        self.assertIn("438M", text)

    def test_supported_flag(self):
        self.assertFalse(setup.build_report(CFG, {})["supported"])
        self.assertTrue(setup.build_report({**CFG, "root": "358K"}, {})["supported"])

    def test_short_report_goes_into_the_link(self):
        report = setup.build_report(CFG, {"CURRENT-STATE": {"msg": "CURRENT-STATE"}})
        url, complete = setup.report_url(report)
        self.assertTrue(complete)
        q = urllib.parse.parse_qs(urllib.parse.urlparse(url).query)
        self.assertEqual(q["template"], ["new_purifier.yml"])
        self.assertEqual(json.loads(q["report"][0]), report)

    def test_long_report_falls_back_to_pasting(self):
        report = setup.build_report(CFG, {"BIG": {"msg": "BIG", "x": "y" * 9000}})
        url, complete = setup.report_url(report)
        self.assertFalse(complete)
        self.assertLessEqual(len(url), setup.MAX_URL)
        self.assertIn("product_type=438M", url)


class NotifyConfigTest(unittest.TestCase):
    def test_config_with_a_typo_is_not_overwritten(self):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "notify_config.json")
            broken = '{\n  "topic": "x"\n  "thresholds": {}\n}\n'
            with open(path, "w") as f:
                f.write(broken)
            out = io.StringIO()
            with mock.patch.object(setup, "NOTIFY_CFG", path), mock.patch.object(setup, "ask", return_value=""), \
                    mock.patch.object(setup.urllib.request, "urlopen"), contextlib.redirect_stdout(out):
                setup.setup_notifications()
            with open(path) as f:
                self.assertEqual(f.read(), broken)
            self.assertIn("line 3", out.getvalue())


if __name__ == "__main__":
    unittest.main()


class PairingCodeTest(unittest.TestCase):
    def show(self, content):
        out = io.StringIO()
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "code.json")
            if content is not None:
                with open(path, "w") as f:
                    f.write(content)
            with mock.patch.object(setup, "CODE_FILE", path), contextlib.redirect_stdout(out):
                return setup.show_code(), out.getvalue()

    def test_only_a_valid_code_is_shown(self):
        ok, text = self.show(json.dumps({"code": "012345", "expires": time.time() + 60}))
        self.assertTrue(ok)
        self.assertIn("012345", text)
        for content in (json.dumps({"code": "012345", "expires": time.time() - 1}), "broken", "[]", "{}", None):
            ok, text = self.show(content)
            self.assertFalse(ok)
            self.assertNotIn("012345", text)


class PrivateFileTest(unittest.TestCase):
    @unittest.skipIf(os.name == "nt", "Windows has no such permissions")
    def test_password_file_is_private_before_the_password_is_written(self):
        modes = []

        def dump(cfg, f, **_):
            modes.append(os.fstat(f.fileno()).st_mode & 0o777)

        with tempfile.TemporaryDirectory() as d, mock.patch.object(setup, "CFG", os.path.join(d, "cfg.json")), \
                mock.patch.object(setup.json, "dump", dump):
            setup.save(CFG)
        self.assertEqual(modes, [0o600])


class LatLonTest(unittest.TestCase):
    def test_parse(self):
        self.assertEqual(setup.parse_latlon("52.23, 21.01"), (52.23, 21.01))
        self.assertEqual(setup.parse_latlon("-33.9 151.2"), (-33.9, 151.2))
        for bad in ("", "abc", "52.23", "95, 10", "1, 2, 3"):
            self.assertIsNone(setup.parse_latlon(bad), bad)
