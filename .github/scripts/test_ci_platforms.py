from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import unittest
from unittest.mock import patch

from ci_platforms import Target, build_order, build_target, targets


class CiPlatformsTest(unittest.TestCase):
    def test_quick_covers_both_sides_of_texture_api_change_and_legacy(self):
        for loader in ("fabric", "neoforge"):
            with self.subTest(loader=loader):
                versions = [target.minecraft for target in build_order(loader, "quick")]
                self.assertEqual(versions[0], targets(loader)[-1].minecraft)
                self.assertTrue({"26.4", "26.3", "26.2", "1.21.1"}.issubset(versions), versions)
                self.assertEqual(len(versions), len(set(versions)))

    def test_full_checks_latest_first_without_losing_targets_or_changing_publish_order(self):
        for loader in ("fabric", "neoforge"):
            with self.subTest(loader=loader):
                expected = targets(loader)
                full = build_order(loader, "full")
                self.assertEqual(full[0], expected[-1])
                self.assertCountEqual(full, expected)
                self.assertEqual(targets(loader), expected)

    @patch("ci_platforms.server")
    @patch("ci_platforms.build", return_value=0)
    def test_quick_runs_tests_without_starting_the_server(self, build, server):
        target = Target("fabric", "26.4", Path("platforms/fabric"))
        with redirect_stdout(StringIO()):
            self.assertEqual(build_target(target, "quick", {}, None, None, None), 0)
        command = build.call_args.args[0]
        self.assertIn("-PminecraftVersion=26.4", command)
        self.assertIn("test", command)
        server.assert_not_called()

    @patch("ci_platforms.server")
    @patch("ci_platforms.build", return_value=1)
    def test_build_failure_identifies_the_target_and_stops_before_server(self, build, server):
        target = Target("fabric", "26.4", Path("platforms/fabric"))
        with redirect_stdout(StringIO()) as output:
            self.assertEqual(build_target(target, "full", {}, None, None, None), 1)
        self.assertIn("::error::fabric / Minecraft 26.4", output.getvalue())
        server.assert_not_called()
