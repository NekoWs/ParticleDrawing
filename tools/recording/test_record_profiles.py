from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from record import configure_unattended_loading, gradle_launch, limit_background_threads, parse_args, prepare, verify_shader_pack, wait_for


class RecordingProfileTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.world = self.root / "world"
        self.world.mkdir()
        (self.world / "level.dat").write_bytes(b"test")
        self.pack = self.root / "Shader Pack.zip"
        with ZipFile(self.pack, "w") as source:
            source.writestr("shaders/shaders.properties", "")
        self.mod = self.root / "consumer.jar"
        with ZipFile(self.mod, "w") as source:
            source.writestr("META-INF/neoforge.mods.toml",
                            '[[mods]]\nmodId="consumer"\n[[dependencies.consumer]]\nmodId="particledrawing"\n')

    def parse(self, *extra):
        with patch.object(sys, "argv", ["record.py", "--world", str(self.world),
                                        "--output", str(self.root / "test.png"), *map(str, extra)]):
            return parse_args()

    def test_development_profile_stages_shader_and_mod_outside_the_world(self):
        args = self.parse("--extra-mod", self.mod, "--shader-pack", self.pack)
        profile, _ = prepare(args, self.root / "session")
        self.assertEqual((profile / "mods" / self.mod.name).read_bytes(), self.mod.read_bytes())
        self.assertEqual((profile / "shaderpacks" / self.pack.name).read_bytes(), self.pack.read_bytes())
        iris = (profile / "config" / "iris.properties").read_text(encoding="latin-1")
        self.assertIn("enableShaders=true", iris)
        self.assertIn(r"shaderPack=Shader\u0020Pack.zip", iris)
        settings = (profile / "config" / "neoforge-client.toml").read_text(encoding="utf-8")
        self.assertIn("showLoadWarnings = false", settings)
        self.assertIn("-PpdIrisCapture", gradle_launch(args, profile, {})[1])
        self.assertNotIn("-PpdIrisCapture", gradle_launch(self.parse(), profile, {})[1])
        args.platform = "26.2"
        self.assertNotIn("-PpdIrisCapture", gradle_launch(args, profile, {})[1])
        self.assertEqual([self.world / "level.dat"], list(self.world.iterdir()))
        self.assertIn("onboardAccessibility:false", (profile / "options.txt").read_text(encoding="utf-8"))

    def test_load_warning_screen_only_changes_the_temporary_root_option(self):
        config = self.root / "config" / "neoforge-client.toml"
        config.parent.mkdir()
        for original in ('showLoadWarnings = true  # existing\n', ''):
            section = '[other]\nshowLoadWarnings = true\n'
            config.write_text(original + section, encoding="utf-8")
            for _ in range(2):
                configure_unattended_loading(self.root)
            expected = original.replace('true', 'false') or 'showLoadWarnings = false\n'
            self.assertEqual(expected + section, config.read_text(encoding="utf-8"))

    def test_rejects_missing_inputs_and_duplicate_mods(self):
        with redirect_stderr(StringIO()):
            for args in (("--shader-pack", self.mod), ("--extra-mod", self.pack),
                         ("--shader-pack", self.root / "missing.zip")):
                with self.assertRaises(SystemExit):
                    self.parse(*args)
        args = self.parse("--extra-mod", self.mod, "--extra-mod", self.mod)
        with self.assertRaisesRegex(ValueError, "Duplicate mod"):
            prepare(args, self.root / "session")

    def test_background_worker_limit_preserves_existing_java_settings(self):
        environment = {"JAVA_TOOL_OPTIONS": "-Dexample=ok"}
        for _ in range(2):
            limit_background_threads(environment)
        self.assertEqual("-Dexample=ok -Dmax.bg.threads=3", environment["JAVA_TOOL_OPTIONS"])
        for key in ("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"):
            original = {key: "-Dmax.bg.threads=6"}
            configured = original.copy()
            limit_background_threads(configured)
            self.assertEqual(original, configured)

    def test_installed_client_limits_jvm_pools_without_overriding_custom_settings(self):
        environment = {}
        limit_background_threads(environment, installed=True)
        limit_background_threads(environment, installed=True)
        self.assertEqual("-Dmax.bg.threads=3 -XX:ActiveProcessorCount=4", environment["JAVA_TOOL_OPTIONS"])
        environment = {"JDK_JAVA_OPTIONS": "-XX:ActiveProcessorCount=8"}
        limit_background_threads(environment, installed=True)
        self.assertEqual("-Dmax.bg.threads=3", environment["JAVA_TOOL_OPTIONS"])

    def test_iris_confirms_the_requested_pack_and_reports_older_clients(self):
        marker = self.root / "capture.shaderpack"
        with redirect_stdout(StringIO()) as output:
            verify_shader_pack(self.root, self.pack)
            self.assertIn("name unavailable", output.getvalue())
            marker.write_text(self.pack.name, encoding="utf-8")
            verify_shader_pack(self.root, self.pack)
            self.assertIn("Iris is active with Shader Pack.zip", output.getvalue())
        marker.write_text("Other.zip", encoding="utf-8")
        with self.assertRaisesRegex(RuntimeError, "Other.zip"):
            verify_shader_pack(self.root, self.pack)

    def test_windows_native_exit_code_is_reported_in_hex(self):
        class Exited:
            def poll(self):
                return 3221225477

        with self.assertRaisesRegex(RuntimeError, "0xC0000005"):
            wait_for(Exited(), self.root, "capture.ready", 10)
