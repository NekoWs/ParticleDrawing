from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import os
import signal
import subprocess
import sys
from tempfile import TemporaryDirectory
from time import monotonic, sleep
import unittest
from unittest.mock import patch

from ci_gradle import build, check_server, run_build


FOOJAY_DIAGNOSTIC = (
    "- Plugin Repositories (could not resolve plugin artifact "
    "'org.gradle.toolchains.foojay-resolver-convention:"
    "org.gradle.toolchains.foojay-resolver-convention.gradle.plugin:1.0.0')"
)


def python(code, *args):
    return [sys.executable, "-u", "-c", code, *args]


class CiGradleTest(unittest.TestCase):
    def test_stops_a_hung_build(self):
        command = python("import time; time.sleep(30)")
        with redirect_stdout(StringIO()):
            self.assertEqual(run_build(command, lambda line: None, timeout=0.3), 124)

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

    def test_loom_can_recover_from_a_closed_channel_downloading_the_manifest(self):
        calls = []

        def run(command, record):
            calls.append(command)
            if len(calls) == 1:
                record(" > Failed to download https://piston-meta.mojang.com/mc/game/version_manifest_v2.json "
                       "after 3 attempts: java.nio.channels.ClosedChannelException")
                return 1
            return 0

        with patch("ci_gradle.sleep") as pause:
            self.assertEqual(build(["gradlew"], run), 0)
            pause.assert_called_once()
        self.assertEqual(calls, [["gradlew"], ["gradlew"]])

    def test_forge_mavenizer_retries_interrupted_http_streams(self):
        for message in ("Received RST_STREAM: Protocol error", "BUFFER_UNDERFLOW with EOF, 5378 bytes non decrypted."):
            with self.subTest(message=message), patch("ci_gradle.sleep") as pause:
                attempts = iter([1, 0])

                def run(command, record):
                    result = next(attempts)
                    if result:
                        record("Caused by: java.io.IOException: " + message)
                    return result

                self.assertEqual(build(["gradlew"], run), 0)
                pause.assert_called_once()

    def test_loom_http_404_is_not_a_transient_download(self):
        with patch("ci_gradle.sleep") as pause:
            command = python("import sys; print('Failed to download https://example.invalid/mappings "
                             "after 3 attempts: Received status code 404'); sys.exit(1)")
            self.assertEqual(build(command), 1)
            pause.assert_not_called()

    def test_kotlin_error_wins_over_an_earlier_transient_http_error(self):
        with patch("ci_gradle.sleep") as pause:
            command = python("import sys; print('Received status code 503 from server'); "
                             "print(\"e: file:///repo/ParticleOitPass.kt:9:46 Unresolved reference 'AbstractTexture'.\"); "
                             "sys.exit(1)")
            self.assertEqual(build(command), 1)
            pause.assert_not_called()

    def test_test_assertion_wins_over_an_earlier_network_diagnostic(self):
        with patch("ci_gradle.sleep") as pause:
            command = python("import sys; print('Received status code 503 from server'); "
                             "print('There were failing tests'); sys.exit(8)")
            self.assertEqual(build(command), 8)
            pause.assert_not_called()

    def test_refreshes_dependencies_when_gradle_only_reports_the_missing_foojay_marker(self):
        with patch("ci_gradle.sleep") as pause:
            command = python(
                "import sys\n"
                "if '--refresh-dependencies' not in sys.argv[1:]:\n"
                f"    print({FOOJAY_DIAGNOSTIC!r})\n"
                "    sys.exit(1)\n"
            )
            self.assertEqual(build(command), 0)
            pause.assert_called_once()

    def test_missing_foojay_marker_retries_are_bounded(self):
        with patch("ci_gradle.sleep") as pause:
            command = python(f"import sys; print({FOOJAY_DIAGNOSTIC!r}); sys.exit(7)")
            self.assertEqual(build(command), 7)
            self.assertEqual(pause.call_count, 2)

    def test_refreshes_dependencies_when_gradle_reports_a_missing_loom_classpath_pom(self):
        with patch("ci_gradle.sleep") as pause:
            command = python(
                "import sys\n"
                "if '--refresh-dependencies' not in sys.argv[1:]:\n"
                "    print(\"> Could not resolve all artifacts for configuration 'classpath'.\")\n"
                "    print('   > Could not find com.google.code.gson:gson:2.14.0.')\n"
                "    print('     Required by:')\n"
                "    print(\"         buildscript of root project 'ParticleDrawing-Fabric' > \"\n"
                "          'net.fabricmc.fabric-loom:net.fabricmc.fabric-loom.gradle.plugin:1.19.7 > '\n"
                "          'net.fabricmc:fabric-loom:1.19.7')\n"
                "    sys.exit(1)\n"
            )
            self.assertEqual(build(command), 0)
            pause.assert_called_once()

    def test_does_not_retry_an_unrelated_missing_classpath_dependency(self):
        with patch("ci_gradle.sleep") as pause:
            command = python(
                "import sys; print('   > Could not find example:missing:1.0.'); "
                "print(\"         buildscript of root project 'Example' > example:plugin:1.0\"); sys.exit(7)"
            )
            self.assertEqual(build(command), 7)
            pause.assert_not_called()

    def test_does_not_retry_an_unrelated_missing_plugin_marker(self):
        with patch("ci_gradle.sleep") as pause:
            diagnostic = "- Plugin Repositories (could not resolve plugin artifact 'example:example.gradle.plugin:1.0')"
            command = python(f"import sys; print({diagnostic!r}); sys.exit(9)")
            self.assertEqual(build(command), 9)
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

    @unittest.skipUnless(os.name == "posix", "requires a POSIX process group")
    def test_cleans_descendants_after_a_successful_launcher_exit(self):
        for runner in ("build", "server"):
            with self.subTest(runner=runner), TemporaryDirectory() as directory:
                child_pid = Path(directory) / "child-pid"
                command = python(
                    "import os, subprocess, sys, time\n"
                    "from pathlib import Path\n"
                    "child = ('import os, signal, sys, time; from pathlib import Path; '\n"
                    "         'signal.signal(signal.SIGTERM, signal.SIG_IGN); '\n"
                    "         'pid = Path(sys.argv[1]); ready = pid.with_suffix(\".tmp\"); '\n"
                    "         'ready.write_text(str(os.getpid())); ready.replace(pid); time.sleep(10)')\n"
                    "output = None if sys.argv[2] == 'build' else subprocess.DEVNULL\n"
                    "subprocess.Popen([sys.executable, '-c', child, sys.argv[1]], stdout=output, stderr=output)\n"
                    "deadline = time.monotonic() + 5\n"
                    "while not Path(sys.argv[1]).exists():\n"
                    "    if time.monotonic() >= deadline: sys.exit(9)\n"
                    "    time.sleep(0.01)\n"
                    "print('[PD-SELFTEST] PASS')\n",
                    str(child_pid), runner,
                )
                started = monotonic()
                try:
                    result = build(command) if runner == "build" else check_server(command, game_test=False, timeout=5)
                    self.assertEqual(result, 0)
                    self.assertLess(monotonic() - started, 6)
                    pid = int(child_pid.read_text())
                    for _ in range(20):
                        process = subprocess.run(["ps", "-o", "stat=", "-p", str(pid)],
                                                 capture_output=True, text=True)
                        if process.returncode or process.stdout.lstrip().startswith("Z"):
                            break
                        sleep(0.05)
                    else:
                        self.fail(f"Owned descendant {pid} still running after launcher exit")
                finally:
                    if child_pid.exists():
                        try:
                            os.kill(int(child_pid.read_text()), signal.SIGKILL)
                        except ProcessLookupError:
                            pass
