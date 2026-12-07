from io import StringIO
from pathlib import Path
import os
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from ci_gradle import build, check_server


def python(code, *args):
    return [sys.executable, "-u", "-c", code, *args]


class CiGradleTest(unittest.TestCase):
    def setUp(self):
        output = patch("sys.stdout", new_callable=StringIO)
        output.start()
        self.addCleanup(output.stop)

    def test_retries_an_http_429_once_the_dependency_is_available(self):
        with TemporaryDirectory() as directory, patch("ci_gradle.sleep") as pause:
            command = python(
                "from pathlib import Path\n"
                "import sys\n"
                "download = Path(sys.argv[1])\n"
                "if not download.exists():\n"
                "    download.touch()\n"
                "    print(\"Could not GET the package. Received status code 429 from server\")\n"
                "    sys.exit(1)\n",
                str(Path(directory) / "dependency"),
            )
            self.assertEqual(build(command), 0)
            pause.assert_called_once()

    def test_does_not_retry_a_compile_error(self):
        with patch("ci_gradle.sleep") as pause:
            command = python("import sys; print('Compilation failed'); sys.exit(8)")
            self.assertEqual(build(command), 8)
            pause.assert_not_called()

    def test_game_test_requires_both_pass_markers(self):
        command = python("print('[PD-SELFTEST] PASS')")
        self.assertEqual(check_server(command, game_test=True), 1)
        command = python(
            "print('[PD-SELFTEST] PASS'); print('[minecraft/GameTestServer]: All 1 required tests passed')"
        )
        self.assertEqual(check_server(command, game_test=True), 0)

    def test_stops_a_hung_server_after_a_pass_and_a_completed_save(self):
        command = python("import time; print('[PD-SELFTEST] PASS'); print('All dimensions are saved'); time.sleep(30)")
        self.assertEqual(check_server(command, game_test=False, timeout=3, shutdown_grace=0.2), 0)

    def test_a_pass_without_a_completed_shutdown_cannot_mask_a_timeout(self):
        command = python(
            "import time; print('All dimensions are saved'); print('[PD-SELFTEST] PASS'); time.sleep(30)"
        )
        self.assertEqual(check_server(command, game_test=False, timeout=0.8, shutdown_grace=0.2), 1)

    def test_runtime_failure_stays_red_when_the_server_exits_normally(self):
        command = python("print('[PD-SELFTEST] FAIL'); print('All dimensions are saved')")
        self.assertEqual(check_server(command, game_test=False), 1)

    @unittest.skipUnless(os.name == "posix", "requires a POSIX process group")
    def test_propagates_a_known_failure_even_if_a_child_holds_stdout_open(self):
        command = python(
            "import subprocess, sys\n"
            "subprocess.Popen([sys.executable, '-c', 'import time; time.sleep(30)'])\n"
            "print('[PD-SELFTEST] PASS'); print('All dimensions are saved'); sys.exit(7)\n"
        )
        self.assertEqual(check_server(command, game_test=False, timeout=3, shutdown_grace=0.3), 7)
