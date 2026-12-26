"""Checks for run.py's autostart. Run:  python -m unittest discover collector"""
import contextlib
import io
import plistlib
import unittest
from pathlib import Path
from unittest import mock

import run


class AutostartTest(unittest.TestCase):
    def test_launchd_file_survives_special_characters_in_paths(self):
        plist = plistlib.loads(run.launchd_plist(Path("/Users/a/Tom & <Jerry>")).encode())
        self.assertEqual(plist["ProgramArguments"][-1], "/Users/a/Tom & <Jerry>")

    def test_windows_uninstall_stops_the_running_collector(self):
        out = io.StringIO()
        with mock.patch.object(run.platform, "system", return_value="Windows"), contextlib.redirect_stdout(out):
            run.uninstall(dry=True)
        self.assertIn("taskkill", out.getvalue())
        self.assertIn("schtasks /Delete", out.getvalue())


if __name__ == "__main__":
    unittest.main()
